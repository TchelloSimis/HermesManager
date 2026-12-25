"""Hermes Pace · local, non-additive evidence. No provider or monitor invocation."""
from collections import Counter
from contextlib import closing, contextmanager
import datetime as dt
import gzip
import hashlib
import hmac
import os
from pathlib import Path
import re
import sqlite3
import stat
import threading
import zlib

import pace_observer as obs

LOG_NAME = 'Codex Auto Reset.log'


def _age(seconds):
    seconds = max(0, int(seconds))
    if seconds < 60:
        return 'há menos de 1 min'
    if seconds < 3600:
        return f'há {seconds//60} min'
    if seconds < 86400:
        return f'há {seconds//3600} h'
    return f'há {seconds//86400} d'


MONITOR = ('CHECK POST_INTENT POST_ATTEMPT ABORT CONSUMED_VERIFIED POST_UNCERTAIN '
           'CONSUME_NOT_DISPATCHED CONSUME_INCONCLUSIVE ERROR HALTED HALTED_LATCHED '
           'WEEKLY_PERIOD_MISMATCH RECOVERED_MANUAL_REVIEW MANUAL_RECOVERY').split()
DECISIONS = ('usage_below_99_percent natural_reset_in_less_than_12_hours all_gates_passed '
             'no_available_credit all_gates_passed_weekly_limit_temporarily_bypassed '
             'expiry_within_10_minutes_owner_authorized_exception persistent_halt_requires_review').split()
PCT = r'(\d{1,3}(?:\.\d{1,15})?(?:e-\d{1,2})?)%'
SUMMARY = re.compile(r'\bused='+PCT+r'(?: remaining='+PCT+r')? natural_reset_in='
                     r'(<1min|\d{1,2}d(?: \d{1,2}h)?|\d{1,2}h(?: \d{1,2}min)?|\d{1,2}min)'
                     r'(?= (?:[a-z_]+=)|$)')
VERIFIED = re.compile(r' credits=(\d{1,8})->(\d{1,8}) used='+PCT+'->'+PCT+r' consume_verified=true(?: |$)')
ISO = re.compile(r'\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,6})?(?:Z|[+-]\d\d:\d\d)')


def _duration(text):
    # human_duration truncates to HOURS when days are present, minutes otherwise.
    if text == '<1min':
        return 0, 60
    total = 0
    for value, unit in re.findall(r'(\d+)(d|h|min)', text):
        n = int(value)
        if n >= {'d':8, 'h':24, 'min':60}[unit]:
            raise ValueError
        total += n * {'d':86400, 'h':3600, 'min':60}[unit]
    if not 0 < total <= 604800:
        raise ValueError
    return total, 3600 if 'd' in text else 60


def _pct(text):
    if text is None:
        return None
    v = float(text)
    if not 0 <= v <= 100:
        raise ValueError
    return v


def _parse(line, stamp):
    date, kind, body = line.split(' ', 2)
    if kind not in MONITOR or not ISO.fullmatch(date):
        return
    t = int(dt.datetime.fromisoformat(date.replace('Z','+00:00')).timestamp())
    if not 0 < t <= stamp:
        return
    used = remaining = oauth = reset = resolution = credits = credits_after = used_after = code = None
    if kind == 'CHECK' and not body.startswith('mode=live '):
        return
    if kind == 'CHECK' and any(body.count(k) > 1 for k in ('mode=', 'used=', ' remaining=', ' natural_reset_in=', ' credits=')):
        raise ValueError
    if kind in ('CHECK','POST_INTENT','POST_ATTEMPT','ABORT'):
        m = SUMMARY.search(body)
        if kind == 'CHECK' and (not m or m.start() != len('mode=live ')):
            raise ValueError
        if m:
            used, remaining = _pct(m[1]), _pct(m[2])
            if remaining is not None and abs(used+remaining-100) > .001:
                raise ValueError
            seconds, resolution = _duration(m[3])
            reset = t + seconds
            if c := re.search(r' credits=(\d{1,8})(?: |$)', body):
                credits = int(c[1])
            if o := re.search(' codexbar_oauth_remaining='+PCT+'(?: |$)',body):
                oauth = _pct(o[1])
        if m := re.search(r' (?:decision|trigger)=([a-z_0-9]+)(?: |$)', ' '+body):
            code = obs.label(m[1], DECISIONS+['expiry','usage_threshold'])
    elif kind == 'CONSUMED_VERIFIED':
        m = VERIFIED.search(' '+body)
        if not m or int(m[1]) != int(m[2])+1:
            raise ValueError
        credits, credits_after, used, used_after = int(m[1]), int(m[2]), _pct(m[3]), _pct(m[4])
    elif kind == 'CONSUME_INCONCLUSIVE':
        if m := re.search(r' credits_before=(\d{1,8}) credits_observed_after=(\d{1,8})(?: |$)', ' '+body):
            credits, credits_after = int(m[1]), int(m[2])
    elif kind == 'ERROR':
        code = obs.label(body.split(':',1)[0], ('TimeoutExpired','RuntimeError','ContractError','OSError','TimeoutError'))
    return (t,kind,used,remaining,oauth,reset,resolution,credits,credits_after,used_after,code)


