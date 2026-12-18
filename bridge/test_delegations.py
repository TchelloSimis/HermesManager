"""Hermes-shaped synthetic writes -> collector -> signed V2. No live store."""
from contextlib import closing
import json
import time
import unittest
from unittest.mock import patch

import bridge as b
import test_public


class Delegations(unittest.TestCase):
    def setUp(self):
        f = self.fixture = test_public.Public()
        self.addCleanup(f.doCleanups)
        f.setUp()
        self.cut = f.cut
        # Narrow projection of persistence/sqlite/_schema_ddl.py. Keep a
        # composite route key: main and aux can use the very same model.
        with closing(f.source()) as db, db:
            db.executescript('''
                drop table sessions;
                create table sessions(id text primary key, profile_name text, source text,
                    created_source text, parent_session_id text, model_config text,
                    started_at real, ended_at real, end_reason text, title text, model text,
                    api_call_count integer default 0, input_tokens integer default 0,
                    output_tokens integer default 0, cache_read_tokens integer default 0,
                    cache_write_tokens integer default 0, reasoning_tokens integer default 0);
                delete from messages;
                alter table messages add column message_uid text;
                create index by_time on messages(session_id,timestamp);
                create table session_model_usage(session_id text,model text,billing_provider text,
                    billing_base_url text,billing_mode text,task text,first_seen real,last_seen real,
                    api_call_count integer,input_tokens integer,output_tokens integer,
                    cache_read_tokens integer,cache_write_tokens integer,reasoning_tokens integer,
                    primary key(session_id,model,billing_provider,billing_base_url,billing_mode,task));
            ''')

    def session(self, sid, at, parent=None, *, source='subagent', created=None, owner='default',
                config=None, closed=False, title='private-title'):
        with closing(self.fixture.source()) as db, db:
            db.execute('''insert into sessions(id,profile_name,source,created_source,parent_session_id,
                        model_config,started_at,ended_at,end_reason,title,model) values(?,?,?,?,?,?,?,?,?,?,?)''',
                       (sid,owner,source,created or source,parent,json.dumps(config),self.cut+at,
                        self.cut+at+1 if closed else None,'compression' if closed else None,title,'private-request'))

    def call(self, sid, tokens, at, task='', model='gpt-6.3-astra'):
        # _store/usage.py: only deltas on the main loop update both tables.
        with closing(self.fixture.source()) as db, db:
            if not task:
                db.execute('''update sessions set api_call_count=api_call_count+1,input_tokens=input_tokens+?,
                        output_tokens=output_tokens+2,cache_read_tokens=cache_read_tokens+3,
                        cache_write_tokens=cache_write_tokens+4,reasoning_tokens=reasoning_tokens+1 where id=?''',
                           (tokens,sid))
            db.execute('''insert into session_model_usage values(?,?,'openai-codex','private-endpoint',
                    'subscription_included',?,?,?,1,?,2,3,4,1) on conflict do update set
                    last_seen=excluded.last_seen,api_call_count=api_call_count+1,input_tokens=input_tokens+excluded.input_tokens,
                    output_tokens=output_tokens+2,cache_read_tokens=cache_read_tokens+3,
                    cache_write_tokens=cache_write_tokens+4,reasoning_tokens=reasoning_tokens+1''',
                       (sid,model,task,self.cut+at,self.cut+at,tokens))

    def image(self, at=60):
        with patch.object(time,'time',return_value=self.cut+at):
            b.collect(b.sources())
            page=b.api(self.fixture.request())
            self.assertFalse(page.get('pending') or page['more'])
            self.assertEqual(len(page['ledger']),len(page['actors']))
            self.assertTrue(all(len(r)==17 for r in page['ledger']))
            self.assertEqual(len(page['sizes']),6)
            self.assertNotRegex(json.dumps(page),'private-|sa-0-|_delegate_from|_subagent_id')
            self.assertNotRegex((self.fixture.root/'pace.db').read_bytes(),b'private-|sa-0-|_delegate_from|_subagent_id')
            return page

    def test_relabelled_nested_rotation_and_continue(self):
        self.fixture.start('codex',titles=True)
        self.session('private-root',-30,source='cron',closed=True)
        # The short ID can collide. Only verified compression hops are aliases.
        cfg={'_delegate_from':'private-root','_subagent_id':'sa-0-aaaaaaaa','other':'private-data'}
        self.session('private-first',3,'private-root',source='local',created='subagent',config=cfg,closed=True)
        self.session('private-tip',5,'private-first',config=cfg)
        self.session('private-peer',6,'private-root',source='telegram',config=cfg)
        self.session('private-inner',7,'private-tip',config=dict(cfg,_delegate_from='private-tip'))
        self.call('private-first',11,3.5)
        self.call('private-tip',12,8)
        self.call('private-tip',13,9,'vision')
        self.call('private-peer',14,10)
        self.call('private-inner',15,11)
        first=self.image(15)
        # continue reopens the same tip, leaving the delegator unchanged.
        self.call('private-tip',16,18)
        self.call('private-tip',17,19,model='gpt-6.2-sol')
        page=self.image()
        rows=page['ledger']
        self.assertEqual(sorted(r[9] for r in rows),[11,12,13,14,15,16,17])
        self.assertEqual(len({r[3] for r in rows}),1)
        self.assertEqual({r[4] for r in rows},{'rotina'})
        self.assertEqual({r[5] for r in rows},{'gpt-6.3-astra','gpt-6.2-sol'})
        self.assertTrue(all(r[6]=='assinatura' and r[8:14]==[1,r[9],2,3,4,1] for r in rows))
        actors={r[9]:a for r,a in zip(rows,page['actors'])}
        self.assertEqual({actors[n] for n in (12,13,16,17)},{actors[11]})
        self.assertEqual(len(set(actors.values())),3)
        for actor in actors.values():self.assertRegex(actor,r'^[a-f0-9]{32}$')
        self.assertEqual(set(first['actors']),set(page['actors']))
        self.assertEqual(page['labels'],[['principal',rows[0][3],'','Rotina','',3]])
        self.assertEqual({r[3] for r in page['details']},{rows[0][3]})
        self.assertEqual(self.image()['ledger'],rows)

    def test_adopted_worker_owns_new_delegation_without_reparenting_old_usage(self):
        self.fixture.start('codex',titles=True)
        self.session('private-original',1,source='cli',title='')
        self.session('private-adopted',2,'private-original',created='subagent',source='local',
                     config={'_delegate_from':'private-original','_chat_adopted':True})
        self.session('private-next',5,'private-adopted',config={'_delegate_from':'private-adopted'})
        self.call('private-original',11,3)
        self.call('private-adopted',12,4)
        self.call('private-next',13,6)
        page=self.image()
        data={r[9]:(r[3],actor) for r,actor in zip(page['ledger'],page['actors'])}
        self.assertNotEqual(data[11][0],data[12][0])
        self.assertEqual(data[12][0],data[13][0])
        self.assertIsNone(data[12][1]) # no adoption time in the row
        self.assertRegex(data[13][1],r'^[0-9a-f]{32}$')
        self.assertEqual([r[5] for r in page['labels'] if r[1]==data[12][0]],[1])

    def test_conflicting_counter_revokes_codex_evidence_even_without_delta(self):
        self.fixture.start('codex')
        self.session('private-root',1,source='cli')
        self.call('private-root',12,2)
        self.assertEqual(self.image(5)['ledger'][0][6],'assinatura')
        with closing(self.fixture.source()) as db,db:
            db.execute('update sessions set input_tokens=10')
        page=self.image(10)
        self.assertEqual(len(page['ledger']),1)
        self.assertEqual(page['ledger'][0][6],'não confirmado')
        with closing(b.database()) as c:
            self.assertEqual(c.execute('select ambiguous from reconciliation').fetchone(),(1,))
        self.call('private-root',2,12)
        self.assertEqual([r[6] for r in self.image(15)['ledger']],['não confirmado']*2)

    def test_incompatible_edges_are_not_new_children(self):
        self.fixture.start()
        self.session('private-chat',1,source='cli')
        self.session('private-foreign',1,source='cli',owner='other')
        cfg={'_delegate_from':'private-chat','_subagent_id':'sa-0-aaaaaaaa'}
        self.session('private-worker',2,'private-chat',config=cfg,closed=True)
        self.call('private-worker',10,2.5)
        for n,(parent,markers) in enumerate([
                ('private-chat',dict(cfg,_delegate_from='private-foreign')),
                ('private-chat',dict(cfg,_reset_from='private-chat')),
                ('private-chat',dict(cfg,_chat_adopted=True)),
                ('private-worker',dict(cfg,_branched_from='private-worker')),
                ('private-worker',dict(cfg,_subagent_id='sa-0-bbbbbbbb')),
                ('private-foreign',dict(cfg,_delegate_from='private-foreign')),
                (None,cfg),('private-chat',{'_delegate_from':123})],1):
            self.session(f'private-bad-{n}',5,parent,config=markers)
            self.call(f'private-bad-{n}',n,6)
        page=self.image()
        self.assertEqual(len({r[3] for r in page['ledger']}),9)
        self.assertEqual([r[9] for r,a in zip(page['ledger'],page['actors']) if a is not None],[10])
        self.assertEqual([r[-1] for r in page['labels']],[1])

    def test_message_copies_and_archive_only_segments(self):
        self.fixture.start()
        self.session('private-root',1,source='cli')
        cfg={'_delegate_from':'private-root','_subagent_id':'sa-0-aaaaaaaa'}
        self.session('private-first',4,'private-root',config=cfg,closed=True)
        self.session('private-tip',6,'private-first',config=cfg)
        self.session('private-sibling',6,'private-root',config=cfg)
        with closing(self.fixture.source()) as db, db:
            db.executemany("insert into messages(session_id,timestamp,role,content,message_uid) "
                           "values(?,?,'assistant','private-body',?)",[
                ('private-'+sid,self.cut+at,uid) for sid,at,uid in (
                    ('first',4,'private-uid'),('tip',4,'private-uid'),('tip',8,'private-next'),
                    ('tip',8,'private-next'),('tip',8,None),('tip',8,None),('sibling',8,'private-uid'))])
        page=self.image()
        self.assertEqual(page['ledger'],[])
        self.assertEqual(sum(r[-1] for r in page['archive']),5)
        self.assertEqual([r[-1] for r in page['labels']],[2])

    def test_metadata_and_bad_or_missing_origin(self):
        self.fixture.start(titles=True)
        self.session('private-chat',1,source='cli',title='Resumo sa-0-0123abcd')
        self.session('private-created',2,'private-chat',source='local',created='subagent')
        self.session('private-damaged',3,'private-chat')
        self.session('private-opaque',4,source='unknown')
        self.session('private-tag-only',5,'private-chat',source='cli',config={'_subagent_id':'sa-0-0123abcd'})
        with closing(self.fixture.source()) as db,db:
            db.execute("update sessions set model_config='{broken' where id='private-damaged'")
        for n,sid in enumerate(('chat','created','damaged','opaque','tag-only'),1):
            self.call('private-'+sid,n,10,model='gpt-6.3-astra-private-tenant')
        page=self.image()
        actors={r[9]:a for r,a in zip(page['ledger'],page['actors'])}
        self.assertEqual(actors[1],'')
        self.assertRegex(actors[2],r'^[a-f0-9]{32}$')
        self.assertEqual([actors[i] for i in (3,4,5)],[None]*3)
        self.assertEqual({r[5] for r in page['ledger']},{'outro'})
        self.assertEqual([(r[2],r[5]) for r in page['labels']],[('',1)])

    def test_reserved_child_first_call_in_same_second(self):
        self.fixture.start()
        self.session('private-chat',1,source='cli')
        self.session('private-child',2,'private-chat',config={'_delegate_from':'private-chat'})
        self.assertEqual(self.image(10)['ledger'],[])
        self.call('private-child',41,10.75)
        page=self.image()
        self.assertEqual([r[9] for r in page['ledger']],[41])
        self.assertRegex(page['actors'][0],r'^[a-f0-9]{32}$')
        self.assertEqual(self.image()['ledger'],page['ledger'])


if __name__=='__main__':unittest.main()
