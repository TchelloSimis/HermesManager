"""Import one local weekly reading; no provider clients or account files."""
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


LIMIT = 256 * 1024
WEEK = 7 * 86400


def unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError
    return result


def reading(args):
    if args.source == 'claude-statusline':
        if args.provider != 'anthropic' or args.used is not None or args.reset is not None:
            raise ValueError
        payload = sys.stdin.buffer.read(LIMIT + 1)
        if len(payload) > LIMIT:
            raise ValueError
        weekly = json.loads(payload.decode('utf-8'), object_pairs_hook=unique)['rate_limits']['seven_day']
        return weekly['used_percentage'], weekly['resets_at']
    reset = datetime.fromisoformat(args.reset)
    if reset.utcoffset() is None:
        raise ValueError
    return float(args.used), int(reset.timestamp())


def store(root, provider, used, reset):
    if provider not in ('anthropic', 'codex') or type(used) not in (int, float) or not 0 <= used <= 100:
        raise ValueError
    if type(reset) is not int or root.absolute() != root.resolve():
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
        if meta['format'] != 'pace-public-v2' or meta['provider'] != provider:
            raise ValueError
        now = int(time.time())
        if not 0 < meta['epoch'] < now < reset <= now + WEEK or now < meta['last_good']:
            raise ValueError
        if c.execute('select 1 from samples where t>?', (now,)).fetchone():
            raise ValueError
        c.execute('delete from samples where t<?', (max(meta['epoch']+1, now-90*86400),))
        c.execute('insert or replace into samples(t,u,r) values(?,?,?)', (now, used, reset))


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
    parser.add_argument('--display', action='store_true', help='Exibir somente o uso semanal do Claude na linha de status')
    parser.add_argument('--suggest', action='store_true', help='Gerar configuração local da statusLine sem aplicá-la')
    parser.add_argument('--used')
    parser.add_argument('--reset')
    args = parser.parse_args()
    try:
        if args.suggest:
            if args.provider!='anthropic' or args.display or args.source or args.used is not None or args.reset is not None:
                raise ValueError
            print(json.dumps(suggestion(args.state),ensure_ascii=True,indent=2));return
        if not args.source or (args.display and args.source!='claude-statusline'):raise ValueError
        used,reset=reading(args)
        store(args.state, args.provider, used, reset)
        if args.display:print(f'Claude · semana: {used:g}% usado')
    except (OSError, sqlite3.Error, ValueError, TypeError, KeyError, OverflowError, RecursionError):
        if args.display and args.provider=='anthropic' and args.source=='claude-statusline' and not args.suggest:
            print('Claude · semana indisponível');return
        parser.exit(2, 'Leitura recusada. Confira o estado, a primeira sincronização, o plano e a janela semanal.\n')


if __name__ == '__main__':
    os.umask(0o077)
    main()