"""Offline acceptance, including actual TLS on loopback and first sync."""
import base64
import contextlib
import http.client
import io
import json
import os
from pathlib import Path
import secrets
import socket
import sqlite3
import ssl
import tempfile
import threading
import time
import unittest
from unittest import mock
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
import manager as m


class Setup(unittest.TestCase):
    def setUp(self):
        old=os.umask(0o077);self.addCleanup(os.umask,old)
        self.root=Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.home=self.root/'agent';self.home.mkdir()
        self.state=self.root/'private';self.host='100.90.0.8'
        with contextlib.closing(sqlite3.connect(self.home/'state.db')) as db:
            db.executescript('''create table sessions(id text primary key,source text,started_at real,ended_at real,profile_name text,title text,model text,input_tokens integer,output_tokens integer,api_call_count integer,billing_provider text,billing_mode text,parent_session_id text);
            create table messages(id integer primary key autoincrement,session_id text,timestamp real,role text,content text);
            create index moments on messages(session_id,timestamp);
            ''')
        self.output=self.enterContext(contextlib.redirect_stdout(io.StringIO()))
        self.enterContext(mock.patch.object(m,'check_host'))
        self.enterContext(mock.patch.dict(m.b.__dict__))
        self.enterContext(mock.patch.dict(m.t.__dict__))
        self.enterContext(mock.patch.object(m.b,'snapshots',m.b.Snapshots()))

    def init(self,provider='anthropic'):
        m.prepare(self.state,self.home,self.host,provider,False)
        return json.loads((self.state/'pair.json').read_text())

    def test_short_only_status(self):
        self.init()
        with mock.patch.object(m, 'probe', return_value=False):
            self.assertFalse(m.report(self.state)['five_hour_sample'])
            now = int(time.time())
            with contextlib.closing(m.b.database()) as db, db:
                db.execute('insert into five_hour values(?,?,?)',(now, 44.2, now+3600))
            result = m.report(self.state)
            self.assertTrue(result['five_hour_sample'])
            self.assertFalse(result['plan_sample'])
            m.doctor(self.state)
            self.assertIn('semana: nenhuma', self.output.getvalue())
            self.assertIn('5 h:', self.output.getvalue())
            with mock.patch.object(time, 'time', return_value=now+3600):
                self.assertFalse(m.report(self.state)['five_hour_sample'])

    def test_refusals(self):
        for value in ['127.0.0.1','0.0.0.0','192.168.1.8','100.128.1.5','::']:
            with self.assertRaises(m.Stop):m.address(value)
        for mode in ['invalid','']:
            with self.assertRaises(m.Stop):self.init(mode)
        self.assertFalse(self.state.exists())
        self.state.symlink_to(self.home)
        with self.assertRaises(m.Stop):m.absolute(self.state)
        with self.assertRaises(m.Stop):self.init()

    def test_no_overwrite_or_disclosure(self):
        pair=self.init('none')
        m.doctor(self.state)
        self.assertEqual(m.open_config(self.state),(self.host,'none',False))
        with self.assertRaises(m.Stop):self.init('codex')
        self.assertEqual(pair,json.loads((self.state/'pair.json').read_text()))
        self.assertNotIn(pair['token'],self.output.getvalue())
        for path in [self.state,*self.state.iterdir()]:self.assertFalse(path.stat().st_mode&0o077)
        (self.state/'manager.json').chmod(0o644)
        with self.assertRaises(PermissionError):m.open_config(self.state)

    def test_source_gate(self):
        with contextlib.closing(sqlite3.connect(self.home/'state.db')) as db:
            db.execute("insert into sessions(id,profile_name) values('example','other')");db.commit()
        with self.assertRaises(m.Stop):self.init()
        self.assertFalse(self.state.exists())

    def test_loopback(self):
        invite=self.init()
        tls=ssl.create_default_context(cadata=invite['cert']);tls.minimum_version=ssl.TLSVersion.TLSv1_3
        ready=threading.Event();server=[];failures=[]
        serve_real=m.b.serve
        def local(address,port):
            self.assertEqual((address,port),(self.host,m.PORT))
            server.append(serve_real('127.0.0.1',0));ready.set();return server[0]
        def process():
            try:m.serve(self.state,False)
            except Exception as e:failures.append(type(e).__name__);ready.set()
        def finish():
            if server:server[0].shutdown()
            thread.join(8);self.assertFalse(thread.is_alive());self.assertFalse(failures,failures)
        self.enterContext(mock.patch.object(m.b,'serve',side_effect=local))
        thread=threading.Thread(target=process,daemon=True);thread.start();self.addCleanup(finish)
        self.assertTrue(ready.wait(5));self.assertFalse(failures,failures)
        self.assertFalse(m.b.ENABLE)
        def post(data,code=200):
            body=json.dumps(data).encode()
            with socket.create_connection(server[0].server_address,timeout=5) as raw,tls.wrap_socket(raw,server_hostname=self.host) as s:
                s.sendall(b'POST /pace HTTP/1.1\r\nHost: local\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: '+str(len(body)).encode()+b'\r\n\r\n'+body)
                resp=http.client.HTTPResponse(s);resp.begin();self.assertEqual(resp.status,code)
                return json.loads(resp.read())
        def key():return ec.generate_private_key(ec.SECP256R1())
        def enc(data):return base64.b64encode(data).decode()
        def public(k):return enc(k.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo))
        def signed(k,op='sync',job='v2-start'):
            ts=int(time.time());sig=k.sign(f'{op}:{ts}:{job}:0'.encode(),ec.ECDSA(hashes.SHA256()))
            return dict(key=public(k),op=op,job=job,cursor=0,stamp=ts,sig=enc(sig))
        owner=key();reader=key();pair=dict(key=public(owner),op='pair',token=invite['token'])
        post(dict(pair,token='invalid'),403)
        self.assertTrue(post(pair)['paired']);m.clean_invite(self.state)
        self.assertTrue(post(pair)['paired']);post(dict(pair,key=public(key())),403)
        self.assertFalse((self.state/'pair.json').exists());self.assertFalse((self.state/'token').exists())
        self.assertTrue(post(signed(owner,'authorize-read',secrets.token_hex(16)+':'+public(reader)))['authorized'])
        self.assertTrue(post(signed(reader))['start_required'])
        image=post(signed(owner));self.assertEqual(image['pace2']['provider'],'anthropic')
        self.assertEqual(image['total'],0)
        deadline=time.monotonic()+12
        while time.monotonic()<deadline:
            if m.info()[3][1]==1:break
            time.sleep(.2)
        self.assertEqual(m.info()[3][1],1)
        data=post(signed(reader));self.assertEqual(data['epoch'],image['epoch']);self.assertEqual(data['pace2']['provider'],'anthropic')
        self.assertNotIn(invite['token'],self.output.getvalue())
        # Same pinned TLS endpoint and Store.kt request sequence on a second installation.
        import argparse
        extra=m.devices.manage(m.b,argparse.Namespace(action='invite'),self.host)
        guest=key();secondary=key()
        token=json.loads(Path(extra['file']).read_text())['token']
        self.assertTrue(post(dict(pair,key=public(guest),token=token))['paired'])
        post(dict(pair,key=public(key()),token=token),403)
        nonce=secrets.token_hex(16)
        auth=signed(guest,'authorize-read',nonce+':'+public(secondary))
        post(dict(auth,sig='invalid'),403)
        self.assertEqual(post(auth),dict(authorized=True,nonce=nonce))
        self.assertEqual(post(signed(secondary))['epoch'],image['epoch'])
        m.devices.manage(m.b,argparse.Namespace(action='revoke',id=extra['id']))
        post(signed(secondary),403)
        self.assertEqual(post(signed(reader))['epoch'],image['epoch'])


if __name__=='__main__':unittest.main()
