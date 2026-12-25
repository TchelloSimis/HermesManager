"""Local Hermes Pace bridge. Configure once before starting workers."""
import base64, hashlib, fcntl, gzip, http.server, ipaddress, json, os, re
import secrets, sqlite3, ssl, stat, subprocess, threading, time
from contextlib import closing
from pathlib import Path
import telemetry
import estimates
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import ec

ROOT=HERMES_HOME=PROVIDER=None
TITLES=ENABLE=False
UNIT='hermes-gateway.service'
lock=threading.RLock()


def configure(state: Path, hermes_home: Path, provider: str, titles: bool=False):
    global ROOT,HERMES_HOME,PROVIDER,TITLES,ENABLE,snapshots
    if provider not in ('codex','anthropic','none') or type(titles) is not bool:
        raise ValueError('configuração inválida')
    if any(not p.is_absolute() or p.resolve()!=p for p in (state,hermes_home)) or state==hermes_home:
        raise ValueError('use diretórios absolutos distintos, sem links')
    with snapshots.lock:
        if snapshots.conn is not None:snapshots.conn.close()
        snapshots=Snapshots()
        ROOT,HERMES_HOME,PROVIDER,TITLES,ENABLE=state,hermes_home,provider,titles,False


def sources():
    return {'default':HERMES_HOME/'state.db'}


def binding():
    return {'provider':PROVIDER,'home_hash':hashlib.sha256(os.fsencode(HERMES_HOME)).hexdigest(),
            'titles':int(TITLES),'format':'pace-public-v2'}


def check_binding(c):
    if dict(c.execute("select k,v from pace_meta where k in ('provider','home_hash','titles','format')"))!=binding():
        raise ValueError('estado incompatível; use uma nova instalação')


def private(path,directory=False):
    s=path.lstat()
    safe=stat.S_ISDIR(s.st_mode) if directory else stat.S_ISREG(s.st_mode) and s.st_nlink==1
    if not safe or s.st_uid!=os.geteuid() or s.st_mode&0o077:
        raise PermissionError('estado inseguro')


def database(*,bootstrap=False):
    private(ROOT,True)
    path=ROOT/'pace.db'
    private(path)
    c=sqlite3.connect(path.as_uri()+'?mode=rw',uri=True,timeout=10)
    try:
        c.execute('pragma trusted_schema=off')
        if not bootstrap:check_binding(c)
        return c
    except Exception:
        c.close()
        raise


def init():
    if ROOT is None:raise ValueError('configure primeiro')
    ROOT.mkdir(mode=0o700,parents=True,exist_ok=True)
    private(ROOT,True)
    path=ROOT/'pace.db'
    for suffix in ('-wal','-shm','-journal'):
        side=ROOT/('pace.db'+suffix)
        if side.exists() or side.is_symlink():
            private(side)
    try:
        os.close(os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY|os.O_NOFOLLOW,0o600))
    except FileExistsError:
        private(path)
    with closing(database(bootstrap=True)) as c,c:
        tables={r[0] for r in c.execute("select name from sqlite_master where type='table'")}
        if tables:
            if 'pace_meta' not in tables:raise ValueError('banco legado')
            check_binding(c)
            expected={'samples':'t u r','jobs':'id old status stamp','phone':'pk',
                      'history':'t agent id kind n','last':'agent id n'}
            for table,fields in expected.items():
                if table not in tables or [r[1] for r in c.execute('pragma table_info('+table+')')]!=fields.split():
                    raise ValueError('banco inesperado')
        if c.execute("select 1 from sqlite_master where type in ('trigger','view')").fetchone():
            raise ValueError('esquema inesperado')
        c.executescript("""
            create table if not exists samples(t integer primary key,u real,r integer);
            create table if not exists history(t integer,agent text,id text,kind text,n integer);
            create table if not exists last(agent text,id text,n integer,primary key(agent,id));
            create table if not exists jobs(id text primary key,old text,status text,stamp integer);
            create table if not exists phone(pk text);
        """)
        telemetry.schema(c)
        if PROVIDER=='anthropic':estimates.schema(c)
        c.executemany('insert or ignore into pace_meta values(?,?)',binding().items())
        check_binding(c)
        # Neither reading nor generating invitations is necessary to collect.
        c.execute("insert or ignore into pace_meta values('salt',?)",(secrets.token_bytes(32),))


