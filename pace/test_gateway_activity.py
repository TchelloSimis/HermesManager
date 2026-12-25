"""Private socket pairs only; these tests never contact a gateway."""
import io
import json
import os
import socket
import time
import unittest
from contextlib import redirect_stderr, redirect_stdout
from unittest.mock import patch

import gateway_activity as g


CANARY = 'synthetic-private-field'


def reply(count, units, **extra):
    result = dict(active_agents=count, active_work=units, pid=os.getpid())
    result.update(extra)
    return {'protocol': 1, 'id': 1, 'ok': True, 'result': result}


class GatewayActivity(unittest.TestCase):
    def query(self, response, *, service=True, wrong_uid=False):
        # The test peer is this process. Only the systemd membership check
        # is simulated; framing, deadline and SO_PEERCRED use real sockets.
        wire = response if isinstance(response, bytes) else json.dumps(response).encode() + b'\n'
        client, peer = socket.socketpair()
        output = io.StringIO()
        with peer, client, patch.object(g, '_connect', return_value=client) as connect, \
                patch.object(g, '_in_service', return_value=service), \
                patch.object(g.os, 'geteuid', return_value=os.getuid()+int(wrong_uid)), \
                redirect_stdout(output), redirect_stderr(output), self.assertNoLogs(level='DEBUG'):
            if wire:
                peer.sendall(wire)
                peer.shutdown(socket.SHUT_WR)
            count = g.workload()
            connect.assert_called_once()
            self.assertTrue(count is None or type(count) is int)
            self.assertEqual(output.getvalue(), '')
            self.assertEqual(client.fileno(), -1)
            try:
                request = peer.recv(4096)
            except ConnectionResetError:
                request = b''
            if service and not wrong_uid:
                self.assertEqual(json.loads(request), {'verb':'active-work','id':1,'protocol':1})
                self.assertEqual(request.count(b'\n'), 1)
            else:
                self.assertEqual(request, b'')
            return count

    def test_aggregate_only_and_explicit_zero(self):
        self.assertEqual(self.query(reply(0, [])), 0)
        self.assertEqual(self.query(reply(1, [{'kind':'chat', 'idle_s':0.0}])), 1)
        units = [{'kind': kind, 'session': CANARY, 'goal': CANARY, 'command': CANARY,
                  'title': CANARY, 'pid': 77} for kind in ('session', 'delegation', 'api')]
        self.assertEqual(self.query(reply(3, units)), 3)

    def test_nonzero_idle_and_watcher_do_not_change_total(self):
        units = [{'kind':'chat', 'idle_s':20}, {'kind':'process', 'command':CANARY}]
        units.extend({'kind':'delegation', 'goal':CANARY} for _ in range(7))
        self.assertEqual(self.query(reply(8, units)), 8)

    def test_no_recount_or_restart_adjustment(self):
        self.assertEqual(self.query(reply(0, [{'kind':'process'}, {'kind':'notice'}])), 0)
        self.assertEqual(self.query(reply(2, [{'kind':'cron','restart_safe':True},
                                              {'kind':'cron','wedged':True}])), 2)
        self.assertEqual(self.query(reply(4, [{'kind':'managed'}, {'kind':'unknown'}])), 4)
        self.assertEqual(self.query(reply(10_000, [])), 10_000)

    def test_inconsistent_or_unverifiable(self):
        for count in (None, True, False, -1, 1.0, '0', 10_001, 10**30):
            self.assertIsNone(self.query(reply(count, [])))
        for units in (None, {}):
            self.assertIsNone(self.query(reply(1, units)))
        missing = reply(0, [])
        del missing['result']['active_agents']
        self.assertIsNone(self.query(missing))
        self.assertIsNone(self.query(reply(0, [], profile=CANARY)))
        self.assertIsNone(self.query(reply(0, [], pid=os.getpid()+1)))
        self.assertIsNone(self.query(reply(0, [], pid=True)))

    def test_only_trusted_peer_before_send(self):
        self.assertIsNone(self.query(b'', service=False))
        self.assertIsNone(self.query(b'', wrong_uid=True))

    def test_fixed_user_service_not_a_sibling(self):
        group = b'0::/user.slice/user-12.slice/user@12.service/app.slice/hermes-gateway.service\n'
        with patch.object(g.Path, 'read_bytes', return_value=group):
            self.assertTrue(g._in_service(1, 12))
            self.assertFalse(g._in_service(1, 13))
        with patch.object(g.Path, 'read_bytes', return_value=group.replace(b'gateway.', b'gateway-alt.')):
            self.assertFalse(g._in_service(1, 12))

    def test_malformed_and_incomplete(self):
        for key, val in (('protocol',2),('protocol',True),('id',False),('id',2),
                         ('ok',1),('ok',False),('result',None),('error',CANARY)):
            self.assertIsNone(self.query(dict(reply(0, []), **{key:val})))
        raw = json.dumps(reply(0, [])).encode()
        for data in (raw, raw+b'\n{}\n', b'{}\n', b'null\n', b'\xff\n',
                     b'{"ok": false,'+raw[1:]+b'\n', b' ' * g._LIMIT + raw + b'\n'):
            self.assertIsNone(self.query(data))

    def test_deadline_and_unavailable_transport(self):
        start = time.monotonic()
        with patch.object(g, '_TIMEOUT', 0.03):
            self.assertIsNone(self.query(b''))
        self.assertLess(time.monotonic()-start, 1)
        for error in (ImportError, PermissionError, TimeoutError, ValueError):
            with patch.object(g, '_connect', side_effect=error(CANARY)), self.assertNoLogs():
                self.assertIsNone(g.workload())


if __name__ == '__main__':
    unittest.main()
