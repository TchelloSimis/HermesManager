"""Fill only proven holes left by the primary weekly estimators.

No durable guesses. Replay the exact counters and receipts on every image;
a later conflict must be able to withdraw an estimate. A validation record
is a rate ceiling, not spendable money. Each addition needs a local debit.
"""
from bisect import bisect_left, bisect_right
from collections import Counter, defaultdict
from itertools import combinations
from math import comb, fsum

import pooled
import telemetry
import weighted


def _partition(pair, rows):
    """A main request and a review can use the same observer channel.

    Require a unique exact partition, not a net balance or a greedy order.
    Force the receipts that only one interval can claim before searching.
    Never take a sample of a search space that is too large.
    """
    a,b=pair
    if len(rows)!=a[5]+b[5] or len(rows)>128:return None
    if any(a[3][j]+b[3][j]!=sum(r[3][j] for r in rows) for j in range(3)):return None
    eligible=lambda t,x:x[0]-60<=t<x[1]+1
    fixed=[]; shared=[]; other=[]
    for row in rows:
        left,right=eligible(row[0],a),eligible(row[0],b)
        if not left and not right:return None
        (shared if left and right else fixed if left else other).append(row)
    count=a[5]-len(fixed)
    if not 0<=count<=len(shared) or comb(len(shared),count)>20000:return None
    unique=None
    for take in combinations(shared,count):
        first=fixed+list(take)
        if any(sum(r[3][j] for r in first)!=a[3][j] for j in range(3)):continue
        ids={r[1] for r in first}
        second=[r for r in rows if r[1] not in ids]
        if max(r[0] for r in first)<a[1]-60 or max(r[0] for r in second)<b[1]-60:continue
        if unique is not None:return None
        unique={a[2]:list(ids),b[2]:[r[1] for r in second]}
    return unique


def _pairs(c,jobs,series,bindings,used):
    owners=dict(c.execute('select rowid,id from ledger'))
    by_owner=defaultdict(list);claims=[]; disputed=Counter()
    for job in jobs:
        if job[2] not in bindings:
            by_owner[owners[job[2]],weighted.canonical(job[4])].append(job)
    for (owner,model),group in by_owner.items():
        if not owner:continue
        for a,b in zip(group,group[1:]):
            if {a[6],b[6]}!={'principal','background_review'} or b[0]>a[1] or a[0]>b[1]:continue
            if b[1]-min(a[0],b[0])>900 or a[5]+b[5]>128:continue
            values=series[model]
            lo=bisect_left(values,(min(a[0],b[0])-60,));hi=bisect_left(values,(b[1]+1,))
            if hi-lo>8192:continue
            rows=[r for r in values[lo:hi] if r[1] not in used and r[2][2]=='post_api_request']
            if len({r[2] for r in rows})!=1 or not all(rows[0][2][:2]):continue
            match=_partition((a,b),rows)
            if match:
                claims.append(match)
                disputed.update(('job',k) for k in match)
                disputed.update(('receipt',r[1]) for r in rows)
    for match in claims:
        if all(disputed['job',k]==1 and all(disputed['receipt',i]==1 for i in v) for k,v in match.items()):
            bindings.update(match)


def _proofs(c,low,stamp,jobs):
    series=defaultdict(list);by_id={};bad=[];duplicates=set()
    for end,kind,key,m,i,o,h,w,r,total,lost,at,sid,aux,profile in pooled._receipts(c,low,stamp):
        x=pooled.vector(m,i,o,h,w,r)
        if key in by_id:
            duplicates.add(key);bad.extend((end,by_id[key][0]));continue
        if (not x or not key or kind not in ('post_api_request','post_auxiliary_call')
                or lost!=0 or total!=sum(x) or type(at) is not int or at>stamp or not -1<=at-end<=900):
            bad.append(end);continue
        row=(end,key,(profile,sid,kind,aux),x)
        series[weighted.canonical(m)].append(row);by_id[key]=row
    bindings={};used=set()
    weighted.reconcile([r[:6] for r in jobs],series,{r[2]:r[6] for r in jobs},matched_ids=used,bindings=bindings)
    old=set(bindings)
    _pairs(c,jobs,series,bindings,used)
    bindings={k:[by_id[i] for i in ids] for k,ids in bindings.items() if not duplicates.intersection(ids)}
    return bindings,set(bindings)-old,sorted(bad),series