def estimate(c,epoch,stamp):
    if PROVIDER=='anthropic':
        meta=estimates.update(c,epoch,stamp)
    else:
        c.execute('update ledger set pp=null where pp is not null')
        meta=dict(provider=PROVIDER,attempts=0,observed=0,estimate=None,estimated_at=0,
                  status='Só atividade' if PROVIDER=='none' else 'Sem estimativa por atividade')
    c.execute("insert or replace into pace_meta values('pace2',?)",(json.dumps(meta,allow_nan=False),))


def activate(c,stamp):
    """Caller owns commit. Serialize against collection even across processes."""
    if not c.in_transaction:c.execute('begin immediate')
    epoch=telemetry.epoch(c)
    if epoch:return epoch
    if type(stamp) is not int or stamp<=0:raise ValueError('marco inválido')

    tables={r[0] for r in c.execute("select name from sqlite_master where type='table'")}
    for table in ('samples five_hour history last archive counters coverage details archive_cursor archive_ready ledger '
                  'family labels checkpoint reconciliation claude_rows claude_gaps').split():
        if table in tables:c.execute('delete from '+table)
    c.execute("delete from sqlite_sequence where name='details'")
    c.execute("delete from pace_meta where k in ('last_good','loading','pace2')")
    c.executemany('insert into pace_meta values(?,?)',[('epoch',stamp),('last_good',stamp)])
    estimate(c,stamp,stamp)
    return stamp


def collect(profiles):
    if profiles!=sources():raise ValueError('perfil incorreto')
    profiles=sources()
    private(ROOT,True)
    gate=os.open(ROOT,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW)
    try:
        fcntl.flock(gate,fcntl.LOCK_EX|fcntl.LOCK_NB)
        with closing(database()) as c,c:
            salt=c.execute("select v from pace_meta where k='salt'").fetchone()[0]
            # In rollback-journal mode a dirty-page spill would take EXCLUSIVE
            # mid-scan. Leave the persistent journal mode and cut untouched.
            c.execute('pragma cache_spill=off')
            c.execute('begin immediate')
            stamp=int(time.time())
            epoch=telemetry.epoch(c)
            if epoch:
                previous=c.execute("select v from pace_meta where k='last_good'").fetchone()
                if stamp<max(epoch,previous[0] if previous else 0):raise ValueError('relógio regressivo')
                telemetry.prune(c,epoch,stamp)
            else:return 'Aguardando primeira sincronização v2'
            telemetry.capture(c,profiles,salt,stamp,names=TITLES)
            telemetry.archive_v2(c,profiles,salt,stamp,epoch)
            telemetry.prune(c,epoch,stamp)
            estimate(c,epoch,stamp)
            c.execute("delete from pace_meta where k='loading'")
            return telemetry.summary(c)
    finally:
        os.close(gate)


def state():
 r=subprocess.run(['systemctl','--user','show',UNIT,'-p','ActiveState','-p','InvocationID','-p','ActiveEnterTimestampMonotonic'],capture_output=True,text=True,timeout=5,check=True);x=dict(a.split('=',1) for a in r.stdout.splitlines());return x['ActiveState'],x['InvocationID'],int(x.get('ActiveEnterTimestampMonotonic',0))
def dispatch():subprocess.run(['systemctl','--user','reload',UNIT],timeout=15,check=True,capture_output=True)
def busy(c,now):
    return bool(c.execute("select 1 from jobs where status='waiting' or (status='replaced' and stamp>?) limit 1",(now-120,)).fetchone())


