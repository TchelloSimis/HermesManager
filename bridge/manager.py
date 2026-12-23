"""Local, single-owner setup. Use python3 -IB bridge/manager.py --help."""
import argparse
import contextlib
import fcntl
import http.client
import ipaddress
import json
import os
from pathlib import Path
import shutil
import socket
import sqlite3
import stat
import subprocess
import sys
import threading
import time

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import bridge as b
import devices
import telemetry as t

PORT = 38443
DEFAULT = Path.home() / '.local/state/hermes-manager'
MODES = ('codex', 'anthropic', 'none')


class Stop(Exception):
    pass


def need(ok, reason):
    if not ok:
        raise Stop(reason)


def absolute(value):
    p = Path(value).expanduser().absolute()
    need(p.resolve() == p and not p.is_symlink(), 'Use um caminho direto, sem links simbólicos ou ..')
    return p


def address(value):
    try:
        ip = ipaddress.IPv4Address(value)
    except ValueError:
        raise Stop('Informe o IPv4 da rede privada Tailscale.') from None
    need(ip in ipaddress.ip_network('100.64.0.0/10'), 'Use o endereço privado do Tailscale, não a interface pública.')
    return str(ip)


def local_ip():
    need(shutil.which('tailscale'), 'Tailscale ausente. Conecte-o ou informe --host com o IPv4 local do Tailscale.')
    return address(subprocess.check_output(['tailscale', 'ip', '-4'], timeout=8, stderr=subprocess.DEVNULL, text=True).strip())


def check_host(host):
    with socket.socket() as s:
        try:
            s.bind((address(host), PORT))
        except OSError as exc:
            raise Stop('IPv4 não disponível neste computador ou porta 38443 ocupada. Confira a rede e a ponte existente.') from exc


def source(home):
    path = home / 'state.db'
    need(path.is_file() and not path.is_symlink() and path.stat().st_uid == os.getuid(), 'state.db não encontrado ou não pertence ao usuário. Confira --hermes-home.')
    with t.reader(path) as db:
        sessions = t.columns(db, 'sessions')
        messages = t.columns(db, 'messages')
        usage = t.columns(db, 'session_model_usage')
        need({'id', 'source', 'started_at'} <= sessions and {'session_id','timestamp','role'} <= messages,
             'O esquema do Hermes não é compatível. Confira a versão e o perfil principal.')
        need(set(t.FIELDS) & (sessions | usage), 'Faltam contadores de uso do Hermes.')
        need(not usage or ('session_id' in usage and set(t.FIELDS) & usage), 'Tabela de contadores incompatível.')
        if 'profile_name' in sessions:
            need(not db.execute("select 1 from sessions where profile_name is not 'default' limit 1").fetchone(),
                 'Selecione uma base exclusiva do perfil principal (default).')
        need(db.execute('pragma quick_check(sessions)').fetchall() == [('ok',)], 'Integridade da tabela sessions não confirmada.')


def prepare(state, home, host, provider, titles):
    need(provider in MODES and type(titles) is bool, 'Opção inválida.')
    need(not state.exists() and not state.is_symlink(), 'Pasta de estado já existe. Para retomar use serve; não recrie o convite.')
    need(not state.is_relative_to(HERE.parent) and not state.is_relative_to(home), 'Guarde o estado fora do código e do diretório do agente.')
    need(shutil.which('openssl'), 'Instale o OpenSSL antes de configurar a ponte.')
    source(home)
    check_host(host)
    state.mkdir(parents=True, mode=0o700, exist_ok=False)
    b.private(state, True)
    b.configure(state, home, provider, titles)
    b.init()
    b.pair(host, PORT)
    for name in ('key.pem','cert.pem','pace.db','pair.json','token'):
        b.private(state/name)
    data = dict(schema=1, host=host, provider=provider, titles=titles, home=str(home))
    with (state/'manager.json').open('x') as f:
        json.dump(data,f,allow_nan=False)
        f.flush(); os.fsync(f.fileno())
    print('Convite privado:', state/'pair.json')
    print('Inicie serve antes de abrir o convite. Nunca copie a pasta inteira.')


