"""Additional, read-only Android installations. No change to the primary keys.

The local OS user grants access. A companion's authentication-bound key can
provision one reader, never act as the owner. All registry mutations run in
BEGIN IMMEDIATE; sync checks the same snapshot it serves, on every page.
"""
import argparse
import base64
from contextlib import closing
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import sys
import time

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


META = 'devices_v1'
TTL = 600
LIMIT = 16
ID = re.compile('[0-9a-f]{32}')


def require(ok):
    if not ok:
        raise PermissionError


def public_key(text):
    pk = serialization.load_der_public_key(base64.b64decode(text, validate=True))
    require(isinstance(pk, ec.EllipticCurvePublicKey) and isinstance(pk.curve, ec.SECP256R1))
    return pk


def canonical(key):
    pk = public_key(key)
    raw = pk.public_numbers().public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    require(base64.b64encode(raw).decode() == key)
    return pk.public_numbers()


def primary(c):
    owners = c.execute('select pk from phone limit 2').fetchall()
    require(len(owners) == 1)
    owner = owners[0][0]
    row = c.execute("select v from pace_meta where k='read_key'").fetchone()
    reader = json.loads(row[0]) if row else None
    if row:
        require(isinstance(reader, list) and len(reader) == 4 and reader[0] == owner)
    return owner, reader


def controls(c, key):
    # The original Android UI queries status with its reader, not its owner key.
    owner, reader = primary(c)
    return key == owner or (reader is not None and key == reader[1])


def registry(c):
    owner, reader = primary(c)
    owner_key = public_key(owner)
    if reader:
        require(canonical(reader[1]) != owner_key.public_numbers())
    cut = c.execute("select v from pace_meta where k='epoch'").fetchone()
    require(cut and type(cut[0]) is int and cut[0] > 0)
    row = c.execute('select v from pace_meta where k=?', (META,)).fetchone()
    if not row:
        return dict(owner=owner, epoch=cut[0], devices={})
    require(isinstance(row[0], str) and len(row[0]) <= 65536)
    data = json.loads(row[0])
    require(data['owner'] == owner and data['epoch'] == cut[0])
    devices = data['devices']
    require(isinstance(devices, dict) and len(devices) <= LIMIT)
    keys = {owner}
    if reader:
        keys.add(reader[1])
    for identifier, item in devices.items():
        require(ID.fullmatch(identifier) and type(item['issued']) is int)
        require(re.fullmatch('[0-9a-f]{64}', item['digest']))
        auth, binding = item['auth'], item['binding']
        if auth is not None:
            require(isinstance(auth, str) and auth not in keys)
            keys.add(auth)
        if binding is not None:
            require(auth and len(binding) == 4 and binding[0] == auth and binding[1] not in keys)
            keys.add(binding[1])
    return data


def save(c, data):
    require(c.in_transaction)
    c.execute('insert or replace into pace_meta(k,v) values(?,?)', (META, json.dumps(data)))


def unused(c, data, key):
    owner, reader = primary(c)
    require(canonical(key) != public_key(owner).public_numbers())
    require(not reader or key != reader[1])
    for item in data['devices'].values():
        require(key != item['auth'] and (not item['binding'] or key != item['binding'][1]))


def redeem(c, req):
    token, key = req.get('token', ''), req['key']
    require(isinstance(token, str) and re.fullmatch('[a-zA-Z0-9_-]{43}', token))
    digest = hashlib.sha256(token.encode()).hexdigest()
    data = registry(c)
    for item in data['devices'].values():
        if secrets.compare_digest(digest, item['digest']):
            require(0 <= time.time()-item['issued'] < TTL)
            if item['auth'] is None:
                unused(c, data, key)
                item['auth'] = key
                save(c, data)
            else:
                # Recover a lost pair response only for this exact key.
                require(item['auth'] == key and item['binding'] is None)
            return
    raise PermissionError


def verify(c, req):
    op, job, key = req['op'], req.get('job', ''), req['key']
    stamp, cursor = req['stamp'], req.get('cursor', 0)
    require(type(stamp) is int and type(cursor) is int and isinstance(job, str)
            and abs(time.time()-stamp) <= 90)
    owner, reader = primary(c)
    if key != owner:
        require(op in ('sync', 'status', 'authorize-read'))
        if reader and key == reader[1]:
            require(op != 'authorize-read')
        else:
            # No restart, job reconciliation, initial cut or other delegation.
            require(op != 'status' or not job)
            devices = registry(c)['devices'].values()
            if op == 'authorize-read':
                require(any(d['auth'] == key for d in devices))
            else:
                require(any(d['binding'] and d['binding'][1] == key for d in devices))
    msg = f'{op}:{stamp}:{job}:{cursor}'.encode()
    public_key(key).verify(base64.b64decode(req['sig'], validate=True), msg, ec.ECDSA(hashes.SHA256()))
    return key == owner


