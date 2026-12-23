"""Bootstrap Linux de usuário. Execute com python3 -IB bridge/agent_setup.py."""
import argparse
import contextlib
import ctypes
import fcntl
import hashlib
import importlib.util
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import socket
import sqlite3
import stat
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
UNIT = 'hermes-manager.service'
MODES = ('none', 'codex', 'anthropic')
FILES = ('manager.py', 'bridge.py', 'devices.py', 'telemetry.py', 'estimates.py', 'groupfit.py', 'plan.py', 'requirements.txt')


class Stop(Exception):
    pass


def need(ok, code):
    if not ok:
        raise Stop(code)


def present(path):
    return os.path.lexists(path)


def direct(path):
    need(path.is_absolute() and path.resolve() == path and not path.is_symlink(), 'caminho_inseguro')
    return path


def owned(path, directory=False):
    s = direct(path).lstat()
    kind = stat.S_ISDIR(s.st_mode) if directory else stat.S_ISREG(s.st_mode) and s.st_nlink == 1
    need(kind and s.st_uid == os.geteuid() and not s.st_mode & 0o077, 'permissoes')
    return [s.st_dev, s.st_ino]


def manifest():
    # Só percorra nomes relativos limpos. Não importe nada do ZIP no diagnóstico.
    path = direct(ROOT/'SHA256SUMS')
    need(path.is_file(), 'manifesto_ausente')
    entries = {}
    for line in path.read_text('utf-8').splitlines():
        m = re.fullmatch(r'([0-9a-f]{64})  ([^\\]+)', line)
        need(m, 'manifesto_invalido')
        digest, name = m.groups()
        part = Path(name)
        need(not part.is_absolute() and '..' not in part.parts and str(part) == name
             and name not in entries and name != 'SHA256SUMS', 'manifesto_invalido')
        item = direct(ROOT/part)
        need(item.is_file() and hashlib.sha256(item.read_bytes()).hexdigest() == digest, 'integridade')
        entries[name] = digest
    required = {'bridge/'+n for n in FILES} | {'bridge/agent_setup.py','AGENTS.md',
                'docs/AGENTE.md','skills/hermes-manager/SKILL.md','README.md','SECURITY.md'}
    need(required <= entries.keys(), 'pacote_incompleto')
    need(re.fullmatch(r'cryptography==[0-9]+[.][0-9]+[.][0-9]+',
                      (ROOT/'bridge/requirements.txt').read_text().strip()), 'requisitos_invalidos')
    return {n: entries['bridge/'+n] for n in FILES}


def env():
    clean = {k: os.environ[k] for k in ('HOME','PATH','LANG','XDG_RUNTIME_DIR','DBUS_SESSION_BUS_ADDRESS','TMPDIR') if k in os.environ}
    clean.update(PIP_CONFIG_FILE=os.devnull, SYSTEMD_COLORS='0', LC_ALL='C.UTF-8')
    return clean


def run(args, error, timeout=12, output=False):
    try:
        result = subprocess.run(args, env=env(), cwd='/', stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE if output else subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL, timeout=timeout, check=True)
        if output:
            return result.stdout.decode('utf-8').strip()
    except (OSError, subprocess.SubprocessError, UnicodeError):
        raise Stop(error) from None


def control(*args, output=False):
    return run(['systemctl','--user','--no-pager',*args], 'systemd_indisponivel', 30, output)


def unit_info():
    keys = ('LoadState','ActiveState','FragmentPath','DropInPaths','UnitFileState','NeedDaemonReload')
    raw = control('show', UNIT, '--all', '--property='+','.join(keys), output=True)
    data = dict(line.split('=',1) for line in raw.splitlines() if '=' in line)
    need(set(keys) <= data.keys(), 'systemd_indisponivel')
    return data


def available(data):
    return (data['LoadState']=='not-found' and data['ActiveState']=='inactive'
            and not any(data[k] for k in ('DropInPaths','FragmentPath','UnitFileState')))


def network():
    value = run(['tailscale','ip','-4'], 'tailscale', output=True)
    try:
        need(ipaddress.IPv4Address(value) in ipaddress.ip_network('100.64.0.0/10'), 'tailscale')
    except ValueError:
        raise Stop('tailscale') from None
    with socket.socket() as sock:
        try:
            sock.bind((value,38443))
        except OSError:
            raise Stop('porta_ou_ip') from None
    return value


