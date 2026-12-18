"""Check exactly the command an agent would generate, with synthetic inputs only."""
import json
from pathlib import Path
import shlex
import sqlite3
import subprocess
import sys
import tempfile
import time
import unittest


class StatusLine(unittest.TestCase):
    def setUp(self):
        tmp = self.enterContext(tempfile.TemporaryDirectory())
        self.state = Path(tmp).resolve()/"dados de teste ' A"
        self.plan = Path(__file__).resolve().with_name('plan.py')
        self.cmd = [sys.executable, '-IB', str(self.plan), '--state', str(self.state), '--provider']

    def call(self, argv, data=''):
        return subprocess.run(argv, input=data, text=True, capture_output=True, timeout=8)

    def test_generated_command(self):
        result = self.call(self.cmd + ['anthropic','--suggest'])
        self.assertEqual(result.returncode,0)
        self.assertFalse(self.state.exists())
        line = json.loads(result.stdout)['statusLine']
        self.assertEqual(line['type'],'command')
        argv = shlex.split(line['command'])
        self.assertEqual(argv,self.cmd + ['anthropic','--source','claude-statusline','--display'])
        self.state.mkdir(mode=0o700)
        now = int(time.time())
        db = self.state/'pace.db'
        c = sqlite3.connect(db);self.addCleanup(c.close);db.chmod(0o600)
        c.executescript('CREATE TABLE pace_meta(k text primary key,v); CREATE TABLE samples(t integer primary key,u real,r integer);')
        c.executemany('insert into pace_meta values(?,?)',[('format','pace-public-v2'),('provider','anthropic'),('epoch',now-100),('last_good',now-20)])
        c.commit()
        doc = dict(rate_limits={'five_hour':{'used_percentage':97,'resets_at':now+600}},session_id='private-example-do-not-copy')
        res = self.call(argv,json.dumps(doc))
        self.assertIn('indisponível',res.stdout);self.assertEqual(res.returncode,0)
        self.assertEqual(c.execute('select count(*) from samples').fetchone()[0],0)
        doc['rate_limits']['seven_day']={'used_percentage':3.5,'resets_at':now+86400}
        res = self.call(argv,json.dumps(doc))
        self.assertEqual(res.stdout.strip(),'Claude · semana: 3.5% usado');self.assertEqual(res.stderr,'')
        self.assertEqual(c.execute('select u,r from samples').fetchall(),[(3.5,now+86400)])
        self.assertNotIn(b'private-example-do-not-copy',db.read_bytes())

    def test_other_providers_do_not_get_the_hook(self):
        for args in [['codex','--suggest'],['anthropic','--suggest','--used','30'],['anthropic']]:
            output = self.call(self.cmd+args)
            self.assertNotEqual(output.returncode,0);self.assertEqual(output.stdout,'')
        self.assertFalse(self.state.exists())


if __name__ == '__main__':unittest.main()
