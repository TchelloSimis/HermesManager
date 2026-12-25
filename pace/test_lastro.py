"""Offline regression tests. No server, systemd, account, production state or network."""
import json, os, sqlite3, tempfile, unittest, time
from pathlib import Path
from contextlib import closing
from unittest.mock import patch
import telemetry as t
import bridge as b

DAY = 1735700400  # SP 2025-01-01 00:00
SCHEMA = """
create table sessions(id primary key,source,model,billing_provider,billing_mode,parent_session_id,
 started_at,ended_at,api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens,title);
create table session_model_usage(session_id,model,billing_provider,billing_mode,task,first_seen,last_seen,
 api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens,billing_base_url);
create table messages(id integer primary key autoincrement,session_id,role,timestamp,content);
"""
class Ledger(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory(); self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name); self.path=self.root/'state.db'; self.profiles={'default':self.path}
        self.db=sqlite3.connect(self.path); self.addCleanup(self.db.close); self.db.executescript(SCHEMA)
        self.c=sqlite3.connect(':memory:'); self.addCleanup(self.c.close); t.schema(self.c)
        self.db.execute("insert into sessions values('PRIVATE','cron','m','openai-codex','subscription_included',null,?,?,2,10,4,20,0,3,'PRIVATE')",(DAY,DAY+70))
        self.db.execute("insert into session_model_usage values('PRIVATE','m','openai-codex','subscription_included','',?,?,2,10,4,20,0,3,'PRIVATE')",(DAY+4,DAY+70))
        self.db.execute("insert into messages(session_id,role,timestamp,content) values('PRIVATE','assistant',?,'PRIVATE')",(DAY+4,))
    def collect(self,stamp=DAY+80):
        self.db.commit(); t.capture(self.c,self.profiles,b'salt',stamp); self.c.commit()
    def query(self,query):return self.c.execute(query).fetchall()
    def test_retry(self):
        self.collect(); self.collect();self.assertEqual(self.query('select t,span,a,k,calls,inp,outp,rd,wr,reason,first_at,last_at,pp from ledger'),[(DAY,'hour','default','rotina',2,10,4,20,0,3,DAY+4,DAY+70,None)])
        self.profiles={};self.collect(DAY+500);self.assertEqual(self.query('select ok from coverage'),[(0,)])
        self.profiles={'default':self.path};self.db.execute('update session_model_usage set last_seen=?,input_tokens=99,api_call_count=4',(DAY+86410,));self.db.execute('update sessions set input_tokens=99,api_call_count=4')
        self.collect(DAY+86430);self.collect(DAY+86431)
        self.assertEqual(self.query('select span,t,inp from ledger order by last_at'),[('hour',DAY,10),('unknown',0,89)])
        self.db.execute('update session_model_usage set last_seen=?,input_tokens=100,api_call_count=5',(DAY+2*86400,));self.db.execute('update sessions set input_tokens=100,api_call_count=5');self.collect(DAY+2*86400+3)
        self.assertEqual(self.query('select t,inp from ledger where inp=1'),[(DAY+2*86400,1)])
        self.assertNotIn('PRIVATE',str(list(self.c.iterdump())))
    def test_mixed(self):
        self.db.execute("insert into session_model_usage values('PRIVATE','m','openai-codex','','vision',?,?,1,5,1,5,0,0,null)",(DAY+10,DAY+10))
        self.db.execute("insert into sessions values('child','subagent','m','kimi-coding','subscription_included','PRIVATE',?,?,1,50,4,0,0,null,null)",(DAY,DAY+3700))
        self.collect(DAY+4000);t.archive(self.c,self.profiles,b'salt',DAY+4000)
        self.assertEqual(self.query('select sum(calls),sum(inp),sum(reason) from ledger'),[(4,65,3)])
        self.assertEqual(self.query('select origin,task,k,span,reason from ledger where inp=50'),[('outro provedor','principal','rotina','day',None)])
        self.assertEqual(self.query('select count(*) from archive join ledger using(id,a,k)'),[(2,)])
        self.db.execute("update session_model_usage set input_tokens=6 where task='' "); self.collect(DAY+5000)
        self.assertEqual(self.query('select sum(inp) from ledger'),[(65,)])
    def test_unknown(self):
        self.db.execute('update session_model_usage set last_seen=?',(DAY+90000,));self.collect(DAY+91000)
        self.assertEqual(self.query('select span,t,inp from ledger'),[('unknown',0,10)])
    def test_only_uncontested_pp(self):
        self.collect(DAY+900)
        self.c.execute('create table samples(t integer primary key,u,r)')
        self.c.executemany('insert into samples values(?,?,?)',[(DAY,10,DAY+7200),(DAY+300,11,DAY+7300)])
        t.attribute(self.c)
        self.assertEqual(self.query('select pp from ledger'),[(1.0,)])
        self.c.execute('update samples set u=9 where t=?',(DAY+300,))
        t.attribute(self.c);self.assertEqual(self.query('select pp from ledger'),[(None,)])
        self.c.execute('update samples set u=11 where t=?',(DAY+300,))
        self.db.execute("insert into session_model_usage values('PRIVATE','gpt-6.2-sol','openai-codex','','vision',?,?,1,1,0,0,0,0,null)",(DAY+40,DAY+40))
        self.collect(DAY+1200);t.attribute(self.c)
        self.assertEqual(self.query('select count(pp) from ledger'),[(0,)])

    def test_atomic_profile_and_archive(self):
        self.collect();t.archive(self.c,self.profiles,b'salt',DAY+800)
        self.db.execute("insert into messages(session_id,role,timestamp,content) values('PRIVATE','assistant',?,'PRIVATE')",(DAY+900,))
        self.db.execute("update session_model_usage set input_tokens=-1");self.collect(DAY+950)
        self.assertEqual(self.query('select ok from coverage'),[(0,)])
        self.assertEqual(self.query('select sum(inp) from ledger'),[(10,)])
        self.db.execute("update session_model_usage set input_tokens=10");self.collect(DAY+960)
        for _ in range(2):t.archive(self.c,self.profiles,b'salt',DAY+960)
        self.assertEqual(self.query('select sum(n) from archive'),[(2,)])
        self.assertEqual(self.query('select ok from coverage'),[(1,)])

    def test_supplement_and_replace(self):
        self.db.execute('update sessions set input_tokens=13,api_call_count=3')
        self.collect()
        self.assertEqual(self.query('select sum(inp),sum(calls) from ledger'),[(13,3)])
        self.assertEqual(self.query('select model,origin from ledger where inp=3'),[('outro','não confirmado')])
        self.db.execute("insert into session_model_usage values('PRIVATE','gpt-6.3-astra','openai-codex','subscription_included','voice_chat',?,?,1,3,0,0,0,0,null)",(DAY+2,DAY+4))
        self.collect(DAY+900)
        self.assertEqual(self.query('select count(*),sum(inp),sum(calls) from ledger'),[(2,13,3)])
        self.assertEqual(self.query("select count(*) from ledger where task='auxiliar'"),[(0,)])
        self.db.execute('update sessions set input_tokens=20,output_tokens=1');self.collect(DAY+1200)
        self.assertEqual(self.query('select sum(inp) from ledger'),[(13,)])
        self.assertEqual(self.query('select ambiguous from reconciliation'),[(1,)])

    def test_paginated_signed_frozen(self):
        import base64
        with patch.object(b,'ROOT',self.root/'isolated'),patch.object(t,'PAGE',2):
            b.init()
            key=b.ec.generate_private_key(b.ec.SECP256R1())
            pk=base64.b64encode(key.public_key().public_bytes(b.serialization.Encoding.DER,b.serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
            with closing(b.database()) as db,db:
                db.execute('insert into phone values(?)',(pk,))
                db.executemany('insert into samples values(?,?,?)',[(DAY+i,2,DAY+7200) for i in range(40)])
                self.db.commit();t.capture(db,self.profiles,b'salt',DAY+80);t.archive(db,self.profiles,b'salt',DAY+80)
            def req(job):
                stamp=int(time.time());sig=key.sign(f'sync:{stamp}:{job}:0'.encode(),b.ec.ECDSA(b.hashes.SHA256()))
                return dict(op='sync',key=pk,stamp=stamp,cursor=0,job=job,sig=base64.b64encode(sig).decode())
            first=b.api(req('ledger-start'));self.assertTrue(first['more']);second=req(first['next'])
            with self.assertRaises(Exception):b.api(dict(second,cursor=1))
            with self.assertRaises(Exception):b.api(dict(second,job='ledger-start'))
            with closing(b.database()) as db,db:db.execute('delete from samples')
            b.init();self.assertEqual(b.api(second),b.api(second))
            page=first;offset=0;pages=0
            while True:
                self.assertEqual(page['offset'],offset);self.assertLess(len(json.dumps(page)),12000000)
                self.assertNotIn('PRIVATE',str(page));n=sum(len(page[k]) for k in t.QUERIES);self.assertGreater(n,0)
                offset+=n;pages+=1
                if not page['more']:break
                page=b.api(req(page['next']))
            self.assertGreater(pages,12);self.assertEqual(offset,42)
            b.api(req('ledger-start'));self.assertTrue(b.api(second)['expired'])

    def test_offline_mode_and_signal_rollback(self):
        import signals_pace
        def fail(c,root,stamp):
            c.execute('create table signal_partial(a)');raise OSError('PRIVATE')
        self.db.commit()
        with patch.object(b,'ROOT',self.root/'isolated'),patch.object(b,'LOG',self.root/'log'),patch.object(signals_pace,'capture',fail):
            b.init();b.LOG.write_text('2025-01-01T03:00:00+00:00 CHECK mode=live used=6% remaining=94% natural_reset_in=1h\n')
            for _ in range(2):
                msg=b.collect(self.profiles);self.assertIn('sinais indisponíveis',msg);self.assertNotIn('PRIVATE',msg);b.init()
            with closing(b.database()) as db:
                self.assertEqual(db.execute('select sum(inp) from ledger').fetchone(),(10,))
                self.assertEqual(db.execute('select count(*) from samples').fetchone(),(1,))
                self.assertIsNone(db.execute("select 1 from sqlite_master where name='signal_partial'").fetchone())
            self.assertEqual([f.name for f in b.ROOT.iterdir()],['pace.db'])
            self.assertEqual((b.ROOT/'pace.db').stat().st_mode&0o777,0o600)

    def test_cli_no_pair(self):
        import subprocess,sys,shutil
        self.db.commit();home=self.root/'isolated';home.mkdir(mode=0o700)
        with patch.object(b,'HOME',home):
            for path in b.sources().values():
                path.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(self.path,path)
        env=dict(HOME=str(home),TMPDIR=os.environ['TMPDIR'],PATH='/nonexistent')
        for _ in range(2):
            # Multi-device verification imports cryptography from the pinned venv.
            result=subprocess.run([sys.executable,'-E','-s','-B',b.__file__,'collect'],env=env,capture_output=True,text=True,timeout=15)
            self.assertEqual(result.returncode,0,result.stderr);self.assertIn('1/1 perfil',result.stdout)
        root=home/'.local/state/hermes-pace';self.assertEqual([f.name for f in root.iterdir()],['pace.db'])
        with t.reader(root/'pace.db') as db:
            self.assertEqual(db.execute('select count(*),sum(inp) from ledger').fetchone(),(1,10))
            self.assertEqual(db.execute('select count(*) from phone').fetchone(),(0,))
            self.assertEqual(db.execute('select count(*) from jobs').fetchone(),(0,))

    def test_v3_additive_migration(self):
        self.db.commit()
        with patch.object(b,'ROOT',self.root/'v3'),patch.object(b,'LOG',self.root/'absent'):
            b.ROOT.mkdir(mode=0o700);p=b.ROOT/'pace.db';p.touch(mode=0o600)
            with closing(sqlite3.connect(p)) as old,old:
                old.executescript("""
                    create table samples(t integer primary key,u real,r integer);
                    create table history(t,agent,id,kind,n);create table last(agent,id,n);
                    create table jobs(id text primary key,old,status,stamp);create table phone(pk);
                    create table counters(k text primary key,v);create table coverage(agent text primary key,t,ok);
                    create table details(seq integer primary key autoincrement,t,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason);
                    insert into phone values('fixture');insert into jobs values('pending','','waiting',10);
                    insert into samples values(100,1,500);insert into counters values('legacy','[]');
                    insert into details values(1,100,'default','fake','chat','test','assinatura','principal',1,9,1,0,0,0);
                """)
            b.init();b.collect(self.profiles);b.init()
            with t.reader(p) as db:
                for table in ('samples','jobs','phone','details','counters'):
                    self.assertEqual(db.execute('select count(*) from '+table).fetchone(),(1,))
                self.assertEqual(db.execute('select sum(inp) from ledger').fetchone(),(10,))
                self.assertEqual(db.execute('select sum(inp) from details').fetchone(),(9,))
                self.assertEqual(db.execute("select count(*) from jobs where status='waiting'").fetchone(),(1,))

    def test_unsafe_state(self):
        with patch.object(b,'ROOT',self.root/'isolated'):
            b.ROOT.mkdir(mode=0o700);path=b.ROOT/'pace.db';path.symlink_to(self.path)
            with self.assertRaises(PermissionError):b.init()
            path.unlink();path.touch(mode=0o600);path.chmod(0o644)
            with self.assertRaises(PermissionError):b.init()
            path.chmod(0o600)
            with closing(sqlite3.connect(path)) as db:db.execute('create table unexpected(a)')
            with self.assertRaises(ValueError):b.init()
            with t.reader(path) as db:self.assertEqual(list(db.execute('select name from sqlite_master')),[('unexpected',)])

if __name__=='__main__':unittest.main()
