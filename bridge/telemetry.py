"""Local usage only. The ledger is the accounting surface; archive and v3
 details are independent projections, never operands in its totals."""
import bisect
import datetime as dt
import hmac
import json
import re
import sqlite3
import os, time, unicodedata
from collections import defaultdict
from contextlib import closing, contextmanager

FIELDS = 'api_call_count input_tokens output_tokens cache_read_tokens cache_write_tokens reasoning_tokens'.split()
PUBLIC = 't,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,pp'
MAIN = (None, '', 'main', 'voice_chat')
AUX = ('approval','background_review','compression','title_generation','vision')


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
    return 'principal'


def label(model):
    # A user-defined endpoint name can contain account data. Only expose
    # recognized public model families; keep the full identity under HMAC.
    if isinstance(model,str):
        match=re.fullmatch(r'(?:anthropic/)?(claude-(?:(?:sonnet|opus|haiku)-[1-9](?:[.-]\d{1,2})?|[1-9](?:[.-]\d{1,2})?-(?:sonnet|opus|haiku)))(?:-\d{8}|-latest)?',model.lower())
        if match:return match[1]
    pattern = (r'(?:(?:openai/)?gpt-[1-9](?:\.\d{1,2})?|o[1-9]|k[1-9]|kimi-(?:k[1-9](?:\.\d)?|for-coding)'
               r'|gemini-[1-9](?:\.\d)?|deepseek-[vr][1-9](?:\.\d)?)'
               r'(?:-(?:code|highspeed|mini|pro|codex|nano|preview|turbo|flash|high|lite|max|\d{2,4}[kK]|\d{4}-\d{2}-\d{2})){0,4}')
    if isinstance(model,str) and re.fullmatch(pattern+'|test|unknown',model):
        return model
    return 'outro'


def source(provider,mode,plan='none'):
    if plan=='none':return 'não confirmado'
    if provider == {'codex':'openai-codex','anthropic':'anthropic'}[plan]:
        return 'assinatura' if mode == 'subscription_included' else 'não confirmado'
    return 'outro provedor' if provider not in ('',None,'custom','unknown') else 'não confirmado'


def period(first,last):
    if 0 < first <= last:
        if first//3600 == last//3600:
            return first//3600*3600, 'hour'
        start = dt.datetime.fromtimestamp(first)
        if start.date() == dt.datetime.fromtimestamp(last).date():
            return int(start.replace(hour=0,minute=0,second=0,microsecond=0).timestamp()), 'day'
    return 0,'unknown'


