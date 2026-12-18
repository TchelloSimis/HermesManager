"""Build Android sem Gradle, assinatura ou acesso implícito à rede."""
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
MINI = '452ad96b913e2b78e32c8f26c511cdd58d57bae9d7e06f68204d7bb619008fc7'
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


def check_zip(path, mini, full=False):
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        required = {'AndroidManifest.xml', 'resources.arsc', 'res/raw/material_license.txt',
                    'assets/LICENSE', 'assets/ThirdPartyNotices.txt', 'assets/THIRD_PARTY.md'}
        if full:
            required.update(['classes.dex', *LIBS])
        if len(names) != len(set(names)) or not required.issubset(names) or z.testzip():
            raise SystemExit('Conteúdo inválido ou incompleto.')
        model = 'assets/mini.onnx'
        if (model in names) != bool(mini):
            raise SystemExit('Variante Mini incorreta.')
        if mini:
            with z.open(model) as stream:
                if z.getinfo(model).compress_type != zipfile.ZIP_STORED or digest(stream) != MINI:
                    raise SystemExit('Mini alterado ou comprimido.')


def add(z, name, data):
    entry = zipfile.ZipInfo(name)  # data fixa, sem compressão
    entry.external_attr = 0o100644 << 16
    z.writestr(entry, data)


def build(cache, mini, check, work):
    sdk = Path(os.environ['ANDROID_HOME'])
    tools = sdk / 'build-tools/36.0.0'
    platform = sdk / 'platforms/android-36/android.jar'
    jdk = Path(os.environ['JAVA_HOME']) / 'bin'
    os.environ['PATH'] = str(jdk) + os.pathsep + os.environ['PATH']
    assets, classes, dex = (work / n for n in ('assets', 'classes', 'dex'))
    for d in (assets, classes, dex):
        d.mkdir()
    for name, (_, expected) in FILES.items():
        src = cache / name
        if not src.is_file():
            raise SystemExit(f'Falta {src}. Execute bash android/build.sh fetch.')
        dest = (work if name == 'ort.aar' else assets) / name
        shutil.copyfile(src, dest)
        verify(dest, expected)
    shutil.copyfile('../THIRD_PARTY.md', assets / 'THIRD_PARTY.md')
    verify(Path('res/raw/material_license.txt'), APACHE)
    if mini:
        shutil.copyfile(mini, assets / 'mini.onnx')
        verify(assets / 'mini.onnx', MINI)
    ortjar = work / 'classes.jar'
    with zipfile.ZipFile(work / 'ort.aar') as aar:
        ortjar.write_bytes(aar.read('classes.jar'))
        for lib in LIBS:
            aar.getinfo('jni/' + lib[4:])
    base = work / 'resources.zip'
    run(tools / 'aapt2', 'compile', '--dir', 'res', '-o', work / 'res.zip')
    run(tools / 'aapt2', 'link', '-0', 'onnx', '-I', platform, '--manifest',
        'AndroidManifest.xml', '-A', assets, '--java', work, '-o', base, work / 'res.zip')
    check_zip(base, mini)
    run(jdk / 'javac', '--release', '11', '-proc:none', '-encoding', 'UTF-8',
        '-cp', f'{platform}{os.pathsep}{ortjar}', '-d', classes,
        work / 'br/com/tchello/pace/R.java', *sorted(Path('src').rglob('*.java')))
    if check:
        print('OK: dependências, recursos e javac; sem D8 ou APK final.')
        return
    mainjar = work / 'main.jar'
    with zipfile.ZipFile(mainjar, 'w') as jar:
        for path in sorted(classes.rglob('*.class')):
            add(jar, path.relative_to(classes).as_posix(), path.read_bytes())
    run(tools / 'd8', '--release', '--min-api', '30', '--lib', platform,
        '--output', dex, mainjar, ortjar)
    with zipfile.ZipFile(base, 'a') as z, zipfile.ZipFile(work / 'ort.aar') as aar:
        for path in sorted(dex.glob('classes*.dex')):
            add(z, path.name, path.read_bytes())
        for lib in LIBS:
            add(z, lib, aar.read('jni/' + lib[4:]))
    aligned = work / 'unsigned.apk'
    run(tools / 'zipalign', '-P', '16', '4', base, aligned)
    run(tools / 'zipalign', '-c', '-P', '16', '4', aligned)
    check_zip(aligned, mini, True)
    out = Path('out') / ('mini-unsigned.apk' if mini else 'history-unsigned.apk')
    out.parent.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        stage = Path(tmp) / out.name
        shutil.copyfile(aligned, stage)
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
    with tempfile.TemporaryDirectory(prefix='pace-') as tmp:
        build(cache, args.mini, args.command == 'check', Path(tmp))


if __name__ == '__main__':
    try:
        main()
    except (OSError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        raise SystemExit(str(error))