def source(home):
    need(home.parent.name != 'profiles' or home.name == 'default', 'perfil_incompativel')
    path = direct(home/'state.db')
    need(path.is_file() and path.stat().st_uid == os.geteuid(), 'perfil_ausente')
    with contextlib.closing(sqlite3.connect(path.as_uri()+'?mode=ro', uri=True, timeout=1)) as db:
        db.execute('pragma trusted_schema=off')
        db.execute('pragma query_only=on')
        def columns(table):
            return {row[1] for row in db.execute('pragma table_info('+table+')')}
        need({'id','source','started_at'} <= columns('sessions') and
             {'session_id','timestamp','role'} <= columns('messages'), 'perfil_incompativel')


def move_new(src, dst):
    # Publicação atômica, inclusive contra um destino vazio criado após a checagem.
    rename = ctypes.CDLL(None, use_errno=True).renameat2
    need(rename(-100, os.fsencode(src), -100, os.fsencode(dst), 1) == 0, 'destino_ocupado_ou_incompativel')


def quote(value):
    text = str(value)
    need(text.isprintable(), 'caminho_inseguro')
    return '"'+text.replace('\\','\\\\').replace('"','\\"').replace('%','%%')+'"'


class Kit:
    def __init__(self):
        home = direct(Path.home())
        self.profile = direct(Path(os.environ.get('HERMES_HOME') or home/'.hermes'))
        self.state = direct(home/'.local/state/hermes-manager')
        self.work = direct(home/'.local/share/hermes-manager')
        self.unit = home/'.config/systemd/user'/UNIT
        self.link = self.unit.parent/'default.target.wants'/UNIT
        self.receipt = self.work/'install.json'
        self.python = self.work/'venv/bin/python'
        self.code = self.work/'app/bridge'
        self.stage = self.work/'pending'
        for path in (self.work,self.state):
            need(not path.is_relative_to(ROOT) and not path.is_relative_to(self.profile)
                 and not ROOT.is_relative_to(path) and not self.profile.is_relative_to(path), 'caminho_inseguro')

    def preflight(self):
        checks = {}
        def test(name, fn):
            try:
                fn()
                checks[name] = 'ok'
            except Stop as e:
                checks[name] = str(e)
            except Exception:
                checks[name] = 'indisponivel'
        test('python', lambda: need(sys.version_info >= (3,11) and all(importlib.util.find_spec(n)
             for n in ('venv','ensurepip','ssl')) and hasattr(ctypes.CDLL(None),'renameat2'), 'python_ou_venv'))
        test('openssl', lambda: run(['openssl','version'], 'openssl'))
        test('perfil', lambda: source(self.profile))
        test('rede', network)
        test('systemd', self.free_unit)
        return checks

    def free_unit(self):
        need(not os.getenv('XDG_CONFIG_HOME') or Path(os.environ['XDG_CONFIG_HOME']) == Path.home()/'.config', 'xdg_personalizado')
        for path in (self.unit,self.link,self.unit.with_name(UNIT+'.d')):
            direct(path.parent)
            need(not present(path), 'unidade_existente')
        need(available(unit_info()), 'unidade_existente')

    def save(self, data):
        tmp = self.work/('receipt-'+secrets.token_hex(8))
        with tmp.open('x') as file:
            json.dump(data, file)
            file.flush()
            os.fsync(file.fileno())
        tmp.replace(self.receipt)

    def load(self):
        identity = owned(self.work, True)
        owned(self.receipt)
        data = json.loads(self.receipt.read_text())
        need(data['work'] == identity and re.fullmatch('[a-f0-9]{32}', data['id'])
             and data['provider'] in MODES and type(data['titles']) is bool
             and type(data['persist']) is bool, 'recibo_invalido')
        return data

    def manager(self, state, *args):
        return [self.python,'-IB',self.code/'manager.py','--state',state,*args]

    def validate(self, data, files):
        need(data.get('state') and owned(self.state, True)==data['state'] and
             owned(self.state/'manager.json')==data['config'], 'estado_divergente')
        owned(self.code, True)
        need(set(self.code.iterdir()) == {self.code/n for n in FILES}, 'codigo_divergente')
        for name, digest in files.items():
            path = self.code/name
            owned(path)
            need(hashlib.sha256(path.read_bytes()).hexdigest()==digest, 'codigo_divergente')
        need(owned(self.work/'venv',True)==data['venv'], 'ambiente_divergente')

    def install(self, args, files):
        checks = self.preflight()
        for key, result in checks.items():
            if key != 'systemd' or args.persist or result in ('unidade_existente','caminho_inseguro'):
                need(result=='ok',result)
        need(not present(self.state), 'estado_existente')
        self.work.mkdir(parents=True, mode=0o700)
        data = dict(id=secrets.token_hex(16), work=owned(self.work,True), provider=args.provider,
                    titles=args.titles, persist=args.persist)
        self.save(data)
        self.code.mkdir(parents=True)
        for name,digest in files.items():
            body = (ROOT/'bridge'/name).read_bytes()
            need(hashlib.sha256(body).hexdigest()==digest, 'integridade')
            with (self.code/name).open('xb') as out:
                out.write(body)
        venv = self.work/'venv'
        run([sys.executable,'-IB','-m','venv',venv], 'falha_venv', 120)
        data['venv'] = owned(venv,True)
        run([self.python,'-IB','-m','pip','--isolated','--disable-pip-version-check','--no-input',
             '--no-cache-dir','install','--only-binary=:all:','-r',self.code/'requirements.txt'], 'falha_pip', 300)
        self.state.parent.mkdir(parents=True, exist_ok=True)
        cmd = self.manager(self.stage, 'setup','--provider',args.provider,'--hermes-home',self.profile,'--host',network())
        run(cmd+(['--titles'] if args.titles else []), 'falha_setup', 120)
        data.update(state=owned(self.stage,True),config=owned(self.stage/'manager.json'))
        self.save(data)
        move_new(self.stage,self.state)
        return data

    def unit_text(self, data):
        command = ' '.join(quote(x) for x in self.manager(self.state,'serve'))
        return (f"# Hermes Manager {data['id']}\n[Unit]\nDescription=Hermes Manager\n"
                f"[Service]\nType=exec\nExecStart=:{command}\nUMask=0077\nNoNewPrivileges=yes\n"
                "Restart=on-failure\nRestartSec=20s\n[Install]\nWantedBy=default.target\n")

    def check_unit(self, data):
        direct(self.link.parent)
        need(owned(self.unit)==data['unit'] and self.unit.read_text()==self.unit_text(data), 'unidade_divergente')
        if present(self.link):
            need(self.link.is_symlink() and self.link.readlink()==self.unit and
                 self.link.lstat().st_ino==data.get('link'), 'link_divergente')

    def inspect(self):
        info = unit_info()
        need(info['LoadState']=='loaded' and info['FragmentPath']==str(self.unit)
             and not info['DropInPaths'] and info['NeedDaemonReload']=='no', 'unidade_divergente')
        return info

    def enable(self, data):
        self.free_unit()
        self.link.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.unit.parent/('.manager-'+data['id'])
        with tmp.open('x') as f:
            f.write(self.unit_text(data))
        data['unit'] = owned(tmp)
        self.save(data)
        move_new(tmp,self.unit)
        tmp = self.link.parent/('.manager-'+data['id'])
        tmp.symlink_to(self.unit)
        data['link'] = tmp.lstat().st_ino
        self.save(data)
        move_new(tmp,self.link)
        self.check_unit(data)
        control('daemon-reload')
        need(self.inspect()['UnitFileState']=='enabled','nao_habilitada')
        control('start',UNIT)

    def status(self, data):
        result = json.loads(run(self.manager(self.state,'report'), 'falha_diagnostico', 90, True))
        need(result['provider']==data['provider'] and result['titles'] is data['titles'], 'estado_divergente')
        need(result['collection'] in ('atual','pendente','atrasada','parcial','aguardando_sincronizacao',
             'aguardando_vinculo') and all(type(result[k]) is bool for k in ('paired','synced','plan_sample','tls')), 'resposta_invalida')
        status = {k:result[k] for k in ('provider','titles','paired','synced','plan_sample','tls','collection')}
        if 'five_hour_sample' in result:
            need(type(result['five_hour_sample']) is bool, 'resposta_invalida')
            status['five_hour_sample'] = result['five_hour_sample']
        status.update(service=False, enabled=False)
        if data.get('unit'):
            self.check_unit(data)
            info = self.inspect()
            status.update(service=info['ActiveState']=='active',enabled=info['UnitFileState']=='enabled' and present(self.link))
        return status

    def rollback(self, data):
        # Nunca apague dados privados; só retire do caminho artefatos próprios.
        if data.get('unit'):
            if present(self.unit):
                self.check_unit(data)
                info = unit_info()
                if not available(info):
                    if self.inspect()['ActiveState'] not in ('inactive','failed'):
                        control('stop',UNIT)
                        need(self.inspect()['ActiveState']=='inactive','parada_nao_confirmada')
                self.check_unit(data)
                if present(self.link):
                    self.link.unlink()
                self.unit.unlink()
            need(not present(self.link), 'link_divergente')
            control('daemon-reload')
            need(available(unit_info()),'remocao_nao_confirmada')
            data.pop('unit')
            data.pop('link',None)
            data['persist'] = False
            self.save(data)
        if data['persist']:
            data['persist'] = False
            self.save(data)
        if not data.get('state') or present(self.stage):
            if data.get('state'):
                need(owned(self.stage, True)==data['state'], 'estado_divergente')
            move_new(self.work,self.work.with_name('hermes-manager.incomplete-'+data['id']))
            return dict(rollback='incompleto_isolado')
        return dict(rollback='estado_e_ambiente_preservados')

    def execute(self, args, files):
        exists = present(self.work)
        if args.action=='check':
            state = 'gerenciado' if exists else ('externo' if present(self.state) else 'novo')
            if exists and (not present(self.state) or not present(self.receipt)):
                state = 'incompleto_ou_externo'
            checks = self.preflight() if state=='novo' else {}
            ready = bool(checks) and all(v=='ok' or (k=='systemd' and v not in ('unidade_existente','caminho_inseguro'))
                                         for k,v in checks.items())
            return dict(installation=state, checks=checks, integrity=True, manual_ready=ready,
                        persistent_ready=ready and checks['systemd']=='ok')
        if not exists:
            need(args.action=='apply' and not present(self.state), 'estado_externo_ou_ausente')
            data = self.install(args, files)
        else:
            data = self.load()
        if args.action=='rollback':
            return self.rollback(data)
        self.validate(data, files)
        if args.action=='serve':
            need(not data['persist'] and not data.get('unit'), 'servico_configurado')
            os.execve(self.python,self.manager(self.state,'serve'),env())
        if args.action=='status':
            return self.status(data)
        need((args.provider,args.titles,args.persist)==(data['provider'],data['titles'],data['persist']), 'opcoes_divergentes')
        if not args.persist:
            result = self.status(data)
            return dict(result, next='status' if result['tls'] else 'serve')
        fresh = not data.get('unit')
        try:
            return self.start(data)
        except Exception:
            if fresh and data.get('unit'):
                try:
                    self.rollback(data)
                except Exception:
                    raise Stop('servico_incerto_revisar') from None
                raise Stop('ativacao_falhou_servico_retirado') from None
            raise

    def start(self, data):
        if not data.get('unit'):
            self.enable(data)
        else:
            self.check_unit(data)
            info = self.inspect()
            need(present(self.link) and info['UnitFileState']=='enabled','nao_habilitada')
            if info['ActiveState'] in ('inactive','failed'):
                control('start', UNIT)
        for _ in range(10):
            status = self.status(data)
            if status['tls'] and status['service'] and status['enabled']:
                return status
            time.sleep(.5)
        raise Stop('servico_nao_confirmado')


