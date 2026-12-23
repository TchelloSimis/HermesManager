"""Managed Pace cutover. The old process does not understand a new file lock:
its SQLite writer transaction is the common admission boundary instead.
"""
from contextlib import closing, contextmanager
import errno
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import socket
import tempfile
import time


APPS = Path.home()/'.local/share/hermes-pace'
PENDING = APPS/'.device-transition-v1'
SAMPLE = 'devices_collection_v1'


def evidence(db, tables):
    # Streaming, type- and row-sensitive; never print or persist the digests.
    result = {}
    without_rowid = {r[1] for r in db.execute('pragma table_list') if r[0]=='main' and r[4]}
    for table in tables:
        digest = hashlib.sha256()
        query = 'select rowid,* from "'+table+'" order by rowid'
        if table in without_rowid:
            pk = sorted((r[5],r[0]+1) for r in db.execute('pragma table_info("'+table+'")') if r[5])
            query = 'select * from "'+table+'" order by '+','.join(str(k) for _,k in pk)
        for row in db.execute(query):
            raw = repr(row).encode()
            digest.update(len(raw).to_bytes(8, 'big'))
            digest.update(raw)
        result[table] = digest.digest()
    return result


def pending():
    return os.path.lexists(PENDING)


def complete(db, stamp, telemetry):
    return (telemetry.ready(db) and db.execute(
        'select count(*)>0 and min(t)=? and max(t)=? and min(ok)=1 from coverage',
        (stamp, stamp)).fetchone()[0] and db.execute(
        "select 1 from pace_meta where k='last_good' and v>=?", (stamp,)).fetchone())


def receipt(db, stamp, telemetry):
    # Inside the actual collector transaction, not the service READY callback.
    invocation = os.environ.get('INVOCATION_ID', '')
    if pending() and re.fullmatch('[0-9a-f]{32}', invocation) and complete(db, stamp, telemetry):
        db.execute('insert or replace into pace_meta values(?,?)',
                   (SAMPLE, json.dumps([invocation, os.getpid(), stamp])))


