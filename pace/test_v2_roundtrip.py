"""V2: signed sync / real observer writer, parser, price estimator and retention.
A disposable root never shares keys, addresses or histories with production.
"""
import os,sqlite3,time,tempfile,base64,json,unittest
from pathlib import Path
from contextlib import closing
from unittest.mock import patch
import bridge as b
import pace_observer as obs
import telemetry
from test_lastro import SCHEMA
from test_signals import line,T
class PairedV2(unittest.TestCase):
 def test_pipeline(self):
  os.umask(0o077)
  d=Path(self.enterContext(tempfile.TemporaryDirectory(dir=os.environ['TMPDIR'])))
  self.enterContext(patch.multiple(b,HOME=d,ROOT=d/'.local/state/hermes-pace',LOG=d/'Desktop/Codex Auto Reset.log',ENABLE=False))
  clock=self.enterContext(patch.object(time,'time',return_value=T));b.init();b.LOG.parent.mkdir();b.LOG.write_text(line(-5))
  (b.ROOT/'token').write_text('fixture');pk=b.ec.generate_private_key(b.ec.SECP256R1());key=base64.b64encode(pk.public_key().public_bytes(b.serialization.Encoding.DER,b.serialization.PublicFormat.SubjectPublicKeyInfo)).decode();b.api(dict(op='pair',key=key,token='fixture'))
  def page():
   at=int(clock.return_value);sig=pk.sign(f'sync:{at}:v2-start:0'.encode(),b.ec.ECDSA(b.hashes.SHA256()));return b.api(dict(op='sync',key=key,stamp=at,cursor=0,job='v2-start',sig=base64.b64encode(sig).decode()))
  db=d/'fixture.db';source=self.enterContext(closing(sqlite3.connect(db)));source.executescript(SCHEMA);profiles={'default':db}
  b.collect(profiles);self.assertEqual(page()['total'],0);salt=obs.prepare(b.ROOT)
  def call(i,at,tokens):
   clock.return_value=at
   sid='canary-id-'+str(i);m='gpt-6.3-astra-900k';u={'input_tokens':tokens,'cache_read_tokens':0,'cache_write_tokens':0,'output_tokens':0,'reasoning_tokens':0}
   event=obs.event('post_api_request',dict(model=m,api_request_id=sid,provider='openai-codex',started_at=at-1,ended_at=at,session_id=sid,usage=u),salt);obs.record(b.ROOT/obs.FILE,[event],0)
   source.execute("insert into sessions values(?,'desktop',?,'openai-codex','subscription_included',null,?,?,1,?,0,0,0,0,'Título sintético')",(sid,m,at-1,at,tokens));source.execute("insert into session_model_usage values(?,?,'openai-codex','subscription_included','main',?,?,1,?,0,0,0,0,'hidden')",(sid,m,at-1,at,tokens));source.execute("insert into messages(session_id,role,timestamp,content) values(?,'assistant',?,'canary-text')",(sid,at));source.commit()
  with b.LOG.open('a') as log:
   for i in range(12*4+1):log.write(line(1+i*900,rem='5d '+str(19-i//4)+'h',used=str(10+(i+3)//4)))
  for i in range(12):call(i,T+10+i*3600,300000)
  call(12,T+12*3600+4,60000);clock.return_value+=1;b.collect(profiles);received=page();wire=json.dumps(received)
  self.assertNotIn('canary-',wire);self.assertEqual(len(received['samples']),49);self.assertEqual(len(received['ledger']),13);self.assertEqual(received['pace2']['attempts'],13);self.assertAlmostEqual(received['pace2']['estimate'],77.8);self.assertEqual(received['pace2']['status'],'calibrado');self.assertEqual(received['epoch'],T)
  self.assertEqual(sum(r[8] for r in received['ledger']),13);self.assertTrue(any(r[16]!=None for r in received['ledger']))
  clock.return_value+=91*86400;b.collect(profiles);obs.expire(b.ROOT,T,int(clock.return_value));self.assertEqual(page()['total'],0);self.assertEqual(page()['pace2']['attempts'],0);b.collect(profiles);self.assertEqual(page()['total'],0)
  with closing(b.database()) as c:self.assertEqual(c.execute('pragma integrity_check').fetchone(),('ok',))
if __name__=='__main__':unittest.main()
