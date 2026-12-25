"""Local, global active-work snapshot. Never forward, persist or log its units."""
import json
import os
import socket
import struct
import time
from pathlib import Path

_TIMEOUT = 0.6
_LIMIT = 64 * 1024
_REQUEST = b'{"verb":"active-work","id":1,"protocol":1}\n'


def _connect():
    # The generic query_gateway_control doesn't verify the Unix peer. Use
    # Hermes' authenticated transport so we can check the instance BEFORE send.
    from hermes_cli.gateway_runtime_discovery import connect_private
    return connect_private(Path.home() / '.hermes', timeout=_TIMEOUT)


def _in_service(pid, uid):
    prefix = f'0::/user.slice/user-{uid}.slice/user@{uid}.service/'
    group = Path(f'/proc/{pid}/cgroup').read_bytes().decode().strip()
    return group.startswith(prefix) and group.endswith('/hermes-gateway.service')


def _unique(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError
    return obj


def _count(answer, pid):
    if (not isinstance(answer, dict) or set(answer) != {'ok','protocol','id','result'}
            or answer['ok'] is not True or any(type(answer[k]) is not int or answer[k] != 1
                                               for k in ('protocol','id'))):
        return None
    result = answer['result']
    if (not isinstance(result, dict) or set(result) != {'pid','active_agents','active_work'}
            or type(result['pid']) is not int or result['pid'] != pid):
        return None
    # The diagnostic list has a different scope. Never recount its entries.
    if not isinstance(result['active_work'], list):
        return None
    total = result['active_agents']
    return total if type(total) is int and 0 <= total <= 10_000 else None


def workload() -> int | None:
    """Global active_agents as reported; not restart blockers or authorization."""
    try:
        deadline = time.monotonic() + _TIMEOUT
        with _connect() as peer:
            pid, uid, _ = struct.unpack('iII', peer.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
            if pid <= 0 or uid != os.geteuid() or not _in_service(pid, uid):
                return None
            peer.settimeout(deadline - time.monotonic())
            peer.sendall(_REQUEST)
            raw = bytearray()
            while len(raw) < _LIMIT:
                peer.settimeout(deadline - time.monotonic())
                chunk = peer.recv(min(16384, _LIMIT - len(raw)))
                if not chunk:
                    return None
                raw.extend(chunk)
                if b'\n' in chunk:
                    if not raw.endswith(b'\n') or raw.count(b'\n') != 1:
                        return None
                    value = _count(json.loads(raw.decode(), object_pairs_hook=_unique), pid)
                    return value if time.monotonic() < deadline else None
    except (ImportError, AttributeError, OSError, ValueError, RuntimeError, TypeError, OverflowError, struct.error):
        pass  # optional status; no exception detail, retry, state file or RPC fallback
    return None
