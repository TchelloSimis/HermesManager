import unittest
import weighted
import pooled


class Weights(unittest.TestCase):
    def test_prices_alias_and_reasoning(self):
        for model in pooled.MODELS:
            self.assertEqual(weighted.weights(model,(1,2,3)),
                             weighted.weights('openai/'+model+'-900k',(1,2,3)))
        self.assertEqual(weighted.weights('gpt-6.3-astra',(1000000,1000000,1000000)),(48.4,6.05))
        self.assertEqual(weighted.weights('gpt-6.1-terra',(1000000,1000000,1000000)),(6.05,6.05))
        self.assertIsNone(pooled.vector('other',1,2,3,0,0))
        self.assertIsNone(pooled.vector('gpt-6.1-terra',1,2,3,0,3))

    def segment(self, raw):
        s=weighted.Segment(0)
        for i in range(12):
            astra=i%2==0
            model='gpt-6.3-astra' if astra else 'gpt-6.1-terra'
            size=(1+i%3) if not raw else 1
            x=(200*size,10*size,1000*size)
            for k in range(2):
                s.observe(model,x,200*(i+1)+75*k,str(i*2+k),k)
                s.add((200*(i+1)+75*k,200*(i+1)+75*k,i*2+k,x,model,1))
            self.assertTrue(s.close(8 if raw and astra else size,True))
        return s

    def test_separate_price_and_normalized_hypotheses(self):
        for absolute in [True,False]:
            s=self.segment(absolute)
            self.assertEqual(s.qualify(),0 if absolute else 1)
            answers={0:.1};self.assertTrue(s.publish(answers,10))
            self.assertEqual(answers[0],.1)
            self.assertLessEqual(sum(answers.values()),10.100001)
            self.assertAlmostEqual(answers[1]/answers[2],8 if absolute else .5)

    def test_excess_mass_or_no_budget_withholds(self):
        s=self.segment(False); result={}
        self.assertIsNone(s.publish(result,0))
        s.add((1,1,100,(5,5,5),'gpt-6.3-astra',1))
        self.assertTrue(s.publish(result,50))
        self.assertNotIn(100,result)

    def test_bias_requires_forward_gain_and_recent_agreement(self):
        rows=[(x*.94,x) for x in [1,2,3]*6]
        self.assertEqual(weighted.correction(rows[:11]),1.)
        self.assertAlmostEqual(weighted.correction(rows),1/.94)
        self.assertEqual(weighted.correction([(2,2)]*18),1.)
        self.assertEqual(weighted.correction(rows[:12]+[(x*1.08,x) for x in [1,2,3]*2]),1.)
        self.assertEqual(weighted.correction(rows+[(1.,5.)]),1.)
        self.assertAlmostEqual(weighted.correction([(1.05*x,x) for x in [1,2,3]*6]),1/1.05)

    def test_secondary_can_only_correct_matched_rows_and_spare_budget(self):
        for spare in (True,False):
            s=self.segment(False)
            for i in range(12):s.compare('fit',.95*(1+i%3),1+i%3,[i*2,i*2+1])
            s.compare('fit',1,1,[100])
            s.add((1,1,100,(1,1,1),'gpt-6.3-astra',1))
            results={i*2+k:.475*(1+i%3) for i in range(12) for k in range(2)}
            results[100]=.01
            before=sum(results.values());s.publish(results,2 if spare else 0)
            self.assertEqual(results[100],.01)
            self.assertLessEqual(sum(results.values()),24)
            if spare:self.assertGreater(sum(results.values()),before)
            else:self.assertAlmostEqual(sum(results.values()),before)

    def test_recovery_uses_fresh_holdouts_not_prior_budget(self):
        model='gpt-6.1-terra';prior=self.segment(False)
        for anomalous in [True,False]:
            s=weighted.Segment(3000,prior.seed())
            for i,y in enumerate([1,2,3]):
                for k in range(2):
                    x=(200*y,10*y,1000*y);t=3200+i*200+k*75
                    s.observe(model,x,t,str(t),k);s.add((t,t,i*2+k,x,model,1))
                self.assertTrue(s.close(8 if anomalous else y,True)); result={}
                s.publish(result,6)
                if i<2 or anomalous:self.assertFalse(result)
            if not anomalous:
                self.assertEqual(len(result),6);self.assertLessEqual(sum(result.values()),6.000001)
                self.assertEqual(s.training,0)

    def test_rate_table_cannot_silently_diverge(self):
        for name in weighted._RATES:
            self.assertTrue(pooled.supported(name))
            self.assertTrue(pooled.supported('openai/'+name+'-900k'))
        self.assertFalse(pooled.supported('openai/gpt-unknown'))

    def test_flat_forecasts_cannot_validate_on_a_reset(self):
        s=weighted.Segment(3000,self.segment(False).seed())
        model='gpt-6.1-terra'
        for i,y in enumerate([0,1,1]):
            for k in range(2):
                x=(200,10,1000); at=3200+i*200+75*k
                s.observe(model,x,at,str(at),k);s.add((at,at,i*2+k,x,model,1))
            self.assertTrue(s.close(y,True))
        result={};s.publish(result,2)
        self.assertEqual(result,{})
        self.assertIsNone(s.qualify())
