"""Download verified ONNX inputs and invoke the Kotlin/Android Gradle build."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

MAVEN = 'https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/'
ORT = 'https://raw.githubusercontent.com/microsoft/onnxruntime/v1.32.0/'
FILES = {
    'ort.aar': (MAVEN + 'onnxruntime-android-1.32.0.aar', '8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628'),
    'LICENSE': (ORT + 'LICENSE', '2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c'),
    'ThirdPartyNotices.txt': (ORT + 'ThirdPartyNotices.txt', 'd8696258afcf9df7827a5e01d6b6d55ee9b461b4e82020f5f48242deb9cc2270'),
}
MINI = '271f12a8b614293404b7a936ab56a9658c352966a0c13eac15f936cf68930cd7'
APACHE = '58d1e17ffe5109a7ae296caafcadfdbe6a7d176f0bc4ab01e12a689b0499d8bd'
LIBS = [f'lib/{abi}/lib{name}.so' for abi in ('arm64-v8a', 'x86_64')
        for name in ('onnxruntime', 'onnxruntime4j_jni')]


def run(*args):
    subprocess.run(args, check=True)


def digest(stream):
    return hashlib.file_digest(stream, 'sha256').hexdigest()


def verify(path, expected):
    if not path.is_file():
        raise SystemExit(f'Arquivo ausente: {path}. Consulte docs/BUILD.md.')
    with path.open('rb') as source:
        actual = digest(source)
    if actual != expected:
        raise SystemExit(f'SHA-256 divergente: {path} ({actual})')


def fetch(cache):
    cache.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=cache) as temp:
        for name, (url, expected) in FILES.items():
            dest = cache / name
            if not dest.exists():
                part = Path(temp) / name
                run('curl', '-qfsS', '--proto', '=https', '--max-time', '300',
                    '--max-filesize', '100000000', '-o', part, url)
                verify(part, expected)
                os.link(part, dest)
            verify(dest, expected)
            print(name, expected)


def build(cache, mini, check):
    for name, (_, expected) in FILES.items():
        verify(cache/name, expected)
    verify(Path('res/raw/material_license.txt'), APACHE)
    verify(Path('gradle/wrapper/gradle-wrapper.jar'), '498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17')
    os.environ['PACE_DEPS'] = str(cache)
    cmd = ['bash', 'gradlew', '--no-daemon', '--console=plain']
    if os.environ.get('PACE_OFFLINE') == '1':
        cmd.append('--offline')
    if mini:
        verify(mini, MINI)
        cmd.append('-Pmini=' + str(mini))
    if check:
        run(*cmd, 'testDebugUnitTest', 'lintRelease')
        return
    run(*cmd, 'assembleRelease')
    apk, = Path('build/outputs/apk/release').glob('*-unsigned.apk')
    run(Path(os.environ['ANDROID_HOME']) / 'build-tools/36.0.0/zipalign', '-c', '-P', '16', '4', apk)
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        if len(set(names)) != len(names) or z.testzip() or not {'classes.dex','AndroidManifest.xml','resources.arsc',*LIBS} <= set(names):
            raise ValueError('Invalid APK')
        for name in ('LICENSE', 'ThirdPartyNotices.txt'):
            with z.open('assets/' + name) as stream:
                if digest(stream) != FILES[name][1]:
                    raise ValueError('Incorrect license')
        if ('assets/mini.onnx' in names) != bool(mini):
            raise ValueError('Unexpected variant')
        if mini:
            with z.open('assets/mini.onnx') as stream:
                if digest(stream) != MINI or z.getinfo('assets/mini.onnx').compress_type != zipfile.ZIP_STORED:
                    raise ValueError('Incorrect model')
    out = Path('out') / ('mini-unsigned.apk' if mini else 'history-unsigned.apk')
    out.parent.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as temp:
        stage = Path(temp) / 'app.apk'
        shutil.copyfile(apk, stage)
        stage.replace(out)
    with out.open('rb') as stream:
        print(digest(stream), out.resolve())


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('command', choices=['fetch', 'check', 'build'])
    parser.add_argument('--mini', type=Path, help='caminho absoluto do Mini sem rastros')
    args = parser.parse_args()
    cache = Path(os.environ.get('PACE_DEPS', Path.home() / '.cache/pace-android/1.32.0'))
    if not cache.is_absolute() or (args.mini and not args.mini.is_absolute()):
        parser.error('Use caminhos absolutos para PACE_DEPS e --mini.')
    if args.command == 'fetch':
        if args.mini:
            parser.error('fetch não obtém modelos.')
        return fetch(cache)
    for key in ('JAVA_HOME', 'ANDROID_HOME'):
        if not Path(os.environ.get(key, '')).is_absolute():
            parser.error(f'Defina {key} com um caminho absoluto.')
    build(cache, args.mini, args.command == 'check')


if __name__ == '__main__':
    try:
        main()
    except (OSError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        raise SystemExit(str(error))