def _files(log):
    # Only the requested basename and numbered rotations. Never glob unrelated Desktop files.
    pattern = re.compile(re.escape(log.name)+r'(?:\.\d+)?(?:\.gz)?')
    return sorted(p for p in log.parent.iterdir() if pattern.fullmatch(p.name))


@contextmanager
def _open_log(path):
    source = path.lstat()
    if not stat.S_ISREG(source.st_mode) or source.st_nlink!=1 or source.st_uid!=os.getuid():
        raise OSError
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd,'rb') as raw:
        current = os.fstat(raw.fileno())
        if not os.path.samestat(source,current) or current.st_nlink!=1 or current.st_uid!=os.getuid():
            raise OSError
        with gzip.GzipFile(fileobj=raw) if path.suffix=='.gz' else raw as data:
            yield data


# The bridge asks for readings and then diagnostics in the same collection.
# Share only that parse, never raw lines or a persistent offset. Re-open all
# rotations and verify the actual bytes, including gzip CRC, before reuse.
_last = threading.local()


def _unchanged(files, digests):
    if len(files)!=len(digests):return False
    try:
        for path, digest in zip(files,digests):
            with _open_log(path) as data:
                h = hashlib.sha256()
                while block := data.read(131072):
                    h.update(block)
                if h.digest()!=digest:return False
    except (OSError, EOFError, zlib.error):
        return False
    return True


def _scan(log, stamp, *, remember=False):
    saved = getattr(_last,'scan',None)
    _last.scan = None
    rows, conflicts = {}, set()
    digests = []
    partial = found = False
    try:
        files = _files(Path(log))
    except OSError:
        return [], False, True
    if not remember and saved and saved[:2]==(log,stamp) and _unchanged(files,saved[2]):
        return saved[3]
    for path in files:
        try:
            with _open_log(path) as data:
                found = True
                h = hashlib.sha256()
                while line := data.readline(8193):
                    if len(line) > 8192:
                        partial = True
                        remember = False
                        while line and not line.endswith(b'\n'):
                            line = data.readline(8193)
                        continue
                    if remember:h.update(line)
                    try:
                        rec = _parse(line.decode().rstrip('\r\n'), stamp)
                    except (ValueError, OverflowError, OSError):
                        partial = True
                        continue
                    if not rec:
                        continue
                    key = rec[:2]
                    if key in rows and rows[key] != rec:
                        partial = True
                        conflicts.add(key)
                    else:
                        rows[key] = rec
                digests.append(h.digest())
        except (OSError, EOFError, zlib.error):
            remember = False
            partial = True
    result = [rows[k] for k in sorted(rows) if k not in conflicts], found, partial
    if remember and len(rows)<=65536:
        _last.scan = log,stamp,digests,result
    return result


