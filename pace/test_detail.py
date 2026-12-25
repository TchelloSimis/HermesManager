import telemetry as t,sqlite3,tempfile,unittest,os
from pathlib import Path
class Detail(unittest.TestCase):
 def test_missing(self):
  with tempfile.TemporaryDirectory(dir=os.environ['TMPDIR']) as d:
   p=Path(d)/'db';c=sqlite3.connect(':memory:');t.schema(c)
   with sqlite3.connect(p) as db:
    db.executescript("create table sessions(id,source);insert into sessions values('A','cron');create table session_model_usage(session_id,model,billing_provider,billing_mode,task,billing_base_url,api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens);insert into session_model_usage values('A','m','p','','','',1,10,0,0,0,0);")
   db.close()
   def collect(at,profiles):
    t.capture(c,profiles,b'qa',at);return t.page(c,'detail-0')
   profiles={'qa':p};self.assertEqual(collect(1,profiles)['failed'],0);self.assertEqual(collect(301,profiles)['failed'],0)
   backup=p.rename(p.with_suffix('.offline'));self.assertEqual(collect(601,profiles)['failed'],1);self.assertEqual(collect(602,{})['failed'],1);backup.rename(p)
   with sqlite3.connect(p) as db:db.execute('update session_model_usage set input_tokens=30')
   self.assertEqual(collect(901,profiles),dict(failed=0,details=[],more=False));db.execute('update session_model_usage set input_tokens=32');db.commit();self.assertEqual(collect(1201,profiles)['details'][0][9],2);db.close();c.close()
 def test_capture(self):
  with tempfile.TemporaryDirectory(dir=os.environ['TMPDIR']) as d:
   p=Path(d)/'db';bad=Path(d)/'broken';bad.touch();dest=sqlite3.connect(':memory:');t.schema(dest)
   db=sqlite3.connect(p);db.executescript('''create table sessions(id,source,body);insert into sessions values('SECRET','cron','SECRET');create table session_model_usage(session_id,model,billing_provider,billing_mode,task,billing_base_url,api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens);insert into session_model_usage values('SECRET','test','openai-codex','subscription_included','','SECRET',10,100,1,2,3,4);''')
   def collect(at):
    db.commit();t.capture(dest,{'bad':bad,'ok':p},b'test',at);return t.page(dest,'detail-0')
   self.assertFalse(collect(1)['details']);db.execute('update session_model_usage set input_tokens=120,api_call_count=11');r=collect(301);self.assertEqual(r['failed'],1);self.assertEqual(r['details'][0][4:],('rotina','test','assinatura','principal',1,20,0,0,0,0));self.assertNotIn('SECRET',str(list(dest.iterdump())));self.assertEqual(collect(601),r);self.assertFalse(t.page(dest,'detail-1')['details']);db.execute('update session_model_usage set input_tokens=200');self.assertEqual(collect(2000),r);db.execute('update session_model_usage set input_tokens=1');self.assertEqual(collect(2300),r);db.close();dest.close()
