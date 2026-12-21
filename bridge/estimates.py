"""Claude weekly v1 and read-only interval estimates. No account access."""
import sqlite3
from bisect import bisect_left
from collections import deque
from dataclasses import dataclass, field
from itertools import chain
from math import fsum


# Standard USD per million: uncached input, output (includes thinking),
# read, 5m write, 1h write. Never derive a category from a generic factor.
# https://platform.claude.com/docs/en/about-claude/pricing (2026-12-18)
_RATES = {}
for _models, _prices in [
    ('fable-5-2 mythos-5-2', (8,40,.20,10,16)),
    ('fable-5-1 mythos-5-1', (10,50,.25,12.5,20)),
    ('fable-5 mythos-5', (10,50,1,12.5,20)),
    ('opus-5-5', (4,20,.20,5,8)),
    ('sonnet-5-5', (2,10,.10,2.5,4)),
    ('haiku-5-5', (.10,.50,.01,.125,.20)),
    ('opus-5 opus-4-8 opus-4-7 opus-4-6 opus-4-5', (5,25,.50,6.25,10)),
    ('opus-4-1 opus-4', (15,75,1.50,18.75,30)),
    ('sonnet-5', (2,10,.20,2.5,4)),
    ('sonnet-4-6 sonnet-4-5 sonnet-4', (3,15,.30,3.75,6)),
    ('haiku-4-5', (1,5,.10,1.25,2)),
]:
    for _name in _models.split():
        _RATES['claude-'+_name]=_prices

_ALIASES={m:m for m in _RATES}
for _model in _RATES:
    if _model.count('-')==3:
        _ALIASES['.'.join(_model.rsplit('-',1))]=_model
for _model,_date in [('opus-4','20250514'),('sonnet-4','20250514'),('opus-4-1','20250805'),
                     ('sonnet-4-5','20250929'),('haiku-4-5','20251001'),('opus-4-5','20251101')]:
    _ALIASES['claude-'+_model+'-'+_date]='claude-'+_model
for _family in ('opus','sonnet'):
    for _tail in ('-0','.0'):
        _ALIASES['claude-'+_family+'-4'+_tail]='claude-'+_family+'-4'


def canonical(model):
    if isinstance(model,str):return _ALIASES.get(model.removeprefix('anthropic/'))


def _cost(model,inp,rd,outp,wr,*,calls=1,ttl=None,reason=None):
    name=canonical(model)
    if not name or any(type(v) is not int or v<0 for v in (inp,rd,outp,wr,calls)) or not calls:
        return None
    if reason is not None and (type(reason) is not int or not 0<=reason<=outp):return None
    prices=_RATES[name]
    if name=='claude-haiku-5-5' and inp+wr+rd>100000:
        if calls!=1:return None   # Can't identify the tier of each request.
        prices=(.50,2.50,.05,.625,1)
    i,o,r,w5,w60=prices
    if wr and ttl not in ('5m','1h'):return None
    return (i*inp+o*outp+r*rd+wr*(w5 if ttl=='5m' else w60))/1e6


def schema(c):
    # No private names/URLs, no duplication of the token ledger. This proof
    # binds the allowlisted raw model to its row BEFORE lossy display filters.
    c.executescript("""
        create table if not exists claude_rows(id integer primary key,route text,model text,first_at integer);
        create index if not exists claude_route on claude_rows(route);
        create table if not exists claude_gaps(t integer primary key);
    """)


def policy(c):
    options=dict(c.execute("select k,v from pace_meta where k in ('native_only','write_ttl')"))
    return options.get('native_only')==1,options.get('write_ttl')


