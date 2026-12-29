"""Private Hermes Pace bridge. No daemon changes. Only reload of the fixed unit."""
import base64, datetime as dt, fcntl, gzip, http.server, ipaddress, json, os, re
import secrets, sqlite3, ssl, stat, subprocess, sys, threading, time
from contextlib import closing
from pathlib import Path
import telemetry
import pace_switch

if __name__!='__main__' or sys.argv[1:]!=['collect']:
    from cryptography.hazmat.primitives import hashes,serialization
    from cryptography.hazmat.primitives.asymmetric import ec

HOME=Path.home()
ROOT=HOME/'.local/state/hermes-pace'
LOG=HOME/'Desktop/Codex Auto Reset.log'
BRIDGE_VERSION='1.5.12'
UNIT='hermes-gateway.service'
lock=threading.RLock()


def sources():
    root=HOME/'.hermes'
    # Fixed installation policy, not automatic discovery of arbitrary profiles.
    return {'default':root/'state.db'}


def private(path,directory=False):
    s=path.lstat()
    safe=stat.S_ISDIR(s.st_mode) if directory else stat.S_ISREG(s.st_mode) and s.st_nlink==1
    if not safe or s.st_uid!=os.geteuid() or s.st_mode&0o077:
        raise PermissionError('estado inseguro')


def database():
    private(ROOT,True)
    path=ROOT/'pace.db'
    private(path)
    return sqlite3.connect(path.as_uri()+'?mode=rw',uri=True,timeout=10)


def init():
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
    with closing(database()) as c,c:
        tables={r[0] for r in c.execute("select name from sqlite_master where type='table'")}
        if tables:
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
        # Neither reading nor generating invitations is necessary to collect.
        c.execute("insert or ignore into pace_meta values('salt',?)",(secrets.token_bytes(32),))


def fallback(stamp):
    for file in (LOG.with_suffix('.log.1'),LOG):
        if not file.is_file() or file.is_symlink():
            continue
        with file.open(errors='replace') as lines:
            for line in lines:
                if ' CHECK mode=live ' not in line:
                    continue
                try:
                    t=int(dt.datetime.fromisoformat(line.split(' ',1)[0]).timestamp())
                    m=re.search(r' used=([\d.]+)% .*?natural_reset_in=([0-9dhmin< ]+)',line)
                    if not m or not 0<t<=stamp or not 0<=float(m[1])<=100:
                        continue
                    rem=sum(int(n)*{'d':86400,'h':3600,'min':60}[unit] for n,unit in re.findall(r'(\d+)(min|d|h)',m[2]))
                    if 0<rem<=8*86400:
                        yield t,float(m[1]),t+rem
                except (ValueError,OverflowError,OSError):
                    continue


def estimate(c,epoch,stamp):
    c.execute('update ledger set pp=null where pp is not null')
    c.execute('savepoint estimation')
    try:
        import estimates
        meta=estimates.update(c,epoch,stamp)
        if (set(meta)!={'attempts','observed','estimate','estimated_at','status'} or
            any(type(meta[k]) is not int or meta[k]<0 for k in ('attempts','observed','estimated_at')) or
            any(meta[k] and not epoch<meta[k]<=stamp for k in ('observed','estimated_at')) or
            bool(meta['attempts'])!=bool(meta['observed']) or
            (meta['estimate'] is None)!=(meta['estimated_at']==0) or
            not isinstance(meta['status'],str) or len(meta['status'])>128 or
            meta['estimate'] is not None and (type(meta['estimate']) not in (int,float) or not 0<=meta['estimate']<=100) or
            c.execute("select 1 from ledger where pp is not null and (origin is not 'assinatura' or pp not between 0 and 100)").fetchone()):
            raise ValueError('estimativa inválida')
    except Exception as exc:
        c.execute('rollback to estimation')
        print('estimativa indisponível:',type(exc).__name__,file=sys.stderr,flush=True)
        n,at=c.execute('select count(*),max(received) from signal_attempt').fetchone()
        meta=dict(attempts=n,observed=int(at or 0),estimate=None,estimated_at=0,status='indisponível')
    finally:
        c.execute('release estimation')
    c.execute("insert or replace into pace_meta values('pace2',?)",(json.dumps(meta,allow_nan=False),))


