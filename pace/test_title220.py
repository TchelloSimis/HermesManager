"""Synthetic V2 title disclosure gates, including the signed bridge path."""
import json
import unittest
from unittest.mock import patch

import telemetry as t
import test_bridge_v2 as bridge_tests
import test_lineage211 as lineage_tests


class Titles(unittest.TestCase):
    def setUp(self):
        self.fixture = f = lineage_tests.Lineage()
        self.addCleanup(f.doCleanups)
        f.setUp()
        self.src, self.out = f.s, f.c
        self.sync, self.ident = f.sync, f.ident

    def add(self, sid, kind, start, title, parent=None, profile='default'):
        self.fixture.add(sid, kind, parent, start, 17, profile)
        self.src.execute('update sessions set title=? where id=?', (title, sid))

    def test_no_inactive_or_child_title_even_before_publishing(self):
        self.add('root-canary', 'group', -100, 'Roteiro 🏔')
        self.add('mid-canary', 'subagent', -90, 'Middle', 'root-canary')
        self.add('leaf-canary', 'subagent', 1, 'Leaf', 'mid-canary')
        self.add('cut-canary', 'desktop', 0, 'Baseline')
        self.add('future-canary', 'desktop', 6, 'Future')
        self.add('idle-canary', 'desktop', 2, 'Inactive')
        self.src.execute("""update sessions set api_call_count=0,input_tokens=0,output_tokens=0,
                         cache_read_tokens=0,reasoning_tokens=0 where id='idle-canary'""")
        with patch.object(t, 'clean_title', wraps=t.clean_title) as cleaned:
            page = self.sync(5)
        self.assertEqual(page['labels'], [['default', self.ident('root-canary'), 'Roteiro 🏔', 'Grupo', '', 1]])
        self.assertEqual([row[9] for row in page['ledger']], [17])
        for marker in ('-canary', 'Middle', 'Leaf', 'Baseline', 'Future', 'Inactive'):
            self.assertNotIn(marker, str(cleaned.call_args_list) + str(page) + str(list(self.out.iterdump())))

    def test_no_cross_profile_or_reverse_time_edge(self):
        self.add('other', 'desktop', 1, 'Other', profile='elsewhere')
        self.add('first', 'subagent', 2, 'Hidden', 'other')
        self.add('second', 'subagent', 2, 'Hidden', 'late')
        self.add('late', 'cli', 3, 'Late')
        self.add('third', 'subagent', 4, 'Hidden', 'first')
        page = self.sync(6)
        self.assertEqual(page['labels'], [['default', self.ident('late'), 'Late', 'CLI', '', 0]])
        self.assertEqual(len({x[3] for x in page['ledger']}), 5)

    def test_relabel_and_clear_without_new_delta(self):
        self.add('raw-canary', 'desktop', 0, 'Original')
        self.assertFalse(self.sync(0)['labels'])
        self.src.execute('update sessions set input_tokens=input_tokens+2')
        page = self.sync(1)
        for value, expected in [('Original', 'Original'), ('  Nova\tideia', 'Nova ideia'),
                                ('token=CANARY', ''), ('raw-canary', ''), ('Resumo: raw-canary', ''), (None, '')]:
            with self.subTest(value=value):
                self.src.execute('update sessions set title=?', (value,))
                newer = self.sync(2)
                self.assertEqual(newer['ledger'], page['ledger'])
                self.assertEqual(newer['labels'], [['default', self.ident('raw-canary'), expected, 'Desktop', '', 0]])
                self.assertEqual(list(self.out.execute('select title from labels')), [(expected,)])
        self.src.execute("update sessions set title='Safe', profile_name='elsewhere'")
        self.assertFalse(self.sync(3)['labels'])

    def test_projection_filters_unpruned_rows_and_counts_active_children_once(self):
        self.add('parent-id', 'bot_room', -5, 'Plano')
        self.add('child-id', 'subagent', 1, 'Hidden', 'parent-id')
        self.add('idle-id', 'subagent', -1, 'Stale', 'parent-id')
        self.sync(2)
        self.out.execute("insert into archive select ?,a,id,k,model,1 from ledger", (self.fixture.cut+1,))
        self.out.execute("insert into labels values('default','stale','Inactive','CLI','')")
        self.out.execute("insert into family values('default',?,?,'chat',1,'grupo')",
                         (self.ident('idle-id'), self.ident('parent-id')))
        self.assertEqual(list(self.out.execute(t.V2_LABELS)),
                         [('default', self.ident('parent-id'), 'Plano', 'Grupo', '', 1)])

    def test_cron_id_and_inactive_routine_are_not_fallbacks(self):
        sid = 'cron_canaryid_20251101_123456'
        self.add(sid, 'cron', -10, 'canaryid · nov 01 12:34')
        self.add('cron_canaryid_20251102_123456', 'cron', -8, 'Archived · nov 02 12:34')
        self.add('worker', 'subagent', 2, 'Not a title', sid)
        page = self.sync(3)
        self.assertEqual(page['labels'], [['default', self.ident(sid), '', 'Rotina', '', 1]])
        self.assertNotIn('canaryid', str(page))
        self.assertNotIn('Archived', str(page))


