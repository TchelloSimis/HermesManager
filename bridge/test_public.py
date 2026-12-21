"""Standalone synthetic bridge acceptance tests. No real Hermes installation."""
import base64
import datetime as dt
import http.client
import json
from pathlib import Path
import sqlite3
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from contextlib import closing
from unittest.mock import patch

import bridge as b
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


def public(key):
    return base64.b64encode(key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()


class Public(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / 'state'
        self.home = Path(tmp.name) / 'hermes'
        self.home.mkdir()
        self.now = int(time.time())
        self.cut = self.now - 60
        self.reset = self.now + 3600
        self.key = ec.generate_private_key(ec.SECP256R1())
        with closing(self.source()) as db, db:
            db.executescript('''
                create table sessions(id text primary key,source,profile_name,model,
                    started_at,ended_at,input_tokens,output_tokens,title,billing_provider,billing_mode);
                create table messages(session_id,timestamp,role,content);
            ''')
            for sid, profile, start in [('hidden-id','default',self.cut+10),
                                        ('foreign','other',self.cut+20), ('old',None,self.cut-20)]:
                db.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?,?)',
                           (sid,'cli',profile,'anthropic/claude-sonnet-4-5-20250929',start,
                            start+1,23,0,'Título sintético','anthropic','api_key'))
                db.execute('insert into messages values(?,?,?,?)',(sid,start,'assistant','hidden-body'))

    def source(self):
        return sqlite3.connect(self.home/'state.db')

    def setup_state(self, provider='none', titles=False):
        b.configure(self.root,self.home,provider,titles)
        b.init()
        (self.root/'token').write_text('synthetic-invitation')
        (self.root/'token').chmod(0o600)
        self.assertTrue(b.api(dict(op='pair',key=public(self.key),token='synthetic-invitation'))['paired'])

    def request(self, op='sync', job='v2-start', key=None):
        key = key or self.key
        stamp = int(time.time())
        sig = key.sign(f'{op}:{stamp}:{job}:0'.encode(),ec.ECDSA(hashes.SHA256()))
        return dict(op=op,job=job,key=public(key),sig=base64.b64encode(sig).decode(),stamp=stamp,cursor=0)

    def start(self,provider='none',titles=False):
        self.setup_state(provider,titles)
        b.collect(b.sources())
        with patch.object(time,'time',return_value=self.cut):
            first = b.api(self.request())
        self.assertEqual(first['pace2']['provider'],provider)
        self.assertEqual(first['total'],0)

    def cli(self,provider,*args,data='',ok=True):
        result = subprocess.run([sys.executable,'-IB',str(Path(__file__).with_name('plan.py')),
                                 '--state',str(self.root),'--provider',provider,*args],
                                input=data,text=True,capture_output=True,timeout=10)
        self.assertEqual(result.returncode == 0,ok,result.stderr)
        self.assertNotIn('hidden',result.stdout+result.stderr)

    def test_authenticated_bridge_version(self):
        self.start('codex')
        with patch.object(b, 'state', return_value=('active','test',0)):
            result=b.api(self.request('status',''))
            self.assertEqual(result['bridge_version'], '1.4.0')
            bad=self.request('status','');bad['sig']=''
            with self.assertRaises(InvalidSignature):
                b.api(bad)

    def test_window_shares_on_frozen_pages(self):
        self.start('codex')
        b.collect(b.sources())
        with closing(b.database()) as c, c:
            c.execute("update ledger set origin='assinatura',provider='openai-codex'")
            c.execute('insert into samples values(?,?,?)',(self.now,2,self.reset))
            key=c.execute('select rowid from ledger').fetchone()[0]
            with patch.object(b.estimates,'shares',create=True,side_effect=lambda c,p,e,s,short,*,progress,status: {key:3.25 if short else 0.75}), \
                 patch.object(b.telemetry,'five_extension',return_value={'five_hour':[(self.now-300,0,self.reset),(self.now,4,self.reset)]}), \
                 patch.object(b,'PAGE_BYTES',10000000):
                import gzip
                _,pages=b.freeze(c,dict(epoch=self.cut,collected=self.now),1)
                for data in pages.values():
                    page=json.loads(gzip.decompress(data))
                    self.assertEqual(len(page['ledger']),len(page['short_pp']))
                    if page['ledger']:
                        self.assertEqual(len(page['ledger'][0]),17)
                        self.assertEqual(page['ledger'][0][16],0.75)
                        self.assertEqual(page['short_pp'],[3.25])
                        self.assertNotIn('rowid',page)
                self.assertIsNone(c.execute('select pp from ledger').fetchone()[0])

    def test_tokens_only(self):
        self.start()
        b.collect(b.sources())
        page = b.api(self.request())
        self.assertEqual(page['pace2']['provider'],'none')
        self.assertEqual(page['samples'],[])
        self.assertEqual(page['labels'],[])
        self.assertEqual(len(page['ledger']),1)
        row, = page['ledger']
        self.assertEqual(row[2],'principal')
        self.assertEqual(row[5],'claude-sonnet-4-5')
        self.assertNotEqual(row[6],'assinatura')
        self.assertEqual(row[8:14],[None,23,0,None,None,None])
        self.assertIsNone(row[16])
        self.assertEqual(len(page['archive']),1)
        for marker in ('hidden','Título sintético','foreign'):
            self.assertNotIn(marker,json.dumps(page,ensure_ascii=False))
            self.assertNotIn(marker.encode(),(self.root/'pace.db').read_bytes())
        self.cli('codex','--source','manual','--used','1','--reset',self.iso(),ok=False)

    def iso(self):
        return dt.datetime.fromtimestamp(self.reset,dt.timezone.utc).isoformat()

    def test_statusline(self):
        self.start('anthropic',True)
        self.cli('anthropic','--source','claude-statusline',data=json.dumps(dict(
            other='hidden-path',rate_limits=dict(seven_day=dict(used_percentage=0,resets_at=self.reset),
                                                 five_hour=dict(used_percentage=42)))))
        b.collect(b.sources())
        page = b.api(self.request())
        self.assertEqual(page['pace2']['provider'],'anthropic')
        self.assertIsNone(page['pace2']['estimate'])
        self.assertEqual(page['samples'][0][1:],[0,self.reset])
        self.assertEqual(page['labels'][0][2],'Título sintético')
        self.assertNotIn(b'hidden',(self.root/'pace.db').read_bytes())

    def test_manual(self):
        for provider in ('anthropic','codex'):
            self.root = self.root.parent/provider
            self.start(provider)
            self.cli(provider,'--source','manual','--used','12.5','--reset',self.iso())
            b.collect(b.sources())
            page = b.api(self.request())
            self.assertEqual(page['pace2']['provider'],provider)
            self.assertEqual(page['samples'][0][1:],[12.5,self.reset])

    def test_security(self):
        self.start()
        other = ec.generate_private_key(ec.SECP256R1())
        with self.assertRaises(PermissionError):b.api(self.request(key=other))
        with self.assertRaises(PermissionError):b.api(dict(op='pair',key=public(other),token='synthetic-invitation'))
        b.api(self.request('authorize-read','a'*32+':'+public(other)))
        self.assertEqual(b.api(self.request(key=other))['protocol'],2)
        job = '00000000-0000-4000-8000-000000000000'
        with self.assertRaises(PermissionError):b.api(self.request('restart',job,other))
        with patch.object(b,'state',side_effect=FileNotFoundError),patch.object(b,'dispatch') as call:
            self.assertEqual(b.api(self.request('restart',job))['job'],'rejected')
            call.assert_not_called()

    def test_refuse_bad_state(self):
        self.start('codex')
        for provider,home,titles in [('none',self.home,False),('codex',self.home,True),
                                     ('codex',self.home.parent/'other',False)]:
            b.configure(self.root,home,provider,titles)
            with self.assertRaises(ValueError):b.init()
            with self.assertRaises(ValueError):b.api(self.request())
        b.configure(self.root,self.home,'codex')
        b.init()
        with self.assertRaises(ValueError):b.collect({'other':self.home/'state.db'})
        with closing(self.source()) as db, db:
            db.execute("update sessions set profile_name='other'")
        self.assertIn('perfil principal',b.collect(b.sources()))
        self.assertTrue(b.api(self.request())['pending'])

    def test_bad_readings(self):
        self.setup_state('anthropic')
        self.cli('anthropic','--source','manual','--used','25','--reset',self.iso(),ok=False)
        with patch.object(time,'time',return_value=self.cut):b.api(self.request())
        for used,reset in [(None,self.reset),(True,self.reset),(15,False),(1,self.cut),
                           (101,self.reset),(-1,self.reset),(0,self.reset+86400*7),('0',self.reset)]:
            data=json.dumps(dict(rate_limits=dict(seven_day=dict(used_percentage=used,resets_at=reset))))
            self.cli('anthropic','--source','claude-statusline',data=data,ok=False)
        for data in ['hidden', '{}', '{"rate_limits":{"five_hour":{"used_percentage":1}}}', 'x'*262145]:
            self.cli('anthropic','--source','claude-statusline',data=data,ok=False)
        self.cli('anthropic','--source','manual','--used','25','--reset',self.iso()[:-6],ok=False)
        self.cli('anthropic','--source','manual','--used','NaN','--reset',self.iso(),ok=False)
        self.cli('codex','--source','manual','--used','25','--reset',self.iso(),ok=False)
        b.collect(b.sources())
        self.assertEqual(b.api(self.request())['samples'],[])

    def test_routes_and_pages(self):
        self.start('anthropic')
        with closing(self.source()) as db, db:
            db.execute('''create table session_model_usage(session_id,model,billing_provider,
                       billing_mode,task,first_seen,last_seen,api_call_count,input_tokens,
                       output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens)''')
            db.executemany('insert into session_model_usage values(?,?,?,?,?,?,?,?,?,?,?,?,?)',[
                ('hidden-id','claude-3-5-haiku-20241022','anthropic','api_key','main',
                 self.cut+5,self.cut+6,1,23,0,0,9,0),
                ('hidden-id','claude-opus-4-6-hidden','openai-codex','subscription_included',
                 'vision',self.cut+15,self.cut+16,1,5,0,0,0,0),
                ('foreign','gpt-5','openai-codex','subscription_included','main',
                 self.cut+5,self.cut+6,1,88,0,0,0,0)])
        with patch.object(time,'time',return_value=self.cut+30):b.collect(b.sources())
        with closing(self.source()) as db, db:
            db.execute("update session_model_usage set last_seen=?,api_call_count=2,input_tokens=31 where billing_provider='anthropic'",(self.cut+45,))
            db.execute("update sessions set input_tokens=31 where id='hidden-id'")
        b.collect(b.sources())
        b.collect(b.sources())
        with patch.object(b.telemetry,'PAGE',1):
            page=b.api(self.request())
            rows=[]
            while True:
                self.assertEqual(page['pace2']['provider'],'anthropic')
                rows.extend(page['ledger'])
                if not page['more']:break
                page=b.api(self.request(job=page['next']))
        self.assertEqual(sorted(r[9] for r in rows),[5,8,23])
        self.assertEqual(set(r[5] for r in rows),{'outro','claude-3-5-haiku'})
        self.assertTrue(all(r[6]!='assinatura' and r[16] is None for r in rows))

    def test_retention(self):
        self.start('codex',True)
        b.collect(b.sources())
        self.cli('codex','--source','manual','--used','0','--reset',self.iso())
        with patch.object(time,'time',return_value=self.now+91*86400):
            b.collect(b.sources())
            self.assertEqual(b.api(self.request())['total'],0)
        with closing(b.database()) as db:
            for table in ('samples','labels','ledger','archive','checkpoint','family'):
                self.assertEqual(db.execute('select count(*) from '+table).fetchone()[0],0)

    def test_crossing_session(self):
        self.start('codex',True)
        with closing(self.source()) as db,db:
            db.execute("update sessions set started_at=?,ended_at=null where id='hidden-id'",(self.cut-25,))
        with patch.object(time,'time',return_value=self.cut+30):b.collect(b.sources())
        with closing(self.source()) as db,db:
            db.execute("update sessions set input_tokens=31 where id='hidden-id'")
        b.collect(b.sources())
        page=b.api(self.request())
        self.assertEqual([r[9] for r in page['ledger']],[8])
        self.assertEqual(page['labels'],[])

    def test_unavailable_control(self):
        self.start('none')
        with patch.object(b,'ENABLE',True),patch.object(b,'state',side_effect=FileNotFoundError),patch.object(b,'dispatch') as call:
            reply=b.api(self.request('restart','00000000-0000-4000-8000-000000000001'))
            self.assertFalse(reply['enabled'])
            self.assertEqual(reply['job'],'rejected')
            call.assert_not_called()


    def test_tls_collect_sync(self):
        host='127.0.0.1'
        b.configure(self.root,self.home,'anthropic')
        b.init()
        b.pair(host,38443)
        invite=json.loads((self.root/'pair.json').read_text())
        context=ssl.create_default_context(cadata=invite['cert'])
        context.minimum_version=ssl.TLSVersion.TLSv1_3
        with b.serve(host,0) as server:
            thread=threading.Thread(target=server.serve_forever,daemon=True)
            thread.start()
            def post(payload):
                with closing(http.client.HTTPSConnection(host,server.server_port,context=context,timeout=5)) as client:
                    client.request('POST','/pace',json.dumps(payload))
                    response=client.getresponse()
                    self.assertEqual(response.status,200)
                    return json.loads(response.read())
            try:
                self.assertTrue(post(dict(op='pair',key=public(self.key),token=invite['token']))['paired'])
                with patch.object(time,'time',return_value=self.cut):
                    initial=post(self.request())
                self.assertEqual(initial['total'],0)
                self.cli('anthropic','--source','claude-statusline',data=json.dumps({'rate_limits':{
                    'seven_day':{'used_percentage':14.25,'resets_at':self.reset}}}))
                b.collect(b.sources())
                after=post(self.request())
                self.assertEqual(after['samples'][0][1:],[14.25,self.reset])
                self.assertEqual(after['ledger'][0][9],23)
                self.assertEqual(after['pace2']['provider'],'anthropic')
                self.assertNotIn('hidden',json.dumps(after))
            finally:
                server.shutdown()
                thread.join(5)
                self.assertFalse(thread.is_alive())


if __name__=='__main__':unittest.main()
