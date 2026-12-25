import unittest,weighted
class Renewal(unittest.TestCase):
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
