import os
import inspect
import threading
from pathlib import Path
import sqlite3
import tempfile
import time
import unittest
from unittest.mock import patch

import pace_observer as p


class Hooks:
    def __init__(self):
        self.callbacks = {}

    def register_hook(self, name, callback):
        self.callbacks[name] = callback

    def on_unload(self, close):
        if hasattr(self,'close'):
            self.close()
        self.close = close
        self.drain = close.__self__.queue.join

    def send(self, name, **kwargs):
        callback = self.callbacks[name]
        accepted = inspect.signature(callback).parameters
        assert callback(**{k:v for k,v in kwargs.items() if k in accepted}) is None
        self.drain()


class Observer(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(dir=os.environ['TMPDIR'])
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.hooks = Hooks()
        self.x = dict(session_id='PRIVATE', task_id='PRIVATE', turn_id='PRIVATE',
                      provider='openai-codex', api_request_id='PRIVATE', started_at=time.time()-20,
                      model='gpt-6.3-astra', api_call_count=3, request_messages=['PRIVATE'],
                      system_prompt='PRIVATE', response='PRIVATE', assistant_message='PRIVATE',
                      base_url='PRIVATE', sender_id='PRIVATE', tool_count=9, assistant_tool_call_count=3)

    def register(self):
        with patch.object(p, 'ROOT', self.root):
            p.register(self.hooks)
        if hasattr(self.hooks,'close'):
            self.addCleanup(self.hooks.close)
        return self.hooks.send

    def rows(self):
        c = sqlite3.connect((self.root / p.FILE).as_uri() + '?mode=ro', uri=True)
        self.addCleanup(c.close)
        self.assertNotIn('PRIVATE', str(list(c.iterdump())))
        c.row_factory = sqlite3.Row
        return [dict(row) for row in c.execute('select * from observations order by seq')]

    def test_retry_shared_clock_and_replay(self):
        send = self.register()
        self.assertEqual(set(self.hooks.callbacks), set(p.HOOKS))
        for i, retry in enumerate([0, 0, 1]):
            send('pre_api_request', **self.x, retry_count=retry, approx_input_tokens=160)
            e = dict(self.x, ended_at=self.x['started_at']+i+1, api_duration=i+1,
                     retry_count=retry, status_code=429, retryable=True, reason='rate_limit',
                     max_retries=3, error={'message': 'PRIVATE'})
            send('api_request_error', **e)
            send('api_request_error', **e)
        send('pre_api_request', **self.x, retry_count=2)
        y = dict(self.x, ended_at=self.x['started_at']+10, api_duration=10, usage={
            'input_tokens': 10, 'cache_read_tokens': 25, 'cache_write_tokens': 4, 'output_tokens': 8,
            'reasoning_tokens': 3, 'total_tokens': 47, 'prompt_tokens': 39,
            'cache_write_by_ttl': [('5m', 4)], 'raw_usage': 'PRIVATE'})
        send('post_api_request', **y)
        send('post_api_request', **y)
        rows = self.rows()
        self.assertEqual([r['retry'] for r in rows], [0, 0, 1, 2])
        self.assertEqual(len({r['req'] for r in rows}), 1)
        self.assertEqual([r['outcome'] for r in rows], ['failed']*3 + ['success'])
        self.assertEqual([rows[-1][k] for k in ('inp','outp','rd','wr','reason','total','wr5m')],
                         [10, 8, 25, 4, 3, 47, 4])
        self.assertEqual(rows[0]['status'], 429)
        self.assertEqual(rows[0]['approx'], 160)
        self.assertEqual(rows[-1]['model'], 'gpt-6.3-astra')
        self.assertNotIn('tool_count', rows[-1])

    def test_auxiliary_stream_and_unknown(self):
        send = self.register()
        x = dict(self.x, model='PRIVATE', provider='PRIVATE', aux_task='compression', streaming=True,
                 session_id='', retry_count=0, plugin_id='PRIVATE')
        send('pre_auxiliary_call', **x)
        send('post_auxiliary_call', **x, error=None, usage=None, outcome='success')
        send('post_auxiliary_call', **dict(x, retry_count=1), error='PRIVATE', error_class='timeout')
        send('post_api_request', **self.x, usage={'input_tokens': True, 'output_tokens': -1,
             'cache_read_tokens': float('inf'), 'cache_write_tokens': 4.2})
        send('pre_api_request', **dict(self.x, api_request_id='other'))
        rows = self.rows()
        self.assertEqual(len(rows), 4)
        self.assertEqual(rows[0]['aux'], 'compression')
        self.assertEqual(rows[0]['outcome'], 'stream')
        self.assertEqual(rows[1]['failure'], 'timeout')
        self.assertIsNone(rows[0]['sid'])
        for r in rows:
            self.assertTrue(all(r[k] is None for k in ('inp','outp','rd','wr')))
        self.assertEqual(rows[-1]['outcome'], 'pending')

    def test_turnless_auxiliary_replay_and_cache(self):
        send = self.register()
        x = dict(session_id='', task_id='', turn_id='', api_request_id='', started_at=time.time()-1,
                 aux_task='cache_warm', retry_count=1, api_call_count=2, model='gpt-6.3-astra')
        send('pre_auxiliary_call', **x, approx_input_tokens=70)
        for _ in range(2):
            send('post_auxiliary_call', **x, outcome='success', usage={'cache_read_tokens':0},
                 ended_at=x['started_at']+.2, api_duration=.2)
        rows = self.rows()
        self.assertEqual(len(rows),1)
        self.assertEqual([rows[0][k] for k in ('sid','req','approx','rd','wr','failed')], [None,None,70,0,None,0])

    def test_hierarchy_and_failed_turn(self):
        send = self.register()
        x = dict(parent_session_id='PRIVATE', parent_turn_id='PRIVATE', child_session_id='CHILD',
                 child_role='PRIVATE', child_goal='PRIVATE')
        send('subagent_start', **x, child_subagent_id='PRIVATE')
        send('subagent_stop', **x, child_status='completed', duration_ms=108,
             child_summary='PRIVATE', tool_call_history='PRIVATE')
        send('on_session_end', **self.x, failed=True, failure_class='rate_limit',
             failure_attempts=3, failure_resets_at=1900000000, failure_retryable=True)
        rows = self.rows()
        self.assertEqual(rows[0]['parent'], rows[2]['sid'])
        self.assertEqual(rows[0]['sid'], rows[1]['sid'])
        self.assertEqual(rows[1]['duration_ms'], 108)
        self.assertEqual(rows[2]['failure_reset'], 1900000000)
        self.assertEqual(rows[2]['attempts'], 3)

    def test_private_concurrent_profiles(self):
        from concurrent.futures import ThreadPoolExecutor
        send = self.register()
        h = Hooks()
        with patch.object(p,'ROOT',self.root), patch.dict(os.environ, HERMES_HOME=str(self.root/'PRIVATE')):
            p.register(h)
            self.addCleanup(h.close)
        def pair(i):
            for callback in (send,h.send):
                x = dict(self.x,api_request_id=str(i))
                callback('pre_api_request', **x,retry_count=0)
                callback('post_api_request', **x,usage={'input_tokens':i})
        with ThreadPoolExecutor(max_workers=3) as pool:
            list(pool.map(pair,range(12)))
        rows = self.rows()
        self.assertEqual(len({r['profile'] for r in rows}),2)
        self.assertEqual(len({r['sid'] for r in rows}),2)
        self.assertEqual(len(rows),24)
        self.assertTrue(all(r['outcome']=='success' and not r['lost'] for r in rows))

    def test_blocked_writer_bounded_queue_and_no_payload(self):
        self.register()
        started, release = threading.Event(), threading.Event()
        callback = self.hooks.callbacks['pre_api_request']
        forbidden = {'request','response','error','request_messages','system_prompt','conversation_history',
                     'child_goal','child_summary','tool_call_history','base_url','assistant_message','user_message'}
        for fn in self.hooks.callbacks.values():
            params = inspect.signature(fn).parameters
            self.assertFalse(forbidden.intersection(params))
            self.assertTrue(all(k.kind == k.KEYWORD_ONLY for k in params.values()))
        def blocked(*args):
            started.set()
            release.wait(3)
            return True
        with patch.object(p,'record',side_effect=blocked):
            try:
                callback(api_request_id='PRIVATE',model='PRIVATE')
                self.assertTrue(started.wait(2))
                for n in range(p.CAPACITY+2):
                    callback(api_request_id='PRIVATE',model='PRIVATE',started_at=n)
                sink = self.hooks.close.__self__
                self.assertEqual(sink.queue.qsize(),p.CAPACITY)
                self.assertEqual(sink.dropped,2)
                self.assertNotIn('PRIVATE',str(sink.queue.queue[0]))
            finally:
                release.set()
            self.hooks.drain()

    def test_custody_and_fail_open(self):
        self.root.chmod(0o755)
        self.register()
        self.assertFalse(self.hooks.callbacks)
        self.root.chmod(0o700)
        f = self.root / p.FILE
        f.symlink_to(self.root / 'nowhere')
        self.register()
        self.assertFalse(self.hooks.callbacks)
        self.assertFalse(f.exists())
        f.unlink()
        send = self.register()
        self.assertEqual(f.stat().st_mode & 0o777, 0o600)
        with patch.object(p.sqlite3, 'connect', side_effect=sqlite3.OperationalError('PRIVATE')):
            send('pre_api_request', **self.x)
        send('post_api_request', **self.x)
        self.assertEqual(self.rows()[0]['lost'], 1)
