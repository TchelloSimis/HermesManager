"""Reproduz somente os fontes distribuíveis. Não instala nem lê o estado."""
import hashlib
import os
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent / 'entrega'))
import ponte

PIN = 'ab81c06c5eeed3f9cbc11fb439e2e1d435f8f4984e0c051252a85e4d9549c06a'


def main():
    if len(sys.argv) != 2:
        raise SystemExit('Uso: python3 -IB preparar.py PASTA_NOVA')
    os.umask(0o077)
    dest = Path(sys.argv[1]).absolute()
    data = ponte.payload(ponte.HERE)
    if hashlib.sha256(data[ponte.CHECKS]).hexdigest() != PIN:
        raise SystemExit('Fontes divergentes do manifesto aprovado.')
    dest.mkdir(mode=0o700)
    for name, body in data.items():
        target = dest / name
        target.parent.mkdir(exist_ok=True, mode=0o700)
        ponte.write_new(target, body)
    if ponte.verify(dest)[1] != PIN:
        raise SystemExit('Falha na conferência da saída.')
    print(ponte.VERSION, PIN)


if __name__ == '__main__':
    main()
