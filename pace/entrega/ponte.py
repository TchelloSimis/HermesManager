"""Transição local de uma ponte já vinculada. Não inicia o pareamento."""
import base64
from contextlib import closing, contextmanager
import datetime
import errno
import fcntl
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import sqlite3
import stat
import subprocess
import sys
import tempfile
import threading
import time

VERSION = '1.5.11'
# Only this verified prior installation can be upgraded in place.
PREVIOUS = 'e148d661a653d75ee6629831d5e55a9cd1f0b5956a77e133c0d21a656b42bcd5'
def deployed_version(digest):
    return '1.5.10' if digest == PREVIOUS else VERSION
FILES = ('devices.py', 'pace_switch.py', 'Atualizar.sh', 'GUIA.md', 'Iniciar.sh', 'README.md', 'bridge.py', 'gateway_activity.py',
         'entrega/ponte.py', 'pace_observer/__init__.py', 'signals_pace.py', 'telemetry.py', 'estimates.py', 'calibration.py', 'groupfit.py', 'pooled.py', 'weighted.py', 'recovery.py', 'plan_audit.py', 'pace_observer/plugin.yaml')
CHECKS = 'SHA256SUMS'
HERE = Path(__file__).resolve().parents[1]
HOME = Path.home()
STATE = HOME/'.local/state/hermes-pace'
BACKUPS = STATE.parent/'hermes-pace-backups'
APPS = HOME/'.local/share/hermes-pace'
NAME = 'hermes-pace-bridge.service'
GATEWAY = 'hermes-gateway.service'
ALLOW = '--allow-restart'
UNIT = HOME/'.config/systemd/user'/NAME
PORT = 38443


class Blocked(Exception):
    pass


class Temporary(Exception):
    pass


def require(condition, message):
    if not condition:
        raise Blocked(message)


def regular(path, private=False):
    s = path.lstat()
    require(stat.S_ISREG(s.st_mode) and s.st_nlink == 1 and s.st_uid == os.geteuid()
            and not s.st_mode & (0o077 if private else 0o022), 'Arquivo inseguro: '+path.name)
    return s


def directory(path, private=False, create=False):
    require(path.is_relative_to(HOME) and HOME.is_absolute(), 'HOME incompatível.')
    current = HOME
    for part in ('', *path.relative_to(HOME).parts):
        current = current / part
        if create and current != HOME:
            current.mkdir(mode=0o700, exist_ok=True)
        s = current.lstat()
        mask = 0o077 if private and current == path else 0o022
        require(stat.S_ISDIR(s.st_mode) and s.st_uid == os.geteuid() and not s.st_mode & mask,
                'Pasta insegura: '+current.name)


def payload(path):
    data = {}
    for name in FILES:
        file = path/name
        require(not file.parent.is_symlink() and 0 < regular(file).st_size < 1024*1024,
                'Entrada inválida: '+name)
        data[name] = file.read_bytes()
    data['VERSION'] = (VERSION+'\n').encode()
    data[CHECKS] = ''.join(hashlib.sha256(data[k]).hexdigest()+'  '+k+'\n'
                           for k in sorted(data)).encode()
    return data


def verify(path):
    if path == release(PREVIOUS):
        # These bytes and paths were authenticated before upgrade; do not execute old Python.
        checks = path/CHECKS
        require(regular(checks, True).st_size<16384 and hashlib.sha256(checks.read_bytes()).hexdigest()==PREVIOUS, 'Manifesto legado inesperado.')
        allowed={CHECKS,'entrega','pace_observer'}
        for line in checks.read_text().splitlines():
            expected, name=line.split('  ',1)
            require(name in FILES or name=='VERSION', 'Arquivo legado inesperado.')
            target=path/name
            require(not target.parent.is_symlink() and regular(target,True).st_size<1024*1024 and hashlib.sha256(target.read_bytes()).hexdigest()==expected,'Arquivos legados divergentes.')
            allowed.add(name)
        require({p.relative_to(path).as_posix() for p in path.rglob('*')}==allowed,'Conteúdo legado extra.')
        return {},PREVIOUS
    data = payload(path)
    for name in (CHECKS, 'VERSION'):
        require(regular(path/name).st_size == len(data[name]) and (path/name).read_bytes() == data[name],
                'Pacote alterado. Extraia o ZIP conferido em pasta nova.')
    allowed = set(data) | {'entrega', 'pace_observer'}
    require({p.relative_to(path).as_posix() for p in path.rglob('*')} == allowed,
            'Conteúdo extra. Use apenas a pasta recém-extraída.')
    return data, hashlib.sha256(data[CHECKS]).hexdigest()