def _tail(points,weights,invalid,marks,at,index,rate):
    """Check a bounded closing batch without training on a gap or cap.

    A single posting can straddle a poll. Only a complete group of three
    active intervals can clear a one-step disagreement. A brief interruption
    needs two real endpoints with the same valid deadline. Never roll this
    provisional extension into a new validation or over a reset.
    """
    before=points[at]; initial=before[1];forecast=0.;active=gaps=0
    shifted=False;lo=hi=0.;latest=None
    for n in range(at+1,min(len(points),at+1+288)):
        right,u,reset=points[n];left,v,d=before
        if (type(reset) is not int or type(u) not in (int,float) or
                not 0<right-left<=1500 or not right<reset<=right+604800 or d!=reset
                or not 0<=v<=u<=100 or v>=100 or bisect_right(invalid,left)!=bisect_right(invalid,right)
                or bisect_right(marks,left)!=bisect_right(marks,right)):break
        gaps+=int(right-left>900)
        if gaps>1:break
        w=weights(left,right,index)
        if not w and u!=v:break
        before=points[n]
        if not w:continue
        active+=1
        if active>6:break
        p=w*rate;forecast+=p
        err=forecast-(u-initial)
        lo=min(lo,err);hi=max(hi,err)
        if abs(p-(u-v))>1.5 or hi-lo>1.5:break
        if hi-lo>=1-1e-8:shifted=True
        if (not shifted or active%3==0) and abs(err)<1 and u>initial:
            latest=right,u-initial,active
    return latest


def _local_holdout(points,weight,invalid,marks,start,end,seed):
    """Revalidate locally after a provisional renewal prefix stalls.

    One fixed split, not a search over successful cuts. Require six active
    training readings under a supported seed. Score a *future* group of
    three with a frozen local coefficient and a frozen constant baseline.
    All ticks must still admit one common rounding phase. This fit can
    neither train a successor nor supply a seed, credit or meter reading.
    """
    left,base,deadline=points[start]
    if base!=0:return None
    ticks=[];best=None;phase=lo=hi=0.
    for i in range(start+1,min(start+289,len(points))):
        right,u,d=points[i]
        if (type(u) not in (float,int) or not base<=u<100 or d!=deadline or not right<deadline
                or not 0<right-left<=900 or bisect_right(invalid,left)!=bisect_right(invalid,right)
                or bisect_right(marks,left)!=bisect_right(marks,right)):break
        mass=weight(left,right,1);delta=u-base
        left=right;base=u
        if not mass:
            if delta:break
            continue
        ticks.append((mass,delta))
        n=len(ticks)
        if n<6:continue
        if n==6:
            if right>end or u<3:return None
            rate=u/fsum(x for x,y in ticks);baseline=u/2
            if abs(rate/seed-1)>.15:return None
            for x,y in ticks:
                phase+=rate*x-y;lo=min(lo,phase);hi=max(hi,phase)
        else:
            phase+=mass*rate-delta;lo=min(lo,phase);hi=max(hi,phase)
        if hi-lo>=1-1e-8:break
        if n<9:continue
        if n==9:
            moved=fsum(y for x,y in ticks[6:]);pred=rate*fsum(x for x,y in ticks[6:])
            if abs(pred-moved)+1e-8>=min(moved,abs(baseline-moved)):return None
        if right>end:best=right,u,rate,n-6
        if n==24:break
    return best