def restart(job,*,stamp=None):
    with lock,closing(database()) as c,c:
        c.execute('begin immediate')
        if c.execute('select 1 from jobs where id=?',(job,)).fetchone():return
        now=int(time.time());old=''
        if ENABLE and not busy(c,now):
            try:
                active,invocation=state()[:2]
                if active=='active' and invocation:old=invocation
            except (OSError,subprocess.SubprocessError,ValueError,KeyError):pass
        # Writer waits and the service probe may consume the signature window.
        if stamp is not None and abs(time.time()-stamp)>90:old=''
        # Record a durable negative receipt ONLY before the dispatch boundary.
        c.execute('insert into jobs values(?,?,?,?)',(job,old,'waiting' if old else 'rejected',now))
        c.commit()
        if old:dispatch()  # even a timeout leaves waiting; never retry this job


JOB_ID=re.compile(r'[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}')


def status(job,*,verified=False):
    try:active,current,*started=state()
    except (OSError,subprocess.SubprocessError,ValueError,KeyError):active,current,started='unknown','',[]
    with closing(database()) as c,c:
        if (verified and active=='active' and current and
                c.execute("select 1 from jobs where id=? and status='waiting' and old<>'' and old<>?",(job,current)).fetchone()):
            c.execute("update jobs set status='replaced' where id=? and status='waiting' and old<>'' and old<>?",(job,current))
        row=c.execute('select status from jobs where id=?',(job,)).fetchone()
        uptime=max(0,int(time.monotonic()-started[0]/1e6)) if active=='active' and started and started[0]>0 else -1
        now=int(time.time())
        return dict(service=active,job=row[0] if row else 'unknown',checked=now,uptime=uptime,busy=busy(c,now))


def public_key(text):
    pk=serialization.load_der_public_key(base64.b64decode(text,validate=True))
    if not isinstance(pk,ec.EllipticCurvePublicKey) or not isinstance(pk.curve,ec.SECP256R1):
        raise PermissionError
    return pk


def verify(c,req):
    op,job,key=req['op'],req.get('job',''),req['key']
    stamp,cursor=req['stamp'],req.get('cursor',0)
    if (type(stamp) is not int or type(cursor) is not int or not isinstance(job,str)
            or abs(time.time()-stamp)>90):raise PermissionError
    owner=c.execute('select pk from phone').fetchall()
    if len(owner)!=1:raise PermissionError
    admin=key==owner[0][0]
    if not admin:
        if op not in ('sync','status'):raise PermissionError
        row=c.execute("select v from pace_meta where k='read_key'").fetchone()
        if not row or json.loads(row[0])[:2]!=[owner[0][0],key]:raise PermissionError
    msg=f'{op}:{stamp}:{job}:{cursor}'.encode()
    public_key(key).verify(base64.b64decode(req['sig'],validate=True),msg,ec.ECDSA(hashes.SHA256()))
    return admin


def authorize(c,req):
    # The only transition is absent -> bound. A fresh signature can confirm
    # the same binding after lost ACK, never rotate it or reopen the slot.
    nonce,key=req['job'].split(':')
    if not re.fullmatch('[0-9a-f]{32}',nonce) or req['cursor']!=0:raise PermissionError
    pk=public_key(key)
    canonical=pk.public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)
    if (base64.b64encode(canonical).decode()!=key or
            pk.public_numbers()==public_key(req['key']).public_numbers()):raise PermissionError
    binding=[req['key'],key,req['stamp'],[nonce]]
    row=c.execute("select v from pace_meta where k='read_key'").fetchone()
    if row:
        prior=json.loads(row[0])
        if prior[:2]!=binding[:2] or prior[2]>req['stamp']:raise PermissionError
        if prior[2]==req['stamp']:
            if nonce in prior[3] or len(prior[3])>=32:raise PermissionError
            binding[3].extend(prior[3])
    c.execute("insert or replace into pace_meta values('read_key',?)",(json.dumps(binding),))
    return dict(authorized=True,nonce=nonce)


START=re.compile(r'v2-start(?:-([1-9][0-9]{0,17})-([1-9][0-9]{0,17})-([a-f0-9]{32}))?')
PART=re.compile(r'ledger-([a-f0-9]{32})-([1-9][0-9]{0,17})')


BRIDGE_VERSION='1.4.1'
PAGE_BYTES=10000000


