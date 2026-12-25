"""Offline. python3 -B -m unittest test_rapidez; python3 -B test_rapidez.py --bench"""
from contextlib import closing
import datetime as dt
import gzip
import importlib.util
import os
from pathlib import Path
import shutil
import sqlite3
import statistics
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import signals_pace as s
import telemetry as t

HERE = Path(__file__).resolve().parent
BASE = HERE.parent / 'v2'
CUT = 1700000000
DAY = 86400
SALT = b'synthetic' * 4
SCHEMA = '''
create table sessions(id text primary key,source,model,billing_provider,billing_mode,parent_session_id,
 started_at real,ended_at real,api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens,title);
create table session_model_usage(session_id text,model,billing_provider,billing_mode,task,first_seen real,last_seen real,
 api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens,billing_base_url);
create table messages(id integer primary key autoincrement, session_id text, role text, content blob, timestamp real, active integer);
create index idx_messages_session on messages(session_id,timestamp);
create index idx_messages_session_id on messages(session_id,id);
create index idx_messages_session_active on messages(session_id,active,timestamp);
'''


def line(at, used=11):
    ts = dt.datetime.fromtimestamp(at, dt.timezone.utc).isoformat()
    return f'{ts} CHECK mode=live used={used}% remaining={100-used}% natural_reset_in=2d 4h credits=3 decision=usage_below_99_percent\n'


def target():
    db = sqlite3.connect(':memory:')
    t.schema(db)
    s._schema(db)
    db.executescript('create table samples(t,u,r); create table history(t,agent,id,kind,n);')
    db.execute("insert into pace_meta values('epoch',?)", (CUT,))
    return db