def configure(root,confirm,ttl):
    import sqlite3
    from contextlib import closing
    from bridge import private
    if (not root.is_absolute() or root.resolve()!=root or type(confirm) is not bool or
            ttl not in (None,'5m','1h') or not (confirm or ttl)):raise ValueError
    private(root,True)
    db=root/'pace.db'
    private(db)
    for suffix in ('-wal','-shm','-journal'):
        side=root/('pace.db'+suffix)
        if side.exists() or side.is_symlink():private(side)
    with closing(sqlite3.connect(db.as_uri()+'?mode=rw',uri=True,timeout=2)) as c,c:
        c.execute('pragma trusted_schema=off')
        c.execute('begin immediate')
        if c.execute("select 1 from sqlite_master where type in ('trigger','view')").fetchone():raise ValueError
        meta=dict(c.execute("select k,v from pace_meta where k in ('format','provider','epoch','last_good')"))
        if meta!={'format':'pace-public-v2','provider':'anthropic'}:raise ValueError
        if c.execute('select 1 from ledger union all select 1 from samples limit 1').fetchone():raise ValueError
        old=policy(c)
        if old!=(False,None) and old!=(confirm,ttl):raise ValueError
        c.executemany('insert or replace into pace_meta values(?,?)',[('native_only',int(confirm)),('write_ttl',ttl)])


def main():
    import argparse, sqlite3, sys
    from pathlib import Path
    sys.path.insert(0,str(Path(__file__).resolve().parent))
    parser=argparse.ArgumentParser(description='Somente antes da primeira sincronização Anthropic.',allow_abbrev=False)
    parser.add_argument('--state',type=Path,required=True)
    parser.add_argument('--confirm-native-subscription',action='store_true',
        help='Confirmo uso exclusivo da assinatura nesta rota nativa, sem API paga ou uso extra.')
    parser.add_argument('--cache-write-ttl',choices=('5m','1h'),help='Hipótese explícita para todas as escritas.')
    args=parser.parse_args()
    try:configure(args.state,args.confirm_native_subscription,args.cache_write_ttl)
    except (OSError,ValueError,sqlite3.Error):
        parser.exit(2,'Opção recusada. Confira o estado Anthropic, opções e marco de sincronização.\n')
    print('Opções de custo registradas. A primeira sincronização ainda é necessária.')


_GAP=900

@dataclass
class _Block:
    left: int
    base: float
    right: int
    used: float
    change: int
    segment: int
    closed: bool = False
    conflict: bool = False
    rows: list = field(default_factory=list)


def _windows(c,low,stamp):
    blocks=[]
    block=previous=None
    segment=0
    for t,u,r in c.execute('select t,u,r from samples where t between ? and ? order by t',(low,stamp)):
        if not (type(t) is int and type(u) in (float,int) and 0<=u<100 and type(r) is int and t<r<=t+604800):
            previous=None
            continue
        if not previous or r!=previous[2] or u<previous[1]:
            segment+=1
            block=_Block(t,u,t,u,t,segment)
        elif t-previous[0]>_GAP:
            block=_Block(t,u,t,u,t,segment)
        else:
            if u!=previous[1]:block.change=t
            block.right,block.used=t,u
            if t-block.left>=3600:
                block.closed=True
                blocks.append(block)
                block=_Block(t,u,t,u,block.change,segment)
        previous=t,u,r
    if previous and stamp-previous[0]<=_GAP and stamp<previous[2]:blocks.append(block)
    return blocks


def _assign(c,blocks,low,stamp):
    starts=[b.left for b in blocks]
    ends=[b.right if b.closed else stamp for b in blocks]
    overlaps=[0]*(len(blocks)+1)
    ttl=policy(c)[1]
    owners={}
    for row in c.execute("""select l.rowid,l.first_at,l.last_at,l.origin,l.provider,l.model,l.inp,l.rd,
            l.outp,l.wr,l.calls,l.reason,l.id,p.model from ledger l left join claude_rows p
            on p.id=l.rowid and p.route=l.route and p.first_at=l.first_at
            where l.last_at>=? and l.first_at<=?""",(low,stamp)):
        key,first,last,origin,provider,model,inp,rd,outp,wr,calls,reason,sid,raw=row
        if type(first) is not int or type(last) is not int or not low<=first<=last<=stamp:return False
        i=bisect_left(starts,first)-1
        # Even clearly separate providers explain local archive activity,
        # but must never get points or enter the subscription denominator.
        if i>=0 and last<=ends[i]:owners.setdefault(i,set()).add(sid)
        if origin=='outro provedor' and provider!='anthropic':continue
        if i>=0 and last<=ends[i]:
            cost=_cost(raw,inp,rd,outp,wr,calls=calls,reason=reason,ttl=ttl)
            if origin!='assinatura' or provider!='anthropic' or not cost or model!=raw:
                blocks[i].conflict=True
            else:blocks[i].rows.append((key,first,last,cost))
        else:
            # Never split cumulative intervals across two windows.
            overlaps[bisect_left(ends,first)]+=1
            overlaps[bisect_left(starts,last)]-=1
    active=0
    for b,delta in zip(blocks,overlaps):
        active+=delta
        if active:b.conflict=True
    for t,sid in c.execute('''select t,id from archive where n>0 and t between ? and ?
            union all select t,null from claude_gaps where t between ? and ?''',(low,stamp,low,stamp)):
        i=bisect_left(starts,t)-1
        if i>=0 and t<=ends[i] and (not sid or sid not in owners.get(i,())):blocks[i].conflict=True
    return True


