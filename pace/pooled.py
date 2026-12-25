"""Private weekly attribution. Two independent views of one workload.

Post-call receipts timestamp the calibration features; cumulative counters
identify owners. They are never added together. The observer includes work
without a session, e.g. compression: that mass stays outside the ranking.
"""
import json
import math
from collections import deque

import weighted
import groupfit
import telemetry


MODELS = frozenset(weighted._RATES)


def supported(model):
    return isinstance(model,str) and weighted.canonical(model) in MODELS


def vector(model, inp, out, hit, write, reasoning):
    if (not supported(model) or any(type(x) is not int or x<0 or x>2**53
            for x in (inp,out,hit,write,reasoning)) or write or reasoning>out or not inp+out+hit):
        return None
    return inp,out,hit  # no second charge for reasoning


def dot(x,y):
    return math.fsum(a*b for a,b in zip(x,y))


def fit(train):
    # One common non-negative rate vector, not one parameter per task/model.
    # L2 on unit columns limits unstable trade-offs between input and cache.
    # Coordinate descent on ||y-Xb||² + .05||b||², no intercept or API prices.
    cols=list(zip(*(x for x,y in train)))
    norms=[math.sqrt(dot(col,col)) for col in cols]
    if not all(norms) or any(sum(v>0 for v in col)<3 for col in cols):return None
    weights=[0.]*3
    residual=[y for x,y in train]
    for _ in range(192):
        change=0.
        for j,col in enumerate(cols):
            d=max(0.,(dot(col,residual)/norms[j]+weights[j])/1.05)-weights[j]
            change=max(change,abs(d))
            weights[j]+=d
            residual=[r-d*v/norms[j] for r,v in zip(residual,col)]
        if change<1e-9:break
    if min(weights)<=0 or max(map(abs,residual))>1+1e-8:return None
    return tuple(w/n for w,n in zip(weights,norms))


def validated(checks, train):
    if len(checks)<3:return False
    ps,ys=zip(*checks)
    if sum(ys)<2 or max(ys)==min(ys) or max(ps)-min(ps)<1e-8:return False
    average=sum(v for x,v in train)/len(train)
    err=sum(abs(p-y) for p,y in checks)
    return (max(abs(p-y) for p,y in checks)<=1+1e-8 and
            err+1e-8<min(sum(ys),sum(abs(average-y) for y in ys)) and
            abs(sum(ps)-sum(ys))<=max(1.,.15*sum(ys)))


def _receipts(c,low,stamp):
    return c.execute("""select ended,kind,receipt,model,inp,outp,rd,wr,reason,total,lost,available_at,sid,aux,profile
        from signal_attempt where outcome in ('success','stream','completed') and provider='openai-codex'
        and ended>? and ended<=? order by ended,uid""",(low,stamp))


def _entries(c,low,stamp,proof,confirmed):
    for key,first,last,route,origin,provider,model,op,role,n,*amounts in c.execute("""
        select rowid,first_at,last_at,route,origin,provider,model,operation,task,calls,inp,outp,rd,wr,reason
        from ledger where last_at>? and last_at<=? order by last_at,rowid""",(low,stamp)):
        if provider!='openai-codex':continue
        value=vector(model,*amounts)
        if not value or type(n) is not int or n<1 or not route:continue
        if origin=='não confirmado' and route in proof:
            op=proof[route]
            if role!=('auxiliar' if op in telemetry.AUX else 'principal'):continue
            confirmed.add(key)
        elif origin!='assinatura':continue
        if op not in ('principal','voice_chat',*telemetry.AUX):continue
        yield first,last,key,value,model,n,op


def flat_outage(prev,cur,marks,segment):
    start,u,r=prev; end,v,s=cur
    return (900<end-start<=1500 and r==s and u==v and 0<u<100
            and groupfit._valid(prev,604800) and groupfit._valid(cur,604800)
            and not any(start<t<=end for t in marks)
            and segment.provisional() is not None and not segment.recovered_gap)


