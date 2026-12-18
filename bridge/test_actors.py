"""Signed synthetic V2 transfers. No network, services or live Hermes files."""
from contextlib import closing
import json
import time
import unittest
from unittest.mock import patch

import bridge as b
import telemetry as t
import test_public


class Actors(unittest.TestCase):
    def setUp(self):
        fixture=test_public.Public()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        self.now,self.cut=fixture.now,fixture.cut
        self.request,self.source=fixture.request,fixture.source
        fixture.setup_state()
        with patch.object(time,'time',return_value=self.cut):
            self.initial=b.api(self.request())
        with closing(self.source()) as db,db:
            db.execute('alter table sessions add column parent_session_id text')
            db.execute('create table session_model_usage(session_id,model,task,first_seen,last_seen,input_tokens)')

    def add(self,sid,parent,n,*,src='subagent',when=25,profile='default'):
        with closing(self.source()) as db,db:
            db.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?,?,?)',
                       (sid,src,profile,'anthropic/claude-sonnet-4-5-20250929',self.cut+when,
                        self.cut+when+1,n,0,'private-title',None,None,parent))

    def tree(self):
        self.add('private-A','hidden-id',11)
        self.add('private-B','hidden-id',12)
        self.add('private-C','private-A',13,when=35)
        with closing(self.source()) as db,db:
            db.execute('insert into session_model_usage values(?,?,?,?,?,?)',
                       ('private-A','claude-sonnet-4-5','vision',self.cut+30,self.cut+31,17))
        b.collect(b.sources())

    def pages(self,fetch):
        page=fetch('v2-start')
        sizes=page['sizes']
        self.assertEqual(len(sizes),6)
        keys=(*t.QUERIES,'labels')
        counts=[0]*6
        ledger=[]; actors=[]
        token=page['image']
        while True:
            self.assertEqual(page['image'],token)
            self.assertEqual(page['offset'],sum(counts))
            self.assertEqual(page['total'],sum(sizes))
            self.assertEqual(page['sizes'],sizes)
            self.assertEqual(len(page['actors']),len(page['ledger']))
            self.assertTrue(all(len(row)==17 for row in page['ledger']))
            self.assertNotRegex(json.dumps(page,ensure_ascii=False),'private-|hidden-|Título sintético')
            counts=[n+len(page[k]) for k,n in zip(keys,counts)]
            ledger.extend(page['ledger']);actors.extend(page['actors'])
            if not page['more']:break
            self.assertEqual(page['next'],f'ledger-{token}-{sum(counts)}')
            page=fetch(page['next'])
        self.assertEqual(counts,sizes)
        with closing(b.database()) as db:
            expected=t.projected('ledger',db.execute(t.QUERIES['ledger']))
            self.assertEqual(ledger,[list(r) for r in expected])
            for child, in db.execute('select child from family where depth>0'):
                self.assertNotIn(child,json.dumps(actors))
        return ledger,actors

    def signed(self,job='v2-start'):
        return b.api(self.request(job=job))

    def test_nested_same_model_and_both_pagers(self):
        self.tree()
        b.collect(b.sources())
        with patch.object(t,'PAGE',1),closing(b.database()) as db,db:
            rows,actors=self.pages(self.signed)
            self.assertEqual(self.pages(lambda job:t.image(db,job)),(rows,actors))
        self.assertEqual(len({r[3] for r in rows}),1)
        self.assertEqual(len({r[5] for r in rows}),1)
        self.assertEqual(sorted(r[9] for r in rows),[11,12,13,17,23])
        by_tokens={r[9]:a for r,a in zip(rows,actors)}
        self.assertEqual(by_tokens[23],'')
        self.assertEqual(by_tokens[17],by_tokens[11])
        children={by_tokens[n] for n in (11,12,13)}
        self.assertEqual(len(children),3)
        for child in children:self.assertRegex(child,r'^[0-9a-f]{32}$')
        self.assertEqual(self.signed()['labels'][0][5],3)

    def test_rotation_repair_legacy_flags_and_expiry(self):
        self.add('private-first','hidden-id',11,src='local')
        self.add('private-tip','private-first',12,when=33)
        self.add('private-next','private-tip',13,when=40)
        b.collect(b.sources())
        # An older bridge saw a restamped source and treated it as a root.
        before=self.signed()
        self.assertEqual(len({r[3] for r in before['ledger']}),2)
        with closing(self.source()) as db,db:
            db.execute('alter table sessions add column created_source text')
            db.execute('alter table sessions add column model_config text')
            db.execute('alter table sessions add column end_reason text')
            config=json.dumps({'_delegate_from':'hidden-id','_subagent_id':'sa-0-1234abcd'})
            db.execute("update sessions set created_source='subagent',model_config=? where id like 'private-%'",(config,))
            db.execute("update sessions set end_reason='compression' where id in ('private-first','private-tip')")
        b.collect(b.sources())
        with patch.object(t,'PAGE',1),closing(b.database()) as db,db:
            rows,actors=self.pages(self.signed)
            self.assertEqual(self.pages(lambda job:t.image(db,job)),(rows,actors))
        self.assertEqual(len({r[3] for r in rows}),1)
        self.assertEqual(sorted(r[9] for r in rows),[11,12,13,23])
        children={a for a,r in zip(actors,rows) if r[9]!=23}
        self.assertEqual(len(children),1)
        self.assertRegex(children.pop(),r'^[a-f0-9]{32}$')
        self.assertEqual(self.signed()['labels'][0][5],1)
        # A corrected edge revokes the previous join, not the measured work.
        with closing(self.source()) as db,db:
            db.execute("update sessions set parent_session_id=null where id='private-tip'")
        b.collect(b.sources())
        rows,actors=self.pages(self.signed)
        self.assertEqual(sorted(r[9] for r,a in zip(rows,actors) if a is None),[12,13])
        with patch.object(time,'time',return_value=self.now+91*86400):
            b.collect(b.sources())
            with closing(b.database()) as db:
                self.assertFalse(db.execute("select 1 from counters where k glob 'segment:*'").fetchone())

    def test_byte_split_includes_empty_pages(self):
        self.assertEqual(self.initial['actors'],[])
        self.tree()
        with patch.object(b,'PAGE_BYTES',900):
            first=self.signed()
            self.assertTrue(first['more'])
            split=self.pages(self.signed)
        with closing(b.database()) as db,db:
            self.assertEqual(split,self.pages(lambda job:t.image(db,job)))

    def test_before_cut_root(self):
        with closing(self.source()) as db,db:
            db.execute('update sessions set started_at=?,ended_at=? where id=?',(self.cut-9,self.cut-1,'hidden-id'))
            db.execute('delete from messages')
        self.add('private-descendant','hidden-id',32)
        b.collect(b.sources())
        page=self.signed()
        self.assertEqual([r[9] for r in page['ledger']],[32])
        self.assertRegex(page['actors'][0],r'^[a-f0-9]{32}$')
        self.assertEqual(page['labels'][0][1],page['ledger'][0][3])
        self.assertEqual(page['labels'][0][2],'')
        self.assertEqual(page['labels'][0][5],1)

    def test_uncertain_ancestry(self):
        self.add('private-orphan','absent',1)
        self.add('private-foreign','foreign',2)
        self.add('private-child','private-foreign',3)
        self.add('private-loop','private-loop',4)
        self.add('private-a','private-b',5)
        self.add('private-b','private-a',6)
        self.add('private-early','hidden-id',7,when=1)
        self.add('private-nosrc','hidden-id',8,src=None)
        self.add('private-normal','hidden-id',9,src='cli')
        self.add('private-invisible','hidden-id',100,profile='other')
        b.collect(b.sources())
        rows,actors=self.pages(self.signed)
        expected={n:None for n in range(1,9)}
        expected.update({9:'',23:''})
        self.assertEqual({r[9]:a for r,a in zip(rows,actors)},expected)
        self.assertEqual(len({r[3] for r in rows}),len(rows))

    def test_capture_flag_must_agree_with_current_family(self):
        self.add('private-A','hidden-id',10)
        b.collect(b.sources())
        with closing(self.source()) as db,db:
            db.execute("update sessions set source='cli' where id='private-A'")
        b.collect(b.sources())
        rows,actors=self.pages(self.signed)
        self.assertEqual({r[9]:a for r,a in zip(rows,actors)},{10:None,23:''})

    def test_generation_correction_resume_and_expiry(self):
        self.add('private-A','hidden-id',10)
        with patch.object(time,'time',return_value=self.now),patch.object(t,'PAGE',1):
            b.collect(b.sources())
            page=self.signed()
            cursor=page['next']
            before=self.signed(cursor)
            tag='v2-start-{epoch}-{collected}-{generation}'.format(**page)
            self.assertTrue(self.signed(tag)['unchanged'])
            with closing(self.source()) as db,db:
                db.execute('update sessions set parent_session_id=null where source=?',('subagent',))
            b.collect(b.sources())
            self.assertNotEqual(self.signed(tag)['generation'],page['generation'])
            self.assertEqual(self.signed(cursor),before)
            rows,actors=self.pages(self.signed)
            self.assertIsNone(next(a for r,a in zip(rows,actors) if r[9]==10))
        with patch.object(time,'time',return_value=self.now+t.TTL+1):
            self.assertEqual(self.signed(cursor),{'expired':True})
        with patch.object(time,'time',return_value=self.now+91*86400):
            b.collect(b.sources())
            self.assertEqual(self.signed()['actors'],[])


if __name__=='__main__':unittest.main()
