# Reproduzir e testar a variante Pace

Esta é a edição pública para revisão da variante Pace, não um instalador alternativo para substituir a ponte padrão. Não inclui estado da conta, arquivos de vínculo, leituras individuais ou histórico de uma instalação. O módulo de transição exige a distribuição anterior exata e recusa outras versões. Não altere os hashes para contornar essa verificação.

Em Linux com Python 3.11+ e `cryptography`, a partir de `pace/`, use uma pasta nova fora do checkout. Estes comandos não iniciam o serviço nem fazem pareamento:

```bash
umask 077
D=$(mktemp -d)
python3 -IB preparar.py "$D/kit"
(cd "$D/kit" && sha256sum -c SHA256SUMS && bash Atualizar.sh conferir)
HOME="$D" TMPDIR="$D" python3 -B -m unittest discover -s .
```

SHA-256 do manifesto dessa edição: `d8d1e52da2e74b0da940d907ae97c6c319f35da6320070291da67fb528ce8a36`. Os testes usam dados sintéticos e TLS local. A versão reportada descreve a funcionalidade, não a identidade binária de uma implantação. Para instalar o Manager, siga [o guia da ponte padrão](../docs/SETUP.md).
