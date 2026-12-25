"""Read-only weekly backfill, qualified independently of the live predictor.

Two hypotheses: API text cost, and the same cost in each model's input units.
Subscription rates need not scale with the price of the model. No long-context
surcharge: ledger increments can cover multiple calls. Use the same marginal
weights for receipts and owners. No balance, validation or budget across gaps.
"""
from bisect import bisect_left
from collections import Counter, defaultdict
from math import fsum
from estimates import _RATES


def canonical(model):
    return model.removeprefix('openai/').removesuffix('-900k')


def weights(model, x):
    inp, out, hit = x
    i, h, o = _RATES[canonical(model)]
    price = (inp*i + out*o + hit*h) / 1e6
    return price, price / i


def compatible(operation, tag):
    profile, sid, kind, aux = tag
    if (profile and not sid) or (aux == 'compression' and not sid):
        return False
    if kind == 'post_api_request':
        return operation in ('principal', 'voice_chat', 'background_review')
    if operation in ('principal',):
        return False
    if aux in (None, 'other', 'none'):
        return operation != 'compression'
    return aux == operation


def reconcile(jobs, receipts, operations=None, *, matched_ids=None):
    """Match one disjoint sequence per increment, never net across owners.

    Integer checkpoints can lag callback timestamps (notably background
    review). Allow 60 s of reporting lag, never a future receipt or a
    different segment. Resolve contiguous runs first, then interleaved ones.
    """
    used=set(); matched=set(); ambiguous=set()
    for _ in range(2):
        claims={}; counts=Counter()
        for first,last,key,x,model,n in jobs:
            if key in matched or key in ambiguous:continue
            series=receipts[canonical(model)]
            lo=bisect_left(series,(first-60,)); hi=bisect_left(series,(last+1,))
            if hi-lo<n or hi-lo>8192:continue
            groups=defaultdict(list)
            for at,receipt,tag,v in series[lo:hi]:
                if operations and key in operations and not compatible(operations[key],tag):
                    continue
                if receipt not in used:groups[tag].append((at,receipt,v))
            hits=[]
            for group in groups.values():
                if len(group)<n:continue
                totals=[0,0,0]
                for index,(at,receipt,v) in enumerate(group):
                    for j in range(3):
                        totals[j]+=v[j]
                        if index>=n:totals[j]-=group[index-n][2][j]
                    if index+1>=n and at>=last-60 and tuple(totals)==x:
                        hits.append([r for _,r,_ in group[index+1-n:index+1]])
                        if len(hits)>1:break
                if len(hits)>1:break
            if len(hits)>1:ambiguous.add(key)
            elif hits:
                claims[key]=hits[0];counts.update(hits[0])
        for key,ids in claims.items():
            if any(counts[i]!=1 for i in ids):ambiguous.add(key)
            else:matched.add(key);used.update(ids)
        if not claims:break
    if matched_ids is not None:
        matched_ids.update(used)
    return matched


def _ratio(points):
    predicted = fsum(p for p, y in points)
    return fsum(y for p, y in points) / predicted if predicted > 0 else 1.


def _scale(points):
    # Recent and cumulative drift must agree. Take the smaller correction.
    middle = sorted((1., _ratio(points), _ratio(points[-6:])))[1]
    return min(1.10, max(.90, middle))


def correction(points):
    """Recalibrate a frozen predictor only after forward error improves.

    Six preceding observations, then at least six one-step comparisons.
    Neither the pending meter prefix nor the size of the residual is a feature.
    """
    if (len(points) < 12 or len({y for p, y in points}) < 2 or
            fsum(y for p, y in points[:6]) < 6 or fsum(y for p, y in points[6:]) < 6 or
            any(p < 0 or y < 0 or abs(p-y) > 1.00000001 for p, y in points)):
        return 1.
    raw = [p-y for p, y in points[6:]]
    adjusted = [p*_scale(points[:i])-y for i, (p, y) in enumerate(points) if i >= 6]
    if (max(map(abs, adjusted)) > 1.00000001 or
            fsum(map(abs, adjusted)) + 1e-8 >= fsum(map(abs, raw)) or
            abs(fsum(adjusted)) + 1e-8 >= abs(fsum(raw)) or
            fsum(map(abs, adjusted[-6:])) > fsum(map(abs, raw[-6:])) + 1e-8):
        return 1.
    factor = _scale(points)
    if any(abs(p*factor-y) > 1.00000001 for p, y in points):
        return 1.
    return factor