def _resume(points,weight,window,invalid,marks,at,index,rate):
    """A meter-only posting ends a batch, not the rest of the cycle.

    Quarantine the entire step. Keep only the pre-existing frozen slope;
    never use the jump as a feature, a training example or a budget. New
    activity must independently support that slope. No search for easier
    boundaries, no transferable approval, no debit beyond a supported cut.
    """
    left,base,deadline=points[at]
    anchor=latest=None
    for i in range(at+1,len(points)):
        right,u,d=points[i]
        if (type(u) not in (float,int) or not 0<=base<=u<100 or type(d) is not int
                or d!=deadline or not right<d<=right+604800 or not 0<right-left<=900
                or bisect_right(invalid,left)!=bisect_right(invalid,right)
                or bisect_right(marks,left)!=bisect_right(marks,right)):break
        w=weight(left,right,index)
        if not w:
            if window(left,right):break
            if u!=base:
                if u-base!=1:break
                if latest:yield latest
                anchor=right;initial=u;latest=None
                active=groups=0;phase=lo=hi=0.
                forecast=actual=error=baseline=0.
                pmin=ymin=float('inf');pmax=ymax=0.
                qualified=False
        else:
            if anchor is None:break
            active+=1
            predicted=w*rate;delta=u-base
            if abs(predicted-delta)>1+1e-8:break
            phase+=predicted-delta
            lo=min(lo,phase);hi=max(hi,phase)
            moved=u-initial
            if (active>=3 and moved>=1 and hi-lo<1-1e-8
                    and abs(phase)<=max(.5,.15*moved)):
                latest=anchor,right,moved,active,'meter-resume'
            # Sparse workloads can post in different polls. Compare fixed,
            # disjoint six-active-poll forecasts against zero and the mean
            # of *preceding* groups. A partial group can only veto its tail.
            forecast+=predicted;actual+=delta
            if active%6==0:
                if abs(forecast-actual)>1+1e-8:break
                prior=(moved-actual)/groups if groups else 0.
                groups+=1;error+=abs(forecast-actual);baseline+=abs(prior-actual)
                pmin=min(pmin,forecast);pmax=max(pmax,forecast)
                ymin=min(ymin,actual);ymax=max(ymax,actual)
                qualified=(groups>=3 and moved>=2 and ymax>ymin and pmax-pmin>1e-8
                           and error+1e-8<min(moved,baseline)
                           and abs(phase)<=max(1.,.15*moved))
                forecast=actual=0.
            if qualified and abs(forecast-actual)<=1+1e-8 and abs(phase)<=max(1.,.15*moved):
                latest=anchor,right,moved,groups,'meter-batches'
        left,base=right,u
    if latest:yield latest