class SignedArchive(unittest.TestCase):
    def setUp(self):
        self.fx = f = bridge_tests.V2()
        self.addCleanup(f.doCleanups)
        f.setUp()
        f.sync()

    def test_first_archive_only_nested_then_exact_expiry(self):
        f, epoch = self.fx, bridge_tests.E
        for sid, kind, parent, title, age in [('root-id', 'desktop', None, 'Arquivo', -90),
                ('child-id', 'subagent', 'root-id', 'Not public', -75),
                ('leaf-id', 'subagent', 'child-id', 'Not public', -70),
                ('idle-id', 'desktop', None, 'Inactive', -60)]:
            f.session(sid, epoch+age, 500, title)
            f.src.execute('update sessions set source=?,parent_session_id=?,ended_at=? where id=?',
                          (kind, parent, epoch-5, sid))
        f.src.executemany("insert into messages(session_id,role,timestamp,content) values(?,?,?,'BODY')",
                          [('idle-id', 'assistant', epoch), ('idle-id', 'user', epoch+1),
                           ('leaf-id', 'assistant', epoch+1), ('child-id', 'assistant', epoch+1)])
        f.collect(epoch+1)
        page = f.sync()
        self.assertEqual(page['sizes'], [0, 0, 0, 1, 0, 1])
        root = page['archive'][0][2]
        self.assertEqual(page['archive'], [[epoch+1, 'default', root, 'chat', 'unknown', 2]])
        self.assertEqual(page['labels'], [['default', root, 'Arquivo', 'Desktop', '', 2]])
        for marker in ('-id', 'Inactive', 'Not public', 'BODY'):
            self.assertNotIn(marker, json.dumps(page))
        f.src.execute('delete from messages')
        f.src.execute("update sessions set title='Revisado' where id='root-id'")
        f.collect(epoch+90*bridge_tests.DAY+1)
        self.assertEqual(f.sync()['labels'], [['default', root, 'Revisado', 'Desktop', '', 2]])
        f.collect(epoch+90*bridge_tests.DAY+2)
        self.assertEqual(f.sync()['sizes'], [0]*6)
        for table in ('family', 'labels', 'archive'):
            self.assertEqual(list(f.c.execute('select * from '+table)), [])

    def test_same_session_id_in_two_profiles_and_paged_projection(self):
        import sqlite3
        from contextlib import closing
        from test_lastro import SCHEMA
        f, epoch = self.fx, bridge_tests.E
        second = f.path.with_name('second.db')
        f.profiles['second'] = second
        f.session('shared-id', epoch-5, 900, 'Uma')
        with closing(sqlite3.connect(second)) as other, other:
            other.executescript(SCHEMA)
            other.execute("insert into sessions(id,source,started_at,title) values('shared-id','local',?,'Duas')",
                          (epoch-50,))
            other.execute("insert into messages(session_id,role,timestamp) values('shared-id','assistant',?)",
                          (epoch+1,))
        f.src.execute("insert into messages(session_id,role,timestamp) values('shared-id','assistant',?)", (epoch+1,))
        f.collect(epoch+2)
        page = f.sync()
        self.assertEqual(page['sizes'], [0, 0, 0, 2, 0, 2])
        self.assertEqual([(r[0], r[2]) for r in page['labels']], [('default', 'Uma'), ('second', 'Duas')])
        self.assertEqual([r[1:3] for r in page['archive']], [r[:2] for r in page['labels']])
        self.assertNotEqual(page['labels'][0][1], page['labels'][1][1])
        self.assertNotIn('shared-id', str(page))
        with patch.object(t, 'PAGE', 1):
            part = t.image(f.c, 'v2-start')
            labels = list(part['labels'])
            while part['more']:
                part = t.image(f.c, part['next'])
                labels.extend(part['labels'])
        self.assertEqual(labels, page['labels'])

    def test_no_opt_in_no_title(self):
        f, epoch = self.fx, bridge_tests.E
        f.session('one', epoch+1, 10, 'Not requested')
        f.src.commit()
        t.capture(f.c, f.profiles, b'fixture', epoch+2, names=False)
        t.archive(f.c, f.profiles, b'fixture', epoch+2)
        self.assertEqual(list(f.c.execute('select title from labels')), [])
