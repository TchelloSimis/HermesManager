"""Linux host checks for the adapter without any installed Pace kit or service."""
from concurrent.futures import ThreadPoolExecutor, TimeoutError as FutureTimeout
from contextlib import closing
import errno
import importlib.util
import json
import os
from pathlib import Path
import socket
import sqlite3
import tempfile
import time
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import bridge
import telemetry

spec = importlib.util.spec_from_file_location('switch_fixture',
    Path(__file__).resolve().parents[1]/'tools/pace_switch.py')
sw = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sw)


class Switch(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.enterContext(patch.object(sw, 'PENDING', self.root/'pending'))

    def test_real_time_wait_and_live_listener(self):
        with socket.socket() as listener:
            listener.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
            listener.bind(('127.0.0.1',0))
            address = listener.getsockname()
            listener.listen(1)
            with self.assertRaises(OSError) as error, sw.reserve(*address,timeout=0):
                self.fail('foreign listener displaced')
            self.assertEqual(error.exception.errno,errno.EADDRINUSE)
            # Active close from the server, so TIME_WAIT owns the server port.
            with socket.create_connection(address,timeout=3) as client:
                peer, _ = listener.accept()
                peer.close()
                self.assertEqual(client.recv(1), b'')
        with socket.socket() as plain, self.assertRaises(OSError) as error:
            plain.bind(address)
        self.assertEqual(error.exception.errno,errno.EADDRINUSE)
        with sw.reserve(*address,timeout=1):
            with self.assertRaises(OSError), sw.reserve(*address,timeout=0):
                self.fail('reservation was not exclusive')

    def test_interrupted_unit_publication(self):
        path = self.root/'unit'
        path.write_bytes(b'prior')
        for boundary in ('fsync','replace'):
            with patch.object(sw.os,boundary,side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
                sw.atomic(path,b'prior',b'candidate')
            self.assertEqual(path.read_bytes(),b'prior')
            self.assertEqual(list(self.root.iterdir()),[path])
        with self.assertRaises(PermissionError):
            sw.atomic(path,b'wrong',b'candidate')
        self.assertEqual(path.read_bytes(),b'prior')
        sw.atomic(path,b'prior',b'candidate')
        self.assertEqual(path.read_bytes(),b'candidate')
        self.assertEqual(path.stat().st_mode & 0o777,0o600)

    def test_only_committed_complete_collection_has_receipt(self):
        sw.PENDING.touch()
        stamp = int(time.time())
        with closing(sqlite3.connect(self.root/'fixture.db')) as db, patch.dict(os.environ,{'INVOCATION_ID':'a'*32}):
            db.executescript('create table pace_meta(k text primary key,v);'
                             'create table archive_ready(ok); create table coverage(agent,t,ok);'
                             'insert into archive_ready values(1);')
            db.execute("insert into pace_meta values('last_good',?)",(stamp,))
            db.execute("insert into coverage values('default',?,0)",(stamp,))
            db.commit()
            def read():
                return db.execute('select v from pace_meta where k=?',(sw.SAMPLE,)).fetchone()
            sw.receipt(db,stamp,telemetry)
            self.assertIsNone(read())
            db.execute('update coverage set ok=1')
            sw.receipt(db,stamp+1,telemetry)
            self.assertIsNone(read())
            sw.receipt(db,stamp,telemetry)
            self.assertIsNotNone(read())
            db.rollback()
            self.assertIsNone(read())
            db.execute('update coverage set ok=1')
            sw.receipt(db,stamp,telemetry)
            db.commit()
            self.assertEqual(json.loads(read()[0]),['a'*32,os.getpid(),stamp])

    def test_same_count_tampering_including_without_rowid(self):
        with closing(sqlite3.connect(':memory:')) as db:
            db.executescript('create table journal(k text primary key,v) without rowid;'
                             "insert into journal values('key',1); create table jobs(id text,status);"
                             "insert into jobs values('id','waiting');")
            original = sw.evidence(db,['journal','jobs'])
            db.execute("update journal set v='1'")
            db.execute("update jobs set status='rejected'")
            changed = sw.evidence(db,['journal','jobs'])
            self.assertTrue(all(changed[t]!=original[t] for t in original))

    def test_admission_after_uncertain_stop(self):
        # Public mirror of the legacy restart path; full private-kit HTTPS
        # rehearsal lives in tools/check_pace150.py and needs separate input.
        for mode in ('delete','wal'):
            with self.subTest(mode=mode):
                self.admission(mode)

    def admission(self,mode):
        path = self.root/(mode+'.db')
        reached = threading.Event()
        def writer():
            db = sqlite3.connect(path,timeout=10)
            db.set_trace_callback(lambda sql: reached.set() if sql.lower()=='begin immediate' else None)
            return db
        def require(ok, msg):
            if not ok:
                raise PermissionError(msg)
        with closing(sqlite3.connect(path)) as gate:
            self.assertEqual(gate.execute('pragma journal_mode='+mode).fetchone()[0],mode)
            gate.execute('create table jobs(id text primary key,old text,status text,stamp integer)')
            gate.execute('begin immediate')
            installer = SimpleNamespace(APPS=sw.APPS,STATE=bridge.ROOT,PREVIOUS='prior',require=require)
            switch = sw.Cutover(installer,bridge,'target')
            info = {'MainPID':str(os.getpid()),'InvocationID':'1'*32}
            switch.running = lambda *_:info
            gate.execute("insert into jobs values('real','prior','waiting',0)")
            with self.assertRaises(PermissionError):
                switch.arm(gate,'target',True,True)
            self.assertFalse(sw.pending())
            gate.rollback()
            gate.execute('begin immediate')
            switch.arm(gate,'prior',True,True)
            self.assertTrue(sw.pending())
            self.assertIsNone(bridge.JOB_ID.fullmatch(sw.FENCE+switch.token))
            with (patch.object(bridge,'database',side_effect=writer), patch.object(bridge,'ENABLE',True),
                  patch.object(bridge,'state',return_value=('active','gateway',0)),
                  patch.object(bridge,'dispatch') as dispatch, ThreadPoolExecutor(1) as pool):
                future = pool.submit(bridge.restart,'during')
                try:
                    self.assertTrue(reached.wait(3))
                    with self.assertRaises(FutureTimeout):
                        future.result(.15)
                finally:
                    gate.rollback()  # stop failed; the waiting writer resumes
                future.result(5)
                self.assertTrue(sw.fenced(gate,switch.token))
                self.assertEqual(bridge.status('during',verified=True)['job'],'rejected')
                with self.assertRaises(PermissionError):
                    switch.finish('prior',True,info)
                self.assertTrue(sw.pending())
                # Losing just the file cannot unfreeze the original API.
                sw.PENDING.unlink()
                bridge.restart('later')
                dispatch.assert_not_called()
                self.assertEqual(bridge.status('later',verified=True)['job'],'rejected')
                gate.execute("insert into jobs values('other','prior','waiting',0)")
                with self.assertRaises(PermissionError):
                    switch.check_fence(gate)
                gate.rollback()
                gate.execute('update jobs set old=? where id=?',('foreign',sw.FENCE+switch.token))
                with self.assertRaises(PermissionError):
                    switch.check_fence(gate)
                gate.rollback()
