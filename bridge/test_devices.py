"""Device lifecycle against disposable state and the Android wire protocol."""
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import json
import os
from pathlib import Path
import secrets
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

import manager
import bridge as b


def key():
    return ec.generate_private_key(ec.SECP256R1())


def public(k):
    return base64.b64encode(k.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()


def signed(k, op='sync', job='v2-start'):
    stamp = int(time.time())
    sig = k.sign(f'{op}:{stamp}:{job}:0'.encode(), ec.ECDSA(hashes.SHA256()))
    return dict(op=op, key=public(k), job=job, stamp=stamp, cursor=0,
                sig=base64.b64encode(sig).decode())


def grant(k, reader):
    return signed(k, 'authorize-read', secrets.token_hex(16)+':'+public(reader))


def pair(k, token):
    return dict(op='pair', key=public(k), token=token, stamp=int(time.time()), job='', cursor=0)


class Devices(unittest.TestCase):
    def setUp(self):
        self.addCleanup(os.umask, os.umask(0o077))
        root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.state = root/'private'
        self.home = root/'agent'
        self.home.mkdir()
        with closing(sqlite3.connect(self.home/'state.db')) as db:
            db.executescript('create table sessions(id,source,started_at,input_tokens);'
                             'create table messages(session_id,timestamp,role);')
        self.enterContext(patch.dict(b.__dict__))
        self.enterContext(patch.object(b, 'snapshots', b.Snapshots()))
        self.enterContext(patch.object(b, 'state', return_value=('active', 'mock', 0)))
        self.dispatch = self.enterContext(patch.object(b, 'dispatch'))
        with patch.object(manager, 'check_host'), patch('builtins.print'):
            manager.prepare(self.state, self.home, '100.90.0.8', 'none', False)
        self.owner, self.reader = key(), key()
        self.original = json.loads((self.state/'pair.json').read_text())
        b.api(pair(self.owner, self.original['token']))
        b.api(grant(self.owner, self.reader))
        self.assertTrue(b.api(signed(self.reader))['start_required'])
        self.epoch = b.api(signed(self.owner))['epoch']
        manager.clean_invite(self.state)
        with closing(b.database()) as db, db:
            db.execute('insert into samples values(?,?,?)', (self.epoch, 23, self.epoch+3600))
        b.ENABLE = True
        self.addCleanup(self.close_snapshot)

    def close_snapshot(self):
        if b.snapshots.conn is not None:
            b.snapshots.conn.close()

    def cli(self, *args, ok=True):
        run = subprocess.run([sys.executable, '-IB', manager.__file__, '--state', self.state, *args],
                             capture_output=True, text=True, timeout=20)
        self.assertEqual(run.returncode == 0, ok, run.stderr)
        self.assertNotIn('CERTIFICATE', run.stdout+run.stderr)
        self.assertNotIn(public(self.owner), run.stdout+run.stderr)
        return json.loads(run.stdout) if ok else None

    def invite(self):
        result = self.cli('invite')
        path = self.state/('device-'+result['id']+'.json')
        self.assertEqual(path.stat().st_mode & 0o777, 0o600)
        invite = json.loads(path.read_text())
        self.assertEqual(invite['cert'], self.original['cert'])
        self.assertEqual(invite['url'], self.original['url'])
        self.assertNotEqual(invite['token'], self.original['token'])
        self.assertNotIn(invite['token'], json.dumps(result))
        self.assertNotIn(invite['token'].encode(), (self.state/'pace.db').read_bytes())
        return result['id'], invite['token']

    def test_add_reopen_revoke(self):
        def preserved():
            with closing(b.database()) as db:
                return [db.execute('select * from '+t).fetchall() for t in
                        ('phone', 'jobs', 'samples', 'ledger', "pace_meta where k!='devices_v1'")]
        original = preserved()
        first, second = key(), key()
        a, token = self.invite()
        other, token2 = self.invite()
        for k, t in ((first, token), (second, token2)):
            self.assertTrue(b.api(pair(k, t))['paired'])
            self.assertTrue(b.api(pair(k, t))['paired'])  # lost pair ACK
        x, y = key(), key()
        auth = grant(first, x)
        self.assertTrue(b.api(auth)['authorized'])
        with self.assertRaises(PermissionError):
            b.api(auth)
        self.assertTrue(b.api(grant(first, x))['authorized'])  # lost grant ACK
        b.api(grant(second, y))
        self.assertEqual(preserved(), original)
        manager.open_config(self.state)
        b.init()
        b.ENABLE = True
        self.assertEqual(preserved(), original)
        self.assertEqual({d['id'] for d in self.cli('devices') if d['status']=='active'}, {a, other})
        for k in (self.owner, self.reader, x, y):
            self.assertEqual(b.api(signed(k))['epoch'], self.epoch)
            self.assertEqual(b.api(signed(k, 'status', ''))['enabled'], k in (self.owner,self.reader))
        request = signed(x)
        self.assertEqual(b.api(request)['samples'][0][1], 23)
        self.cli('revoke', a)
        for req in (request, grant(first,x), pair(first,token), signed(x,'status','')):
            with self.assertRaises(PermissionError):
                b.api(req)
        self.cli('revoke', a, ok=False)
        self.cli('revoke', 'owner', ok=False)
        for k in (self.owner, self.reader, y):
            self.assertEqual(b.api(signed(k))['epoch'], self.epoch)
        self.assertEqual(preserved(), original)

    def test_no_escalation_or_cross_binding(self):
        guest, reader = key(), key()
        _, token = self.invite()
        with self.assertRaises(PermissionError):
            b.api(pair(self.reader, token))
        b.api(pair(guest,token))
        for k in (self.owner,self.reader,guest):
            with self.assertRaises(PermissionError):
                b.api(grant(guest,k))
        b.api(grant(guest,reader))
        job = '00000000-0000-4000-8000-000000000000'
        for req in (grant(guest,key()), grant(self.owner,reader), grant(reader,key()),
                    signed(guest), signed(guest,'restart',job), signed(reader,'restart',job),
                    signed(reader,'status',job), pair(key(),token),pair(key(),self.original['token'])):
            with self.assertRaises(PermissionError):
                b.api(req)
        self.dispatch.assert_not_called()
        with closing(b.database()) as db:
            self.assertFalse(db.execute('select * from jobs').fetchall())
        self.assertEqual(b.api(signed(reader))['epoch'], self.epoch)

    def test_expiry_and_cancel(self):
        idx, token = self.invite()
        with patch.object(time,'time',return_value=time.time()+601):
            with self.assertRaises(PermissionError):
                b.api(pair(key(),token))
        self.cli('revoke',idx)
        self.assertFalse((self.state/f'device-{idx}.json').exists())
        with self.assertRaises(PermissionError):
            b.api(pair(key(),token))
        with closing(b.database()) as db, db:
            db.execute("delete from pace_meta where k='epoch'")
        self.cli('invite',ok=False)

    def test_competing_processes_and_revocation_during_pagination(self):
        start = threading.Barrier(4)
        def issue(_):
            start.wait(timeout=5)
            return self.invite()
        with ThreadPoolExecutor(4) as pool:
            issued = list(pool.map(issue,range(4)))
        self.assertEqual(len({i for i,t in issued}), 4)
        self.assertEqual({d['id'] for d in self.cli('devices')}, {i for i,t in issued})
        identifier, token = issued[0]
        guest, reader = key(), key()
        b.api(pair(guest, token))
        b.api(grant(guest, reader))
        with closing(b.database()) as db, db:
            db.execute('insert into samples values(?,?,?)',(self.epoch-1,22,self.epoch+3600))
        with patch.object(b,'READ_ROWS',1):
            first = b.api(signed(reader))
            self.assertTrue(first['more'])
            self.assertEqual(first['next'], b.api(signed(self.reader))['next'])
            next_page = signed(reader,job=first['next'])
            self.cli('revoke', identifier)
            with self.assertRaises(PermissionError):
                b.api(next_page)
            self.assertEqual(b.api(signed(self.reader,job=first['next']))['offset'],1)

    def test_race_to_bind_is_serialized_by_sqlite(self):
        _, token = self.invite()
        guest = key()
        b.api(pair(guest,token))
        gate = threading.Barrier(4)
        def attempt(reader):
            req = grant(guest,reader)
            with closing(b.database()) as db, db:
                gate.wait(timeout=5)
                db.execute('begin immediate')
                try:
                    b.authorize(db,req)
                    return True
                except PermissionError:
                    return False
        with ThreadPoolExecutor(4) as pool:
            self.assertEqual(sum(pool.map(attempt,[key() for _ in range(4)])),1)

    def test_reject_bad_registry_without_breaking_primary(self):
        with closing(b.database()) as db, db:
            db.execute("insert into pace_meta values('devices_v1',?)", (json.dumps(dict(owner='wrong')),))
        self.cli('invite',ok=False)
        self.assertEqual(b.api(signed(self.reader))['epoch'],self.epoch)
        with self.assertRaises(PermissionError):
            b.api(signed(key()))

    def test_concurrent_single_use(self):
        _, token = self.invite()
        start = threading.Barrier(6)
        def compete(k):
            start.wait(timeout=5)
            try:
                b.api(pair(k,token))
                return k
            except PermissionError:
                return None
        with ThreadPoolExecutor(6) as pool:
            winners = list(filter(None,pool.map(compete,[key() for _ in range(6)])))
        self.assertEqual(len(winners), 1)
        reader = key()
        b.api(grant(winners[0],reader))
        with ThreadPoolExecutor(4) as pool:
            results = list(pool.map(lambda k: b.api(signed(k)), [reader,self.reader]*4))
        self.assertTrue(all(r['epoch']==self.epoch for r in results))
