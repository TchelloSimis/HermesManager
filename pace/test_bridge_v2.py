"""Offline only: no listener, systemd, live profiles or credentials."""
import base64, json, os, sqlite3, sys, tempfile, unittest, uuid
from contextlib import closing
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
import bridge as b
import telemetry as t
from test_lastro import SCHEMA

E=1700000000
DAY=86400

class V2(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory(dir=os.environ['TMPDIR']); self.addCleanup(tmp.cleanup)
        home=Path(tmp.name)
        self.enterContext(patch.multiple(b,HOME=home,ROOT=home/'.local/state/hermes-pace',LOG=home/'Desktop/Codex Auto Reset.log',ENABLE=True))
        self.clock=self.enterContext(patch.object(b.time,'time',return_value=E))
        self.enterContext(patch.dict(sys.modules,estimates=SimpleNamespace(update=self.update),gateway_activity=SimpleNamespace(workload=lambda:0)))
        self.enterContext(patch.object(b,'state',return_value=('active','one')))
        self.dispatch=self.enterContext(patch.object(b,'dispatch'))
        b.init(); self.c=self.enterContext(closing(b.database()))
        self.pk=b.ec.generate_private_key(b.ec.SECP256R1())
        self.key=base64.b64encode(self.pk.public_key().public_bytes(b.serialization.Encoding.DER,b.serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
        (b.ROOT/'token').write_text('test'); b.api(dict(op='pair',key=self.key,token='test'))
        self.path=home/'profile.db'; self.profiles={'default':self.path}
        self.src=self.enterContext(closing(sqlite3.connect(self.path))); self.src.executescript(SCHEMA)

    def update(self,c,epoch,stamp):
        assert c.in_transaction and epoch==E
        c.execute("update ledger set pp=0.125 where origin='assinatura'")
        n,at=c.execute('select count(*),max(received) from signal_attempt').fetchone()
        return dict(attempts=n,observed=int(at or 0),estimate=None,estimated_at=0,status='teste')

    def req(self,job='v2-start',op='sync'):
        stamp=self.clock.return_value
        sig=self.pk.sign(f'{op}:{stamp}:{job}:0'.encode(),b.ec.ECDSA(b.hashes.SHA256()))
        return dict(op=op,key=self.key,stamp=stamp,cursor=0,job=job,sig=base64.b64encode(sig).decode())

    def sync(self,job='v2-start'):return b.api(self.req(job))
    def collect(self,at):
        self.src.commit(); self.clock.return_value=at; b.collect(self.profiles)

    def test_signed_cut(self):
        job=str(uuid.uuid4()); self.assertEqual(b.api(self.req(job,'restart'))['job'],'waiting')
        self.c.execute('insert into samples values(?,?,?)',(E-10,51,E+100)); self.c.commit()
        self.collect(E); self.assertTrue(self.sync('labels-start')['samples'])
        with self.assertRaises(Exception): b.api(dict(self.req(),job='bad'))
        with self.assertRaises(Exception): b.api(dict(self.req(),sig='AA=='))
        self.assertIsNone(self.c.execute("select v from pace_meta where k='epoch'").fetchone())
        r=self.sync(); self.assertEqual((r['protocol'],r['epoch'],r['collected'],r['sizes'],r['total'],r['next']),(2,E,E,[0]*6,0,''))
        b.init(); self.clock.return_value=E+1; self.assertEqual(self.sync()['epoch'],E)
        for j in ('','labels-start','ledger-start','detail-0'):
            with self.assertRaises(PermissionError): self.sync(j)
        self.assertEqual(b.api(self.req(job,'restart'))['job'],'waiting'); self.dispatch.assert_called_once()
        self.assertEqual(b.api(self.req(job,'status'))['work_count'],0)

    def session(self,sid,start,n,title):
        self.src.execute("insert into sessions values(?,'cron','test','openai-codex','subscription_included',null,?,null,1,?,0,0,0,0,?)",(sid,start,n,title))

    def test_boundary_replay_and_expiry(self):
        from test_signals import line
        self.session('old',E-100,300,'OLD TITLE')
        self.src.execute("insert into session_model_usage values('old','test','openai-codex','subscription_included','main',?,?,1,300,0,0,0,0,'hidden')",(E-99,E-1))
        b.LOG.parent.mkdir(); b.LOG.write_text(line(-10)+line(0)+line(3))
        self.sync(); self.collect(E)
        self.session('new',E+5,20,'New title')
        self.src.executemany("insert into messages(session_id,role,timestamp,content) values('old','assistant',?,'hidden')",[(E-1,),(E,),(E+5,)])
        self.src.execute("update session_model_usage set last_seen=?,api_call_count=2,input_tokens=330",(E+6,))
        self.src.execute("update sessions set api_call_count=2,input_tokens=330 where id='old'")
        self.collect(E+7); r=self.sync()
        self.assertEqual(sorted(x[9] for x in r['ledger']),[20,30])
        self.assertTrue(all(x[14]>E and x[16]==.125 for x in r['ledger']))
        self.assertEqual(sorted(x[2] for x in r['labels']),['New title','OLD TITLE'])
        self.assertEqual([x[5] for x in r['archive']],[1]); self.assertEqual([x[0] for x in r['samples']],[E+3])
        self.assertNotIn('hidden',json.dumps(r))
        self.src.execute('delete from messages'); self.src.execute('update session_model_usage set input_tokens=2')
        self.collect(E+8); self.src.execute('update session_model_usage set input_tokens=330'); self.collect(E+9)
        self.assertEqual(self.sync()['ledger'],r['ledger']); self.assertEqual(self.sync()['archive'],r['archive'])
        self.path.rename(self.path.with_suffix('.off')); self.collect(E+10); self.assertTrue(self.sync()['pending'])
        self.path.with_suffix('.off').rename(self.path); self.collect(E+12)
        self.assertEqual(self.sync()['ledger'],r['ledger'])
        for elapsed in (90*DAY+20,90*DAY+25):
            self.collect(E+elapsed); self.assertEqual(self.sync()['sizes'],[0]*6)

    def test_rollback_and_frozen_pages(self):
        self.c.execute('insert into samples values(?,?,?)',(E-1,5,E+20)); self.c.commit()
        b.activate(self.c,E); self.c.rollback(); self.assertEqual(t.epoch(self.c),0)
        self.assertEqual(self.c.execute('select count(*) from samples').fetchone()[0],1)
        self.sync(); self.session('new',E+1,15,'Title'); self.collect(E+5)
        with patch.object(t,'PAGE',1):
            first=self.sync(); self.assertTrue(first['more']); self.assertEqual(first['sizes'],[0,0,0,0,1,1])
            self.collect(E+10); b.init(); second=self.sync(first['next'])
            for k in ('protocol','pace2','collected','epoch','image','total','sizes'):self.assertEqual(first[k],second[k])
            self.assertEqual(second['next'],''); self.assertEqual(second['offset'],1)
            self.clock.return_value+=601; self.assertTrue(self.sync(first['next'])['expired'])

    def test_estimator_failure(self):
        self.sync(); self.session('new',E+1,15,'Title')
        def bad(c,*args):
            c.execute('update ledger set pp=90'); raise ValueError('sensitive')
        with patch.object(sys.modules['estimates'],'update',bad),patch('sys.stderr') as err:
            self.collect(E+5); self.assertIn('ValueError',str(err.write.call_args_list)); self.assertNotIn('sensitive',str(err.write.call_args_list))
        page=self.sync(); self.assertEqual(page['pace2']['status'],'indisponível'); self.assertIsNone(page['ledger'][0][16])

    def test_hooks(self):
        import pace_observer as obs
        self.sync(); salt=obs.prepare(b.ROOT); self.clock.return_value=E+6
        events=[obs.event(kind,dict(started_at=start,api_request_id=str(i)),salt) for i,(kind,start) in enumerate([
            ('post_api_request',E-1),('post_api_request',E),('post_api_request',E+2),('api_request_error',E+3)])]
        obs.record(b.ROOT/obs.FILE,events,0)
        self.collect(E+9); self.assertEqual(self.sync()['pace2']['attempts'],2)
        for days,n in [(8,1),(91,0)]:
            self.c.execute('delete from signal_meta'); self.c.commit()
            self.collect(E+days*DAY); self.assertEqual(self.sync()['pace2']['attempts'],n)

    def test_prior_cursor_and_real_estimator(self):
        from test_signals import line
        import importlib
        del sys.modules['estimates']
        importlib.import_module('estimates')
        b.LOG.parent.mkdir(); b.LOG.write_text(line(-60)+line(-30))
        self.collect(E)
        with patch.object(t,'PAGE',1):old=self.sync('labels-start')['next']
        self.assertTrue(old); page=self.sync(); self.assertTrue(self.sync(old)['expired'])
        self.assertEqual(page['total'],0); self.assertIsNone(page['pace2']['estimate'])
        b.LOG.write_text(line(-60)+line(1,used='63.5'))
        self.collect(E+10); page=self.sync()
        self.assertEqual([r[1] for r in page['samples']],[63.5]); self.assertNotEqual(page['pace2']['status'],'indisponível')
        self.assertEqual(self.c.execute('pragma integrity_check').fetchone(),('ok',))

    def test_crossing_zero_and_old_profile(self):
        self.session('ongoing',E-20,0,'old')
        self.src.execute('update sessions set api_call_count=0'); self.sync(); self.collect(E+10)
        self.src.execute('update sessions set input_tokens=42,api_call_count=1'); self.collect(E+15)
        self.assertEqual([r[9] for r in self.sync()['ledger']],[42])
        self.src.execute('update sessions set input_tokens=15'); self.collect(E+20)
        self.src.execute('update sessions set input_tokens=45'); self.collect(E+30)
        self.assertEqual([r[9] for r in self.sync()['ledger']],[42,3]); self.assertEqual([x[2] for x in self.sync()['labels']],['old'])
        with self.assertRaises(ValueError):self.collect(E+25)

    def test_disappearing_breakdown_does_not_double_charge(self):
        self.sync(); self.session('changing',E+1,10,'New')
        self.collect(E+2)
        sql="insert into session_model_usage values('changing','test','openai-codex','subscription_included','main',?,?,?, ?,0,0,0,0,'hidden')"
        self.src.execute(sql,(E+1,E+1,1,10)); self.collect(E+3)
        self.src.execute('update sessions set input_tokens=15,api_call_count=2')
        self.src.execute('update session_model_usage set input_tokens=15,api_call_count=2,last_seen=?',(E+4,)); self.collect(E+5)
        self.src.execute('delete from session_model_usage'); self.collect(E+6)
        self.src.execute(sql,(E+1,E+4,2,15)); self.collect(E+7)
        self.assertEqual(sum(r[9] for r in self.sync()['ledger']),15)

if __name__=='__main__':unittest.main()
