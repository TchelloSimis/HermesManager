# Compilar o Android

O cliente usa Kotlin 2.0.21, Views, Material Components, AndroidX, coroutines e Gradle Kotlin DSL. Abra `android/` no Android Studio ou use os comandos a seguir na raiz do repositório. Os testes incluem Java para comparar o comportamento com a primeira versão. Python prepara dependências, testa o SQLite e executa a ponte no computador. Não é embarcado no aplicativo.

## Ambiente

Use JDK 17, Android SDK 36 com Build Tools 34.0.0 (AGP) e 36.0.0 (verificação), Python 3.11+, Linux, Bash e curl. Exporte `JAVA_HOME` e `ANDROID_HOME` com caminhos absolutos. O wrapper fixa Gradle 8.9 e o hash da distribuição. O plugin Android 8.7.3 é anterior à validação oficial com API 36; confira a compilação e os testes ao trocar de SDK.

```bash
bash android/build.sh fetch
bash android/build.sh check
bash android/build.sh build
```

`fetch` baixa o AAR do ONNX Runtime e seus avisos de licença. A etapa verifica os hashes e não substitui arquivos divergentes. O diretório padrão é `$HOME/.cache/pace-android/1.32.0`; `PACE_DEPS` permite definir uma pasta privada externa. Use os três arquivos `ort.aar`, `LICENSE` e `ThirdPartyNotices.txt`. O AAR é necessário mesmo se você preferir compilar sem os pesos do modelo.

O primeiro build requer rede para o wrapper, plugins, bibliotecas e testes Robolectric. Com os caches completos, `PACE_OFFLINE=1` passa `--offline` para o Gradle. Para os testes offline, indique `MANAGER_ROBO_SDK` com o diretório local da imagem instrumentada correspondente ao SDK 35 de teste. `check` executa os testes e o lint de release. O build sem pesos usa a previsão por histórico e gera `android/out/history-unsigned.apk`.

Após `fetch`, a compilação também pode ser feita diretamente:

```bash
cd android
./gradlew testDebugUnitTest lintRelease assembleRelease
```

As saídas do Gradle ficam em `android/build/outputs/`. O conjunto completo de verificações do repositório, incluindo a ponte, está em [DELIVERY.md](DELIVERY.md).

## Mini opcional

Uma cópia já limpa pode ser extraída de `assets/mini.onnx` do APK oficial depois de conferir a assinatura e os hashes da release. O modelo oficial em `safetensors` não pode ser renomeado para ONNX. Outra exportação pode mudar os resultados e a identificação da previsão. Sem a conversão exata, use a variante padrão.

Para empacotar a cópia verificada da versão atual, defina `MINI_LIMPO` com o caminho absoluto do arquivo extraído. Use `check` sem o modelo para os testes Robolectric e monte o APK Mini separadamente. O build recusa outro hash e exige que o modelo fique sem compressão para mapeamento direto. O resultado é `android/out/mini-unsigned.apk`.

```bash
bash android/build.sh check
bash android/build.sh build --mini "$MINI_LIMPO"
```

### Conversão horária (1.7.0)

Use o `assets/mini.onnx` do APK assinado 1.6.0 como entrada de referência, SHA-256 `c6490685655d25874c7e69b9a4a09cf228e23d615bf4661e78ce355c63ff2927`. O exportador abaixo gera o formato de referência, não o ativo final. A conversão só aceita os bytes fixados. Ambiente de conversão: Python 3.12, onnx 1.24.0, numpy 2.5.5. Verificação em CPU: onnxruntime 1.32.0.

```bash
python3 -B tools/hourly.py original.onnx hourly.onnx
python3 -B tools/hourly_check.py original.onnx hourly.onnx
```

O primeiro comando exige uma saída inexistente. Confira o hash em `THIRD_PARTY.md`. O segundo compara cada prazo com a máscara de duração variável do arquivo original em seis séries sintéticas. A equivalência numérica não mede acurácia nem desempenho no telefone.

### Exportação local para verificação

O [exportador](../tools/export_mini.py) parte de `config.json` e `model.safetensors` da [revisão fixada](../THIRD_PARTY.md), em diretório separado, sem outros arquivos. Não baixe pesos de terceiros nem use arquivos de vínculo. No ambiente de referência foram usados Python 3.11, PyTorch 2.16.0+cpu, `chronos-forecasting==3.0.0`, `transformers==5.27.1`, `onnx==1.23.2`, `onnxscript==0.7.2`, `onnxruntime==1.32.0` e `numpy==2.4.6`. Com essas bibliotecas já instaladas, indique dois caminhos absolutos fora do repositório:

```bash
HF_HUB_OFFLINE=1 python3 -IB tools/export_mini.py "$PESOS" "$DESTINO_NOVO"
```

O script confere os dois insumos, exporta o modelo em CPU, remove metadados e compara as saídas do ONNX com o modelo PyTorch nas mesmas máscaras, incluindo lacunas. A paridade mede a conversão, não o erro da previsão. Uma nova exportação pode diferir entre ambientes. Não troque o hash para contornar uma divergência. Não use o conversor de limpeza de versões anteriores com o modelo novo.

## Conferência e assinatura

```bash
apk=android/out/history-unsigned.apk  # ou android/out/mini-unsigned.apk
bt="$ANDROID_HOME/build-tools/36.0.0"
"$bt/aapt2" dump badging "$apk"
"$bt/zipalign" -c -P 16 4 "$apk"
```

Confira `br.com.tchello.pace`, versão conforme o manifesto, SDK mínimo 30, alvo 36 e as duas ABIs. Para comparar compilações, use o mesmo conjunto de fontes, variante, revisão do SDK, JDK e Python, e compare os hashes impressos. Os insumos são verificáveis; não se garante identidade byte a byte entre ambientes.

O resultado **não está assinado** e não é instalável diretamente. Se precisar de uma instalação própria, siga a [documentação do apksigner](https://developer.android.com/tools/apksigner) com uma chave sua fora do repositório, após o alinhamento. Verifique a assinatura com `apksigner verify --verbose --print-certs`. Uma assinatura diferente não atualiza uma instalação existente com o mesmo identificador. Para testar, prefira um dispositivo de teste separado; desinstalar pode apagar dados e vínculos.