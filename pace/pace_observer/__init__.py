"""Optional Hermes observer. No network, no tool hooks, no request or response bodies."""
from contextlib import closing
import contextvars
import hmac
import queue
import math
import os
from pathlib import Path
import re
import sqlite3
import stat
import threading
import time

ROOT = Path.home() / '.local/state/hermes-pace'
FILE = 'observer-v4.db'
# Bound the backlog even if storage stalls. The hook never waits for a writer.
CAPACITY = 512
HOOKS = ('pre_api_request', 'post_api_request', 'api_request_error',
         'pre_auxiliary_call', 'post_auxiliary_call',
         'subagent_start', 'subagent_stop', 'on_session_end')
FAILURES = 'auth auth_permanent billing rate_limit upstream_rate_limit upstream_blocked region_blocked overloaded server_error timeout ssl_cert_verification context_overflow payload_too_large image_too_large image_corrupt model_not_found provider_policy_blocked data_policy_denied content_policy_blocked guardrail_blocked model_entitlement incomplete_response format_error role_alternation invalid_encrypted_content multimodal_tool_content_unsupported reasoning_mandatory reasoning_configuration thinking_signature long_context_tier oauth_long_context_beta_forbidden llama_cpp_grammar_pattern unknown none invalid_response'.split()
AUX = ('vision compression approval mcp title_generation review memory_query_rewrite '
       'tts_audio_tags voice_chat triage_specifier kanban_decomposer profile_describer '
       'curator group_router titling moa moa_advisor moa_aggregator cache_warm plugin_fork '
       'plugin_side_question background_review iteration_summary summary none').split()
ENUMS = {
    'kind': HOOKS,
    'family': ('primary', 'auxiliary', 'turn', 'child'),
    'provider': 'openai-codex openai anthropic nous openrouter google gemini deepseek xai ollama mistral github-copilot groq custom'.split(),
    'platform': 'cli cron desktop gateway api_server gateway_api tui python acp subagent web telegram discord slack'.split(),
    'mode': 'codex_responses responses chat_completions anthropic_messages anthropic messages bedrock_converse'.split(),
    'outcome': 'pending success stream failed completed cancelled interrupted timed_out blocked skipped stopped error unknown'.split(),
    'aux': AUX, 'failure': FAILURES,
    'finish': 'stop length content_filter end_turn max_tokens refusal incomplete completed cancelled error'.split(),
}
# Only public model families with constrained version/suffixes. Never pass through an arbitrary label.
MODEL = re.compile(r'(?:gpt-[1-9](?:\.\d{1,2})?|o[1-9]|claude-(?:opus|sonnet|haiku)-[1-9](?:-\d{1,2})?|gemini-\d(?:\.\d)?|deepseek-[vr]\d(?:\.\d)?|grok-\d(?:\.\d)?)'
                   r'(?:-(?:codex|mini|pro|flash|lite|nano|astra|sol|terra|luna|900k|turbo|spark|high|max|preview|chat|latest|\d{4}-\d\d-\d\d)){0,4}')
TAGS = 'uid receipt grp profile sid turn task req parent parent_turn child_agent parent_agent model_tag response_tag'.split()
MEASURES = 'received pre_received started ended duration first_chunk failure_reset'.split()
COUNTS = ('ordinal retry retries status approx messages request_chars response_chars max_tokens context '
          'attempts duration_ms inp outp rd wr reason prompt total requests wr5m wr1h wr30m wr12h lost').split()
FLAGS = 'streaming retryable failed completed interrupted'.split()
TEXT = TAGS + list(ENUMS) + ['model', 'response_model']
FIELDS = TEXT + MEASURES + COUNTS + FLAGS
COLUMNS = ','.join(FIELDS)
SCHEMA = ','.join(f'{k} text' for k in TEXT) + ',' + ','.join(f'{k} real' for k in MEASURES) + ',' + ','.join(f'{k} integer' for k in COUNTS + FLAGS)


def public_model(v):
    return v if type(v) is str and len(v) <= 64 and MODEL.fullmatch(v) else None


def label(v, choices):
    if v is None or type(v) is str and not v:
        return None
    return v if type(v) is str and len(v) <= 80 and v in choices else 'other'


def numeric(v):
    return v if type(v) in (int, float) and 0 <= v < 2**53 and math.isfinite(v) else None


def count(v):
    return v if type(v) is int and 0 <= v < 2**53 else None


def valid(d):
    """Validate even the private spool at the consumer boundary."""
    return (d['kind'] in HOOKS and d['uid'] and d['profile'] and d['received']
            and all(d[k] is None or type(d[k]) is str and re.fullmatch('[0-9a-f]{32}', d[k]) for k in TAGS)
            and all(d[k] is None or d[k] in (*values, 'other') for k, values in ENUMS.items())
            and all(d[k] is None or public_model(d[k]) for k in ('model', 'response_model'))
            and all(d[k] is None or numeric(d[k]) is not None for k in MEASURES)
            and all(d[k] is None or count(d[k]) is not None for k in COUNTS)
            and all(d[k] in (None, 0, 1) for k in FLAGS))