def readings(log, stamp):
    """Sorted, unique live observations. reset is a truncated estimate, not an exact epoch."""
    return [(r[0],r[2],r[5]) for r in _scan(log,stamp,remember=True)[0] if r[1]=='CHECK']


def _schema(c):
    c.execute('''create table if not exists signal_monitor(
        t integer, kind text, used real, remaining real, oauth_remaining real,
        reset integer, resolution integer, credits integer, credits_after integer,
        used_after real, code text, available_at integer, primary key(t,kind)) without rowid''')
    # bridge.init rejects views and triggers on every reopen.
    for table in ('signal_attempt', 'signal_lifecycle'):
        c.execute('create table if not exists '+table+'('+obs.SCHEMA+', available_at integer, primary key(uid))')
    c.execute('create table if not exists signal_meta(k text primary key,v)')
    c.execute('''create table if not exists signal_daily(
        id text primary key, profile text, day_utc text, metric text, model text, provider text,
        role text, aux text, outcome text, failure text, token_type text, ttft text, route text,
        provider_kind text, model_tag text, from_provider text, to_provider text, cause text,
        waste_reason text, tokens_bucket text, api_calls_bucket text, peak_fill text, window_bucket text,
        limit_hit text, context_fill text, compression_trigger text, compression_failure text,
        issue text, friction text, value integer, available_at integer)''')


@contextmanager
def _source(path, table):
    # The two dedicated stores use rollback journals. Do not create WAL sidecars on a source.
    obs.private(path)
    if any(os.path.lexists(str(path)+s) for s in ('-wal','-shm','-journal')):
        raise OSError
    with closing(sqlite3.connect(path.as_uri()+'?mode=ro', uri=True, timeout=.15)) as db:
        db.execute('pragma query_only=on')
        db.execute('pragma trusted_schema=off')
        db.execute('begin')
        if not db.execute("select 1 from sqlite_master where type='table' and name=?",(table,)).fetchone():
            raise ValueError
        yield db


def _hooks(c, root, stamp, floor=0, useful=0):
    path = root / obs.FILE
    if path.is_symlink():
        raise OSError
    if not path.exists():
        return 'sem registros de hooks', False
    obs.private(root, True)
    with _source(path, 'observations') as db:
        db.row_factory = sqlite3.Row
        generation = db.execute('select generation from spool where id=1').fetchone()
        if not generation or type(generation[0]) is not bytes or len(generation[0])!=16:
            raise ValueError
        anchor = dict(c.execute("select k,v from signal_meta where k in ('obs_seq','obs_generation')"))
        start = anchor.get('obs_seq',0) if generation[0] == anchor.get('obs_generation') else 0
        partial = False
        latest = None
        for r in db.execute('select seq,'+obs.COLUMNS+' from observations where seq>? order by seq',(start,)):
            if not obs.valid(r):
                partial = True
                continue
            if r['received'] >= stamp+1:
                break
            latest = r
            if floor:
                # A post-hook can complete an attempt begun before activation.
                times=[r[k] for k in ('received','pre_received','started','ended') if r[k] is not None]
                retained=r['family'] in ('primary','auxiliary') and r['outcome'] in ('success','stream','completed')
                if min(times)<(useful if retained else floor) or max(times)>=stamp+1:
                    continue
                if r['family'] in ('primary','auxiliary') and r['started'] is None and r['pre_received'] is None:
                    continue
            table = 'signal_attempt' if r['family'] in ('primary','auxiliary') else 'signal_lifecycle'
            c.execute('insert into '+table+'('+obs.COLUMNS+',available_at) values ('+
                      ','.join(':'+k for k in obs.FIELDS)+',:available_at) on conflict(uid) do update set '+
                      ','.join(k+'=excluded.'+k for k in obs.FIELDS+['available_at'])+
                      " where outcome='pending' and excluded.outcome!='pending'",
                      dict(r,available_at=stamp))
        if latest and not partial:
            c.executemany('insert or replace into signal_meta values(?,?)', [('obs_seq',latest['seq']),('obs_generation',generation[0])])
    at, lost = c.execute('select max(received),sum(lost) from (select received,lost from signal_attempt union all select received,lost from signal_lifecycle)').fetchone()
    return ('hooks '+_age(stamp-at) if at else 'sem eventos'), partial or bool(lost)