class _Fit:
    def __init__(self):
        self.train = deque(maxlen=48)
        self.checks = deque(maxlen=6)

    def scale(self):
        if len(self.train) < 6 or sum(y for x, y in self.train) < 6:
            return None
        return fsum(x*y for x, y in self.train) / fsum(x*x for x, y in self.train)

    def status(self):
        if not self.scale():
            return 'coletando'
        total = sum(y for err,y,active in self.checks)
        if sum(active for err,y,active in self.checks)<3 or total<2:
            return 'validando'
        # Exigir erro médio <= 1 pp, ganho sobre prever zero e sem ruptura recente.
        error = fsum(err for err,y,active in self.checks)
        if error > len(self.checks) or error >= total or self.checks[-1][0] > 1.5:
            return 'divergência'
        return 'calibrado'

    def observe(self, x, y):
        rate = self.scale()
        if rate and (x or y):
            self.checks.append((abs(rate*x-y),y,bool(x)))
        # Do not absorb a large, unexplained jump as the new normal.
        if x and (not rate or abs(rate*x-y)<=1):
            self.train.append((x,y))


def _infer(blocks, meta, stamp):
    fit = _Fit()
    changes = []
    carry = 0
    end = segment = None
    for b in blocks:
        if b.segment!=segment:
            fit=_Fit()
            segment=b.segment
            carry=0
        if b.left != end or b.change >= b.left:
            carry = 0
        end = b.right
        if b.conflict:
            carry = 0
            if not b.closed or b.right==blocks[-1].left:
                meta['status'] = 'dados parciais'
            continue
        status = fit.status()
        rate = fit.scale()
        y = b.used-b.base
        x = fsum(row[3] for row in b.rows)
        if y and not x:
            status='divergência'
        if status == 'calibrado':
            # Confrontar só o trecho já medido. O restante é projeção até stamp.
            measured = rate*fsum(cost for _, _, last, cost in b.rows if last <= b.right)
            tail = rate*fsum(cost for _, first, _, cost in b.rows if first > b.right)
            if (abs(measured-y) > 1+1e-9 or (y and not measured) or tail > 100-b.used
                    or any(first <= b.right < last for _, first, last, _ in b.rows)):
                status = 'divergência'
                carry = 0
            else:
                # Uma leitura repetida não apaga os incrementos subinteiros.
                # Nova marca inteira ancora de novo, sem imputar uso anterior.
                carry += rate*fsum(cost for _, first, last, cost in b.rows if b.change < first and last <= b.right)
                if carry >= 1 or carry+tail >= 100-b.used or rate*x >= 100-b.base:
                    status = 'divergência'
                else:
                    changes.extend((rate*cost, key) for key, _, _, cost in b.rows)
                    if not b.closed and (carry or tail):
                        meta.update(estimate=round(100-b.used-carry-tail, 6), estimated_at=stamp)
        else:
            carry = 0
        if b.closed:
            fit.observe(x,y)
        elif meta['status']!='dados parciais' or x or y or carry:
            meta['status']=status
    return changes


