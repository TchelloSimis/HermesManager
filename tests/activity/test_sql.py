"""Run after compiling Queries.java with the app; pass SQL via stdin:
java -cp out:android.jar:classes.jar br.com.tchello.pace.Queries | python -B test_sql.py
"""
import sqlite3
import sys
import unittest

START = 100 * 86400 + 1800  # local day not aligned to UTC hours
DAY = (str(START), str(START + 86400))
HOUR = (str(START + 3600), str(START + 7200))


class QueryChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        lines = sys.stdin.read().splitlines()
        if len(lines) != 128:
            raise ValueError('Expected 128 queries from Queries.java')
        it = iter(lines)
        cls.sql = {(table, group, by_cost): [next(it) for _ in range(4)]
                   for table in ('ledger', 'detail', 'archive', 'act')
                   for group in range(4) for by_cost in (False, True)}

    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.executescript('''
            CREATE TABLE ledger(t INTEGER,span TEXT,a TEXT,id TEXT,k TEXT,model TEXT,origin TEXT,task TEXT,
                calls INTEGER,inp INTEGER,outp INTEGER,rd INTEGER,wr INTEGER,reason INTEGER,first_at INTEGER,last_at INTEGER,pp REAL);
            CREATE VIEW detail AS SELECT * FROM ledger;
            CREATE VIEW archive AS SELECT t,a,id,k,model,calls AS n FROM ledger;
            CREATE VIEW act AS SELECT t,a,id,k,calls AS n FROM ledger;
        ''')

    def put(self, at, n, kind='chat', origin='assinatura', span='hour', end=None, pp=None, reason=None):
        self.db.execute('INSERT INTO ledger VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                        (START+at if span!='unknown' else 0,span,'a',str(n),kind,'m',origin,'principal',
                         n,n*2,n*3,n*4,n*5,reason,START+at,START+(end if end is not None else at),pp))

    def fetch(self, table='ledger', group=0, by_cost=False):
        day, bars, hour, rank = self.sql[table, group, by_cost]
        total = self.db.execute(day, DAY).fetchone()
        slots = {r[-1]:r[:-1] for r in self.db.execute(bars, DAY)}
        selected = self.db.execute(hour, HOUR).fetchone()
        ranked = self.db.execute(rank, HOUR).fetchall()
        self.assertEqual(slots.get(1), selected if selected[6] else None)
        self.assertEqual(selected[6], sum(r[6] for r in ranked))
        return total, slots, selected, ranked

    def test_matrix(self):
        self.put(3600,1)
        self.put(3601,2,origin='outro provedor')
        self.put(7199,4,kind='rotina')
        self.put(7200,8)
        for table, group, by_cost in self.sql:
            with self.subTest(table=table,group=group,by_cost=by_cost):
                _, _, selected, rows = self.fetch(table,group,by_cost)
                events = table in ('act','archive')
                expected = 3 * (group!=2) + 4 * (group!=0)
                self.assertEqual(selected[7] or 0,expected)
                self.assertEqual(sum(r[7] for r in rows),expected)
                if not events:
                    self.assertEqual(list(selected[7:17:2]),[expected*i for i in range(1,6)])

    def test_bounds_and_precision(self):
        self.put(-1,1)
        self.put(0,2)
        self.put(3599,4,end=3600)
        self.put(3600,8,span='day')
        self.put(3601,16,span='unknown')
        self.put(7199,32)
        self.put(86399,64)
        self.put(86399,128,end=86400)
        self.put(86400,256)
        day, slots, _, _ = self.fetch()
        self.assertEqual(day[7],126)
        self.assertEqual({i:r[7] for i,r in slots.items()},{0:2,-1:28,1:32,23:64})

    def test_zero_partial_missing(self):
        self.put(3600,1,reason=0,pp=0)
        self.put(3700,2)
        self.put(7200,4,pp=0)
        _, slots, selected, _ = self.fetch()
        self.assertEqual(selected[17:19],(0,1))
        self.assertIsNone(selected[24])
        self.assertEqual(slots[2][17:19],(None,0))
        self.assertEqual(slots[2][24],0)
        self.assertNotIn(0,slots)

    def cost(self, model='gpt-6.3-astra', calls=1, inp=0, out=0, rd=0, wr=0, reason=None):
        self.db.execute('DELETE FROM ledger')
        self.put(3601, 1)
        self.db.execute('UPDATE ledger SET model=?,calls=?,inp=?,outp=?,rd=?,wr=?,reason=?',
                        (model,calls,inp,out,rd,wr,reason))
        return self.fetch()[2][25]

    def test_api_price_buckets(self):
        for model, rates in [
            ('gpt-6.3-astra-900k',(8,40,.4,10)), ('openai/gpt-6.1-terra-900k',(1,5,.05,1.25)),
            ('openai/gpt-6.3-astra',(8,40,.4,10)), ('gpt-6.2-astra',(8,40,.4,10)),
            ('gpt-6.2-sol',(2,10,.1,2.5)), ('gpt-6.1-sol',(2,10,.1,2.5)),
            ('gpt-6.1-terra',(1,5,.05,1.25)), ('gpt-6-luna',(.1,.5,.01,.125)),
            ('claude-opus-5-5',(4,20,.2,5)), ('claude-sonnet-5.5',(2,10,.1,2.5)),
            ('claude-haiku-5-5',(.1,.5,.01,.125))]:
            with self.subTest(model=model):
                expected=sum(a*b for a,b in zip(rates,(17,19,23,29)))/1e6
                self.assertAlmostEqual(self.cost(model,1,17,19,23,29,19),expected,places=12)
                self.assertAlmostEqual(self.cost(model,1,17,19,23,29,None),expected,places=12)

    def test_tiers_are_per_request(self):
        self.assertAlmostEqual(self.cost(inp=72000,rd=200000,out=5),(.576+.08+.0002))
        self.assertAlmostEqual(self.cost(inp=72000,rd=200000,wr=1,out=5),(1.152+.16+.00002+.0003))
        self.assertAlmostEqual(self.cost(calls=2,inp=72000,rd=200000,wr=1,out=5),(.576+.08+.00001+.0002))
        self.assertAlmostEqual(self.cost('claude-haiku-5-5',inp=100001),.0500005)
        self.assertAlmostEqual(self.cost('gpt-6-luna',rd=1),1e-8,places=12)

    def test_no_partial_dollar_totals(self):
        self.assertEqual(0,self.cost())
        for args in [dict(model='outro'),dict(model='gpt-6.3-astra-private'),dict(calls=0),
                     dict(out=None),dict(inp=None),dict(rd=None),dict(wr=None),dict(reason=1),dict(inp=-1)]:
            with self.subTest(args=args):
                self.assertIsNone(self.cost(**args))
        self.cost(out=5000)
        self.put(3650, 2, origin='outro provedor')
        self.assertIsNone(self.fetch()[2][25])
        self.assertIsNone(self.fetch(by_cost=True)[2][25])
        self.assertEqual(.2,self.fetch(by_cost=True)[3][0][25])
        self.assertIsNone(self.fetch(table='archive')[2][25])

    def test_weekly(self):
        self.put(3600,1,pp=.25)
        self.put(3601,2,pp=.125)
        self.assertEqual(self.fetch()[2][24],.375)
        self.put(3602,4,origin='outro provedor')
        self.assertIsNone(self.fetch()[2][24])
        self.db.execute("DELETE FROM ledger WHERE origin='outro provedor'")
        self.put(3603,8,pp=100)
        self.assertIsNone(self.fetch()[2][24])

    def test_ranking_uses_unrounded_prices_across_origins(self):
        self.cost(out=5001)
        self.put(3602, 2, origin='outro provedor')
        self.db.execute("UPDATE ledger SET model='gpt-6.1-terra',outp=40000,inp=0,rd=0,wr=0 WHERE id='2'")
        self.assertEqual([r[1] for r in self.fetch()[3]], ['2','1'])
        total, _, _, rows = self.fetch(by_cost=True)
        self.assertEqual([r[1] for r in rows], ['1','2'])
        self.assertAlmostEqual(total[25],.40004,places=10)


if __name__ == '__main__':
    unittest.main(verbosity=2)
