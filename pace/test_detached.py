import unittest,sqlite3,telemetry
class Fallback(unittest.TestCase):
    def setUp(self):
        self.c=sqlite3.connect(':memory:')
        self.c.executescript("""create table ledger(first_at,last_at,id);
        create table signal_attempt as select 'post_api_request' kind,'openai-codex' provider,'other' platform,'success' outcome,
        'gpt-6.3-astra' model, 'a' profile,'b' sid,'c' turn,'d' req,'e' receipt,1 ordinal,1 requests,0 lost,0 failed,0 retry,
        7400 started,7402 ended,7410 available_at,10 inp,3 outp,2 rd,0 wr,1 reason,15 total,'stop' finish,null parent;""")
    def rows(self):return telemetry.detached(self.c,7000,8000)['ledger']
    def test_replay(self):
        rows=self.rows();self.assertEqual(rows,self.rows());self.assertEqual(len(rows),1)
        self.assertEqual(rows[0][8:17],(1,10,3,2,0,1,7400,7402,None))
        self.assertEqual(self.c.execute('select count(*) from ledger').fetchone()[0],0)
        self.c.execute("insert into ledger values(7399,7410,'x')");self.assertFalse(self.rows())
    def test_duplicate(self):
        self.c.execute('insert into signal_attempt select * from signal_attempt');self.assertFalse(self.rows())
    def test_invalid(self):
        for expr in ('lost=1','total=16','available_at=8100','ordinal=2','failed=1','finish=null','retry=1','started=6999','parent=1','rd=-1','receipt=null','requests=2'):
            with self.subTest(expr=expr):
                self.c.execute('update signal_attempt set '+expr);self.assertFalse(self.rows());self.c.rollback()