class Speed(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory(dir=os.environ['TMPDIR'])))
        self.c = self.enterContext(closing(target()))
        self.log = self.root / s.LOG_NAME
        self.path = self.root / 'state.db'
        self.db = self.enterContext(closing(sqlite3.connect(self.path)))
        self.db.executescript(SCHEMA)

    def test_prune_no_quadratic_misses(self):
        c = self.c
        c.executemany('insert into family values(?,?,?,?,0,?)',
                      (('p',str(i),'root','chat','chat') for i in range(2000)))
        c.executemany('insert into labels(a,id) values(?,?)',
                      [('p','root'),('q','root')]+[('p',str(i)) for i in range(2000)])
        c.executemany('insert into archive values(?,?,?,?,?,1)',
                      ((CUT+1,'p',str(i),'chat','unknown') for i in range(1000)))
        c.execute("insert into ledger(a,id,first_at) values('p','1001',?)", (CUT+1,))
        ticks = []
        c.set_progress_handler(lambda: ticks.append(1), 1000)
        t.prune(c,CUT,CUT+90*DAY+1)
        c.set_progress_handler(None, 0)
        self.assertEqual(c.execute('select count(*) from family').fetchone(), (1001,))
        self.assertEqual(set(c.execute('select a,id from labels')), {('p',str(i)) for i in range(1000)} | {('p','1001'),('p','root')})
        self.assertLess(len(ticks),1000)  # generous VM work budget, not wall-clock
        t.prune(c,CUT,CUT+90*DAY+2)
        self.assertEqual(list(c.execute('select * from labels')), [])

    def test_archive_plan_and_late_changes(self):
        db = self.db
        db.executemany('insert into messages(session_id,role,timestamp) values(?,?,?)',
                       [('s','assistant',CUT),('s','assistant',CUT+1.5),('s','user',CUT+1),
                        ('s','assistant',CUT+2),('s','assistant',CUT-2)])
        queries = []
        def collect(stamp):
            db.commit()
            t.archive(self.c,{'p':self.path},SALT,stamp)
            return list(self.c.execute('select t,n from archive order by t'))
        with patch.object(t,'reader',return_value=db):
            db.set_trace_callback(queries.append)
            self.assertEqual(collect(CUT+1), [(CUT+1,1)])
            db.set_trace_callback(None)
        sql, = [q for q in queries if 'from messages' in q.lower()]
        plan = list(db.execute('explain query plan '+sql))
        self.assertIn('SEARCH messages USING INDEX idx_messages_session (session_id=? AND timestamp>? AND timestamp<?)',str(plan))
        self.assertIn('COVERING INDEX',str(plan))
        db.execute('update messages set timestamp=? where id=5',(CUT+1,))
        self.assertEqual(collect(CUT+2), [(CUT+1,2),(CUT+2,1)])
        db.execute('drop index idx_messages_session')
        db.execute("create index partial on messages(session_id,timestamp) where role='user'")
        db.execute('delete from messages where id=2')
        db.execute("insert into messages(session_id,role,timestamp) values('s','assistant',?)", (CUT+2,))
        self.assertEqual(collect(CUT+2), [(CUT+1,2),(CUT+2,2)])
        self.assertEqual(collect(CUT+2), [(CUT+1,2),(CUT+2,2)])

    def test_closed_sessions_corrections_and_partial_profile(self):
        profiles = {'p':self.path}
        def collect(stamp):
            self.db.commit()
            t.capture(self.c,profiles,SALT,stamp,names=True)
            t.archive(self.c,profiles,SALT,stamp)
            t.prune(self.c,CUT,stamp)
            return self.c.execute('select ok from coverage').fetchone()[0]
        self.db.execute("""insert into sessions(id,source,started_at,ended_at,input_tokens,title)
            values('s','cli',?,?,10,'Old title')""", (CUT-10,CUT-2))
        self.db.execute("""insert into session_model_usage(session_id,task,first_seen,last_seen,input_tokens)
            values('s','main',?,?,10)""", (CUT-10,CUT-2))
        self.assertEqual(collect(CUT+1),1)
        self.assertEqual(list(self.c.execute('select * from checkpoint')),[])
        # The session still looks closed, but its route crosses the boundary.
        self.db.execute('update session_model_usage set last_seen=?,input_tokens=14',(CUT+2,))
        self.assertEqual(collect(CUT+2),1)
        self.assertEqual(list(self.c.execute('select inp from ledger')),[])
        self.assertEqual(list(self.c.execute('select * from labels')),[])
        self.db.execute('update session_model_usage set last_seen=?,input_tokens=19',(CUT+3,))
        self.assertEqual(collect(CUT+3),1)
        self.assertEqual(list(self.c.execute('select inp from ledger')),[(5,)])
        # Only the observed delta authorizes recovery of the saved parent title.
        self.assertEqual(list(self.c.execute('select a,id,title from labels')),
                         [(t.agent('p'),t.identity(SALT,'p','s'),'Old title')])
        self.db.execute("insert into sessions(id,started_at,ended_at,input_tokens) values('bad',?,?, -1)",(CUT-9,CUT-1))
        self.assertEqual(collect(CUT+4),0)
        self.assertEqual(self.c.execute("select v from pace_meta where k='last_good'").fetchone(),(CUT+3,))
        self.assertEqual(list(self.c.execute('select inp from ledger')),[(5,)])

    def test_rewrite_between_readings_and_capture(self):
        self.log.write_text(line(CUT+1))
        self.assertEqual(s.readings(self.log,CUT+2)[0][1],11)
        mtime = self.log.stat().st_mtime_ns
        self.log.write_text(line(CUT+1,22))
        os.utime(self.log,ns=(mtime,mtime))
        s.capture(self.c,self.root,CUT+2)
        self.assertEqual(list(self.c.execute('select used from signal_monitor')),[(22,)])
        self.log.write_text(line(CUT+3))
        self.assertEqual(s.readings(self.log,CUT+4)[0][0],CUT+3)
        os.link(self.log,self.root/'second')
        self.assertIn('parcial',s.capture(self.c,self.root,CUT+4))
        self.assertEqual(list(self.c.execute('select used from signal_monitor')),[(22,)])

    def test_log_reuse_checks_bytes_future_and_conflicts(self):
        self.log.write_text(line(CUT+1)+line(CUT+4))
        with patch.object(s,'_parse',wraps=s._parse) as parse:
            self.assertEqual([r[0] for r in s.readings(self.log,CUT+2)], [CUT+1])
            count = parse.call_count
            s.capture(self.c,self.root,CUT+2)
            self.assertEqual(parse.call_count,count)
        mtime = self.log.stat().st_mtime_ns
        self.log.write_text(line(CUT+1,22)+line(CUT+4))
        os.utime(self.log,ns=(mtime,mtime))
        self.assertEqual([r[1] for r in s.readings(self.log,CUT+2)], [22])
        self.assertEqual([r[1] for r in s.readings(self.log,CUT+4)], [22,11])
        rot = self.log.with_suffix('.log.1.gz')
        with gzip.open(rot,'wt') as stream:
            stream.write(line(CUT+1,33))
        self.assertEqual([r[0] for r in s.readings(self.log,CUT+4)], [CUT+4])
        self.assertIn('parcial',s.capture(self.c,self.root,CUT+4))
        rot.write_bytes(b'corrupt')
        self.log.unlink()
        self.log.symlink_to(rot)
        self.assertEqual(s.readings(self.log,CUT+4), [])
        self.assertIn('parcial',s.capture(self.c,self.root,CUT+4))