def write_new(path, data):
    with path.open('xb') as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    regular(path, True)
    require(path.read_bytes() == data, 'Falha ao verificar gravação.')


def release(digest):
    return APPS/(deployed_version(digest)+'-'+digest)


def publish(data, digest):
    directory(APPS, True, True)
    dest = release(digest)
    if not os.path.lexists(dest):
        dest.mkdir(mode=0o700)
        for name, body in data.items():
            (dest/name).parent.mkdir(mode=0o700, exist_ok=True)
            write_new(dest/name, body)
    directory(dest, True)
    require(verify(dest)[1] == digest, 'Cópia instalada divergente.')


def unit(digest, control=False):
    return f'''[Unit]
Description=Hermes Pace {deployed_version(digest)} (ponte privada)
StartLimitIntervalSec=10min
StartLimitBurst=6

[Service]
Type=notify
WorkingDirectory=%h/.local/share/hermes-pace/{deployed_version(digest)}-{digest}
ExecStart=/usr/bin/bash ./Atualizar.sh executar {digest}{' '+ALLOW if control else ''}
Environment=PATH=/usr/bin:/usr/sbin
UMask=0077
NoNewPrivileges=yes
LimitCORE=0
Restart=on-failure
RestartSec=90s
RestartPreventExitStatus=78
TimeoutStartSec=95

[Install]
WantedBy=default.target
'''.encode()


def ctl(*args):
    result = subprocess.run(['systemctl', '--user', *args], capture_output=True, text=True, timeout=110)
    absent = args[0] == 'show' and result.returncode == 4 and 'LoadState=not-found' in result.stdout.splitlines()
    require(result.returncode == 0 or absent, 'systemctl --user '+args[0]+' falhou. Confira o estado antes de repetir.')
    return result.stdout.strip()


def check_dropins(info):
    # Única exceção: política de parada do RPM systemd do Fedora, sem overrides locais.
    path = Path('/usr/lib/systemd/user/service.d/10-timeout-abort.conf')
    expected = '65ada61f9dc2af8c0cf87c3c71fe0eea50a664c07d451cb478238aed64f1cf41'
    paths = info.get('DropInPaths')
    if paths == '':
        return
    require(paths == str(path), 'Sobrescrita inesperada da unidade.')
    effective = dict(TimeoutStopFailureMode='abort', LimitCORE='0', LimitCORESoft='0',
                     UMask='0077', NoNewPrivileges='yes', Type='notify', Restart='on-failure')
    require(all(info.get(k) == v for k, v in effective.items()), 'Política efetiva da ponte divergente.')
    try:
        for parent in reversed(path.parents):
            s = parent.lstat()
            require(stat.S_ISDIR(s.st_mode) and s.st_uid == s.st_gid == 0 and not s.st_mode & 0o022,
                    'Pasta insegura na política do sistema.')
        s = path.lstat()
        require(stat.S_ISREG(s.st_mode) and stat.S_IMODE(s.st_mode) == 0o644
                and s.st_uid == s.st_gid == 0 and s.st_nlink == 1 and s.st_size == 592,
                'Arquivo inseguro na política do sistema.')
        def identity(st):
            return (st.st_dev, st.st_ino, st.st_mode, st.st_uid, st.st_gid, st.st_nlink,
                    st.st_size, st.st_mtime_ns, st.st_ctime_ns)
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        try:
            require(identity(os.fstat(fd)) == identity(s) and hashlib.sha256(os.read(fd, 593)).hexdigest() == expected
                    and identity(os.fstat(fd)) == identity(s) == identity(path.lstat()),
                    'Conteúdo divergente na política do sistema.')
        finally:
            os.close(fd)
    except OSError:
        raise Blocked('Não foi possível verificar a política do sistema.') from None


