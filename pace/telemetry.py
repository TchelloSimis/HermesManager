"""Local usage only. The ledger is the accounting surface; archive and v3
 details are independent projections, never operands in its totals."""
import bisect, hashlib
import datetime as dt
import hmac
import json
import re
import sqlite3
import os, stat, time, unicodedata
from collections import defaultdict
from contextlib import closing, contextmanager
from zoneinfo import ZoneInfo

SP = ZoneInfo('America/Sao_Paulo')
FIELDS = 'api_call_count input_tokens output_tokens cache_read_tokens cache_write_tokens reasoning_tokens'.split()
PUBLIC = 't,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,pp'
MAIN = (None, '', 'main', 'voice_chat')
AUX = ('approval','background_review','compression','title_generation','vision','prompt_suggestion')


def schema(c):
    c.executescript("""
    CREATE TABLE IF NOT EXISTS archive(t INTEGER,a TEXT,id TEXT,k TEXT,model TEXT,n INTEGER,PRIMARY KEY(t,a,id));
    CREATE TABLE IF NOT EXISTS counters(k TEXT PRIMARY KEY,v TEXT);
    CREATE TABLE IF NOT EXISTS coverage(agent TEXT PRIMARY KEY,t INTEGER,ok INTEGER);
    CREATE TABLE IF NOT EXISTS details(seq INTEGER PRIMARY KEY AUTOINCREMENT,t INTEGER,a TEXT,id TEXT,k TEXT,model TEXT,origin TEXT,task TEXT,calls INTEGER,inp INTEGER,outp INTEGER,rd INTEGER,wr INTEGER,reason INTEGER);
    CREATE INDEX IF NOT EXISTS details_time ON details(t);
    CREATE TABLE IF NOT EXISTS pace_meta(k TEXT PRIMARY KEY,v);
    CREATE TABLE IF NOT EXISTS archive_cursor(agent TEXT PRIMARY KEY,high INTEGER);
    CREATE TABLE IF NOT EXISTS archive_ready(ok INTEGER);
    CREATE TABLE IF NOT EXISTS ledger(t INTEGER,span TEXT,a TEXT,id TEXT,k TEXT,model TEXT,origin TEXT,task TEXT,
        calls INTEGER,inp INTEGER,outp INTEGER,rd INTEGER,wr INTEGER,reason INTEGER,first_at INTEGER,last_at INTEGER,pp REAL,
        route TEXT,provider TEXT,operation TEXT,parent TEXT,delegated INTEGER);
    CREATE INDEX IF NOT EXISTS ledger_route ON ledger(route);
    CREATE TABLE IF NOT EXISTS family(a TEXT,child TEXT,root TEXT,k TEXT,depth INTEGER,category TEXT,PRIMARY KEY(a,child));
    CREATE INDEX IF NOT EXISTS family_root ON family(a,root,depth);
    CREATE TABLE IF NOT EXISTS labels(a TEXT,id TEXT,title TEXT,channel TEXT,routine TEXT,PRIMARY KEY(a,id));
    CREATE TABLE IF NOT EXISTS checkpoint(route TEXT PRIMARY KEY,agent TEXT,id TEXT,seen INTEGER,until_at INTEGER,totals TEXT);
    CREATE INDEX IF NOT EXISTS checkpoint_agent ON checkpoint(agent);
    CREATE TABLE IF NOT EXISTS reconciliation(agent TEXT PRIMARY KEY,stamp INTEGER,sessions INTEGER,routes INTEGER,
        residuals INTEGER,ambiguous INTEGER,retained INTEGER,totals TEXT);
    """)


def agent(name):
    return 'default' if name == 'default' else name


def label(model):
    # A user-defined endpoint name can contain account data. Only expose
    # recognized public model families; keep the full identity under HMAC.
    pattern = (r'(?:(?:openai/)?gpt-[1-9](?:\.\d{1,2})?|o[1-9]|k[1-9]|kimi-(?:k[1-9](?:\.\d)?|for-coding)'
               r'|claude-(?:opus|sonnet|haiku)-[1-9]|gemini-[1-9](?:\.\d)?|deepseek-[vr][1-9](?:\.\d)?)'
               r'(?:-(?:code|highspeed|astra|terra|sol|luna|mini|pro|codex|nano|preview|turbo|flash|high|lite|max|\d{2,4}[kK]|\d{4}-\d{2}-\d{2})){0,4}')
    if isinstance(model,str) and re.fullmatch(pattern+'|test|unknown',model):
        return model
    return 'outro'


def source(provider,mode):
    if provider == 'openai-codex':
        return 'assinatura' if mode == 'subscription_included' else 'não confirmado'
    return 'outro provedor' if provider not in ('',None,'custom','unknown') else 'não confirmado'


def period(first,last):
    if 0 < first <= last:
        if first//3600 == last//3600:
            return first//3600*3600, 'hour'
        start = dt.datetime.fromtimestamp(first,SP)
        if start.date() == dt.datetime.fromtimestamp(last,SP).date():
            return int(start.replace(hour=0,minute=0,second=0,microsecond=0).timestamp()), 'day'
    return 0,'unknown'


@contextmanager
def reader(path):
    if (not path or not path.is_file() or path.is_symlink() or path.parent.is_symlink()
            or (path.parent.parent.name=='profiles' and (path.parent.parent.is_symlink() or path.parent.parent.parent.is_symlink()))):
        raise OSError('perfil ausente')
    with closing(sqlite3.connect(path.as_uri()+'?mode=ro',uri=True,timeout=.5)) as db:
        db.execute('pragma query_only=on')
        db.execute('pragma trusted_schema=off')
        db.execute('begin')
        yield db


def columns(db,table):
    if db.execute("select 1 from sqlite_master where type='table' and name=?",(table,)).fetchone():
        return {r[1] for r in db.execute('pragma table_info('+table+')')}
    return set()


def scope(db,name):
    cols=columns(db,'sessions')
    if not {'id','started_at'}<=cols:raise ValueError('perfil sem sessões compatíveis')
    if 'profile_name' not in cols:return '1',()
    return 'profile_name=?',(name,)


def read(db,table,fields):
    cols = columns(db,table)
    if not cols:
        return ()
    names = fields.split()+FIELDS
    if names[0] not in cols or (table=='session_model_usage' and not set(FIELDS)&cols):
        raise ValueError('esquema incompleto')
    # Explicit projection. In particular, not even the route URL enters Python.
    return db.execute('select '+','.join(k if k in cols else 'null' for k in names)+' from '+table)


def counters(values):
    for n in values:
        if n is not None and (type(n) != int or n < 0):
            raise ValueError('contador inválido')
    return values


def identity(salt,name,sid):
    return hmac.digest(salt,(name+':'+sid).encode(),'sha256').hex()[:12]


CHANNELS={'bot_room':'Grupo','hosted_room':'Grupo','group':'Grupo','group_chat':'Grupo',
          'local':'Local','cli':'CLI','tui':'Terminal','gui':'Aplicativo','desktop':'Desktop',
          'telegram':'Telegram','weixin':'WeChat','discord':'Discord','slack':'Slack','bot':'Bot',
          'cron':'Rotina','tool':'Ferramenta','webhook':'Webhook','oneshot':'Execução','subagent':'Delegado'}


# Match ActivityRows.PRIVATE before storage, not just at display. Java's
# default \\w in the long-token rule is ASCII; keep ordinary CJK titles.
PRIVATE=re.compile(
    r'(?i)(?:https?|ssh|ftp)://|www\.|[\r\n]|-----BEGIN|eyJ[\w-]+\.[\w-]+\.|'
    r'(?:senha|password|passwd|secret|api[_ -]?key|token|authorization|cookie|bearer|chave privada)\s*[:= ]\s*\S+|'
    r'(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-|AKIA|AIza)[\w-]{8,}|'
    r'[\w.%+-]+@[\w.-]+\.[^\W\d_]{2,}|(?:\d[ ()+.-]*){10,}|[a-z0-9_-]{30,}|'
    r'[a-z0-9_+/=-]{40,}|\b[a-f0-9]{24,}\b|`|\$\(|(?:^| )--[a-z][\w-]*[= ]|'
    r'(?:^| )(?:sudo|bash|sh|curl|wget|ssh|powershell|systemctl|rm|chmod|docker)\s+|'
    r'(?:^| )(?:python[\d.]*|node)\s+(?=[-./]|\S+\.(?:py|js)\b)')