@contextmanager
def reader(path):
    if (not path or not path.is_file() or path.is_symlink() or path.parent.is_symlink()
            or path.resolve()!=path or path.stat().st_uid!=os.geteuid()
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
    if (db.execute('select 1 from sessions limit 1').fetchone() and
            not db.execute('select 1 from sessions where profile_name=? limit 1',(name,)).fetchone()):
        raise ValueError('perfil incorreto')
    return 'profile_name=?',(name,)


def read(db,table,fields,profile,claude=False):
    cols = columns(db,table)
    if not cols:
        return ()
    names = fields.split()+FIELDS
    if names[0] not in cols or (table=='session_model_usage' and not set(FIELDS)&cols):
        raise ValueError('esquema incompleto')
    # Explicit projection. In particular, not even the route URL enters Python.
    where,args=scope(db,profile)
    if table=='session_model_usage':where='session_id in (select id from sessions where '+where+')'
    projection=[k if k in cols else 'null' for k in names]
    if claude:
        # Never read URLs, credentials or amounts into Python. Session route
        # fields may be inherited or stale after switching providers.
        native=("coalesce(billing_base_url collate binary in ('https://api.anthropic.com','https://api.anthropic.com/',"
                "'https://api.anthropic.com/v1','https://api.anthropic.com/v1/'),0)"
                if 'billing_base_url' in cols else 'null')
        free='coalesce(actual_cost_usd,0)=0' if 'actual_cost_usd' in cols else '1'
        compatible="coalesce(cost_status,'') in ('','included','estimated','unknown','unavailable')" if 'cost_status' in cols else '1'
        if 'cost_source' in cols:
            compatible+=" and coalesce(cost_source,'') in ('','none','official_docs_snapshot')"
        if not {'actual_cost_usd','billing_mode','task'}<=cols:
            native='case when '+native+'=0 then 0 else null end'
        # No declaration can override evidence of a paid native session.
        sessions=columns(db,'sessions')
        if {'billing_provider','billing_mode'}<=sessions:
            native=("case when exists(select 1 from sessions s where s.id=session_model_usage.session_id "
                    "and s.billing_provider='anthropic' and coalesce(s.billing_mode,'') not in "
                    "('','subscription_included')) then 0 else "+native+' end')
        projection.extend([native,free+' and '+compatible])
    rows=db.execute('select '+','.join(projection)+' from '+table+' where '+where,args)
    if not claude:return rows
    return ((sid,model,provider,(mode,native,ok),*rest) for sid,model,provider,mode,*rest,native,ok in rows)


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


def _active_titles(c,db,name,salt,floor,stamp,cols,title,parent):
    # A checkpoint, an open session and a family row are not activity.
    # Use the same evidence as prune, including archive-only observations.
    a=agent(name)
    active={sid for sid, in c.execute("""select id from ledger where a=? and first_at>=? and last_at<=?
        union select id from archive where a=? and t between ? and ? and n>0""",
        (a,floor,stamp,a,floor,stamp))}
    if not active:return {}
    # Only identifiers and ancestry are needed to authorize a title lookup.
    # Closed pre-cut sessions may have been skipped entirely by reconcile.
    where,args=scope(db,name)
    rows=db.execute('select id,source,'+parent+',started_at from sessions where started_at>0 and started_at<? and '+where,
                    (stamp+1,*args))
    tree={sid:(src,p,start) for sid,src,p,start in rows if sid}
    invalid=_backwards(tree)
    roots=set()
    families=[]
    for sid in tree:
        ident=identity(salt,name,sid)
        if ident not in active:continue
        root,k,depth,category=family(tree,sid,invalid)
        families.append((a,ident,identity(salt,name,root) if depth else ident,k,depth,category))
        if category!='isolado' and tree[root][2]>=floor:roots.add(root)
    c.executemany('insert or replace into family values(?,?,?,?,?,?)',families)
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


def capture_labels(c,db,name,home,salt,floor=0,stamp=0):
    cols=columns(db,'sessions')
    if not {'id','source'}<=cols:return
    if floor and 'started_at' not in cols:return
    title='substr(title,1,1024)' if 'title' in cols else 'null'
    parent='parent_session_id' if 'parent_session_id' in cols else 'null'
    if not floor:raise ValueError('marco ausente')
    sessions=_active_titles(c,db,name,salt,floor,stamp,cols,title,parent)
    keys={}
    for sid,(src,_,_) in sessions.items():
        if src=='cron' and (m:=re.fullmatch(r'cron_([\w-]+)_\d{8}_\d{6}',sid)):
            keys[sid]=m[1]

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


def reconcile(db,stamp,name,floor=0,claude=False):
    """Present every model route once. Session counters contain the main
    routes, NOT auxiliary requests. Never add a second session total. Only
    recover componentwise residuals with consistent, comparable evidence."""
    sessions = {}
    for sid,*row in read(db,'sessions','id source parent_session_id model billing_provider billing_mode started_at ended_at',name):
        if sid in sessions:
            raise ValueError('sessão ambígua')
        sessions[sid]=row
    foreign = set()

    # Eligibility for ancestry does not authorize any usage or title.
    eligible={sid:(row[0],row[1],row[5]) for sid,row in sessions.items()
              if not floor or 0<int(row[5] or 0)<=stamp}
    if floor:foreign.update(_backwards(eligible))
    grouped = defaultdict(list)
    nr = 0
    for sid,*row in read(db,'session_model_usage','session_id model billing_provider billing_mode task first_seen last_seen',name,claude):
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
        if claude and (ambiguous or (main and any(residual)) or src not in CHANNELS):
            # Keep activity; a conflicting denominator cannot train a scale.
            routes=[(m,p,(mode[0],mode[1],False) if isinstance(mode,tuple) else mode,*rest)
                    for m,p,mode,*rest in routes]
        yield sid,family(eligible,sid,foreign),parent,src=='subagent',routes,stats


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

    # A row-valued NOT IN can rescan the entire evidence set for every
    # miss (e.g. baseline-only sessions). Subtract once, then use the PK.
    c.execute('''delete from family where (a,child) in (select a,child from family
                 except select a,id from ledger except select a,id from archive)''')
    c.execute('''delete from labels where (a,id) in (select a,id from labels
                 except select a,root from family except select a,child from family where depth=0)''')
    c.execute('update ledger set t=? where t>0 and t<?',(floor,floor))
    if columns(c,'claude_rows'):
        c.execute('delete from claude_rows where first_at<?',(floor,))
        c.execute('delete from claude_gaps where t<?',(floor,))
    if columns(c,'transfer'):
        expires=c.execute("select v from pace_meta where k='transfer_until'").fetchone()
        if not expires or stamp>expires[0]:c.execute('delete from transfer')


def capture_v2(c,db,name,salt,stamp,cut):
    """Absolute cumulative inputs are private checkpoints, never ledger rows.
    A missing, smaller or older snapshot cannot withdraw or rebase evidence.
    A new series needs a proven start inside the window; otherwise baseline it.
    """
    floor=max(cut+1,stamp-90*86400)
    a=agent(name)
    plan=c.execute("select v from pace_meta where k='provider'").fetchone()[0]
    old={key:(sid,seen,end,json.loads(v)) for key,sid,seen,end,v in c.execute(
        'select route,id,seen,until_at,totals from checkpoint where agent=?',(name,))}
    previous=c.execute('select stamp from reconciliation where agent=?',(name,)).fetchone()
    if previous and previous[0]>stamp:raise ValueError('snapshot antigo')
    known={r[0] for r in old.values()}
    routed={key for key, in c.execute("select k from counters where k like 'main:%'")}
    current=set()
    families=[]
    claude=plan=='anthropic'
    if claude:
        import estimates
        declared=estimates.policy(c)[0]
        def gap(at):
            if at>=floor:c.execute('insert or ignore into claude_gaps values(?)',(min(at,stamp),))
        def revoke(key):
            c.execute('delete from claude_rows where route=?',(key,))
            c.execute("update ledger set origin='não confirmado' where route=? and origin='assinatura'",(key,))
    for sid,(root,k,depth,category),parent,delegated,rows,_ in reconcile(db,stamp,name,floor,claude):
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
            evidence=''
            if claude and isinstance(mode,tuple):
                mode,native,compatible=mode
                if provider=='anthropic' and compatible and task in MAIN+AUX and first and last:
                    if mode=='subscription_included' and native!=0:evidence='included'
                    elif declared and mode in ('',None) and native==1 and estimates.canonical(model):
                        evidence='declared'
            key=hmac.digest(salt,json.dumps([name,sid,model,provider,mode,task,first]).encode(),'sha256').hex()
            if key in current:raise ValueError('rota indistinguível')
            current.add(key)
            before=old.get(key)
            if claude and before and not evidence and provider=='anthropic':
                # A late charge or a revised parent total revokes eligibility
                # even if none of the token counters changed.
                revoke(key)
            start,end=int(first or 0),int(last or 0)
            if end>stamp or start>stamp or end and end<start:
                if claude:gap(stamp)
                continue
            if not before and end and end<stamp-90*86400:continue
            if before:
                _,seen,until,base=before
                if end<until or any((n is None)!=(v is None) or (v is not None and n<v) for n,v in zip(nums,base)):
                    if claude:
                        gap(stamp)
                        revoke(key)
                    continue
                delta=difference(nums,base)
                if not any(delta):continue
                if end and end<floor:continue
                # For stale or replayed inputs, require a fresh event time,
                # not just a fresh observation of the same old totals.
                if end and end<seen:
                    if claude:gap(end)
                    continue
                end=end or stamp
                start=end if delta[0]==1 and last and task!='session' else max(floor,seen,until)
            else:
                delta=nums
                if not start and nums[0]==1 and task!='session':start=end
                if start<floor or (ident in known and previous and start<=previous[0]):
                    if claude and any(nums):gap(end or stamp)
                    delta=None
                end=end or stamp
            c.execute('insert or replace into checkpoint values(?,?,?,?,?,?)',
                      (key,name,ident,stamp,int(last or 0),json.dumps(nums)))
            if not delta or not any(delta) or not floor<=start<=end<=stamp:continue
            role='principal' if task in MAIN or task=='session' else 'auxiliar'
            origin=source(provider,mode,plan)
            public=label(model)
            if claude:
                canonical=estimates.canonical(model)
                if canonical:public=canonical
                if provider=='anthropic':
                    origin='assinatura' if evidence else 'não confirmado'
                if before and seen<floor-1 and delta[0]!=1:evidence=''

            meta=(a,ident,k,public,origin,role)
            bucket,span=period(start,end)
            operation=task if task in AUX+('session','voice_chat') else role
            prov=provider if provider in ('openai-codex','openrouter','kimi-coding','kimi-for-coding','anthropic','openai') else 'outro'
            c.execute('insert into ledger values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                      (max(floor,bucket) if bucket else 0,span,*meta,*delta,start,end,None,key,prov,operation,None,int(delegated)))
            if claude and evidence and canonical:
                c.execute('insert into claude_rows values(last_insert_rowid(),?,?,?)',(key,canonical,start))
            if before and 0<stamp-seen<=900 and None not in delta:
                c.execute('insert into details values(NULL,?,?,?,?,?,?,?,?,?,?,?,?,?)',(stamp,*meta,*delta))
    c.executemany('insert or replace into family values(?,?,?,?,?,?)',families)
    # Never publish historical reconciliation totals or pre-cut session counts.
    c.execute('insert or replace into reconciliation values(?,?,0,0,0,0,0,?)',(name,stamp,'[]'))


def capture(c,profiles,salt,stamp,*,names=False):
    cut=epoch(c)
    if not cut:raise ValueError('marco ausente')
    # V2 archive runs after capture in the same transaction. Defer opt-in
    # until its first observations are available, without scanning messages
    # twice. The request is connection-local and contains no session data.
    c.execute('create temp table if not exists pending_labels(agent text primary key,stamp integer)')
    c.execute('delete from temp.pending_labels')
    known = {row[0] for row in c.execute('select agent from coverage')}
    for name in sorted(known.union(profiles)):

        c.execute('savepoint profile')
        try:
            with reader(profiles.get(name)) as db:
                capture_v2(c,db,name,salt,stamp,cut)
                if names:c.execute('insert into temp.pending_labels values(?,?)',(name,stamp))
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


def _message_counts(db,floor,stamp,name):
    if not columns(db,'messages'):return ()
    where,args=scope(db,name)
    # The large table contains message bodies; Hermes indexes time *within*
    # a session. Enumerate all keys on a narrow index (including orphans),
    # then seek each time range. Never assume rowid or session lifetime
    # bounds the events. Don't add a second scan on unindexed schemas.
    by_session = db.execute('''select 1 from pragma_index_list('messages') i
        join pragma_index_info(i.name) a on a.seqno=0 and a.name='session_id'
        join pragma_index_info(i.name) b on b.seqno=1 and b.name='timestamp'
        where not i.partial limit 1''').fetchone()
    keys = 'session_id in (select distinct session_id from messages) and ' if by_session else ''
    return db.execute('select cast(timestamp as integer),session_id,count(*) from messages where '+keys+
                      "timestamp>=? and timestamp<? and role='assistant' and session_id in "
                      "(select id from sessions where "+where+") group by 1,2",(floor,stamp+1,*args))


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
                for at,sid,n in _message_counts(db,floor,stamp,name):
                    if not sid:continue
                    if sid not in ids:ids[sid]=identity(salt,name,sid)
                    data.append((at,agent(name),ids[sid],'chat','unknown',n))
                c.executemany("""insert into archive values(?,?,?,?,?,?) on conflict(t,a,id)
                    do update set n=excluded.n where n<excluded.n""",data)
                if (c.execute("select 1 from sqlite_temp_master where type='table' and name='pending_labels'").fetchone()
                        and c.execute('delete from temp.pending_labels where agent=? and stamp=?',(name,stamp)).rowcount):
                    capture_labels(c,db,name,path.parent,salt,floor,stamp)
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
    def safe(m):
        if isinstance(m,str) and re.fullmatch('claude-(?:mythos|fable)-5(?:-[12])?',m):return m
        return label(m)
    return [(*row[:model_index],safe(row[model_index]),*row[model_index+1:]) for row in rows]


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
            days as (select distinct date(t-1,'unixepoch','localtime') d from pairs
                where u>pu and t-pt<=900 and abs(r-pr)<3600 and r>t and pr>pt),
            hits as (select distinct date(t,'unixepoch','localtime') d from ledger where t>0 and origin='assinatura')
            select count(*),count(hits.d) from days left join hits using(d)""").fetchone()
        if days:
            msg += f' · {hits}/{days} dias de consumo com registro da assinatura'
            if not epoch(c):msg += ' · franquia sem atribuição por conversa ou rotina'
    ambiguous,retained = c.execute('select sum(ambiguous),sum(retained) from reconciliation').fetchone()
    if ambiguous:
        msg += f' · {ambiguous} sessões divergentes'
    if retained:
        msg += f' · {retained} históricos preservados'
    if ok<n:msg += ' · confira o perfil principal e os contadores de state.db'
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
    select o.a,coalesce(f.root,o.id) root,count(case when f.depth>0 then 1 end) n,min(f.category) category
    from observed o left join family f on f.a=o.a and f.child=o.id group by 1,2
    ) select r.a,r.root,coalesce(l.title,''),coalesce(l.channel,case r.category when 'grupo' then 'Grupo'
        when 'rotina' then 'Rotina' else 'Conversa' end),coalesce(l.routine,''),r.n
    from roots r left join labels l on l.a=r.a and l.id=r.root
    where r.n>0 or l.id is not null order by 1,2'''
V2_DETAILS = '''select d.seq,d.t,d.a,coalesce(f.root,d.id),coalesce(f.k,d.k),d.model,
    d.origin,d.task,d.calls,d.inp,d.outp,d.rd,d.wr,d.reason from details d
    left join family f on f.a=d.a and f.child=d.id order by d.seq'''
QUERIES = {
    'samples':"select t,u,r from samples where t<=(select v from pace_meta where k='last_good') order by t",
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
            queries.update(labels=V2_LABELS,details=V2_DETAILS)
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
        streams = [(key,c.execute(sql)) for key,sql in queries.items()]
        for pos in range(0,max(total,1),PAGE):
            body = {key:[] for key in queries}
            room = PAGE
            for key,stream in streams:
                if room:
                    body[key] = projected(key,stream.fetchmany(room))
                    room -= len(body[key])
            end = pos+PAGE-room
            if end!=min(total,pos+PAGE):
                raise ValueError('imagem incompleta')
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