def show(name):
    fields = 'LoadState,ActiveState,UnitFileState,FragmentPath,DropInPaths,MainPID,NeedDaemonReload'
    if name == NAME:
        fields += ',InvocationID,Job,SubState,TimeoutStopFailureMode,LimitCORE,LimitCORESoft,UMask,NoNewPrivileges,Type,Restart'
    text = ctl('show', '--all', '--property='+fields, name)
    result = dict(line.split('=', 1) for line in text.splitlines() if '=' in line)
    require(result.get('LoadState') in ('loaded', 'not-found') and 'ActiveState' in result,
            'Não foi possível identificar '+name)
    if name == NAME:
        check_dropins(result)
    return result


def no_collector():
    for suffix in ('timer', 'service'):
        name = 'hermes-pace-collect.'+suffix
        props = show(name)
        require(props['ActiveState'] == 'inactive' and
                (props['LoadState'] == 'not-found' or props.get('UnitFileState') in ('disabled','static','linked')),
                'Coleta separada detectada. Não inicie duas coletas: '+name)


def own(digest, control=None):
    directory(UNIT.parent)
    regular(UNIT, True)
    info = show(NAME)
    modes = (False,True) if control is None else (control,)
    require(UNIT.read_bytes() in [unit(digest, mode) for mode in modes] and info.get('FragmentPath') == str(UNIT)
            and info.get('NeedDaemonReload') == 'no'
            and info['LoadState'] == 'loaded', 'Unidade ou sobrescrita inesperada. Nada será parado.')
    return info


def check_gateway():
    # Apenas introspecção: nunca testar o controle enviando uma recarga.
    lines = ctl('show', GATEWAY, '-p', 'Id', '-p', 'LoadState', '-p', 'CanReload')
    props = dict(line.split('=', 1) for line in lines.splitlines() if '=' in line)
    require(props.get('Id') == GATEWAY and props.get('LoadState') == 'loaded'
            and props.get('CanReload') == 'yes', 'O Gateway do usuário não informou suporte a reload. Confira a unidade fixa.')


def address():
    result = subprocess.run(['tailscale', 'ip', '-4'], capture_output=True, text=True, timeout=6)
    host = result.stdout.strip()
    if result.returncode or not host:
        raise Temporary('Conecte o Tailscale.')
    require(ipaddress.IPv4Address(host) in ipaddress.ip_network('100.64.0.0/10'), 'IPv4 Tailscale inválido.')
    return host


@contextmanager
def locked(path):
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Blocked('Outra operação em andamento.') from None
        yield
    finally:
        os.close(fd)


def modules():
    sys.path.insert(0, str(HERE))
    global Cutover, pace_switch
    import pace_switch
    Cutover = pace_switch.Cutover
    import bridge, devices, gateway_activity, signals_pace, pace_observer, telemetry, estimates, calibration, groupfit, pooled, weighted
    for module in (pace_switch, bridge, devices, gateway_activity, signals_pace, pace_observer, telemetry, estimates, calibration, groupfit, pooled, weighted):
        require(Path(module.__file__).resolve().is_relative_to(HERE), 'Importação fora do pacote.')
    require(bridge.ROOT == STATE and bridge.ENABLE is False and bridge.UNIT == GATEWAY, 'Ponte incompatível.')
    return bridge


def credentials(root, host):
    from cryptography import x509
    from cryptography.hazmat.primitives.serialization import load_pem_private_key
    from cryptography.hazmat.primitives.asymmetric import ec
    files = {}
    for name in ('key.pem', 'cert.pem', 'pair.json', 'token'):
        p = root/name
        if name in ('pair.json','token') and not os.path.lexists(p):
            continue
        require(0 < regular(p, True).st_size < 65536, 'Arquivo de vínculo inválido.')
        files[name] = p.read_bytes()
    cert = x509.load_pem_x509_certificate(files['cert.pem'])
    key = load_pem_private_key(files['key.pem'], password=None)
    now = datetime.datetime.now(datetime.timezone.utc)
    if hasattr(cert, 'not_valid_before_utc'):
        start, end = cert.not_valid_before_utc, cert.not_valid_after_utc
    else:
        start = cert.not_valid_before.replace(tzinfo=datetime.timezone.utc)
        end = cert.not_valid_after.replace(tzinfo=datetime.timezone.utc)
    ips = cert.extensions.get_extension_for_class(x509.SubjectAlternativeName).value.get_values_for_type(x509.IPAddress)
    require(start <= now <= end and ips == [ipaddress.IPv4Address(host)] and isinstance(key, ec.EllipticCurvePrivateKey)
            and key.public_key().public_numbers() == cert.public_key().public_numbers(),
            'Verifique o relógio, o certificado e o IP original. Não refaça o vínculo.')
    if 'pair.json' in files:
        pair = json.loads(files['pair.json'])
        require(pair['url'] == f'https://{host}:{PORT}/pace' and pair['cert'].encode() == files['cert.pem']
                and pair['token'] and ('token' not in files or pair['token'].encode() == files['token']),
                'Convite divergente do vínculo.')
    return files


