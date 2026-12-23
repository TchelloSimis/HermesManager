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
import secrets
import signal
import socket
import tempfile
import time


APPS = Path.home()/'.local/share/hermes-pace'
PENDING = APPS/'.device-transition-v1'
SAMPLE = 'devices_collection_v1'
FENCE = 'pace-maintenance:'  # Not a UUID: never a signed job or a replacement target.


def process_stamp(pid):
    # Linux start ticks distinguish PID reuse. Inspection failures fail closed.
    try:
        return int((Path('/proc')/str(pid)/'stat').read_bytes().rsplit(b')',1)[1].split()[19])
    except FileNotFoundError:
        return None


def fence_row(token):
    return (FENCE+token, '', 'waiting', 0)


def fenced(db, token):
    return db.execute('select id,old,status,stamp from jobs where id=?',
                      (FENCE+token,)).fetchall() == [fence_row(token)]


def other_jobs(db, token):
    return db.execute("select 1 from jobs where id is not ? and (status='waiting' or "
                      "(status='replaced' and stamp>?)) limit 1",
                      (FENCE+token, int(time.time())-120)).fetchone() is not None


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

    @contextmanager
    def writer(self):
        i = self.i
        with i.readonly(i.STATE) as check:
            self.need(check.execute('pragma database_list').fetchone()[2] == str(i.STATE/'pace.db'),
                      'Banco divergente.')
        # Do not keep a second read transaction across commit in DELETE mode.
        with closing(self.b.database()) as db:
            db.execute('pragma trusted_schema=off')
            db.execute('pragma synchronous=full')
            db.execute('pragma busy_timeout=3000')
            db.execute('begin immediate')
            self.need(db.execute('pragma journal_mode').fetchone()[0] in ('delete','wal')
                      and db.execute('pragma database_list').fetchone()[2] == str(i.STATE/'pace.db'),
                      'Banco ou journal divergente.')
            self.need(not db.execute("select 1 from sqlite_master where type in ('trigger','view')").fetchone(),
                      'Esquema inesperado.')
            yield db  # Caller commits explicitly. Otherwise close rolls back.

    def record(self, phase, final=None):
        data = json.dumps([*self.details,phase,final]).encode()
        atomic(PENDING, self.intent, data)
        self.intent = data

    def check_fence(self, db):
        self.need(fenced(db,self.token) and not other_jobs(db,self.token),
                  'Reserva ausente ou outro pedido em curso. Confira os recibos.')

    def arm(self, db, digest, control, target):
        # Both directions check under the original admission writer BEFORE
        # creating any intent. Prepared without a committed row never calls stop.
        b = self.b
        self.need(not b.busy(db,int(time.time())), 'Pedido em curso ou recente.')
        info = self.running(digest, control)
        pid = int(info['MainPID'])
        ticks = process_stamp(pid)
        self.need(ticks and self.running(digest,control) == info, 'Processo mudou.')
        self.token = secrets.token_hex(16)
        self.intent = None
        self.details = [self.digest, control, target, digest, info['InvocationID'], pid, ticks, self.token]
        self.record('prepared')
        # 1.5.0 ignores PENDING, but restart() checks busy() in its own writer.
        # This committed waiting row survives a timeout, SIGKILL and reboot.
        # Empty old prevents status reconciliation; the nonce is never reused.
        db.execute('insert into jobs(id,old,status,stamp) values(?,?,?,?)', fence_row(self.token))
        self.need(b.busy(db,int(time.time())), 'Reserva incompatível.')
        db.commit()
        self.record('armed')
        db.execute('begin immediate')
        self.check_fence(db)
        self.need(self.running(digest,control) == info, 'Processo mudou.')

    def stop(self, digest, control, *, target=None, backup=False, queued=False):
        i, b = self.i, self.b
        with i.locked(i.STATE), self.writer() as gate:
            if target is not None:
                self.need(not b.busy(gate,int(time.time())), 'Pedido em curso ou recente.')
            else:
                self.check_fence(gate)
            if backup:
                files = i.credentials(i.STATE, self.host)
                before = i.inspect(gate, True)
                self.need(b.telemetry.epoch(gate) > 0, 'Coleta v2 necessária.')
                self.need(i.backup(b, self.host, files) == before, 'Ensaio divergente.')
                i.preserved(before, gate)
            self.verified(digest)
            i.no_collector()
            if queued:
                info = i.own(digest, control)
                self.need(info.get('SubState') == 'auto-restart' and info.get('MainPID') == '0'
                          and info.get('ActiveState') == 'activating' and self.unit() == i.unit(digest, control)
                          and info.get('UnitFileState') == 'enabled', 'Reinício não reconhecido.')
            elif target is not None:
                self.arm(gate,digest,control,target)
            else:
                self.running(digest,control)
            mask = signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT, signal.SIGTERM})
            try:
                try:
                    i.ctl('stop', i.NAME)
                finally:
                    self.stopped()
                    self.departed()
            finally:
                signal.pthread_sigmask(signal.SIG_SETMASK, mask)

    def departed(self):
        pid, ticks = self.details[5:7]
        self.need(process_stamp(pid) != ticks, 'Instância original ainda presente.')

    def start(self, source, target, control):
        i = self.i
        self.verified(target)
        with reserve(self.host, i.PORT), i.locked(i.STATE):
            i.no_collector()
            i.credentials(i.STATE, self.host)
            with i.readonly(i.STATE) as db:
                i.inspect(db, True)
                self.check_fence(db)
            self.stopped()
            self.departed()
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

    def unlink_intent(self):
        self.i.regular(PENDING, True)
        self.need(PENDING.read_bytes() == self.intent, 'Registro de transição divergente.')
        PENDING.unlink()
        sync_directory(APPS)

    def finish(self, digest, control, info, *, releasing=False):
        # Never thaw an unconfirmed predecessor. Even an explicit recovery
        # must first observe its exit and a different verified invocation.
        self.departed()
        self.need(info['InvocationID'] != self.details[4], 'Mesma instância de origem.')
        with self.writer() as db:
            self.need(self.running(digest,control) == info, 'Processo mudou.')
            if not releasing or fenced(db,self.token):
                self.check_fence(db)
                if not releasing:
                    self.record('releasing',[digest,info['InvocationID']])
                count = db.execute('delete from jobs where id=? and old=? and status=? and stamp=?',
                                   fence_row(self.token)).rowcount
                self.need(count == 1, 'Reserva divergente.')
            else:
                self.need(not db.execute('select 1 from jobs where id=?',(FENCE+self.token,)).fetchone(),
                          'Reserva alterada.')
            self.need(not self.b.busy(db,int(time.time())), 'Reconcilie o pedido antes de concluir.')
            db.commit()
            self.unlink_intent()

    def restore(self, *, explicit=False):
        i = self.i
        i.regular(PENDING, True)
        self.need(PENDING.stat().st_size < 1024, 'Registro inválido.')
        self.intent = PENDING.read_bytes()
        data = json.loads(self.intent)
        self.need(isinstance(data,list) and len(data)==10, 'Formato de transição incompatível.')
        self.details, phase, final = data[:8], data[8], data[9]
        digest, previous, target, source, initial, pid, ticks, self.token = self.details
        self.need(digest == self.digest and type(previous) is bool and type(target) is bool
                  and source in (self.old,digest) and re.fullmatch('[0-9a-f]{32}',initial)
                  and type(pid) is int and pid > 0 and type(ticks) is int and ticks > 0
                  and re.fullmatch('[0-9a-f]{32}',self.token) and phase in ('prepared','armed','releasing'),
                  'Recuperação de outra versão.')
        self.verified(self.old)
        raw = self.unit()
        old = i.unit(self.old, previous)
        self.need(raw in (old, i.unit(self.digest, target)), 'Não substituir unidade desconhecida.')
        if phase == 'releasing':
            # The durable decision preceded DELETE; never issue another stop.
            chosen, invocation = final
            self.need(chosen in (self.old,digest), 'Versão desconhecida.')
            self.verified(chosen)
            control = previous if chosen == self.old else target
            info = self.running(chosen,control)
            self.need(info['InvocationID'] == invocation, 'Instância de destino mudou.')
            self.finish(chosen,control,info,releasing=True)
            return
        with self.writer() as db:
            if phase == 'prepared' and not fenced(db,self.token):
                self.need(not self.b.busy(db,int(time.time())) and
                          not db.execute('select 1 from jobs where id=?',(FENCE+self.token,)).fetchone()
                          and self.running(source,previous)['InvocationID'] == initial,
                          'Preparo interrompido. Confira a origem e os recibos.')
                self.unlink_intent()
                return
            self.check_fence(db)
        if raw != old and i.show(i.NAME).get('SubState') == 'auto-restart':
            self.stop(self.digest, target, queued=True)
        elif self.settled()['ActiveState'] == 'active':
            if raw == old:
                info = self.running(self.old, previous)
                if info['InvocationID'] != initial:
                    self.finish(self.old,previous,info)
                    return
                self.need(explicit, 'Parada incerta; reserva mantida. Use recuperar após conferir.')
                self.stop(self.old,previous)
            else:
                self.stop(self.digest,target)
        info = self.start(raw, self.old, previous)
        self.finish(self.old,previous,info)

    def transition(self, args, data):
        i = self.i
        self.host = i.address()
        i.directory(i.STATE, True)
        i.directory(APPS, True)
        with i.locked(APPS):
            if args == ['recuperar']:
                self.restore(explicit=True)
                print('Transição conciliada. Confira a versão ativa e a coleta separadamente.')
                return
            self.need(not pending(), 'Transição pendente: conferir e usar recuperar.')
            if args == ['reverter']:
                raw = self.unit()
                control = raw == i.unit(self.digest, True)
                self.need(raw == i.unit(self.digest, control), 'Candidato não reconhecido.')
                self.running(self.digest, control)
                self.verified(self.old)
                self.stop(self.digest,control,target=control)
                info = self.start(raw,self.old,control)
                self.finish(self.old,control,info)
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
            try:
                self.stop(self.old, previous, target=control, backup=True)
                info = self.start(i.unit(self.old, previous), self.digest, control)
                self.collected(info, control)
                self.finish(self.digest,control,info)
            except BaseException:
                if pending():
                    try:
                        self.restore()
                    except BaseException:
                        raise i.Blocked('Recuperação pendente. Confira a unidade e a porta; use recuperar.') from None
                    print('Transição conciliada. Confira a versão ativa e a coleta separadamente.')
                raise
            print('Nova ponte e coleta confirmadas.')

    def run(self, args, data):
        previous = signal.signal(signal.SIGTERM, interrupted)
        try:
            self.transition(args, data)
        finally:
            signal.signal(signal.SIGTERM, previous)