class Parser(argparse.ArgumentParser):
    def error(self, message):
        raise Stop('argumentos_invalidos')


def main(argv=None):
    parser = Parser(description='Kit assistido do Hermes Manager. Sem sudo.',allow_abbrev=False)
    actions = parser.add_subparsers(dest='action', required=True)
    for name in ('check','status','apply','serve','rollback'):
        cmd = actions.add_parser(name,allow_abbrev=False)
        if name in ('apply','serve','rollback'):
            cmd.add_argument('--approve',action='store_true',required=True,help='somente com autorização do proprietário')
        if name=='apply':
            cmd.add_argument('--provider',choices=MODES, required=True)
            cmd.add_argument('--titles',action='store_true',help='incluir títulos privados com autorização')
            cmd.add_argument('--persist',action='store_true',help='autorizar serviço de usuário no login')
    args = parser.parse_args(argv)
    need(sys.platform=='linux' and os.getuid()==os.geteuid()!=0,'linux_sem_sudo')
    files = manifest()
    kit = Kit()
    # Serializa também a primeira criação; o descritor fecha no exec de serve.
    fd = os.open(Path.home(),os.O_DIRECTORY|os.O_RDONLY|os.O_NOFOLLOW)
    try:
        try:
            fcntl.flock(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            raise Stop('ocupado') from None
        return kit.execute(args, files)
    finally:
        os.close(fd)


def cli(argv=None):
    try:
        result = dict(ok=True, **main(argv))
    except Stop as e:
        result = dict(ok=False, error=str(e))
    except Exception:
        result = dict(ok=False, error='falha_local')
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result['ok'] else 1


if __name__=='__main__':
    os.umask(0o077)
    sys.exit(cli())