def project(c,epoch,stamp,diagnostic=None,*,alternative=False,audit=None):
    # Only the paired default route has the corresponding observer. No
    # dependency on another profile or the wall clock during serialization.
    row=c.execute("select v from pace_meta where k='codex_routes'").fetchone()
    if not row or not telemetry.columns(c,'signal_attempt'):return None
    cut,at,proof=json.loads(row[0])
    if ((cut,at)!=(epoch,stamp) or list(c.execute('select agent,t,ok from coverage'))!=[('default',stamp,1)]
            or groupfit.unscoped(c,stamp) or c.execute("""select 1 from ledger where
            typeof(first_at)!='integer' or typeof(last_at)!='integer' or first_at<=0 or first_at>last_at limit 1""").fetchone()):return None
    low=max(epoch+1,stamp-90*86400)
    meters=iter(telemetry.weekly(c,low,stamp)); prev=next(meters,None)
    if prev is None:return None
    confirmed=set(); results={}; report=None
    events=iter(_receipts(c,prev[0],stamp)); event=next(events,None)
    jobs=iter(_entries(c,prev[0],stamp,proof,confirmed)); job=next(jobs,None)
    history=deque(maxlen=12)
    seen=set()
    def begin(point):
        # No balance, observations spanning a gap, validation or budget is
        # inherited. Historic complete blocks can regularize a new fit only.
        return Experiment(point,history,diagnostic)
    trial=begin(prev)
    segment=weighted.Segment(prev[0])
    extra=[]
    spans=[]
    supplemental=0
    anchor=prev[1]
    capped=None
    marks=set()
    if {'kind','available_at'}<=telemetry.columns(c,'signal_monitor'):
        marks.update(t for t, in c.execute("select t from signal_monitor where kind='CONSUMED_VERIFIED' and available_at<=?",(stamp,)))
    if telemetry.columns(c,'counters'):
        marks.update(int(k[5:]) for k,v in c.execute("select k,v from counters where k glob 'mark:*'") if int(v.split(':')[0])<=stamp)
    keys=[]
    def settle(used):
        nonlocal supplemental
        # The primary may hold a batch and release it several blocks later.
        # Wait for it before filling holes. Bound *both* methods jointly.
        if not keys or type(used) not in (float,int) or type(anchor) not in (float,int):
            spans.clear(); keys.clear()
            return None
        available=used-anchor-math.fsum(results[k] for k in keys if k in results)
        for span in [*spans,segment]:
            before=len(results)
            status=span.publish(results,available,audit=audit)
            if len(results)>before:
                supplemental+=len(results)-before
            available=used-anchor-math.fsum(results[k] for k in keys if k in results)
        spans.clear(); keys.clear()
        return status
    def finish_block(point,partial=False):
        nonlocal segment
        eligible=trial.calls>=2 and sum(job[0]>trial.left for job in extra)>=2
        # Score only predictions available before this complete block. Keep
        # each frozen primary fit separate, including after a drift reset.
        y=point[1]-trial.base
        compare=eligible and not partial and segment.training and trial.ready and trial.model
        if (trial.bad or (extra and not trial.calls) or
                not segment.close(y,eligible,partial)):
            # Do not let a faulty block invalidate a qualified earlier prefix.
            # Never backfill through a receipt loss, duplicate or outlier.
            spans.append(segment)
            segment=weighted.Segment(point[0],segment.seed())
        else:
            if compare:
                segment.compare(trial.model,dot(trial.x,trial.model),y,[item[2] for item in extra])
            for item in extra:segment.add(item[:6], item[6])
    for cur in meters:
        right,used,reset=cur
        outage=flat_outage(prev,cur,marks,segment)
        valid=(groupfit._valid(prev,604800) and groupfit._valid(cur,604800) and
               prev[2]==reset and prev[1]<=used and (0<right-prev[0]<=900 or outage))
        tick_weight=0.
        while event and event[0]<=right:
            end,kind,receipt,model,inp,out,hit,wr,reason,total,lost,available,sid,aux,profile=event
            event=next(events,None)
            if not valid:continue
            x=vector(model,inp,out,hit,wr,reason)
            if (not x or kind not in ('post_api_request','post_auxiliary_call') or not receipt
                    or receipt in seen or lost!=0 or total!=sum(x) or type(available) is not int
                    or available>stamp or not (-1<=available-end<=900 or (outage and 900<available-end and available<=right))):
                trial.bad=True; continue
            seen.add(receipt)
            trial.accumulate(x)
            if segment.renewed and segment.seed_fit:
                tick_weight+=weighted.weights(model,x)[segment.seed_fit[0]]
            segment.observe(model,x,end,receipt,(profile,sid,kind,aux))
        if outage and not trial.bad:
            segment.recovered_gap=True
            segment.lower=segment.upper=segment.predicted-segment.moved
            segment.delayed=True
            trial.outage=True
        if valid and not trial.bad:segment.meter(tick_weight,used-prev[1],right)
        while job and job[1]<=right:
            if valid:
                trial.add(job[:4])
                keys.append(job[2])
                if not trial.bad:extra.append(job)
            job=next(jobs,None)
        if not valid:
            if cur[1]<prev[1] and reset==prev[2]:history.clear()
            # The final valid fragment before a reset must not disappear as
            # soon as the next reading arrives. It never trains a coefficient.
            # A last partial block can veto its own publication but cannot
            # train (or replace) the last full fit used to propose a seed.
            prior_seed=segment.seed()
            if prev[0]>trial.left and groupfit._valid(prev,604800):
                finish_block(prev,partial=True)
                if not trial.outage:results.update(trial.evaluate(prev,partial=True))
            settle(prev[1])
            renewal=(reset!=prev[2] and 0<right-prev[0]<=900 and
                     groupfit._valid(prev,604800) and groupfit._valid(cur,604800) and
                     (right>=prev[2] or (prev[1]>0 and used==0)))
            anchor=used
            # 100 is censored and must never train. Park only the last
            # qualified slope for one adjacent, explicitly verified reset.
            verified=(reset!=prev[2] and used==0 and 0<right-prev[0]<=900
                      and groupfit._valid(cur,604800) and any(prev[0]<t<=right for t in marks))
            carry=capped if verified and prev[1]==100 else None
            capped=(prior_seed if used==100 and prev[2]==reset and groupfit._valid(prev,604800)
                    and not trial.bad and 0<right-prev[0]<=900 else None)
            segment=weighted.Segment(right,prior_seed if renewal else carry)
            segment.renewed=bool(verified and segment.seed_fit)
            extra.clear()
            trial=begin(cur)
        elif right-trial.left>=7200:
            # The gap contributes no validation or training. Restart the
            # primary at a real endpoint; the supplemental slope stays frozen.
            finish_block(cur,partial=segment.recovered_gap)
            extra.clear()
            if trial.outage:trial=begin(cur)
            else:results.update(trial.finish(cur))
        prev=cur
    if prev[0]>trial.left and groupfit._valid(prev,604800):
        finish_block(prev,partial=True)
        if not trial.outage:results.update(trial.evaluate(prev,partial=True))
    recovered=settle(prev[1])
    if groupfit._valid(prev,604800) and prev[2]>stamp:
        report=recovered or trial.report()
    # Do not replace a previously selected calibration or on-disk primary
    # with a supplemental-only map. Different estimators have distinct gates.
    if supplemental and supplemental==len(results) and alternative:return None
    if not results and not (report and report[2] and confirmed):return None
    return results,confirmed,report


