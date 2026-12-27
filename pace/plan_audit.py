"""Aggregate-only, read-only local weekly replay. No profile or phone access."""
from collections import defaultdict
import json
from math import fsum
from pathlib import Path
import sqlite3
import sys

if __name__ == '__main__':
    if not sys.flags.isolated or not sys.dont_write_bytecode:
        raise SystemExit('Use python3 -IB plan_audit.py')
    sys.path.insert(0, str(Path(__file__).resolve().parent))
import calibration
import telemetry
import pooled


def report(c, epoch, stamp):
    samples = list(telemetry.weekly(c, epoch+1, stamp))
    if not samples:
        return {'status': 'no_reading'}
    last, used, reset = samples[-1]
    start, baseline = last, used
    gaps = 0
    for at, value, renewal in reversed(samples[:-1]):
        if renewal != reset:
            break
        gaps += int(start-at > 900 or value > baseline)
        start, baseline = at, value
    audit = []; refined = {}
    primary_status = []
    alternative = pooled.Alternative(c, calibration.shares(c, epoch, stamp, [], primary_status))
    replay = pooled.project(c, epoch, stamp, alternative=alternative, audit=audit, refined=refined)
    if replay is None or not replay[0]:
        return {'status': 'no_pooled_result', 'last': last, 'gaps': gaps}
    shares, confirmed, status = replay
    if alternative.current: status = primary_status[0] if primary_status else None
    groups = defaultdict(list)
    pending = 0
    for row in c.execute(telemetry.v2_queries(include_rowid=True)['ledger']):
        first, end, key = row[14], row[15], row[-1]
        first = refined.get(key, first)
        if end > last:
            pending += 1
        elif start <= first <= end:
            ok = first > start and (row[6] == 'assinatura' or key in confirmed)
            groups[row[2:5]].append(shares.get(key) if ok else None)
    observed = used-baseline if not gaps and start < last and last <= stamp < reset else None
    out = dict(status=status[1] if status else 'no_status', first=start, last=last,
               collected=stamp, gaps=gaps, observed=observed, pending_rows=pending,
               segments=[s for s in audit if s['start'] >= start])
    for kind in ('chat', 'rotina'):
        population = [v for k,v in groups.items() if k[2] == kind]
        good = [fsum(v) for v in population if None not in v and fsum(v) <= 100]
        out[kind] = dict(total=len(population), complete=len(good), pp=fsum(good))
    if observed is not None:
        out['difference'] = observed-out['chat']['pp']-out['rotina']['pp']
    return out


if __name__ == '__main__':
    db = Path.home()/'.local/state/hermes-pace/pace.db'
    with sqlite3.connect(db.as_uri()+'?mode=ro', uri=True) as c:
        c.execute('pragma query_only=on')
        c.execute('begin')
        if c.execute('pragma quick_check').fetchall() != [('ok',)]:
            raise SystemExit('Falha de integridade')
        stamp = c.execute("select v from pace_meta where k='last_good'").fetchone()[0]
        print(json.dumps(report(c, telemetry.epoch(c), stamp), allow_nan=False))
