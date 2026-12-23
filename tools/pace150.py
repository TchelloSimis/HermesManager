"""Offline adapter for an operator-verified, already paired Pace 1.5.0 kit.

Build into an empty *new* directory. Never import the input, touch the state,
change a service or publish the resulting private kit. The public collector
and the older Pace collector are intentionally NOT interchangeable.
"""
import argparse
import ast
import hashlib
import os
from pathlib import Path
import re
import stat
import sys


FILES = {'Atualizar.sh', 'GUIA.md', 'Iniciar.sh', 'README.md', 'bridge.py',
         'gateway_activity.py', 'entrega/ponte.py', 'pace_observer/__init__.py',
         'signals_pace.py', 'telemetry.py', 'estimates.py', 'calibration.py',
         'groupfit.py', 'pooled.py', 'pace_observer/plugin.yaml', 'VERSION'}


def check(ok):
    if not ok:
        raise ValueError('Unexpected source or destination')


def replace(text, before, after):
    check(text.count(before) == 1)
    return text.replace(before, after)


def adapt_bridge(text):
    # Replace the existing verifier and grant as a unit, keeping sync's own
    # transaction, the original projections and the original service controls.
    functions = [n for n in ast.parse(text).body if isinstance(n, ast.FunctionDef)]
    first, = [n for n in functions if n.name == 'verify']
    last, = [n for n in functions if n.name == 'authorize']
    check(functions.index(first)+1 == functions.index(last))
    lines = text.splitlines(keepends=True)
    lines[first.lineno-1:last.end_lineno] = ['from devices import authorize, controls, redeem, verify\n']
    text = ''.join(lines)
    text = replace(text, 'import telemetry\n', 'import telemetry\nimport pace_switch\n')
    for old, new in [
        ("BRIDGE_VERSION='1.5.0'", "BRIDGE_VERSION='1.5.1'"),
        ('elif owners!=[(key,)]:raise PermissionError', 'elif owners!=[(key,)]:redeem(c,req)'),
        ('        admin=verify(c,req)\n        valid_job=',
         "        if op=='authorize-read':\n            c.execute('begin immediate')\n"
         '            return authorize(c,req)\n        admin=verify(c,req)\n        valid_job='),
        ("if op=='authorize-read' or (op=='status' and valid_job and admin):",
         "if op=='status' and valid_job and admin:"),
        ("            if op=='authorize-read':return authorize(c,req)\n", ''),
        ('enabled=ENABLE,bridge_version=',
         'enabled=ENABLE and not pace_switch.pending() and controls(c,key),bridge_version='),
        ("    if op=='sync':\n        page=sync(req)",
         "    if pace_switch.pending() and op not in ('sync','status'):\n"
         "        raise PermissionError\n    if op=='sync':\n        page=sync(req)"),
        ("        if op=='pair':\n            c.execute('begin immediate')",
         "        if op=='pair':\n            c.execute('begin immediate')\n"
         "            if pace_switch.pending():raise PermissionError"),
        ("            return authorize(c,req)\n        admin=verify(c,req)",
         "            if pace_switch.pending():raise PermissionError\n"
         "            return authorize(c,req)\n        admin=verify(c,req)"),
        ('            return telemetry.summary(c)',
         '            pace_switch.receipt(c,stamp,telemetry)\n            return telemetry.summary(c)'),
    ]:
        text = replace(text, old, new)
    return text


def adapt_installer(text, digest):
    # Keep the existing manifest, service ownership, backup and recovery gates.
    # Its previous-release verifier must recognize the actual 1.5.0 unit.
    prior, = re.findall(r"^PREVIOUS = '[a-f0-9]{64}'$", text, re.M)
    text = replace(text, prior, f"PREVIOUS = '{digest}'")
    check(text.count('1.5.0') == 4)
    text = text.replace('1.5.0', '1.5.1')
    text = replace(text, 'import bridge, gateway_activity,', 'import bridge, devices, gateway_activity,')
    text = replace(text, 'for module in (bridge, gateway_activity,', 'for module in (bridge, devices, gateway_activity,')
    text = replace(text, "return '1.4.0' if digest == PREVIOUS", "return '1.5.0' if digest == PREVIOUS")
    text = replace(text, "FILES = ('Atualizar.sh',", "FILES = ('devices.py', 'pace_switch.py', 'Atualizar.sh',")
    text = replace(text, "fields += ',TimeoutStopFailureMode", "fields += ',InvocationID,Job,SubState,TimeoutStopFailureMode")
    text = replace(text, '    import bridge, devices,',
                   '    global Cutover, pace_switch\n    import pace_switch\n'
                   '    Cutover = pace_switch.Cutover\n    import bridge, devices,')
    text = replace(text, 'for module in (bridge, devices,', 'for module in (pace_switch, bridge, devices,')
    text = replace(text, ' for k in names}\n', ' for k in names}, pace_switch.evidence(db, names)\n')
    # Remove the old unlink/recreate path entirely. Keep the authenticated
    # service entry, collection loop, manifest and backup rehearsal.
    removals = {'idle','deactivate','activate','replace_managed','reserve','prepare','recover_previous'}
    nodes = [n for n in ast.parse(text).body if isinstance(n, ast.FunctionDef) and n.name in removals]
    check({n.name for n in nodes} == removals and len(nodes) == len(removals))
    lines = text.splitlines(keepends=True)
    for node in reversed(nodes):
        start = min([node.lineno]+[d.lineno for d in node.decorator_list])
        del lines[start-1:node.end_lineno+2]
    text = ''.join(lines)
    start = text.index('    phone, counts = inspect(db, True)')
    end = text.index('def backup(', start)
    text = text[:start]+"    require(inspect(db, True) == before, 'Conteúdo divergente.')\n\n\n"+text[end:]
    start = text.index("    require(args in (['instalar']")
    end = text.index("if __name__ == '__main__':", start)
    return text[:start]+('    b = modules()\n'
                         '    Cutover(sys.modules[__name__], b, digest).run(args, data)\n\n\n')+text[end:]