def open_config(state, *, check_source=True):
    b.private(state, True)
    for name in ('manager.json','key.pem','cert.pem','pace.db'):
        b.private(state/name)
    cfg = json.loads((state/'manager.json').read_text())
    need(set(cfg)=={'schema','host','provider','titles','home'} and cfg['schema']==1 and
         cfg['provider'] in MODES and type(cfg['titles']) is bool and Path(cfg['home']).is_absolute(), 'Configuração inválida.')
    host = address(cfg['host'])
    home = absolute(cfg['home'])
    if check_source:
        source(home)
    b.configure(state,home,cfg['provider'],cfg['titles'])
    return host,cfg['provider'],cfg['titles']


def info():
    with contextlib.closing(b.database()) as db:
        db.execute('pragma query_only=on'); db.execute('begin')
        paired = db.execute('select count(*) from phone').fetchone()[0]
        need(paired in (0,1),'Número inválido de vínculos.')
        return paired, t.epoch(db), db.execute('select max(t) from samples').fetchone()[0], db.execute('select min(t),min(ok) from coverage').fetchone()


def current_short(mode, now):
    if mode == 'none':
        return None
    with contextlib.closing(b.database()) as db:
        db.execute('pragma query_only=on')
        db.execute('begin')
        if not db.execute("select 1 from sqlite_master where type='table' and name='five_hour'").fetchone():
            return None  # Older installation, before the first collection with this version.
        row = db.execute('select t,r from five_hour order by t desc limit 1').fetchone()
        if row and row[0] <= now < row[1] <= row[0]+t.FIVE_HOURS:
            return row[0]
        return None


def clean_invite(state):
    # Only after a committed pairing. The persisted public key is authoritative.
    if info()[0]:
        for name in ('token','pair.json'):
            p=state/name
            if p.exists():
                b.private(p); p.unlink()


def doctor(state):
    _,mode,titles=open_config(state)
    paired,cut,last,(at,ok)=info()
    print('Fonte compatível • plano:',mode,'• títulos:', 'sim' if titles else 'não')
    print('Vínculo:', 'confirmado' if paired else 'pendente', '• primeira sincronização:', 'sim' if cut else 'pendente')
    def age(ts): return str(int(time.time())-ts)+' s atrás' if ts else 'nenhuma'
    print('Coleta:',age(at),'• semana:',age(last) if mode!='none' else 'desligada',
          '• 5 h:',age(current_short(mode,time.time())) if mode!='none' else 'desligada')
    need(ok!=0,'Coleta parcial. Confira se o perfil continua acessível.')
    if not paired:
        for name in ('token','pair.json'): b.private(state/name)
    if at: need(-90 <= time.time()-at <= 900,'Última coleta vencida. Confira se serve está em execução.')


def probe(state, host):
    """TLS local fixado no certificado instalado; não usa convite nem autenticação."""
    import ssl
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    pem = (state/'cert.pem').read_text()
    ctx.load_verify_locations(cadata=pem)
    with socket.create_connection((host, PORT), timeout=2, source_address=(host, 0)) as raw, ctx.wrap_socket(raw, server_hostname=host) as sock:
        if sock.getpeercert(binary_form=True) != ssl.PEM_cert_to_DER_cert(pem):
            return False
        sock.sendall(b'POST /pace HTTP/1.1\r\nHost: local\r\nConnection: close\r\nContent-Length: 2\r\n\r\n{}')
        with http.client.HTTPResponse(sock) as reply:
            reply.begin()
            return reply.status == 403 and reply.read(3) == b'{}'


def report(state):
    host, mode, titles = open_config(state)
    paired, cut, last, (at, ok) = info()
    if not paired:
        for name in ('token','pair.json'):
            b.private(state/name)
    now = time.time()
    if not cut:
        collection = 'aguardando_sincronizacao' if paired else 'aguardando_vinculo'
    elif ok == 0:
        collection = 'parcial'
    elif not at:
        collection = 'pendente' if -90 <= now-cut <= 900 else 'atrasada'
    else:
        collection = 'atual' if ok == 1 and -90 <= now-at <= 900 else 'atrasada'
    try:
        online = probe(state, host)
    except (OSError, ValueError, EOFError, http.client.HTTPException):
        online = False
    return dict(provider=mode, titles=titles, paired=bool(paired), synced=bool(cut),
                collection=collection, plan_sample=bool(last), tls=online,
                five_hour_sample=current_short(mode,now) is not None)


