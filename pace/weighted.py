"""Read-only weekly backfill, qualified independently of the live predictor.

Two hypotheses: API text cost, and the same cost in each model's input units.
Subscription rates need not scale with the price of the model. No long-context
surcharge: ledger increments can cover multiple calls. Use the same marginal
weights for receipts and owners. No balance, validation or budget across gaps.
"""
from bisect import bisect_left
from collections import Counter, defaultdict, deque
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


def reconcile(jobs, receipts, operations=None, *, matched_ids=None, bindings=None, protected=None):
    """Match one disjoint sequence per increment, never net across owners.

    Integer checkpoints can lag callback timestamps (notably background
    review). Allow 60 s of reporting lag, never a future receipt or a
    different segment. Resolve contiguous runs first, then interleaved ones.
    """
    used=set(); matched=set(); ambiguous=set()
    indexed={}
    for _ in range(2):
        claims={}; counts=Counter()
        for first,last,key,x,model,n in jobs:
            if key in matched or key in ambiguous:continue
            series=receipts[canonical(model)]
            lo=bisect_left(series,(first-60,)); hi=bisect_left(series,(last+1,))
            if hi-lo<n:continue
            if hi-lo>8192:
                if bindings is None or n>8192:continue
                # A stale cumulative checkpoint can span days. Only groups
                # with a possible final callback in the last minute matter.
                # Index once; never truncate a set of competing solutions.
                model=canonical(model)
                if model not in indexed:
                    by_tag=defaultdict(list)
                    for row in series:by_tag[row[2]].append(row)
                    indexed[model]=by_tag
                tail=bisect_left(series,(last-60,),lo,hi)
                if hi-tail>8192:continue
                candidates=[]
                for tag in {r[2] for r in series[tail:hi]}:
                    group=indexed[model][tag]
                    l=bisect_left(group,(first-60,));h=bisect_left(group,(last+1,))
                    if h-l<n:continue
                    if len(candidates)+h-l>8192:break
                    candidates.extend(group[l:h])
                else:
                    series=candidates;lo=0;hi=len(series)
                if series is not candidates:continue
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
            else:
                matched.add(key);used.update(ids)
                if bindings is not None:bindings[key]=ids
                if protected is not None:protected[key].update(ids)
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


def renewal_rate(history):
    """Independent cold fallback for renewals, never an attribution itself.

    A single-tick fit may have stopped on quantization noise. Fit on four
    disjoint triples and score the frozen rate on twelve subsequent ticks.
    No earlier slope, validation, receipt, or allocation is an input.
    """
    if len(history) != 24:
        return None
    train, holdout = list(history)[:12], list(history)[12:]
    amount = fsum(y for w, y in train)
    weight = fsum(w for w, y in train)
    if amount < 6 or weight <= 0:
        return None
    rate = amount / weight
    for i in range(0, 12, 3):
        if abs(fsum(w * rate - y for w, y in train[i:i+3])) > 1.00000001:
            return None
    checks = [(w * rate, y, amount / 12) for w, y in holdout]
    return rate if MeterRun.supported(checks) else None


