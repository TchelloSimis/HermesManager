# Integração e publicação

Em pull requests e pushes na `main`, [CI / Release](../.github/workflows/delivery.yml) confere o manifesto de arquivos, testa a ponte, o cliente Kotlin, a interface (Robolectric) e as consultas SQLite, executa o lint e compila o APK sem pesos. O artefato `verified-build` não é uma versão instalável. O job de CI não recebe permissão de escrita. O job de publicação exige execução manual na `main` do repositório original, depois do mesmo conjunto de testes.

## Desenvolvimento

Use o ambiente de [build](BUILD.md) e Python 3.11 com os requisitos de `bridge/requirements.txt`. Depois de revisar e adicionar as alterações ao índice do Git, execute:

```bash
python3 -IB tools/bundle.py --refresh
git add SHA256SUMS
bash android/build.sh fetch
bash tools/check.sh
bash android/build.sh build
```

`tools/bundle.py` só inclui arquivos do índice, sem o histórico Git. `SHA256SUMS` na raiz do projeto descreve os arquivos internos do kit. `SHA256SUMS` anexado à publicação descreve o APK e o ZIP para baixar. Nunca envie arquivos de vínculo, bancos, conversas, tokens ou material de assinatura ao repositório.

## Lançamento pelo mantenedor

1. Atualize `versionName` (três números), incremente `versionCode`, atualize as notas e o manifesto. Confira o resultado da CI na revisão exata da `main`.
2. Gere a variante Mini correspondente com o JDK e o SDK da CI. Alinhe e assine **localmente** com a chave do projeto, fora do repositório. Valide a atualização, a assinatura, os avisos de terceiros e os hashes antes de enviar. O workflow não usa uma cópia da chave e não pode assinar outro APK.
3. Crie uma tag leve `vX.Y.Z` no commit testado. Crie um rascunho de release estável com essa tag e o SHA completo em `target_commitish`. Inclua na descrição, em linha própria, `Bridge: 1.3.0` (a versão exata de `BRIDGE_VERSION`, sem marcação). O verificador recusa um marcador ausente ou divergente. Anexe somente `HermesManager-X.Y.Z.apk` assinado. Não faça a publicação manual antes da verificação.
4. Execute **Actions → CI / Release → Run workflow** na `main`, informando o ID numérico do rascunho e o SHA-256 aprovado do APK. O job de entrega compara a assinatura, a versão, a tag e os componentes descompactados com o build da CI, exigindo o hash fixado para o modelo. Ele anexa o kit e os hashes, confere os arquivos por leitura da API e promove o rascunho para **Latest**.
5. Confira a release pública, os downloads e a consulta de versões. Em caso de falha, verifique o estado real antes de repetir a operação. O fluxo não sobrescreve arquivos divergentes nem altera tags existentes. Corrija uma versão publicada com um novo lançamento e um `versionCode` maior, não reutilizando a tag.

O CI não mede a precisão das previsões em contas reais nem substitui um teste físico no Android. A publicação não instala a ponte, modifica o Hermes ou ativa serviços no computador de quem baixa.