def activate(c,stamp):
    """Caller owns commit. Serialize against collection even across processes."""
    if not c.in_transaction:c.execute('begin immediate')
    epoch=telemetry.epoch(c)
    if epoch:return epoch
    if type(stamp) is not int or stamp<=0:raise ValueError('marco inválido')
    import signals_pace
    signals_pace._schema(c)
    tables={r[0] for r in c.execute("select name from sqlite_master where type='table'")}
    for table in ('samples history last archive counters coverage details archive_cursor archive_ready ledger '
                  'family labels checkpoint reconciliation transfer signal_monitor signal_attempt signal_lifecycle '
                  'signal_meta signal_daily').split():
        if table in tables:c.execute('delete from '+table)
    c.execute("delete from sqlite_sequence where name='details'")
    c.execute("delete from pace_meta where k in ('last_good','loading','signal','pace2','transfer_until','codex_routes')")
    c.executemany('insert into pace_meta values(?,?)',[('epoch',stamp),('last_good',stamp)])
    estimate(c,stamp,stamp)
    return stamp


def observe(c,stamp):
    epoch=telemetry.epoch(c)
    floor=max(epoch+1,stamp-90*86400) if epoch else 1
    errors=[]
    for provider in (('signals',) if epoch else ('signals','fallback')):
        c.execute('savepoint readings')
        try:
            if provider=='signals':
                import signals_pace
                rows=signals_pace.readings(LOG,stamp)
            else:
                rows=fallback(stamp)
            c.executemany('insert or ignore into samples values(?,?,?)',
                ((at,u,r) for at,u,r in rows if floor<=at<=stamp and 0<=u<=100 and at<=r<=at+8*86400))
            break
        except Exception:
            c.execute('rollback to readings')
            errors.append('leituras parciais' if provider=='signals' else 'log indisponível')
        finally:
            c.execute('release readings')
    c.execute('savepoint signals')
    try:
        import signals_pace
        health=signals_pace.capture(c,ROOT,stamp)
        if not isinstance(health,str):
            raise ValueError
    except Exception:
        c.execute('rollback to signals')
        health='sinais indisponíveis'
    finally:
        c.execute('release signals')
    c.execute("insert or replace into pace_meta values('signal',?)",(' · '.join(errors+[health]),))


def collect(profiles):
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
            if profiles==sources():
                # Retire only the four removed collectors, not their history.
                # Missing default/unknown IDs still fail the completeness gate.
                c.execute("delete from coverage where agent in ('paulo','clovis','matias','denis')")
            telemetry.capture(c,profiles,salt,stamp,names=True)
            observe(c,stamp)
            # One commit: no legacy archive writer can cross the epoch fence.
            telemetry.archive(c,profiles,salt,stamp)
            if epoch:
                telemetry.prune(c,epoch,stamp)
                estimate(c,epoch,stamp)
            else:
                c.execute('update ledger set pp=null where pp is not null')
            c.execute("delete from pace_meta where k='loading'")
            pace_switch.receipt(c,stamp,telemetry)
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


from devices import authorize, controls, redeem, verify


START=re.compile(r'v2-start(?:-([1-9][0-9]{0,17})-([1-9][0-9]{0,17})-([a-f0-9]{32}))?')
PART=re.compile(r'ledger-([a-f0-9]{32})-([1-9][0-9]{0,17})')


def phone_samples(observations):
    # Only real, normalized observations. Never interpolate outages.
    return list(observations)