class Experiment:
    def __init__(self,point,history,diagnostic):
        self.left,self.base,_=point
        self.outage=False
        self.diagnostic=diagnostic
        self.prior=[(x,y) for t,x,y in history if self.left-604800<=t<=self.left]
        self.history=history
        self.train=deque(maxlen=48); self.checks=deque(maxlen=6)
        self.model=None; self.ready=False
        self.excluded=self.errors=self.assigned=0
        # Warm start only the coefficients. Re-qualify on distinct current
        # blocks, including flat readings. Never inherit a balance or a pass.
        if len(self.prior)>=6 and sum(y for x,y in self.prior)>=6:
            self.model=fit(self.prior)
            if self.model:self.train.extend(self.prior)
        self.start=math.inf;self.spent=self.budget=0.
        self.pending={};self.waiting=0
        self.clear()

    def clear(self):
        self.x=[0]*3; self.calls=0; self.bad=False; self.jobs=[]

    def accumulate(self,x):
        self.x=[a+b for a,b in zip(self.x,x)];self.calls+=1

    def add(self,job):
        if len(self.jobs)>=2048:self.bad=True
        else:self.jobs.append(job)

    def finish(self,point):
        result=self.evaluate(point)
        self.left,self.base,_=point
        self.clear()
        return result

    def evaluate(self,point,partial=False):
        right,used,_=point
        y=used-self.base
        # The app counts blocks with two fully contained subscription rows.
        # A crossing counter is not a timed feature. Only its exact receipts
        # are used for training; price the whole row once, after it closes.
        inside=[x for first,last,key,x in self.jobs if first>self.left]
        if not self.jobs and not self.calls and not y:return {}
        eligible=len(inside)>=2 and self.calls>=2 and not partial
        if (self.bad or not self.calls or
                any(sum(x[j] for x in inside)>1.25*self.x[j]+2000 for j in range(3))):
            self.excluded+=1
            self.start=math.inf
            if self.bad or (not self.calls and (y or self.jobs)):
                self.ready=False;self.checks.clear()
            return {}
        if not eligible and not self.ready:
            if not partial:self.excluded+=1
            return {}
        item=(tuple(self.x),y)
        if self.model is None:
            self.train.append(item)
            if len(self.train)>=6 and sum(v for _,v in self.train)>=6:
                self.model=fit(self.prior+list(self.train)) or fit(self.train)
            self.history.append((right,*item))
            return {}
        p=dot(self.x,self.model)
        if eligible and self.diagnostic is not None:self.diagnostic.append((right,p,y,self.ready))
        if abs(p-y)>1+1e-8:
            if partial:return {}
            self.errors+=1; self.excluded+=1; self.model=None; self.ready=False
            self.train.clear(); self.checks.clear(); self.prior=[]; self.history.clear()
            self.start=math.inf
            return {}
        publish=self.ready
        if eligible:
            self.history.append((right,*item))
            self.checks.append((p,y))
            self.ready=validated(self.checks,self.train)
        if not self.ready:
            # After a real regime change stop trying a stale model. Flat
            # windows with no resolving power aren't evidence of drift.
            if len(self.checks)==6 and sum(v for _,v in self.checks)>=6 and len({v for _,v in self.checks})>1:
                self.model=None; self.train.clear(); self.checks.clear();self.prior=[]
                self.errors+=1
            self.start=math.inf
            return {}
        if not publish or self.start==math.inf:
            self.start=right; self.spent=self.budget=0.
            self.pending.clear();self.waiting=0
            return {}
        self.budget+=y
        values={k:dot(v,self.model) for first,last,k,v in self.jobs if first>self.start}
        # Keep fractions across flat readings. No scaling to the target:
        # withhold the entire batch until the independent meter covers it.
        # An unfinished block never contributes to training or Android counts.
        self.pending.update(values)
        if eligible and y>0 and inside:self.waiting+=1
        amount=math.fsum(self.pending.values())
        if not amount or self.spent+amount>self.budget:return {}
        self.assigned+=self.waiting;self.spent+=amount
        batch=self.pending;self.pending={};self.waiting=0
        return batch

    def report(self):
        reason=('active' if self.ready else 'validating' if self.model else
                'unstable' if self.errors else 'collecting')
        return ('week',reason,len(self.train),len(self.checks),self.assigned,self.excluded,self.errors,self.ready)

def android_evidence(c,samples,values,confirmed,report):
    """Mirror Calibration.kt for the *phone* series, never use it to fit."""
    jobs=iter((first,last,key) for first,last,origin,key in c.execute(
        'select first_at,last_at,origin,rowid from ledger order by first_at')
        if origin=='assinatura' or key in confirmed)
    job=next(jobs,None); prev=used=renewal=start=blocks=assigned=base=0
    for t,u,r in samples:
        same=r==renewal and t<r<=prev+604800 and used<=u<100
        if not same or not 0<t-prev<=900:
            if not same:blocks=0
            start=t;base=u
        elif t-start>=7200:
            count=0;estimated=False
            while job and job[0]<=t:
                first,last,key=job
                if first>start and last<=t:
                    count+=1
                    estimated |= key in values
                job=next(jobs,None)
            if count>=2:
                blocks+=1
                if estimated and u>base:assigned+=1
            start=t;base=u
        prev,used,renewal=t,u,r
    return report[2]+report[3]<=blocks and report[4]<=assigned