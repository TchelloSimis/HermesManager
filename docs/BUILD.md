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

Se já tiver a conversão de referência de procedência autorizada, prepare uma cópia **fora do repositório**. O original contém caminhos de desenvolvimento em metadados de depuração; não o distribua nem o inclua em APKs. Defina `MINI_ORIGINAL` e `MINI_LIMPO` com caminhos absolutos distintos; o destino deve ser novo. Se recebeu a cópia já limpa por um canal confiável, defina apenas `MINI_LIMPO` e pule a primeira linha.

```bash
"${PYTHON:-python3}" -IB android/prepare_mini.py "$MINI_ORIGINAL" "$MINI_LIMPO"
bash android/build.sh check --mini "$MINI_LIMPO"
bash android/build.sh build --mini "$MINI_LIMPO"
```

O preparador só aceita o hash original conhecido e substitui por espaços os valores de `pkg.torch.onnx.stack_trace`, preservando os comprimentos. O build aceita exclusivamente o SHA-256 da cópia limpa, revalida `assets/mini.onnx` **sem compressão** para mapeamento direto e produz `android/out/mini-unsigned.apk`. Um erro explícito de `--mini` nunca muda a variante silenciosamente. Não há download automático de modelos nem garantia de reprodução da conversão a partir do checkpoint público.

## Conferência e assinatura

```bash
apk=android/out/history-unsigned.apk  # ou android/out/mini-unsigned.apk
bt="$ANDROID_HOME/build-tools/36.0.0"
"$bt/aapt2" dump badging "$apk"
"$bt/zipalign" -c -P 16 4 "$apk"
```

Confira `br.com.tchello.pace`, versão conforme o manifesto, SDK mínimo 30, alvo 36 e as duas ABIs. Para comparar compilações, use o mesmo conjunto de fontes, variante, revisão do SDK, JDK e Python, e compare os hashes impressos. Os insumos são verificáveis; não se garante identidade byte a byte entre ambientes.

O resultado **não está assinado** e não é instalável diretamente. Se precisar de uma instalação própria, siga a [documentação do apksigner](https://developer.android.com/tools/apksigner) com uma chave sua fora do repositório, após o alinhamento. Verifique a assinatura com `apksigner verify --verbose --print-certs`. Uma assinatura diferente não atualiza uma instalação existente com o mesmo identificador. Para testar, prefira um dispositivo de teste separado; desinstalar pode apagar dados e vínculos.