def read(path):
    s = path.lstat()
    check(path.resolve() == path and stat.S_ISREG(s.st_mode) and s.st_nlink == 1
          and s.st_uid == os.geteuid() and not s.st_mode & 0o022 and 0 < s.st_size < 1024**2)
    return path.read_bytes()


def manifest(data):
    return ''.join(hashlib.sha256(data[k]).hexdigest()+'  '+k+'\n' for k in sorted(data)).encode()


def build(source, digest, dest):
    check(source.resolve() == source and dest.resolve() == dest and not dest.is_relative_to(source))
    check(not os.path.lexists(dest) and dest.parent.is_dir())
    check(not dest.is_relative_to(Path(__file__).resolve().parents[1]))
    check(dest.parent.stat().st_uid == os.geteuid() and not dest.parent.stat().st_mode & 0o022)
    checks = read(source/'SHA256SUMS')
    check(hashlib.sha256(checks).hexdigest() == digest)
    check({p.relative_to(source).as_posix() for p in source.rglob('*')} ==
          FILES | {'SHA256SUMS', 'entrega', 'pace_observer'})
    data = {name:read(source/name) for name in FILES}
    check(data['VERSION'] == b'1.5.0\n' and manifest(data) == checks)
    data['bridge.py'] = adapt_bridge(data['bridge.py'].decode()).encode()
    data['entrega/ponte.py'] = adapt_installer(data['entrega/ponte.py'].decode(), digest).encode()
    data['devices.py'] = read(Path(__file__).resolve().parents[1]/'bridge/devices.py')
    data['pace_switch.py'] = read(Path(__file__).resolve().with_name('pace_switch.py'))
    data['devices.py'] = replace(data['devices.py'].decode(), '        import bridge\n',
        '        import bridge, pace_switch\n        require(not pace_switch.pending())\n').encode()
    data['devices.py'] = replace(data['devices.py'].decode(),
        "        require(not c.execute(\"select 1 from sqlite_master",
        "        import pace_switch\n        require(not pace_switch.pending())\n"
        "        require(not c.execute(\"select 1 from sqlite_master").encode()
    data['VERSION'] = b'1.5.1\n'
    data['Atualizar.sh'] = data['Atualizar.sh'].replace(b'1.5.0', b'1.5.1')
    shell = data['Atualizar.sh'].decode()
    for old, new in [('instalar|manual|executar)', 'instalar|recuperar|reverter|executar)'),
                     ('desativar|conferir)', 'conferir)'),
                     ('conferir | manual | desativar', 'conferir | recuperar | reverter')]:
        shell = replace(shell, old, new)
    data['Atualizar.sh'] = shell.encode()
    data['SHA256SUMS'] = manifest(data)
    for name in ('bridge.py', 'devices.py', 'pace_switch.py', 'entrega/ponte.py'):
        compile(data[name], name, 'exec')
    dest.mkdir(mode=0o700)
    for name, raw in data.items():
        path = dest/name
        path.parent.mkdir(mode=0o700, exist_ok=True)
        with path.open('xb') as file:
            file.write(raw)
        check(read(path) == raw)


if __name__ == '__main__':
    os.umask(0o077)
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('source', type=Path)
    p.add_argument('sha256', help='Trusted SHA-256 of original SHA256SUMS')
    p.add_argument('dest', type=Path)
    args = p.parse_args()
    try:
        check(os.geteuid() != 0)
        build(args.source, args.sha256, args.dest)
    except Exception:
        sys.exit('Pacote incompatível ou destino inseguro. Não use uma saída parcial.')
    print('Candidato local gerado. Confira o manifesto. Nenhum serviço alterado.')