def freeze(c,meta,rows):
    # Same public projections as telemetry.image, but do not write the
    # transfer into the collector DB. Retain only immutable wire bytes.
    queries=telemetry.v2_queries(include_rowid=True)
    sizes=[c.execute('select count(*) from ('+q+')').fetchone()[0] for q in queries.values()]
    total=sum(sizes)
    image=secrets.token_hex(16)
    pace2=json.loads(c.execute("select v from pace_meta where k='pace2'").fetchone()[0])
    info=dict(meta,image=image,total=total,sizes=sizes,coverage_summary=telemetry.summary(c),pace2=pace2)
    short=telemetry.five_extension(c,pace2.get('provider'),meta['epoch'],meta['collected'])
    provider=pace2.get('provider')
    progress=[]; status=[]
    weekly=estimates.shares(c,provider,meta['epoch'],meta['collected'],False,
                            progress=progress,status=status) if provider=='codex' and sizes[0] else {}
    recent=estimates.shares(c,provider,meta['epoch'],meta['collected'],True,progress=progress,status=status) if short else {}
    # Use the same ordered stream, even for same-time rows. Strip the
    # local database key before serializing the public 17-column rows.
    streams=[(key,c.execute(sql)) for key,sql in queries.items()]
    pages={}; size=0
    def emit(pos,end,body):
        nonlocal size
        ledger=[]; points=[]
        for row in body['ledger']:
            key=row[-1]
            eligible=row[6]=='assinatura'
            value=weekly.get(key) if provider=='codex' else row[16]
            ledger.append((*row[:16],value if eligible else None,*row[17:-1]))
            points.append(recent.get(key) if eligible else None)
        page=dict(info,offset=pos,more=end<total,next=f'ledger-{image}-{end}' if end<total else '',
                  **telemetry.v2_body(dict(body,ledger=ledger)))
        if recent:page['short_pp']=points
        if pos==0:
            page.update(short)
            if progress:page['calibration']=progress
            if status:page['attribution_v2']=status
        encoded=json.dumps(page,separators=(',',':'),allow_nan=False,ensure_ascii=False).encode()
        if len(encoded)>PAGE_BYTES:
            if end-pos<=1:raise ValueError('página grande')
            mid=(pos+end)//2;remaining=mid-pos;left={};right={}
            for key,values in body.items():
                left[key],right[key]=values[:remaining],values[remaining:]
                remaining-=len(left[key])
            emit(pos,mid,left);emit(mid,end,right)
            return
        pages[pos]=gzip.compress(encoded,compresslevel=4,mtime=0)
        size+=len(pages[pos])
        if size>64*1024*1024:raise ValueError('imagem grande')
    for pos in range(0,max(1,total),rows):
        body={};room=rows
        for key,stream in streams:
            body[key]=telemetry.projected(key,stream.fetchmany(room)) if room else []
            room-=len(body[key])
        end=pos+rows-room
        if end!=min(total,pos+rows):raise ValueError('imagem incompleta')
        emit(pos,end,body)
    return image,pages


