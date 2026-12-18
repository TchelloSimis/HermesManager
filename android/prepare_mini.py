"""Remova rastros do exportador apenas da conversão conhecida, sem alterar tensores."""
import hashlib
from pathlib import Path
import re
import sys

ORIGINAL = '3dcb7ff682f8abb050622c570be95f9c23f4d62aeb91c2b4a6ae64e564ba1674'


def clean(source):
    data = bytearray(source.read_bytes())
    if hashlib.sha256(data).hexdigest() != ORIGINAL:
        raise SystemExit('Conversão Mini desconhecida; não será processada.')
    # StringStringEntryProto: campo 1 (chave), campo 2 (valor UTF-8).
    # Só nesta exportação fixa. Preservar os comprimentos e offsets protobuf.
    key = b'\x0a\x1apkg.torch.onnx.stack_trace\x12'
    count = 0
    for match in re.finditer(re.escape(key), data):
        pos = match.end()
        size = 0
        for shift in range(0, 35, 7):
            value = data[pos]
            pos += 1
            size |= (value & 127) << shift
            if value < 128:
                break
        if not data[pos:pos+size].decode().startswith('File "'):
            raise SystemExit('Metadado inesperado.')
        data[pos:pos+size] = b' ' * size
        count += 1
    if count != 3011 or b'/home/' in data:
        raise SystemExit('Não foi possível limpar os rastros da exportação.')
    return data


if __name__ == '__main__':
    if len(sys.argv) != 3:
        raise SystemExit('Uso: prepare_mini.py ORIGINAL DESTINO_NOVO')
    result = clean(Path(sys.argv[1]))
    with Path(sys.argv[2]).open('xb') as output:
        output.write(result)
    print(hashlib.sha256(result).hexdigest())
