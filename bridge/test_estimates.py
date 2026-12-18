"""Synthetic V2: actual capture, calibration, signed snapshots, no network."""
from contextlib import closing
import json
import unittest
import estimates as est
import subprocess
import sys
import time
from unittest.mock import patch
from pathlib import Path

import bridge as b
import plan
import test_public


class Claude(unittest.TestCase):
    request = test_public.Public.request
    source = test_public.Public.source
    setup_state = test_public.Public.setup_state

    def setUp(self):
        test_public.Public.setUp(self)
        self.base = self.now - 10*3600
        self.cut = self.base - 100
        self.reset = self.now + 50000
        self.setup_state('anthropic')
        with patch.object(time,'time',return_value=self.cut):
            self.initial = b.api(self.request())
        with closing(self.source()) as db, db:
            db.executescript("""
                drop table sessions;
                create table sessions(id primary key, source, parent_session_id, started_at, model,
                    api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens);
                delete from messages;
                create table session_model_usage(session_id,model,billing_provider,billing_mode,
                    task,first_seen,last_seen,api_call_count,input_tokens,output_tokens,cache_read_tokens,
                    cache_write_tokens,reasoning_tokens,billing_base_url,actual_cost_usd,cost_status);
            """)
        self.sample(0,0)

    def sample(self,seconds,used,reset=None):
        with patch.object(time,'time',return_value=self.base+seconds):
            plan.store(self.root,'anthropic',used,reset or self.reset)

    def event(self,sid,at,model='claude-opus-5-5',tokens=250000,mode='subscription_included',
              provider='anthropic',url='https://api.anthropic.com',parent=None,end=None,wr=0):
        at += self.base
        counts=(1,tokens,0,0,wr,0)
        with closing(self.source()) as db, db:
            db.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?,?)',
                       (sid,'subagent' if parent else 'cli',parent,at,model,*counts))
            db.execute('insert into session_model_usage values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                       (sid,model,provider,mode,'',at,self.base+end if end else at,*counts,url,0,
                        'included' if mode=='subscription_included' else 'estimated'))

    def collect(self,seconds):
        with patch.object(time,'time',return_value=self.base+seconds):
            b.collect(b.sources())
            return b.api(self.request())

    def train(self,n=9,**kw):
        for i in range(n):
            self.event('a'+str(i),3600*i+60,**kw)
            self.event('b'+str(i),3600*i+120,'claude-sonnet-5.5',parent='a'+str(i),**kw)
            for j in range(1,5):self.sample(3600*i+900*j,1.5*(i+1))

    def test_wire(self):
        self.assertEqual(self.initial['pace2']['cost_model'],'claude-v1')
        self.train()
        self.event('x',32500,tokens=125000)
        self.event('y',32510,'claude-sonnet-5-5',parent='x')
        with patch.object(b.telemetry,'PAGE',4), patch.object(time,'time',return_value=self.base+32600):
            page=self.collect(32600)
            expected=page['pace2']
            self.assertEqual(expected,dict(cost_model='claude-v1',provider='anthropic',attempts=0,
                observed=0,estimate=85.5,estimated_at=self.base+32600,status='calibrado'))
            self.assertTrue(page['more'])
            self.sample(32600,99)
            b.collect(b.sources())
            rows=[]
            while True:
                self.assertEqual(page['pace2'],expected)
                rows.extend(page['ledger'])
                if not page['more']:break
                page=b.api(self.request(job=page['next']))
            self.assertEqual(len(rows),20)
            priced=[row for row in rows if row[16] is not None]
            self.assertEqual([r[16] for r in priced],[.5,.5])
            self.assertEqual(priced[0][3],priced[1][3])
            self.assertTrue(all(r[6]=='assinatura' for r in priced))
            current=b.api(self.request())['pace2']
            self.assertEqual(current['status'],'divergência')
            self.assertIsNone(current['estimate'])

    def test_stages_and_no_in_sample_credit(self):
        self.train(5)
        page=self.collect(18000)
        self.assertEqual(page['pace2']['status'],'coletando')
        self.assertTrue(all(r[16] is None for r in page['ledger']))
        self.event('next',18100)
        for j in range(1,5):self.sample(18000+j*900,8.5)
        self.assertEqual(self.collect(21600)['pace2']['status'],'validando')

    def test_quota_only(self):
        self.sample(300,12.8)
        page=self.collect(300)
        self.assertEqual(page['ledger'],[])
        self.assertEqual(page['pace2']['status'],'divergência')
        self.assertIsNone(page['pace2']['estimate'])

    def test_default_no_inference(self):
        self.train(mode='')
        self.event('tail',32500,mode=None)
        page=self.collect(32600)
        self.assertTrue(all(r[6]!='assinatura' and r[16] is None for r in page['ledger']))
        self.assertEqual(page['pace2']['status'],'dados parciais')
        self.assertIsNone(page['pace2']['estimate'])
        self.opt(False,'--confirm-native-subscription')

    def opt(self,ok,*args):
        proc=subprocess.run([sys.executable,'-IB',str(Path(__file__).with_name('estimates.py')),
                             '--state',str(self.root),*args],text=True,capture_output=True,timeout=10)
        self.assertEqual(proc.returncode,0 if ok else 2,proc.stderr)
        self.assertNotIn(str(self.root),proc.stderr+proc.stdout)

    def fresh(self,provider='anthropic'):
        self.root=self.root.parent/(provider+' private')
        self.setup_state(provider)

    def activate(self):
        with patch.object(time,'time',return_value=self.cut):
            self.assertEqual(b.api(self.request())['total'],0)
        self.sample(0,0)

    def test_opt_in(self):
        self.fresh()
        self.opt(False)
        self.opt(False,'--cache-write-ttl','30m')
        for _ in range(2):self.opt(True,'--confirm-native-subscription','--cache-write-ttl','5m')
        self.opt(False,'--confirm-native-subscription','--cache-write-ttl','1h')
        self.event('old',-200,mode='')
        self.activate()
        self.train(mode='')
        self.event('tail',32500,mode=None,tokens=50000,wr=10000)
        page=self.collect(32600)
        self.assertEqual(len(page['ledger']),19)
        self.assertEqual(page['pace2']['estimate'],86.25)
        self.assertEqual([r[16] for r in page['ledger'] if r[16] is not None],[.25])
        self.assertTrue(all(r[6]=='assinatura' for r in page['ledger']))
        self.opt(False,'--confirm-native-subscription','--cache-write-ttl','5m')
        with closing(self.source()) as db,db:
            db.execute("update session_model_usage set actual_cost_usd=0.01 where session_id='tail'")
        self.assertIsNone(self.collect(32601)['pace2']['estimate'])

    def test_non_claude(self):
        for provider in ('none','codex'):
            self.fresh(provider)
            self.opt(False,'--confirm-native-subscription')
            with patch.object(time,'time',return_value=self.cut):
                page=b.api(self.request())
                self.assertNotIn('cost_model',page['pace2'])
                self.assertEqual(page['pace2']['provider'],provider)

    def test_exclusions(self):
        self.fresh()
        self.opt(True,'--confirm-native-subscription')
        self.activate()
        for j,url in enumerate(('https://example.invalid','https://api.anthropic.com.example.invalid',
                                'https://api.anthropic.com@hidden.invalid','',None,'http://api.anthropic.com')):
            self.event('bad'+str(j),200,mode='',url=url)
        self.event('proxy',205,url='https://proxy.invalid')
        self.event('reseller',208,provider='openrouter')
        self.event('key',210,mode='api_key')
        self.event('paid',211,mode='')
        self.event('actual',212,mode='')
        self.event('app',213,mode='')
        self.event('session',214,mode='')
        self.event('bad-total',215,mode='')
        with closing(self.source()) as db,db:
            db.execute("update session_model_usage set actual_cost_usd=1 where session_id='paid'")
            db.execute("update session_model_usage set cost_status='actual' where session_id='actual'")
            db.execute("update sessions set source='unknown-app' where id='app'")
            db.execute("delete from session_model_usage where session_id='session'")
            db.execute("update sessions set input_tokens=100 where id='bad-total'")
        page=self.collect(300)
        self.assertEqual(len(page['ledger']),14)
        self.assertNotIn('hidden',json.dumps(page))
        self.assertTrue(all(r[6]!='assinatura' and r[16] is None for r in page['ledger']))

    def test_conflict_and_archive(self):
        self.train()
        self.event('tail',32500)
        self.event('external',32501,provider='openrouter')
        first=self.collect(32600)
        self.assertEqual(first['pace2']['estimate'],85.5)
        self.assertEqual([r[16] for r in first['ledger'] if r[6]=='outro provedor'],[None])
        with closing(self.source()) as db,db:
            db.execute("insert into messages values('a0',?,'assistant','hidden-body')",(self.base+32510,))
        page=self.collect(32601)
        self.assertEqual(page['pace2']['status'],'dados parciais')
        self.assertIsNone(page['pace2']['estimate'])
        self.assertTrue(all(r[16] is None for r in page['ledger']))

    def test_cross_block(self):
        self.train()
        self.event('crossing',32300,end=32500)
        page=self.collect(32600)
        self.assertEqual(page['pace2']['status'],'dados parciais')
        self.assertIsNone(page['pace2']['estimate'])

    def test_saturation_reset_and_expiry(self):
        self.train()
        self.event('x',32500)
        self.sample(32600,100)
        page=self.collect(32600)
        self.assertEqual(page['pace2']['status'],'dados parciais')
        self.assertIsNone(page['pace2']['estimate'])
        self.sample(32700,1,self.reset+50)
        self.event('y',32800)
        self.assertEqual(self.collect(32900)['pace2']['status'],'coletando')
        page=self.collect(33000+90*86400)
        self.assertEqual(page['ledger']+page['samples'],[])
        with closing(b.database()) as c:
            self.assertFalse(c.execute('select 1 from claude_rows').fetchone())
            self.assertFalse(c.execute('select 1 from claude_gaps').fetchone())

    def test_stale(self):
        self.train()
        self.event('tail',32500)
        page=self.collect(33301)
        self.assertEqual(page['pace2']['status'],'dados parciais')
        self.assertIsNone(page['pace2']['estimate'])

    def test_lossy_alias_not_priced(self):
        self.train()
        self.event('bad',32500,'claude-opus-5-5-20200101')
        self.assertEqual(self.collect(32600)['pace2']['status'],'dados parciais')

    def test_repeated_counters_and_time_holdout(self):
        self.event('same',100)
        for i in range(10):
            if i:
                with closing(self.source()) as db,db:
                    db.execute('update session_model_usage set last_seen=?',(self.base+3600*i+100,))
                    for table in ('sessions','session_model_usage'):
                        db.execute('update '+table+' set input_tokens=input_tokens+250000, api_call_count=api_call_count+1')
            self.collect(3600*i+300)
            for j in range(1,5):self.sample(3600*i+900*j,i+1)
        page=self.collect(36000)
        self.assertEqual(len(page['ledger']),10)
        self.assertEqual([r[16] for r in page['ledger']],[None]*9+[1.0])
        self.assertIsNone(page['pace2']['estimate'])
        self.assertEqual(page['ledger'],self.collect(36000)['ledger'])

    def test_changed_renewal(self):
        self.train()
        self.sample(32500,13.5,self.reset+1)
        self.event('x',32510)
        self.assertEqual(self.collect(32600)['pace2']['status'],'coletando')

    def test_unknown_write_ttl(self):
        self.train()
        self.event('bad',32500,wr=1)
        self.assertEqual(self.collect(32600)['pace2']['status'],'dados parciais')

    def test_held_out_errors(self):
        self.train(6)
        for i in range(6,9):
            self.event('jump'+str(i),i*3600+100)
            for j in range(1,5):self.sample(i*3600+j*900,9+6*(i-5))
        self.event('tail',32500)
        page=self.collect(32600)
        self.assertEqual(page['pace2']['status'],'divergência')
        self.assertIsNone(page['pace2']['estimate'])
        self.assertTrue(all(r[16] is None for r in page['ledger']))


