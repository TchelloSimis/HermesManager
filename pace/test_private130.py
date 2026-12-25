"""Private V2 protocol; synthetic monitor and ledger only."""
import gzip, json, sqlite3, unittest
import bridge, telemetry, signals_pace


class CalibrationWire(unittest.TestCase):
    def setUp(self):
        c=self.db=sqlite3.connect(':memory:'); self.addCleanup(c.close)
        telemetry.schema(c); signals_pace._schema(c)
        c.executescript("create table samples(t integer primary key,u,r); create table history(t,agent,id,kind,n); insert into pace_meta values('pace2','{}');")
        self.start=1700000100
        self.last=self.start+3000
        c.execute("insert into coverage values('default',?,1)",(self.last,))
        used=0
        for i,inc in enumerate([0,1,2,1,2,1,2,1,2,1,2]):
            used+=inc
            at=self.start+i*300
            # The private monitor rounds hours; the raw deadline changes on every sample.
            c.execute('insert into samples values(?,?,?)',(at,used,at+108000))
            c.execute("insert into signal_monitor(t,kind,resolution,available_at) values(?,'CHECK',3600,?)",(at,at))
            if inc:
                c.execute("insert into ledger values(?,'hour','test',?,'chat','gpt-6.3-astra','assinatura','principal',1,?,0,0,0,0,?,?,null,'private-route','openai-codex','principal',null,0)",(at,str(i),inc*1000,at-30,at-10))

    def pages(self):
        _,images=bridge.freeze(self.db,dict(epoch=self.start-1,collected=self.last),4)
        pages=[json.loads(gzip.decompress(img)) for i,img in sorted(images.items())]
        self.assertTrue(all('calibration' not in p for p in pages[1:]))
        self.assertNotIn('private-route',str(pages))
        self.assertTrue(all('five_hour' not in p and 'short_pp' not in p for p in pages))
        self.assertTrue(all(len(p['ledger'])==len(p['actors']) for p in pages))
        self.assertTrue(all(p['pace2']['provider']=='codex' for p in pages))
        rows=[r for p in pages for r in p['ledger']]
        self.assertTrue(all(len(r)==17 for r in rows))
        return pages[0].get('calibration'), [r[16] for r in rows]

    def test_readonly_progress_and_predictions(self):
        self.db.execute('pragma query_only=on')
        progress,points=self.pages()
        self.assertEqual(progress,[['week','gpt-6.3-astra','principal',6,9,4,True]])
        self.assertEqual(points,[None]*9+[2.0])
        self.assertEqual(self.db.execute('select count(pp) from ledger').fetchone()[0],0)

    def test_ambiguous_and_partial(self):
        self.db.execute("insert into reconciliation(agent,ambiguous) values('default',1)")
        self.assertEqual(self.pages(),(None,[None]*10))
        self.db.execute('delete from reconciliation');self.db.execute('update coverage set ok=0')
        self.assertEqual(self.pages(),(None,[None]*10))

    def test_verified_reset(self):
        self.db.execute("insert into signal_monitor(t,kind,available_at) values(?,'CONSUMED_VERIFIED',?)",(self.last-310,self.last))
        self.assertEqual(self.pages(),([['week','gpt-6.3-astra','principal',1,2,0,False]],[None]*10))

    def test_unknown_model(self):
        self.db.execute("update ledger set model='gpt-6.3-astra-lite'")
        self.assertEqual(self.pages(),(None,[None]*10))
