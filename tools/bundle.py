"""Build the agent-ready archive from the exact staged tree, never from HOME."""
import argparse
from hashlib import sha256
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = '{http://schemas.android.com/apk/res/android}'


def version():
    manifest = ET.parse(ROOT / 'android/AndroidManifest.xml').getroot()
    name = manifest.attrib[ANDROID + 'versionName']
    if not re.fullmatch(r'(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2}', name, re.ASCII):
        raise ValueError('Expected a stable version')
    return name, manifest.attrib[ANDROID + 'versionCode']


def inventory():
    fields = subprocess.check_output(['git', 'ls-files', '--stage', '-z'], cwd=ROOT).split(b'\0')
    data = {}
    for row in fields[:-1]:
        header, raw = row.split(b'\t', 1)
        mode, oid, stage = header.decode().split()
        path = raw.decode()
        if path == 'SHA256SUMS':
            continue
        if (stage != '0' or mode not in ('100644', '100755') or path in data
                or not re.fullmatch(r'[A-Za-z0-9_./-]+', path) or '..' in Path(path).parts
                or path.startswith('/') or (ROOT / path).is_symlink()):
            raise ValueError('Invalid source path')
        if path not in {'LICENSE', 'NOTICE', 'AGENTS.md', 'README.md', 'SECURITY.md',
                        'THIRD_PARTY.md', '.gitignore', '.github/workflows/delivery.yml',
                        'android/.gitignore', 'docs/telas.png', 'bridge/requirements.txt', 'pace/pace_observer/plugin.yaml',
                        'android/res/raw/material_license.txt', 'android/build.gradle.kts',
                        'android/settings.gradle.kts', 'android/gradle.properties', 'android/gradlew',
                        'android/gradlew.bat', 'android/gradle/wrapper/gradle-wrapper.properties',
                        'android/gradle/wrapper/gradle-wrapper.jar'} and not re.fullmatch(
                r'(?:android|bridge|pace|docs|skills|tests|tools)/[a-zA-Z0-9_/-]+\.(?:py|sh|md|java|kt|xml)', path):
            raise ValueError('Unexpected release input: ' + path)
        body = subprocess.check_output(['git', 'cat-file', 'blob', oid], cwd=ROOT)
        if body != (ROOT / path).read_bytes() or len(body) > 2_000_000:
            raise ValueError('Dirty or oversized source: ' + path)
        if path == 'android/gradle/wrapper/gradle-wrapper.jar':
            if sha256(body).hexdigest() != '498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17':
                raise ValueError('Unverified Gradle wrapper')
        elif not path.endswith('.png'):
            text = body.decode('utf-8')
            if re.search(r'-----BEGIN (?:[A-Z ]+ )?PRIVATE KEY-----|gh[pousr]_[a-zA-Z0-9]{30,}|github_pat_[a-zA-Z0-9_]{30,}|/home/[a-zA-Z0-9_-]+/|\.ts\.net\b', text):
                raise ValueError('Review potential secret or local path: ' + path)
        data[path] = (mode, body)
    return data


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--refresh', action='store_true', help='Update SHA256SUMS after staging changes')
    args = parser.parse_args()
    data = inventory()
    if not {'bridge/agent_setup.py', 'skills/hermes-manager/SKILL.md', 'AGENTS.md', 'LICENSE'} <= data.keys():
        raise ValueError('Missing installation files')
    manifest = ''.join(f'{sha256(data[k][1]).hexdigest()}  {k}\n' for k in sorted(data)).encode()
    if args.refresh:
        (ROOT / 'SHA256SUMS').write_bytes(manifest)
        return
    if manifest != (ROOT / 'SHA256SUMS').read_bytes() or manifest != subprocess.check_output(
            ['git', 'show', ':SHA256SUMS'], cwd=ROOT):
        raise ValueError('Stage sources, refresh the manifest and stage SHA256SUMS')
    data['SHA256SUMS'] = ('100644', manifest)
    root = 'HermesManager-' + version()[0]
    dest = ROOT / 'dist' / (root + '-sources.zip')
    dest.parent.mkdir(exist_ok=True)
    with zipfile.ZipFile(dest, 'w') as archive:
        for k, (mode, body) in sorted(data.items()):
            info = zipfile.ZipInfo(root + '/' + k)
            info.create_system = 3
            info.external_attr = int(mode, 8) << 16
            archive.writestr(info, body, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    with zipfile.ZipFile(dest) as z:
        if z.testzip() or len(z.infolist()) != len(data) or any(
                z.read(root + '/' + k) != v[1] for k, v in data.items()):
            raise ValueError('Archive verification failed')
    print(dest.name, len(data), 'files', sha256(dest.read_bytes()).hexdigest())


if __name__ == '__main__':
    main()