def load(folder, name):
    spec = importlib.util.spec_from_file_location(name,folder/(name+'.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def fixture(home, closed, recent, messages, lines, payload):
    profiles = {}
    for name in ('default','a','b','c','d'):
        path = home/name/'state.db'
        profiles[name] = path
        path.parent.mkdir()
        with closing(sqlite3.connect(path)) as db, db:
            db.executescript(SCHEMA)
            db.executemany('insert into sessions values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                ((str(i),'cli','gpt-6.3-astra','openai-codex','subscription_included',None,
                  CUT+1 if i>=0 else CUT-5000,CUT-1 if i<-10 else None,
                  1,77,10,0,0,0,'Atividade sintética') for i in range(-closed,recent)))
            db.execute("""insert into session_model_usage select id,model,billing_provider,billing_mode,
                'main',started_at,coalesce(ended_at,started_at),1,77,10,0,0,0,'NEVER' from sessions""")
            db.executemany("insert into messages(session_id,role,content,timestamp) values(?,?,zeroblob(?),?)",
                ((str(i % closed - closed) if i<0 else str(i%recent), 'assistant' if i%3 else 'user',
                  payload,CUT+i) for i in range(-messages, recent*4)))
    log = home/'Desktop'/s.LOG_NAME
    log.parent.mkdir()
    with gzip.open(log.with_suffix('.log.1.gz'),'wt') as rot, log.open('w') as current:
        for i in range(-lines,21):
            (rot if i<-1000 else current).write(line(CUT+i*60))
    return profiles,log


def snapshot(db):
    # Compare all persisted columns, including checkpoints, labels, metadata and ledger order.
    out = {}
    for table, in db.execute("select name from sqlite_master where type='table'"):
        rows = list(db.execute('select * from '+table))
        out[table] = rows if table=='ledger' else sorted(rows,key=repr)
    return out


def run(folder, root, profiles, log, repeat):
    # Hold the driver constant: only substitute the two modules under test.
    tm, sig = load(folder,'telemetry'), load(folder,'signals_pace')
    with patch.dict(sys.modules,telemetry=tm,signals_pace=sig):
        bridge = load(BASE,'bridge')
        bridge.HOME, bridge.ROOT, bridge.LOG = root.parents[2],root,log
        bridge.init()
        with closing(bridge.database()) as db, db:
            db.execute("update pace_meta set v=? where k='salt'",(SALT,))
            bridge.activate(db,CUT)
        elapsed = {}
        def timed(module,name):
            original = getattr(module,name)
            def wrapper(*args,**kw):
                start = time.perf_counter()
                result = original(*args,**kw)
                elapsed[name] = elapsed.get(name,0)+time.perf_counter()-start
                return result
            setattr(module,name,wrapper)
        for name in ('prune','capture','archive'):
            timed(tm,name)
        timed(bridge,'observe')
        class Clock(sqlite3.Connection):
            def execute(self,sql,*args):
                result = super().execute(sql,*args)
                if sql.lower()=='begin immediate':
                    self.start = time.perf_counter()
                return result
            def __exit__(self,*args):
                result = super().__exit__(*args)
                elapsed['lock'] = time.perf_counter()-self.start
                return result
        rounds = []
        for i in range(repeat+1):
            elapsed.clear()
            with patch.object(bridge.time,'time',return_value=CUT+300+i*300), patch.object(bridge,'database',lambda: Clock(root/'pace.db')):
                start = time.perf_counter()
                summary = bridge.collect(profiles)
                elapsed['total'] = time.perf_counter()-start
            with closing(bridge.database()) as db:
                state = snapshot(db)
                if sum(r[2] for r in state['coverage'])!=5 or not state['ledger'] or not state['archive'] or not state['samples'] or 'parcial' in summary:
                    raise AssertionError(summary)
                rounds.append((elapsed.copy(),summary,state))
        return rounds


def benchmark():
    import argparse
    args = argparse.ArgumentParser()
    args.add_argument('--bench',action='store_true')
    for k,v in dict(closed=2500,recent=50,messages=16000,lines=20000,payload=1024,repeat=3).items():
        args.add_argument('--'+k,type=int,default=v)
    opts = vars(args.parse_args())
    opts.pop('bench')
    repeat = opts.pop('repeat')
    print('SQLite',sqlite3.sqlite_version,'5 profiles',opts,'replays',repeat,flush=True)
    with tempfile.TemporaryDirectory(dir=os.environ['TMPDIR']) as d:
        home = Path(d)
        profiles,log = fixture(home,**opts)
        results = []
        for folder in (BASE,HERE):
            root = home/folder.name/'.local/state/hermes-pace'
            # Each bridge resolves monitor paths relative to its own isolated home.
            shutil.copytree(log.parent,root.parents[2]/'Desktop')
            runs = run(folder,root,profiles,root.parents[2]/'Desktop'/log.name,repeat)
            results.append(runs)
            for label,part in [('first',runs[:1]),('repeat',runs[1:])]:
                print(folder.name,label,'ms',{k:round(1000*statistics.median(r[0][k] for r in part),2) for k in runs[0][0]},flush=True)
        for i,(before,after) in enumerate(zip(*results,strict=True)):
            if before[1:]!=after[1:]:
                raise AssertionError((i,[k for k in before[2] if before[2][k]!=after[2][k]]))
        print('equal all rounds:',len(results[0]),{k:len(v) for k,v in results[0][-1][2].items() if v})
        for k in ('capture','observe','archive','lock','total'):
            old,new = [statistics.median(r[0][k] for r in runs[1:]) for runs in results]
            print(k,'replay speedup',round(old/new,2))


if __name__=='__main__':
    if '--bench' in sys.argv:
        benchmark()
    else:
        unittest.main()