def serve(state,restart):
    host,mode,_=open_config(state)
    if restart:
        need(shutil.which('systemctl'),'Controle remoto requer systemd de usuário.')
        out=subprocess.check_output(['systemctl','--user','show',b.UNIT,'-p','CanReload','--value'],timeout=6,stderr=subprocess.DEVNULL,text=True)
        need(out.strip()=='yes','O serviço do Gateway não oferece reload. Inicie sem --allow-restart.')
    b.ENABLE=restart
    b.init()
    if not info()[0]:
        for name in ('token','pair.json'):b.private(state/name)
    with b.serve(host,PORT) as server:
        stop=threading.Event()
        def collect():
            last=0; pending=False
            while not stop.is_set():
                try:
                    paired,cut,_,_=info()
                    if paired: clean_invite(state)
                    if cut and paired and time.monotonic()>=last:
                        b.collect(b.sources())
                        _,_,_,(_,ok)=info()
                        if not ok:raise Stop('partial')
                        last=time.monotonic()+300
                        pending=False
                except Exception as e:
                    if not pending:print('Coleta indisponível:',type(e).__name__,file=sys.stderr,flush=True)
                    pending=True; last=time.monotonic()+30
                stop.wait(2 if not last else max(2,min(30,last-time.monotonic())))
        worker=threading.Thread(target=collect,name='collect')
        worker.start()
        print('Ponte pronta •',mode,'•', 'controle autorizado' if restart else 'somente leitura','• Ctrl+C para encerrar',flush=True)
        try:server.serve_forever()
        except KeyboardInterrupt:pass
        finally:stop.set();worker.join()


def main(argv=None):
    p=argparse.ArgumentParser(description='Ponte privada do Hermes Manager. Execute como usuário comum.')
    p.add_argument('--state',type=absolute,default=DEFAULT,help='diretório privado da ponte')
    cmd=p.add_subparsers(dest='action',required=True)
    s=cmd.add_parser('setup',help='Criar um único convite para instalação nova')
    s.add_argument('--provider',choices=MODES,required=True)
    s.add_argument('--titles',action='store_true',help='Incluir títulos salvos e nomes de rotinas')
    s.add_argument('--host',type=address,help='IPv4 desta máquina no Tailscale')
    s.add_argument('--hermes-home',type=absolute,default=Path(os.getenv('HERMES_HOME') or Path.home()/'.hermes'))
    cmd.add_parser('doctor',help='Diagnóstico local sem credenciais nem nomes de sessões')
    cmd.add_parser('report',help='Estado agregado e verificação TLS em JSON')
    s=cmd.add_parser('serve',help='Servir o vínculo existente em primeiro plano')
    s.add_argument('--allow-restart',action='store_true',help='Permitir reload do Gateway pelo proprietário autenticado')
    devices.commands(cmd)
    args=p.parse_args(argv)
    need(os.geteuid()!=0,'Não use sudo.')
    state=absolute(args.state)
    if args.action=='setup':
        prepare(state,absolute(args.hermes_home),args.host or local_ip(),args.provider,args.titles)
    elif args.action in ('invite','revoke','devices'):
        host,_,_=open_config(state, check_source=False)
        print(json.dumps(devices.manage(b,args,host)))
    elif args.action=='doctor':doctor(state)
    elif args.action=='report':print(json.dumps(report(state)))
    else:
        b.private(state,True)
        with (state/'manager.json').open('rb') as guard:
            fcntl.flock(guard,fcntl.LOCK_EX|fcntl.LOCK_NB)
            serve(state,args.allow_restart)


if __name__=='__main__':
    os.umask(0o077)
    try:main()
    except Stop as e:sys.exit(str(e))
    except (OSError,ValueError,TypeError,sqlite3.Error,subprocess.SubprocessError,KeyError) as e:
        sys.exit('Não foi possível concluir ('+type(e).__name__+'). Confira permissões, estado e pré-requisitos.')