class Snapshots:
    def __init__(self):
        self.lock=threading.Lock()
        self.conn=None
        self.images={}

    def reader(self):
        private(ROOT,True);path=ROOT/'pace.db';private(path)
        st=path.stat();identity=(path,st.st_dev,st.st_ino)
        if self.conn is None or self.identity!=identity:
            if self.conn is not None:self.conn.close()
            self.conn=sqlite3.connect(path.as_uri()+'?mode=ro',uri=True,timeout=3,check_same_thread=False)
            self.identity=identity;self.version=None;self.images.clear()
        return self.conn

    def expire(self,now,tick,epoch=None):
        for token,(info,created,_) in list(self.images.items()):
            if ((epoch is not None and info['epoch']!=epoch) or not 0<=tick-created<=telemetry.TTL or
                not -90<=now-info['frozen']<=telemetry.TTL or not -90<=now-info['collected']<=900):
                del self.images[token]

    def get(self,c,job,epoch,admin):
        # data_version is only comparable on THIS connection. Sample inside
        # the same read transaction as authority, readiness and every row.
        # Reopens, same-second corrections and unrelated commits err toward
        # a full transfer, never a false cache hit.
        version=c.execute('pragma data_version').fetchone()[0]
        if version!=self.version:
            self.generation=secrets.token_hex(16);self.version=version
        now=int(time.time());tick=time.monotonic()
        self.expire(now,tick,epoch)
        part=PART.fullmatch(job)
        if part:
            entry=self.images.get(part[1])
            if entry:return entry[2].get(int(part[2]),{'expired':True})
            return {'expired':True}
        start=START.fullmatch(job)
        if not start:raise PermissionError
        ready=telemetry.ready(c)
        initial=(0<=now-epoch<=900 and not c.execute('select 1 from coverage').fetchone()
                 and not c.execute('select 1 from archive_ready').fetchone()
                 and not c.execute("select 1 from pace_meta where k='loading'").fetchone())
        if not ready and not initial:
            failed=c.execute('select count(*) from coverage where ok=0').fetchone()[0]
            return dict(pending=True,failed=max(1,failed),more=False)
        at=c.execute("select v from pace_meta where k='last_good'").fetchone()[0]
        if type(at) is not int or at<epoch or not -90<=now-at<=900:raise ValueError('coleta inválida')
        meta=dict(protocol=2,epoch=epoch,collected=at,generation=self.generation,failed=0,frozen=now)
        if ready and start.groups()==(str(epoch),str(at),self.generation):
            return dict(meta,unchanged=True,more=False,next='')
        # Fewer signed round trips on the new client; preserve legacy page size.
        rows=telemetry.PAGE if admin else READ_ROWS
        for info,_,pages in self.images.values():
            if info['generation']==self.generation and info['rows']==rows and now-info['frozen']<telemetry.TTL//2:
                return pages[0]
        token,pages=freeze(c,meta,rows)
        if time.monotonic()-tick>telemetry.TTL or not -90<=time.time()-at<=900:return {'expired':True}
        if len(self.images)>=2:self.images.pop(next(iter(self.images)))
        self.images[token]=(dict(meta,rows=rows),tick,pages)
        return pages[0]


READ_ROWS=8192
snapshots=Snapshots()


def sync(req):
    job=req.get('job','');cursor=req.get('cursor',0)
    with snapshots.lock:
        c=snapshots.reader()
        with c:
            c.execute('begin')
            check_binding(c)
            admin=verify(c,req)
            cut=telemetry.epoch(c)
            if cut:return snapshots.get(c,job,cut,admin)
            if not admin:
                if job=='v2-start':return dict(start_required=True)
                raise PermissionError
        # Only the owner can establish the first v2 cut.
        if job!='v2-start':raise PermissionError
        with closing(database()) as writer,writer:
            writer.execute('begin immediate')
            if not verify(writer,req):raise PermissionError
            activate(writer,int(time.time()))
        with c:
            c.execute('begin');verify(c,req)
            return snapshots.get(c,job,telemetry.epoch(c),True)


def api(req,*,compressed=False):
    op=req['op'];job=req.get('job','');key=req.get('key','')
    if op=='sync':
        page=sync(req)
        if isinstance(page,bytes) and not compressed:return json.loads(gzip.decompress(page))
        return page
    with lock,closing(database()) as c,c:
        if op=='pair':
            c.execute('begin immediate')
            owners=c.execute('select pk from phone').fetchall()
            if not owners:
                private(ROOT/'token')
                token=(ROOT/'token').read_text()
                if not token or not secrets.compare_digest(req.get('token',''),token):raise PermissionError
                public_key(key);c.execute('insert into phone values(?)',(key,))
            elif owners!=[(key,)]:raise PermissionError
            return {'paired':True}
        if op not in ('authorize-read','status','restart'):raise PermissionError
        admin=verify(c,req)
        valid_job=JOB_ID.fullmatch(job) is not None
        if op=='authorize-read' or (op=='status' and valid_job and admin):
            c.execute('begin immediate')
            if not verify(c,req):raise PermissionError
            if op=='authorize-read':return authorize(c,req)
            # Only the owner can fence an unknown job. Reader status may
            # observe replacement of an existing, durable waiting receipt.
            c.execute("insert into jobs(id,old,status,stamp) values(?,'','rejected',?) on conflict(id) do nothing",(job,int(time.time())))
            c.commit()
        if op=='restart':
            if not admin or not valid_job:raise PermissionError
            restart(job,stamp=req['stamp'])
        result=status(job,verified=valid_job)
        result['bridge_version']=BRIDGE_VERSION
        result['enabled']=ENABLE and result['service']=='active'
    return result