def update(c,epoch,stamp):
    """Runs inside the same transaction as capture/prune, never reads a profile."""
    if type(epoch) is not int or type(stamp) is not int or not 0<epoch<=stamp:raise ValueError
    low=max(epoch+1,stamp-90*86400)
    observed=c.execute('select max(t) from samples where t between ? and ?',(low,stamp)).fetchone()[0]
    meta=dict(provider='anthropic',cost_model='claude-v1',attempts=0,observed=0,
              estimate=None,estimated_at=0,status='coletando')
    c.execute('update ledger set pp=null where pp is not null')
    if c.execute('select 1 from coverage where not ok or t<>? limit 1',(stamp,)).fetchone():
        c.execute('insert or ignore into claude_gaps values(?)',(stamp,))
        meta['status']='dados parciais'
        return meta
    if not observed:
        if c.execute("select 1 from ledger where origin='não confirmado' limit 1").fetchone():
            meta['status']='dados parciais'
        return meta
    blocks=_windows(c,low,stamp)
    if not blocks or blocks[-1].closed:meta['status']='dados parciais'
    if blocks:
        if not _assign(c,blocks,low,stamp):
            meta['status']='dados parciais'
            return meta
        c.executemany('update ledger set pp=? where rowid=? and origin=\'assinatura\'',_infer(blocks,meta,stamp))
    return meta


# Separate from Claude weekly: never persist a fit or mutate ledger.pp. All
# inputs, including the private row keys, belong to the caller's read snapshot.

def _dot(a, b):
    return fsum(x*y for x,y in zip(a,b))


def _regression(train):
    """Least squares through zero, one cost or up to four counter columns.

    Exact fixed ratios identify only a *bundle*, never independent prices.
    Remember the constraints for prediction. Reject all other ill-conditioned
    systems and non-positive coefficients rather than inventing weights.
    """
    xs, ys = zip(*train)
    columns = list(zip(*xs))
    basis, constraints = [], []
    for i, col in enumerate(columns):
        peak = max(col)
        if not peak:
            constraints.append((i, 1, i, 0))  # must remain zero
            continue
        for j in basis:
            ref = max(columns[j])
            if all(x*ref == z*peak for x,z in zip(col, columns[j])):
                constraints.append((i, ref, j, peak))
                break
        else:
            basis.append(i)
    if not basis or len(train) < 2*len(basis):
        return None
    # Normalize only to condition the small normal equations. A single
    # predictor uses the same sum(x*y)/sum(x*x) as the weekly estimator.
    norms = [max(columns[i]) if len(basis)>1 else 1 for i in basis]
    scaled = [[x/n for x in columns[i]] for i,n in zip(basis,norms)]
    matrix = [[_dot(x,z) for z in scaled]+[_dot(x,ys)] for x in scaled]
    for i, pivot in enumerate(matrix):
        if pivot[i] <= 0 or (len(basis)>1 and pivot[i] < 1e-6):
            return None
        matrix[i] = [v/pivot[i] for v in pivot]
        for j, row in enumerate(matrix):
            if i != j:
                matrix[j] = [v-row[i]*z for v,z in zip(row, matrix[i])]
    rates = [row[-1]/n for row,n in zip(matrix,norms)]
    if min(rates) <= 0:
        return None

    def predict(x):
        if any(x[i]*a != x[j]*b for i,a,j,b in constraints):
            return None
        return _dot(rates, (x[i] for i in basis))
    return predict


def _agrees(predicted, actual):
    return (predicted is not None and predicted > 0 and actual > 0
            and abs(predicted-actual) <= min(1, actual/4)+1e-9)


class _Trial:
    """Frozen training prefix, subsequent isolated checks, then publication."""
    def __init__(self):
        self.train = deque(maxlen=48)
        self.predict = None
        self.checks = deque(maxlen=6)

    def ready(self):
        if len(self.checks)<3 or fsum(y for _,y in self.checks)<2:
            return False
        if len({p for p,_ in self.checks})<2 or len({y for _,y in self.checks})<2:
            return False
        mean = fsum(y for _,y in self.train)/len(self.train)
        error = fsum(abs(p-y) for p,y in self.checks)
        return (error+1e-9 < fsum(abs(mean-y) for _,y in self.checks)
                and error < fsum(y for _,y in self.checks))

    def observe(self, x, y):
        if self.predict is None:
            self.train.append((x,y))
            if len(self.train)>=6 and fsum(v for _,v in self.train)>=6:
                self.predict = _regression(self.train)
            return None
        predicted = self.predict(x)
        if not _agrees(predicted, y):
            # Neither absorb an unexplained jump nor reuse it as training.
            self.train.clear()
            self.checks.clear()
            self.predict = None
            return None
        publish = self.ready()
        self.checks.append((predicted,y))
        return predicted if publish else None


