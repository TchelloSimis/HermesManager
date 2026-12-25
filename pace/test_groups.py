"""Synthetic concurrent work; no service or profile access."""
import gzip
import json
import sqlite3
import unittest

import bridge
import telemetry


class Groups(unittest.TestCase):
    start = 1800000000
    loads = [1, 2, 1, 1, 2, 1, 2, 1, 2, 1, 2, 1]

    def setUp(self):
        self.c = sqlite3.connect(':memory:')
        self.addCleanup(self.c.close)
        telemetry.schema(self.c)
        self.c.executescript("""create table samples(t integer primary key,u real,r integer);
            create table history(t,agent,id,kind,n);
            insert into pace_meta values('provider','codex'),('pace2','{"provider":"codex"}');""")

    def seed(self, n=12, *, short=False, two=False, collinear=False):
        step = 3 if short else 24
        self.last = self.start+n*step*300
        self.c.execute("insert into coverage values('default',?,1)", (self.last,))
        self.c.execute("insert into pace_meta values('last_good',?)", (self.last,))
        used = 0
        table = 'five_hour' if short else 'samples'
        end = self.start+(18000 if short else 604800)
        self.c.execute('insert into '+table+' values(?,?,?)', (self.start,used,end))
        for i,x in enumerate(self.loads[:n]):
            t = self.start+i*step*300
            z = x if collinear else (1,1,2)[i%3]
            for k in range(1,step+1):
                if k == step:
                    used += x+2*z if two else x
                self.c.execute('insert into '+table+' values(?,?,?)', (t+k*300,used,end))
            for j in range(2):
                model = 'o3' if two and j else 'gpt-6.3-astra'
                tokens = (x,z)[j]*1000 if two else x*(400,600)[j]
                sid = str(2*i+j+1)
                self.c.execute("""insert into ledger values(?,'hour','default',?,'chat',?,'assinatura',
                    'principal',2,?,0,0,0,0,?,?,null,?,'openai-codex','principal',null,0)""",
                    (t+10,sid,model,tokens,t+10,t+step*300-1,'route-'+sid))

    def image(self, short=False, isolated=False):
        self.c.execute('pragma query_only=on')
        _, pages = bridge.freeze(self.c,dict(epoch=self.start-1,collected=self.last),7)
        self.c.execute('pragma query_only=off')
        data = [json.loads(gzip.decompress(v)) for _,v in sorted(pages.items())]
        self.assertTrue(all('attribution_v2' not in page for page in data[1:]))
        self.assertEqual('calibration' in data[0],isolated)
        status, = data[0]['attribution_v2']
        points = [pp for page in data for pp in (page.get('short_pp',[None]*len(page['ledger']))
                  if short else [row[16] for row in page['ledger']])]
        return status,points

    def test_holdout_and_frozen_predictions(self):
        self.seed()
        status,points = self.image()
        self.assertEqual(status,['week','active',6,6,3,0,0,True])
        self.assertEqual(points[:18],[None]*18)
        self.assertEqual(points[18:],[.4,.6,.8,1.2,.4,.6])
        self.c.execute('update samples set u=u+.1 where t=?',(self.last,))
        self.assertEqual(self.image()[1],points)
        self.c.execute('update samples set u=u+3 where t=?',(self.last,))
        status,changed = self.image()
        self.assertEqual(status[1],'unstable')
        self.assertEqual(status[6],1)
        self.assertEqual(changed,points[:-2]+[None,None])

    def test_multimodel_not_a_split(self):
        self.seed(two=True)
        status,points = self.image()
        self.assertTrue(status[-1])
        self.assertAlmostEqual(points[18],1)
        self.assertAlmostEqual(points[19],2)

    def test_unidentified(self):
        self.seed(two=True,collinear=True)
        status,points = self.image()
        self.assertEqual(status[1],'unidentified')
        self.assertFalse(any(points))

    def test_no_holdout_no_points(self):
        self.seed(8)
        status,points = self.image()
        self.assertEqual(status[1:4],['validating',6,2])
        self.assertFalse(any(points))

    def test_local_conflicts_and_missing_coverage(self):
        self.seed()
        self.c.execute("update ledger set origin='não confirmado' where rowid=1")
        self.c.execute("insert into reconciliation(agent,stamp,ambiguous,totals) values('default',?,1,'[]')",(self.last,))
        status,points = self.image()
        self.assertTrue(status[-1])
        self.assertFalse(any(points[:20]))
        self.assertTrue(all(points[20:]))
        self.assertEqual(status[5],1)
        self.c.execute('update coverage set ok=0')
        status,points = self.image()
        self.assertEqual(status[1],'coverage')
        self.assertFalse(any(points))

    def test_prompt_suggestion_capture(self):
        src = sqlite3.connect(':memory:')
        self.addCleanup(src.close)
        src.executescript("""create table sessions(id primary key,source,started_at,model,
                api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens);
            create table session_model_usage(session_id,model,billing_provider,billing_mode,task,
                first_seen,last_seen,api_call_count,input_tokens,output_tokens,cache_read_tokens,
                cache_write_tokens,reasoning_tokens);""")
        src.execute("insert into sessions values('s','cli',?,'o3',1,100,0,0,0,0)",(self.start,))
        for task,tokens in [('main',100),('prompt_suggestion',3)]:
            src.execute("""insert into session_model_usage values('s','o3','openai-codex',
                'subscription_included',?,?,?,1,?,0,0,0,0)""",(task,self.start,self.start,tokens))
        for stamp in (self.start+1,self.start+2):
            telemetry.capture_v2(self.c,src,'default',b'fixture',stamp,self.start-1)
        self.assertEqual(self.c.execute('select ambiguous from reconciliation').fetchone(),(0,))
        self.assertEqual(self.c.execute('select task,operation,inp,origin from ledger order by inp').fetchall(),
            [('auxiliar','prompt_suggestion',3,'assinatura'),('principal','principal',100,'assinatura')])

    def test_rounded_meter_with_flat_blocks(self):
        # Fifteen one-point steps over 30 hours, without a single isolated row.
        self.loads = [0,2,1]*5
        self.seed(15)
        for i,x in enumerate(self.loads):
            t = self.start+i*7200
            self.c.execute('update samples set u=u+1 where t>? and t<? and ?=2',(t+3300,t+7200,x))
            self.c.execute('update ledger set inp=case when rowid%2=0 then ? else ? end where first_at=?',
                           ((x*8+2)*60,(x*8+2)*40,t+10))
        status,points = self.image()
        self.assertTrue(status[-1])
        self.assertEqual(status[4],4)
        self.assertFalse(any(points[:18]))
        self.assertFalse(any(points[18:20]))
        self.assertTrue(all(points[20:24]))
        self.assertNotEqual(sum(points[20:22]),2)

    def test_constant_control_and_weak_activity(self):
        self.loads = [1]*12
        self.seed()
        status,points = self.image()
        self.assertEqual(status[1],'insufficient')
        self.assertFalse(any(points))
        self.c.execute('delete from ledger')
        self.c.execute('update samples set u=0')
        self.assertEqual(self.image()[0][1],'no_activity')

    def test_gap_reset_and_unexplained_archive(self):
        self.seed()
        self.c.execute("insert into archive values(?,'principal','elsewhere','chat','o3',1)",(self.last-1,))
        status,points = self.image()
        self.assertEqual(status[1],'coverage')
        self.assertFalse(any(points[-2:]))
        self.c.execute('delete from archive')
        self.c.execute('delete from samples where t between ? and ?', (self.last-900,self.last-300))
        self.assertFalse(any(self.image()[1][-2:]))
        self.c.execute('update samples set r=r+10 where t>?',(self.start+5*7200,))
        self.assertFalse(any(self.image()[1]))

    def test_unknown_payment_and_unsupported_operation(self):
        self.seed()
        for change,reason in [("origin='não confirmado'",'ambiguous'),
                              ("origin='assinatura',operation='auxiliar'",'unidentified')]:
            self.c.execute('update ledger set '+change+' where rowid=24')
            status,points = self.image()
            self.assertEqual(status[1],reason)
            self.assertFalse(any(points[-2:]))
            self.assertTrue(all(points[-4:-2]))

    def test_isolated_prompt_never_disclosed_as_legacy_trial(self):
        self.seed()
        self.c.execute("update ledger set first_at=last_at,operation='prompt_suggestion',task='auxiliar'")
        self.c.execute('delete from ledger where rowid%2=0')
        self.c.execute('update samples set u=0 where t<?',(self.last,))
        self.image()  # also asserts no calibration key

    def test_no_supplement_to_partially_priced_block(self):
        self.seed()
        # Ten fine intervals at the end form a validated isolated trial;
        # the same two-hour block also satisfies the concurrent predictor.
        t = self.last-7200
        self.c.execute('delete from ledger where first_at>?',(t,))
        for i,x in enumerate([1,2,1,2,1,2,1,2,1,2],1):
            at=t+i*300
            self.c.execute('update samples set u=u+? where t>=?',(x,at))
            self.c.execute("""insert into ledger values(?,'hour','principal',?,'chat','gpt-6.3-astra',
                'assinatura','principal',1,?,0,0,0,0,?,?,null,?,'openai-codex','principal',null,0)""",
                (at,str(i),x*1000,at-2,at-1,'r'+str(i)))
        self.c.execute('update samples set u=u-1 where t=?',(self.last,))
        self.c.execute('update ledger set pp=42')
        _,points = self.image(isolated=True)
        self.assertEqual(points[-10:],[None]*9+[2.0])
        self.assertNotIn(42,points)

    def test_legacy_balance_cannot_authorize_shares_after_renewal(self):
        import estimates
        self.seed()
        self.c.execute('update ledger set inp=150000')
        self.c.execute('update samples set u=(t-?+3599)/3600',(self.start,))
        self.c.execute('update samples set r=r+7200,u=0 where t=?',(self.last,))
        self.c.execute("update coverage set t=?",(self.last+60,))
        self.c.execute("""insert into ledger(t,first_at,last_at,origin,provider,model,inp,rd,wr,outp,reason,calls)
            values(?,?,?,'assinatura','openai-codex','gpt-6.3-astra',30000,0,0,0,0,1)""",
            (self.last,self.last+5,self.last+5))
        self.c.execute('update ledger set last_at=first_at where first_at<?',(self.last,))
        self.c.execute('update ledger set first_at=first_at+3600,last_at=last_at+3600 where rowid%2=0')
        self.assertAlmostEqual(estimates.update(self.c,self.start-1,self.last+60)['estimate'],99.8)
        self.assertIsNone(self.c.execute('select pp from ledger order by rowid desc limit 1').fetchone()[0])
        self.assertTrue(self.c.execute('select count(pp)>0 from ledger').fetchone()[0])
