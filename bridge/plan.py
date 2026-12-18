"""Import local weekly or five-hour quota readings; no provider clients or account files."""
import argparse
from contextlib import closing
from datetime import datetime
import json
from pathlib import Path
import sqlite3
import shlex
import os
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))
from bridge import private
import telemetry


LIMIT = 256 * 1024
WEEK = 7 * 86400
WINDOWS = {'7d': WEEK, '5h': telemetry.FIVE_HOURS}


def unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError
    return result


def readings(args):
    window = getattr(args, 'window', None)
    if args.source == 'claude-statusline':
        if window or args.provider != 'anthropic' or args.used is not None or args.reset is not None:
            raise ValueError
        payload = sys.stdin.buffer.read(LIMIT + 1)
        if len(payload) > LIMIT:
            raise ValueError
        limits = json.loads(payload.decode('utf-8'), object_pairs_hook=unique)['rate_limits']
        if not isinstance(limits, dict):
            raise ValueError
        result = {}
        for name, key in (('7d','seven_day'), ('5h','five_hour')):
            item = limits.get(key)
            if isinstance(item, dict):
                result[name] = item.get('used_percentage'), item.get('resets_at')
        return result
    reset = datetime.fromisoformat(args.reset)
    if reset.utcoffset() is None:
        raise ValueError
    return {window or '7d': (float(args.used), int(reset.timestamp()))}


def reading(args):
    # Keep the original single-window API weekly by default.
    return readings(args)[getattr(args, 'window', None) or '7d']


def store(root, provider, used, reset, window='7d'):
    store_readings(root, provider, {window: (used, reset)})


def store_readings(root, provider, values):
    if provider not in ('anthropic', 'codex') or root.absolute() != root.resolve():
        raise ValueError
    private(root, True)
    db = root.absolute() / 'pace.db'
    private(db)
    for suffix in ('-wal', '-shm', '-journal'):
        side = root / ('pace.db' + suffix)
        if side.is_symlink() or side.exists():
            private(side)
    with closing(sqlite3.connect(db.as_uri()+'?mode=rw', uri=True, timeout=2)) as c, c:
        c.execute('pragma trusted_schema=off')
        c.execute('begin immediate')
        if c.execute("select 1 from sqlite_master where type in ('view','trigger')").fetchone():
            raise ValueError
        meta = dict(c.execute("select k,v from pace_meta where k in ('format','provider','epoch','last_good')"))
        if meta.get('format') != 'pace-public-v2' or meta.get('provider') != provider:
            raise ValueError
        now = int(time.time())
        cut, at = meta.get('epoch'), meta.get('last_good')
        if type(cut) is not int or type(at) is not int or not (0 < cut < now and cut <= at <= now):
            raise ValueError
        # A missing or unusable window is not a zero and never causes pruning
        # of its series. Valid siblings share the same clock and transaction.
        valid = {}
        for window, (used, reset) in values.items():
            if (window in WINDOWS and type(used) in (int, float) and 0 <= used <= 100
                    and type(reset) is int and now < reset <= now + WINDOWS[window]
                    and (window != '5h' or now-at <= 900)):
                valid[window] = used, reset
        if not valid:
            raise ValueError
        if [r[1] for r in c.execute('pragma table_info(samples)')] != ['t', 'u', 'r']:
            raise ValueError
        if '7d' in valid:
            if c.execute('select 1 from samples where t>?', (now,)).fetchone():
                raise ValueError
            c.execute('delete from samples where t<?', (max(cut+1, now-90*86400),))
            c.execute('insert or replace into samples(t,u,r) values(?,?,?)', (now, *valid['7d']))
        if '5h' in valid:
            telemetry.five_schema(c)
            if c.execute('select 1 from five_hour where t>?', (now,)).fetchone():
                raise ValueError
            c.execute('delete from five_hour where t<?', (max(cut+1, now-telemetry.FIVE_KEEP),))
            # Compact pending readings only; preserve the last collected point.
            bucket = now - now % telemetry.FIVE_STEP
            c.execute('delete from five_hour where t>=? and t>?', (bucket, at))
            c.execute('insert or replace into five_hour(t,u,r) values(?,?,?)', (now, *valid['5h']))
        return valid


def suggestion(state):
    # No reads of the user's Claude settings or secrets, and no command evaluation.
    path = state.expanduser().absolute()
    if path != path.resolve() or any(ord(c)<32 for c in str(path)):
        raise ValueError
    cmd=shlex.join([sys.executable,'-IB',str(Path(__file__).resolve()),'--state',str(path),
                    '--provider','anthropic','--source','claude-statusline','--display'])
    return {'statusLine':{'type':'command','command':cmd}}


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument('--state', type=Path, required=True)
    parser.add_argument('--provider', choices=['codex','anthropic'], required=True)
    parser.add_argument('--source', choices=['manual','claude-statusline'])
    parser.add_argument('--window', choices=WINDOWS, help='Janela manual: 7d (padrão) ou 5h')
    parser.add_argument('--display', action='store_true', help='Exibir somente o uso semanal do Claude na linha de status')
    parser.add_argument('--suggest', action='store_true', help='Gerar configuração local da statusLine sem aplicá-la')
    parser.add_argument('--used')
    parser.add_argument('--reset')
    args = parser.parse_args()
    try:
        if args.suggest:
            if args.provider!='anthropic' or args.window or args.display or args.source or args.used is not None or args.reset is not None:
                raise ValueError
            print(json.dumps(suggestion(args.state),ensure_ascii=True,indent=2));return
        if not args.source or (args.display and args.source!='claude-statusline'):raise ValueError
        saved = store_readings(args.state, args.provider, readings(args))
        if args.display:
            print(f"Claude · semana: {saved['7d'][0]:g}% usado" if '7d' in saved else 'Claude · semana indisponível')
    except (OSError, sqlite3.Error, ValueError, TypeError, KeyError, OverflowError, RecursionError):
        if args.display and args.provider=='anthropic' and args.source=='claude-statusline' and not args.suggest and not args.window:
            print('Claude · semana indisponível');return
        parser.exit(2, 'Leitura recusada. Confira o estado, a coleta, o plano e a janela de renovação.\n')


if __name__ == '__main__':
    os.umask(0o077)
    main()