class MeterRun:
    """Independent last resort for dense activity, not an Android 2h fit.

    Use uninterrupted real meter intervals and a single predeclared feature
    (input-equivalent text units). Score each new interval with *only* past
    data. A failed check cannot erase a previously qualified prefix; a hard
    break requires a new run, including training. Never inherit a balance.
    """
    def __init__(self, start, seed=None):
        self.start = start
        self.ticks = 0
        self.seed = None  # Only a new, independent validation may supply one.
        self.frozen = seed
        self.phase = self.low = self.high = 0.
        self.tail = 0
        self.tail_error = 0.
        self.validated = False
        self.forecasts = deque(maxlen=24)
        self.amount = self.weight = 0.
        self.checks = deque(maxlen=24)
        self.receipts = defaultdict(list)
        self.jobs = []
        self.prefix = None

    def accept(self, at, delta, events, jobs):
        w = fsum(weights(model, x)[1] for model, x, *_ in events)
        if not w:
            # A meter step without features is not a training example.
            return not delta and not jobs
        self.seed = None
        if self.ticks >= 6 and self.amount >= 6:
            rate = self.amount / self.weight
            predicted = w * rate
            if abs(predicted - delta) > 1.00000001:
                return False
            self.checks.append((predicted, delta, self.amount / self.ticks))
            self.forecasts.append((w, delta, rate, self.amount / self.ticks))
            checks, method = self.checks, 'meter'
            passed = self.supported(checks)
            if not passed and len(self.forecasts) >= 18:
                checks, method = self.triplets(), 'meter-triplets'
                rate = self.forecasts[-3][2]
                passed = self.supported(checks)
            if passed:
                self.seed = self.frozen = rate
                self.validated = True
                self.phase = self.low = self.high = self.tail_error = 0.
                self.tail = 0
                mae = fsum(abs(p-y) for p,y,b in checks)/len(checks)
                self.prefix = at, self.amount + delta, self.weight + w, rate, len(checks), mae, method
        if self.seed is None and self.frozen is not None:
            self.check_tail(at, w, delta)
        self.ticks += 1
        self.weight += w
        self.amount += delta
        for model, x, end, receipt, tag in events:
            self.receipts[canonical(model)].append((end, receipt, tag, x))
        self.jobs.extend(jobs)
        return True

    def triplets(self):
        # Integer rounding can make predicting zero win at low activity.
        # Check disjoint triples, newest first. Freeze BOTH forecasts before
        # each triple; never fit using the first two outcomes of that triple.
        rows = list(self.forecasts)
        groups = []
        for end in range(len(rows), 2, -3):
            part = rows[end-3:end]
            rate, baseline = part[0][2:]
            groups.append((rate * fsum(r[0] for r in part),
                           fsum(r[1] for r in part), 3 * baseline))
        return groups

    def check_tail(self, at, w, delta):
        # A quiet tail can corroborate a frozen rate, never certify another
        # one. Every cumulative reading must admit a common rounding phase.
        error = self.frozen * w - delta
        self.tail += 1
        self.tail_error += abs(error)
        self.phase += error
        self.low = min(self.low, self.phase)
        self.high = max(self.high, self.phase)
        if self.high - self.low >= 1 - 1e-8:
            self.frozen = None
            return
        amount = self.amount + delta
        if not self.validated and (self.tail < 3 or amount < 1 or
                                   abs(self.phase) > max(.5, .15 * amount)):
            return
        method = 'meter-tail' if self.validated else 'meter-renewal'
        self.prefix = (at, amount, self.weight + w, self.frozen, self.tail,
                       self.tail_error / self.tail, method)

    @staticmethod
    def supported(checks):
        if len(checks) < 6 or any(abs(p-y) > 1.00000001 for p,y,b in checks):
            return False
        predicted, actual, _ = zip(*checks)
        observed = fsum(actual)
        error = fsum(abs(p-y) for p,y,b in checks)
        baseline = fsum(abs(b-y) for p,y,b in checks)
        return (observed >= 6 and len(set(actual)) > 1 and
                max(predicted)-min(predicted) > 1e-8 and
                error + 1e-8 < min(observed, baseline) and
                abs(fsum(predicted)-observed) <= max(1., .15*observed))

    def publish(self, results, available, audit, credits=None, protected=None, tentative=None):
        if not self.prefix or available <= 0:
            return 0
        end, amount, weight, rate, checks, mae, method = self.prefix
        closed = [job for job in self.jobs if job[1] <= end]
        if not any(job[2] not in results for job in closed):
            return 0
        # Include competing claims, even already-priced ones. A counter
        # spanning the run boundary cannot earn a new share here.
        jobs = [job[:6] for job in closed]
        matched = reconcile(jobs, self.receipts, {job[2]: job[6] for job in closed},protected=protected)
        mass = {k: weights(m,x)[1] for first,last,k,x,m,n in jobs
                if k in matched and first > self.start}
        needed = {k:w for k,w in mass.items() if k not in results}
        if not needed:
            return 0
        spent = fsum(results[k] for _,_,k,*_ in jobs if k in results)
        reserve = max(0., weight-fsum(mass.values())) * min(rate, amount/weight)
        budget = min(available, amount-spent-reserve)
        if budget <= 0:
            return 0
        unit = min(rate, budget/fsum(needed.values()))
        additions = {k:w*unit for k,w in needed.items()}
        if fsum(additions.values()) > budget+1e-8:
            return 0
        if tentative is not None and method in ('meter-renewal','meter-tail'):
            tentative.update(additions)
        results.update(additions)
        if credits is not None and method in ('meter','meter-triplets'):
            credits.append((self.start,end,amount,1,min(rate,amount/weight),method))
        elif credits is not None and method=='meter-renewal' and checks>=6:
            # No transferable validation: only an invitation to independently
            # score a frozen local fit on the next disjoint group.
            credits.append((self.start,end,amount,1,rate,method))
        if audit is not None:
            audit.append(dict(start=self.start, end=end, method=method, checks=checks,
                              provisional=method in ('meter-renewal', 'meter-tail'),
                              matched=len(mass), increments=len(jobs), added=len(additions),
                              reserved_pp=reserve, observed=amount, error_pp=mae))
        return len(additions)


