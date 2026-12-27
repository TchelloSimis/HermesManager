import unittest,weighted
class Renewal(unittest.TestCase):
    def test_independent_renewal_fit_is_rebuilt_and_validated_locally(self):
        # A training tick can be noisy even when the triple is exact.
        # The twelve following observations are strictly out of sample.
        train=[(2.,2),(1.,1),(1.,1)]*3+[(1.,1),(1.,3),(2.,0)]
        check=[(.25,0),(1.75,2)]*6
        seed=weighted.renewal_rate
        self.assertEqual(seed(train+check),1.)
        self.assertIsNone(seed(train+check[:-1]))
        self.assertIsNone(seed(train+[(1.,1)]*12))
        self.assertIsNone(seed(train+check[:-1]+[(1.,4)]))
        self.assertIsNone(seed(train+[(w*2,y) for w,y in check]))
        self.assertIsNone(seed([(1.,0)]*12+check))

    def test_triples_freeze_both_predictions_before_the_group(self):
        run=weighted.MeterRun(0)
        run.forecasts.extend([(9,9,9,9),(1,1,2,3),(2,2,4,5),(3,3,6,7),
                              (1,0,1,2),(1,1,8,8),(1,0,9,9)])
        self.assertEqual(run.triplets(),[(3,1,6),(12,6,9)])
        self.assertFalse(run.supported([(1,1,0),(2,2,0)]*3+[(.99,2,0)]))

    def test_frozen_tail_does_not_requalify_or_hide_drift(self):
        run=weighted.MeterRun(0)
        def step(at,n,y):
            x=('gpt-6.3-astra',(n,0,0),at,str(at),None)
            return run.accept(at,y,[x],[])
        for i in range(12):
            y=i%2+1
            self.assertTrue(step(i+1,1000000*y,y))
        self.assertEqual(run.seed,1.)
        for i in range(13,37):self.assertTrue(step(i,10000,0))
        self.assertIsNone(run.seed)
        self.assertEqual(run.prefix[-1],'meter-tail')
        saved=run.prefix
        self.assertTrue(step(37,1000000,0))
        self.assertIsNone(run.frozen)
        self.assertTrue(step(38,10000,1))
        self.assertEqual(run.prefix,saved)

    def test_gap_mass_never_trains_later_rates(self):
        s=weighted.Segment(100)
        for i,size in enumerate([1,20,1]):
            s.observe('gpt-6.3-astra',(size*1000000,0,0),101+i,str(i),None)
            self.assertTrue(s.close(size,True,partial=i==1))
        self.assertEqual(s.closed,2)
        self.assertEqual(s.used,22)
        self.assertEqual(s.total[1],22)
        self.assertAlmostEqual(s.rates[1],1.)

    def test_meter_guard(self):
        s=weighted.Segment(1,(1,1.0));s.renewed=True
        for i in range(3):s.meter(.1,0)
        self.assertIsNone(s.provisional())
        s.meter(.25,1)
        self.assertEqual(1,s.provisional())
        self.assertIsNone(s.seed());self.assertIsNone(s.qualify())
        s.meter(1.1,0);self.assertIsNone(s.provisional())
    def test_prefix(self):
        s=weighted.Segment(1,(1,1.));s.renewed=True
        for i in range(1,6):
            x=(200000 if i<5 else 2000000,0,0);m='gpt-6.3-astra'
            s.observe(m,x,i*100,str(i),('p','s','post_api_request',None))
            s.meter(x[0]/1e6,int(i==4),i*100)
            s.add((100*i,100*i,i,x,m,1));s.close(int(i==4),False)
        self.assertIsNone(s.provisional());out={};s.publish(out,1)
        self.assertEqual(set(out),{1,2,3,4});self.assertAlmostEqual(sum(out.values()),.8)
    def test_delayed_step_does_not_erase_later_activity(self):
        s=weighted.Segment(1,(1,1.));s.renewed=True
        for w,y in [(.2,0),(.2,0),(.05,1),(.6,0),(.5,0),(0,1),(.4,0)]:s.meter(w,y)
        self.assertEqual(s.provisional(),1)
        s.meter(0,1);self.assertIsNone(s.provisional())
    def test_silent_jump_without_backlog_is_not_a_delay(self):
        s=weighted.Segment(1,(1,1.));s.renewed=True
        for w,y in [(.2,0),(.2,0),(.05,1),(.6,0),(0,1),(.95,0)]:s.meter(w,y)
        self.assertIsNone(s.provisional())
    def test_flat_interrupt(self):
        import pooled
        s=weighted.Segment(1,(1,1.));s.renewed=True
        left=(10000,3.,500000);right=(11201,3.,500000)
        self.assertFalse(pooled.flat_outage(left,right,{},s))
        for i in range(3):s.meter(.33,int(i==2),i+1)
        self.assertTrue(pooled.flat_outage(left,right,{},s))
        self.assertFalse(pooled.flat_outage(left,right,{11000},s))
        for end in [(11501,3.,500000),(11201,4.,500000),(11201,3.,500001)]:
            self.assertFalse(pooled.flat_outage(left,end,{},s))
        s.recovered_gap=True
        self.assertFalse(pooled.flat_outage(left,right,{},s))
        s.lower=s.upper=0.;s.meter(.25,1,5)
        self.assertEqual(s.earlier().provisional(),1)
        s.meter(0,1,6);self.assertIsNone(s.provisional())
    def test_no_reuse(self):
        for seed,renewed in [(None,True),((0,1),False)]:
            s=weighted.Segment(1,seed);s.renewed=renewed
            for i in range(5):s.meter(.2,int(i==3))
            self.assertIsNone(s.provisional())