def freeze(c,meta,rows):
    # Same public projections as telemetry.image, but do not write the
    # transfer into the collector DB. Retain only immutable wire bytes.
    import calibration
    queries=telemetry.v2_queries(include_rowid=True)
    samples=phone_samples(telemetry.weekly(c))
    sizes=[len(samples) if key=='samples' else c.execute('select count(*) from ('+q+')').fetchone()[0] for key,q in queries.items()]
    fallback=telemetry.detached(c,meta['epoch'],meta['collected'])
    sizes=[size+len(fallback.get(key,())) for key,size in zip(queries,sizes)]
    total=sum(sizes)
    image=secrets.token_hex(16)
    info=dict(meta,image=image,total=total,sizes=sizes,coverage_summary=telemetry.summary(c),
              pace2=json.loads(c.execute("select v from pace_meta where k='pace2'").fetchone()[0]))
    info['pace2']['provider']='codex'
    progress=[]; status=[]
    weekly=calibration.shares(c,meta['epoch'],meta['collected'],progress,status) if sizes[0] else {}
    confirmed=set(); refined={}; hints={}
    if sizes[0]:
        import pooled
        alternative=pooled.Alternative(c,weekly)
        replay=pooled.project(c,meta['epoch'],meta['collected'],alternative=alternative,refined=refined,hints=hints)
        if replay is not None and (replay[0] or not weekly):
            weekly,confirmed,report=replay
            if not alternative.current:
                progress.clear(); status[:]=[report] if report else []
                if report and not pooled.android_evidence(c,samples,weekly,confirmed,report):
                    # A v1.5 client can only verify training counts within the
                    # present cycle. Do not mislabel historical support as local.
                    status.clear()
    from itertools import chain
    streams=[(key,iter(samples) if key=='samples' else chain(c.execute(sql),fallback.get(key,()))) for key,sql in queries.items()]
    from itertools import islice
    pages={}; size=0
    def emit(pos,end,body):
        nonlocal size
        # One selected map per cycle. Never add legacy estimates to it or
        # expose rowid on the wire.
        ledger=[]; predictions=[]
        for row in body['ledger']:
            # A display prediction requires the same route proof as _entries.
            if row[-1] in confirmed or row[-1] in hints:row=(*row[:6],'assinatura',*row[7:])
            if row[-1] in refined:
                first=refined[row[-1]]
                bucket,span=telemetry.period(first,row[15])
                if bucket and bucket<=meta['epoch']:bucket,span=0,'unknown'
                row=(bucket,span,*row[2:14],first,*row[15:])
            value=weekly.get(row[-1]) if weekly else row[16]
            hint=hints.get(row[-1])
            predictions.append(hint if row[6]=='assinatura' and row[4]!='avulso'
                               and (value is None or value==hint) else None)
            ledger.append((*row[:16],value if row[6]=='assinatura' else None,*row[17:-1]))
        page=dict(info,offset=pos,more=end<total,next=f'ledger-{image}-{end}' if end<total else '',
                  **telemetry.v2_body(dict(body,ledger=ledger)))
        page['weekly_hint']=predictions
        if pos==0 and progress:page['calibration']=progress
        if pos==0 and status:page['attribution_v2']=status
        encoded=json.dumps(page,separators=(',',':'),allow_nan=False,ensure_ascii=False).encode()
        if len(encoded)>10000000:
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
            body[key]=telemetry.projected(key,list(islice(stream,room))) if room else []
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
            # One-time compatibility with a V2 checkpoint on disk. The
            # existing table makes telemetry.image's CREATE IF NOT EXISTS a no-op.
            if telemetry.columns(c,'transfer'):return telemetry.image(c,job)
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
            admin=verify(c,req)
            cut=telemetry.epoch(c)
            if cut:return snapshots.get(c,job,cut,admin)
            if not admin:
                if job=='v2-start':return dict(start_required=True)
                raise PermissionError
        # Only an owner may cross the original cut or use pre-V2 APIs.
        with closing(database()) as writer,writer:
            writer.execute('begin immediate')
            if not verify(writer,req):raise PermissionError
            if job=='v2-start':activate(writer,int(time.time()))
            elif telemetry.epoch(writer):raise PermissionError
            elif job.startswith('ledger-') or job=='labels-start':
                page=telemetry.image(writer,job)
                if 'ledger' in page:
                    for row in page['ledger']:row[16]=None
                    page['pp_status']='unattributed'
                return page
            elif not telemetry.ready(writer):return dict(pending=True,failed=1,more=False)
            else:
                return dict(samples=writer.execute('select * from samples where t>? order by t',(cursor,)).fetchall(),
                            activity=writer.execute('select * from history where t>=? order by t',(max(0,cursor-86400),)).fetchall(),
                            **telemetry.page(writer,job))
        with c:
            c.execute('begin');verify(c,req)
            return snapshots.get(c,job,telemetry.epoch(c),True)


