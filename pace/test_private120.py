import unittest,sqlite3,gzip,json,time
import telemetry as t,bridge as b,signals_pace,estimates
import test_lineage211 as family_tests
import test_bridge_v2 as bridge_tests

class Private120(unittest.TestCase):
    def test_actors_and_compaction(self):
        f=family_tests.Lineage();self.addCleanup(f.doCleanups);f.setUp()
        f.add('root','local',None,-30,3000);f.sync(0)
        for name,parent,when in [('first','root',1),('sibling','root',2),('rotation','first',3),('nested','rotation',4)]:
            f.add(name,'subagent',parent,when,when*10)
        f.s.executescript('alter table sessions add column created_source;alter table sessions add column model_config;alter table sessions add column end_reason;')
        f.s.execute("update sessions set source='local',created_source='subagent',model_config=? where id<>'root' and id<>'nested'",(json.dumps({'_delegate_from':'root','_subagent_id':'abc'}),))
        f.s.execute("update sessions set end_reason='compression' where id='first'")
        r=f.sync(8);self.assertEqual(len(r['ledger']),4)
        a={x[9]:actor for x,actor in zip(r['ledger'],r['actors'])}
        self.assertEqual(a[10],a[30]);self.assertEqual(len(set(a.values())),3)
        self.assertEqual({x[3] for x in r['ledger']},{f.ident('root')})
        self.assertTrue(all(len(x)==17 for x in r['ledger']));self.assertEqual(r['labels'][0][5],3)
        self.assertTrue(all(len(x)==32 for x in a.values()))
        self.assertNotIn('private_goal',str(r));self.assertNotIn('five_hour',r)
    def test_inconsistent_counter_cannot_acquire_share(self):
        f=bridge_tests.V2();self.addCleanup(f.doCleanups);f.setUp();e=bridge_tests.E
        f.sync();f.session('bad',e+1,3,'')
        f.src.execute("insert into session_model_usage values('bad','test','openai-codex','subscription_included','main',?,?,1,30,0,0,0,0,'hidden')",(e+1,e+2))
        f.collect(e+5);r=f.sync()['ledger'];self.assertEqual(len(r),1)
        self.assertEqual(r[0][6],'não confirmado');self.assertIsNone(r[0][16])
    def test_signed_status(self):
        f=bridge_tests.V2();self.addCleanup(f.doCleanups);f.setUp()
        self.assertEqual(b.api(f.req('','status'))['bridge_version'],'1.5.12');f.dispatch.assert_not_called()
    def test_coarse_deadline_and_verified_reset(self):
        c=sqlite3.connect(':memory:');self.addCleanup(c.close);t.schema(c);signals_pace._schema(c)
        c.executescript("create table samples(t integer primary key,u,r);create table history(t,agent,id,kind,n);insert into pace_meta values('pace2','{}');")
        now=int(time.time());start=now-10800;deadline=start+500000
        for i in range(37):
            at=start+300*i
            left=at+((deadline-at)//3600)*3600
            c.execute('insert into samples values(?,?,?)',(at,i+10,left))
            c.execute("insert into signal_monitor(t,kind,resolution,available_at) values(?,'CHECK',3600,?)",(at,at))
        c.execute("insert into signal_monitor(t,kind,available_at) values(?,'CONSUMED_VERIFIED',?)",(start+3660,start+3660))
        _,pages=b.freeze(c,dict(epoch=start-1,collected=now),7)
        rows=[r for raw in pages.values() for r in json.loads(gzip.decompress(raw))['samples']]
        self.assertEqual(len(rows),37);self.assertEqual(len({r[2] for r in rows}),2)
        self.assertNotEqual(rows[12][2],rows[13][2]);self.assertTrue(all(at<r<=at+604800 for at,u,r in rows))
        self.assertFalse(any(x.left<=start+3660<=x.right for x in estimates._windows(c,start,now)))
        self.assertGreater(c.execute('select count(distinct r) from samples').fetchone()[0],2)
    def test_no_reset_credit_affects_other_ledger_fields(self):
        f=family_tests.Lineage();self.addCleanup(f.doCleanups);f.setUp();f.add('root','local',None,1,42)
        f.sync(5);f.c.execute('update ledger set pp=.25');r=f.sync(7)
        self.assertEqual(r['actors'],['']);self.assertEqual(r['ledger'][0][16],.25)
        self.assertEqual(r['ledger'][0][2],'default');self.assertEqual(len(r['sizes']),6)