class Rates(unittest.TestCase):
    def test_cache_reasoning(self):
        self.assertEqual(est._cost('anthropic/claude-opus-5.5',1000000,1000000,1000000,1000000,
                                  reason=500000,ttl='5m'),29.2)
        self.assertEqual(est._cost('claude-sonnet-5-5',1000000,1000000,1000000,1000000,ttl='1h'),16.1)
        for bad in (True,None,-1,1.2):self.assertIsNone(est._cost('claude-sonnet-5',bad,0,0,0))
        self.assertIsNone(est._cost('claude-sonnet-5',1,0,0,1))
        self.assertIsNone(est._cost('claude-sonnet-5',1,0,0,0,reason=2))

    def test_haiku_tier(self):
        self.assertEqual(est._cost('claude-haiku-5-5',100000,0,0,0),.01)
        self.assertAlmostEqual(est._cost('claude-haiku-5-5',100000,1,0,0),.05000005)
        self.assertIsNone(est._cost('claude-haiku-5-5',100000,0,0,1,ttl='1h',calls=2))

    def test_aliases(self):
        for model,weight in [('opus-4-20250514',15),('opus-4-1-20250805',15),('opus-4-5-20251101',5),
              ('haiku-4-5-20251001',1),('sonnet-4-5-20250929',3),('sonnet-4-20250514',3),
              ('opus-4.6',5),('opus-4-7',5),('opus-4-8',5),('sonnet-4-6',3),('opus-5',5),('sonnet-5',2),
              ('fable-5-2',8),('mythos-5-1',10)]:
            self.assertEqual(est._cost('claude-'+model,1000000,0,0,0),weight)
        for model in ('opus-5-latest','opus-4-5-19990909','opus-5-5-fast','sonnet-5-6','haiku-5','unknown'):
            self.assertIsNone(est.canonical('claude-'+model))
