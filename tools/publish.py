"""Promotion only: no private signing material is used by this workflow."""
from hashlib import file_digest
import json
import os
from pathlib import Path
import re
import subprocess as sp
import zipfile
from bundle import version

REPO = 'TchelloSimis/HermesManager'
SIGNER = 'a6dddb981d8f9d6eb20cd775e69498ce6cab603ea7d43bac7b46c99eb635b0fe'
MINI = '452ad96b913e2b78e32c8f26c511cdd58d57bae9d7e06f68204d7bb619008fc7'


def check(ok, reason):
    if not ok:
        raise SystemExit(reason)


def api(path, *args):
    return json.loads(sp.check_output(['gh', 'api', f'repos/{REPO}/{path}', *args]))


def digest(path):
    with path.open('rb') as f:
        return file_digest(f, 'sha256').hexdigest()


def members(apk):
    result = {}
    with zipfile.ZipFile(apk) as z:
        for info in z.infolist():
            check(info.filename not in result and info.file_size <= 180000000, 'Invalid APK entry')
            with z.open(info) as f:
                result[info.filename] = file_digest(f, 'sha256').hexdigest()
    return result


def verify(apk, unsigned):
    tools = Path(os.environ['ANDROID_HOME']) / 'build-tools/36.0.0'
    sp.run([tools/'zipalign', '-c', '-P', '16', '4', apk], check=True)
    cert = sp.check_output([tools/'apksigner', 'verify', '--verbose', '--print-certs', apk], text=True)
    check(re.findall(r'certificate SHA-256 digest: (\w+)', cert) == [SIGNER]
          and 'Verified using v3 scheme (APK Signature Scheme v3): true' in cert, 'Wrong signature')
    name, code = version()
    badging = sp.check_output([tools/'aapt', 'dump', 'badging', apk], text=True)
    check(badging.startswith(f"package: name='br.com.tchello.pace' versionCode='{code}' versionName='{name}' "), 'Wrong app version')
    expected = members(unsigned)
    actual = members(apk)
    expected['assets/mini.onnx'] = MINI
    extra = actual.keys() - expected.keys()
    check(extra in (set(), {'META-INF/MANIFEST.MF','META-INF/PACE.SF','META-INF/PACE.RSA'}), 'Extra payload')
    for path, sha in expected.items():
        check(actual.get(path) == sha, f'Signed payload differs from CI: {path}')
    print('APK, version, signer, model and CI build match')


def check_bridge(body):
    # App releases and bridge releases do not have to advance together.
    root = Path(__file__).resolve().parents[1]
    versions = re.findall(r"^BRIDGE_VERSION='([0-9]+\.[0-9]+\.[0-9]+)'$",
                          (root/'bridge/bridge.py').read_text(), re.M)
    check(len(versions) == 1, 'Missing bridge version')
    expected = versions[0]
    check(re.fullmatch(r'(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}', expected)
          and tuple(map(int,expected.split('.'))) <= tuple(map(int,version()[0].split('.'))), 'Invalid bridge version')
    check(f'const val BUNDLED_BRIDGE = "{expected}"' in (root/'android/kotlin/Releases.kt').read_text(),
          'Android bridge baseline differs')
    check(isinstance(body,str) and [line for line in body.replace('\r\n','\n').split('\n')
          if line.startswith('Bridge:')] == ['Bridge: ' + expected], 'Release must declare Bridge: ' + expected)


def main():
    name, _ = version()
    tag = 'v' + name
    rid = os.environ['DRAFT_ID']
    expected = os.environ['APK_SHA256']
    sha = os.environ['GITHUB_SHA']
    check(re.fullmatch('[1-9][0-9]*', rid) and re.fullmatch('[0-9a-f]{64}', expected), 'Invalid inputs')
    check(os.environ['GITHUB_REPOSITORY'] == REPO and os.environ['GITHUB_REF'] == 'refs/heads/main', 'Unexpected source')
    folder = Path('dist')
    apk = folder / f'HermesManager-{name}.apk'
    kit = folder / f'HermesManager-{name}-sources.zip'
    sums = folder / 'SHA256SUMS'
    release = 'releases/' + rid

    def state(draft):
        check(api('git/ref/tags/' + tag)['object']['sha'] == sha, 'Expected lightweight tag on this commit')
        check(api('git/ref/heads/main')['object']['sha'] == sha, 'Branch moved')
        data = api(release)
        check_bridge(data.get('body'))
        check(data['draft'] is draft and not data['prerelease'] and data['tag_name'] == tag
              and data['target_commitish'] == sha, 'Not the expected release')
        assets = {a['name']: a for a in data['assets']}
        check(len(assets) == len(data['assets']) and set(assets) <= {apk.name, kit.name, sums.name}, 'Unexpected assets')
        check(assets[apk.name]['digest'] == 'sha256:' + expected, 'APK digest mismatch')
        return assets

    assets = state(True)
    with apk.open('xb') as f:
        sp.run(['gh', 'api', f"repos/{REPO}/releases/assets/{assets[apk.name]['id']}",
                '-H', 'Accept: application/octet-stream'], stdout=f, check=True)
    check(digest(apk) == expected, 'Wrong downloaded APK')
    verify(apk, Path('android/out/history-unsigned.apk'))
    sums.write_text(''.join(f'{digest(p)}  {p.name}\n' for p in (apk, kit)))
    desired = {p.name: 'sha256:' + digest(p) for p in (apk, kit, sums)}
    for p in (kit, sums):
        if p.name not in assets:
            sp.run(['gh', 'release', 'upload', tag, str(p), '--repo', REPO], check=True)
    for draft in (True, False):
        current = state(draft)
        check({k: a['digest'] for k, a in current.items() if a['state']=='uploaded'} == desired, 'Incomplete upload')
        if draft:
            api(release, '-X', 'PATCH', '-F', 'draft=false', '-F', 'prerelease=false', '-f', 'make_latest=true')
    check(api('releases/latest')['id'] == int(rid), 'Check latest release')
    print(f'https://github.com/{REPO}/releases/tag/{tag}')


if __name__ == '__main__':
    main()
