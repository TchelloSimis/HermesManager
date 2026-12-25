"""Offline, retrospective identification test. No prices, network, service or writes to sources.

Freeze before inspecting scores: primary = 24 h, 0 lag. Sensitivity only:
6 h, +15 and +60 min. Require 12 prior blocks from >=3 cycles, test >=5
cycles, >=10% MAE gain over each control and win in most test cycles.
Even then, aggregate fit is insufficient. Require >=20 clean positive,
single-root, independent checks in >=5 held-out cycles and <=10% of scored
blocks over-allocated before clipping. Reject rather than extrapolate.
"""
import bisect
import collections
import math
import secrets
import sqlite3
import statistics
import time
from contextlib import closing
from dataclasses import dataclass
from pathlib import Path
import telemetry as t

DAY=86400
SP=10800
SUB='assinatura'
OTHER='outro provedor'


@dataclass
class Block:
    start:int
    cycle:int
    used:float


def windows(samples,width):
    """Whole SP blocks only, covered through both edges. Increments belong
    to the closing observation (left,right]. Gaps don't create new cycles."""
    times=[v[0] for v in samples]
    if not times:return []
    cycles=[0];segments=[0]
    for (a,x,r),(b,y,s) in zip(samples,samples[1:]):
        reset=abs(s-r)>=3600
        gap=reset or not 0<b-a<=900 or y<x or x>=100 or s<=b or r<=a
        cycles.append(cycles[-1]+int(reset))
        segments.append(segments[-1]+int(gap))
    blocks=[]
    start=((times[0]-SP+width-1)//width)*width+SP
    for left in range(start,times[-1]-width+1,width):
        right=left+width
        i=bisect.bisect_right(times,left)-1
        j=bisect.bisect_left(times,right)
        if i<0 or j>=len(times) or segments[i]!=segments[j]:continue
        k=bisect.bisect_right(times,right)-1
        blocks.append(Block(left,cycles[i],samples[k][1]-samples[i][1]))
    return blocks


def volumes(rows,width,lag):
    """Containment, never split a cumulative counter in proportion to time.
    x=(calls, noncached inputs, output, cache read) in fixed units. No reasoning
    addition, no unverified providers. No cache write on the sampled plan.
    """
    groups=collections.defaultdict(dict)
    potential=collections.defaultdict(set)
    for row in rows:
        _,_,agent,root,_,_,origin,_,calls,inp,outp,rd,wr,_,first,last,_=row
        if origin==OTHER:continue
        key=(agent,root)
        if not 0<first<=last:
            potential[None].add(key);continue
        a=(first+lag-SP)//width*width+SP
        b=(last+lag-SP)//width*width+SP
        for at in range(a,b+1,width):potential[at].add(key)
        if origin!=SUB or a!=b or None in (calls,inp,outp,rd) or wr:continue
        values=groups[a].setdefault(key,[0.]*4)
        for k,v in enumerate((calls,inp/1e6,outp/1e5,rd/1e7)):values[k]+=v
    return groups,potential


def total(group):
    return [sum(x[i] for x in group.values()) for i in range(4)]


def dot(a,b):return sum(x*y for x,y in zip(a,b))


def nnls(train):
    """Small nonnegative least squares with intercept; solve normal equations
    by constrained coordinate descent. Used only for this offline diagnostic."""
    xs,ys=zip(*train);columns=list(zip(*xs))
    gram=[[dot(c,d) for d in columns] for c in columns]
    target=[dot(c,ys) for c in columns];weights=[0.]*len(columns)
    for _ in range(3000):
        movement=0
        for i,row in enumerate(gram):
            if not row[i]:continue
            value=max(0.,weights[i]+(target[i]-dot(row,weights))/row[i])
            movement=max(movement,abs(value-weights[i])*math.sqrt(row[i]))
            weights[i]=value
        if movement<1e-7:return weights
    raise ArithmeticError('NNLS did not converge')


def evaluate(blocks,rows,width,lag):
    groups,possible=volumes(rows,width,lag)
    def inputs(b):return total(groups[b.start])
    def vector(b,kind):
        calls,x,y,r=inputs(b)
        if kind=='calls':return [1.,calls]
        if kind=='out':return [1.,y]
        if kind=='placebo':_,x,y,r=total(groups[b.start-DAY])
        return [1.,x,y,r]
    errors=collections.defaultdict(list)
    clean=[];all_used=assigned=0.;over=ties=multi=0
    ranks={};fits=[]
    for cycle in sorted({b.cycle for b in blocks}):
        train=[b for b in blocks if b.cycle<cycle]
        test=[b for b in blocks if b.cycle==cycle]
        if len(train)<12 or len({b.cycle for b in train})<3:continue
        fits.append(cycle)
        models={k:nnls([(vector(b,k),b.used) for b in train]) for k in ('calls','out','placebo','volume')}
        median=statistics.median(b.used for b in train)
        beta=models['volume']
        ratios=sorted(max(0,b.used-beta[0])/v for b in train if (v:=dot(beta[1:],inputs(b)[1:]))>0)
        # Keep intercept and unexplained residual outside allocations. Freeze
        # a lower-quartile multiplier on training only, not test totals.
        alpha=min(1.,ratios[(len(ratios)-1)//4]) if ratios else 0.
        for b in test:
            errors['median'].append((cycle,abs(median-b.used)))
            for key,weights in models.items():
                errors[key].append((cycle,abs(dot(weights,vector(b,key))-b.used)))
            group=groups[b.start]
            scores={root:dot(beta[1:],x[1:]) for root,x in group.items()}
            predicted=alpha*sum(scores.values());all_used+=b.used
            assigned+=min(b.used,predicted);over+=predicted>b.used+1e-8
            if b.used>0 and len(group)==1 and possible[b.start]==group.keys() and not possible[None]:
                clean.append(cycle)
            if b.used>0 and len(group)>1:
                multi+=1
                # Exchange only estimated pp between two owners, leaving
                # their counters fixed. The observed total cannot distinguish
                # these allocations, even if one follows the fitted rule.
                if max(scores.values())>min(scores.values()):ties+=1
            if scores and predicted>0 and b.used>0:
                ranks[b.start]=max(scores,key=scores.get)
    n=len(errors['volume']);mae={k:statistics.mean(x for _,x in v) for k,v in errors.items() if v}
    wins={}
    for key in mae.keys()-{'volume'}:
        wins[key]=sum(sum(e for i,e in errors['volume'] if i==cycle)<sum(e for i,e in errors[key] if i==cycle) for cycle in fits)
    gain=bool(wins) and all(mae['volume']<.9*mae[k] and wins[k]>len(fits)/2 for k in wins)
    support=len(set(clean))>=5 and len(clean)>=20 and over<=.1*n
    return dict(hours=width//3600,lag_min=lag//60,complete=len(blocks),cycles=len(fits),test=n,
                mae={k:round(v,3) for k,v in mae.items()},wins=wins,clean=len(clean),clean_cycles=len(set(clean)),
                multi=multi,permutable=ties,over=over,observed_pp=round(all_used,2),reserved_pp=round(all_used-assigned,2),
                gain=gain,support=support,eligible=gain and support and len(fits)>=5),ranks


def sole_owner(samples,rows,pad=300):
    """Even combining several model rows under a verified root, how often
    is a positive, continuous pair isolated? Do not split crossing rows."""
    intervals=[(a,b,(agent,root),origin) for _,_,agent,root,_,_,origin,*_,a,b,pp in rows if origin!=OTHER]
    positive=single=contained=0
    for (a,u,r),(b,v,s) in zip(samples,samples[1:]):
        if not (0<b-a<=900 and v>u and abs(r-s)<3600 and r>a and s>b):continue
        positive+=1
        candidates=[row for row in intervals if not row[0] or (row[0]<=b+pad and row[1]>=a-pad)]
        if len({row[2] for row in candidates})==1:
            single+=1
            contained+=all(a<x<=y<=b and origin==SUB for x,y,_,origin in candidates)
    return positive,single,contained


def report(c):
    rows=list(c.execute(t.QUERIES['ledger']))
    before=list(c.execute('select '+t.PUBLIC+' from ledger order by rowid'))
    assert len(before)==len(rows)
    for original,projected in zip(before,rows):
        assert original[:3]==projected[:3] and original[5:]==projected[5:]
    print('sessions -> roots, rows',len({x[2:4] for x in before}),len({x[2:4] for x in rows}),len(rows))
    print('children, roots, calls, no date by source',list(c.execute('''select f.category,count(distinct f.child),count(distinct f.root),sum(l.calls),sum(l.t=0)
        from family f join ledger l on l.a=f.a and l.id=f.child where f.depth>0 group by 1''')))
    print('group roots',c.execute("select count(*) from family where category='grupo' and depth=0").fetchone()[0])
    samples=list(c.execute('select t,u,r from samples order by t'))
    print('observations/unique levels',len(samples),len({r[1] for r in samples}))
    print('positive pairs, sole root, isolated subscription',sole_owner(samples,rows))
    print('plan rows/calls/in/out/read/write/reasoning by resolution',list(c.execute("select span,count(*),sum(calls),sum(inp),sum(outp),sum(rd),sum(wr),sum(reason) from ledger where origin='assinatura' group by 1")))
    for width in (DAY,DAY//4):
        blocks=windows(samples,width)
        for lag in (0,900,3600):
            result,ranks=evaluate(blocks,rows,width,lag)
            if not lag:base=ranks
            else:
                both=base.keys()&ranks.keys()
                result['top_changed/paired']=(sum(base[k]!=ranks[k] for k in both),len(both))
            print(result,flush=True)


def main():
    home=Path.home();root=home/'.hermes';stamp=int(time.time())
    profiles={'default':root/'state.db',**{n:root/'profiles'/n/'state.db' for n in ('paulo','clovis','matias','denis')}}
    with closing(sqlite3.connect(':memory:')) as c:
        t.schema(c);c.execute('create table samples(t integer primary key,u real,r integer)')
        with t.reader(home/'.local/state/hermes-pace/pace.db') as src:
            c.executemany('insert into samples values(?,?,?)',src.execute('select t,u,r from samples where t<=?',(stamp,)))
        t.capture(c,profiles,secrets.token_bytes(32),stamp)
        assert c.execute('select sum(ok) from coverage').fetchone()==(5,)
        print('stamp',stamp,t.summary(c));report(c)


if __name__=='__main__':main()
