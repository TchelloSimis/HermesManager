"""Exercise the bridge's real cumulative-to-interval conversion in memory."""
import sqlite3
import unittest

import telemetry
import bridge
import gzip
import json


class CheckpointGroups(unittest.TestCase):
    def exercise(self, short, crossing=False):
        db = sqlite3.connect(':memory:')
        src = sqlite3.connect(':memory:')
        self.addCleanup(db.close)
        self.addCleanup(src.close)
        telemetry.schema(db)
        db.executescript('''create table samples(t integer primary key,u real,r integer);
            create table history(t,agent,id,kind,n);
            insert into pace_meta values('provider','codex'),('pace2','{"provider":"codex"}');''')
        src.executescript('''create table sessions(id primary key,source,started_at,model,
            api_call_count,input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,reasoning_tokens);
            create table session_model_usage(session_id,model,billing_provider,billing_mode,task,
            first_seen,last_seen,api_call_count,input_tokens,output_tokens,cache_read_tokens,
            cache_write_tokens,reasoning_tokens);''')
        start = 1800000000
        end = start + (18000 if short else 604800)
        step = 3 if short else 24
        table = 'five_hour' if short else 'samples'
        used = calls = tokens = 0
        db.execute('insert into '+table+' values(?,?,?)', (start,used,end))
        for i,load in enumerate([1,2,1,1,2,1,2,1,2,1,2,1]):
            for j in range(1,step+1):
                stamp = start+(i*step+j)*300
                if j==step:
                    used += load
                db.execute('insert into '+table+' values(?,?,?)', (stamp,used,end))
                tokens += load*100
                calls += 2
                src.execute('delete from sessions')
                src.execute('delete from session_model_usage')
                for sid in ['one','two']:
                    first = start if crossing and sid=='one' else start+10
                    counts = (calls,tokens,0,0,0,0)
                    src.execute('insert into sessions values(?,?,?,?,?,?,?,?,?,?)',
                                (sid,'cli',first,'gpt-5.3-codex',*counts))
                    src.execute('insert into session_model_usage values(?,?,?,?,?,?,?,?,?,?,?,?,?)',
                                (sid,'gpt-5.3-codex','openai-codex','subscription_included','main',
                                 first,stamp-10,*counts))
                telemetry.capture_v2(db,src,'default',b'synthetic',stamp,start-1)
        db.execute("insert into coverage values('default',?,1)", (stamp,))
        db.execute("insert into pace_meta values('last_good',?)", (stamp,))
        _,pages = bridge.freeze(db,dict(epoch=start-1,collected=stamp),2048)
        page = json.loads(gzip.decompress(pages[0]))
        status, = page['attribution_v2']
        points = page.get('short_pp',[None]*len(page['ledger'])) if short else [r[16] for r in page['ledger']]
        self.assertEqual(len(points),2*step*12)
        self.assertEqual(status[1],'active',status)
        self.assertEqual(status[5],int(crossing),status)
        self.assertEqual(sum(x is not None for x in points),2*step*(3-int(crossing)))
        self.assertEqual(db.execute('select min(first_at) from ledger').fetchone()[0],
                         start if crossing else start+10)

    def test_weekly(self):
        self.exercise(False)

    def test_genuine_crossing(self):
        self.exercise(False,True)

    def test_short(self):
        self.exercise(True)