BASE = {'samples':'t u r', 'history':'t agent id kind n', 'last':'agent id n',
        'jobs':'id old status stamp', 'phone':'pk'}


def inspect(db, migrated=False):
    import telemetry, signals_pace
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    db.execute('pragma trusted_schema=off')
    require(db.execute('pragma integrity_check').fetchall() == [('ok',)], 'SQLite inconsistente.')
    require(not db.execute("select 1 from sqlite_master where type in ('trigger','view')").fetchone(), 'Esquema inesperado.')
    names = {r[0] for r in db.execute("select name from sqlite_master where type='table'")}
    with closing(sqlite3.connect(':memory:')) as ref:
        telemetry.schema(ref)
        required = {r[0] for r in ref.execute("select name from sqlite_master where type='table'")}
        signals_pace._schema(ref)
        ref.execute('create table transfer(image text,part integer,data blob,primary key(image,part))')
        known = {r[0] for r in ref.execute("select name from sqlite_master where type='table'")}
        require(BASE.keys() <= names <= known | BASE.keys() and (not migrated or required <= names),
                'Banco ausente, incompleto ou de outra versão.')
        for name in names:
            cols = list(db.execute('pragma table_xinfo('+name+')'))
            expect = BASE[name].split() if name in BASE else [r[1] for r in ref.execute('pragma table_info('+name+')')]
            require([r[1] for r in cols] == expect and not any(r[6] for r in cols), 'Colunas incompatíveis: '+name)
            if name not in BASE:
                require([r[5] for r in cols] == [r[5] for r in ref.execute('pragma table_info('+name+')')],
                        'Índice primário incompatível: '+name)
            elif name in ('samples','jobs'):
                require(cols[0][5] == 1, 'Chave primária incompatível: '+name)
    rows = db.execute('select pk from phone limit 2').fetchall()
    require(len(rows) == 1, 'É necessário exatamente um aparelho vinculado.')
    pk = serialization.load_der_public_key(base64.b64decode(rows[0][0], validate=True))
    require(isinstance(pk, ec.EllipticCurvePublicKey) and isinstance(pk.curve, ec.SECP256R1), 'Chave pública inválida.')
    require(not db.execute("select 1 from samples where typeof(t)!='integer' or t<=0 or typeof(u) not in ('integer','real') or u not between 0 and 100 or typeof(r)!='integer' limit 1").fetchone(), 'Medições inválidas.')
    if migrated or 'ledger' in names:
        require('pace_meta' in names and db.execute("select 1 from pace_meta where k='salt' and typeof(v)='blob' and length(v)=32").fetchone(), 'Identidade local inválida.')
    return rows, {k:db.execute('select count(*) from '+k).fetchone()[0] for k in names}, pace_switch.evidence(db, names)


@contextmanager
def readonly(root):
    p = root/'pace.db'
    regular(p, True)
    for suffix in ('-journal', '-wal', '-shm'):
        side = root/(p.name+suffix)
        if os.path.lexists(side):
            regular(side, True)
            require(suffix != '-journal', 'Há uma transação a conferir. Não apague o journal.')
    with closing(sqlite3.connect(p.as_uri()+'?mode=ro', uri=True, timeout=3)) as db:
        db.execute('pragma query_only=on')
        db.execute('begin')
        yield db


def preserved(before, db):
    require(inspect(db, True) == before, 'Conteúdo divergente.')