def api(req,*,compressed=False):
    op=req['op'];job=req.get('job','');key=req.get('key','')
    if pace_switch.pending() and op not in ('sync','status'):
        raise PermissionError
    if op=='sync':
        page=sync(req)
        if isinstance(page,bytes) and not compressed:return json.loads(gzip.decompress(page))
        return page
    with lock,closing(database()) as c,c:
        if op=='pair':
            c.execute('begin immediate')
            if pace_switch.pending():raise PermissionError
            owners=c.execute('select pk from phone').fetchall()
            if not owners:
                if not secrets.compare_digest(req.get('token',''),(ROOT/'token').read_text()):raise PermissionError
                public_key(key);c.execute('insert into phone values(?)',(key,))
            elif owners!=[(key,)]:redeem(c,req)
            return {'paired':True}
        if op not in ('authorize-read','status','restart'):raise PermissionError
        if op=='authorize-read':
            c.execute('begin immediate')
            if pace_switch.pending():raise PermissionError
            return authorize(c,req)
        admin=verify(c,req)
        valid_job=JOB_ID.fullmatch(job) is not None
        if op=='status' and valid_job and admin:
            c.execute('begin immediate')
            if not verify(c,req):raise PermissionError
            # Only the owner can fence an unknown job. Reader status may
            # observe replacement of an existing, durable waiting receipt.
            c.execute("insert into jobs(id,old,status,stamp) values(?,'','rejected',?) on conflict(id) do nothing",(job,int(time.time())))
            c.commit()
        if op=='restart':
            if not admin or not valid_job:raise PermissionError
            restart(job,stamp=req['stamp'])
        result=dict(**status(job,verified=valid_job),enabled=ENABLE and not pace_switch.pending() and controls(c,key),bridge_version=BRIDGE_VERSION)
    if op=='status' and result['service']=='active':
        try:
            import gateway_activity
            n=gateway_activity.workload()
            if type(n) is int and 0<=n<=2147483647:result['work_count']=n
        except Exception:pass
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
 if (ROOT/'key.pem').exists():raise FileExistsError('Already initialized')
 subprocess.run(['openssl','req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:P-256','-nodes','-days','730','-subj','/CN=HermesPace','-addext','subjectAltName=IP:'+host,'-keyout',ROOT/'key.pem','-out',ROOT/'cert.pem'],check=True)
 token=secrets.token_urlsafe(32);(ROOT/'token').write_text(token);(ROOT/'pair.json').write_text(json.dumps(dict(url=f'https://{host}:{port}/pace',cert=(ROOT/'cert.pem').read_text(),token=token)))
ENABLE=False
if __name__=='__main__':
    os.umask(0o077)
    if sys.argv[1:]==['collect']:
        init()
        print(collect(sources()))
        sys.exit()
    if len(sys.argv)<3 or sys.argv[1] not in ('init','serve'):
        raise SystemExit('bridge.py collect | init IP | serve IP [--allow-restart]')
    host=sys.argv[2];port=38443
    if sys.argv[1]=='init':
        init();pair(host,port);sys.exit()
    if ipaddress.ip_address(host) not in ipaddress.ip_network('100.64.0.0/10'):
        raise ValueError
    init()
    ENABLE='--allow-restart' in sys.argv
    def sample():
        while True:
            try:
                collect(sources())
            except Exception as e:
                print(type(e).__name__,flush=True)
            time.sleep(300)
    server=serve(host,port)
    threading.Thread(target=sample,daemon=True).start()
    server.serve_forever()
