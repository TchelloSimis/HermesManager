import unittest,sqlite3,tempfile,pathlib,json,telemetry
class Archive(unittest.TestCase):
 def test_replay(self):
  with tempfile.TemporaryDirectory() as tmp:
   path=pathlib.Path(tmp)/'s.db'; db=sqlite3.connect(path);db.executescript("create table sessions(id,source,model);create table messages(session_id,role,timestamp,content);insert into sessions values('secret','cron','m');insert into messages values('secret','assistant',97199,'private'),('secret','assistant',97200,'private'),('secret','user',97201,'private');");db.close()
   c=sqlite3.connect(':memory:');telemetry.schema(c)
   for _ in range(2):telemetry.archive(c,{'test':path},b'qa',100000)
   page=telemetry.page(c,'detail-0');rows=page['archive'];self.assertEqual([r[0] for r in rows],[93600,97200]);self.assertEqual(sum(r[5] for r in rows),2);self.assertNotIn('secret',json.dumps(page));self.assertNotIn('private',json.dumps(page));path.unlink();telemetry.archive(c,{'test':path},b'qa',100100);self.assertEqual(telemetry.page(c,'detail-0')['archive'],rows)
