"""Quota imports and signed V2 transfers, using synthetic local state only."""
from contextlib import closing
from datetime import datetime, timezone
import gzip
import io
import json
import os
import sys
import time
import unittest
from unittest.mock import patch

import bridge as b
import plan
import telemetry as t
import test_estimates
import test_public


class FiveHour(unittest.TestCase):
    def setUp(self):
        self.at = 1800000120  # 120 seconds into a UTC bucket
        self.clock = self.enterContext(patch.object(time, 'time', return_value=self.at))
        f = self.f = test_public.Public()
        self.addCleanup(f.doCleanups)
        f.setUp()

    def start(self, provider='anthropic'):
        self.f.start(provider)
        self.assertNotIn('five_hour', self.page())

    def page(self, job='v2-start'):
        return b.api(self.f.request(job=job))

    def collect(self):
        b.collect(b.sources())
        return self.page()

    def cli(self, *args, data='', provider='anthropic', ok=True):
        argv = ['plan.py', '--state', str(self.f.root), '--provider', provider, *args]
        with patch.object(sys, 'argv', argv), patch.object(sys, 'stdin', io.TextIOWrapper(io.BytesIO(data.encode()))), \
                patch.object(sys, 'stdout', io.StringIO()) as out, patch.object(sys, 'stderr', io.StringIO()) as err:
            if ok:
                plan.main()
                self.assertEqual(err.getvalue(), '')
            else:
                with self.assertRaises(SystemExit) as refused:
                    plan.main()
                self.assertEqual(refused.exception.code, 2)
            self.assertNotIn('hidden', out.getvalue() + err.getvalue())
            return out.getvalue()

    def status(self, **limits):
        return self.cli('--source', 'claude-statusline', data=json.dumps(dict(rate_limits=limits, session_id='hidden')))

    def test_independent_windows_and_no_calibration(self):
        self.start()
        short = dict(used_percentage=0, resets_at=self.at+18000)
        week = dict(used_percentage=55.5, resets_at=self.at+40000)
        self.status(five_hour=short)
        self.assertNotIn('five_hour', self.page())  # after last_good
        page = self.collect()
        self.assertEqual(page['five_hour'], [[self.at, 0, self.at+18000]])
        self.assertEqual(page['samples'], [])
        self.assertIsNone(page['pace2']['estimate'])
        self.assertTrue(all(row[16] is None for row in page['ledger']))
        self.status(seven_day=week, five_hour=dict(short, used_percentage=False))
        weekly = self.page()
        self.assertEqual(weekly['five_hour'], page['five_hour'])
        self.assertEqual(weekly['samples'], [[self.at, 55.5, self.at+40000]])
        self.status(seven_day=None, five_hour=dict(short, used_percentage=8.625))
        self.assertEqual(self.page()['five_hour'][0][1], 8.625)
        self.assertEqual(self.page()['samples'], weekly['samples'])
        self.status(seven_day=dict(week, used_percentage=0), five_hour=dict(short, used_percentage=100))
        both = self.page()
        self.assertEqual(both['samples'][0][1], 0)
        self.assertEqual(both['five_hour'][0][1], 100)
        self.assertNotIn(b'hidden', (self.f.root/'pace.db').read_bytes())

    def test_manual_both_providers_and_legacy_database(self):
        for provider in ('anthropic', 'codex'):
            self.f.root = self.f.root.parent/provider
            self.start(provider)
            with closing(b.database()) as db, db:
                db.execute('drop table five_hour')
            reset = datetime.fromtimestamp(self.at+1, timezone.utc).isoformat()
            args = ['--source', 'manual', '--reset', reset, '--used', '23.125']
            self.cli(*args, provider=provider)
            self.cli(*args, '--window', '5h', provider=provider)
            b.init()
            page = self.collect()
            self.assertEqual(page['samples'], [[self.at, 23.125, self.at+1]])
            self.assertEqual(page['five_hour'], page['samples'])
            self.cli(*args, '--window', 'invalid', provider=provider, ok=False)

    def test_invalid_inputs_and_guards(self):
        self.f.setup_state('anthropic')
        def store():
            plan.store(self.f.root, 'anthropic', 1, int(time.time())+60, window='5h')
        with self.assertRaises(ValueError):store()
        self.clock.return_value = self.f.cut
        self.page()
        with self.assertRaises(ValueError):store()
        self.clock.return_value = self.at
        with self.assertRaises(ValueError):plan.store(self.f.root, 'codex', 2, self.at+1, window='5h')
        with patch.object(os, 'geteuid', return_value=-1), self.assertRaises(PermissionError):store()
        for used, reset in ([(v, self.at+1) for v in (True, None, '0', -1, 100.1, float('nan'), float('inf'))] +
                            [(1, v) for v in (False, self.at+0.5, self.at, self.at+18001, str(self.at+1))]):
            data = json.dumps(dict(rate_limits=dict(five_hour=dict(used_percentage=used, resets_at=reset))))
            self.cli('--source', 'claude-statusline', data=data, ok=False)
        self.cli('--source', 'claude-statusline', data='{"rate_limits":{"five_hour":{},"five_hour":{}}}', ok=False)
        self.cli('--source', 'claude-statusline', data='x'*(plan.LIMIT+1), ok=False)
        self.cli('--source', 'claude-statusline', '--window', '5h', ok=False)
        self.assertNotIn('five_hour', self.collect())
        self.clock.return_value = self.at+900
        store()
        self.clock.return_value = self.at+901
        with self.assertRaises(ValueError):store()
        self.clock.return_value = self.at+899
        with self.assertRaises(ValueError):store()
        self.clock.return_value = self.at+901
        self.assertEqual(self.collect()['five_hour'], [[self.at+900, 1, self.at+960]])

    def test_none_never_exports(self):
        self.start('none')
        with closing(b.database()) as db, db:
            db.execute('insert into five_hour values(?,?,?)', (self.at, 30, self.at+60))
        self.assertNotIn('five_hour', self.collect())
        with self.assertRaises(ValueError):plan.store(self.f.root, 'none', 1, self.at+1, window='5h')

    def test_calibrated_week_unchanged_after_short_import_and_byte_split(self):
        f = test_estimates.Claude()
        self.addCleanup(f.doCleanups)
        f.setUp()
        f.train()
        f.event('root', 32500, tokens=125000)
        f.event('child', 32510, 'claude-sonnet-5-5', parent='root')
        before = f.collect(32600)
        self.assertEqual(before['pace2']['status'], 'calibrado')
        self.assertEqual([r[16] for r in before['ledger'] if r[16] is not None], [.5, .5])
        self.clock.return_value = f.base+32600
        plan.store(f.root, 'anthropic', 99, f.base+33000, window='5h')
        with patch.object(b, 'PAGE_BYTES', 1500):
            page = f.collect(32600)
            self.assertTrue(page['more'])
            self.assertEqual(page['five_hour'], [[f.base+32600, 99, f.base+33000]])
            rows = {key: [] for key in ('samples', 'actors', 'ledger')}
            pages = b.snapshots.images[page['image']][2]
            for offset, payload in sorted(pages.items()):
                raw = gzip.decompress(payload)
                self.assertLessEqual(len(raw), b.PAGE_BYTES)
                part = json.loads(raw)
                self.assertEqual('five_hour' in part, offset == 0)
                self.assertEqual(part['pace2'], before['pace2'])
                self.assertEqual(part['sizes'], before['sizes'])
                self.assertEqual(len(part['actors']), len(part['ledger']))
                for key in rows:
                    rows[key].extend(part[key])
            for key in rows:
                self.assertEqual(rows[key], before[key])

    def test_generation_frozen_resume_buckets_and_actors(self):
        self.start('codex')
        with closing(self.f.source()) as db, db:
            db.execute('alter table sessions add column parent_session_id text')
            db.execute("insert into sessions values('private','subagent','default','gpt-5',?,?,15,1,null,null,null,'hidden-id')",
                       (self.at-10, self.at-9))
        reset = self.at+900
        def store(n):
            plan.store(self.f.root, 'codex', n, reset, window='5h')
        store(1)
        with patch.object(t, 'PAGE', 1):
            first = self.collect()
            tag = 'v2-start-{epoch}-{collected}-{generation}'.format(**first)
            self.assertTrue(self.page(tag)['unchanged'])
            cursor = first['next']
            old = self.page(cursor)
            store(2)
            corrected = self.page(tag)
            self.assertNotEqual(corrected['generation'], first['generation'])
            self.assertEqual(corrected['five_hour'], [[self.at, 2, reset]])
            self.assertEqual(old, self.page(cursor))
            self.clock.return_value = self.at+1
            store(3)
            self.assertEqual(self.page()['five_hour'], corrected['five_hour'])
            self.clock.return_value = self.at+179
            store(4)
            self.clock.return_value = self.at+180
            store(5)
            page = self.collect()
            newest_cursor = page['next']
            self.assertEqual(page['five_hour'], [[self.at+179, 4, reset], [self.at+180, 5, reset]])
            self.assertEqual(len(page['sizes']), 6)
            self.assertEqual(sum(page['sizes']), page['total'])
            self.assertEqual(page['sizes'], first['sizes'])
            actors = []
            while True:
                self.assertEqual(len(page['actors']), len(page['ledger']))
                actors.extend(page['actors'])
                if not page['more']:break
                page = self.page(page['next'])
                self.assertNotIn('five_hour', page)
            self.assertEqual(len(actors), 2)
            self.assertIn('', actors)
            self.assertRegex(next(a for a in actors if a), '^[0-9a-f]{32}$')
            with closing(b.database()) as db, db:
                other = t.image(db, 'v2-start')
                self.assertEqual(other['five_hour'], self.page()['five_hour'])
                self.assertNotIn('five_hour', t.image(db, other['next']))
            self.clock.return_value += t.TTL+1
            self.assertEqual(self.page(newest_cursor), {'expired': True})

    def test_full_history_retention_empty_ledger_and_gzip(self):
        self.f.cut = self.at-80*86400
        self.start('anthropic')
        with closing(self.f.source()) as db, db:
            db.execute('delete from messages')
            db.execute('delete from sessions')
        floor = self.at-70*86400
        with closing(b.database()) as db, db:
            db.executemany('insert into five_hour values(?,?,?)',
                           ((stamp, 23.12345678912345, stamp+18000) for stamp in range(floor-300, self.at+1, 300)))
        b.collect(b.sources())
        payload = b.api(self.f.request(), compressed=True)
        raw = gzip.decompress(payload)
        self.assertLessEqual(len(raw), b.PAGE_BYTES)
        page = json.loads(raw)
        self.assertEqual((page['total'], page['actors'], page['more']), (0, [], False))
        self.assertEqual([row[0] for row in page['five_hour']], list(range(floor+300, self.at+1, 300)))
        self.assertEqual(len(page['five_hour']), 20160)
        with closing(b.database()) as db:
            self.assertGreaterEqual(db.execute('select min(t) from five_hour').fetchone()[0], floor)
        self.clock.return_value += 70*86400+1
        self.assertNotIn('five_hour', self.collect())
        with closing(b.database()) as db:
            self.assertEqual(db.execute('select count(*) from five_hour').fetchone()[0], 0)


if __name__ == '__main__':
    unittest.main()
