"""Synthetic, offline attribution on real V2 tables and read-only snapshots."""
import gzip
import json
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path

import bridge
import estimates
import telemetry


class Attribution(unittest.TestCase):
    start = 1_800_000_000
    loads = (1, 2, 3, 1, 3, 2, 3, 1, 2, 1, 3, 2)

    def setUp(self):
        folder = self.enterContext(tempfile.TemporaryDirectory())
        self.path = Path(folder) / 'fixture.db'
        self.db = self.enterContext(closing(sqlite3.connect(self.path)))
        telemetry.schema(self.db)
        estimates.schema(self.db)
        self.db.executescript('''create table samples(t integer primary key,u real,r integer);
            create table history(t,agent,id,kind,n);''')
        self.epoch = self.start-1
        self.stamp = self.start+300*len(self.loads)
        self.reset = self.start+18000
        self.db.execute("insert into coverage values('default',?,1)", (self.stamp,))
        self.db.executemany('insert into pace_meta values(?,?)', [
            ('epoch', self.epoch), ('last_good', self.stamp), ('provider', 'codex'),
            ('pace2', json.dumps(dict(provider='codex', status='Sem estimativa por atividade')))])
        self.provider = 'codex'

    def job(self, i, load, *, sid=None, model=None, output=0, first=None, last=None):
        at = self.start+300*i-100
        claude = self.provider == 'anthropic'
        model = model or ('claude-opus-5-5' if claude else 'gpt-5.3-codex')
        sid = sid or f'{i:012x}'
        route = 'private-'+sid
        row = (at, 'hour', 'principal', sid, 'chat', model, 'assinatura', 'principal', 1,
               load*(250000 if claude else 1000), output, 0, 0, 0, first or at, last or at,
               None, route, 'anthropic' if claude else 'openai-codex', 'principal', None, 0)
        key = self.db.execute('insert into ledger values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)', row).lastrowid
        if claude:
            self.db.execute('insert into claude_rows values(?,?,?,?)', (key, route, model, first or at))
        return key

    def readings(self, table, deltas, reset=None, start=None):
        used = 0
        for i, value in enumerate((0, *deltas)):
            used += value
            self.db.execute('insert into '+table+' values(?,?,?)',
                            ((start or self.start)+i*300, used, reset or self.reset))

    def seed(self, provider='codex'):
        self.provider = provider
        self.db.execute("update pace_meta set v=? where k='provider'", (provider,))
        self.readings('five_hour', self.loads)
        self.readings('samples', [x/2 for x in self.loads], self.start+604800)
        for i, load in enumerate(self.loads, 1):
            self.job(i, load)

    def snapshot(self):
        self.db.commit()
        c = sqlite3.connect(self.path.as_uri()+'?mode=ro', uri=True)
        c.execute('pragma query_only=on')
        c.execute('begin')
        return c

    def shares(self, short=True, **kw):
        with closing(self.snapshot()) as c:
            return estimates.shares(c, kw.get('provider', self.provider), kw.get('epoch', self.epoch),
                                    kw.get('stamp', self.stamp), short)

    def progress(self):
        with closing(self.snapshot()) as c:
            _, pages = bridge.freeze(c, dict(epoch=self.epoch, collected=self.stamp), 3)
            self.assertEqual(c.total_changes, 0)
        for pos, payload in pages.items():
            if pos:
                self.assertNotIn('calibration', json.loads(gzip.decompress(payload)))
        return json.loads(gzip.decompress(pages[0]))

    def test_progress_before_publication_and_frozen_holdout(self):
        from unittest.mock import patch
        self.loads = self.loads[:9]
        self.stamp = self.start+9*300
        self.db.execute('update coverage set t=?', (self.stamp,))
        self.db.execute("update pace_meta set v=? where k='last_good'", (self.stamp,))
        self.seed()
        model = 'gpt-5.3-codex'
        with patch.object(estimates, '_regression', wraps=estimates._regression) as fit:
            page = self.progress()
            self.assertEqual(page['calibration'], [
                ['week', model, 'principal', 6, 6, 3, True],
                ['5h', model, 'principal', 6, 12, 3, True]])
            self.assertEqual(fit.call_count, 2)
            self.assertNotIn('short_pp', page)
        for table in ('samples','five_hour'):
            self.db.execute('delete from '+table+' where t>?', (self.start+7*300,))
        self.assertEqual(self.progress()['calibration'][1][3:], [6, 12, 1, False])
        for table in ('samples','five_hour'):
            self.db.execute('delete from '+table+' where t>?', (self.start+4*300,))
        self.assertEqual(self.progress()['calibration'][0][3:], [4, 3.5, 0, False])

    def test_only_live_progress_survives_byte_bisection(self):
        from unittest.mock import patch
        self.seed()
        with closing(self.snapshot()) as c, patch.object(bridge, 'PAGE_BYTES', 1500):
            _, pages = bridge.freeze(c, dict(epoch=self.epoch, collected=self.stamp), 500)
        self.assertGreater(len(pages), 1)
        for pos, payload in pages.items():
            raw = gzip.decompress(payload)
            self.assertLessEqual(len(raw), 1500)
            page = json.loads(raw)
            self.assertEqual('calibration' in page, pos == 0)
            if not pos:
                self.assertEqual(page['calibration'], [
                    ['week', 'gpt-5.3-codex', 'principal', 6, 6, 6, True],
                    ['5h', 'gpt-5.3-codex', 'principal', 6, 12, 6, True]])
        self.db.execute('update coverage set ok=0')
        self.assertNotIn('calibration', self.progress())

    def test_live_routes_and_abstention(self):
        self.seed()
        self.db.execute("update ledger set operation='vision', task='auxiliar' where rowid=11")
        self.db.execute("update ledger set model='o3' where rowid=12")
        self.assertEqual([x[1:] for x in self.progress()['calibration'] if x[0]=='5h'], [
            ['gpt-5.3-codex', 'principal', 6, 12, 4, True],
            ['gpt-5.3-codex', 'vision', 1, 3, 0, False],
            ['o3', 'principal', 1, 2, 0, False]])
        self.db.execute("update ledger set origin='não confirmado' where rowid=12")
        self.assertNotIn('calibration', self.progress())
        self.db.execute("update ledger set origin='assinatura', model='gpt-5-private' where rowid=12")
        self.assertNotIn('calibration', self.progress())

    def test_failed_check_and_renewal_remove_progress_not_prior_shares(self):
        self.seed()
        self.db.execute('update five_hour set u=u+3 where t=?',(self.stamp,))
        self.db.execute('update samples set r=?',(self.stamp,))
        page = self.progress()
        self.assertNotIn('calibration', page)
        self.assertIn('short_pp', page)

    def test_progress_limit_resets_instead_of_reporting_evicted_trials(self):
        self.stamp = self.start+65*300
        self.db.execute('update coverage set t=?', (self.stamp,))
        self.db.execute("update pace_meta set v=? where k='last_good'", (self.stamp,))
        self.readings('samples', [1]*65, self.start+604800)
        for i in range(1, 65):
            self.job(i, 1, model=f'gpt-5.{i}')
        self.db.execute('delete from samples where t=?', (self.stamp,))
        self.assertEqual(len(self.progress()['calibration']), 64)
        self.db.execute('insert into samples values(?,?,?)', (self.stamp, 65, self.start+604800))
        self.job(65, 1, model='gpt-5.65')
        self.assertEqual(self.progress()['calibration'], [['week', 'gpt-5.65', 'principal', 1, 1, 0, False]])

    def test_claude_scale_is_not_a_codex_route(self):
        self.seed('anthropic')
        self.db.execute("update pace_meta set v=? where k='pace2'",
                        (json.dumps(dict(provider='anthropic',cost_model='claude-v1')),))
        page = self.progress()
        self.assertNotIn('calibration', page)
        self.assertIn('short_pp', page)

    def test_independent_predictions_and_baselines(self):
        self.seed()
        for short, scale in ((True, 1), (False, .5)):
            got = self.shares(short)
            self.assertEqual(set(got), {10, 11, 12})  # neither training nor holdout
            actual = [x*scale for x in self.loads[9:]]
            predicted = [got[i] for i in (10, 11, 12)]
            def mae(values):
                return sum(abs(y-p) for y, p in zip(actual, values))/len(actual)
            self.assertAlmostEqual(mae(predicted), 0)
            self.assertLess(mae(predicted), mae([0]*3))
            self.assertLess(mae(predicted), mae([sum(self.loads[:6])*scale/6]*3))
        self.db.execute('update five_hour set u=u+.1 where t=?', (self.stamp,))
        self.assertAlmostEqual(self.shares()[12], 2)  # prediction, not the 2.1 measured
        self.assertAlmostEqual(self.shares(False)[12], 1)
        self.assertFalse(self.db.execute('select 1 from ledger where pp is not null').fetchone())

    def test_integrated_page_alignment(self):
        self.seed()
        self.db.execute('update ledger set rowid=13*rowid+100')
        with closing(self.snapshot()) as c:
            _, pages = bridge.freeze(c, dict(epoch=self.epoch, collected=self.stamp), 4)
        values = []
        for _, payload in sorted(pages.items()):
            page = json.loads(gzip.decompress(payload))
            self.assertEqual(len(page['short_pp']), len(page['ledger']))
            self.assertEqual(page['pace2']['status'], 'Sem estimativa por atividade')
            self.assertNotIn('private-', str(page))
            for row, short in zip(page['ledger'], page['short_pp']):
                self.assertEqual(len(row), 17)
                values.append((row[16], short))
        self.assertEqual(values, [(None,None)]*9+[(.5,1.),(1.5,3.),(1.,2.)])

    def test_captured_codex_routes_from_distinct_sessions(self):
        self.readings('five_hour', self.loads)
        self.readings('samples', [x/2 for x in self.loads], self.start+604800)
        with closing(sqlite3.connect(self.path.parent/'synthetic.db')) as src:
            src.executescript('''create table sessions(id primary key,source,started_at,model,
                api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens);
                create table session_model_usage(session_id,model,billing_provider,billing_mode,task,
                first_seen,last_seen,api_call_count,input_tokens,output_tokens,cache_read_tokens,
                cache_write_tokens,reasoning_tokens);''')
            for i,load in enumerate(self.loads, 1):
                at = self.start+300*i-100
                counts = (1,load*1000,0,0,0,0)
                sid, model = 'synthetic-'+str(i), 'gpt-5.3-codex'
                src.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?)', (sid,'cli',at,model,*counts))
                src.execute('insert into session_model_usage values(?,?,?,?,?,?,?,?,?,?,?,?,?)',
                            (sid,model,'openai-codex','subscription_included','main',at,at,*counts))
            telemetry.capture_v2(self.db,src,'default',b'synthetic',self.stamp,self.epoch)
        weekly, short = self.shares(False), self.shares()
        rows = self.db.execute('select rowid,route,first_at from ledger order by first_at').fetchall()
        self.assertEqual(len({route for _,route,_ in rows}), 12)
        self.assertEqual([(weekly.get(k),short.get(k)) for k,_,_ in rows],
                         [(None,None)]*9+[(.5,1.),(1.5,3.),(1.,2.)])

    def test_two_counters_and_concurrent_predictions_not_token_split(self):
        out = (1, 2, 1, 2, 1, 1, 2, 1, 2, 1, 1, 1)
        delta = [x+2*y for x,y in zip(self.loads, out)]
        for i,(load,output) in enumerate(zip(self.loads, out), 1):
            self.job(i, load, output=output*1000)
        other = self.job(12, 1, output=2000, sid='other')
        delta[-1] += 5
        self.readings('five_hour', delta)
        got = self.shares()
        self.assertAlmostEqual(got[12], 4)
        self.assertAlmostEqual(got[other], 5)  # equal token totals, different predicted pp

    def test_claude_requires_proof_and_known_ttl(self):
        self.seed('anthropic')
        self.db.execute('update ledger set pp=42')
        self.assertEqual(self.shares(False), {})
        self.assertEqual(self.shares(), {10:1., 11:3., 12:2.})
        self.db.execute('update ledger set wr=10000 where rowid=12')
        self.assertNotIn(12, self.shares())
        self.db.execute("insert into pace_meta values('write_ttl','5m')")
        self.assertAlmostEqual(self.shares()[12], 2.05)
        self.db.execute("update claude_rows set route='other' where id=12")
        self.assertNotIn(12, self.shares())
        self.db.execute('insert into claude_gaps values(?)', (self.stamp-700,))
        self.assertEqual(self.shares(), {})
        self.assertEqual(self.db.execute('select distinct pp from ledger').fetchall(), [(42.,)])

    def test_no_holdout_or_wrong_or_constant_holdout(self):
        self.seed()
        self.db.execute('delete from five_hour where t>?', (self.stamp-900,))
        self.assertEqual(self.shares(), {})
        self.db.execute('delete from five_hour')
        self.readings('five_hour', self.loads[:6]+(1,3,2)+self.loads[9:])
        self.assertEqual(self.shares(), {})
        self.db.execute('delete from five_hour')
        self.db.execute('update ledger set inp=1000')
        self.readings('five_hour', [1]*12)
        self.assertEqual(self.shares(), {})  # no advantage over a constant
        short = [r for r in self.progress()['calibration'] if r[0]=='5h']
        self.assertEqual(short, [['5h', 'gpt-5.3-codex', 'principal', 6, 6, 6, False]])

    def test_nonisolated_validation_and_unsupported_mix(self):
        self.seed()
        self.db.execute('update ledger set rd=inp*2')
        self.assertAlmostEqual(self.shares()[12], 2)
        self.db.execute('update ledger set rd=1 where rowid=12')
        self.assertNotIn(12, self.shares())
        for i in (7,8,9):
            self.job(i, 1, sid='extra'+str(i))
        self.assertEqual(self.shares(), {})

    def test_rank_deficient_or_negative_rates(self):
        self.seed()
        self.db.execute('update ledger set outp=1000,rd=inp+1000')
        self.assertEqual(self.shares(), {})
        self.db.execute('update ledger set rd=0,outp=1000+inp')
        self.db.execute('delete from five_hour')
        self.readings('five_hour', [4-x for x in self.loads])
        self.assertEqual(self.shares(), {})

    def test_weak_signal_flat_counter_and_saturation(self):
        self.seed()
        self.db.execute('update five_hour set u=u/10')
        self.assertEqual(self.shares(), {})
        self.db.execute('update five_hour set u=u*10')
        self.db.execute('update five_hour set u=u-2 where t=?', (self.stamp,))
        self.assertNotIn(12, self.shares())
        self.db.execute('delete from five_hour')
        self.readings('five_hour', self.loads)
        self.db.execute('update five_hour set u=u+76')
        self.assertEqual(self.shares(), {})
        self.db.execute('update five_hour set u=99.9 where t=?', (self.stamp,))
        self.assertNotIn(12, self.shares())  # the prediction would hit 100
        self.assertIn(11, self.shares())

    def test_weekly_breaks_and_unknown_endpoints(self):
        self.seed()
        for change in ('u=100', 'u=u-3', 'u=null', 'r=r+1', 'r=r-1', 'r=null'):
            with self.subTest(change=change):
                self.db.execute('update samples set '+change+' where t=?', (self.stamp-900,))
                self.assertEqual(self.shares(False), {})
                self.db.execute('delete from samples')
                self.readings('samples', [x/2 for x in self.loads], self.start+604800)
        self.db.execute('update ledger set last_at=null where rowid=10')
        self.assertEqual(self.shares(False), {})
        self.assertEqual(self.shares(), {})

    def test_short_discontinuous_slots_and_no_unmeasured_tail(self):
        self.seed()
        self.db.execute('update five_hour set t=t+151 where t=?', (self.stamp-900,))
        self.assertEqual(self.shares(), {})
        self.db.execute('update five_hour set t=t-151 where t=?', (self.stamp-749,))
        self.db.execute('delete from five_hour where t=?', (self.stamp,))
        self.assertEqual(self.shares(), {10:1.,11:3.})
        self.db.execute('update ledger set last_at=? where rowid=11', (self.stamp,))
        self.assertEqual(self.shares(), {10:1.})

    def test_current_short_budget_never_borrows_initial_usage_or_tail(self):
        # Individually acceptable +25% errors accumulate. The final job
        # would need credit from before the first reading to fit.
        deltas = self.loads[:9]+(.8,2.4)*23
        self.stamp = self.start+300*(len(deltas)+1)
        self.db.execute('update coverage set t=?', (self.stamp,))
        self.db.execute("update pace_meta set v=? where k='last_good'", (self.stamp,))
        self.readings('five_hour', deltas)
        self.db.execute('update five_hour set u=u+3')
        for i,load in enumerate(self.loads[:9]+(1,3)*23+(1,), 1):
            self.job(i, load)
        points = self.shares()
        self.assertIn(54, points)
        self.assertNotIn(55, points)
        self.assertNotIn(56, points)
        self.assertLessEqual(sum(points.values()), sum(deltas))

    def test_prior_cycle_cannot_train_or_emit(self):
        self.seed()
        self.epoch = self.start-3901
        self.db.execute("update pace_meta set v=? where k='epoch'", (self.epoch,))
        self.readings('five_hour', self.loads, reset=self.start, start=self.start-3900)
        for i,load in enumerate(self.loads, 1):
            self.job(i-13, load, sid='old'+str(i))
        self.assertEqual(self.shares(), {10:1., 11:3., 12:2.})
        self.db.execute('delete from five_hour where t>=? and t<?', (self.start,self.start+900))
        self.assertEqual(self.shares(), {})

    def test_conflicts_unknown_origin_and_unsupported_routes(self):
        self.seed()
        for change in ("origin='não confirmado'", "provider='openai'", "model='outro'", "model='gpt-5'",
                       "operation='session'", "operation='compression'", 'rd=null', 'reason=1', 'calls=0',
                       'inp=-1', 'outp=45', 'wr=99', 'inp=90000'):
            with self.subTest(change=change):
                self.db.execute('update ledger set '+change+' where rowid=12')
                self.assertNotIn(12, self.shares())
                self.db.execute('delete from ledger where rowid=12')
                self.assertEqual(self.job(12, 2), 12)
        self.job(12, 2, sid='another')
        self.db.execute("update ledger set origin='não confirmado' where rowid=13")
        self.assertNotIn(12, self.shares())
        self.db.execute("update ledger set origin='outro provedor',provider='openrouter' where rowid=13")
        self.assertAlmostEqual(self.shares()[12], 2)
        self.assertNotIn(13, self.shares())

    def test_crossings_and_unexplained_activity(self):
        self.seed()
        self.job(9, 1, first=self.stamp-1100, last=self.stamp-500, sid='cross')
        self.assertEqual(self.shares(), {})
        self.db.execute('delete from ledger where rowid=13')
        self.db.execute('update ledger set first_at=? where rowid=10', (self.stamp-900,))
        self.assertEqual(self.shares(), {})
        self.db.execute('update ledger set first_at=last_at')
        self.db.execute("insert into archive values(?,'principal','unexplained','chat','unknown',1)", (self.stamp-650,))
        self.assertEqual(self.shares(), {})
        self.db.execute("update archive set id='00000000000a'")
        self.assertAlmostEqual(self.shares()[10], 1)
        self.db.execute('delete from ledger where rowid=10')
        self.db.execute('delete from archive')
        self.assertEqual(self.shares(), {})

    def test_breaks_expiration_and_staleness(self):
        self.seed()
        for change in ('u=0', 'u=u-4', 'u=100', 'r=r-1'):
            with self.subTest(change=change):
                self.db.execute('update five_hour set '+change+' where t=?', (self.stamp-900,))
                self.assertEqual(self.shares(), {})
                self.db.execute('delete from five_hour')
                self.readings('five_hour', self.loads)
        self.db.execute('update five_hour set r=?', (self.stamp+1,))
        self.db.execute('update coverage set t=?', (self.stamp+1,))
        self.assertEqual(self.shares(stamp=self.stamp+1), {})
        self.db.execute('update five_hour set r=?', (self.reset,))
        self.db.execute('update coverage set t=?', (self.stamp+901,))
        self.assertEqual(self.shares(stamp=self.stamp+901), {})
        self.db.execute('update coverage set t=?', (self.stamp,))
        self.db.execute('delete from five_hour where t=?', (self.stamp-900,))
        self.assertEqual(self.shares(), {})
        self.db.execute('delete from samples where t between ? and ?', (self.stamp-1500, self.stamp-900))
        self.assertEqual(self.shares(False), {})

    def test_slot_cut_and_active_window_only(self):
        self.seed()
        self.db.execute('insert into five_hour values(?,?,?)', (self.stamp+1, 100, self.reset))
        self.assertAlmostEqual(self.shares()[12], 2)
        self.db.execute('insert into five_hour values(?,?,?)', (self.stamp-299, 0, self.reset))
        self.assertEqual(self.shares(), {})  # last exportable point in that slot wins
        self.db.execute('delete from five_hour where t=?', (self.stamp-299,))
        self.db.execute('update five_hour set u=0 where t=?', (self.stamp,))
        self.assertEqual(self.shares(), {})  # early reset with same renewal
        self.db.execute('update five_hour set u=1,r=r+1 where t=?', (self.stamp,))
        self.assertEqual(self.shares(), {})
        self.assertIn(12, self.shares(False))

    def test_weekly_history_retention_and_epoch(self):
        self.seed()
        later = self.start + 90*86400
        self.db.execute('update coverage set t=?', (later,))
        self.assertIn(12, self.shares(False, stamp=later))
        self.assertEqual(self.shares(stamp=later), {})
        self.db.execute('update coverage set t=?', (later+3601,))
        self.assertEqual(self.shares(False, stamp=later+3601), {})
        self.db.execute('update coverage set t=?', (self.stamp,))
        self.assertEqual(self.shares(False, epoch=self.start+1500), {})

    def test_partial_coverage_missing_tables_and_binding(self):
        self.seed()
        self.assertEqual(self.shares(provider='none'), {})
        self.assertEqual(self.shares(provider='anthropic'), {})
        self.db.execute('update coverage set ok=0')
        self.assertEqual(self.shares(), {})
        self.db.execute('update coverage set ok=1,t=t-1')
        self.assertEqual(self.shares(False), {})
        self.db.execute('update coverage set t=t+1')
        self.db.execute('drop table five_hour')
        self.assertEqual(self.shares(), {})
        self.assertIn(12, self.shares(False))
        self.db.execute('drop table archive')
        self.assertEqual(self.shares(False), {})
        with closing(sqlite3.connect(':memory:')) as c:
            self.assertEqual(estimates.shares(c, 'codex', self.epoch, self.stamp, False), {})

    def test_bounded_selects_and_stateless_replay(self):
        self.seed()
        self.db.executemany('insert into archive values(?,?,?,?,?,?)',
                            ((self.start+i,'principal',f'{(i+299)//300:012x}','chat','unknown',1)
                             for i in range(1,3601)))
        with closing(self.snapshot()) as c:
            sql = []
            c.set_trace_callback(sql.append)
            first = estimates.shares(c, 'codex', self.epoch, self.stamp, False)
            self.assertTrue(first)
            self.assertLessEqual(len(sql), 10)
            self.assertTrue(all(q.strip().lower().startswith('select') for q in sql))
            self.assertEqual(estimates.shares(c, 'codex', self.epoch, self.stamp, False), first)
        self.db.execute('delete from samples')
        self.assertEqual(self.shares(False), {})


if __name__ == '__main__':
    unittest.main()