class Segment:
    def __init__(self, start, seed=None):
        self.seed_fit = seed
        self.end = self.cold_prefix = None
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
        self.training_weight = [0., 0.]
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

    def close(self, y, eligible, partial=False, *, quiet=None):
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
            # A new check can lose the comparison against the mean even
            # without an outlier. Remember evidence, never shares or approval.
            prior = self._winner()
            if prior is not None and self.end is not None:
                spans = [(self.start, self.end, self.used, len(self.checks[prior]))]
                if quiet and quiet > self.end and prior in keep and y > 0:
                    # The last real partial was already supported before the
                    # idle edge. Debit it separately, never as a new check.
                    spans.append((self.end, quiet, y, 0))
                self.cold_prefix = prior, self.rates[prior], spans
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
            # A partial block still needs a budget and receipt reserve,
            # but neither its weight nor its movement belongs in the fit.
            for j,w in enumerate(self.block):
                self.training_weight[j] += w
            self.rates = [self.closed / w for w in self.training_weight]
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

    def _historical(self, results, available, audit, protected):
        # Include late competitors in reconciliation, then admit only whole
        # matches inside each debit. No seed, correction, credit or live status.
        j, rate, spans = self.cold_prefix
        bindings = {}
        reconcile(self.jobs, self.receipts, self.operations, bindings=bindings, protected=protected)
        for left, right, moved, checks in spans:
            part = Segment(left)
            part.used = moved
            receipts = set()
            for model, series in self.receipts.items():
                for row in series:
                    if left < row[0] <= right:
                        part.receipts[model].append(row)
                        receipts.add(row[1])
                        part.total[j] += weights(model, row[3])[j]
            part.jobs = [job for job in self.jobs if left < job[1] <= right]
            matches = {k for first,_,k,*_ in part.jobs if first > left and k in bindings
                       and receipts.issuperset(bindings[k])}
            ids = {r for k in matches for r in bindings[k]}
            paid = fsum(results[k] for _,_,k,*_ in part.jobs if k in results)
            part._allocate(results, available, audit, None, matches, ids, j, rate, checks)
            available -= max(0., moved - paid)  # hold the reserve; primary already debited

    def publish(self, results, available, *, audit=None, credits=None, protected=None, tentative=None):
        j = self.qualify()
        if j is None and self.cold_prefix and self.provisional() is None:
            return self._historical(results, available, audit, protected)
        if j is None and self.prefix and self.provisional() is None:
            return self.earlier().publish(results,available,audit=audit,protected=protected,tentative=tentative)
        if j is None:j=self.provisional()
        if j is None:return None
        ids = set() if audit is not None else None
        matches=reconcile(self.jobs,self.receipts,self.operations,matched_ids=ids,protected=protected)
        rate = self.rates[j] if self._cold(j) else self.seed_fit[1]
        return self._allocate(results, available, audit, credits, matches, ids, j, rate, tentative=tentative)

    def _allocate(self, results, available, audit, credits, matches, ids, j, rate, historical=None, tentative=None):
        jobs=[(k,weights(model,x)) for _,_,k,x,model,n in self.jobs if k in matches]
        if not jobs:return None
        # Preserve every primary estimate. An unowned receipt consumes capacity
        # but never gets a row. No renormalization onto just the visible roots.
        existing = [(results[k],w[j]) for k,w in jobs if k in results]
        budget = min(available, self.used - fsum(results[k] for _,_,k,*_ in self.jobs if k in results))
        remaining = self.total[j] - fsum(w for pp,w in existing)
        cold = self._cold(j)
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
            checks = len(self.checks[j] if cold else self.fresh) if historical is None else historical
            audit.append(dict(start=self.start, checks=checks,
                              warm=not cold and historical is None, provisional=not historical and self.qualify() is None,
                              matched=len(matches), increments=len(self.jobs),
                              adjustment=adjustment, reserve={k:(len(v),fsum(v)) for k,v in other.items()}))
        if not missing or fsum(missing.values()) > budget + 1e-8:
            return None
        if tentative is not None and not historical and self.qualify() is None:
            tentative.update(missing)
        results.update(missing)
        if credits is not None and self.qualify() is not None:
            credits.append((self.start,self.end,self.used,j,min(rate,self.used/self.total[j]),'block'))
        if not cold:
            # No fabricated Android training count for a previous regime.
            return None
        return ('week','active',self.training,len(self.checks[j]),
                sum(ok and y>0 for ok,y in self.blocks),0,0,True)
