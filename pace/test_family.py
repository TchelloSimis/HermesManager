"""Offline lineage and identification regressions. Synthetic sources only."""
import sqlite3
import time
import unittest
import telemetry as t
import audit_attribution as audit
from test_lastro import SCHEMA,DAY

def ready(c):
    c.execute("insert into coverage values('default',?,1)",(DAY,))
    t.archive(c,{},b'fixture',DAY)


class Family(unittest.TestCase):
    def setUp(self):
        self.src=sqlite3.connect(':memory:');self.addCleanup(self.src.close)
        self.c=sqlite3.connect(':memory:');self.addCleanup(self.c.close)
        self.src.executescript(SCHEMA+'alter table sessions add column profile_name;')
        t.schema(self.c)
        self.c.executescript('create table samples(t,u,r);create table history(t,agent,id,kind,n);')
        ready(self.c)

    def add(self,sid,src,parent=None,name='default',end=DAY+600,model='gpt-6.3-astra'):
        self.src.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
            (sid,src,model,'openai-codex','subscription_included',parent,DAY,end,1,10,2,3,0,1,'PRIVATE',name))

    def capture(self):
        t.capture_profile(self.c,self.src,'default',b'fixture',DAY+200000,0)
        return t.image(self.c,'ledger-start')

    def test_nested_and_archive(self):
        self.add('ROOT','cron');self.add('CHILD','subagent','ROOT',model='gpt-6.2-sol')
        self.add('LEAF','subagent','CHILD',end=DAY+90000)
        self.capture()
        self.c.execute('insert into archive select ?,a,id,k,model,1 from ledger',(DAY,))
        reply=self.capture();rows=reply['ledger']
        self.assertEqual(len({r[3] for r in rows}),1)
        self.assertEqual({r[4] for r in rows},{'rotina'})
        self.assertEqual({r[5] for r in rows},{'gpt-6.2-sol','gpt-6.3-astra'})
        self.assertEqual(sum(r[9] for r in rows),30)
        self.assertEqual(sum(r[0]==0 for r in rows),1)
        self.assertEqual(self.c.execute('select count(distinct id),sum(delegated),count(parent) from ledger').fetchone(),(3,2,2))
        self.assertEqual(reply['archive'],[[DAY,'default',rows[0][3],'rotina','outro',3]])
        self.assertNotIn('PRIVATE',str(reply));self.assertNotIn('CHILD',str(list(self.c.iterdump())))
        self.src.execute("update sessions set parent_session_id='LEAF' where id='CHILD'")
        self.assertEqual(len({r[3] for r in self.capture()['ledger']}),3)

    def test_no_inferred_relations(self):
        self.add('GROUP','bot_room','OTHER');self.add('OTHER','bot_room');self.add('NORMAL','local','GROUP')
        self.add('FOREIGN','subagent','GROUP','paulo');self.add('ORPHAN','subagent','MISSING')
        self.add('SELF','subagent','SELF');self.add('X','subagent','Y');self.add('Y','subagent','X')
        self.add('INTO_CYCLE','subagent','X');self.add('LINK','subagent','GROUP')
        reply=self.capture(); rows=reply['ledger']
        self.assertEqual(len(rows),10);self.assertEqual(len({r[3] for r in rows}),9)
        self.assertEqual(self.c.execute("select count(*) from family where depth>0 and category='grupo'").fetchone(),(1,))
        self.assertEqual(sum(r[8] for r in rows),10)

    def test_mixed_cycle(self):
        self.add('NORMAL','bot_room','LOOP');self.add('LOOP','subagent','NORMAL')
        self.assertEqual(len({r[3] for r in self.capture()['ledger']}),2)

    def test_signed_resume_masks_old_estimates(self):
        from pathlib import Path
        import base64, tempfile, time
        from unittest.mock import patch
        from contextlib import closing
        import bridge as b
        with tempfile.TemporaryDirectory() as tmp,patch.object(b,'ROOT',Path(tmp)),patch.object(t,'PAGE',1):
            b.init();key=b.ec.generate_private_key(b.ec.SECP256R1())
            pk=base64.b64encode(key.public_key().public_bytes(b.serialization.Encoding.DER,b.serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
            self.add('NORMAL','local');self.add('CHILD','subagent','NORMAL')
            with closing(b.database()) as db,db:
                db.execute('insert into phone values(?)',(pk,))
                ready(db)
                t.capture_profile(db,self.src,'default',b'fixture',DAY+200000,0)
                db.execute('update ledger set pp=1')
                page=t.image(db,'ledger-start');job=page['next']
                self.assertEqual(page['ledger'][0][16],1.)
            stamp=int(time.time())
            sig=key.sign(f'sync:{stamp}:{job}:0'.encode(),b.ec.ECDSA(b.hashes.SHA256()))
            data=b.api(dict(op='sync',job=job,key=pk,stamp=stamp,cursor=0,sig=base64.b64encode(sig).decode()))
            self.assertEqual(data['pp_status'],'unattributed')
            self.assertEqual(data['ledger'][0][3],page['ledger'][0][3]);self.assertIsNone(data['ledger'][0][16])


class Identification(unittest.TestCase):
    def test_continuity(self):
        data=[(DAY+i,1+i//3600,DAY+100000) for i in range(0,86401,900)]
        self.assertEqual(audit.windows(data,86400),[audit.Block(DAY,0,24)])
        self.assertFalse(audit.windows(data[:20]+data[21:],86400))
        self.assertFalse(audit.windows(data[:-1]+[(DAY+86400,30,DAY+600000)],86400))
        self.assertFalse(audit.windows(data[:-1]+[(DAY+86400,0,DAY+100000)],86400))

    def test_unknown_other_and_delay(self):
        def row(root,origin,x,y):
            return (0,'unknown','a',root,'chat','gpt-6',origin,'principal',1,1000000,200000,30000000,0,300,x,y,None)
        data=[row('a',audit.SUB,DAY+1,DAY+30),row('a',audit.SUB,DAY+2,DAY+70),row('b',audit.OTHER,DAY+1,DAY+50)]
        points=[(DAY,1,DAY+9999),(DAY+300,2,DAY+9999)]
        self.assertEqual(audit.sole_owner(points,data),(1,1,1))
        data.append(row('c','não confirmado',DAY+1,DAY+3));self.assertEqual(audit.sole_owner(points,data),(1,0,0))
        data.append(row('d',audit.SUB,DAY+2,DAY+86500))
        groups,possible=audit.volumes(data,86400,0)
        self.assertEqual(audit.total(groups[DAY]),[2,2.,4.,6.]);self.assertEqual(len(possible[DAY]),3)
        self.assertNotIn(DAY,audit.volumes(data,86400,86400)[0])

    def test_nonnegative_and_abstention(self):
        w=audit.nnls([([1.,i],5.-i) for i in range(5)])
        self.assertEqual(w,[3.,0.])
        blocks=[audit.Block(DAY+i*86400,i//4,2.) for i in range(40)]
        stats,ranks=audit.evaluate(blocks,[],86400,0)
        self.assertEqual(stats['test'],28);self.assertFalse(stats['eligible']);self.assertFalse(ranks)
        self.assertEqual(stats['observed_pp'],stats['reserved_pp'])
