"""Read-only Codex attribution. One chronological pass, two evidence cursors.

The fine cursor preserves isolated trials. The coarse cursor can admit whole
cumulative rows rejected by the fine cursor. Neither sees future meter deltas.
"""
from collections import deque
from math import fsum


def _vector(routes, totals):
    return tuple(v for r in routes for v in totals.get(r,(0,0,0,0)))


def _aggregate(jobs):
    totals = {}
    for _,route,x in jobs:
        if route not in totals:
            if len(totals) == 8:
                return None
            totals[route] = [0]*4
        for i,v in enumerate(x):
            totals[route][i] += v
    # Aggregate collinearity identifies a bundle only when its ratios also
    # hold in every component. Store only the violated pairs, not row keys.
    mixed = set()
    for _,r,x in jobs:
        for i in range(4):
            for j in range(i):
                if totals[r][i]*x[j] != totals[r][j]*x[i]:
                    mixed.add((r,i,j))
    return totals,mixed


def _model(train, regression):
    routes = sorted(set().union(*(set(x) for x,_,_ in train)))
    if len(routes)>8:
        return None
    rows = [(_vector(routes,x),y) for x,_,y in train]
    cols = list(zip(*(x for x,_ in rows)))
    mixed = set().union(*(m for _,m,_ in train))
    for i,col in enumerate(cols):
        if not any(col):
            continue
        if sum(bool(v) for v in col)<3:
            return None
        for j,other in enumerate(cols[:i]):
            if not any(other):
                continue
            peak,ref = max(col),max(other)
            if all(a*ref==b*peak for a,b in zip(col,other)):
                if i//4!=j//4 or (routes[i//4],i%4,j%4) in mixed:
                    return None
    predict = regression(rows)
    if not predict:
        return None
    # Rounding affects both endpoints, not each 5-minute increment.
    if any(abs(predict(x)-y)>1+1e-9 for x,y in rows):
        return None

    def apply(jobs):
        values = {}
        for key,r,x in jobs:
            if r not in routes:
                return None
            value = predict(_vector(routes,{r:x}))
            if not value or value<=0:
                return None
            values[key] = value
        return values
    return apply


class _Groups:
    def __init__(self, regression):
        self.regression = regression
        self.support = deque(maxlen=6)
        self.train = deque(maxlen=48)
        self.checks = deque(maxlen=6)
        self.predict = None
        self.reason = 'no_activity'
        self.excluded = self.errors = self.published = 0

    def reject(self, reason):
        self.excluded += 1
        self.reason = reason

    def observe(self, jobs, y):
        if not jobs:
            if y:
                self.errors += 1
                self.reject('coverage')
            return None
        if not self.predict:
            features = _aggregate(jobs)
            if not features:
                self.reject('unidentified')
                return None
            self.train.append((*features,y))
            if len(self.train)<6:
                self.reason = 'collecting'
            elif fsum(v for _,_,v in self.train)<6:
                self.reason = 'insufficient'
            else:
                self.predict = _model(self.train,self.regression)
                self.reason = 'validating' if self.predict else 'unidentified'
            return None
        values = self.predict(jobs)
        if not values:
            # A new route or unsupported composition cannot be priced from
            # this prefix. Start a fresh experiment, without the failed row.
            self.reject('unidentified')
            self.restart()
            return None
        total = fsum(values.values())
        ready = self.reason == 'active'
        if abs(total-y)>1+1e-9:
            self.errors += 1
            self.reject('unstable')
            self.restart()
            return None
        self.support.append({(r,i) for _,r,x in jobs for i,v in enumerate(x) if v})
        self.checks.append((total,y))
        self.reason = 'validating'
        if len(self.checks)<3 or fsum(v for _,v in self.checks)<2:
            return None
        needed = {(r,i) for totals,_,_ in self.train for r,x in totals.items() for i,v in enumerate(x) if v}
        if not needed.issubset(set().union(*self.support)):
            self.reason = 'insufficient'
            return None
        predictions,targets = zip(*self.checks)
        if max(predictions)-min(predictions)<1e-9 or max(targets)-min(targets)<1e-9:
            self.reason = 'insufficient'
            return None
        mean = fsum(v for _,_,v in self.train)/len(self.train)
        error = fsum(abs(p-v) for p,v in self.checks)
        if (error+1e-9 >= min(fsum(v for _,v in self.checks),
                               fsum(abs(mean-v) for _,v in self.checks))
                or abs(fsum(p-v for p,v in self.checks))>1+1e-9):
            self.reason = 'unstable'
            self.errors += 1
            return None
        self.reason = 'active'
        return values if ready and y>0 else None

    def restart(self):
        self.predict = None
        self.train.clear()
        self.checks.clear()
        self.support.clear()

    def report(self, status, short):
        if status is not None:
            status.append(('5h' if short else 'week', self.reason, len(self.train), len(self.checks),
                           min(self.published,1000000), min(self.excluded,1000000),
                           min(self.errors,1000000), self.reason=='active'))


def _isolated(trials, jobs, y, trial, agrees):
    if not jobs or not y:
        if jobs is None or jobs or y:
            trials.clear()
        return {}
    if len(jobs)==1:
        key,route,x = jobs[0]
        if route not in trials:
            if len(trials)>=64:
                trials.clear()
            trials[route] = trial()
        value = trials[route].observe(x,y)
        return {key:value} if value else {}
    values = {}
    for key,route,x in jobs:
        fit = trials.get(route)
        value = fit.predict(x) if fit and fit.ready() else None
        if not value or value<=0:
            break
        values[key] = value
    else:
        if agrees(fsum(values.values()),y):
            return values
    trials.clear()
    return {}