def event(kind, x, salt, profile='default'):
    """Project known fields only. The input dict itself never reaches storage or a queue."""
    def tag(namespace, value):
        if type(value) is str and 0 < len(value) <= 1024:
            data = '\0'.join((profile, namespace, value)).encode()
            return hmac.digest(salt, data, 'sha256').hex()[:32]

    if kind not in HOOKS:
        raise ValueError
    child = kind.startswith('subagent_')
    turn = kind == 'on_session_end'
    aux = kind.endswith('auxiliary_call')
    pre = kind.startswith('pre_')
    family = 'child' if child else 'turn' if turn else 'auxiliary' if aux else 'primary'
    now = time.time()
    d = dict.fromkeys(FIELDS)
    d.update(kind=kind, family=family, received=now, pre_received=now if pre else None,
             profile=tag('profile', profile), sid=tag('sid', x.get('child_session_id' if child else 'session_id')),
             parent=tag('sid', x.get('parent_session_id')), parent_turn=tag('turn', x.get('parent_turn_id')),
             child_agent=tag('agent', x.get('child_subagent_id')), parent_agent=tag('agent', x.get('parent_subagent_id')),
             turn=tag('turn', x.get('turn_id')), task=tag('task', x.get('task_id')), req=tag('req', x.get('api_request_id')),
             model_tag=tag('model', x.get('model')), response_tag=tag('model', x.get('response_model')),
             model=public_model(x.get('model')), response_model=public_model(x.get('response_model')))
    for key, src in [('provider','provider'), ('platform','platform'), ('mode','api_mode'),
                     ('aux','aux_task'), ('finish','finish_reason'),
                     ('failure','failure_class' if turn else 'error_class' if aux else 'reason')]:
        d[key] = label(x.get(src), ENUMS[key])
    for key, src in [('started','started_at'), ('ended','ended_at'), ('duration','api_duration'),
                     ('first_chunk','first_chunk_at'), ('failure_reset','failure_resets_at')]:
        d[key] = numeric(x.get(src))
    for key, src in [('ordinal','api_call_count'), ('retry','retry_count'), ('retries','max_retries'),
                     ('approx','approx_input_tokens'), ('messages','message_count'), ('request_chars','request_char_count'),
                     ('response_chars','assistant_content_chars'), ('context','context_length'), ('max_tokens','max_tokens'),
                     ('duration_ms','duration_ms'), ('attempts','failure_attempts')]:
        d[key] = count(x.get(src))
    status = count(x.get('status_code'))
    d['status'] = status if status and 100 <= status <= 599 else None
    for key in FLAGS:
        value = x.get('failure_retryable' if turn and key == 'retryable' else key)
        d[key] = int(value) if type(value) is bool else None
    if child:
        d['outcome'] = label(x.get('child_status'), ENUMS['outcome']) if kind == 'subagent_stop' else 'pending'
    elif turn:
        d['outcome'] = 'interrupted' if d['interrupted'] else 'failed' if d['failed'] else 'completed' if d['completed'] else 'unknown'
    elif pre:
        d['outcome'] = 'pending'
    elif aux and x.get('outcome') == 'cancelled':
        d['outcome'] = 'cancelled'
    elif kind == 'api_request_error' or aux and (x.get('error_type') is not None or x.get('outcome') == 'failed' or d['failure'] not in (None,'none')):
        d['outcome'] = 'failed'
    else:
        d['outcome'] = 'stream' if aux and d['streaming'] else 'success'
    if family in ('primary','auxiliary') and d['outcome'] in ('failed','success'):
        d['failed'] = int(d['outcome'] == 'failed')
    if d['outcome'] in ('stream','failed','cancelled'):
        d['response_chars'] = None  # auxiliary adapter placeholder, not a measurement
    usage = x.get('usage')
    if type(usage) is dict and kind in ('post_api_request', 'post_auxiliary_call'):
        for key, src in zip(('inp','outp','rd','wr','reason','prompt','total','requests'),
                            ('input_tokens','output_tokens','cache_read_tokens','cache_write_tokens',
                             'reasoning_tokens','prompt_tokens','total_tokens','request_count')):
            d[key] = count(usage.get(src))
        tiers = usage.get('cache_write_by_ttl')
        if type(tiers) in (tuple, list) and len(tiers) <= 4:
            for pair in tiers:
                if type(pair) in (tuple, list) and len(pair) == 2 and type(pair[0]) is str and pair[0] in ('5m','1h','30m','12h'):
                    d['wr'+pair[0]] = count(pair[1])
    # The main loop can reuse request ID, clock AND retry index across a failover.
    # Never match only by ordinal. A different end time is a different receipt.
    if d['started'] is not None and (d['req'] or aux or d['turn'] and d['ordinal'] is not None):
        # Some auxiliary callers provide neither a request nor a turn ID. They do share
        # the attempt's exact float timestamp and base fields across both hook phases.
        anchor = d['req'] or (d['turn'], d['task'], d['ordinal'], d['aux'], d['model_tag'])
        d['grp'] = tag('group', repr((family, d['sid'], anchor, float(d['started']))))
    if not pre and (d['grp'] or turn and d['turn'] or child and d['sid']):
        d['receipt'] = tag('receipt', repr((kind,d['grp'],d['turn'],d['sid'],d['parent_turn'],d['retry'],
                                          d['ended'],d['provider'],d['model_tag'],d['outcome'],d['duration_ms'])))
    d['uid'] = d['receipt'] or os.urandom(16).hex()
    return d


