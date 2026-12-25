import unittest,sqlite3
from test_lastro import SCHEMA
import telemetry as t, bridge as b, gzip,json,time

class Lineage(unittest.TestCase):
 def setUp(self):
    self.s=sqlite3.connect(':memory:');self.c=sqlite3.connect(':memory:');self.addCleanup(self.c.close);self.addCleanup(self.s.close)
    self.s.executescript(SCHEMA+'alter table sessions add column profile_name;')
    self.c.executescript('create table samples(t,u,r);create table history(t,agent,id,kind,n);');t.schema(self.c);import signals_pace;signals_pace._schema(self.c)
    self.cut=int(time.time())-300;self.salt=b'fixture';self.c.execute("insert into pace_meta values('epoch',?)",(self.cut,));self.c.execute("insert into pace_meta values('pace2','{}')")
 def add(self,sid,kind,parent,age,amount,profile='default'):
    self.s.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',(sid,kind,'gpt-6.3-astra','openai-codex','subscription_included',parent,self.cut+age,None,1,amount,2,3,0,1,'BEFORE' if age<0 else 'Title',profile))
 def sync(self,n):
    now=self.cut+n;t.capture_v2(self.c,self.s,'default',self.salt,now,self.cut);t.capture_labels(self.c,self.s,'default',None,self.salt,self.cut+1,now);t.prune(self.c,self.cut,now)
    return json.loads(gzip.decompress(b.freeze(self.c,dict(failed=0,epoch=self.cut,protocol=2,collected=now),8192)[1][0]))
 def ident(self,v):return t.identity(self.salt,'default',v)
 def test_crossing(self):
    self.add('root','local',None,-100,999);self.sync(0)
    self.s.execute('update sessions set input_tokens=1002,api_call_count=2');self.add('child','subagent','root',1,11);self.add('child2','subagent','child',3,12)
    self.sync(5);self.c.execute('update family set root=child,depth=0');self.c.execute('insert into archive select ?,a,id,k,model,1 from ledger',(self.cut+5,));self.c.execute('update ledger set pp=.25');r=self.sync(10)
    self.assertEqual({row[3] for row in r['ledger']},{self.ident('root')});self.assertEqual(sum(x[9] for x in r['ledger']),26);self.assertEqual(sum(x[16] for x in r['ledger']),.75)
    self.assertEqual([(row[2],row[5]) for row in r['archive']],[(self.ident('root'),3)])
    self.assertEqual([(r[1],r[5]) for r in r['labels']],[(self.ident('root'),2)]);self.assertEqual(r['labels'][0][2:5],['BEFORE','Local','']);self.assertNotIn('Delegado',str(r));self.assertEqual(self.sync(12)['ledger'],r['ledger'])
 def test_foreign_future_and_orphan(self):
    self.add('other','local',None,-1,200,'elsewhere');self.add('later','local',None,50,200);self.add('broken','subagent','broken',1,12)
    for i,p in enumerate(('other','later','missing','broken')):self.add('kid'+str(i),'subagent',p,2,3)
    r=self.sync(8);self.assertEqual(len({row[3] for row in r['ledger']}),5);self.assertEqual(sum(row[9] for row in r['ledger']),24);self.assertEqual(r['labels'],[])
 def test_old_cron(self):
    self.add('root','cron',None,-90,1500);self.add('middle','subagent','root',-50,300);self.add('kid','subagent','middle',10,4)
    r=self.sync(20);self.assertEqual([(x[3],x[4],x[9]) for x in r['ledger']],[(self.ident('root'),'rotina',4)]);self.assertEqual(r['labels'],[['default',self.ident('root'),'BEFORE','Rotina','',1]])