def _valid(row, duration):
    t,u,r = row
    return (type(t) is int and type(u) in (int,float) and 0<=u<100
            and type(r) is int and t<r<=t+duration)


def unscoped(c, stamp):
    # V2 capture revokes *all* affected session rows transactionally. Old
    # unscoped ambiguity reports cannot be safely localized to any interval.
    return c.execute("""select sum(ambiguous) from reconciliation where ambiguous>0
        having max(stamp is not ? or totals is not '[]') or sum(ambiguous) >
            (select count(distinct id) from ledger where origin='não confirmado')""",(stamp,)).fetchone() is not None


def evaluate(c, rows, stamp, short, progress, status, evidence, trial, agrees, regression):
    duration = 18000 if short else 604800
    width = 900 if short else 7200
    rows = iter(rows)
    first = next(rows,None)
    if not first:
        return {}
    groups = _Groups(regression)
    if not c.execute('select count(*)>0 and min(ok is 1 and t is ?) from coverage',(stamp,)).fetchone()[0]:
        groups.reason = 'coverage'
    elif unscoped(c,stamp):
        groups.reason = 'ambiguous'
    elif c.execute("""select 1 from ledger where typeof(first_at)!='integer' or typeof(last_at)!='integer'
                    or first_at<=0 or first_at>last_at limit 1""").fetchone():
        groups.reason = 'coverage'
    if groups.reason != 'no_activity':
        last = first
        for last in rows:
            pass
        if _valid(last,duration) and last[2]>stamp:
            groups.report(status,short)
        return {}
    take = evidence(first[0])
    batch = evidence(first[0])
    results, trials = {}, {}
    prev = start = first
    spent = budget = batch_credit = 0.0
    busy = False
    for current in rows:
        left,base,renewal = prev
        right,used,reset = current
        same = (_valid(prev,duration) and _valid(current,duration) and renewal==reset and base<=used)
        continuous = (right//300==left//300+1 and 150<=right-left<=450 if short else 0<right-left<=900)
        prev = current
        if not same or not continuous:
            # Evaluate only the closed prefix with an already active fit.
            # Never train on a censored reading, carry a balance, or count
            # this fragment as a validation block. Keep the 5 h path intact.
            capped = used==100 and renewal==reset and right<reset
            renewed = reset!=renewal and used==0 and _valid(current,duration)
            if (not short and continuous and (capped or renewed) and left>start[0]
                    and _valid((left,base,renewal),duration) and not busy
                    and groups.reason=='active' and groups.predict and base>start[1]):
                tail=batch(start[0],left,True)
                values=groups.predict(tail) if tail else None
                if values and not results.keys() & values.keys():
                    amount=fsum(values.values())
                    if 0<amount<=base-start[1] and base-start[1]-amount<=1 and spent+amount<=base:
                        results.update(values)
                        spent+=amount
            take(left,right,False)
            batch(start[0],right,False)
            trials.clear()
            if not same:
                groups.restart()
                groups.reason = 'no_activity'
                spent = budget = 0.0
            else:
                groups.reject('coverage')
            start, busy, batch_credit = current, False, 0.0
            continue
        jobs = take(left,right,True)
        y = used-base
        if jobs and y:
            budget += y
            batch_credit += y
        isolated = _isolated(trials,jobs,y,trial,agrees)
        total = fsum(isolated.values())
        if isolated and base+total<100 and spent+total<=(min(used-first[1],budget) if short else used):
            results.update(isolated)
            spent += total
            busy = True
        if right-start[0]<width:
            continue
        # Only the wider join can admit a row spanning fine samples. Never
        # supplement a partially attributed block with a second estimator.
        block = batch(start[0],right,True)
        delta = used-start[1]
        if block is None:
            groups.reject(batch.reason[0])
        elif len(block)==1:
            groups.reject('insufficient')
        else:
            values = groups.observe(block,delta)
            if block:
                budget += max(0,delta-batch_credit)
            if values and not busy:
                total = fsum(values.values())
                if start[1]+total<100 and spent+total<=min(budget,used):
                    results.update(values)
                    groups.published += 1
                    spent += total
        start, busy, batch_credit = current, False, 0.0
    if short and max(sum(results.values()),fsum(results.values()))>min(budget,prev[1]-first[1]):
        results.clear()
        groups.published = 0
        groups.reason = 'unstable'
        groups.errors += 1
    if _valid(prev,duration) and prev[2]>stamp:
        if progress is not None:
            for (model,operation), fit in sorted(trials.items()):
                if fit.train and model.isascii() and operation!='prompt_suggestion':
                    progress.append(('5h' if short else 'week', model, operation, len(fit.train),
                                     fsum(y for _,y in fit.train),len(fit.checks),fit.ready()))
        if start!=prev:
            tail = batch(start[0],prev[0],True)
            if tail is None:
                groups.reason = batch.reason[0]
            elif groups.reason=='no_activity' and (tail or prev[1]>start[1]):
                groups.reason = 'collecting' if tail else 'coverage'
        groups.report(status,short)
    return results