def restore(c,low,stamp,proof,results,credits,marks,audit,refined,protected):
    samples=list(telemetry.weekly(c,low,stamp))
    times=[p[0] for p in samples]; marks=sorted(marks)
    # Corroborate competing counters through collection, including later
    # arrivals. The debit itself may use only receipts through its endpoint.
    jobs=list(pooled._entries(c,times[0],stamp,proof,set()))
    if all(j[2] in results or j[1]>times[-1] for j in jobs):return
    bindings,pairs,invalid,series=_proofs(c,times[0],stamp,jobs)
    # Narrow only an actual increment with a preceding checkpoint on the
    # same route. The first observed event is not an exclusive lower bound.
    prior={k for k, in c.execute("""select x.rowid from ledger x where x.calls>1 and exists
        (select 1 from ledger y where y.route=x.route and y.id=x.id and y.last_at<x.first_at)""")}
    details={k:(t,r) for k,t,r in c.execute("""select receipt,
        case when started>0 and started<=ended then started end,reason from signal_attempt
        where ended>? and ended<=? and provider='openai-codex'""",(times[0],stamp))}
    ledger={k:(route,reason) for k,route,reason in c.execute('select rowid,route,reason from ledger')}
    # A wider search can make a previous local match ambiguous. Even then
    # none of the already priced owner's receipts becomes free for reuse.
    locked={i for k in results for i in protected.get(k,())}
    owners=defaultdict(set)
    for k,rows in bindings.items():
        tag=rows[0][2][:2]
        if all(tag):owners[ledger[k][0]].add(tag)
    def proven(key,rows):
        route,reason=ledger[key]
        return (len(owners[route])<=1 and not any(r[1] in locked for r in rows)
                and reason==sum(details[r[1]][1] for r in rows))
    # Budgets over the maximal non-decreasing run are shared even if two
    # estimators qualify on different, overlapping subranges.
    cycles={};cap={};boundary=0
    for i,(t,u,d) in enumerate(samples):
        if type(u) not in (int,float) or not 0<=u<=100 or type(d) is not int:
            boundary=i+1;continue
        if i>boundary and (samples[i-1][2]!=d or samples[i-1][1]>u):boundary=i
        cycles[t]=times[boundary]
        cap[times[boundary]]=t,u-samples[boundary][1]

    events=sorted((t,k,weighted.weights(m,x)) for m,group in series.items() for t,k,tag,x in group)
    dates=[r[0] for r in events];ends=[r[1] for r in jobs]
    def weight(a,b,j):return fsum(x[j] for _,_,x in events[bisect_right(dates,a):bisect_right(dates,b)])
    def window(a,b):return jobs[bisect_right(ends,a):bisect_right(ends,b)]
    def price(left,right,amount,j,rate,claims):
        # Recompute the *local* remaining reserve after assigning exactly
        # the receipts in this window. A spanning increment needs separate
        # support on both sides, never a debit against just the later meter.
        selected=window(left,right)
        covered=set()
        for _,_,k,*_ in selected:
            if k in results:
                ids=protected.get(k) or {r[1] for r in bindings.get(k,())}
                covered.update(ids)
        requested={}
        for k,rows in claims.items():
            part=[r for r in rows if left<r[0]<=right]
            if not part:continue
            covered.update(r[1] for r in part)
            requested[k]=fsum(event_weights[r[1]][j] for r in part)
        if not requested:return {},0.
        mass=events[bisect_right(dates,left):bisect_right(dates,right)]
        cost=fsum(v[j] for _,_,v in mass)
        if not cost:return None
        limit=min(rate,amount/cost)
        reserve=fsum(v[j] for _,k,v in mass if k not in covered)*limit
        spent=fsum(results.get(r[2],0.) for r in selected)
        available=amount-reserve-spent
        if available<=1e-8:return None
        unit=min(limit,available/fsum(requested.values()))
        adds={k:w*unit for k,w in requested.items()}
        if fsum(adds.values())+reserve+spent>amount+1e-8:return None
        return adds,reserve

    event_weights={k:v for _,k,v in events}
    def debit(left,right,amount,j,rate,method,anchor,checks):
        selected=window(left,right)
        if not selected or all(r[2] in results for r in selected):return
        if anchor not in cycles or cycles.get(right)!=cycles[anchor]:return
        if bisect_right(marks,anchor)!=bisect_right(marks,right):return
        base=cycles[anchor];stop,ceiling=cap[base]
        claims={};narrow={};spanning={}
        for first,last,key,x,m,n,op in selected:
            rows=bindings.get(key)
            if key in results or not rows or not proven(key,rows):continue
            start=min(r[0] for r in rows);finish=max(r[0] for r in rows)
            if start<=anchor or not left<finish<=right:continue
            if first<=anchor:
                if n<2 or key not in prior or not all(rows[0][2][:2]):continue
                lower=min(int(details[r[1]][0] or 0) for r in rows)
                if not anchor<lower<=last:continue
                narrow[key]=lower
            elif method=='reserve' and key not in pairs:continue
            if start<=left:spanning[key]=rows
            claims[key]=rows
        if not claims:return
        previous={}
        if spanning:
            prior_amount=samples[bisect_left(times,left)][1]-samples[bisect_left(times,anchor)][1]
            earlier=price(anchor,left,prior_amount,j,rate,spanning)
            if earlier is None:
                for k in spanning:claims.pop(k);narrow.pop(k,None)
            else:previous=earlier[0]
        priced=price(left,right,amount,j,rate,claims)
        if not priced:return
        adds,reserve=priced
        if adds.keys()!=claims.keys():return
        for k,v in previous.items():adds[k]+=v
        balance=ceiling-fsum(results.get(r[2],0.) for r in window(base,stop))
        if fsum(adds.values())>balance+1e-8:return
        results.update(adds)
        locked.update(r[1] for rows in claims.values() for r in rows)
        if refined is not None:refined.update(narrow)
        if audit is not None:
            audit.append(dict(start=left,end=right,method=method,checks=checks,provisional=True,
                              matched=len(adds),increments=len(selected),added=len(adds),
                              reserved_pp=reserve,observed=amount,refined=len(narrow),
                              prefix_debit=fsum(previous.values())))
    for start,end,amount,j,rate,method in credits:
        at=bisect_left(times,end)
        if at==len(times) or times[at]!=end:continue
        if method=='meter-renewal':
            extension=_local_holdout(samples,weight,invalid,marks,bisect_left(times,start),end,rate)
            if extension:
                right,used,local,checks=extension
                if used>amount:
                    debit(end,right,used-amount,j,local,'renewal-holdout',start,checks)
            continue
        debit(start,end,amount,j,rate,'reserve',start,0)
        closing=_tail(samples,weight,invalid,marks,at,j,rate)
        if closing:
            right,moved,checks=closing
            debit(end,right,moved,j,rate,'closing',start,checks)
    # Add-only, after all prior recovery paths. A quiet jump cannot be
    # mistaken for an interrupted poll or spent by a spanning counter.
    for start,end,amount,j,rate,method in credits:
        at=bisect_left(times,end)
        if at==len(times) or times[at]!=end:continue
        for left,right,moved,checks,source in _resume(samples,weight,window,invalid,marks,at,j,rate):
            debit(left,right,moved,j,rate,source,left,checks)

