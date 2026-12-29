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

    def test_bounded_close_after_coarse_reading_and_cap(self):
        self.cycles=4;self.setUp();self.dense(2);c=self.c
        edge=self.start+3600
        c.execute('update samples set u=u+79 where t<=?',(edge,))
        c.execute('delete from samples where t>? and t<?',(edge,edge+1200))
        c.execute('delete from samples where t>?',(edge+1500,))
        # A verified slope; three points to the cap on a longer, quiet gap.
        for table,col in [('signal_attempt','ended'),('ledger','last_at')]:
            c.execute('update '+table+' set inp=cast(inp/3 as int),outp=cast(outp/3 as int),rd=cast(rd/3 as int) where '+col+'>?',(edge,))
        c.execute('update signal_attempt set total=inp+outp+rd')
        c.execute('update samples set u=99 where t=?',(edge+1200,))
        c.execute('update samples set u=100 where t=?',(edge+1500,))
        before=self.image()[1];suffix=before[24:34]
        self.assertTrue(all(r[16] for r in suffix))
        self.assertLessEqual(sum(r[16] for r in suffix),3.00000001)
        self.assertTrue(all(r[16] is None for r in before[34:]))
        c.execute('update signal_attempt set lost=1 where ended=?',(edge+100,))
        after=self.image()[1];self.assertFalse(any(r[16] for r in after[24:]))
        self.assertEqual(before[:24],after[:24])

    def test_terminal_triple_is_held_until_supported(self):
        self.cycles=4;self.setUp();self.dense(2);c=self.c
        edge=self.start+3600
        c.execute('delete from samples where t>?',(edge+900,))
        # .9,2,1 units. Individual error 1.1; the triple is within .1.
        for table,col in [('signal_attempt','ended'),('ledger','last_at')]:
            c.execute('update '+table+' set inp=inp*9/10,outp=outp*9/10,rd=rd*9/10 where '+col+' between ? and ?',(edge+1,edge+300))
        c.execute('update signal_attempt set total=inp+outp+rd')
        c.execute('update samples set u=20 where t=?',(edge+300,))
        rows=self.image()[1];self.assertTrue(all(r[16] for r in rows[:30]))
        self.assertAlmostEqual(sum(r[16] for r in rows[24:30]),3.9)
        c.execute('savepoint timing')
        c.execute('update signal_attempt set ended=?,available_at=? where ended=?',(edge-1,edge-1,edge-200))
        c.execute('update ledger set first_at=?,last_at=? where last_at=?',(edge+1,edge+1,edge-200))
        self.assertIsNone(next(r[16] for r in self.image()[1] if r[15]==edge+1))
        c.execute('rollback to timing');c.execute('release timing')
        c.execute('savepoint bad_meter')
        c.execute('update samples set r=NULL where t=?',(edge+300,))
        self.assertFalse(any(r[16] for r in self.image()[1][24:]))
        c.execute('rollback to bad_meter');c.execute('release bad_meter')
        c.execute('delete from samples where t=?',(edge+900,))
        self.assertFalse(any(r[16] for r in self.image()[1][24:]))
        c.execute('insert into samples values(?,?,?)',(edge+900,25,self.start+604800))
        self.assertFalse(any(r[16] for r in self.image()[1][24:]))

    def test_reconcile_interleaved_review_requires_exact_unique_partition(self):
        self.d.execute("update session_model_usage set task='background_review' where task='prompt_suggestion' and first_seen=?",(self.start+301,))
        self.capture();c=self.c;at=self.start+300
        c.execute("update signal_attempt set profile='p',sid='s' where ended=?",(at,))
        c.execute("update ledger set calls=2,last_at=?,inp=810,outp=90,rd=9010 where last_at=?",(at+6,at))
        c.execute("update ledger set operation='background_review',calls=2,first_at=?,last_at=?,inp=220,outp=40,rd=1020 where last_at=?",(at+2,at+8,at+1))
        c.execute("update signal_attempt set profile='p',sid='s',kind='post_api_request',ended=? where ended=?",(at+2,at+1))
        for off,v in [(6,10),(8,20)]:
            c.execute("""insert into signal_attempt(uid,receipt,kind,provider,model,outcome,ended,available_at,
                         inp,outp,rd,wr,reason,total,lost,profile,sid) values(?,?,'post_api_request','openai-codex',
                         'gpt-6.3-astra-900k','success',?,?,?,?,?,0,0,?,0,'p','s')""",
                      (str(off),str(off),at+off,at+off,v,v,v,3*v))
        rows=self.image()[1];self.assertTrue(all(r[16] for r in rows[:2]))
        c.execute("update signal_attempt set sid='different' where ended=?",(at+6,))
        # The review is independently contiguous now, not the main job.
        rows=self.image()[1];self.assertIsNone(rows[0][16]);self.assertTrue(rows[1][16])
        c.execute("update signal_attempt set sid='s',inp=10,outp=10,rd=10,total=30,ended=?,available_at=? where ended=?",(at+6,at+6,at+8))
        c.execute("update ledger set inp=210,outp=30,rd=1010 where last_at=?",(at+8,))
        # Either of two identical receipts fits both ends. No pair award.
        self.assertIsNone(self.image()[1][0][16])

    def test_wider_counter_cannot_reuse_a_locally_priced_receipt(self):
        self.cycles=3;self.setUp();self.capture();c=self.c;e=self.start+6*7200
        c.execute('update samples set u=u-9,r=? where t>=?',(e+604800,e))
        c.execute('update ledger set first_at=?,last_at=? where last_at=?',(e+10,e+10,e+300))
        c.execute("update signal_attempt set profile='p',sid='s',started=?,ended=?,available_at=? where ended=?",
                  (e+9,e+10,e+10,e+300))
        for uid,sid,offset,i,o,h in [('later','s',30,200,0,0),('before','other',-1,800,80,9000)]:
            c.execute("""insert into signal_attempt(uid,receipt,profile,sid,kind,provider,model,outcome,
            started,ended,available_at,inp,outp,rd,wr,reason,total,lost) values(?,?,'p',?,
            'post_api_request','openai-codex','gpt-6.3-astra-900k','success',?,?,?,?,?,?,0,0,?,0)""",
            (uid,uid,sid,e+offset-1,e+offset,e+offset,i,o,h,i+o+h))
        c.execute("""insert into ledger select t,span,a,id,k,model,origin,task,2,1000,80,9000,0,0,
                      ?,?,NULL,route,provider,operation,NULL,0 from ledger where last_at=?""",
                  (e-600,e+30,self.start+300))
        rows={r[15]:r[16] for r in self.image()[1]}
        self.assertGreater(rows[e+10],0);self.assertIsNone(rows[e+30])

    def test_stale_checkpoint_must_prove_all_calls_after_renewal(self):
        edge=self.renewed_dense(12);c=self.c;end=self.last-200
        c.execute("update ledger set calls=2,first_at=?,inp=1601 where last_at=?",(edge-600,end))
        c.execute("update signal_attempt set profile='p',sid='s' where ended=?",(end,))
        c.execute("""insert into signal_attempt(uid,receipt,kind,provider,model,outcome,ended,available_at,
            inp,outp,rd,wr,reason,total,lost,profile,sid) values('delta','delta','post_api_request','openai-codex',
            'gpt-6.3-astra-900k','success',?,?,1,0,0,0,0,1,0,'p','s')""",(end-1,end-1))
        c.execute('update signal_attempt set started=ended-0.5 where ended between ? and ?',(end-1,end))
        c.execute('update ledger set (route,id)=(select route,id from ledger where last_at=?) where last_at=?',(self.start+100,end))
        c.execute("update signal_attempt set profile='p',sid='s' where ended=?",(self.start+100,))
        def candidate():return next(r for r in self.image()[1] if r[15]==end)
        row=candidate();self.assertGreater(row[14],edge);self.assertTrue(row[16])
        self.assertEqual(c.execute('select first_at from ledger where last_at=?',(end,)).fetchone()[0],edge-600)
        for change,args in [
            ("update signal_attempt set sid='another' where ended=?",(self.start+100,)),
            ('update signal_attempt set reason=1 where ended=?',(end,)),
            ("insert into signal_monitor(t,kind,available_at) values(?,'CONSUMED_VERIFIED',?)",(end-100,end)),
        ]:
            with self.subTest(change=change):
                c.execute('savepoint mutation');c.execute(change,args)
                try:
                    revoked=candidate();self.assertIsNone(revoked[16]);self.assertEqual(revoked[14],edge-600)
                finally:c.execute('rollback to mutation');c.execute('release mutation')
        c.execute("update signal_attempt set started=? where uid='delta'",(edge-1,))
        self.assertIsNone(candidate()[16])
        c.execute("update signal_attempt set ended=?,available_at=? where uid='delta'",(edge-1,edge))
        row=candidate();self.assertIsNone(row[16]);self.assertEqual(row[14],edge-600)

    def test_pending_proof_does_not_depend_on_iterator_lookahead(self):
        self.capture();cut=self.start+10*7200
        self.c.execute('delete from samples where t>?',(cut,))
        pending=[r for r in self.image()[1] if r[15]>cut]
        self.assertEqual(len(pending),4)
        self.assertTrue(all(r[16] is None for r in pending))
        self.assertEqual([r[6] for r in pending],['assinatura']*4)
        self.d.execute("update session_model_usage set billing_mode='payg' where task!='' and session_id='session11'")
        self.capture();self.assertEqual(self.image()[1][-1][6],'não confirmado')

    def test_real_gap_only_excludes_its_own_block(self):
        # Establish a cold winner, a verified renewal, then a silent outage.
        # Charge the first post-renewal calls at the real sample boundaries.
        import plan_audit
        self.cycles=3;self.setUp();self.capture();c=self.c
        point=self.start+10*7200
        c.execute('update samples set u=u-15,r=? where t>=?',(point+604800,point))
        c.execute("insert into signal_monitor(t,kind,available_at) values(?,'CONSUMED_VERIFIED',?)",(point-5,point))
        for i in range(3):
            left=point+i*7200
            c.execute('update samples set u=? where t>=? and t<?',((1,3,4)[i],left+300,left+7200))
        c.execute('delete from samples where t between ? and ?',(point+14400+900,point+14400+1500))
        report=plan_audit.report(c,self.start-1,self.last)
        self.assertEqual(report['gaps'],1)
        self.assertIsNone(report['observed'])
        self.assertEqual(report['segments'][0]['start'],point)
        self.assertEqual(report['segments'][0]['checks'],7)
        self.assertFalse(report['segments'][0]['provisional'])
        self.assertTrue(all(r[16] for r in self.image()[1][20:]))

    def dense(self, repeats=1):
        # Use actual session checkpoints, auxiliary route proof and receipts.
        # A fast workload has enough information long before nine 2h blocks.
        c=self.c
        c.execute('delete from samples')
        self.last=self.start+12*repeats*300
        c.execute('update coverage set t=?',(self.last,))
        renewal=self.start+604800
        c.execute('insert into samples values(?,?,?)',(self.start,0,renewal))
        for i in range(12*repeats):
            left=self.start+300*i
            sid='session'+str(i)
            self.d.execute('update sessions set started_at=? where id=?',(left+1,sid))
            for j in (0,1):
                at=left+100+j
                self.d.execute('update session_model_usage set first_seen=?,last_seen=? where session_id=? and task=?',
                               (at,at,sid,'prompt_suggestion' if j else ''))
                c.execute('update signal_attempt set ended=?,available_at=? where uid=?',
                          (at,at,str(self.start+7200*i+300+j)))
            c.execute('insert into samples values(?,?,?)',(left+300,3*((i+1)//2)+(i+1)%2,renewal))
        self.capture()

    def renewed_dense(self, n, *, change=True, gap=False, base=0):
        self.cycles=4;self.setUp();self.dense(2);c=self.c
        edge=self.start+12*300
        first=edge+30
        date=first+604800 if change else self.start+604800
        if gap:c.execute('delete from samples where t>? and t<=?',(edge-1200,edge))
        c.execute('insert into samples values(?,?,?)',(first,base,date))
        c.execute('update samples set r=?,u=u-18+? where t>?',(date,base,first))
        c.execute('delete from samples where t>?',(edge+300*n,))
        return first

    def hints(self, size=11):
        _,pages=bridge.freeze(self.c,dict(epoch=self.start-1,collected=self.last),size)
        rows=[]
        for page in pages.values():
            data=json.loads(gzip.decompress(page))
            self.assertEqual(len(data['weekly_hint']),len(data['ledger']))
            for row,h in zip(data['ledger'],data['weekly_hint']):
                self.assertEqual(len(row),17)
                if h is not None:
                    self.assertEqual(row[6],'assinatura')
                    self.assertTrue(0<h<=100)
                    if row[16] is not None:self.assertEqual(row[16],h)
                rows.append((row[15],row[16],h))
        return sorted(rows)

    def test_prediction_precedes_meter_without_becoming_spend(self):
        self.dense(); c=self.c
        c.execute('delete from samples where t=?',(self.last,))
        before=self.hints()
        self.assertEqual(before,self.hints(2048))
        self.assertTrue(all(pp is None and h for t,pp,h in before))
        self.assertAlmostEqual(sum(h for t,pp,h in before),18.)
        c.execute('insert into samples values(?,?,?)',(self.last,18,self.start+604800))
        self.assertTrue(all(pp and h is None for t,pp,h in self.hints()))
        self.assertFalse(c.execute('select count(*) from ledger where pp is not null').fetchone()[0])

    def test_hint_survives_renewal_and_withdraws_on_receipt_conflict(self):
        edge=self.renewed_dense(3); c=self.c
        rows=self.hints(); self.assertTrue(all(pp and h is None for _,pp,h in rows[:24]))
        self.assertTrue(all(pp==h and pp for _,pp,h in rows[24:30]))
        self.assertTrue(all(h and pp is None for _,pp,h in rows[30:]))
        c.execute('delete from samples where t>?',(edge,))
        self.assertTrue(all(h and pp is None for _,pp,h in self.hints()[24:]))
        c.execute('update signal_attempt set lost=1 where ended=?',(self.last-200,))
        self.assertIsNone(self.hints()[-2][2])
        c.execute('update ledger set reason=1 where last_at=?',(self.last-199,))
        self.assertIsNone(self.hints()[-1][2])

    def test_no_hint_without_scale_or_proof(self):
        self.dense(); c=self.c
        c.execute('update samples set u=0')
        self.assertFalse(any(h for t,pp,h in self.hints()))
        c.execute('delete from coverage')
        self.assertFalse(any(h for t,pp,h in self.hints()))

    def test_unscheduled_reset_uses_only_slope_with_new_evidence(self):
        import plan_audit
        edge=self.renewed_dense(3)
        status,rows=self.image()
        self.assertTrue(all(r[16] for r in rows[:30]))
        self.assertTrue(all(r[16] is None for r in rows[30:]))
        self.assertAlmostEqual(sum(r[16] for r in rows[24:30]),4.)
        self.assertFalse(status and status[-1])
        audit=plan_audit.report(self.c,self.start-1,self.last)['segments'][-1]
        self.assertEqual((audit['start'],audit['method'],audit['checks']),(edge,'meter-renewal',3))
        self.c.execute('delete from samples where t>?',(edge+600,))
        self.assertFalse(any(r[16] for r in self.image()[1][24:]))

    def test_renewal_stall_requires_local_holdout_not_more_rounding_slack(self):
        edge=self.renewed_dense(9); c=self.c
        # An inherited rate works for six ticks. Tick 7 breaks the common
        # rounding phase. The local fit must predict an unseen active triple.
        weights=[.75,.75,.625,.25,.75,.35,.30,.50,.25]
        for j,(weight,used) in enumerate(zip(weights,[1,1,2,2,3,3,3,4,4])):
            t=edge-30+(j+1)*300
            c.execute('update samples set u=? where t=?',(used,t))
            for table,col in [('signal_attempt','ended'),('ledger','last_at')]:
                factor=weight/(1+j%2)
                c.execute('update '+table+' set inp=round(inp*?),outp=round(outp*?),rd=round(rd*?) '
                          'where '+col+' between ? and ?',(factor,factor,factor,t-299,t))
        c.execute('update signal_attempt set total=inp+outp+rd')
        rows=self.image()[1];self.assertTrue(all(r[16] for r in rows[24:42]))
        self.assertLessEqual(sum(r[16] for r in rows[24:42]),4.00000001)
        self.assertFalse(any(r[16] for r in rows[42:]))
        for change in ["update samples set u=5 where t=(select max(t) from samples)",
                       "delete from samples where t=(select max(t) from samples)",
                       "update signal_attempt set lost=1 where ended="+str(t-199)]:
            c.execute('savepoint broken');c.execute(change)
            rejected=self.image()[1]
            self.assertEqual(rows[:36],rejected[:36]);self.assertFalse(any(r[16] for r in rejected[36:]))
            c.execute('rollback to broken');c.execute('release broken')

    def test_no_renewal_shortcut_on_weak_or_inconsistent_evidence(self):
        for cause in ('correction','gap','not_zero','drift','lost','flat','again','expired_seed','jitter','earlier'):
            with self.subTest(cause=cause):
                edge=self.renewed_dense(6,change=cause!='correction',gap=cause=='gap',base=int(cause=='not_zero'))
                c=self.c;cut=edge
                if cause in ('jitter','earlier'):
                    deadline=self.start+604800+(1 if cause=='jitter' else -3600)
                    c.execute('update samples set r=? where t>=?',(deadline,edge))
                if cause=='drift':c.execute('update samples set u=u+1 where t>?',(edge,))
                if cause=='lost':c.execute('update signal_attempt set lost=1 where ended between ? and ?',(edge,edge+200))
                if cause=='flat':c.execute('update samples set u=0 where t>?',(edge,))
                if cause=='again':
                    cut=edge+900
                    c.execute('insert into samples values(?,0,?)',(cut,cut+604800))
                    c.execute('update samples set r=?,u=u-4 where t>?',(cut+604800,cut))
                if cause=='expired_seed':c.execute('delete from samples where t=?',(edge-30,))
                self.assertFalse(any(r[16] for r in self.image()[1] if r[14]>cut))

    def test_quiet_posting_is_reserved_not_a_permanent_stop(self):
        import plan_audit
        edge=self.renewed_dense(12)-30; c=self.c
        # Six active ticks, then the meter advances by itself twice. Both
        # later batches need their own movement; neither may spend the step.
        for i in range(1,13):
            t=edge+i*300
            for table,col in [('signal_attempt','ended'),('ledger','last_at')]:
                c.execute('update '+table+' set inp=inp/5,outp=outp/5,rd=rd/5 where '+col+' between ? and ?',(t-299,t))
            c.execute('update samples set u=? where t=?',([0,1,1,1,1,2,3,4,4,5,6,6][i-1],t))
        c.execute('update signal_attempt set total=inp+outp+rd')
        for t,u in [(edge+1800,3),(edge+2700,5)]:
            c.execute('insert into samples values(?,?,?)',(t+50,u,edge+30+604800))
        status,rows=self.image()
        self.assertTrue(all(row[16] for row in rows[24:]))
        for group in [rows[36:42],rows[42:]]:
            self.assertLessEqual(sum(row[16] for row in group),1+1e-8)
        self.assertFalse(status and status[-1])
        report=plan_audit.report(c,self.start-1,self.last)
        self.assertGreaterEqual(report['difference'],2-1e-8)
        self.assertEqual([s['observed'] for s in report['segments'] if s.get('method')=='meter-resume'],[1,1])
        for sql,args in [
            ('update signal_attempt set lost=1 where ended=?',(edge+1900,)),
            ('update samples set u=3 where t>? and t<=?',(edge+1850,edge+2700)),
            ("insert into signal_monitor(t,kind,available_at) values(?,'CONSUMED_VERIFIED',?)",(edge+1860,self.last)),
            ('update samples set r=r+180 where t>?',(edge+1850,)),
            ('delete from samples where t>? and t<?',(edge+1850,edge+2700)),
        ]:
            with self.subTest(change=sql):
                c.execute('savepoint fault');c.execute(sql,args)
                try:
                    altered=self.image()[1]
                    self.assertEqual(altered[:36],rows[:36]);self.assertFalse(any(r[16] for r in altered[36:42]))
                finally:c.execute('rollback to fault');c.execute('release fault')

    def test_sparse_resume_checks_disjoint_future_batches(self):
        import plan_audit
        self.cycles=6;self.setUp();self.dense(3);c=self.c
        edge=self.start+3600; reset=edge+30+604800
        c.execute('insert into samples values(?,0,?)',(edge+30,reset))
        c.execute('update samples set r=?,u=u-18 where t>?',(reset,edge+30))
        anchor=edge+1800
        c.execute('insert into samples values(?,10,?)',(anchor+50,reset))
        # Frozen forecasts .36, .36, .90; readings 0, 1, 1. Independent
        # six-tick checks beat both zero and the previous mean, even though
        # no single phase explains both integer steps.
        for i in range(18):
            t=anchor+(i+1)*300;factor=(.06 if i<12 else .15)/(1+i%2)
            c.execute('update samples set u=? where t=?',(10+int(i>=7)+int(i>=12),t))
            for table,col in [('signal_attempt','ended'),('ledger','last_at')]:
                c.execute('update '+table+' set inp=round(inp*?),outp=round(outp*?),rd=round(rd*?) '
                          'where '+col+' between ? and ?',(factor,factor,factor,t-299,t))
        c.execute('update signal_attempt set total=inp+outp+rd')
        before=self.image()[1];self.assertTrue(all(r[16] for r in before))
        self.assertLessEqual(sum(r[16] for r in before[36:]),2)
        audit=plan_audit.report(c,self.start-1,self.last)['segments'][-1]
        self.assertEqual((audit['method'],audit['checks'],audit['provisional']),('meter-batches',3,True))
        c.execute('delete from samples where t=?',(t,))
        self.assertTrue(all(r[16] is None for r in self.image()[1][60:]))

    def test_sparse_integer_steps_after_dense_run_remain_priced(self):
        import plan_audit
        self.cycles=6;self.setUp();self.dense(3);c=self.c
        edge=self.start+3600
        for table,col in [('signal_attempt','ended'),('ledger','first_at')]:
            extra=',total=total/5' if table=='signal_attempt' else ''
            c.execute('update '+table+' set inp=inp/5,outp=outp/5,rd=rd/5'+extra+' where '+col+'>?',(edge,))
        c.execute('update samples set u=18+cast((u-18+2)/5 as int) where t>?',(edge,))
        status,rows=self.image()
        audit=plan_audit.report(c,self.start-1,self.last)['segments'][-1]
        self.assertEqual((audit['method'],audit['checks']),('meter-triplets',8))
        self.assertEqual(len(rows),72)
        self.assertTrue(all(r[16] for r in rows))
        self.assertLessEqual(sum(r[16] for r in rows),25.00000001)
        self.assertFalse(status and status[-1])
        self.assertEqual(self.image()[1],rows)
        c.execute('update samples set u=u+3 where t=?',(self.last,))
        self.assertTrue(all(r[16] is None for r in self.image()[1][-2:]))

    def test_dense_work_uses_independent_forward_readings(self):
        self.dense();c=self.c
        status,rows=self.image()
        self.assertEqual(len(rows),24)
        self.assertTrue(all(r[16] and r[16]>0 for r in rows))
        self.assertLessEqual(sum(r[16] for r in rows),18+1e-8)
        self.assertFalse(status and status[-1])  # not 2h validation
        self.assertEqual((status,rows),self.image())
        c.execute('delete from samples where t=?',(self.last,))
        self.assertTrue(all(r[16] is None for r in self.image()[1]))

    def test_dense_ambiguous_or_unowned_stays_reserved(self):
        self.dense();c=self.c
        c.execute('delete from ledger where last_at<=?',(self.start+300,))
        c.execute("update signal_attempt set aux='compression',profile='p',sid=null where ended=?",(self.last-199,))
        rows=self.image()[1]
        self.assertIsNone(rows[-1][16]);self.assertTrue(rows[-2][16])
        self.assertLess(sum(r[16] or 0 for r in rows),17)

    def test_dense_faults_are_local_and_recovery_needs_fresh_evidence(self):
        self.cycles=8;self.setUp();self.dense(4);c=self.c
        for ix in (12,26):
            c.execute('update signal_attempt set lost=1 where ended=?',(self.start+ix*300+100,))
        rows=self.image()[1]
        self.assertEqual([i for i,r in enumerate(rows) if r[16] is None],[24,25,52,53])
        c.execute('delete from samples where t>?',(self.start+38*300,))
        rows=self.image()[1]
        self.assertTrue(all(r[16] is None for r in rows[52:]))
        self.assertTrue(all(r[16] for r in rows[26:52]))

    def test_dense_no_credit_across_gap_reset_or_meter_outlier(self):
        for cause in ('gap','reset','outlier','duplicate','flat'):
            with self.subTest(cause=cause):
                self.setUp();self.dense();c=self.c
                if cause=='gap':c.execute('delete from samples where t>? and t<?',(self.start+1200,self.start+2400))
                if cause=='reset':c.execute('update samples set u=u-9,r=r+1800 where t>=?',(self.start+1800,))
                if cause=='outlier':c.execute('update samples set u=u+5 where t=?',(self.last,))
                if cause=='duplicate':c.execute("update signal_attempt set receipt='same' where ended>?",(self.last-300,))
                if cause=='flat':c.execute('update samples set u=0')
                self.assertFalse(any(r[16] is not None for r in self.image()[1]))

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

    def test_calibration_selects_its_own_cycle_not_the_entire_history(self):
        import calibration
        self.cycles=4;self.setUp(); c=self.c; threshold=self.start+12*7200
        # In the second cycle only the main counters are present; auxiliary
        # receipts remain unowned. A union would spend their reserve twice.
        self.d.execute("delete from session_model_usage where task!='' and first_seen>?",(threshold,))
        for db,table,col in [(self.d,'session_model_usage','first_seen'),(self.d,'sessions','started_at'),(c,'signal_attempt','ended')]:
            db.execute("update "+table+" set model='gpt-6.3-astra' where "+col+">?",(threshold,))
        self.dense(2); edge=self.start+3600; new=edge+30; cut=edge+3000
        c.execute('insert into samples values(?,0,?)',(new,new+604800))
        c.execute('update samples set u=u-18,r=? where t>?',(new+604800,new))
        c.execute('delete from samples where t>=?',(cut,))
        before=self.image()[1];self.assertTrue(all(r[16] for r in before[:24]))
        c.execute('insert into samples values(?,15,?)',(cut,new+604800))
        progress=[]; status=[]
        primary=calibration.shares(c,self.start-1,self.last,progress,status)
        self.assertEqual(list(primary.values()),[2.])
        _,pages=bridge.freeze(c,dict(epoch=self.start-1,collected=self.last),13)
        data=[json.loads(gzip.decompress(p)) for p in pages.values()]
        rows=sorted((r for page in data for r in page['ledger']),key=lambda r:r[14])
        self.assertEqual(rows[:24],before[:24])
        self.assertEqual([r[16] for r in rows[24:]],[None]*9+[2.,None,None])
        self.assertEqual(data[0]['calibration'],[list(x) for x in progress])
        self.assertEqual(data[0]['attribution_v2'],[list(x) for x in status])

    def test_primary_precedence_is_local_and_a_correction_does_not_split_it(self):
        import pooled
        self.capture(); c=self.c; split=self.start+10*7200
        c.execute('insert into samples values(?,0,?)',(split+30,split+30+604800))
        c.execute('update samples set u=u-15,r=? where t>?',(split+30+604800,split+30))
        before=self.image()[1]
        self.assertTrue(pooled.project(c,self.start-1,self.last,alternative=True)[0])
        self.assertTrue(all(r[16] for r in before[:20]))
        c.execute('update ledger set pp=.25 where first_at in (?,?)',(self.start+300,split+300))
        rows=self.image()[1]
        self.assertEqual(rows[:20],before[:20])  # original pooled primary wins here
        self.assertEqual([r[16] for r in rows[20:]],[.25,None,None,None])
        c.execute('update ledger set pp=99 where first_at=?',(split+300,))
        self.assertIsNone(self.image()[1][20][16])  # never reveal an unfunded disk map
        c.execute('update ledger set pp=.25 where first_at=?',(split+300,))
        c.execute('update samples set r=?',(self.start+604800,))  # correction, not renewal
        self.assertIsNone(self.image()[1][20][16])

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

    def prior_aux(self,review=False):
        if review:
            self.d.execute("update session_model_usage set task='background_review' where session_id='session11' and task!=''")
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
        if review:
            self.c.execute("update signal_attempt set kind='post_api_request',aux=null where sid='tag11' and kind='post_auxiliary_call'")
        self.capture(); self.capture()

    def test_other_model_cannot_claim_a_review_receipt(self):
        self.prior_aux(True)
        end=self.start+11*7200+301
        for model,allowed in [('gpt-6.1-terra',True),('openai/gpt-6.3-astra',False),('unknown',False)]:
            with self.subTest(model=model):
                self.c.execute('savepoint overlap')
                try:
                    self.c.execute("""update ledger set last_at=?,model=? where last_at=(
                        select min(last_at) from ledger where task='principal')""",(end+1,model))
                    self.capture()
                    routes=json.loads(self.c.execute("select v from pace_meta where k='codex_routes'").fetchone()[0])[2]
                    self.assertEqual('background_review' in routes.values(),allowed)
                finally:self.c.execute('rollback to overlap');self.c.execute('release overlap')

    def test_prediction_ignores_duplicate_or_unsupported_evidence(self):
        self.dense(); c=self.c
        c.execute('delete from samples where t=?',(self.last,))
        c.execute("update signal_attempt set receipt='duplicate' where ended>=?",(self.last-200,))
        self.assertTrue(all(h is None for _,_,h in self.hints()[-2:]))
        c.execute("update ledger set model='unknown'")
        self.assertFalse(any(h for _,_,h in self.hints()))

    def test_pre_cut_review_requires_distinct_same_owner_api_receipt(self):
        self.prior_aux(True)
        self.assertTrue(self.image()[1][-1][16])
        end=self.start+11*7200+301
        for sql in ["update signal_attempt set sid='unrelated' where ended=?",
                    "update signal_attempt set aux='vision' where ended=?",
                    "update signal_attempt set receipt='same' where ended<=?",
                    "update ledger set last_at=? where last_at=(select max(last_at) from ledger where task='principal')"]:
            with self.subTest(change=sql):
                self.c.execute('savepoint conflict');self.c.execute(sql,(end,))
                try:
                    self.capture();self.assertIsNone(self.image()[1][-1][16])
                finally:self.c.execute('rollback to conflict');self.c.execute('release conflict')

    def test_pre_cut_aux_single_delta_needs_current_route_and_receipt(self):
        self.prior_aux()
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

    def test_cold_prefix_survives_loss_against_mean_at_flat_block_edge(self):
        import plan_audit
        self.capture(); c=self.c; edge=self.start+10*7200; left=edge-7200
        # Six clean training blocks. Three checks beat the mean, but four
        # do not. Each absolute prediction error is still below one point.
        for i,scale in enumerate((7,8,7,6),6):
            at=self.start+i*7200+300
            for table,col in [('signal_attempt','ended'),('ledger','last_at')]:
                c.execute('update '+table+' set inp=inp*?1/?2,outp=outp*?1/?2,rd=rd*?1/?2 '
                          'where '+col+' between ?3 and ?3+1',(scale,4*(1+i%2),at))
        c.execute('update signal_attempt set total=inp+outp+rd')
        c.execute('delete from samples where t>=?',(edge,))
        c.execute('update samples set u=15 where t>?',(left+300,))
        before=self.image()[1]; self.assertTrue(all(r[16] for r in before[:20]))
        c.execute('insert into samples values(?,15,?)',(edge,self.start+604800))
        status,rows=self.image()
        self.assertEqual(rows,before)
        self.assertFalse(status and status[-1])  # not a currently active fit
        self.assertTrue(all(r[16] is None for r in rows[20:]))
        self.assertLessEqual(sum(r[16] for r in rows[:18]),13+1e-8)
        self.assertLessEqual(sum(r[16] for r in rows[18:20]),2+1e-8)
        # Replay current evidence, not a saved set of shares. A revoked
        # receipt must still occupy the corresponding part of the prefix.
        c.execute("update signal_attempt set aux='compression',profile='p',sid=null where ended=?",(self.start+301,))
        changed=self.image()[1]; self.assertIsNone(changed[1][16])
        reserve=plan_audit.report(c,self.start-1,self.last)['segments'][0]['reserve']['compression'][1]
        self.assertAlmostEqual(reserve,rows[1][16])
        self.assertLessEqual(sum(r[16] or 0 for r in changed[:18])+reserve,13+1e-8)
        # No partial with a funded last block existed at the preceding cut.
        c.execute('update samples set u=13 where t>? and t<?',(left,edge))
        self.assertEqual(self.image()[1][:18],changed[:18])
        self.assertFalse(any(r[16] for r in self.image()[1][18:]))
        c.execute('update signal_attempt set lost=1 where ended=?',(left-7200+300,))
        self.assertFalse(any(r[16] for r in self.image()[1]))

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
