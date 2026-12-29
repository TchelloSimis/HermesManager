# Componentes de terceiros no Android

Estes avisos se aplicam aos componentes indicados, não concedem licença ao código do aplicativo. Os resumos são SHA-256. O Gradle mescla os manifestos. O manifesto principal remove o inicializador de telemetria do ONNX Runtime e a permissão de leitura de estado da rede.

## Microsoft ONNX Runtime Android 1.32.0

Copyright (c) Microsoft Corporation. [MIT](https://github.com/microsoft/onnxruntime/blob/v1.32.0/LICENSE), com [avisos de terceiros](https://github.com/microsoft/onnxruntime/blob/v1.32.0/ThirdPartyNotices.txt). O APK contém ambos em `assets/`. Origem: [Maven Central](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/), coordenada `com.microsoft.onnxruntime:onnxruntime-android:1.32.0`. O SHA-1 publicado no Central coincide com o do AAR de referência; a verificação do build usa SHA-256 dos bytes de referência, não SHA-1.

- `onnxruntime-android-1.32.0.aar` → `ort.aar`: `8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628`
- `LICENSE`: `2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c`
- `ThirdPartyNotices.txt`: `d8696258afcf9df7827a5e01d6b6d55ee9b461b4e82020f5f48242deb9cc2270`

## Ícones da interface · Tchello Icons 0.2.2

- **Material Icons Rounded** (AndroidX Compose Material Icons 1.7.8, Google): Ajustes, fechar e atualizar. Copyright 2025 The Android Open Source Project.
- **Material Symbols Rounded** (Google): velocímetro, barras e servidor, além das [setas, controles de expansão e abertura de links](https://github.com/google/material-design-icons/tree/10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7/symbols/web).

As adaptações normalizam as curvas na grade de 24 unidades. `android/kotlin/FamilyGlyph.kt` anima as partes de cada ícone da barra de navegação em Canvas. Os controles estáticos usam VectorDrawable em `android/res/drawable/ic_*.xml`.

SHA-256 dos SVGs históricos de referência, não dos arquivos atuais. A engrenagem `settings` foi substituída pela de Material Icons Rounded:

- `bar_chart`: `4dcae612430829a14c5d91da7bd304ff8465e29f93b057123f4d8618d54fde00`
- `dns`: `3d8a31dd33867807e7f20f7f0bbeef7c59fc66ce69077b97a65797f2f065f7ab`
- `settings`: `349d48c9515c5cc92bfd22fc5cab61a6d9b90e680825edfa5f77e15f4b2265ef`
- `speed`: `c035590107335c6201c7be22e5d0a31104267e7e1cfee3f85864ad9838e15f6b`

As duas coleções usam a [Licença Apache 2.0](android/res/raw/material_license.txt), incluída no aplicativo em `res/raw/material_license.txt`: `58d1e17ffe5109a7ae296caafcadfdbe6a7d176f0bc4ab01e12a689b0499d8bd`.

## Amazon Chronos-3 Mini (opcional)

[Modelo da Amazon](https://huggingface.co/amazon/chronos-3-mini/tree/beab35ff4ac40b6a0c1c814cc2911c87af64cc2f), Apache License 2.0 (texto em `res/raw/material_license.txt`). Na revisão pública consultada, `model.safetensors` tem SHA-256 LFS `dc42c2b3f18cfac3838af76fc325a54a88ddf44b170268a80f719b133504ca4c`. A exportação 1.5.0 parte desse arquivo e de `config.json` (SHA-256 `3cef5aa4c2a8621292c12b2918b43a817a303efca30af38859726c4245a7b014`) na mesma revisão.

Alterações: exportação FP32 para ONNX com PyTorch 2.16.0+cpu e `chronos-forecasting` 3.0.0. A entrada `history` [1,336] recebe o histórico e `remaining` [1] indica o número de horas até a renovação, arredondado para cima. A saída `q` [3,3] mantém os totais de 6, 24 e 48 passos arredondados (passos de 5 minutos na janela curta, horas na semana). `extended` [172,3] calcula totais em 72 h, 96 h e nas duas horas inteiras que delimitam a renovação, seguidos dos 168 totais horários de 1 a 168, sem arredondar a demanda. A transformação `tools/hourly.py` amplia o lote de máscaras na cabeça de agregação, preservando os pesos. Os quantis são P10/P50/P90 das somas, limitados inferiormente a zero. As máscaras agregam passos da própria previsão do modelo. O exportador adapta operações e remove metadados de depuração. Não há pesos neste repositório. Consulte [o guia de build](docs/BUILD.md).

- `mini.onnx` aceito nesta versão: `271f12a8b614293404b7a936ab56a9658c352966a0c13eac15f936cf68930cd7`

## Infraestrutura Android

O cliente usa [Kotlin e coroutines](https://github.com/Kotlin/kotlinx.coroutines), [AndroidX](https://developer.android.com/jetpack/androidx) e [Material Components for Android](https://github.com/material-components/material-components-android), sob Apache 2.0. O [Gradle Wrapper 8.9](https://github.com/gradle/gradle/tree/v8.9.0), também sob Apache 2.0, é usado só na compilação. [Licença](LICENSE). O JAR do wrapper tem SHA-256 `498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17`.