class Handler(http.server.BaseHTTPRequestHandler):
 protocol_version='HTTP/1.1'
 disable_nagle_algorithm=True
 def log_message(self,*a):pass
 def do_POST(self):
  try:
   if self.headers.get('Transfer-Encoding') or len(self.headers.get_all('Content-Length',[]))!=1:raise ValueError
   n=int(self.headers['Content-Length'])
   if not 0<n<8192 or self.path!='/pace':raise ValueError
   res=api(json.loads(self.rfile.read(n)),compressed=True)
   zipped=isinstance(res,bytes) and 'gzip' in [x.strip() for x in self.headers.get('Accept-Encoding','').lower().split(',')]
   if not isinstance(res,bytes):res=json.dumps(res,separators=(',',':'),allow_nan=False).encode()
   elif not zipped:res=gzip.decompress(res)
   self.send_response(200)
   if zipped:self.send_header('Content-Encoding','gzip')
  except Exception:
   self.close_connection=True;res=b'{}';self.send_response(403);self.send_header('Connection','close')
  self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(res)));self.send_header('Cache-Control','no-store');self.end_headers();self.wfile.write(res)
def serve(host,port):
 ip=ipaddress.ip_address(host)
 if not(ip.is_loopback or ip in ipaddress.ip_network('100.64.0.0/10')):raise ValueError('Use Tailscale IPv4')
 private(ROOT,True);private(ROOT/'key.pem')
 class Server(http.server.ThreadingHTTPServer):
  def service_actions(self):
   # Retire stale payloads even with no more requests from the handset.
   if snapshots.lock.acquire(False):
    try:snapshots.expire(int(time.time()),time.monotonic())
    finally:snapshots.lock.release()
  def get_request(self):
   client,addr=super().get_request();client.settimeout(8);return client,addr
  def finish_request(self,s,addr):
   with ctx.wrap_socket(s,server_side=True) as tls:super().finish_request(tls,addr)
 ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);ctx.minimum_version=ssl.TLSVersion.TLSv1_3;ctx.load_cert_chain(ROOT/'cert.pem',ROOT/'key.pem');return Server((host,port),Handler)
def pair(host,port):
 ip=ipaddress.ip_address(host)
 if not(ip.is_loopback or ip in ipaddress.ip_network('100.64.0.0/10')):raise ValueError('Use Tailscale IPv4')
 private(ROOT,True)
 if any((ROOT/f).exists() or (ROOT/f).is_symlink() for f in ('key.pem','cert.pem','token','pair.json')):
  raise FileExistsError('Already initialized')
 subprocess.run(['openssl','req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:P-256','-nodes','-days','730','-subj','/CN=HermesPace','-addext','subjectAltName=IP:'+host,'-keyout',ROOT/'key.pem','-out',ROOT/'cert.pem'],check=True)
 (ROOT/'cert.pem').chmod(0o600)
 private(ROOT/'key.pem')
 token=secrets.token_urlsafe(32)
 for name,data in [('token',token),('pair.json',json.dumps(dict(url=f'https://{host}:{port}/pace',cert=(ROOT/'cert.pem').read_text(),token=token)))]:
  with os.fdopen(os.open(ROOT/name,os.O_CREAT|os.O_EXCL|os.O_WRONLY|os.O_NOFOLLOW,0o600),'w') as f:
   f.write(data)
if __name__=='__main__':
    raise SystemExit('Use manager.py')
