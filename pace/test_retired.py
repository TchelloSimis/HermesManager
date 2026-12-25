"""Only the standing profile is authoritative for this private release."""
import sqlite3, unittest, os, tempfile, time,sys
from pathlib import Path
from unittest.mock import patch
from contextlib import closing
import bridge as b
from test_lastro import SCHEMA
class Single(unittest.TestCase):
 def test_cutover(self):
    with tempfile.TemporaryDirectory(dir=os.environ['TMPDIR']) as tmp:
        h=Path(tmp);src=h/'.hermes/state.db';src.parent.mkdir()
        with closing(sqlite3.connect(src)) as db:db.executescript(SCHEMA)
        with patch.multiple(b,HOME=h,ROOT=h/'.local/state/hermes-pace',LOG=h/'Desktop/Codex Auto Reset.log'):
            b.init();stamp=int(time.time())-10
            with closing(b.database()) as c,c:
                b.activate(c,stamp)
                c.execute('insert into samples values(?,?,?)',(stamp+1,61,stamp+86400))
                c.executemany('insert into coverage values(?,?,0)',[(n,stamp) for n in ('paulo','clovis','matias','denis')])
                c.execute('insert into archive values(?,?,?,?,?,?)',(stamp+1,'paulo','1'*12,'chat','unknown',2));c.commit()
                self.assertEqual(b.sources(),{'default':src});b.collect(b.sources())
                self.assertEqual(c.execute('select agent,ok from coverage').fetchall(),[('default',1)])
                self.assertTrue(b.telemetry.ready(c));self.assertEqual(b.telemetry.epoch(c),stamp)
                self.assertEqual(c.execute('select n from archive').fetchall(),[(2,)])
                self.assertEqual(c.execute('select u from samples').fetchall(),[(61,)])
                src.rename(src.with_suffix('.off'));b.collect(b.sources());self.assertFalse(b.telemetry.ready(c))
                self.assertEqual(c.execute('select agent,ok from coverage').fetchall(),[('default',0)])
                self.assertFalse((src.parent/'profiles').exists())
