"""Synthetic privacy, publication, generation, cursor and delta regressions."""
from pathlib import Path
import json,sqlite3,tempfile,time,unittest
from unittest.mock import patch
import telemetry as t
from test_lastro import DAY,SCHEMA


class Labels(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory();self.addCleanup(tmp.cleanup);self.home=Path(tmp.name)
        self.src=sqlite3.connect(':memory:');self.addCleanup(self.src.close);self.src.executescript(SCHEMA)
        self.db=sqlite3.connect(':memory:');self.addCleanup(self.db.close);t.schema(self.db)
        self.db.executescript('create table samples(t,u,r);create table history(t,agent,id,kind,n);insert into samples values(1,2,3),(2,3,4);')

    def ready(self):
        self.db.execute("insert into coverage values('default',?,1)",(DAY,));t.archive(self.db,{},b'salt',DAY)

    def test_signed_shape_and_registry(self):
        self.ready()
        self.src.executescript("""create table session_admissions(principal_id,request_id,target_session_id,payload_json);
            insert into session_admissions values('cron-owner','cron:job2:execution','modern','NEVER');""")
        values=[('cron_job1_20260606_010101','cron',None,'cron job1'),('modern','cron',None,None),
                ('main','bot_room',None,'Ω\t合成\u202e！'),('worker','subagent','main','Тест 🖋'),('solo','cli',None,None)]
        self.src.executemany('insert into sessions(id,source,parent_session_id,title) values(?,?,?,?)',values)
        (self.home/'cron').mkdir()
        (self.home/'cron/jobs.json').write_text(json.dumps({'jobs':[{'id':'job1','name':'essai','prompt':'NEVER'},
            {'id':'job2','name':'試験','command':'NEVER','config':{'name':'NEVER'}}]}))
        t.capture_profile(self.db,self.src,'default',b'salt',DAY,0)
        t.capture_labels(self.db,self.src,'default',self.home,b'salt')
        self.assertNotIn('labels',t.image(self.db,'ledger-start'))
        page=t.image(self.db,'labels-start');self.assertEqual(page['sizes'],[2,0,0,0,0,5])
        self.assertNotIn('NEVER',str(page));self.assertNotIn('modern',str(page));self.assertNotIn('job1',str(page))
        self.assertEqual({r[4] for r in page['labels'] if r[3]=='Rotina'},{'essai','試験'})
        self.assertEqual([r[2:] for r in page['labels'] if r[3]=='Grupo'],[['Ω 合成！','Grupo','',1]])
        self.assertEqual({r[2] for r in page['labels'] if r[3]=='Delegado'},{'Тест 🖋'})

    def test_clean(self):
        self.assertEqual(len(t.clean_title('漢字'*100)),160)
        for key in ('token=NEVER','https://example.invalid/?k=NEVER','bash -c NEVER','`NEVER`','Bearer NEVER','--exec NEVER'):
            self.assertNotIn('NEVER',t.clean_title('ok '+key))

    def test_private_labels_fail_closed(self):
        examples=['Revisão token ABC12345','to\u200bken ABC12345','COOKIE\tABC12345','senha: ABC',
                  'passwd ABC','password=ABC','secret ABC','chave privada ABC','authorization: ABC',
                  'Bearer ABC','api_key ABC','API-KEY ABC','API key ABC','www.example.invalid',
                  'https://example.invalid','name+qa@example.invalid','+55 (11) 90000-0000',
                  '123.456.7890','1234567890','-----BEGIN','eyJxyz.abcd.ef','x'*30,'A\rB','A\nB',
                  '猫'*513,'a'*29+'\u200b'+'a']
        examples.extend(prefix+'a'*8 for prefix in ['sk-','ghp_','gho_','ghu_','ghs_','ghr_',
                                                     'github_pat_','xoxb-','xoxa-','xoxp-','xoxr-','xoxs-','AKIA','AIza'])
        self.assertEqual(sum(bool(t.clean_title(x)) for x in examples),0)
        for title in ['Revisão de tokens','Agenda 2026','Código em Python','東京の予定','Пример 1','سفر','Test 🏔']:
            self.assertTrue(t.clean_title(title)==title)

    def test_private_before_write_and_on_old_transfer(self):
        import zlib
        self.ready();bad='Revisão token ABC12345'
        self.src.execute("insert into sessions(id,source,title) values('cron_job_20260606_010101','cron',?)",(bad,))
        (self.home/'cron').mkdir()
        (self.home/'cron/jobs.json').write_text(json.dumps({'jobs':[{'id':'job','name':bad}]}))
        t.capture_labels(self.db,self.src,'default',self.home,b'salt')
        self.assertEqual(self.db.execute('select length(title)+length(routine) from labels').fetchone(),(0,))
        self.db.execute('update labels set title=?,routine=?,channel=?',(bad,bad,bad))
        self.db.execute('insert into archive values(1,?,?,?, ?,1)',('a','id','chat',bad))
        self.db.execute('insert into details(seq,model) values(1,?)',(bad,))
        for page in (t.page(self.db,'detail-0'),t.image(self.db,'ledger-start'),t.image(self.db,'labels-start')):
            self.assertFalse('ABC12345' in str(page))
        with patch.object(t,'PAGE',2):
            page=t.image(self.db,'labels-start')
            while page['more']:
                job=page['next'];pos=int(job.rsplit('-',1)[1]);args=(page['image'],pos)
                raw=self.db.execute('select data from transfer where image=? and part=?',args).fetchone()[0]
                self.assertFalse(b'ABC12345' in zlib.decompress(raw))
                stale=json.loads(zlib.decompress(raw))
                for row in stale['labels']:row[2:5]=[bad,bad,bad]
                for row in stale['details']:row[5]=bad
                for row in stale['archive']:row[4]=bad
                self.db.execute('update transfer set data=? where image=? and part=?',
                                (zlib.compress(json.dumps(stale).encode()),*args))
                page=t.image(self.db,job)
                self.assertFalse('ABC12345' in str(page))
            self.assertEqual(len(page['labels']),1)

    def test_missing_profile_blocks_publication(self):
        self.ready()
        self.db.executemany('insert into coverage values(?,?,1)',[(name,DAY) for name in ('paulo','clovis','matias','denis')])
        self.assertTrue(t.ready(self.db));self.db.execute("update coverage set ok=0 where agent='paulo'")
        self.assertTrue(t.image(self.db,'labels-start')['pending'])

    def test_guard_and_resume(self):
        def blocked():
            reply=t.image(self.db,'labels-start');self.assertTrue(reply['pending']);self.assertNotIn('samples',reply)
        blocked();self.ready()
        with patch.object(t,'PAGE',1):
            first=t.image(self.db,'labels-start');again=first['next']
            self.db.execute("insert into pace_meta values('loading',1)");blocked()
            self.assertEqual(t.image(self.db,again)['offset'],1)
            self.db.execute("delete from pace_meta where k='loading'");self.db.execute('update coverage set ok=0');blocked()
            self.db.execute('update coverage set ok=1');self.db.execute('delete from archive_ready');blocked()
            self.db.execute('insert into archive_ready values(1)')
            with patch.object(time,'time',return_value=first['frozen']+601):
                self.assertEqual(t.image(self.db,again),{'expired':True})
                self.assertNotEqual(t.image(self.db,'ledger-start')['image'],first['image'])
            with patch.object(time,'time',return_value=first['collected']+901):blocked()
            self.db.execute('delete from samples');blocked()

    def test_legacy_label_projection(self):
        self.ready()
        self.db.execute("insert into archive values(1,'a','id','chat','NEVER',1)")
        self.db.execute("insert into details(seq,model) values(1,'NEVER')")
        for page in (t.image(self.db,'ledger-start'),t.page(self.db,'detail-0')):
            self.assertNotIn('NEVER',str(page));self.assertEqual(page['archive'][0][4],'outro');self.assertEqual(page['details'][0][5],'outro')

    def test_unit_delta_no_first(self):
        self.src.execute("insert into sessions(id,source) values('s','cli')")
        self.src.execute("insert into session_model_usage(session_id,model,task,api_call_count,last_seen) values('s','test','',5,?)",(DAY,))
        t.capture_profile(self.db,self.src,'default',b'salt',DAY+9,0)
        self.src.execute('update session_model_usage set api_call_count=6,last_seen=?',(DAY+86401,))
        t.capture_profile(self.db,self.src,'default',b'salt',DAY+86402,DAY+9)
        self.assertEqual(list(self.db.execute('select span,t,calls from ledger order by calls desc')),[('unknown',0,5),('hour',DAY+86400,1)])