METRICS = ('hermes.model_attempt.count','hermes.model_route.count','hermes.model_call.count',
           'hermes.model_tokens.sum','hermes.fallback.count','hermes.compression.count',
           'hermes.cache_break.count','hermes.wasted_tokens.count','hermes.task_cost.count',
           'hermes.model_switch.count','hermes.context_peak.count','hermes.model_reply_issue.count',
           'hermes.model_friction.count')
FILL = ('lt_50','50_to_75','75_to_90','90_to_100','gte_100','unknown')
DIMENSIONS = {
    'call_role': ('primary','auxiliary'), 'aux_task': obs.AUX, 'outcome': obs.ENUMS['outcome'],
    'error_class': obs.FAILURES, 'token_type': ('input','output','cache_read','cache_write','reasoning'),
    'ttft_bucket': 'lt_500ms 500ms_to_1s 1s_to_2s 2s_to_5s 5s_to_15s gte_15s not_streamed unknown'.split(),
    'route_class': ('other','portal','unknown','welcome'),
    'provider_kind': ('custom','local','shipped','unresolved'),
}
EXTRA = {
    'from_provider': obs.ENUMS['provider'], 'to_provider': obs.ENUMS['provider'],
    'cause': ('cache_expired','compression','model_switch','provider_reported_miss','system_prompt_rebuild'),
    'reason': ('interrupt','retry','undo'),
    'tokens_bucket': 'lt_2k 2k_to_10k 10k_to_50k 50k_to_200k 200k_to_1m gte_1m unknown'.split(),
    'api_calls_bucket': '0 1 2 3_to_5 6_to_10 11_to_25 26_to_50 51_to_100 gte_101'.split(),
    'peak_fill_bucket': FILL, 'window_bucket': 'lt_32k 32k_to_128k 128k_to_256k 256k_to_1m gte_1m unknown'.split(),
    'limit_hit': ('no','yes'), 'context_fill_bucket': FILL, 'trigger': ('auto','manual','overflow'),
    'failure_class': ('attempt_superseded empty_post_handoff_window explicit_interrupt insufficient_messages '
                      'lock_contended no_compressible_window snapshot_stale aux_model_fallback commit_fence_cancelled '
                      'empty_transcript exception feasibility_skip no_progress none pool_saturated rollback '
                      'session_split_failed stall_deterministic_fallback stall_interrupted summary_auth_failure '
                      'summary_empty_content_failure summary_generation_aborted summary_generation_failed '
                      'summary_network_failure summary_overload_degraded summary_overload_failure '
                      'summary_truncated_failure unknown would_grow').split(),
    'issue': ('empty','none','reasoning_only','refusal','truncated_length'),
    'signal': ('interrupt','quick_abandon','retry','switch_away','undo'),
}


