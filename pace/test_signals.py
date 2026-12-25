from contextlib import closing
import datetime as dt
import gzip
import os
from pathlib import Path
import sqlite3
import tempfile
import time
import unittest
from unittest.mock import patch

import signals_pace as s
from test_observer import Hooks, p

T = 1700000000


def line(sec=0, rem='1d 4h', used='10.25', extra='credits=3 codexbar_oauth_remaining=90%', kind='CHECK mode=live'):
    ts = dt.datetime.fromtimestamp(T+sec, dt.timezone.utc).isoformat()
    return f'{ts} {kind} used={used}% remaining={100-float(used):g}% natural_reset_in={rem} {extra} decision=usage_below_99_percent\n'


class Signals(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(dir=os.environ['TMPDIR'])
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.root = self.home/'.local/state/hermes-pace'
        self.root.mkdir(mode=0o700, parents=True)
        self.log = self.home/'Desktop/Codex Auto Reset.log'
        self.log.parent.mkdir()
        self.c = sqlite3.connect(':memory:')
        self.addCleanup(self.c.close)

    def rows(self, sql):
        return self.c.execute(sql).fetchall()

    def test_rotation_and_bad_records(self):
        z = self.log.with_suffix('.log.11.gz')
        with gzip.open(z, 'wt') as f:
            f.write(line(-10, '7d') + line(-9, '22h 1min'))
        self.log.with_suffix('.log.4').write_text(line(-9, '22h 1min')+line(-8, '1min'))
        self.log.with_suffix('.log.2.gz').write_bytes(b'not gzip')
        self.log.with_suffix('.log.1').symlink_to(z)
        self.log.with_suffix('.log.unrelated').write_text(line(-7))
        bad = ['1d 24h','12','0min','23h 60min','8d','1min 1min','PRIVATE','-2d']
        self.log.write_bytes(b'\xff\n'+b'a'*40000+b'\n'+(
            ''.join(line(-7, rem) for rem in bad)+line(-6, used='nan')+line(-5, used='101')+
            line(-4,kind='CHECK mode=dry-run')+line(-3).replace('+00:00','')+
            line(-2).replace('89.75%', '90%')+line(-1, '<1min')+line()+line(1)).encode())
        rows = s.readings(self.log,T)
        self.assertEqual(rows, [(T+n,10.25,T+n+rem) for n,rem in
                         [(-10,604800),(-9,79260),(-8,60),(-1,0),(0,100800)]])
        self.assertEqual(s.readings(self.home/'no-log',T), [])
        summary = s.capture(self.c,self.root,T)
        self.assertIn('parcial',summary)
        self.assertEqual(self.rows("select resolution,count(*) from signal_monitor group by resolution"),[(60,3),(3600,2)])

    def test_status_receipts_and_rollback(self):
        a = dt.datetime.fromtimestamp(T, dt.timezone.utc).isoformat()
        self.log.write_text(line(-60)+f'{a} POST_INTENT credit_id=PRIVATE trigger=expiry\n'
                    f'{a} POST_ATTEMPT credit_id=PRIVATE trigger=expiry\n'
                    f'{a} CONSUMED_VERIFIED credit_id=PRIVATE credits=3->2 used=89%->0% consume_verified=true\n'
                    f'{a} ERROR TimeoutExpired: PRIVATE\n{a} HALTED_LATCHED no_GET_or_POST review_required=true\n')
        self.c.execute('create table ledger(k)')
        self.c.execute('insert into ledger values(1)')
        s.capture(self.c,self.root,T)
        self.c.rollback()
        self.assertEqual(self.rows('select * from ledger'),[])
        self.assertIn('pausado',s.capture(self.c,self.root,T))
        self.c.commit()
        self.log.unlink()
        self.assertIn('sem log',s.capture(self.c,self.root,T+300))
        self.assertEqual(self.rows('select count(*) from signal_monitor'),[(6,)])
        self.assertEqual(self.rows("select t,available_at,used,remaining,oauth_remaining,credits from signal_monitor where kind='CHECK'"),[(T-60,T,10.25,89.75,90,3)])
        self.assertEqual(self.rows("select credits,credits_after,used,used_after from signal_monitor where kind='CONSUMED_VERIFIED'"),[(3,2,89,0)])
        self.assertNotIn('PRIVATE',str(list(self.c.iterdump())))

    def test_hook_transition_and_recovery(self):
        x = dict(session_id='PRIVATE', api_request_id='PRIVATE', started_at=T, provider='openai-codex')
        h = Hooks()
        with patch.object(p, 'ROOT', self.root):
            p.register(h)
        self.addCleanup(h.close)
        now = int(time.time())
        h.send('pre_api_request', **x, retry_count=2)
        s.capture(self.c,self.root,now+2)
        self.assertEqual(self.rows('select outcome,retry from signal_attempt'), [('pending',2)])
        h.send('post_api_request', **x, ended_at=T+10, usage={'input_tokens': 8, 'raw_usage':'PRIVATE'})
        h.send('on_session_end', **x, turn_id='PRIVATE', completed=True)
        for t in [now+10, now+15]:
            s.capture(self.c,self.root,t)
        self.assertEqual(self.rows('select outcome,inp,retry,available_at from signal_attempt'), [('success',8,2,now+10)])
        self.assertEqual(self.rows('select count(*) from signal_lifecycle'), [(1,)])
        with closing(sqlite3.connect(self.root/p.FILE)) as spool, spool:
            spool.execute("insert into observations(kind,uid,profile,received,model) values('post_api_request',?,?,?,'PRIVATE')", ('0'*32,'1'*32,T))
        self.assertIn('parcial',s.capture(self.c,self.root,now+20))
        self.assertNotIn('PRIVATE',str(list(self.c.iterdump())))

    def test_generation_and_provider_fallback(self):
        h = Hooks()
        with patch.object(p,'ROOT',self.root):
            p.register(h)
        x = dict(api_request_id='PRIVATE', session_id='PRIVATE', started_at=T, retry_count=0)
        h.send('pre_api_request', **x, provider='openai-codex')
        h.send('pre_api_request', **x, provider='anthropic')
        h.send('post_api_request', **x, provider='anthropic', usage={'input_tokens':6})
        now = int(time.time())
        s.capture(self.c,self.root,now+1)
        self.assertEqual(self.rows('select provider,outcome from signal_attempt order by provider'),
                         [('anthropic','success'),('openai-codex','pending')])
        h.close()
        (self.root/p.FILE).unlink()
        with patch.object(p,'ROOT',self.root):
            p.register(h)
        self.addCleanup(h.close)
        h.send('post_api_request', **dict(x,api_request_id='more'),provider='openai-codex',usage={'input_tokens':8})
        s.capture(self.c,self.root,now+2)
        self.assertEqual(self.rows('select count(*),sum(inp) from signal_attempt'),[(3,14)])

    def test_timestamp_collision_and_last_verified(self):
        self.log.write_text(line(-10)+line(-10,used='13') + line(-9,extra='used=11%')+line(-8, extra='credits=1'))
        self.assertEqual(s.readings(self.log,T),[(T-8,10.25,T-8+100800)])
        self.assertIn('1 crédito na leitura',s.capture(self.c,self.root,T))
        with self.log.open('a') as f:
            f.write(dt.datetime.fromtimestamp(T,dt.timezone.utc).isoformat()+
                    ' CONSUMED_VERIFIED credit_id=PRIVATE credits=1->0 used=99%->0% consume_verified=true\n')
        health=s.capture(self.c,self.root,T)
        self.assertIn('reset confirmado',health)
        self.assertNotIn('1 crédito',health)
        self.assertEqual(self.rows("select count(*) from signal_monitor where kind='CHECK'"),[(1,)])

    def test_daily_is_snapshot_not_usage_or_attempt(self):
        path = self.home/'.hermes/telemetry/shared_metrics/metrics.sqlite3'
        path.parent.mkdir(parents=True)
        c = sqlite3.connect(path)
        self.addCleanup(c.close)
        path.chmod(0o600)
        c.execute('create table counter_aggregates(period_start,metric_name,dimensions_json,value,packaged_value)')
        c.execute('create table package_outbox(payload_json)')
        c.execute("insert into package_outbox values('PRIVATE')")
        c.executemany("insert into counter_aggregates values('2023-11-14',?,?,?,123)", [
            ('hermes.model_tokens.sum','{"aux_task":"compression","token_type":"input","model":"PRIVATE","provider":"openai-codex"}',10),
            ('hermes.model_attempt.count','{"call_role":"primary","error_class":"rate_limit","outcome":"failed"}',2),
            ('hermes.model_route.count','{"outcome":"success"}',1),
            ('hermes.tool_call.count','{"name":"PRIVATE"}',100)])
        c.commit()
        for n in (0,1,2):
            s.capture(self.c,self.root,T+n)
        self.assertEqual(self.rows('select metric,value from signal_daily order by metric'),
                [('hermes.model_attempt.count',2),('hermes.model_route.count',1),('hermes.model_tokens.sum',10)])
        c.executemany("insert into counter_aggregates values('2023-11-14',?,?,?,0)", [
            ('hermes.cache_break.count','{"cause":"cache_expired"}',4),
            ('hermes.wasted_tokens.count','{"reason":"retry","tokens_bucket":"lt_2k"}',2),
            ('hermes.task_cost.count','{"api_calls_bucket":"3_to_5","tool_calls_bucket":"PRIVATE"}',3),
            ('hermes.context_peak.count','{"limit_hit":"yes","window_bucket":"lt_32k"}',5)])
        c.execute("update counter_aggregates set value=17 where metric_name='hermes.model_tokens.sum'")
        c.commit()
        s.capture(self.c,self.root,T+10)
        self.assertEqual(self.rows("select value,available_at from signal_daily where token_type='input'"),[(17,T+10)])
        self.assertEqual(self.rows('select max(cause),max(waste_reason),max(tokens_bucket),max(api_calls_bucket),max(limit_hit),max(window_bucket) from signal_daily'),
                         [('cache_expired','retry','lt_2k','3_to_5','yes','lt_32k')])
        self.assertEqual(self.rows('select count(*) from signal_attempt'), [(0,)])
        self.assertNotIn('PRIVATE',str(list(self.c.iterdump())))
