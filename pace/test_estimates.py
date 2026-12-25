"""Offline: only synthetic observations, in-memory SQLite, no profiles."""
import sqlite3
import unittest

import estimates as e
import signals_pace
import telemetry

T = 1800000000
H = 3600


class Estimator(unittest.TestCase):
    def setUp(self):
        self.c = sqlite3.connect(':memory:')
        self.addCleanup(self.c.close)
        telemetry.schema(self.c)
        signals_pace._schema(self.c)
        self.c.execute('create table samples(t integer primary key,u real,r integer)')
        self.c.execute('begin')

    def sample(self, t, used, reset=T+7*86400):
        self.c.execute('insert into samples values(?,?,?)', (t, used, reset))

    def row(self, t, tokens=100000, model='gpt-6.2-astra', origin='assinatura', start=None):
        return self.c.execute('''insert into ledger(t,first_at,last_at,origin,provider,model,inp,rd,wr,outp,reason,calls)
            values(?,?,?,?,?,?,?,0,0,0,0,1)''', (t//H*H, start or t, t, origin, 'openai-codex', model, tokens)).lastrowid

    def pp(self, key):
        return self.c.execute('select pp from ledger where rowid=?', (key,)).fetchone()[0]

    def history(self, hours=12):
        self.sample(T, 10)
        for i in range(hours):
            self.row(T+i*H+100)
            for j in range(1, 5):
                self.sample(T+i*H+j*900, 11+i)
        return T+hours*H

    def test_empty_attempt_cut_and_owner_transaction(self):
        self.assertEqual(e.update(self.c,T,T), dict(attempts=0, observed=0, estimate=None,
                         estimated_at=0, status='sem leitura'))
        for i, (at,start) in enumerate([(-1,-2),(2,-1),(3.5,1),(4,None),(6,5)]):
            self.c.execute('insert into signal_attempt(uid,received,started,available_at) values(?,?,?,?)',
                           (str(i),T+at,None if start is None else T+start,int(T+at)))
        result = e.update(self.c,T,T+5)
        self.assertEqual((result['attempts'],result['observed']), (2,T+4))
        self.assertTrue(self.c.in_transaction)
        self.c.rollback()
        self.assertEqual(self.c.execute('select count(*) from signal_attempt').fetchone()[0],0)

    def test_rates(self):
        self.assertAlmostEqual(e._cost('openai/gpt-6.3-astra-900k',10**6,10**6,10**6,0),48.4/3)
        self.assertAlmostEqual(e._cost('gpt-6.2-astra',10**6,10**6,10**6,0),48.4)
        self.assertAlmostEqual(e._cost('gpt-6.1-terra',0,10**6,0,0),.05)
        for values in [('unknown',1,2,3,0),('gpt-6-sol',1,-1,3,0),('gpt-6-sol',1,2,3,4),('gpt-6-sol',None,2,3,0)]:
            self.assertIsNone(e._cost(*values))

    def test_no_early_fit_and_no_replay_before_cut(self):
        t = self.history(6)
        key = self.row(t+2)
        self.assertIsNone(e.update(self.c,T,t+5)['estimate'])
        self.assertIsNone(self.pp(key))
        self.c.execute('update ledger set pp=25')
        self.assertIsNone(e.update(self.c,t,t+5)['estimate'])
        self.assertIsNone(self.pp(key))
        self.assertEqual(self.c.execute('select count(pp) from ledger').fetchone()[0],0)

    def test_walk_forward_decimal_not_normalized_and_repeat(self):
        t = self.history()
        a = self.row(t+1,12000)
        b = self.row(t+2,12000,'gpt-6.3-astra')
        other = self.row(t+3,origin='outro provedor')
        self.c.execute('update ledger set reason=1234 where rowid=?',(a,))
        m = e.update(self.c,T,t+10)
        self.assertAlmostEqual(m['estimate'],77.84)
        self.assertEqual(m['estimated_at'],t+10)
        self.assertAlmostEqual(self.pp(a),.12)
        self.assertAlmostEqual(self.pp(b),.04)
        self.assertIsNone(self.pp(other))
        self.assertIsNone(self.pp(1))
        self.assertEqual(e.update(self.c,T,t+10),m)
        self.sample(t+100,22)
        self.assertAlmostEqual(e.update(self.c,T,t+100)['estimate'],77.84)
        self.sample(t+200,23)
        self.row(t+210,25000)
        self.assertAlmostEqual(e.update(self.c,T,t+220)['estimate'],76.75)

    def test_conflict_and_profile_failure(self):
        t = self.history()
        k = self.row(t+5,10000)
        self.sample(t+10,30)
        self.assertIsNone(e.update(self.c,T,t+10)['estimate'])
        self.assertIsNone(self.pp(k))
        self.c.execute('delete from samples where t>?',(t,))
        self.c.execute('insert into coverage values(?,?,0)',('test',t))
        self.assertIsNone(e.update(self.c,T,t+10)['estimate'])
        self.assertEqual(self.c.execute('select count(pp) from ledger').fetchone()[0],0)

    def test_unknown_overlap_or_origin_is_not_shared(self):
        t = self.history()
        k = self.row(t+5)
        for kw in [dict(start=t-2),dict(model='unknown'),dict(origin='não confirmado')]:
            with self.subTest(kw=kw):
                bad = self.row(t+6,**kw)
                self.assertIsNone(e.update(self.c,T,t+7)['estimate'])
                self.assertIsNone(self.pp(k))
                self.assertIsNone(self.pp(bad))
                self.c.execute('delete from ledger where rowid=?',(bad,))

    def test_stale_reset_and_saturation(self):
        t = self.history()
        k = self.row(t+1)
        self.assertIsNone(e.update(self.c,T,t+1800)['estimate'])
        self.assertIsNone(self.pp(k))
        self.sample(t+100,0,t+7*86400)
        self.row(t+120,10000)
        self.assertAlmostEqual(e.update(self.c,T,t+150)['estimate'],99.9)
        self.assertIsNone(self.pp(k))
        self.sample(t+200,100,t+7*86400)
        self.assertIsNone(e.update(self.c,T,t+200)['estimate'])

    def test_progressive_validation_suspends_on_drift(self):
        t = self.history()
        for i in range(4):
            self.row(t+i*H+10)
            for j in range(1,5):
                self.sample(t+i*H+900*j,22+5*(i+1))
        k = self.row(t+4*H+1)
        self.assertIsNone(e.update(self.c,T,t+4*H+5)['estimate'])
        self.assertIsNone(self.pp(k))

    def test_window_expires_without_carrying_scale_or_attempts(self):
        t = self.history()
        self.c.execute('insert into signal_attempt(uid,received,available_at) values(?,?,?)',('old',t,t))
        next_t = t+91*86400
        self.sample(next_t,55,next_t+86400)
        key = self.row(next_t+1,1000)
        m = e.update(self.c,T,next_t+10)
        self.assertEqual((m['attempts'],m['observed'],m['status']),(0,0,'coletando'))
        self.assertIsNone(m['estimate'])
        self.assertIsNone(self.pp(key))

    def test_quantized_mixed_activity_and_unexplained_residual(self):
        usage = 3.0
        self.sample(T,3)
        for i, amount in enumerate([.4,1.6,2,.4,1.6,2]*3):
            self.row(T+i*H+60,round(amount*100000))
            usage += amount
            for j in range(1,5):
                self.sample(T+i*H+900*j,round(usage))
        t = T+18*H
        key = self.row(t+1,60000)
        self.sample(t+100,round(usage)+1)
        m = e.update(self.c,T,t+105)
        self.assertEqual(m['status'],'calibrado')
        self.assertTrue(.5 < self.pp(key) < .8)
        self.assertIsNone(m['estimate'])  # no new delta after the changed reading
        future = self.row(t+110,30000)
        m = e.update(self.c,T,t+120)
        self.assertAlmostEqual(m['estimate'],99-round(usage)-self.pp(future),places=5)

    def test_unchanged_meter_rejects_large_inferred_debit(self):
        t = self.history()
        key = self.row(t+1,150000)
        self.sample(t+30,22)
        m = e.update(self.c,T,t+40)
        self.assertEqual(m['status'],'divergência')
        self.assertIsNone(m['estimate'])
        self.assertIsNone(self.pp(key))