def backup(b, host, files):
    with readonly(STATE) as source:
        before = inspect(source)
        directory(BACKUPS, True, True)
        snap = Path(tempfile.mkdtemp(prefix='antes-1.5.11-', dir=BACKUPS))
        for name, raw in files.items():
            write_new(snap/name, raw)
        with closing(sqlite3.connect(snap/'pace.db')) as out:
            source.backup(out)
            out.execute('pragma journal_mode=delete')
    # Reabrir o backup e ensaiar o init real em OUTRA cópia. Nunca coletar aqui.
    require(credentials(snap, host) == files, 'Backup do vínculo divergente.')
    with readonly(snap) as saved, tempfile.TemporaryDirectory(dir=BACKUPS) as tmp:
        require(inspect(saved) == before, 'Backup SQLite divergente.')
        trial = Path(tmp)
        with closing(sqlite3.connect(trial/'pace.db')) as rehearsal:
            saved.backup(rehearsal)
        try:
            b.ROOT = trial
            b.init()
            with readonly(trial) as check:
                preserved(before, check)
        finally:
            b.ROOT = STATE
    write_new(snap/'VERIFICADO', b'1.5.11\n')
    for path in (snap, BACKUPS, BACKUPS.parent):
        fd = os.open(path, os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
    print('Backup privado verificado:', snap, flush=True)
    require(credentials(STATE, host) == files, 'Estado alterado durante a cópia.')
    with readonly(STATE) as check:
        require(inspect(check) == before, 'Banco alterado durante a cópia.')
    return before


def ready():
    addr = os.environ['NOTIFY_SOCKET']
    with socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM) as s:
        s.sendto(b'READY=1', '\0'+addr[1:] if addr.startswith('@') else addr)


def listen(b, managed):
    # Há logins em que o CLI já conhece o IP mas a interface ainda não o tem.
    # Nenhuma coleta começa antes de termos o socket exclusivo.
    deadline = time.monotonic() + (45 if managed else 0)
    delay = 5
    while True:
        try:
            host = address()
            credentials(STATE, host)
            return b.serve(host, PORT)
        except (Temporary, subprocess.TimeoutExpired):
            pass
        except OSError as exc:
            if exc.errno == errno.EADDRINUSE:
                raise Blocked('Porta ocupada. Confira a outra ponte.') from None
            if exc.errno not in (errno.EADDRNOTAVAIL, errno.ENETDOWN, errno.ENETUNREACH):
                raise
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise Temporary('Rede privada ainda indisponível.')
        time.sleep(min(delay, remaining))
        delay = min(20, delay*2)


def sample(b, first):
    retry = 30
    while True:
        try:
            b.collect(b.sources())
            # Maintenance also runs when there is no further model traffic.
            with closing(b.database()) as db:
                row=db.execute("select v from pace_meta where k='epoch'").fetchone()
            if row:
                import pace_observer
                pace_observer.expire(STATE,int(row[0]),int(time.time()))
        except Exception:
            print('Coleta incompleta.', flush=True)
            delay = retry
            retry = min(300, retry*2)
        else:
            delay, retry = 300, 30
        first.set()
        time.sleep(delay)


def serve(b, managed, control=False):
    no_collector()
    directory(STATE, True)
    with readonly(STATE) as db:
        inspect(db, True)
    if control:
        require(managed, 'Controle disponível apenas no serviço conferido.')
        check_gateway()
        b.ENABLE = True
    with listen(b, managed) as server:
        no_collector()
        first = threading.Event()
        threading.Thread(target=sample, args=(b,first), daemon=True).start()
        if managed:
            if not first.wait(5):
                print('Primeira coleta ainda em curso.', flush=True)
            ready()
        else:
            print('Ponte manual ativa. Ctrl+C encerra.', flush=True)
        server.serve_forever()


def main(args):
    os.umask(0o077)
    data, digest = verify(HERE)
    if args == ['conferir']:
        print('Conteúdo conferido:', VERSION, digest)
        return
    if args in (['executar', digest], ['executar', digest, ALLOW]):
        require(HERE == release(digest) and os.environ.get('NOTIFY_SOCKET'), 'Use instalar ou manual.')
        control = args == ['executar', digest, ALLOW]
        own(digest, control)
        serve(modules(), True, control)
        return
    b = modules()
    Cutover(sys.modules[__name__], b, digest).run(args, data)


if __name__ == '__main__':
    try:
        main(sys.argv[1:])
    except KeyboardInterrupt:
        raise SystemExit(130)
    except Blocked as exc:
        print(exc, file=sys.stderr)
        raise SystemExit(78)
    except Temporary as exc:
        print(exc, file=sys.stderr)
        raise SystemExit(75)
    except Exception as exc:
        raise SystemExit('Transição interrompida ('+type(exc).__name__+'). Confira o guia e o estado antes de repetir.')