def _features(row, claude, ttl):
    _, _, _, _, _, origin, provider, model, operation, route, calls, inp, outp, rd, wr, reason, raw = row
    if origin != 'assinatura' or not isinstance(route,str) or not route:
        return None
    if claude:
        if provider != 'anthropic' or model != raw:
            return None
        cost = _cost(raw, inp, rd, outp, wr, calls=calls, reason=reason, ttl=ttl)
        return ('claude', (cost,)) if cost else None
    # The private route includes session and first_seen. It is not a
    # reusable model identifier. Keep operation and public model distinct.
    import telemetry
    if (provider != 'openai-codex' or not isinstance(model, str) or model=='outro'
            or not model.startswith(('gpt-', 'openai/gpt-', 'o')) or telemetry.label(model) != model
            or operation not in ('principal','voice_chat',*telemetry.AUX)
            or any(type(v) is not int or v<0 for v in (calls,inp,outp,rd,wr,reason))
            or not calls or reason>outp or not (inp or outp or rd or wr)):
        return None
    return ((model,operation), (inp,outp,rd,wr))  # reasoning is already in output


def _evidence(c, claude, low, high):
    native = 'anthropic' if claude else 'openai-codex'
    others = {'openai-codex','openai','openrouter','kimi-coding','kimi-for-coding','anthropic'}-{native}
    proof = ('left join claude_rows p on p.id=l.rowid and p.route=l.route and p.first_at=l.first_at'
             if claude else '')
    raw = 'p.model' if claude else 'null'
    ledger = c.execute(f'''select l.first_at,l.last_at,l.rowid,l.a,l.id,l.origin,l.provider,l.model,
        l.operation,l.route,l.calls,l.inp,l.outp,l.rd,l.wr,l.reason,{raw}
        from ledger l {proof} where l.last_at>? and l.first_at<=?
        order by l.first_at,l.rowid''', (low,high))
    sql = 'select t,a,id from archive where n>0 and t>?1 and t<=?2'
    if claude:
        sql += ' union all select t,null,null from claude_gaps where t>?1 and t<=?2'
    activity = c.execute(sql+' order by 1', (low,high))
    row, event = next(ledger,None), next(activity,None)
    ttl = policy(c)[1] if claude else None
    until = low

    def take(left, right, valid):
        nonlocal row, event, until
        jobs, owners = [], set()
        conflict = not valid or until>left
        while row and row[0]<=right:
            current, row = row, next(ledger,None)
            first,last,key,agent,sid,origin,provider = current[:7]
            if len(owners)>=2048 or len(jobs)>=2048:
                conflict = True
            if origin=='outro provedor' and provider in others:
                if not conflict and left<first<=last<=right:
                    owners.add((agent,sid))
                continue
            # A cumulative row taints *every* interval it touches, even if
            # the first overlap was a reset or an unobserved gap.
            until = max(until,last)
            if not left<first<=last<=right or not sid or not agent:
                conflict = True
            if not conflict:
                feature = _features(current, claude, ttl)
                if not feature:
                    conflict = True
                else:
                    owners.add((agent,sid))
                    jobs.append((key,*feature))
        while event and event[0]<=right:
            if not event[2] or (event[1],event[2]) not in owners:
                conflict = True
            event = next(activity,None)
        return None if conflict else jobs
    return take