class Segment:
    def __init__(self, start, seed=None):
        self.seed_fit = seed
        self.renewed = False
        self.prefix = None
        self.delayed = False
        self.recovered_gap = False
        self.active_ticks = self.moved = self.predicted = 0
        self.lower = self.upper = 0.
        self.fresh = []
        self.comparisons = defaultdict(list)
        self.keys = defaultdict(set)
        self.start = start
        self.blocks = []
        self.jobs = []
        self.operations = {}
        self.receipts = defaultdict(list)
        self.pending = []
        self.total = [0., 0.]
        self.block = [0., 0.]
        self.used = 0.
        self.closed = 0.
        self.rates = [0., 0.]
        self.checks = [[], []]
        self.training = 0
        self.valid = {0, 1}

    def meter(self, weight, delta, at=None):
        # Test every prefix against the independent, integer-resolution
        # meter. A range >=1 means no common rounding phase is possible.
        if not self.renewed or not self.seed_fit:return
        # A whole point may post during silence. Only restart the rounding
        # phase once if prior work already predicts that step (nearest point)
        # and we had independent support before it. Do not add a receipt,
        # change the rate, move the meter, or reuse any earlier allowance.
        backlog=self.predicted-self.moved
        if (not self.delayed and weight==0 and delta==1 and self.moved>=1
                and self.active_ticks>=3 and .5<=backlog<1
                and min(self.lower,backlog-1)>-1 and self.upper<1
                and self.upper-self.lower<1.25):
            self.delayed=True
            self.lower=self.upper=0.
        self.predicted += weight*self.seed_fit[1]
        self.moved += delta
        self.active_ticks += int(weight>0)
        residual=self.predicted-self.moved
        self.lower=min(self.lower,residual); self.upper=max(self.upper,residual)

        if at and self.provisional() is not None:
            self.prefix=(at,self.moved,self.predicted,self.active_ticks,self.lower,self.upper,self.seed_fit)

    def earlier(self):
        # A later incompatible tail must not erase an independently supported
        # prefix. Reconcile only its own jobs, receipts and measured budget.
        at,y,p,n,lo,hi,seed=self.prefix
        s=Segment(self.start,seed)
        s.renewed=True
        s.recovered_gap=self.recovered_gap
        s.active_ticks,s.moved,s.predicted,s.lower,s.upper=n,y,p,lo,hi
        s.used=y
        for model,series in self.receipts.items():
            for t,r,tag,x in series:
                if t<=at:
                    s.receipts[model].append((t,r,tag,x))
                    for j,v in enumerate(weights(model,x)):s.total[j]+=v
        for job in self.jobs:
            if job[1]<=at:s.add(job,self.operations.get(job[2]))
        return s

    def provisional(self):
        # Only a fully qualified *cold* predecessor can supply the slope.
        # This is not a fit, check, new seed, or transferable validation.
        if (self.renewed and self.seed_fit and self.active_ticks>=3 and
                self.moved>=1 and self.upper-self.lower<1-1e-8 and
                (abs(self.predicted-self.moved)<1 if self.recovered_gap else
                 abs(self.predicted-self.moved)<=max(.5,.15*self.moved))):
            return self.seed_fit[0]

    def seed(self):
        # Never chain a warm start into another one. Keep coefficients only.
        j = self.qualify()
        if self.training and j is not None and self._cold(j):
            return j, self.rates[j]

    def compare(self, model, predicted, actual, keys):
        self.comparisons[model].append((predicted, actual))
        self.keys[model].update(keys)

    def observe(self, model, x, at, receipt, tag):
        self.pending.append((model,at,receipt,tag,x))
        for j, w in enumerate(weights(model, x)):
            self.block[j] += w

    def add(self, job, operation=None):
        first, last, key, x, model, calls = job
        if first > self.start:
            self.jobs.append(job)
            if operation is not None:
                self.operations[key] = operation

    def close(self, y, eligible, partial=False):
        # Test the next block BEFORE updating either slope. The in-progress
        # prefix may veto publication, but cannot help a model qualify.
        if not self.block[0] and not y:
            return True
        if not self.block[0]:
            return False
        if self.seed_fit:
            j, rate = self.seed_fit
            baseline = self.closed / len(self.blocks) if self.blocks else 0.
            p = rate * self.block[j]
            if abs(p-y) > 1.00000001:
                if self._winner() is None and self.qualify() is not None:
                    return False
                self.seed_fit = None
            elif eligible and not partial:
                self.fresh.append((p, y, baseline))
        if self.training:
            predictions = [self.rates[j]*v for j,v in enumerate(self.block)]
            keep = {j for j in self.valid if abs(predictions[j]-y) <= 1.00000001}
            if not keep:
                return False
            self.valid = keep
            if eligible and not partial:
                for j in keep:
                    self.checks[j].append((predictions[j], y, self.closed / len(self.blocks)))
        for model,at,receipt,tag,x in self.pending:
            self.receipts[canonical(model)].append((at,receipt,tag,x))
        self.pending.clear()
        self.used += y
        for j,w in enumerate(self.block):
            self.total[j] += w
        if not partial:
            self.closed += y
            self.rates = [self.closed / w for w in self.total]
            self.blocks.append((eligible, y))
            if not self.training and self.closed >= 6:
                n = sum(ok for ok,_ in self.blocks)
                if n >= 6:
                    self.training = n
        self.block = [0., 0.]
        return True

    def _cold(self, j):
        return j in self.valid and len(self.checks[j]) >= 3 and self._winner() == j

    def _winner(self):
        candidates = []
        for j in self.valid:
            checks = self.checks[j]
            if (len(checks) < 3 or len({y for p,y,b in checks}) < 2 or
                    max(p for p,y,b in checks) - min(p for p,y,b in checks) <= 1e-8):
                continue
            observed = fsum(y for p,y,b in checks)
            error = fsum(abs(p-y) for p,y,b in checks)
            mean_error = fsum(abs(b-y) for p,y,b in checks)
            if observed >= 2 and error + 1e-8 < min(observed,mean_error):
                candidates.append((error,j))
        if candidates:
            return min(candidates)[1]
        return None

    def qualify(self):
        winner = self._winner()
        if winner is not None:
            return winner
        # Restart validation locally. No borrowed checks, meter balance or jobs.
        if self.seed_fit and len(self.fresh) >= 3:
            obs = fsum(y for p, y, b in self.fresh)
            err = fsum(abs(p-y) for p, y, b in self.fresh)
            predictions = [p for p, y, b in self.fresh]
            if (max(predictions)-min(predictions) > 1e-8 and
                    abs(fsum(predictions)-obs) <= max(1., .15*obs) and
                    len({y for p, y, b in self.fresh}) >= 2 and obs >= 2 and
                    err + 1e-8 < min(obs, fsum(abs(b-y) for p, y, b in self.fresh))):
                return self.seed_fit[0]
        return None

    def publish(self, results, available, *, audit=None):
        j = self.qualify()
        if j is None and self.prefix and self.provisional() is None:
            return self.earlier().publish(results,available,audit=audit)
        if j is None:j=self.provisional()
        if j is None:return None
        ids = set() if audit is not None else None
        matches=reconcile(self.jobs,self.receipts,self.operations,matched_ids=ids)
        jobs=[(k,weights(model,x)) for _,_,k,x,model,n in self.jobs if k in matches]
        if not jobs:return None
        # Preserve every primary estimate. An unowned receipt consumes capacity
        # but never gets a row. No renormalization onto just the visible roots.
        existing = [(results[k],w[j]) for k,w in jobs if k in results]
        budget = min(available, self.used - fsum(results[k] for _,_,k,*_ in self.jobs if k in results))
        remaining = self.total[j] - fsum(w for pp,w in existing)
        cold = self._cold(j)
        rate = self.rates[j] if cold else self.seed_fit[1]
        # Reserve unmatched weight at the segment scale even when the
        # primary consumed less than the cost proxy would have estimated.
        reserve = max(0., self.total[j] - fsum(w[j] for k,w in jobs))
        budget -= reserve * min(rate, self.used / self.total[j])
        needed = fsum(w[j] for k,w in jobs if k not in results)
        missing = {}
        if budget > 0 and needed > 0 and remaining > 0:
            unit = min(rate, budget / needed)
            missing = {k:unit*w[j] for k,w in jobs if k not in results}
        # Only verified primary rows from this fit may be recalibrated. Never
        # raid the unmatched reserve, displace fallback or fill to a target.
        spare = budget - fsum(missing.values())
        adjustment = 0.
        for model, pairs in self.comparisons.items():
            factor = correction(pairs)
            if factor == 1.:
                continue
            updated = {k:results[k]*factor for k in self.keys[model] & matches if k in results}
            delta = fsum(v-results[k] for k, v in updated.items())
            if delta <= spare + 1e-8:
                results.update(updated)
                spare -= delta
                adjustment += delta
        if audit is not None:
            # Optional local totals. No keys, tags or individual receipts.
            other = defaultdict(list)
            for model, series in self.receipts.items():
                for at, rec, tag, v in series:
                    if rec not in ids:
                        kind = 'compression' if tag[3] == 'compression' else 'unmatched'
                        other[kind].append(weights(model, v)[j] * min(rate, self.used/self.total[j]))
            audit.append(dict(start=self.start, checks=len(self.checks[j] if cold else self.fresh),
                              warm=not cold, provisional=self.qualify() is None, matched=len(matches), increments=len(self.jobs),
                              adjustment=adjustment, reserve={k:(len(v),fsum(v)) for k,v in other.items()}))
        if not missing or fsum(missing.values()) > budget + 1e-8:
            return None
        results.update(missing)
        if not cold:
            # No fabricated Android training count for a previous regime.
            return None
        return ('week','active',self.training,len(self.checks[j]),
                sum(ok and y>0 for ok,y in self.blocks),0,0,True)