def private(path, directory=False):
    s = path.lstat()
    safe = stat.S_ISDIR(s.st_mode) if directory else stat.S_ISREG(s.st_mode) and s.st_nlink == 1
    if not safe or s.st_uid != os.getuid() or s.st_mode & 0o077:
        raise PermissionError


def _guard(path):
    private(path.parent, True)
    if path.parent.resolve() != path.parent:
        raise PermissionError
    if os.path.lexists(path):
        private(path)
    for suffix in ('-wal','-shm','-journal'):
        side = Path(str(path)+suffix)
        if os.path.lexists(side):
            if suffix != '-journal':
                raise PermissionError
            try:
                private(side)
            except FileNotFoundError:  # another writer committed
                pass


def prepare(root):
    path = root / FILE
    _guard(path)
    salt = root / 'observer.salt'
    if not os.path.lexists(salt):
        if path.exists() and path.stat().st_size:
            raise PermissionError  # never silently change the identity domain
        try:
            with os.fdopen(os.open(salt, os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW, 0o600), 'wb') as f:
                f.write(os.urandom(32))
        except FileExistsError:
            pass
    private(salt)
    for _ in range(5):  # another profile may have just created the salt
        with os.fdopen(os.open(salt, os.O_RDONLY|os.O_NOFOLLOW), 'rb') as f:
            key = f.read(33)
        if key:
            break
        time.sleep(.01)
    if len(key) != 32:
        raise ValueError
    try:
        os.close(os.open(path, os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW, 0o600))
    except FileExistsError:
        pass
    private(path)
    with closing(sqlite3.connect(path.as_uri()+'?mode=rw', uri=True, timeout=1)) as c, c:
        c.execute('pragma trusted_schema=off')
        c.execute('begin immediate')
        tables = set(c.execute("select type,name from sqlite_master where type!='index' and name not like 'sqlite_%'"))
        if tables and tables != {('table','observations'),('table','spool')}:
            raise ValueError
        if tables and [col[1] for col in c.execute('pragma table_info(observations)')] != ['seq', *FIELDS]:
            raise ValueError
        c.execute('create table if not exists spool(id integer primary key, generation blob)')
        c.execute('insert or ignore into spool values(1,randomblob(16))')
        c.execute('create table if not exists observations(seq integer primary key autoincrement,'+SCHEMA+', unique(uid), unique(receipt))')
        c.execute('create index if not exists obs_group on observations(grp, seq)')
        c.execute('create index if not exists obs_age on observations(received)')
    return key


def expire(root, epoch, stamp):
    """Only the observer's staging queue, never the Hermes sessions or the 90-day ledger."""
    if type(epoch) is not int or type(stamp) is not int or not 0 < epoch <= stamp:
        raise ValueError('invalid observation scope')
    path = root / FILE
    if not os.path.lexists(path):
        return 0
    _guard(path)
    with closing(sqlite3.connect(path.as_uri()+'?mode=rw', uri=True, timeout=1)) as c, c:
        c.execute('pragma trusted_schema=off')
        c.execute('pragma secure_delete=on')
        c.execute('begin immediate')
        if set(c.execute("select type,name from sqlite_master where type!='index' and name not like 'sqlite_%'")) != {('table','observations'),('table','spool')}:
            raise ValueError('unexpected spool')
        if [col[1] for col in c.execute('pragma table_info(observations)')] != ['seq', *FIELDS]:
            raise ValueError('unexpected observation fields')
        return c.execute('delete from observations where received < ? or pre_received < ? or started < ?',
                         (max(epoch,stamp-7*86400),epoch,epoch)).rowcount