def authorize(c, req):
    require(c.in_transaction and req['op'] == 'authorize-read')
    admin = verify(c, req)
    nonce, key = req['job'].split(':')
    require(ID.fullmatch(nonce) and req['cursor'] == 0)
    require(canonical(key) != public_key(req['key']).public_numbers())
    binding = [req['key'], key, req['stamp'], [nonce]]
    if admin:
        prior = primary(c)[1]
        # Initial owner provisioning may precede the first epoch.
        if not prior and c.execute('select 1 from pace_meta where k=?', (META,)).fetchone():
            unused(c, registry(c), key)
    else:
        data = registry(c)
        item = next(d for d in data['devices'].values() if d['auth'] == req['key'])
        prior = item['binding']
        if not prior:
            unused(c, data, key)
    if prior:
        require(prior[:2] == binding[:2] and prior[2] <= req['stamp'])
        if prior[2] == req['stamp']:
            require(nonce not in prior[3] and len(prior[3]) < 32)
            binding[3].extend(prior[3])
    if admin:
        c.execute("insert or replace into pace_meta values('read_key',?)", (json.dumps(binding),))
    else:
        item['binding'] = binding
        save(c, data)
    return dict(authorized=True, nonce=nonce)


def commands(cmd):
    cmd.add_parser('devices', help='Listar aparelhos adicionais e convites')
    cmd.add_parser('invite', help='Convidar um aparelho adicional, somente leitura')
    cmd.add_parser('revoke', help='Cancelar convite ou revogar aparelho adicional').add_argument('id')


def invitation(b, host, identifier, token):
    cert = b.ROOT/'cert.pem'
    b.private(cert)
    pem = cert.read_text()
    san = x509.load_pem_x509_certificate(pem.encode()).extensions.get_extension_for_class(
        x509.SubjectAlternativeName).value.get_values_for_type(x509.IPAddress)
    require(len(san) == 1 and san[0] in ipaddress.ip_network('100.64.0.0/10'))
    require(host is None or str(san[0]) == host)
    path = b.ROOT/f'device-{identifier}.json'
    fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_WRONLY, 0o600)
    with os.fdopen(fd, 'w') as stream:
        json.dump(dict(url=f'https://{san[0]}:38443/pace', cert=pem, token=token), stream)
        stream.flush()
        os.fsync(stream.fileno())
    return path


def manage(b, args, host=None):
    require(args.action in ('devices', 'invite', 'revoke'))
    require(b.ROOT.resolve() == b.ROOT)
    b.private(b.ROOT, True)
    for suffix in ('-journal', '-wal', '-shm'):
        side = b.ROOT/('pace.db'+suffix)
        if os.path.lexists(side):
            b.private(side)
    with closing(b.database()) as c, c:
        c.execute('pragma trusted_schema=off')
        c.execute('begin' if args.action == 'devices' else 'begin immediate')
        import pace_switch
        require(not pace_switch.pending())
        require(not c.execute("select 1 from sqlite_master where type in ('trigger','view')").fetchone())
        data = registry(c)
        devices = data['devices']
        now = int(time.time())
        if args.action == 'devices':
            def status(d):
                if d['binding']:
                    return 'active'
                if d['auth']:
                    return 'paired'
                return 'pending' if 0 <= now-d['issued'] < TTL else 'expired'
            return [dict(id=i, status=status(d), issued=d['issued']) for i,d in devices.items()]
        if args.action == 'invite':
            require(not c.execute("select 1 from pace_meta where k='loading'").fetchone())
            identifier = secrets.token_hex(16)
            require(len(devices) < LIMIT and identifier not in devices)
            token = secrets.token_urlsafe(32)
            devices[identifier] = dict(issued=now, digest=hashlib.sha256(token.encode()).hexdigest(),
                                       auth=None, binding=None)
            save(c, data)
            path = invitation(b, host, identifier, token)
            return dict(id=identifier, file=str(path), expires=now+TTL)
        require(ID.fullmatch(args.id) and args.id in devices)
        del devices[args.id]
        save(c, data)
    # Revocation must commit even if a file cannot be removed.
    path = b.ROOT/f'device-{args.id}.json'
    try:
        b.private(path)
        path.unlink()
    except FileNotFoundError:
        pass
    except OSError:
        return dict(revoked=args.id, cleanup_required=True)
    return dict(revoked=args.id)


if __name__ == '__main__':
    # Only for the offline-built Pace adapter. Public installs use manager.py.
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    commands(parser.add_subparsers(dest='action', required=True))
    args = parser.parse_args()
    try:
        require(os.geteuid() != 0 and sys.flags.isolated)
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        import bridge, pace_switch
        require(not pace_switch.pending())
        require(bridge.ROOT == Path.home()/'.local/state/hermes-pace' and bridge.verify.__module__ == 'devices')
        print(json.dumps(manage(bridge, args)))
    except Exception:
        sys.exit('Operação indisponível. Confira a versão, o estado, o ID e o limite de aparelhos.')