def _window_shares(c, provider, epoch, stamp, short, progress):
    import telemetry
    claude = provider=='anthropic'
    # A single interval already shows progress. Without that readout the
    # first possible prediction still needs ten intervals. Claude's shared
    # scale is not an independent model/operation trial.
    disclose = progress is not None and not claude
    minimum = 2 if disclose else 11
    if (c.execute("select v from pace_meta where k='provider'").fetchone() != (provider,)
            or not c.execute('select count(*)>0 and min(ok is 1 and t is ?) from coverage', (stamp,)).fetchone()[0]
            or c.execute('select 1 from reconciliation where ambiguous>0 limit 1').fetchone()):
        return {}
    if short:
        # A current renewal implies t > stamp-5h. Tightening the lower
        # bound therefore selects identical current slots without fetching
        # the whole 70-day extension a second time.
        cut = max(epoch, stamp-telemetry.FIVE_HOURS)
        rows = telemetry.five_extension(c,provider,cut,stamp).get('five_hour', [])
        if not rows or stamp>=rows[-1][2] or stamp-rows[-1][0]>_GAP or rows[-1][1]>=100:
            return {}
        start = len(rows)-1
        while start and rows[start-1][2]==rows[start][2] and rows[start-1][1]<=rows[start][1]:
            start -= 1
        rows = rows[start:]
        if len(rows)<minimum:
            return {}
        high = rows[-1][0]
    else:
        low = max(epoch+1, stamp-90*86400)
        cursor = c.execute('select t,u,r from samples where t between ? and ? order by t', (low,stamp))
        prefix = cursor.fetchmany(minimum)
        if len(prefix)<minimum:
            return {}
        rows = chain(prefix, cursor)
        high = stamp
    # Unknown times cannot be excluded by an interval join. Fail closed
    # before ordering the evidence, including rows with NULL endpoints.
    if c.execute('''select 1 from ledger where typeof(first_at)!='integer' or typeof(last_at)!='integer'
                    or first_at<=0 or first_at>last_at limit 1''').fetchone():
        return {}
    readings = iter(rows)
    prev = next(readings)
    initial = prev[1]
    take = _evidence(c,claude,prev[0],high)
    results, trials = {}, {}
    attributed = budget = 0.0
    for current in readings:
        left,base,renewal = prev
        right,used,reset = current
        prev = current
        same = (type(base) in (float,int) and type(used) in (float,int) and 0<=base<=used<100
                and type(renewal) is int and type(reset) is int and renewal==reset
                and right<reset<=left+604800)
        if not same:
            attributed = 0.0
        continuous = (right//300==left//300+1 and 150<=right-left<=450 if short
                      else 0<right-left<=_GAP)
        jobs = take(left,right,same and continuous)
        if jobs is None:
            trials.clear()
            continue
        y = used-base
        if not jobs or not y:
            if jobs or y:  # unexplained consumption or unsupported zero
                trials.clear()
            continue
        # Never borrow short-window usage from before the first reading,
        # across gaps or after the last reading. Reject rather than rescale.
        budget = min(used-initial, budget+y) if short else used
        if len(jobs)==1:
            key, route, x = jobs[0]
            if route not in trials:
                if len(trials)>=64:
                    trials.clear()
                trials[route] = _Trial()
            value = trials[route].observe(x,y)
            if value and base+value<100 and attributed+value<=budget:
                results[key] = value
                attributed += value
            continue
        # Concurrent work never trains or validates. No normalization to
        # the measured delta; every participant needs independent support.
        values = {}
        for key,route,x in jobs:
            fit = trials.get(route)
            if not fit or not fit.ready():
                break
            value = fit.predict(x)
            if not value or value<=0:
                break
            values[key] = value
        else:
            total = fsum(values.values())
            if _agrees(total,y) and base+total<100 and attributed+total<=budget:
                results.update(values)
                attributed += total
                continue
        trials.clear()
    if short and max(sum(results.values()), fsum(results.values()))>budget:
        return {}  # guard rounding differences for simultaneous jobs
    if disclose and trials and prev[2]>stamp:
        for (model,operation), trial in sorted(trials.items()):
            if trial.train and model.isascii():  # failed checks leave an empty trial
                progress.append(('5h' if short else 'week', model, operation,
                                 len(trial.train), fsum(y for _,y in trial.train),
                                 len(trial.checks), trial.ready()))
    return results


def shares(c, provider, epoch, stamp, short: bool, *, progress=None) -> dict[int,float]:
    """Estimated percentage points keyed by private ledger rowid, never a balance."""
    if (provider not in ('codex','anthropic') or type(short) is not bool
            or provider=='anthropic' and not short or type(epoch) is not int
            or type(stamp) is not int or not 0<epoch<stamp):
        return {}
    try:
        return _window_shares(c,provider,epoch,stamp,short,progress)
    except sqlite3.OperationalError as exc:
        # Old fixtures may not have all evidence tables. Don't hide other
        # failures such as an interrupted query or an unreadable database.
        if str(exc).startswith(('no such table:', 'no such column:')):
            return {}
        raise


if __name__=='__main__':main()