def _daily(c, home, key, stamp):
    """Read local daily aggregates only. No SDK, outbox, consent change or sending."""
    path = home/'telemetry/shared_metrics/metrics.sqlite3'
    if any(p.is_symlink() for p in (home,path.parent.parent,path.parent,path)):
        raise OSError
    if not path.exists():
        return False
    profile = hmac.digest(key, str(home).encode(), 'sha256').hex()[:32]
    until = dt.datetime.fromtimestamp(stamp,dt.timezone.utc).date()
    totals = Counter()
    partial = False
    fields = ','.join("json_extract(dimensions_json,'$."+k+"')" for k in ['model','provider',*DIMENSIONS,*EXTRA])
    sql = ('select period_start,metric_name,value,'+fields+' from counter_aggregates where metric_name in ('+
           ','.join('?' for _ in METRICS)+') and length(dimensions_json)<=4096 and json_valid(dimensions_json)')
    with _source(path, 'counter_aggregates') as db:
        for day,metric,value,model,provider,*dims in db.execute(sql, METRICS):
            try:
                date = dt.date.fromisoformat(day)
                if date > until or date.isoformat()!=day or obs.count(value) is None:
                    raise ValueError
            except (TypeError,ValueError):
                partial = True
                continue
            axes = tuple(obs.label(v,allowed) for v,allowed in zip(dims,DIMENSIONS.values()))
            extra = tuple(obs.label(v,allowed) for v,allowed in zip(dims[len(DIMENSIONS):],EXTRA.values()))
            tag = hmac.digest(key,model.encode(),'sha256').hex()[:32] if type(model) is str and model else None
            group = (profile, day, metric, obs.public_model(model), obs.label(provider,obs.ENUMS['provider']), *axes,tag,*extra)
            totals[group] += value
    for group,value in totals.items():
        if obs.count(value) is None:
            partial = True
            continue
        uid = hmac.digest(key,repr(group).encode(),'sha256').hex()[:32]
        c.execute('insert into signal_daily values('+','.join('?' for _ in range(len(group)+3))+') on conflict(id) do update set '
                  'value=excluded.value, available_at=excluded.available_at where signal_daily.value!=excluded.value',
                  (uid,*group,value,stamp))
    return partial


def capture(c, root, stamp):
    """Use the caller's connection/transaction. Never commit, open the bridge or write a source."""
    root = Path(root).absolute()
    home = root.parents[2] if root.parts[-3:]==('.local','state','hermes-pace') else None
    log = home/'Desktop'/LOG_NAME if home else root/LOG_NAME
    _schema(c)
    row=(c.execute("select v from pace_meta where k='epoch'").fetchone()
         if c.execute("select 1 from sqlite_master where type='table' and name='pace_meta'").fetchone() else None)
    floor=max(row[0]+1,stamp-7*86400) if row else 0
    records, found, partial = _scan(log,stamp)
    c.executemany('insert or ignore into signal_monitor values(?,?,?,?,?,?,?,?,?,?,?,?)',
                  (r+(stamp,) for r in records if r[0]>=floor))
    try:
        hooks, incomplete = _hooks(c,root,stamp,floor,max(row[0]+1,stamp-90*86400) if row else 0)
        partial |= incomplete
    except (sqlite3.Error,OSError,ValueError,TypeError):
        hooks, partial = 'hooks indisponíveis', True
    # Daily totals lack event provenance; never feed them into V2.
    if home and not floor:
        base = home/'.hermes'
        profiles = base/'profiles'
        try:
            if base.is_symlink() or profiles.is_symlink():
                raise OSError
            homes = [base] + [profiles/n for n in ('paulo','clovis','matias','denis')]
            c.execute("insert or ignore into signal_meta values('metric_key',randomblob(32))")
            key = c.execute("select v from signal_meta where k='metric_key'").fetchone()[0]
            for profile in homes:
                try:
                    partial |= _daily(c,profile,key,stamp)
                except (OSError,sqlite3.Error,ValueError,TypeError):
                    partial = True
        except OSError:
            partial = True
    check = c.execute("select t,credits from signal_monitor where kind='CHECK' and t<=? order by t desc limit 1", (stamp,)).fetchone()
    last = c.execute("select kind from signal_monitor where kind in ('CHECK','HALTED','HALTED_LATCHED','ERROR','CONSUMED_VERIFIED','POST_UNCERTAIN','CONSUME_INCONCLUSIVE') and t<=? order by t desc,kind desc limit 1", (stamp,)).fetchone()
    state = 'sem log' if not found else 'sem leitura' if not check else _age(stamp-check[0])
    if found and last and last[0] != 'CHECK':
        state += ' · '+{'ERROR':'falha','HALTED':'pausado','HALTED_LATCHED':'pausado',
                       'CONSUMED_VERIFIED':'reset confirmado'}.get(last[0],'reset incerto')
    elif found and check and check[1] is not None:
        state += f' · {check[1]} '+('crédito' if check[1]==1 else 'créditos')+' na leitura'
    return 'Auto Reset '+state+' · '+hooks+(' · parcial' if partial else '')