def sync_directory(path):
    fd = os.open(path, os.O_DIRECTORY | os.O_NOFOLLOW | os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def atomic(path, prior, data):
    # Stage on the same filesystem. Never truncate the only recoverable unit.
    fd, name = tempfile.mkstemp(dir=path.parent, prefix='.pace-stage-')
    stage = Path(name)
    try:
        with os.fdopen(fd, 'wb') as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        if prior is None:
            if os.path.lexists(path):
                raise FileExistsError
        elif path.is_symlink() or path.read_bytes() != prior:
            raise PermissionError
        os.replace(stage, path)
        sync_directory(path.parent)
    finally:
        stage.unlink(missing_ok=True)


@contextmanager
def reserve(host, port, timeout=4):
    # Same reuse policy as ThreadingHTTPServer, never SO_REUSEPORT. listen()
    # distinguishes a usable endpoint from a mere successful shared bind.
    end = time.monotonic()+timeout
    while True:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                sock.bind((host, port))
                sock.listen(1)
            except OSError as exc:
                if exc.errno != errno.EADDRINUSE or time.monotonic() >= end:
                    raise
            else:
                yield
                return
        time.sleep(.1)


def runtime_matches(pid, release):
    proc = Path('/proc')/str(pid)
    return proc.stat().st_uid == os.geteuid() and (proc/'cwd').resolve(strict=True) == release


def interrupted(*_):
    raise KeyboardInterrupt


class Cutover:
    collection_timeout = 75
    settle_timeout = 15

    def __init__(self, installer, bridge, digest):
        self.i, self.b, self.digest = installer, bridge, digest
        self.old = installer.PREVIOUS
        self.need = installer.require
        self.need(installer.APPS == APPS and installer.STATE == bridge.ROOT, 'Destino divergente.')

    def verified(self, digest):
        i = self.i
        i.directory(i.release(digest), True)
        self.need(i.verify(i.release(digest))[1] == digest, 'Código divergente.')

    def unit(self):
        i = self.i
        i.directory(i.UNIT.parent)
        i.regular(i.UNIT, True)
        link = i.UNIT.parent/'default.target.wants'/i.NAME
        i.directory(link.parent)
        self.need(link.is_symlink() and link.lstat().st_uid == os.geteuid()
                  and link.resolve(strict=True) == i.UNIT, 'Habilitação divergente.')
        return i.UNIT.read_bytes()

    def settled(self):
        i = self.i
        end = time.monotonic()+self.settle_timeout
        while True:
            info = i.show(i.NAME)
            self.need(info.get('FragmentPath') == str(i.UNIT) and info.get('UnitFileState') == 'enabled',
                      'Unidade divergente.')
            if info.get('Job') in ('', '0') and info['ActiveState'] in ('active','failed','inactive'):
                return info
            self.need(time.monotonic() < end, 'Transição ainda não conciliada.')
            time.sleep(.2)

    def running(self, digest, control):
        i = self.i
        info = self.settled()
        self.need(info['ActiveState'] == 'active' and int(info['MainPID']) > 0 and
                  re.fullmatch('[0-9a-f]{32}', info['InvocationID']) and
                  runtime_matches(info['MainPID'], i.release(digest)) and
                  self.unit() == i.unit(digest, control) and i.own(digest, control) == info,
                  'Processo ou unidade divergente.')
        return info

    def stopped(self):
        info = self.settled()
        self.need(info['ActiveState'] in ('inactive','failed') and info.get('MainPID') == '0',
                  'Parada não confirmada.')

    def stop(self, digest, control, backup=False, *, queued=False):
        i, b = self.i, self.b
        # This lock protects collection. BEGIN IMMEDIATE additionally fences
        # *unmodified* 1.5.0 restart(), even on WAL and across processes.
        with i.locked(i.STATE), i.readonly(i.STATE) as check, closing(b.database()) as gate:
            gate.execute('pragma trusted_schema=off')
            gate.execute('pragma busy_timeout=0')
            gate.execute('begin immediate')
            self.need(check.execute('pragma database_list').fetchone()[2] == str(i.STATE/'pace.db'),
                      'Banco divergente.')
            self.need(not b.busy(gate, int(time.time())), 'Pedido em curso ou recente.')
            if backup:
                files = i.credentials(i.STATE, self.host)
                before = i.inspect(gate, True)
                self.need(b.telemetry.epoch(gate) > 0, 'Coleta v2 necessária.')
                self.need(i.backup(b, self.host, files) == before, 'Ensaio divergente.')
                i.preserved(before, gate)
            self.verified(digest)
            i.no_collector()
            if queued:
                # A failed Type=notify start can park in RestartSec without a
                # live process. Cancel only that verified candidate's timer.
                info = i.own(digest, control)
                self.need(info.get('SubState') == 'auto-restart' and info.get('MainPID') == '0'
                          and info.get('ActiveState') == 'activating' and self.unit() == i.unit(digest, control)
                          and info.get('UnitFileState') == 'enabled', 'Reinício não reconhecido.')
            else:
                self.running(digest, control)
            if backup:
                atomic(PENDING, None, self.intent)
            self.need(not b.busy(gate, int(time.time())), 'Pedido pendente.')
            # Do not unlock between sending stop and observing its effect,
            # even if the command loses its ACK or the operator interrupts it.
            mask = signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT, signal.SIGTERM})
            try:
                try:
                    i.ctl('stop', i.NAME)
                finally:
                    self.stopped()
            finally:
                signal.pthread_sigmask(signal.SIG_SETMASK, mask)

    def start(self, source, target, control):
        i = self.i
        self.verified(target)
        with reserve(self.host, i.PORT), i.locked(i.STATE):
            i.no_collector()
            i.credentials(i.STATE, self.host)
            with i.readonly(i.STATE) as db:
                i.inspect(db, True)
            self.stopped()
            wanted = i.unit(target, control)
            self.need(self.unit() == source, 'Unidade alheia.')
            if source != wanted:
                atomic(i.UNIT, source, wanted)
            i.ctl('daemon-reload')
            i.own(target, control)
            self.stopped()
        i.ctl('start', i.NAME)
        return self.running(target, control)

    def collected(self, info, control):
        i = self.i
        end = time.monotonic()+self.collection_timeout
        while True:
            with closing(self.b.database()) as db:
                db.execute('pragma query_only=on')
                db.execute('begin')
                row = db.execute('select v from pace_meta where k=?', (SAMPLE,)).fetchone()
                if row:
                    invocation, pid, stamp = json.loads(row[0])
                    if (invocation == info['InvocationID'] and pid == int(info['MainPID']) and
                            type(stamp) is int and complete(db, stamp, self.b.telemetry)):
                        self.need(self.running(self.digest, control) == info, 'Processo mudou.')
                        return
            self.need(time.monotonic() < end, 'Sem coleta confirmada da nova instância.')
            time.sleep(.5)

    def finish(self):
        self.i.regular(PENDING, True)
        self.need(PENDING.read_bytes() == self.intent, 'Registro de transição divergente.')
        PENDING.unlink()
        sync_directory(APPS)

    def restore(self):
        i = self.i
        i.regular(PENDING, True)
        self.need(PENDING.stat().st_size < 1024, 'Registro inválido.')
        self.intent = PENDING.read_bytes()
        digest, previous, target = json.loads(self.intent)
        self.need(digest == self.digest and type(previous) is bool and type(target) is bool,
                  'Recuperação de outra versão.')
        self.verified(self.old)
        raw = self.unit()
        old = i.unit(self.old, previous)
        self.need(raw in (old, i.unit(self.digest, target)), 'Não substituir unidade desconhecida.')
        if raw != old and i.show(i.NAME).get('SubState') == 'auto-restart':
            self.stop(self.digest, target, queued=True)
        elif self.settled()['ActiveState'] == 'active':
            if raw == old:
                self.running(self.old, previous)
                self.finish()
                return
            self.stop(self.digest, target)
        self.start(raw, self.old, previous)
        self.finish()

    def transition(self, args, data):
        i = self.i
        self.host = i.address()
        i.directory(i.STATE, True)
        i.directory(APPS, True)
        with i.locked(APPS):
            if args == ['recuperar']:
                self.restore()
                print('Serviço anterior confirmado. Confira a coleta separadamente.')
                return
            self.need(not pending(), 'Transição pendente: conferir e usar recuperar.')
            if args == ['reverter']:
                raw = self.unit()
                control = raw == i.unit(self.digest, True)
                self.need(raw == i.unit(self.digest, control), 'Candidato não reconhecido.')
                self.running(self.digest, control)
                self.verified(self.old)
                atomic(PENDING, None, json.dumps([self.digest, control, control]).encode())
                self.restore()
                return
            self.need(args in (['instalar'], ['instalar', i.ALLOW]), 'Ação inválida.')
            control = len(args) == 2
            previous = self.unit() == i.unit(self.old, True)
            self.running(self.old, previous)
            self.need(not control or previous, 'Não ampliar controle na atualização.')
            if control:
                i.check_gateway()
            i.publish(data, self.digest)
            self.verified(self.digest)
            self.intent = json.dumps([self.digest, previous, control]).encode()
            try:
                self.stop(self.old, previous, backup=True)
                info = self.start(i.unit(self.old, previous), self.digest, control)
                self.collected(info, control)
                self.finish()
            except BaseException:
                if pending():
                    try:
                        self.restore()
                    except BaseException:
                        raise i.Blocked('Recuperação pendente. Confira a unidade e a porta; use recuperar.') from None
                    print('Serviço anterior confirmado. Confira a coleta separadamente.')
                raise
            print('Nova ponte e coleta confirmadas.')

    def run(self, args, data):
        previous = signal.signal(signal.SIGTERM, interrupted)
        try:
            self.transition(args, data)
        finally:
            signal.signal(signal.SIGTERM, previous)
