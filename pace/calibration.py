"""Codex weekly projection for private V2; frozen-read only, no state migration.
Use real normalized observations, not
synthetic display points. Do not combine allocations from different fits.
"""
from collections import deque
from math import fsum
import re
import telemetry

_MODEL = re.compile(
    r'(?:openai/)?gpt-6(?:-(?:astra|sol|luna)|\.1-(?:sol|terra)|\.2-(?:astra|sol)|\.3-astra)'
    r'|(?:(?:openai/)?gpt-[1-9](?:\.[0-9]{1,2})?|o[1-9])'
    r'(?:-(?:code|highspeed|mini|pro|codex|nano|preview|turbo|flash|high|lite|max|[0-9]{2,4}[kK]|[0-9]{4}-[0-9]{2}-[0-9]{2})){0,4}')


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


def _features(row):
    _, _, _, _, _, origin, provider, model, operation, route, calls, inp, outp, rd, wr, reason = row
    if origin != 'assinatura' or not isinstance(route,str) or not route:
        return None
    # The private route includes session and first_seen. It is not a
    # reusable model identifier. Keep operation and public model distinct.
    if (provider != 'openai-codex' or not isinstance(model, str) or model=='outro'
            or len(model)>80 or not _MODEL.fullmatch(model) or telemetry.label(model) != model
            or operation not in ('principal','voice_chat',*telemetry.AUX)
            or any(type(v) is not int or v<0 for v in (calls,inp,outp,rd,wr,reason))
            or not calls or reason>outp or not (inp or outp or rd or wr)):
        return None
    return ((model,operation), (inp,outp,rd,wr))  # reasoning is already in output


def _evidence(c, low, high):
    others = {'openai','openrouter','kimi-coding','kimi-for-coding','anthropic'}
    ledger = c.execute('''select l.first_at,l.last_at,l.rowid,l.a,l.id,l.origin,l.provider,l.model,
        l.operation,l.route,l.calls,l.inp,l.outp,l.rd,l.wr,l.reason
        from ledger l where l.last_at>? and l.first_at<=?
        order by l.first_at,l.rowid''', (low,high))
    sql = 'select t,a,id from archive where n>0 and t>?1 and t<=?2'
    activity = c.execute(sql+' order by 1', (low,high))
    row, event = next(ledger,None), next(activity,None)
    until = low

    reason = [None]
    def take(left, right, valid):
        nonlocal row, event, until
        jobs, owners = [], set()
        reason[0] = 'coverage'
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
                feature = _features(current)
                if not feature:
                    reason[0] = 'ambiguous' if origin!='assinatura' else 'unidentified'
                    conflict = True
                else:
                    owners.add((agent,sid))
                    jobs.append((key,*feature))
        while event and event[0]<=right:
            if not event[2] or (event[1],event[2]) not in owners:
                conflict = True
            event = next(activity,None)
        return None if conflict else jobs
    take.reason = reason
    return take


def shares(c, epoch, stamp, progress, status=None):
    import groupfit
    if not 0 < epoch < stamp:
        return {}
    rows = telemetry.weekly(c,max(epoch+1,stamp-90*86400),stamp)
    return groupfit.evaluate(c,rows,stamp,False,progress,status,
        lambda low: _evidence(c,low,stamp),_Trial,_agrees,_regression)
