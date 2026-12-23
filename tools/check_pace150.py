"""Opt-in compatibility rehearsal. Requires a TRUSTED original 1.5.0 kit.

Never point at a state directory. Build an isolated candidate and run only
its local API with newly generated test keys under a temporary HOME.
"""
import argparse
import base64
from contextlib import closing
import http.client
import importlib.util
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import socket
import sqlite3
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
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
        if args.wal:
            with closing(before.database()) as db:
                self.assertEqual(db.execute('pragma journal_mode=wal').fetchone()[0], 'wal')
        before.pair('100.90.0.8', 38443)
        owner, reader, guest, extra = [ec.generate_private_key(ec.SECP256R1()) for _ in range(4)]
        first = json.loads((b.ROOT/'pair.json').read_text())
        before.api(dict(op='pair', token=first['token'], key=public(owner)))
        before.api(request(owner,'authorize-read',secrets.token_hex(16)+':'+public(reader)))
        # Keep real post-cut rows inside retention; <= epoch is pruned by design.
        with patch.object(time,'time',return_value=time.time()-60):
            epoch = before.api(request(owner))['epoch']
        with closing(b.database()) as db, db:
            db.execute('insert into samples values(?,?,?)', (epoch+1, 35, epoch+3600))
            db.execute("insert into jobs values('prior','','rejected',?)", (epoch,))
            db.execute("insert into history values(?, 'default', 'original', 'chat', 17)", (epoch+1,))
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
        self.assertTrue(snapshot() == baseline)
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
        self.assertTrue(snapshot() == baseline)
        self.assertEqual(before.api(request(reader))['epoch'],epoch)
        with self.assertRaises(PermissionError):
            before.api(request(extra))
        cli('revoke',invite['id'])
        with self.assertRaises(PermissionError):
            b.api(request(extra))
        self.assertEqual(b.api(request(reader))['epoch'],epoch)
        self.assertTrue(snapshot() == baseline)
        dispatch.assert_not_called()
        for module in (before,b):
            module.snapshots.conn.close()
            module.snapshots = module.Snapshots()
        b.ENABLE = False
        self.transition(installer, b, before, owner, reader, snapshot)
        dispatch.assert_not_called()
        for module in (before,b):
            if module.snapshots.conn is not None:
                module.snapshots.conn.close()


    def transition(self, i, b, old, owner, reader, snapshot):
        # Exercise the generated installer, old HTTPS API, SQLite and filesystem.
        # Only the system manager, network identity and Gateway are stand-ins.
        sw = i.pace_switch
        data, digest = i.verify(i.HERE)
        previous = i.release(i.PREVIOUS)
        previous.parent.mkdir(mode=0o700, parents=True)
        shutil.copytree(args.source, previous)
        for p in previous.rglob('*'):
            p.chmod(0o700 if p.is_dir() else 0o600)
        original = load(previous/'entrega/ponte.py','previous_installer')
        i.directory(i.UNIT.parent, create=True)
        i.write_new(i.UNIT, original.unit(i.PREVIOUS,True))
        wants = i.UNIT.parent/'default.target.wants'
        wants.mkdir()
        link = wants/i.NAME
        link.symlink_to(i.UNIT)
        inode = link.lstat().st_ino
        original_bytes = i.UNIT.read_bytes()
        self.assertTrue(original_bytes == i.unit(i.PREVIOUS,True))
        target_bytes = i.unit(digest,True)
        host = '100.90.0.8'
        self.enterContext(patch.object(i,'address', return_value=host))
        self.enterContext(patch.object(i,'check_gateway'))
        self.enterContext(patch.object(sw.Cutover,'collection_timeout',0))
        self.enterContext(patch.object(sw.Cutover,'settle_timeout',0))
        self.enterContext(patch.object(sw,'runtime_matches',side_effect=lambda pid,release:
            pid == str(os.getpid()) and release==running[0]))
        self.enterContext(patch.object(old,'state',return_value=('active','synthetic',0)))
        dispatch = self.enterContext(patch.object(old,'dispatch'))
        old.ENABLE = True
        job = '00000000-0000-4000-8000-000000000001'
        running = [previous]
        invocation = [secrets.token_hex(16)]
        queued = [False]
        events = []
        fault = [None]
        probe = [None]
        # Same user, no real services. The injected port belongs to this test.
        with socket.socket() as temp:
            temp.bind(('127.0.0.1',0))
            port = temp.getsockname()[1]
        reserve = sw.reserve
        def local(address, number):
            self.assertEqual((address, number), (host,38443))
            return reserve('127.0.0.1',port,0)
        self.enterContext(patch.object(sw,'reserve',side_effect=local))

        def fail(point):
            if fault[0] == point:
                fault[0] = None
                raise OSError('injected '+point)

        def ctl(action,*args):
            if action == 'show':
                if args[-1] != i.NAME:
                    return 'LoadState=not-found\nActiveState=inactive'
                active = bool(running[0])
                props = dict(ActiveState='active' if active else 'inactive', LoadState='loaded',
                             FragmentPath=str(i.UNIT), UnitFileState='enabled', DropInPaths='',
                             NeedDaemonReload='no', MainPID=os.getpid() if active else 0,
                             InvocationID=invocation[0], Job='')
                if queued[0]:
                    props.update(ActiveState='activating',SubState='auto-restart')
                return '\n'.join(f'{k}={v}' for k,v in props.items())
            self.assertIn(action, ('stop','daemon-reload','start'))
            self.assertEqual(args, () if action=='daemon-reload' else (i.NAME,))
            events.append(action)
            if action == 'stop':
                if probe[0]:
                    callback, probe[0] = probe[0], None
                    callback()
                running[0] = None
                queued[0] = False
                fail('stop-ack')
                if fault[0]=='sigterm':
                    fault[0]=None
                    signal.raise_signal(signal.SIGTERM)
            elif action == 'daemon-reload':
                fail('reload')
            else:
                self.assertIsNone(running[0])
                fail('start')
                if fault[0]=='auto-restart':
                    queued[0]=True
                    fail('auto-restart')
                raw = i.UNIT.read_bytes()
                self.assertTrue(raw in (target_bytes,original_bytes))
                invocation[0] = secrets.token_hex(16)
                running[0] = previous if raw==original_bytes else i.release(digest)
                if running[0] != previous:
                    self.assertTrue(sw.pending())
                    with self.assertRaises(PermissionError):
                        b.api(request(owner,'restart',job))
                    if fault[0]=='start-ack':
                        # A connection closed by the failed candidate leaves
                        # its server port in TIME_WAIT during actual rollback.
                        with socket.socket() as listener:
                            listener.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
                            listener.bind(('127.0.0.1',port))
                            listener.listen(1)
                            with socket.create_connection(listener.getsockname(),timeout=3) as client:
                                peer, _ = listener.accept()
                                peer.close()
                                self.assertEqual(client.recv(1),b'')
                        fail('start-ack')
                    if fault[0]=='interrupt':
                        fault[0]=None
                        raise KeyboardInterrupt
                    if fault[0]=='no-collection':
                        return
                    with patch.dict(os.environ, {'INVOCATION_ID':invocation[0]}):
                        b.collect(b.sources())

        self.enterContext(patch.object(i,'ctl',side_effect=ctl))
        replace = os.replace
        def stage(src, dst):
            if dst == i.UNIT:
                fail('stage')
            replace(src,dst)
            if dst == i.UNIT:
                fail('renamed')
        self.enterContext(patch.object(os,'replace',side_effect=stage))
        def install():
            i.main(['instalar',i.ALLOW])
        def restored():
            self.assertEqual(running[0],previous)
            self.assertTrue(i.UNIT.read_bytes()==original_bytes)
            self.assertEqual(link.lstat().st_ino,inode)
            self.assertFalse(sw.pending())

        # Positive control: the unmodified old API really admits and dispatches
        # this signed request without the fence. Never call a real Gateway.
        self.assertEqual(old.api(request(owner,'restart',job))['job'],'waiting')
        dispatch.assert_called_once_with()
        dispatch.reset_mock()
        with self.assertRaises(i.Blocked):
            install()
        self.assertFalse(events)
        with closing(b.database()) as db,db:
            db.execute('delete from jobs where id=?',(job,))
        restored()
        before = snapshot()
        self.check_evidence(b,i)
        for case in ('stop-ack','stage','renamed','reload','start','start-ack','auto-restart','interrupt','sigterm','no-collection'):
            with self.subTest(fault=case):
                fault[0] = case
                with self.assertRaises((OSError,KeyboardInterrupt,i.Blocked)):
                    install()
                restored()
                self.assertTrue(before == snapshot())
        fault[0] = None
        # A real listener must not be evicted, and recovery must be resumable
        # by a fresh installer invocation once the endpoint becomes free.
        with socket.socket() as other:
            other.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
            other.bind(('127.0.0.1', port))
            other.listen(1)
            with self.assertRaises(i.Blocked):
                install()
            self.assertIsNone(running[0])
            self.assertTrue(sw.pending())
            self.assertEqual(other.getsockopt(socket.SOL_SOCKET,socket.SO_ACCEPTCONN),1)
            with self.assertRaises(OSError):
                i.main(['recuperar'])
        # A different unit, even with the right file name, is not ours.
        i.UNIT.write_bytes(b'foreign')
        prior_events = list(events)
        with self.assertRaises(i.Blocked):
            i.main(['recuperar'])
        self.assertEqual(i.UNIT.read_bytes(), b'foreign')
        self.assertEqual(events,prior_events)
        i.UNIT.write_bytes(original_bytes)
        i.main(['recuperar'])
        restored()
        # Only the candidate collector can acknowledge acceptance. A prior
        # invocation's otherwise fresh receipt is not sufficient.
        source = b.sources()['default']
        source.parent.mkdir(parents=True,exist_ok=True)
        with closing(sqlite3.connect(source)) as db:
            db.executescript('create table sessions(id text primary key,source text,started_at real,'
                'ended_at real,profile_name text,title text,model text,input_tokens integer,'
                'output_tokens integer,api_call_count integer,billing_provider text,billing_mode text,'
                'parent_session_id text); create table messages(id integer primary key autoincrement,'
                'session_id text,timestamp real,role text,content text);')
        self.concurrent_stop(old,owner,reader,job,host,probe,install)
        self.assertEqual(running[0],i.release(digest))
        self.assertFalse(sw.pending())
        dispatch.assert_not_called()
        self.assertEqual(old.api(request(reader))['epoch'],b.api(request(reader))['epoch'])
        i.main(['reverter'])
        restored()
        after = snapshot()
        for table in ('jobs','phone','history','samples'):
            self.assertTrue(before[table] == after[table],table)
        for name in ('salt','read_key','epoch'):
            self.assertTrue(dict(before['pace_meta'])[name]==dict(after['pace_meta'])[name])
        fault[0]='no-collection'
        with self.assertRaises(i.Blocked):
            install()
        restored()

    def check_evidence(self,b,i):
        with closing(b.database()) as db:
            original = i.inspect(db,True)
            db.execute('begin immediate')
            db.execute('update phone set pk=?',(public(ec.generate_private_key(ec.SECP256R1())),))
            with self.assertRaises(i.Blocked):
                i.preserved(original,db)
            db.rollback()
            for sql in ("update history set n=n+1", "update samples set u=u+1",
                        "update jobs set status='waiting'", "update pace_meta set v=randomblob(32) where k='salt'",
                        "update pace_meta set v=v+1 where k='epoch'", "update pace_meta set v='[]' where k='read_key'"):
                db.execute('begin immediate')
                db.execute(sql)
                with self.assertRaises(i.Blocked):
                    i.preserved(original,db)
                db.rollback()

    def concurrent_stop(self, old, owner, reader, job, host, probe, install):
        ctx = ssl.create_default_context(cadata=(old.ROOT/'cert.pem').read_text())
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        reached = threading.Event()
        database = old.database
        def traced():
            db = database()
            db.execute('pragma busy_timeout=120')
            db.set_trace_callback(lambda sql: reached.set() if sql.lower()=='begin immediate' else None)
            return db
        with old.serve('127.0.0.1',0) as server, patch.object(old,'database',side_effect=traced):
            worker = threading.Thread(target=server.serve_forever,daemon=True)
            worker.start()
            def post(req):
                body = json.dumps(req).encode()
                with socket.create_connection(server.server_address,timeout=4) as raw, ctx.wrap_socket(raw,server_hostname=host) as tls:
                    tls.sendall(b'POST /pace HTTP/1.1\r\nHost: local\r\nConnection: close\r\nContent-Length: '+
                                str(len(body)).encode()+b'\r\n\r\n'+body)
                    response = http.client.HTTPResponse(tls)
                    response.begin()
                    response.read()
                    return response.status
            def race():
                self.assertEqual(post(request(reader)),200)
                self.assertEqual(post(request(owner,'restart',job)),403)
                self.assertTrue(reached.is_set())
                with closing(database()) as db:
                    self.assertIsNone(db.execute('select 1 from jobs where id=?',(job,)).fetchone())
                server.shutdown()
            probe[0] = race
            try:
                install()
                self.assertIsNone(probe[0])
            finally:
                server.shutdown()
                worker.join(4)


if __name__ == '__main__':
    if not sys.flags.isolated or not sys.dont_write_bytecode or os.geteuid() == 0:
        sys.exit('Use python3 -IB without sudo')
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('sha256')
    parser.add_argument('--wal',action='store_true',help='Exercise WAL in the disposable database')
    args = parser.parse_args()
    unittest.main(argv=[sys.argv[0]], verbosity=2)