def record(path, batch, lost):
    _guard(path)
    with closing(sqlite3.connect(path.as_uri()+'?mode=rw', uri=True, timeout=1)) as c, c:
        c.row_factory = sqlite3.Row
        c.execute('pragma trusted_schema=off')
        c.execute('begin immediate')
        c.execute('pragma secure_delete=on')
        c.execute('delete from observations where received < ?', (time.time()-7*86400,))
        for row in batch:
            if _insert(c, dict(row,lost=lost)):
                lost = 0
    return lost


def _insert(c, row):
    if row['receipt'] and c.execute('select 1 from observations where receipt=?', (row['receipt'],)).fetchone():
        return False
    if row['grp']:
        prev = c.execute('select '+COLUMNS+' from observations where grp=? order by seq desc limit 1', (row['grp'],)).fetchone()
        if (prev and prev['outcome'] == 'pending' and all(row[k] is None or prev[k] in (None, row[k])
                for k in ('retry','provider','model_tag'))):
            if row['outcome'] == 'pending':
                return False
            row['uid'] = prev['uid']
            row['lost'] += prev['lost']
            for key in FIELDS:
                if row[key] is None:
                    row[key] = prev[key]
    if not valid(row):
        raise ValueError
    # REPLACE only the pending pre-event. A new seq makes the completion visible to incremental readers.
    c.execute('insert or replace into observations('+COLUMNS+') values('+','.join(':'+k for k in FIELDS)+')', row)
    return True


class _Sink:
    """One short FIFO per registration. No provider objects, events or kwargs in it."""
    def __init__(self, path):
        self.path = path
        self.queue = queue.Queue(CAPACITY)
        self.stopped = threading.Event()
        self.lock = threading.Lock()
        self.dropped = 0
        self.worker = threading.Thread(target=contextvars.Context().run, args=(self.write,),
                                       name='pace-observer', daemon=True)
        self.worker.start()

    def miss(self):
        with self.lock:
            self.dropped += 1

    def offer(self, row):
        if not self.stopped.is_set():
            self.queue.put_nowait(row)

    def write(self):
        lost = 0
        while True:
            first = self.queue.get()
            if first is None:
                self.queue.task_done()
                return
            batch = [first]
            while len(batch) < 32:
                try:
                    row = self.queue.get_nowait()
                except queue.Empty:
                    break
                if row is None:
                    self.queue.task_done()
                    break
                batch.append(row)
            try:
                with self.lock:
                    lost += self.dropped
                    self.dropped = 0
                for attempt in range(3):
                    try:
                        lost = record(self.path, batch, lost)
                        break
                    except sqlite3.OperationalError as exc:
                        if attempt == 2 or getattr(exc,'sqlite_errorcode',0) not in (5,6):
                            raise
                        time.sleep(.02)
            except Exception:
                lost += len(batch)
            finally:
                for _ in batch:
                    self.queue.task_done()
            if self.stopped.is_set() and self.queue.empty():
                return

    def close(self):
        if not self.stopped.is_set():
            self.stopped.set()
            try:
                self.queue.put_nowait(None)
            except queue.Full:
                pass  # the worker checks stopped after it drains the queue
            self.worker.join(timeout=.5)


def register(ctx):
    root = ROOT
    try:
        from hermes_constants import get_hermes_home
    except ImportError:
        home = Path(os.environ.get('HERMES_HOME', Path.home()/'.hermes'))
    else:
        home = get_hermes_home()
    try:
        profile = str(home.absolute())
        salt = prepare(root)
        sink = _Sink(root / FILE)
    except (OSError, ValueError, sqlite3.Error):
        return

    def callback(name):
        # Hermes PluginDispatchMixin._hook_callback_kwargs filters at source for a
        # narrow signature. In particular no error text, request/response or tool data.
        def receive(*, session_id=None, task_id=None, turn_id=None, api_request_id=None,
                    child_session_id=None, parent_session_id=None, parent_turn_id=None,
                    child_subagent_id=None, parent_subagent_id=None, child_status=None,
                    model=None, response_model=None, provider=None, platform=None, api_mode=None,
                    aux_task=None, finish_reason=None, failure_class=None, error_class=None,
                    reason=None, error_type=None, outcome=None, started_at=None, ended_at=None,
                    api_duration=None, first_chunk_at=None, failure_resets_at=None,
                    api_call_count=None, retry_count=None, max_retries=None, approx_input_tokens=None,
                    message_count=None, request_char_count=None, assistant_content_chars=None,
                    context_length=None, max_tokens=None, duration_ms=None, failure_attempts=None,
                    status_code=None, streaming=None, retryable=None, failure_retryable=None,
                    failed=None, completed=None, interrupted=None, usage=None):
            try:
                sink.offer(event(name, locals(), salt, profile))
            except Exception:
                sink.miss()
        return receive

    try:
        ctx.on_unload(sink.close)
        for name in HOOKS:
            ctx.register_hook(name, callback(name))
    except Exception:
        sink.close()
        raise