# Compilar o Android a partir dos fontes

A variante padrão **não precisa de pesos**. Usa o histórico pessoal quando há dados suficientes. Não precisa de ponte em execução, conta, Gradle, Android Studio nem chave para compilar. Os comandos abaixo partem da raiz, que contém `THIRD_PARTY.md` e `android/{build.sh,build.py,prepare_mini.py,AndroidManifest.xml,src/,res/}`.

## Ambiente e dependências

Use Linux x86-64, Bash, Python 3.11 ou posterior (biblioteca padrão), JDK 17 e o [Android SDK](https://developer.android.com/tools/sdkmanager) com `platforms;android-36` e `build-tools;36.0.0`. `JAVA_HOME` é a raiz do JDK, `ANDROID_HOME` a do SDK; defina caminhos absolutos. O alvo Java é 11. Se necessário, defina `PYTHON` para o executável Python 3.11+. Não use `sudo`.

```bash
# Após preparar o SDK e o JDK, confira as ferramentas:
"$JAVA_HOME/bin/javac" -version
"$ANDROID_HOME/build-tools/36.0.0/aapt2" version
# Única etapa de rede do script; requer curl e baixa cerca de 60 MB.
bash android/build.sh fetch
```

`fetch` consulta Maven Central e o repositório oficial do ONNX Runtime, valida os SHA-256 fixados em `android/build.py` e não substitui um arquivo divergente. Confira [origens, avisos e hashes](../THIRD_PARTY.md). Para um ambiente isolado, copie apenas `ort.aar`, `LICENSE` e `ThirdPartyNotices.txt` do cache preparado. O caminho padrão é `$HOME/.cache/pace-android/1.32.0`; para mudar, exporte `PACE_DEPS` com o caminho absoluto de uma pasta exclusiva fora do repositório antes dos comandos. Mantenha o cache sob seu controle. Não desative a verificação para contornar erros de rede ou de integridade.

## Verificar e compilar sem rede

```bash
bash android/build.sh check
bash android/build.sh build
```

`check` verifica as dependências e os recursos, faz o link com AAPT2 e compila os fontes com `javac`. Não roda D8 nem gera APK final. `build` também gera DEX, inclui as bibliotecas ONNX Runtime para `arm64-v8a` e `x86_64`, alinha com `zipalign -P 16`, confere o ZIP e imprime o SHA-256 de `android/out/history-unsigned.apk`. O aplicativo exige Android 11 ou posterior. Cada sucesso substitui a saída da mesma variante; em caso de erro uma saída anterior não é evidência de sucesso.

Mesmo sem o Mini, `Store.java` referencia classes do ONNX Runtime; por isso o AAR continua obrigatório. Na variante sem pesos o app pula a inferência neural e oculta o botão de teste do modelo. As projeções por histórico continuam disponíveis quando há dados suficientes.

## Mini opcional

Não há URL pública confirmada para a conversão usada pelo aplicativo. O modelo oficial em `safetensors` não pode ser renomeado para ONNX. Outra exportação pode mudar os resultados e a identificação da previsão. Sem a conversão exata, use a variante padrão.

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
