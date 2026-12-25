"""Reproduce the private collector + Android conversation completeness boundary."""
import gzip, json, sqlite3, unittest
import bridge, telemetry, signals_pace


class Replay(unittest.TestCase):
    start=1800000000
    def setUp(self):
        c=self.c=sqlite3.connect(':memory:');self.addCleanup(c.close)
        telemetry.schema(c); signals_pace._schema(c)
        c.executescript("""create table samples(t integer primary key,u,r);create table history(t,agent,id,kind,n);
        insert into pace_meta values('pace2','{}');""")
        d=self.d=sqlite3.connect(':memory:'); self.addCleanup(d.close)
        d.executescript("""create table sessions(id primary key,source,started_at,model,
        api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens);
        create table session_model_usage(session_id,model,billing_provider,billing_mode,task,
        first_seen,last_seen,api_call_count,input_tokens,output_tokens,cache_read_tokens,
        cache_write_tokens,reasoning_tokens,billing_base_url);""")
        cycles=getattr(self,"cycles",2)
        self.last=self.start+6*cycles*7200
        c.execute("insert into coverage values('default',?,1)",(self.last,))
        u=0; reset=self.start+604800
        c.execute('insert into samples values(?,?,?)',(self.start,u,reset))
        for i,y in enumerate([1,2,1,2,1,2]*cycles):
            t=self.start+i*7200
            for j in range(1,25):
                if j==24:u+=y
                c.execute('insert into samples values(?,?,?)',(t+300*j,u,reset))
            sid='session'+str(i); m='gpt-6.3-astra-900k'
            d.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?)',(sid,'cli',t+1,m,1,800*y,80*y,9000*y,0,0))
            for j,task in enumerate(['','prompt_suggestion']):
                inp,out,rd=(800*y,80*y,9000*y) if not j else (200*y,20*y,1000*y)
                at=t+300+j
                d.execute('insert into session_model_usage values(?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                    (sid,m,'openai-codex','' if j else 'subscription_included',task,at,at,1,inp,out,rd,0,0,
                     'https://chatgpt.com/backend-api/codex'+('/' if j else '')))
                c.execute("""insert into signal_attempt(uid,receipt,kind,provider,model,outcome,ended,available_at,
                  inp,outp,rd,wr,reason,total,lost) values(?,?,?,'openai-codex',?,'success',?,?,?,?,?,0,0,?,0)""",
                  (str(at),str(at),'post_auxiliary_call' if j else 'post_api_request',m,at,at,inp,out,rd,inp+out+rd))

    def capture(self):
        telemetry.capture_v2(self.c,self.d,'default',b'fixture',self.last,self.start-1)

    def image(self):
        self.c.execute('pragma query_only=on')
        try:
            _,ps=bridge.freeze(self.c,dict(epoch=self.start-1,collected=self.last),13)
        finally:self.c.execute('pragma query_only=off')
        ps=[json.loads(gzip.decompress(x)) for x in ps.values()]
        self.assertNotIn('chatgpt.com',str(ps)); self.assertNotIn('session11',str(ps))
        self.assertNotIn('calibration',ps[0]);return ps[0].get('attribution_v2',[None])[0],sorted((r for p in ps for r in p['ledger']),key=lambda r:r[14])

    def test_complete_despite_missing_aux_mode(self):
        self.capture();status,rows=self.image()
        self.assertTrue(status[-1],status);self.assertTrue(all(r[16] is not None for r in rows[-4:]))
        self.assertTrue(all(r[16] and r[16]>0 for r in rows[:18]))
        self.assertTrue(all(r[6]=='assinatura' for r in rows[-4:]))
        self.assertLessEqual(sum(r[16] or 0 for r in rows),18)
        self.assertEqual(self.c.execute("select count(*) from ledger where origin='não confirmado'").fetchone()[0],12)
        self.assertEqual(self.image(),(status,rows))

    def test_explicit_other_mode_and_other_endpoint(self):
        self.d.execute("update session_model_usage set billing_mode='payg' where task!='' and session_id='session11'")
        self.d.execute("update session_model_usage set billing_base_url='https://invalid.test' where task!='' and session_id='session10'")
        self.capture();_,rows=self.image()
        self.assertEqual([r[16] for r in rows if r[6]=='não confirmado'],[None,None])

    def test_no_validation_no_numbers(self):
        self.capture();self.c.execute('delete from signal_attempt where ended>?',(self.start+7*7200,))
        self.assertFalse(any(r[16] for r in self.image()[1]))

    def test_discontinuity(self):
        self.capture();self.c.execute('delete from samples where t between ? and ?',(self.last-5500,self.last-3000))
        self.assertFalse(any(r[16] for r in self.image()[1][-2:]))
    def test_corroboration_is_revocable(self):
        self.capture();self.assertTrue(all(r[16] for r in self.image()[1][-2:]))
        self.d.execute("update session_model_usage set billing_base_url='https://invalid.test' where session_id='session11'")
        self.capture();self.assertIsNone(self.image()[1][-1][16])
        self.d.execute("update session_model_usage set billing_base_url='https://chatgpt.com/backend-api/codex',input_tokens=1 where session_id='session11' and task!=''")
        self.capture();self.assertIsNone(self.image()[1][-1][16])

    def test_correction_and_reset(self):
        self.capture()
        self.c.execute('update samples set u=0 where t>?',(self.last-7200,))
        self.assertFalse(any(r[16] for r in self.image()[1][-2:]))
        self.c.execute('update samples set r=r+300 where t>?',(self.last-7200,))
        self.assertFalse(any(r[16] for r in self.image()[1][-2:]))

    def test_observer_loss_and_double_count(self):
        self.capture()
        self.c.execute('update signal_attempt set lost=1 where ended>?',(self.last-7200,))
        self.assertFalse(any(r[16] for r in self.image()[1][-2:]))
        self.c.execute("update signal_attempt set lost=0,receipt='duplicate' where ended>?",(self.last-7200,))
        self.assertFalse(any(r[16] for r in self.image()[1][-2:]))

    def test_crossing_is_whole_and_once(self):
        self.capture();_,a=self.image()
        self.c.execute('update ledger set first_at=first_at-480 where last_at>? and task="principal"',(self.last-7200,))
        _,b=self.image();self.assertEqual(sum(r[16] or 0 for r in a),sum(r[16] or 0 for r in b))
        self.c.execute('update ledger set first_at=? where last_at>? and task="principal"',(self.start+20,self.last-7200))
        # Moving the start within the same validated segment is admissible;
        # a counter crossing its first meter reading must still be withheld.
        self.assertTrue(next(r for r in self.image()[1] if r[14]==self.start+20)[16])
        self.c.execute('update ledger set first_at=? where first_at=?',(self.start,self.start+20))
        self.assertIsNone(next(r for r in self.image()[1] if r[14]==self.start)[16])

    def test_outlier_keeps_past_not_next(self):
        self.capture();_,a=self.image()
        self.c.execute('update samples set u=u+5 where t=?',(self.last,))
        _,b=self.image();self.assertEqual(a[:-2],b[:-2]);self.assertFalse(any(r[16] for r in b[-2:]))

    def test_historical_resolution_expires_with_samples(self):
        c=self.c
        c.execute('update samples set r=t+108000')
        c.execute("insert into signal_monitor(t,kind,resolution,available_at) select t,'CHECK',3600,t from samples")
        c.execute("insert into signal_monitor(t,kind,resolution,available_at) values(?,'CONSUMED_VERIFIED',null,?)",(self.start+1000,self.start+1000))
        before=list(telemetry.weekly(c));telemetry.prune(c,self.start-1,self.last+8*86400)
        self.assertEqual(c.execute('select count(*) from signal_monitor').fetchone()[0],0)
        self.assertEqual(list(telemetry.weekly(c)),before)
        telemetry.prune(c,self.start-1,self.last+91*86400)
        self.assertFalse(c.execute("select 1 from counters where k glob 'band:*' or k glob 'mark:*'").fetchone())

    def test_fresh_validation_even_with_history(self):
        import pooled
        from collections import deque
        history=deque((self.start-i*7200,(1000*j,100*j,10000*j),j) for i,j in enumerate([1,2]*4))
        trial=pooled.Experiment((self.start,0,self.start+604800),history,None)
        self.assertIsNotNone(trial.model);self.assertFalse(trial.ready)
        u=0
        for step,j in enumerate([1,2,1,2],1):
            t=self.start+step*7200;u+=j
            for i in range(2):
                x=500*j,50*j,5000*j
                trial.accumulate(x);trial.add((t-200,t-100,step*2+i,x))
            values=trial.finish((t,u,self.start+604800))
            self.assertEqual(bool(values),step==4)

    def test_short_final_prefix_is_not_training(self):
        self.capture();self.c.execute('delete from samples where t>?',(self.last-900,))
        s,rows=self.image();self.assertEqual(sum(s[2:4]),11)
        self.assertLessEqual(sum(r[16] or 0 for r in rows),16)

    def test_missing_receipt_only_withholds_affected_backfill(self):
        self.capture()
        self.c.execute("delete from signal_attempt where ended=?",(self.start+7200+301,))
        _,rows=self.image()
        self.assertTrue(rows[0][16]);self.assertIsNone(rows[3][16])
        self.assertTrue(rows[4][16])

    def test_unowned_identical_receipt_outside_increment_cannot_substitute(self):
        self.capture()
        self.c.execute("update signal_attempt set ended=ended+180,available_at=available_at+180 where ended=?",(self.start+7200+301,))
        _,rows=self.image(); self.assertIsNone(rows[3][16]);self.assertTrue(rows[0][16])

    def test_independent_primary_not_displaced(self):
        from unittest.mock import patch
        import pooled, calibration
        self.capture();key=self.c.execute('select rowid from ledger order by first_at limit 1').fetchone()[0]
        with patch.object(pooled.Experiment,'evaluate',return_value={}), patch.object(calibration,'shares',return_value={key:.123}):
            _,rows=self.image(); self.assertEqual(rows[0][16],.123)

    def test_no_retroactive_publication_before_holdout(self):
        self.capture(); self.c.execute('delete from samples where t>?',(self.start+8*7200,))
        self.assertFalse(any(r[16] is not None for r in self.image()[1]))

    def test_preserve_accepted_and_reserve_unowned(self):
        self.capture(); _,rows=self.image()
        self.assertTrue(all(r[16] for r in rows))
        self.c.execute('delete from ledger where last_at<=?',(self.start+7200,))
        _,smaller=self.image()
        self.assertEqual(rows[-4:],smaller[-4:])
        self.assertLessEqual(sum(r[16] or 0 for r in smaller),17.000001)

    def test_pre_cut_aux_single_delta_needs_current_route_and_receipt(self):
        self.d.execute("update session_model_usage set first_seen=?,api_call_count=2,input_tokens=input_tokens+17 where session_id='session11' and task!=''",(self.start-10,))
        # Take a real pre-existing baseline, not an invented ledger entry.
        x=sqlite3.connect(':memory:'); self.addCleanup(x.close)
        x.executescript('\n'.join(self.d.iterdump()))
        x.execute("delete from session_model_usage where session_id!='session11' or task=''")
        x.execute("update session_model_usage set last_seen=first_seen,api_call_count=1,input_tokens=17,output_tokens=0,cache_read_tokens=0")
        x.execute("delete from sessions where id!='session11'")
        x.execute("update sessions set started_at=?,api_call_count=0,input_tokens=0,output_tokens=0,cache_read_tokens=0",(self.start-20,))
        telemetry.capture_v2(self.c,x,'default',b'fixture',self.start,self.start-1)
        self.c.execute("update signal_attempt set sid='tag'||cast((ended-?)/7200 as int),profile='default-tag'",(self.start,))
        self.c.execute("update signal_attempt set aux='prompt_suggestion' where kind='post_auxiliary_call'")
        self.capture(); self.capture()
        self.assertTrue(self.image()[1][-1][16])
        self.c.execute("update signal_attempt set sid='tag11' where sid='tag10' and kind='post_api_request'")
        self.capture(); self.assertIsNone(self.image()[1][-1][16])
        self.c.execute("update signal_attempt set sid='another-session' where kind='post_auxiliary_call'")
        self.capture(); self.assertIsNone(self.image()[1][-1][16])
        self.c.execute("update signal_attempt set sid='tag11',aux='vision' where kind='post_auxiliary_call'")
        self.capture(); self.assertIsNone(self.image()[1][-1][16])

    def test_isolated_fault_requires_three_fresh_blocks_then_backfills(self):
        self.cycles=3;self.setUp();self.capture();c=self.c
        c.execute('update signal_attempt set lost=1 where ended=?',(self.start+9*7200+301,))
        stop=self.start+13*7200
        c.execute('delete from samples where t>?',(stop,))
        _,rows=self.image()
        self.assertTrue(all(r[16] for r in rows[:18]))
        self.assertTrue(all(r[16] is None for r in rows[18:20]))
        self.assertTrue(all(r[16] for r in rows[20:26]))
        self.assertLessEqual(sum(r[16] for r in rows[20:26]),4.000001)
        c.execute('delete from samples where t=?',(stop,))
        self.assertFalse(any(r[16] for r in self.image()[1][20:26]))

    def test_aliases_share_receipts_but_unpriced_calls_do_not(self):
        self.capture()
        self.c.execute("update signal_attempt set model='openai/gpt-6.3-astra'")
        self.assertTrue(all(row[16] for row in self.image()[1]))
        self.c.execute("update signal_attempt set model='unknown' where ended=?",(self.start+301,))
        self.assertFalse(any(row[16] for row in self.image()[1][:2]))

    def test_unlinked_compression_never_substitutes_for_a_session(self):
        self.capture();self.c.execute("update signal_attempt set aux='compression',profile='p',sid=null where ended=?",(self.start+301,))
        _,rows=self.image();self.assertIsNone(rows[1][16]);self.assertTrue(rows[0][16])

    def test_qualified_warm_prefix_survives_a_second_fault(self):
        self.cycles=3;self.setUp();self.capture();c=self.c
        c.execute('update signal_attempt set lost=1 where ended=?',(self.start+9*7200+301,))
        c.execute('update samples set u=u+6 where t>=?',(self.start+14*7200,))
        _,rows=self.image();self.assertTrue(all(r[16] for r in rows[20:26]))
        self.assertFalse(any(r[16] for r in rows[26:28]))

    def test_audit_is_aggregate_only_and_does_not_change_wire(self):
        import plan_audit
        self.capture();before=self.image();self.c.execute('pragma query_only=on')
        report=plan_audit.report(self.c,self.start-1,self.last)
        self.assertEqual(report['chat']['complete'],12)
        self.assertGreaterEqual(report['difference'],-1e-8)
        self.assertNotIn('session',json.dumps(report))
        self.assertEqual(self.image(),before)

    def test_continuous_renewal_requires_local_evidence_and_own_budget(self):
        self.cycles=3;self.setUp();self.capture();c=self.c
        point=self.start+10*7200
        c.execute('update samples set u=u-15,r=? where t>=?',(point+604800,point))
        c.execute('delete from samples where t>?',(point+3*7200,))
        _,rows=self.image()
        self.assertTrue(all(r[16] for r in rows[20:26]))
        self.assertLessEqual(sum(r[16] for r in rows[20:26]),4.000001)
        c.execute('delete from samples where t=?',(point+3*7200,))
        self.assertFalse(any(r[16] for r in self.image()[1][20:26]))

    def test_last_good_partial_survives_renewal(self):
        self.capture();c=self.c
        c.execute('update samples set u=u+2 where t>=? and t<?',(self.last-900,self.last))
        c.execute('delete from samples where t=?',(self.last,))
        _,before=self.image();self.assertTrue(all(r[16] for r in before))
        c.execute('insert into samples values(?,0,?)',(self.last,self.last+604800))
        self.assertEqual(self.image()[1],before)