def predictions(c, low, stamp, proof, results, credits, marks, protected, tentative, hints):
    """Display only. No writeback, validation credit or synthetic meter tick.

    A non-null hint beside an existing pp marks that SAME amount as tentative.
    Otherwise it is a token prediction, not a debit. Rebuild both every image.
    """
    hints.update((k, results[k]) for k in tentative if k in results and 0 < results[k] <= 100)
    samples = list(telemetry.weekly(c, low, stamp))
    if not samples:return
    jobs = list(pooled._entries(c, samples[0][0], stamp, proof, set()))
    if not any(job[2] not in results for job in jobs):return
    bindings, _, bad, series = _proofs(c, samples[0][0], stamp, jobs)
    # Account for matches made in narrower windows, even when a wider
    # replay no longer has an unambiguous attribution for that receipt.
    locked = {i for k in results for i in protected.get(k, ())}
    locked.update(row[1] for k in results for row in bindings.get(k, ()))
    tags = defaultdict(set)
    ledger = {k:(route, reason) for k,route,reason in c.execute('select rowid,route,reason from ledger')}
    for k, rows in bindings.items():
        tags[ledger[k][0]].update(row[2][:2] for row in rows if all(row[2][:2]))
    reasons = dict(c.execute("""select receipt,reason from signal_attempt
        where ended>? and ended<=? and provider='openai-codex'""",(samples[0][0],stamp)))
    # Only a slope may cross a renewal. Never learn from prior predictions,
    # a stored quota balance or a provisional renewal/closing extrapolation.
    rates = sorted((end, j, rate) for _,end,_,j,rate,method in credits
                   if method in ('block','meter','meter-triplets') and rate>0)
    if not rates:
        rates = _bootstrap(samples, series, bad, marks)
    ends = [t for t,_,_ in rates]
    if not ends:return
    for first,last,k,x,model,n,_ in jobs:
        if k in results:continue
        rows = bindings.get(k)
        if not rows or len(rows)!=n or any(row[1] in locked for row in rows):continue
        route, reason = ledger[k]
        if len(tags[route])>1 or reason!=sum(reasons[row[1]] for row in rows):continue
        # Prefer the latest preceding fit. An initial fit may also fill its
        # own early history. A stale rate isn't evidence for a new workload.
        t,j,rate = rates[max(0, bisect_right(ends,last)-1)]
        if abs(t-last)>7*86400:continue
        value = weighted.weights(model,x)[j]*rate
        if 0<value<=100:
            hints[k]=value
            locked.update(row[1] for row in rows)


def _bootstrap(samples, series, bad, marks):
    """Before first calibration: coarse empirical scale for display only.

    Include unassigned work in the denominator. Discard interruptions,
    unobserved jumps and capped or contradictory samples, not the workload.
    """
    events = sorted((t,weighted.weights(model,x)[1]) for model,group in series.items()
                    for t,_,_,x in group)
    times = [t for t,_ in events]
    marks = sorted(marks)
    rates = []
    mass = moved = active = 0
    for (a,u,d),(b,v,e) in zip(samples,samples[1:]):
        lo,hi = bisect_right(times,a),bisect_right(times,b)
        if (not pooled.groupfit._valid((a,u,d),604800) or not pooled.groupfit._valid((b,v,e),604800)
                or d!=e or not 0<b-a<=900 or not u<=v<100 or (lo==hi and u!=v)
                or bisect_right(bad,a)!=bisect_right(bad,b)
                or bisect_right(marks,a)!=bisect_right(marks,b)):
            mass = moved = active = 0
            continue
        if lo==hi:continue
        mass += fsum(w for _,w in events[lo:hi])
        moved += v-u
        active += 1
        if active>=3 and moved>=2 and mass>0:
            rates.append((b,1,moved/mass))
    return rates
