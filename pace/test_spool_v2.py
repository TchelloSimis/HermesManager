import os, sqlite3, tempfile, time, unittest
from pathlib import Path
from contextlib import closing
from unittest.mock import patch
import pace_observer as obs

class ObserverV2(unittest.TestCase):
    def test_names(self):
        for slug in ('gpt-6.3-astra-900k','gpt-6.1-terra','gpt-6.2-sol','gpt-6-luna'):
            self.assertEqual(obs.public_model(slug),slug)
        for slug in ('gpt-6.1-otheruser','gpt-6.3-astra/private','private','gpt-6-astra-900k.extra'):
            self.assertIsNone(obs.public_model(slug))
    def test_retention(self):
        with tempfile.TemporaryDirectory(dir=os.environ['TMPDIR']) as tmp:
            root=Path(tmp);path=root/obs.FILE;salt=obs.prepare(root);now=int(time.time());week=7*86400
            def add(at):
                with patch('pace_observer.time.time',return_value=at):
                    row=obs.event('post_api_request',{'model':'gpt-6.3-astra','usage':{'input_tokens':400},'session_id':'CANARY_SESSION'},salt)
                    self.assertEqual(obs.record(path,[row],0),0)
            def read():
                with closing(sqlite3.connect(path)) as c:
                    self.assertEqual(c.execute('pragma quick_check').fetchone(),('ok',));return [x[0] for x in c.execute('select received from observations order by seq')]
            for at in [now-week-1,now-week,now-100,now]:add(at)
            self.assertEqual(read(),[now-week,now-100,now]);self.assertEqual(obs.expire(root,now-80,now),2);self.assertEqual(read(),[now]);self.assertEqual(obs.expire(root,now-80,now),0)
            self.assertNotIn(b'CANARY_SESSION',path.read_bytes());self.assertEqual(obs.expire(root,now-80,now+week+1),1);self.assertEqual(read(),[])
            self.assertEqual(obs.prepare(root),salt)
    def test_bad_boundary(self):
        with tempfile.TemporaryDirectory(dir=os.environ['TMPDIR']) as tmp:
            root=Path(tmp);obs.prepare(root)
            for invalid in (0,-1,True,15.5,21):
                with self.assertRaises(ValueError):obs.expire(root,invalid,20)
            (root/obs.FILE).chmod(0o644)
            with self.assertRaises(PermissionError):obs.expire(root,1,20)
if __name__=='__main__':unittest.main()
