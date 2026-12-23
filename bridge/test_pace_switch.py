"""Linux host checks for the adapter without any installed Pace kit or service."""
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
import unittest
from unittest.mock import patch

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
