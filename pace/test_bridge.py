import unittest,tempfile,os,bridge as b,json,uuid,time,base64,ssl,urllib.request as http,threading
from unittest.mock import patch,Mock
import sys
class Check(unittest.TestCase):
 def setUp(self):
  self.adapter=Mock();self.adapter.workload.return_value=None
  fake=patch.dict(sys.modules,{'gateway_activity':self.adapter});fake.start();self.addCleanup(fake.stop)
  state=patch.object(b,'state',return_value=('active','A'));self.state=state.start();self.addCleanup(state.stop)
  self.addCleanup(setattr,b,'ROOT',b.ROOT);self.addCleanup(setattr,b,'ENABLE',b.ENABLE)
  tmp=tempfile.TemporaryDirectory(dir=os.environ.get('TMPDIR'));self.addCleanup(tmp.cleanup);b.ROOT=b.Path(tmp.name);b.init();b.pair('127.0.0.1',38443);b.ENABLE=True;self.pk=b.ec.generate_private_key(b.ec.SECP256R1());self.key=base64.b64encode(self.pk.public_key().public_bytes(b.serialization.Encoding.DER,b.serialization.PublicFormat.SubjectPublicKeyInfo)).decode();self.job=str(uuid.uuid4());self.pair=dict(key=self.key,op='pair',token=(b.ROOT/'token').read_text());b.api(self.pair)
 def req(self,op='restart',delay=0,cursor=0):
  t=int(time.time())+delay;sig=self.pk.sign(f'{op}:{t}:{self.job}:{cursor}'.encode(),b.ec.ECDSA(b.hashes.SHA256()));return dict(op=op,key=self.key,stamp=t,cursor=cursor,job=self.job,sig=base64.b64encode(sig).decode())
 def test_denials(self):
  with patch.object(b,'dispatch') as fn:
   for j in [self.req(delay=-120),dict(self.req(),key='wrong'),dict(self.req(),job=str(uuid.uuid4())),dict(self.pair,key='wrong')]:
    with self.assertRaises(Exception):b.api(j)
   b.ENABLE=False
   self.assertEqual(b.api(self.req())['job'],'rejected')
   self.assertEqual(b.api(self.req('status'))['job'],'rejected')
   b.ENABLE=True;self.assertEqual(b.api(self.req())['job'],'rejected')
   fn.assert_not_called()
 def test_recovery(self):
  with patch.object(b,'dispatch') as fn,patch.object(b,'state',return_value=('active','A')):
   self.assertEqual(b.api(self.req())['job'],'waiting');b.api(self.req());fn.assert_called_once();b.init();self.assertEqual(b.api(self.req('status'))['job'],'waiting')
   self.job2=self.job;self.job=str(uuid.uuid4())
   self.assertEqual(b.api(self.req())['job'],'rejected')
   self.job=self.job2
  with patch.object(b,'state',return_value=('active','B')):self.assertEqual(b.api(self.req('status'))['job'],'replaced')
 def test_busy_cooldown_and_uncertainty(self):
  now=int(time.time())
  with patch.object(b,'dispatch',side_effect=TimeoutError) as send,patch.object(time,'time',return_value=now) as clock:
   with self.assertRaises(TimeoutError):b.api(self.req())
   b.init();self.assertEqual(b.api(self.req())['job'],'waiting');send.assert_called_once()
   self.state.return_value=('inactive','B');self.assertEqual(b.api(self.req('status'))['job'],'waiting')
   self.state.return_value=('active','B');res=b.api(self.req('status'));self.assertTrue(res['busy']);self.assertEqual(res['job'],'replaced')
   self.job=str(uuid.uuid4());self.assertEqual(b.api(self.req())['job'],'rejected')
   clock.return_value=now+120;self.assertFalse(b.api(self.req('status'))['busy']);self.assertEqual(b.api(self.req('status'))['job'],'rejected')
   self.assertEqual(b.api(self.req())['job'],'rejected');send.assert_called_once()
 def test_work_status_only(self):
  with patch.object(b,'dispatch'):
   self.adapter.workload.return_value=0
   self.assertNotIn('work_count',b.api(self.req()));self.adapter.workload.assert_not_called()
   self.assertEqual(b.api(self.req('status'))['work_count'],0)
   for bad in (True,-1,None,1.5):
    self.adapter.workload.return_value=bad;self.assertNotIn('work_count',b.api(self.req('status')))
   self.adapter.workload.side_effect=OSError;self.assertNotIn('work_count',b.api(self.req('status')))
   self.adapter.workload.reset_mock();self.state.return_value=('inactive','A')
   self.assertNotIn('work_count',b.api(self.req('status')));self.adapter.workload.assert_not_called()
 def test_authenticated_status_fence_only(self):
  from contextlib import closing
  def count():
   with closing(b.database()) as db:return db.execute('select count(*) from jobs').fetchone()[0]
  original=self.job
  self.assertEqual(b.status(original)['job'],'unknown')
  for invalid in ('','test','-'*36,'0'*36,str(uuid.UUID(int=0)),original.upper()+'!'):
   self.job=invalid;self.assertEqual(b.api(self.req('status'))['job'],'unknown')
  self.job=original
  for bad in [dict(self.req('status'),key='wrong'),dict(self.req('status'),sig='bad'),self.req('status',delay=-200)]:
   with self.assertRaises(Exception):b.api(bad)
  self.assertEqual(count(),0)
  with patch.object(b,'dispatch') as send:
   b.ENABLE=False
   self.assertEqual(b.api(self.req('status'))['job'],'rejected')
   b.init();b.ENABLE=True
   self.assertEqual(b.api(self.req('status'))['job'],'rejected')
   self.assertEqual(b.api(self.req())['job'],'rejected');send.assert_not_called()
   self.assertEqual(count(),1);self.assertFalse(b.api(self.req('status'))['busy'])
 def race(self,first):
  from concurrent.futures import ThreadPoolExecutor
  entered,release,other=threading.Event(),threading.Event(),threading.Event()
  def hold():
   entered.set();self.assertTrue(release.wait(5));return 'active','A'
  def second(req):other.set();return b.api(req)
  self.state.side_effect=hold
  requests=[self.req(first),self.req('restart' if first=='status' else 'status')]
  with patch.object(b,'dispatch') as send,ThreadPoolExecutor(2) as pool:
   one=pool.submit(b.api,requests[0]);self.assertTrue(entered.wait(5))
   two=pool.submit(second,requests[1]);self.assertTrue(other.wait(5));release.set()
   result=[task.result(timeout=5)['job'] for task in (one,two)]
   b.init();result.append(b.api(self.req('status'))['job']);result.append(b.api(self.req())['job'])
   self.assertEqual(result,['rejected' if first=='status' else 'waiting']*4)
   self.assertEqual(send.call_count,int(first=='restart'))
 def test_status_first(self):self.race('status')
 def test_restart_first(self):self.race('restart')
 def test_other_receipts_untouched(self):
  from contextlib import closing
  with patch.object(b,'dispatch') as send:
   waiting=self.job;self.assertEqual(b.api(self.req())['job'],'waiting')
   self.state.return_value=('active','B')
   for self.job in ('','test',str(uuid.uuid4())):b.api(self.req('status'))
   with closing(b.database()) as db:
    self.assertEqual(db.execute('select status from jobs where id=?',(waiting,)).fetchone(),('waiting',))
   self.job=waiting;self.assertEqual(b.api(self.req('status'))['job'],'replaced')
   self.assertTrue(b.api(self.req('status'))['busy']);send.assert_called_once()
 def test_tls(self):
  with b.database() as c:
   c.executemany('insert into samples values(?,?,?)',((i,0,5000) for i in range(1,1100)))
   c.execute("insert into coverage values('default',1,1)");b.telemetry.archive(c,{},b'test',1)
  c.close();srv=b.serve('127.0.0.1',0);self.addCleanup(srv.server_close);self.addCleanup(srv.shutdown);threading.Thread(target=srv.serve_forever,daemon=True).start();url='https://127.0.0.1:%d/pace'%srv.server_port;ctx=ssl.create_default_context(cafile=str(b.ROOT/'cert.pem'))
  def post(j):return json.load(http.urlopen(url,json.dumps(j).encode(),context=ctx,timeout=8))
  with self.assertRaises(http.HTTPError) as e:post({})
  self.assertEqual(e.exception.code,403);a=post(self.req('sync'));assert len(a['samples'])>1000;self.assertEqual(post(self.req('sync',cursor=a['samples'][-1][0]))['samples'],[]);self.assertEqual(a['activity'],[]);print('TLS samples',len(a['samples']))
if __name__=='__main__':unittest.main()
