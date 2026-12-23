"""Opt-in compatibility rehearsal. Requires a TRUSTED original 1.5.0 kit.

Never point at a state directory. Build an isolated candidate and run only
its local API with newly generated test keys under a temporary HOME.
"""
import argparse
import base64
from contextlib import closing
import importlib.util
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def public(key):
    raw = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return base64.b64encode(raw).decode()


def request(key, op='sync', job='v2-start'):
    now = int(time.time())
    sig = key.sign(f'{op}:{now}:{job}:0'.encode(), ec.ECDSA(hashes.SHA256()))
    return dict(op=op, key=public(key), job=job, stamp=now, cursor=0, sig=base64.b64encode(sig).decode())


class Upgrade(unittest.TestCase):
    def test_paired_database(self):
        home = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.enterContext(patch.dict(os.environ, {'HOME':str(home), 'PATH':os.environ['PATH'],
                                                  'TMPDIR':str(home)}, clear=True))
        dest = home/'candidate'
        builder = load(Path(__file__).with_name('pace150.py'), 'builder')
        with self.assertRaises(ValueError):
            builder.build(args.source, 'invalid', dest)
        self.assertFalse(dest.exists())
        builder.build(args.source, args.sha256, dest)
        installer = load(dest/'entrega/ponte.py', 'installer')
        installer.verify(dest)
        b = installer.modules()
        before = load(args.source/'bridge.py', 'previous')
        self.assertEqual(b.ROOT, home/'.local/state/hermes-pace')
        self.assertEqual(before.ROOT, b.ROOT)
        self.assertEqual(before.BRIDGE_VERSION, '1.5.0')
        self.assertEqual(b.BRIDGE_VERSION, '1.5.1')
        self.assertEqual(installer.release(args.sha256).name, '1.5.0-'+args.sha256)
        self.enterContext(patch.object(b, 'state', return_value=('inactive','',0)))
        dispatch = self.enterContext(patch.object(b, 'dispatch'))
        before.init()
        before.pair('100.90.0.8', 38443)
        owner, reader, guest, extra = [ec.generate_private_key(ec.SECP256R1()) for _ in range(4)]
        first = json.loads((b.ROOT/'pair.json').read_text())
        before.api(dict(op='pair', token=first['token'], key=public(owner)))
        before.api(request(owner,'authorize-read',secrets.token_hex(16)+':'+public(reader)))
        epoch = before.api(request(owner))['epoch']
        with closing(b.database()) as db, db:
            db.execute('insert into samples values(?,?,?)', (epoch, 35, epoch+3600))
            db.execute("insert into jobs values('prior','','rejected',?)", (epoch,))
        self.assertEqual(before.api(request(reader))['epoch'], epoch)

        def snapshot():
            with closing(b.database()) as db:
                installer.inspect(db, True)
                return {table:db.execute('select * from '+table+(
                    " where k!='devices_v1'" if table=='pace_meta' else '')).fetchall()
                    for table, in db.execute("select name from sqlite_master where type='table'")}

        def cli(*argv):
            out = subprocess.check_output([sys.executable, '-IB', dest/'devices.py', *argv], timeout=10)
            return json.loads(out)

        baseline = snapshot()
        b.init()
        self.assertEqual(snapshot(), baseline)
        invite = cli('invite')
        token = json.loads(Path(invite['file']).read_text())['token']
        b.api(dict(op='pair', token=token, key=public(guest)))
        b.api(request(guest,'authorize-read',secrets.token_hex(16)+':'+public(extra)))
        self.assertEqual(cli('devices')[0]['status'], 'active')
        b.ENABLE = True
        for k in (owner,reader,extra):
            self.assertEqual(b.api(request(k))['epoch'],epoch)
            self.assertEqual(b.api(request(k,'status',''))['enabled'], k != extra)
        for k in (guest,extra):
            with self.assertRaises(PermissionError):
                b.api(request(k,'restart','00000000-0000-4000-8000-000000000000'))
        self.assertEqual(snapshot(),baseline)
        self.assertEqual(before.api(request(reader))['epoch'],epoch)
        with self.assertRaises(PermissionError):
            before.api(request(extra))
        cli('revoke',invite['id'])
        with self.assertRaises(PermissionError):
            b.api(request(extra))
        self.assertEqual(b.api(request(reader))['epoch'],epoch)
        self.assertEqual(snapshot(),baseline)
        dispatch.assert_not_called()
        for module in (before,b):
            module.snapshots.conn.close()


if __name__ == '__main__':
    if not sys.flags.isolated or not sys.dont_write_bytecode or os.geteuid() == 0:
        sys.exit('Use python3 -IB without sudo')
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('sha256')
    args = parser.parse_args()
    unittest.main(argv=[sys.argv[0]], verbosity=2)