def clean_title(value):
    if not isinstance(value,str) or len(value)>512 or len(value)+sum(ord(ch)>65535 for ch in value)>512:
        return ''
    if PRIVATE.search(value):return ''
    # Strip invisible formatting before testing again: never truncate a
    # secret into a seemingly safe fragment. Use compatibility folding for
    # detection only; preserve the original script for display.
    text=''.join(' ' if ch.isspace() else ch for ch in value if ch.isspace() or unicodedata.category(ch)[0]!='C')
    text=unicodedata.normalize('NFC',' '.join(text.split()))
    if PRIVATE.search(unicodedata.normalize('NFKC',text)):return ''
    return text[:160] if text.strip(' …') else ''


def job_names(home):
    # Project only the two allowed fields in an ephemeral JSON1 database;
    # never deserialize a job object or consult prompt/script fallbacks.
    path=home/'cron'/'jobs.json'
    if path.parent.is_symlink() or not path.exists():return {}
    with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as f:
        info=os.fstat(f.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_uid!=os.geteuid() or info.st_size>16777216:
            raise ValueError('catálogo inválido')
        with closing(sqlite3.connect(':memory:')) as db:
            rows=db.execute("""select json_extract(value,'$.id'),json_extract(value,'$.name')
                from json_each(?,'$.jobs') where type='object' and json_type(value,'$.name')='text'""",
                (f.read(16777217).decode('utf-8'),))
            names={}
            for key,value in rows:
                if isinstance(key,str):names[key]=clean_title(value) if key not in names else ''
            return names


def _lineage(db,name,stamp):
    """Normalize only proven worker edges. A peer can restamp source;
    created_source survives it. A rotation inherits the original dispatch
    markers (agent/subagents/sessions.py), not a new delegation. Never let
    the config, a goal or the short, collision-prone worker ID leave SQL.
    """
    cols=columns(db,'sessions')
    where,args=scope(db,name)
    def field(k):return k if k in cols else 'null'
    config=("case when json_valid(model_config) then model_config end"
            if 'model_config' in cols else 'null')
    sql=f"""with scoped as (
        select id,{field('source')} src,{field('parent_session_id')} parent,started_at,
               {field('created_source')}='subagent' worker,{field('end_reason')}='compression' compressed,
               {config} cfg,{field('model_config')} is not null configured
        from sessions where started_at>0 and started_at<? and {where}
        ), edges as (
        select id,src,parent,started_at,worker,compressed,(configured and cfg is null) damaged,
               json_extract(cfg,'$._delegate_from') origin,json_extract(cfg,'$._subagent_id') tag,
               (json_extract(cfg,'$._branched_from') is not null or
                json_extract(cfg,'$._reset_from') is not null or
                json_type(cfg,'$._chat_adopted') not in ('false','null')) fork,
               (json_type(cfg,'$._chat_adopted')='true' and json_type(cfg,'$._branched_from') is null
                and json_type(cfg,'$._reset_from') is null) adopted from scoped
        ) select s.id,s.src,s.parent,s.started_at,s.worker,s.fork,s.damaged,s.origin is not null,s.tag is not null,
            typeof(s.origin)='text' and s.origin<>'' and s.origin=s.parent,
            p.compressed,s.adopted,
            (typeof(s.origin)='text' and s.origin<>'' and s.origin=p.origin and
             (s.tag is null or p.tag is null or (typeof(s.tag)='text' and s.tag<>'' and s.tag=p.tag)))
        from edges s left join edges p on p.id=s.parent"""
    tree={}; hops={}; explicit=set()
    for sid,src,parent,start,worker,fork,damaged,marked,tagged,direct,compressed,adopted,inherited in db.execute(sql,(stamp+1,*args)):
        if not sid:continue
        if src=='unknown':src=None
        if damaged and (parent or worker or src=='subagent'):
            src=None
        elif worker or src=='subagent' or marked or tagged:
            if adopted and src!='tool' and (worker or direct):
                # The chat now owns this route. There is no adoption timestamp:
                # its own historic work remains unattributed, not relabelled.
                src,parent=':adopted:',None
            elif fork or src=='tool':
                src=None
            elif direct:
                src='subagent';explicit.add(sid)
            elif compressed and inherited:
                src='subagent';hops[sid]=parent
            elif marked or (tagged and not worker and src!='subagent'):
                src=None
            else:
                # Legacy stores may have only source + parent_session_id.
                src='subagent'
                if worker:explicit.add(sid)
        tree[sid]=(src,parent,start)
    # Flatten verified rotations only. Never collapse two dispatches, even
    # under the same parent and with identical short IDs and model names.
    invalid=_backwards(tree)
    aliases={}
    for sid in hops:
        path=set(); cur=sid
        while cur in hops and cur not in aliases and cur not in invalid and cur not in path:
            path.add(cur);cur=hops[cur]
        if cur in invalid or cur in path or cur not in tree or tree[cur][0]!='subagent':
            invalid.update(path)
        else:
            aliases.update(dict.fromkeys(path,aliases.get(cur,cur)))
    for sid in invalid:tree[sid]=(None,None,tree[sid][2])
    for sid,first in aliases.items():tree[sid]=('subagent',tree[first][1],tree[sid][2])
    return tree,aliases,explicit


def _store_families(c,name,salt,families,lineage):
    # Keep checkpoints, calibration and event times on the physical session.
    # Only the participant projection aliases verified rotations. The two
    # pseudonyms in this private map expire with the observed family row.
    _,aliases,explicit=lineage
    a=agent(name)
    c.executemany('insert or replace into family values(?,?,?,?,?,?)',families)
    previous={k[8:] for k, in c.execute("select k from counters where k glob 'segment:*'")}
    if aliases or previous:
        mapped={identity(salt,name,sid):identity(salt,name,first) for sid,first in aliases.items()}
        c.executemany("delete from counters where k='segment:'||?",
                      ((child,) for _,child,_,_,_,_ in families if child in previous and child not in mapped))
        c.executemany("insert or replace into counters values('segment:'||?,?)",
                      ((child,mapped[child]) for _,child,_,_,depth,_ in families if depth and child in mapped))
    # Old collectors treated a peer-restamped session as a principal. Repair
    # only when the immutable creating surface or an explicit edge proves it.
    if explicit or aliases:
        proven={identity(salt,name,sid) for sid in explicit.union(aliases)}
        stale=c.execute('''select x.rowid,x.id from ledger x join family f on f.a=x.a and f.child=x.id
                           where x.a=? and x.delegated=0 and f.depth>0''',(a,))
        repairs=[(row,) for row,child in stale if child in proven]
        c.executemany('update ledger set delegated=1 where rowid=?',repairs)


def _active_titles(c,db,name,salt,floor,stamp,title,lineage):
    # A checkpoint, an open session and a family row are not activity.
    # Use the same evidence as prune, including archive-only observations.
    a=agent(name)
    active={sid for sid, in c.execute("""select id from ledger where a=? and first_at>=? and last_at<=?
        union select id from archive where a=? and t between ? and ? and n>0""",
        (a,floor,stamp,a,floor,stamp))}
    if not active:return {}
    # Only identifiers and ancestry are needed to authorize a title lookup.
    # Closed pre-cut sessions may have been skipped entirely by reconcile.
    tree=lineage[0]
    roots=set()
    families=[]
    for sid in tree:
        ident=identity(salt,name,sid)
        if ident not in active:continue
        root,k,depth,category=family(tree,sid)
        families.append((a,ident,identity(salt,name,root) if depth else ident,k,depth,category))
        if category!='isolado' and tree[root][0]!=':adopted:':roots.add(root)
    _store_families(c,name,salt,families,lineage)
    sessions={}
    roots=list(roots)
    for i in range(0,len(roots),500):
        chunk=roots[i:i+500]
        sql='select id,'+title+' from sessions where id in ('+','.join('?' for _ in chunk)+')'
        for sid,value in db.execute(sql,chunk):
            src,p,_=tree[sid]
            value=clean_title(value)
            # A saved title can itself be a session ID or contain one.
            if value in tree or any(token in tree for token in re.findall(r'[\w-]+',value)):
                value=''
            sessions[sid]=(src,value,p)
    return sessions


def capture_labels(c,db,name,home,salt,floor=0,stamp=0,lineage=None):
    cols=columns(db,'sessions')
    if not {'id','source'}<=cols:return
    if floor and 'started_at' not in cols:return
    title='substr(title,1,1024)' if 'title' in cols else 'null'
    parent='parent_session_id' if 'parent_session_id' in cols else 'null'
    if floor:
        sessions=_active_titles(c,db,name,salt,floor,stamp,title,lineage or _lineage(db,name,stamp))
    else:
        sessions={sid:(src,clean_title(value),p) for sid,src,value,p in db.execute(
            'select id,source,'+title+','+parent+' from sessions')}
    keys={}
    if {'target_session_id','request_id','principal_id'}<=columns(db,'session_admissions'):
        for sid,key in db.execute("""select target_session_id,substr(request_id,6,instr(substr(request_id,6),':')-1)
           from session_admissions where principal_id='cron-owner' and request_id glob 'cron:?*:?*'
           and request_id not glob 'cron:*:*:*'"""):
            keys[sid]=key if sid not in keys or keys[sid]==key else None
    for sid,(src,_,_) in sessions.items():
        if src=='cron' and (m:=re.fullmatch(r'cron_([\w-]+)_\d{8}_\d{6}',sid)):
            keys[sid]=m[1]
    catalog=job_names(home) if keys and not floor else {}
    # The scheduler writes a date suffix after the job name. A unique
    # historical base can recover a retired job, but not a renamed one.
    bases=defaultdict(set)
    for sid,(src,value,_) in sessions.items():
        if src=='cron' and keys.get(sid) and (m:=re.fullmatch(r'(.+) · \S+ \d\d \d\d:\d\d',value)):
            if keys[sid] not in m[1] and m[1]!='…':bases[keys[sid]].add(m[1])
    labels=[]
    for sid,(src,value,p) in sessions.items():
        routine=''
        if src=='cron':
            cur=sid;seen=set()
            while cur not in keys and cur in sessions and cur not in seen and sessions[cur][0]=='cron':
                seen.add(cur);cur=sessions[cur][2]
            key=keys.get(cur) if cur in sessions and sessions[cur][0]=='cron' else None
            routine=catalog.get(key,'')
            if not routine and len(bases[key])==1:routine=next(iter(bases[key]))
            if (key and key in value) or re.fullmatch(r'(?i)(?:…|cron(?: job)?|rotina|job|untitled)(?: · .+)?',value):value=''
            if not routine and ' · ' in value:routine=value.rsplit(' · ',1)[0]
        if value==sid:value=''
        labels.append((agent(name),identity(salt,name,sid),value,CHANNELS.get(src,'Conversa'),routine))
    c.execute('delete from labels where a=?',(agent(name),))
    c.executemany('insert or replace into labels values(?,?,?,?,?)',labels)


def family(sessions,sid,foreign=()):
    """Only explicit in-profile subagent edges. Never walk a normal
    session's parent pointer (e.g. compression), or join by room or time."""
    current,seen = sid,set()
    while current and current in sessions and current not in seen and current not in foreign:
        src,parent = sessions[current][:2]
        if seen and (parent in seen or parent==current):
            break
        if src==':adopted:':
            return current,'chat',len(seen),'chat' if seen else 'isolado'
        if src=='cron':
            return current,'rotina',len(seen),'rotina'
        if src and src!='subagent':
            category = 'grupo' if src in ('bot_room','hosted_room','group','group_chat') else 'chat'
            return current,'chat',len(seen),category
        if not src:
            break
        seen.add(current)
        current = parent
    # Missing/foreign parent or cycle: do not even consolidate a partial path.
    return sid,'rotina' if sid in sessions and sessions[sid][0]=='cron' else 'chat',0,'isolado'


def difference(total,previous):
    return [None if n is None or p is None else n-p for n,p in zip(total,previous)]


def bounds(start,end,stamp):
    start,end = int(start or 0),int(end or 0)
    return (start,end) if 0 < start <= end <= stamp+60 else (0,0)


def _backwards(tree):
    return {sid for sid,(src,parent,start) in tree.items()
            if src=='subagent' and parent in tree and tree[parent][2]>start}


def reconcile(db,stamp,name,floor=0,lineage=None,conflicts=None):
    """Present every model route once. Session counters contain the main
    routes, NOT auxiliary requests. Never add a second session total. Only
    recover componentwise residuals with consistent, comparable evidence."""
    sessions = {}
    for sid,*row in read(db,'sessions','id source parent_session_id model billing_provider billing_mode started_at ended_at'):
        if sid in sessions:
            raise ValueError('sessão ambígua')
        sessions[sid]=row
    foreign = set()
    if 'profile_name' in columns(db,'sessions'):
        foreign = {sid for sid, in db.execute('select id from sessions where profile_name is not ?', (name,))}
    # Eligibility for ancestry does not authorize any usage or title.
    eligible={sid:(row[0],row[1],row[5]) for sid,row in sessions.items()
              if not floor or 0<int(row[5] or 0)<=stamp}
    if floor:eligible=(lineage or _lineage(db,name,stamp))[0]
    grouped = defaultdict(list)
    nr = 0
    for sid,*row in read(db,'session_model_usage','session_id model billing_provider billing_mode task first_seen last_seen'):
        grouped[sid].append(row)
        nr += 1
    if not columns(db,'session_model_usage') and not set(FIELDS)&columns(db,'sessions'):
        raise ValueError('sem contadores')
    stats = [len(sessions),nr,0,0]
    for sid in sessions.keys() | grouped.keys():
        src,parent,model,provider,mode,start,end,*total = sessions.get(sid,[None]*13)
        routes = grouped[sid]
        counters(total)
        # Common closed historical case: no routes, or one matching the
        # validated total. Neither it nor a residual can reach the floor.
        # Mixed, malformed, open or later snapshots still reconcile fully.
        if (floor and end and int(end)<floor and
                (not routes or len(routes)==1 and routes[0][6:]==total and int(routes[0][5] or 0)<floor)):
            continue
        main = [r[6:] for r in routes if r[3] in MAIN]
        ambiguous = sid not in sessions or any(r[3] not in MAIN+AUX for r in routes)
        consumed = [sum(col) if None not in col else None for col in zip(*main)] if main else [0]*6
        residual = difference(total,consumed)
        if any(n is not None and n<0 for n in residual):
            ambiguous = True
        if ambiguous:
            stats[3] += 1
        elif any(residual) or (floor and not main and any(v is not None for v in total)):
            # An observed zero is a valid baseline for a crossing session.
            # A partial remainder has no proven route, unlike a session-only snapshot.
            if main:
                model,provider,mode = 'outro','',''
            routes.append([model,provider,mode,'session',start,end or stamp,*residual])
            stats[2] += 1
        if floor and end and int(end)<floor and all(int(r[5] or 0)<floor for r in routes):
            # A closed historical session is not a subtraction baseline.
            continue
        if ambiguous and conflicts is not None:conflicts.add(sid)
        yield sid,family(eligible,sid,foreign),parent,eligible.get(sid,(src,))[0]=='subagent',routes,stats


def capture_profile(c,db,name,salt,stamp,prev):
    previous = c.execute('select stamp from reconciliation where agent=?',(name,)).fetchone()
    old = {key:(sid,seen,end,json.loads(v)) for key,sid,seen,end,v in c.execute(
        'select route,id,seen,until_at,totals from checkpoint where agent=?',(name,))}
    current = set()
    active = set()
    stats = [0]*4
    sums = [0]*6
    changed = []
    families = []
    for sid,(root,k,depth,category),parent,delegated,rows,stats in reconcile(db,stamp,name):
        ident = identity(salt,name,sid)
        families.append((agent(name),ident,identity(salt,name,root) if depth else ident,k,depth,category))
        active.add(ident)
        parent = identity(salt,name,parent) if parent else None
        for model,provider,mode,task,first,last,*nums in rows:
            counters(nums)
            if not any(nums):
                continue
            # first_seen is stable for the route PK; avoids fetching a private base URL.
            key = hmac.digest(salt,json.dumps([name,sid,model,provider,mode,task,first]).encode(),'sha256').hex()
            if key in current:
                raise ValueError('rota indistinguível')
            current.add(key)
            sums = [x+(n or 0) for x,n in zip(sums,nums)]
            origin = source(provider,mode)
            role = 'principal' if task in MAIN or task=='session' else 'auxiliar'
            meta = (agent(name),ident,k,label(model),origin,role)
            start,end = bounds(first,last,stamp)
            if not first and last and nums[0]==1 and task!='session':
                start,end = bounds(last,last,stamp)
            before = old.get(key)
            delta = nums
            if before:
                _,seen,until,base = before
                if previous and seen<=previous[0]<stamp:
                    seen = previous[0]
                if nums == base:
                    continue
                diff = difference(nums,base)
                if (any((v is None)!=(b is None) for v,b in zip(nums,base)) or
                    any(x is not None and x<0 for x in diff) or (end and end<until)):
                    # Correction, not a new series to be summed over the old one.
                    c.execute('delete from ledger where route=?',(key,))
                else:
                    delta = diff
                    if not first and last and diff[0]==1 and task!='session':
                        start,end=bounds(last,last,stamp)
                    elif end and end>until and diff[0]==1 and task!='session':
                        start = end
                    elif end and end>until:
                        start = max(start,until,seen if seen<=end else 0)
                    elif end and end==until and diff[0] and task!='session':
                        start = end
                    elif not end and seen<stamp and not first and not last:
                        start,end = seen,stamp
                    if prev and 0<stamp-prev<=900 and None not in delta:
                        c.execute('insert into details values(NULL,?,?,?,?,?,?,?,?,?,?,?,?,?)',(stamp,*meta,*delta))
            t,span = period(start,end)
            operation = task if task in AUX+('session','voice_chat') else role
            prov = provider if provider in ('openai-codex','openrouter','kimi-coding','kimi-for-coding','anthropic','openai') else 'outro'
            c.execute('insert into ledger values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                      (t,span,*meta,*delta,start,end,None,key,prov,operation,parent,int(delegated)))
            changed.append((key,name,ident,stamp,end,json.dumps(nums)))
    # If an absolute session-only remainder becomes a model route, withdraw
    # the superseded slice. A pruned conversation retains its last observation.
    retained = 0
    for key in old.keys()-current:
        if old[key][0] not in active:
            retained += 1
        else:
            c.execute('delete from ledger where route=?',(key,))
            c.execute('delete from checkpoint where route=?',(key,))
    c.executemany('''insert into family values(?,?,?,?,?,?) on conflict(a,child) do update set
        root=excluded.root,k=excluded.k,depth=excluded.depth,category=excluded.category
        where (root,k,depth,category) is not (excluded.root,excluded.k,excluded.depth,excluded.category)''',families)
    c.executemany('insert or replace into checkpoint values(?,?,?,?,?,?)',changed)
    c.execute('insert or replace into reconciliation values(?,?,?,?,?,?,?,?)',(name,stamp,*stats,retained,json.dumps(sums)))


def epoch(c):
    row=c.execute("select v from pace_meta where k='epoch'").fetchone()
    if not row:return 0
    if type(row[0]) is not int or row[0]<=0:raise ValueError('marco inválido')
    return row[0]


def prune(c,cut,stamp):
    floor=max(cut+1,stamp-90*86400)
    for table,col in [('samples','t'),('history','t'),('archive','t'),('details','t'),
                      ('ledger','first_at')]:
        c.execute('delete from '+table+' where '+col+'<?',(floor,))
    # The initial checkpoint may be collected at the epoch itself. It is
    # a subtraction baseline, not evidence attributable to that second.
    c.execute('delete from checkpoint where seen<?',(stamp-90*86400,))
    c.execute("delete from counters where k like 'main:%' and cast(v as integer)<?",(stamp-90*86400,))
    c.execute('delete from reconciliation where stamp<?',(stamp-90*86400,))
    raw=max(cut+1,stamp-7*86400)
    c.execute("""delete from signal_attempt where
        min(received,coalesce(started,received),coalesce(pre_received,received),coalesce(ended,received))
        < case when outcome in ('success','stream','completed') then ? else ? end""",(floor,raw))
    # The monitor retains raw diagnostics for seven days, but the weekly
    # readings last 90 days. Preserve ONLY their resolution and verified
    # discontinuities so replay never turns rounded ETAs into false resets.
    if {'kind','resolution','available_at'}<=columns(c,'signal_monitor'):
        c.execute("""insert or ignore into counters(k,v)
            select (case kind when 'CHECK' then 'band:' else 'mark:' end)||t,
              available_at||':'||coalesce(resolution,0) from signal_monitor
            where t>=? and t<? and available_at<=? and
            ((kind='CHECK' and resolution in (60,3600)) or kind='CONSUMED_VERIFIED')""",(floor,raw,stamp))
        c.execute("delete from counters where (k glob 'band:*' or k glob 'mark:*') and cast(substr(k,6) as integer)<?",(floor,))
    for table,col in [('signal_monitor','t'),('signal_lifecycle','received')]:
        c.execute('delete from '+table+' where '+col+'<?',(raw,))
    c.execute('delete from signal_daily')
    # A row-valued NOT IN can rescan the entire evidence set for every
    # miss (e.g. baseline-only sessions). Subtract once, then use the PK.
    c.execute('''delete from family where (a,child) in (select a,child from family
                 except select a,id from ledger except select a,id from archive)''')
    c.execute("""delete from counters where k glob 'segment:*' and not exists
                 (select 1 from family where child=substr(counters.k,9) and depth>0)""")
    c.execute('''delete from labels where (a,id) in (select a,id from labels
                 except select a,root from family except select a,child from family where depth=0)''')
    c.execute('update ledger set t=? where t>0 and t<?',(floor,floor))
    if columns(c,'transfer'):
        expires=c.execute("select v from pace_meta where k='transfer_until'").fetchone()
        if not expires or stamp>expires[0]:c.execute('delete from transfer')


def _codex_sessions(db, name, floor, stamp):
    # Hermes record_auxiliary_usage has no billing_mode argument. Do not
    # impute it from a model or a provider string. Require the same session,
    # a positively billed main route and exact first-party endpoint on both.
    # Keep URLs out of Python; mismatched/ambiguous endpoints fail closed.
    if name != 'default' or 'billing_base_url' not in columns(db,'session_model_usage'):
        return set()
    required=set('session_id model billing_provider billing_mode task first_seen last_seen'.split()+FIELDS)
    if not required <= columns(db,'session_model_usage'):
        return set()
    scoped,args=scope(db,name)
    return {sid for sid, in db.execute("""select session_id from session_model_usage
        where session_id in (select id from sessions where """+scoped+""")
        group by session_id having max(last_seen)>=? and max(last_seen)<=?
        and min(case when billing_provider='openai-codex' and billing_base_url in
            ('https://chatgpt.com/backend-api/codex','https://chatgpt.com/backend-api/codex/')
            and billing_mode in ('','subscription_included') then 1 else 0 end)=1
        and max(case when billing_mode='subscription_included' and task in ('','main','voice_chat')
            and api_call_count>0 then 1 else 0 end)=1""",(*args,floor,stamp))}


def _single_increment(c, key, sid, model, end, counts, current, op, stamp):
    # A pre-cut auxiliary route has a subtraction baseline, not a complete
    # ledger. Require the live signed route, its exact cumulative checkpoint,
    # a single post-cut increment and a unique matching post-call observation.
    if (op not in AUX or counts[0]!=1 or current[0]<=1 or
            any(v is None or v<0 or v>m for v,m in zip(counts,current)) or
            not columns(c,'signal_attempt')):
        return False
    saved=c.execute("select totals from checkpoint where agent='default' and route=? and id=? and until_at=?",
                    (key,sid,end)).fetchone()
    if not saved or json.loads(saved[0])!=current:return False
    _,i,o,h,w,r=counts
    if not c.execute("""select count(*)=1 and min(route)=? from ledger
            where provider='openai-codex' and task='auxiliar' and operation=? and model=?
            and first_at=? and last_at=? and calls=1 and inp=? and outp=? and rd=? and wr=? and reason=?""",
            (key,op,model,end,end,i,o,h,w,r)).fetchone()[0]:return False
    unique,tag,profile=c.execute("""select count(*)=1 and min(lost=0 and length(receipt)>0 and
            available_at<=? and available_at-ended between -1 and 900 and total=?),min(sid),min(profile)
            from signal_attempt where kind='post_auxiliary_call' and provider='openai-codex'
            and outcome in ('success','completed','stream') and aux=? and model=?
            and ended>=? and ended<? and inp=? and outp=? and rd=? and wr=? and reason=?""",
            (stamp,i+o+h+w,op,model,end,end+1,i,o,h,w,r)).fetchone()
    if op=='background_review' and not unique:
        # A review can use the same API callback as a primary request. Only
        # the live signed route names the task. Require an exclusive receipt
        # and an independent main increment for the very same observer.
        matches=c.execute("""select sid,profile,receipt,kind,aux,lost=0 and total=? and
                available_at<=? and available_at-ended between -1 and 900
            from signal_attempt where provider='openai-codex' and model=?
            and outcome in ('success','completed','stream') and ended>=? and ended<?
            and inp=? and outp=? and rd=? and wr=? and reason=? limit 2""",
            (i+o+h+w,stamp,model,end,end+1,i,o,h,w,r)).fetchall()
        if len(matches)!=1:return False
        tag,profile,receipt,kind,aux,ok=matches[0]
        if not ok or kind!='post_api_request' or aux not in (None,'','none','other') or not receipt:return False
        if c.execute('select count(*) from signal_attempt where receipt=?',(receipt,)).fetchone()[0]!=1:return False
        # Restrict competitors to compatible models, like receipt matching.
        # A long counter for another known model cannot consume this receipt.
        # Unknown names and aliases still veto the claim.
        import pooled, weighted
        for other, in c.execute("""select distinct model from ledger where provider='openai-codex' and route is not ?
                and first_at<=? and last_at>=? and calls>0
                and coalesce(inp>=?,1) and coalesce(outp>=?,1) and coalesce(rd>=?,1)""",
                (key,end+60,end,i,o,h)):
            if (not pooled.supported(other) or not pooled.supported(model)
                    or weighted.canonical(other)==weighted.canonical(model)):return False
        unique=True
    if not unique or not tag or not profile:return False
    # Observer and ledger pseudonyms are different. Bind the auxiliary tag
    # to the same owner by matching an entire signed main increment as well.
    from bisect import bisect_left
    series=defaultdict(list)
    for m,at,owner,prof,receipt,*values in c.execute("""select model,ended,sid,profile,receipt,inp,outp,rd,wr,reason
            from signal_attempt where kind='post_api_request' and provider='openai-codex'
            and outcome in ('success','completed','stream') and available_at<=? and lost=0 and ended>0
            order by ended""",(stamp,)):
        series[m].append((at,owner,prof,receipt,values))
    found=False
    for owner,m,start,stop,n,*amounts in c.execute("""select id,model,first_at,last_at,calls,inp,outp,rd,wr,reason
            from ledger where a='default' and origin='assinatura' and task='principal'
            and provider='openai-codex' and calls>0"""):
        if type(start) is not int or type(stop) is not int:continue
        events=series[m]; groups=defaultdict(list)
        for _,observer,prof,receipt,v in events[bisect_left(events,(start,)):bisect_left(events,(stop+1,))]:
            if owner==sid or (observer,prof)==(tag,profile):groups[observer,prof].append((receipt,v))
        for observed,events_in_group in groups.items():
            if (len(events_in_group)==n and len({k for k,_ in events_in_group if k})==n
                    and all(type(a) is int and a>=0 for _,v in events_in_group for a in v)
                    and list(map(sum,zip(*(v for _,v in events_in_group))))==amounts):
                if owner!=sid or observed!=(tag,profile):return False
                found=True
    return found


def _corroborate(c, stamp, cut, candidates):
    # Rebuild this disposable view every time. A revoked historical row is
    # recoverable only with full reconciliation or a proven single delta.
    # Keys already bind sid, raw provider/model/mode, task and first_seen.
    proven={}
    if candidates:
        for key,sid,model,end,*totals in c.execute("""select route,min(id),min(model),max(last_at),
            sum(calls),sum(inp),sum(outp),sum(rd),sum(wr),sum(reason) from ledger
            where a='default' group by route having min(id)=max(id) and min(model)=max(model)
            and count(*)=count(reason) and min(provider='openai-codex')=1
            and max(origin='não confirmado')=1"""):
            candidate=candidates.get(key)
            if not candidate or candidate[:3]!=(sid,model,end):continue
            current,op,prior=candidate[3:]
            if ((not prior and current==totals) or
                    (prior and _single_increment(c,key,sid,model,end,totals,current,op,stamp))):
                proven[key]=op
    c.execute("insert or replace into pace_meta values('codex_routes',?)",
              (json.dumps([cut,stamp,proven],separators=(',',':')),))


def capture_v2(c,db,name,salt,stamp,cut):
    """Absolute cumulative inputs are private checkpoints, never ledger rows.
    A missing, smaller or older snapshot cannot withdraw or rebase evidence.
    A new series needs a proven start inside the window; otherwise baseline it.
    """
    floor=max(cut+1,stamp-90*86400)
    a=agent(name)
    old={key:(sid,seen,end,json.loads(v)) for key,sid,seen,end,v in c.execute(
        'select route,id,seen,until_at,totals from checkpoint where agent=?',(name,))}
    previous=c.execute('select stamp from reconciliation where agent=?',(name,)).fetchone()
    if previous and previous[0]>stamp:raise ValueError('snapshot antigo')
    known={sid for sid,_,_,nums in old.values() if any(nums) or None in nums}
    routed={key for key, in c.execute("select k from counters where k like 'main:%'")}
    current=set()
    families=[]
    lineage=_lineage(db,name,stamp)
    conflicts=set()
    signed=_codex_sessions(db,name,floor,stamp)
    candidates={}
    for sid,(root,k,depth,category),parent,delegated,rows,_ in reconcile(db,stamp,name,floor,lineage,conflicts):
        ident=identity(salt,name,sid)
        families.append((a,ident,identity(salt,name,root) if depth else ident,k,depth,category))
        # Do not switch back to a session total when the model breakdown
        # disappears temporarily. Its next delta would duplicate model rows.
        marker='main:'+ident
        has_main=any(r[3] in MAIN for r in rows)
        if has_main and any(int(r[5] or 0)>=floor or not r[5] for r in rows if r[3] in MAIN):
            c.execute('insert or replace into counters values(?,?)',(marker,stamp))
        for model,provider,mode,task,first,last,*nums in rows:
            counters(nums)
            # A mixed remainder may shrink as model breakdown becomes available.
            # It is not an independently measured counter.
            if task=='session' and (has_main or marker in routed):continue
            key=hmac.digest(salt,json.dumps([name,sid,model,provider,mode,task,first]).encode(),'sha256').hex()
            if key in current:raise ValueError('rota indistinguível')
            current.add(key)
            if (sid in signed and sid not in conflicts and provider=='openai-codex'
                    and (task in MAIN and mode=='subscription_included' or
                         task in AUX and mode in ('','subscription_included'))
                    and first and last and 0<int(first)<=int(last)<=stamp and floor<=int(last)
                    and (floor<=int(first) or (int(first)<=cut and task in AUX and key in old))
                    and None not in nums):
                candidates[key]=(ident,label(model),int(last),nums,task if task in AUX else 'principal',int(first)<floor)
            before=old.get(key)
            start,end=int(first or 0),int(last or 0)
            if end>stamp or start>stamp or end and end<start:continue
            if not before and end and end<stamp-90*86400:continue
            if before:
                _,seen,until,base=before
                if end<until or any((n is None)!=(v is None) or (v is not None and n<v) for n,v in zip(nums,base)):
                    continue
                delta=difference(nums,base)
                if not any(delta):continue
                if end and end<floor:continue
                # For stale or replayed inputs, require a fresh event time,
                # not just a fresh observation of the same old totals.
                if end and end<seen:continue
                end=end or stamp
                start=end if delta[0]==1 and last and task!='session' else max(floor,seen,until)
                # A new multi-call delta covers (seen, end]. Store the first
                # admissible integer second, not the already observed boundary.
                # Never shift raw events, baselines, clipped or same-second rows.
                if (provider=='openai-codex' and task in MAIN+AUX and last
                        and (delta[0] or 0)>1 and floor<=seen and start==seen<end):
                    start=seen+1
            else:
                delta=nums
                if not start and nums[0]==1 and task!='session':start=end
                if start<floor or (ident in known and previous and start<=previous[0]):delta=None
                end=end or stamp
            c.execute('insert or replace into checkpoint values(?,?,?,?,?,?)',
                      (key,name,ident,stamp,int(last or 0),json.dumps(nums)))
            if not delta or not any(delta) or not floor<=start<=end<=stamp:continue
            role='principal' if task in MAIN or task=='session' else 'auxiliar'
            meta=(a,ident,k,label(model),source(provider,mode),role)
            bucket,span=period(start,end)
            operation=task if task in AUX+('session','voice_chat') else role
            prov=provider if provider in ('openai-codex','openrouter','kimi-coding','kimi-for-coding','anthropic','openai') else 'outro'
            c.execute('insert into ledger values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                      (max(floor,bucket) if bucket else 0,span,*meta,*delta,start,end,None,key,prov,operation,None,int(delegated)))
            if before and 0<stamp-seen<=900 and None not in delta:
                c.execute('insert into details values(NULL,?,?,?,?,?,?,?,?,?,?,?,?,?)',(stamp,*meta,*delta))
    _store_families(c,name,salt,families,lineage)
    # A revised session total can contradict an unchanged route. Do not let
    # that evidence train either window, even after a later source deletion.
    # Only count ambiguous sessions represented in the post-cut ledger.
    ambiguous=0
    if conflicts:
        contradicted={identity(salt,name,sid) for sid in conflicts}
        retained={sid for sid, in c.execute('select distinct id from ledger where a=? and first_at>=?',(a,floor))}
        bad=list(contradicted & retained)
        ambiguous=len(bad)
        for i in range(0,ambiguous,400):
            part=bad[i:i+400]
            c.execute("update ledger set origin='não confirmado',pp=null where a=? and origin='assinatura' and id in ("
                      +','.join('?' for _ in part)+')',(a,*part))
    if name=='default':_corroborate(c,stamp,cut,candidates)
    c.execute('insert or replace into reconciliation values(?,?,0,0,0,?,0,?)',(name,stamp,ambiguous,'[]'))


def capture(c,profiles,salt,stamp,*,names=False):
    cut=epoch(c)
    # V2 archive runs after capture in the same transaction. Defer opt-in
    # until its first observations are available, without scanning messages
    # twice. The request is connection-local and contains no session data.
    if cut:
        c.execute('create temp table if not exists pending_labels(agent text primary key,stamp integer)')
        c.execute('delete from temp.pending_labels')
    known = {row[0] for row in c.execute('select agent from coverage')}
    for name in sorted(known.union(profiles)):
        prev = c.execute('select t from coverage where agent=? and ok=1',(name,)).fetchone()
        c.execute('savepoint profile')
        try:
            with reader(profiles.get(name)) as db:
                if cut:
                    capture_v2(c,db,name,salt,stamp,cut)
                    if names:c.execute('insert into temp.pending_labels values(?,?)',(name,stamp))
                else:
                    capture_profile(c,db,name,salt,stamp,prev[0] if prev else 0)
                    if names:capture_labels(c,db,name,profiles[name].parent,salt)
            c.execute('insert or replace into coverage values(?,?,1)',(name,stamp))
        except (sqlite3.Error,ValueError,TypeError,OverflowError,OSError):
            c.execute('rollback to profile')
            c.execute('insert or replace into coverage values(?,?,0)',(name,stamp))
        finally:
            c.execute('release profile')


def activity(db,name,salt,low,stamp):
    # The actual messages PK is AUTOINCREMENT. Bootstrap with one sequential
    # scan, then only new IDs. No time cap, text or tool fields.
    inc = db.execute("select 1 from sqlite_master where name='messages' and instr(upper(sql),'AUTOINCREMENT')").fetchone()
    high = db.execute('select ifnull(max(rowid),0) from messages').fetchone()[0]
    if not inc or low>high:
        low = 0
    cols = columns(db,'sessions')
    sessions = {sid:(src,parent,m) for sid,src,parent,m in db.execute(
        'select id,source,'+('parent_session_id' if 'parent_session_id' in cols else 'null')+',model from sessions')}
    rows = db.execute("""select cast(timestamp/3600 as integer),session_id,count(*)
        from messages not indexed where rowid>? and rowid<=? and role='assistant' and timestamp>0
        group by 1,2""",(low,high))
    batch = [(h*3600,agent(name),identity(salt,name,sid),family(sessions,sid)[1],
              label(sessions.get(sid,(None,None,None))[2]),n) for h,sid,n in rows if sid and h*3600<=stamp]
    return low,high,batch


def _message_counts(db,floor,stamp,name='default',lineage=None):
    # The large table contains message bodies; Hermes indexes time *within*
    # a session. Enumerate all keys on a narrow index (including orphans),
    # then seek each time range. Never assume rowid or session lifetime
    # bounds the events. Don't add a second scan on unindexed schemas.
    by_session = db.execute('''select 1 from pragma_index_list('messages') i
        join pragma_index_info(i.name) a on a.seqno=0 and a.name='session_id'
        join pragma_index_info(i.name) b on b.seqno=1 and b.name='timestamp'
        where not i.partial limit 1''').fetchone()
    keys = 'session_id in (select distinct session_id from messages) and ' if by_session else ''
    where,args=scope(db,name) if 'profile_name' in columns(db,'sessions') else ('1',())
    filtered=(" from messages where "+keys+"timestamp>=? and timestamp<? and role='assistant' "
              + ("and session_id in (select id from sessions where "+where+")" if args else ""))
    if 'message_uid' in columns(db,'messages'):
        # Compaction and rotation clone the tail. Count only the first copy
        # of each durable UID within its verified worker (never across peers).
        # A missing UID is not evidence of a copy. No UID leaves SQLite.
        tree,aliases,_=lineage or _lineage(db,name,stamp)
        owners={sid:first for sid,first in aliases.items() if family(tree,sid)[2]}
        db.create_function('segment_owner',1,lambda sid:owners.get(sid,sid))
        filtered=(" from (select timestamp,session_id,row_number() over (partition by "
                  "segment_owner(session_id),nullif(message_uid,''),case when nullif(message_uid,'') is null "
                  "then rowid end order by rowid) copy"+filtered+") where copy=1")
    return db.execute('select cast(timestamp as integer),session_id,count(*)'+filtered+' group by 1,2',
                      (floor,stamp+1,*args))


def archive_v2(c,profiles,salt,stamp,cut):
    floor=max(cut+1,stamp-90*86400)
    for name,path in profiles.items():
        c.execute('savepoint activity')
        try:
            with reader(path) as db:
                # Retain event-second counts so even the boundary hour expires
                # exactly. Replaying a truncated source cannot erase history.
                ids={}
                data=[]
                lineage=_lineage(db,name,stamp) if 'message_uid' in columns(db,'messages') else None
                for at,sid,n in _message_counts(db,floor,stamp,name,lineage):
                    if not sid:continue
                    if sid not in ids:ids[sid]=identity(salt,name,sid)
                    data.append((at,agent(name),ids[sid],'chat','unknown',n))
                c.executemany("""insert into archive values(?,?,?,?,?,?) on conflict(t,a,id)
                    do update set n=excluded.n where n<excluded.n""",data)
                if (c.execute("select 1 from sqlite_temp_master where type='table' and name='pending_labels'").fetchone()
                        and c.execute('delete from temp.pending_labels where agent=? and stamp=?',(name,stamp)).rowcount):
                    capture_labels(c,db,name,path.parent,salt,floor,stamp,lineage)
        except (sqlite3.Error,OSError,TypeError,ValueError,OverflowError):
            c.execute('rollback to activity')
            c.execute('insert or replace into coverage values(?,?,0)',(name,stamp))
        finally:
            c.execute('release activity')
    c.execute('insert or replace into archive_ready(rowid,ok) values(1,1)')
    if c.execute('select count(*)>0 and min(ok)=1 and min(t)=? and max(t)=? from coverage',(stamp,stamp)).fetchone()[0]:
        c.execute("insert or replace into pace_meta values('last_good',?)",(stamp,))


def archive(c,profiles,salt,stamp):
    cut=epoch(c)
    if cut:return archive_v2(c,profiles,salt,stamp,cut)
    # Materialize just the aggregates BEFORE taking a write lock on pace.db.
    for name,path in profiles.items():
        try:
            old = c.execute('select high from archive_cursor where agent=?',(name,)).fetchone()
            with reader(path) as db:
                low,high,batch = activity(db,name,salt,old[0] if old else 0,stamp)
            c.execute('savepoint activity')
            try:
                if not low:
                    c.execute('delete from archive where a in (?,?)',(name,agent(name)))
                c.executemany("""insert into archive values(?,?,?,?,?,?) on conflict(t,a,id)
                    do update set n=n+excluded.n,model=excluded.model,k=excluded.k""",batch)
                c.execute('insert or replace into archive_cursor values(?,?)',(name,high))
            except sqlite3.Error:
                c.execute('rollback to activity')
                raise
            finally:
                c.execute('release activity')
        except (sqlite3.Error,OSError,TypeError,ValueError,OverflowError):
            c.execute('insert or replace into coverage values(?,?,0)',(name,stamp))
    c.execute('insert or replace into archive_ready(rowid,ok) values(1,1)')
    if c.execute('select count(*)>0 and min(ok)=1 and min(t)=? and max(t)=? from coverage',(stamp,stamp)).fetchone()[0]:
        c.execute("insert or replace into pace_meta values('last_good',?)",(int(time.time()),))


def ready(c):
    row=c.execute("select v from pace_meta where k='last_good'").fetchone()
    return (row and -90<=time.time()-row[0]<=900 and
            c.execute('select 1 from archive_ready where ok=1').fetchone() and
            not c.execute("select 1 from pace_meta where k='loading'").fetchone() and
            c.execute('select count(*)>0 and min(ok)=1 from coverage').fetchone()[0])


def projected(key,rows):
    if key=='labels':
        return [(a,sid,clean_title(title),clean_title(channel),clean_title(routine),n)
                for a,sid,title,channel,routine,n in rows]
    model_index={'details':5,'archive':4,'ledger':5}.get(key)
    if model_index is None:return rows
    return [(*row[:model_index],label(row[model_index]),*row[model_index+1:]) for row in rows]


def page(c,job):
    if not re.fullmatch(r'detail-[0-9]{1,18}',job):return {}
    rows=c.execute('select * from details where seq>? order by seq limit 2001',(int(job[7:]),)).fetchall()
    result=dict(details=projected('details',rows[:2000]),more=len(rows)>2000,failed=c.execute('select count(*) from coverage where ok=0').fetchone()[0])
    if not result['more'] and c.execute("select 1 from archive_ready").fetchone():
        result['archive']=projected('archive',c.execute('select * from archive order by t,a,id'))
    return result

def attribute(c):
    """Offline diagnostic only. Coincidence is not evidence of billing.
    Require a sole wholly contained
    subscription slice, no other possible consumer even in a margin, no
    unknown time, reset, missing profile or unconfirmed archive activity."""
    c.execute('update ledger set pp=null where pp is not null')
    if (c.execute('select 1 from coverage where not ok').fetchone() or
        c.execute('select 1 from reconciliation where ambiguous>0').fetchone()):
        return
    rows = list(c.execute("select rowid,first_at,last_at,origin,id from ledger where origin!='outro provedor' order by first_at"))
    if not rows or not rows[0][1]:
        return
    starts = [r[1] for r in rows]
    ends = sorted(r[2] for r in rows)
    # Latest end among all rows already started; if exactly one interval
    # overlaps the window, this identifies its owner without splitting pp.
    i = 0
    candidate = None
    previous = None
    for right,used,reset in c.execute('select t,u,r from samples order by t'):
        prev,previous = previous,(right,used,reset)
        if not prev:
            continue
        left,base,renewal = prev
        while i<len(rows) and starts[i]<=right+300:
            if not candidate or rows[i][2]>candidate[2]:
                candidate = rows[i]
            i += 1
        if not (0<right-left<=900 and 0<=base<used<=100 and min(renewal,reset)>right
                and abs(reset-renewal)<3600 and i-bisect.bisect_left(ends,left-300)==1):
            continue
        row,start,end,origin,ident = candidate
        if origin!='assinatura' or not left<start<=end<=right:
            continue
        other = c.execute('select 1 from archive where t between ? and ? and id<>? limit 1',
                          (left//3600*3600,right//3600*3600,ident)).fetchone()
        if not other:
            c.execute('update ledger set pp=? where rowid=?',(used-base,row))


def summary(c):
    n,ok = c.execute('select count(*),coalesce(sum(ok),0) from coverage').fetchone()
    total,dated,hours = c.execute("select count(*),count(case when t>0 then 1 end),count(case when span='hour' then 1 end) from ledger").fetchone()
    msg = f'{ok}/{n} '+('perfil' if n==1 else 'perfis')+f' · {dated}/{total} intervalos com dia ({hours} com hora)'
    if c.execute("select 1 from sqlite_master where type='table' and name='samples'").fetchone():
        # Same (left, right] boundary and continuity as Pace.add, not a
        # claim that the entire observed day, or all its pp, were explained.
        days,hits = c.execute("""with pairs as (
            select t,u,r,lag(t) over w pt,lag(u) over w pu,lag(r) over w pr from samples window w as (order by t)),
            days as (select distinct (t-1-10800)/86400 d from pairs
                where u>pu and t-pt<=900 and abs(r-pr)<3600 and r>t and pr>pt),
            hits as (select distinct (t-10800)/86400 d from ledger where t>0 and origin='assinatura')
            select count(*),count(hits.d) from days left join hits using(d)""").fetchone()
        if days:
            msg += f' · {hits}/{days} dias de consumo com registro da assinatura'
            if not epoch(c):msg += ' · franquia sem atribuição por conversa ou rotina'
    ambiguous,retained = c.execute('select sum(ambiguous),sum(retained) from reconciliation').fetchone()
    if ambiguous:
        msg += f' · {ambiguous} sessões divergentes'
    if retained:
        msg += f' · {retained} históricos preservados'
    signal = c.execute("select v from pace_meta where k='signal'").fetchone()
    if signal:
        msg += ' · '+signal[0][:180]
    return msg


# Immutable, resumable transport image for the one paired handset. Its rows
# are never used as input for collection. A new start supersedes an old image.
PAGE = 2048
TTL = 600
LABELS = '''select l.a,l.id,l.title,l.channel,l.routine,
    (select count(*) from family f where f.a=l.a and f.root=l.id and f.depth>0)
    from labels l order by l.a,l.id'''
# Include each observed member once, even when both projections saw it.
# Do not publish a stale label or count an unpruned, baseline-only child.
V2_LABELS = '''with observed as (
    select a,id from ledger union select a,id from archive
    ), roots as (
    select o.a,coalesce(f.root,o.id) root,
        count(distinct case when f.depth>0 then coalesce(s.v,o.id) end) n,min(f.category) category
    from observed o left join family f on f.a=o.a and f.child=o.id
    left join counters s on s.k='segment:'||o.id group by 1,2
    ) select r.a,r.root,coalesce(l.title,''),coalesce(l.channel,case r.category when 'grupo' then 'Grupo'
        when 'rotina' then 'Rotina' else 'Conversa' end),coalesce(l.routine,''),r.n
    from roots r left join labels l on l.a=r.a and l.id=r.root
    where r.n>0 or l.id is not null order by 1,2'''
V2_DETAILS = '''select d.seq,d.t,d.a,coalesce(f.root,d.id),coalesce(f.k,d.k),d.model,
    d.origin,d.task,d.calls,d.inp,d.outp,d.rd,d.wr,d.reason from details d
    left join family f on f.a=d.a and f.child=d.id order by d.seq'''
LEDGER = '''select x.t,x.span,x.a,coalesce(f.root,x.id) as id,coalesce(f.k,x.k) as k,
        x.model,x.origin,x.task,x.calls,x.inp,x.outp,x.rd,x.wr,x.reason,x.first_at,x.last_at,x.pp{extra}
        from ledger x left join family f on f.a=x.a and f.child=x.id order by x.rowid'''
QUERIES = {
    'samples':'select t,u,r from samples order by t',
    'activity':'select t,agent,id,kind,n from history order by t',
    'details':'select * from details order by seq',
    # Preserve the archive PK (t,a,id) after consolidation. If distinct
    # session models collide, only the ledger can supply the breakdown.
    'archive':'''select x.t,x.a,coalesce(f.root,x.id),min(coalesce(f.k,x.k)),
        case when min(x.model)=max(x.model) then min(x.model) else 'outro' end,sum(x.n)
        from archive x left join family f on f.a=x.a and f.child=x.id group by 1,2,3 order by 1,2,3''',
    'ledger':'''select x.t,x.span,x.a,coalesce(f.root,x.id) as id,coalesce(f.k,x.k) as k,
        x.model,x.origin,x.task,x.calls,x.inp,x.outp,x.rd,x.wr,x.reason,x.first_at,x.last_at,x.pp
        from ledger x left join family f on f.a=x.a and f.child=x.id order by x.rowid''',
}


def weekly(c,low=0,high=253402300799):
    # The private monitor logs a truncated countdown. Do not present each
    # rounded timestamp as a new weekly deadline. Only consolidate overlapping
    # resolution bands from that monitor. Original readings stay immutable.
    if not {'kind','resolution','available_at'} <= columns(c,'signal_monitor'):
        yield from c.execute('select t,u,r from samples where t between ? and ? order by t',(low,high))
        return
    bands={}; old_marks=[]
    if columns(c,'counters'):
        for key,val in c.execute("select k,v from counters where k glob 'band:*' or k glob 'mark:*'"):
            available,resolution=map(int,val.split(':')); t=int(key[5:])
            if low<=t<=high and available<=high:
                if key.startswith('mark:'):old_marks.append((t,))
                else:bands[t]=resolution
    marks=iter(sorted(set(old_marks).union(c.execute("select t from signal_monitor where kind='CONSUMED_VERIFIED' and t between ? and ? and available_at<=?",(low,high,high)))))
    mark=next(marks,None)
    buf=[]; lo=hi=0; last_used=0; avoid=None; exact_anchor=None
    def deadline():
        # A verified reset can occur inside the same coarse reading band.
        # Choose distinct admissible representatives, not a fabricated credit.
        return lo+1 if lo==avoid and hi>lo else lo
    for at,used,r,res in c.execute("""select s.t,s.u,s.r,m.resolution from samples s
            left join signal_monitor m on m.t=s.t and m.kind='CHECK' and m.available_at<=?
            where s.t between ? and ? order by s.t""",(high,low,high)):
        forced=False
        while mark and mark[0]<at:
            forced=True;mark=next(marks,None)
        if type(r) is not int or not isinstance(used,(int,float)):
            if buf:
                for t,u in buf:yield t,u,deadline()
                buf=[];exact_anchor=None
            yield at,used,r
            continue
        # The live monitor timestamps completion after the provider call.
        if res is None:res=bands.get(at)
        band=res in (60,3600)
        left=max(at+1,r-10) if band else r
        right=min(at+604800,r+res) if band else r
        # A validated direct read may jitter by one second. Anchor against the
        # first exact timestamp in this segment, not the preceding sample, so
        # adjacent 1s changes cannot accumulate into an unbounded correction.
        # Never cross a verified reset, any decrease, or expiry.
        if (not band and buf and exact_anchor is not None and not forced
                and at < exact_anchor and abs(r-exact_anchor) <= 1
                and used >= last_used):
            left=right=exact_anchor
        if buf and (forced or (last_used>0 and used==0) or last_used-used>5 or left>hi or right<lo):
            for t,u in buf:yield t,u,deadline()
            avoid=deadline() if forced else None;buf=[];exact_anchor=None
        if not buf:
            lo,hi=left,right
        else:lo,hi=max(left,lo),min(right,hi)
        if not band and exact_anchor is None:exact_anchor=r
        buf.append((at,used));last_used=used
    for t,u in buf:yield t,u,deadline()


def detached(c,epoch,stamp):
    """Wire-only fallback for closed, isolated turns. Never train or price
    plan shares from this projection. A late counter supersedes the fallback
    on the next full image, without a compensating negative entry."""
    extra={'ledger':[], 'labels':[]}
    fields='profile sid turn req receipt ordinal requests lost failed retry started ended available_at inp outp rd wr reason total finish parent model provider outcome platform kind'.split()
    if not set(fields)<=columns(c,'signal_attempt'):return extra
    groups=defaultdict(list); hits=defaultdict(int)
    for row in c.execute('select '+','.join(fields)+" from signal_attempt where kind='post_api_request' order by ended,ordinal"):
        r=dict(zip(fields,row))
        for k in ('req','receipt'):hits[k,r[k]]+=1
        if r['platform']=='other':groups[row[:3]].append(r)
    floor=max(epoch+1,stamp-90*86400)
    taken={x for x, in c.execute('select distinct id from ledger')}
    for key,rows in groups.items():
        if not all(key) or rows[-1]['finish']!='stop':continue
        model=rows[0]['model']
        if not model or label(model)=='outro':continue
        end=0
        for n,r in enumerate(rows,1):
            nums=[r[k] for k in ('inp','outp','rd','wr','reason')]
            if (r['provider']!='openai-codex' or r['platform']!='other' or r['parent'] is not None
                    or r['model']!=model or r['outcome']!='success' or r['ordinal']!=n
                    or (r['requests'],r['lost'],r['failed'],r['retry'])!=(1,0,0,0)
                    or any(not r[k] or hits[k,r[k]]!=1 for k in ('req','receipt'))
                    or any(type(v)!=int or not 0<=v<=10**9 for v in nums)
                    or sum(nums[:4])!=r['total'] or nums[4]>nums[1]
                    or any(type(r[k]) not in (int,float) for k in ('started','ended','available_at'))
                    or not max(end,floor)<=r['started']<=r['ended']<=stamp-300
                    or not r['ended']-1<=r['available_at']<=stamp):break
            end=r['ended']
        else:
            first=int(rows[0]['started']);last=int(end)
            # Reject even a partial overlap, including counters crossing hours.
            if c.execute('select 1 from ledger where first_at<=? and last_at>=? limit 1',
                         (last+60,first-60)).fetchone():continue
            ident=hashlib.sha256(('detached-v1:'+repr(key)).encode()).hexdigest()[:12]
            if ident in taken:continue
            taken.add(ident)
            extra['labels'].append(('sem vínculo',ident,'Recibos sem sessão','Sem vínculo','',0))
            for r in rows:
                t=int(r['started']);u=int(r['ended']);bucket,span=period(t,u)
                if bucket<=epoch:bucket,span=0,'unknown'
                extra['ledger'].append((bucket,span,'sem vínculo',ident,'avulso',model,'não confirmado',
                    'principal',1,r['inp'],r['outp'],r['rd'],r['wr'],r['reason'],t,u,None,
                    ident,None,None,None,None))
    return extra


def v2_queries(*, include_rowid=False):
    # One join and one ordering for both projections. Private evidence never
    # becomes an independent stream (nor a seventh entry in sizes).
    queries=dict(QUERIES,labels=V2_LABELS,details=V2_DETAILS,
                 ledger=LEDGER.format(extra=""",coalesce((select v from counters where k='segment:'||x.id),x.id),
                                         x.delegated,f.depth,f.category""" + (',x.rowid' if include_rowid else '')))
    queries['archive']=queries['archive'].replace('select x.t,','select min(x.t),').replace('group by 1,2,3','group by x.t/3600,2,3')
    return queries


def _actor(root,child,delegated,depth,category):
    # family() validated the in-profile chain, including pre-cut ancestors.
    # The captured flag must agree; task is a route role, NOT an author.
    if (category not in ('chat','grupo','rotina') or type(depth) is not int
            or not isinstance(root,str) or not re.fullmatch('[0-9a-f]{12}',root)
            or not isinstance(child,str) or not re.fullmatch('[0-9a-f]{12}',child)):
        return None
    if depth==0 and root==child and delegated==0:return ''
    if depth>0 and root!=child and delegated==1:
        # Both IDs are already installation- and profile-salted HMACs.
        return hashlib.sha256(f'actor-v1:{root}:{child}'.encode()).hexdigest()[:32]
    return None


def v2_body(body):
    # Split only at serialization: byte-limit bisections still partition by
    # ledger ROWS. Always advertise the mode, including on ledger-free pages.
    ledger=[];actors=[]
    for row in body['ledger']:
        ledger.append(row[:17])
        actors.append(_actor(row[3],*row[17:]))
    return dict(body,ledger=ledger,actors=actors)


def image(c,job):
    import secrets, zlib
    c.execute('create table if not exists transfer(image text,part integer,data blob,primary key(image,part))')
    now=int(time.time())
    cut=epoch(c)
    if job in ('ledger-start','labels-start','v2-start'):
        if bool(cut)!=(job=='v2-start'):raise PermissionError
        initial=(cut and 0<=now-cut<=900 and not c.execute('select 1 from coverage').fetchone()
                 and not c.execute('select 1 from archive_ready').fetchone())
        if not initial and not ready(c):
            failed=c.execute('select count(*) from coverage where ok=0').fetchone()[0]
            return dict(pending=True,failed=max(1,failed),more=False)
        queries=dict(QUERIES)
        if job in ('labels-start','v2-start'):queries['labels']=LABELS
        extra={}
        if cut:
            queries=v2_queries()
            meta=json.loads(c.execute("select v from pace_meta where k='pace2'").fetchone()[0])
            extra=dict(protocol=2,epoch=cut,pace2=meta)
            queries['archive']=QUERIES['archive'].replace('select x.t,','select min(x.t),').replace('group by 1,2,3','group by x.t/3600,2,3')
        collected=c.execute("select v from pace_meta where k='last_good'").fetchone()[0]
        sizes = [c.execute('select count(*) from ('+sql+')').fetchone()[0] for sql in queries.values()]
        total = sum(sizes)
        if not cut and not sum(sizes[:5]):return dict(pending=True,failed=1,more=False)
        token = secrets.token_hex(16)
        c.execute('delete from transfer')
        if cut:
            c.execute("insert or replace into pace_meta values('transfer_until',?)",(min(now+TTL,collected+900),))
        text = summary(c)
        from itertools import islice
        streams = [(key,weekly(c) if cut and key=='samples' else iter(c.execute(sql))) for key,sql in queries.items()]
        for pos in range(0,max(total,1),PAGE):
            body:dict = {key:[] for key in queries}
            room = PAGE
            for key,stream in streams:
                if room:
                    body[key] = projected(key,list(islice(stream,room)))
                    room -= len(body[key])
            end = pos+PAGE-room
            if end!=min(total,pos+PAGE):
                raise ValueError('imagem incompleta')
            if cut:body=v2_body(body)
            body.update(image=token,offset=pos,total=total,sizes=sizes,more=end<total,
                        next=f'ledger-{token}-{end}' if end<total else '',failed=0,coverage_summary=text,
                        collected=collected,frozen=now,**extra)
            encoded = json.dumps(body,separators=(',',':'),allow_nan=False).encode()
            if len(encoded)>10000000:
                raise ValueError('página grande')
            c.execute('insert into transfer values(?,?,?)',(token,pos,zlib.compress(encoded,1)))
        pos = 0
    else:
        match = re.fullmatch('ledger-([a-f0-9]{32})-([1-9][0-9]{0,17})',job)
        if not match:
            raise ValueError('cursor')
        token,pos = match[1],int(match[2])
    row = c.execute('select data from transfer where image=? and part=?',(token,pos)).fetchone()
    if not row:
        return {'expired':True}
    result=json.loads(zlib.decompress(row[0]))
    if cut and (result.get('protocol')!=2 or result.get('epoch')!=cut):return {'expired':True}
    if not (-90<=now-result.get('frozen',0)<=TTL and -90<=now-result.get('collected',0)<=900):
        return {'expired':True}
    # A frozen transfer can predate this filter. Preserve its cursor and
    # shape, but never trust old display metadata or legacy model strings.
    for key in ('labels','archive','details','ledger'):
        if key in result:result[key]=[list(r) for r in projected(key,result[key])]
    return result
