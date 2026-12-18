# Componentes de terceiros no Android

Estes avisos se aplicam aos componentes indicados, não concedem licença ao código do aplicativo. Os resumos são SHA-256. O Gradle mescla os manifestos. O manifesto principal remove o inicializador de telemetria do ONNX Runtime e a permissão de leitura de estado da rede.

## Microsoft ONNX Runtime Android 1.32.0

Copyright (c) Microsoft Corporation. [MIT](https://github.com/microsoft/onnxruntime/blob/v1.32.0/LICENSE), com [avisos de terceiros](https://github.com/microsoft/onnxruntime/blob/v1.32.0/ThirdPartyNotices.txt). O APK contém ambos em `assets/`. Origem: [Maven Central](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/), coordenada `com.microsoft.onnxruntime:onnxruntime-android:1.32.0`. O SHA-1 publicado no Central coincide com o do AAR de referência; a verificação do build usa SHA-256 dos bytes de referência, não SHA-1.

- `onnxruntime-android-1.32.0.aar` → `ort.aar`: `8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628`
- `LICENSE`: `2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c`
- `ThirdPartyNotices.txt`: `d8696258afcf9df7827a5e01d6b6d55ee9b461b4e82020f5f48242deb9cc2270`

## Google Material Symbols Rounded

[Google, Material Design Icons](https://github.com/google/material-design-icons/tree/master/symbols/web), Apache License 2.0. Os caminhos SVG de `materialsymbolsrounded/<nome>_fill1_24px.svg` foram adaptados para VectorDrawable (`android/res/drawable/ic_*.xml`); o velocímetro também tem adaptação em `DockGlyph.kt`. Não é necessário baixar a fonte. SHA-256 dos SVGs de referência cujos caminhos foram conferidos:

- `bar_chart`: `4dcae612430829a14c5d91da7bd304ff8465e29f93b057123f4d8618d54fde00`
- `dns`: `3d8a31dd33867807e7f20f7f0bbeef7c59fc66ce69077b97a65797f2f065f7ab`
- `settings`: `349d48c9515c5cc92bfd22fc5cab61a6d9b90e680825edfa5f77e15f4b2265ef`
- `speed`: `c035590107335c6201c7be22e5d0a31104267e7e1cfee3f85864ad9838e15f6b`

[Licença Apache 2.0](https://github.com/google/material-design-icons/blob/master/LICENSE) incluída em `res/raw/material_license.txt`: `58d1e17ffe5109a7ae296caafcadfdbe6a7d176f0bc4ab01e12a689b0499d8bd`.

## Amazon Chronos-3 Mini (opcional)

[Modelo da Amazon](https://huggingface.co/amazon/chronos-3-mini/tree/beab35ff4ac40b6a0c1c814cc2911c87af64cc2f), Apache License 2.0 (texto em `res/raw/material_license.txt`). Na revisão pública consultada, `model.safetensors` tem SHA-256 LFS `dc42c2b3f18cfac3838af76fc325a54a88ddf44b170268a80f719b133504ca4c`. Essa referência não comprova qual revisão entrou na conversão anterior. Não é um arquivo ONNX.

Modificações da variante Mini: exportação em FP32 para ONNX com PyTorch 2.16.0+cpu, opset solicitado 20, entrada `history` [1,336], saída `q` [3,3] para somas de 6, 24 e 48 passos (horas no plano semanal, blocos de cinco minutos na janela curta) (quantis 10/50/90%, não negativos e arredondados). Adaptações na agregação e operações durante a exportação. Remoção de rastros de pilha do exportador antes do empacotamento. Não há pesos neste repositório. Consulte `docs/BUILD.md` para os limites de reprodução.

- Conversão de origem, não distribuir: `3dcb7ff682f8abb050622c570be95f9c23f4d62aeb91c2b4a6ae64e564ba1674`
- `mini.onnx` sem rastros, único aceito no APK: `452ad96b913e2b78e32c8f26c511cdd58d57bae9d7e06f68204d7bb619008fc7`

## Infraestrutura Android

O cliente usa [Kotlin e coroutines](https://github.com/Kotlin/kotlinx.coroutines), [AndroidX](https://developer.android.com/jetpack/androidx) e [Material Components for Android](https://github.com/material-components/material-components-android), sob Apache 2.0. O [Gradle Wrapper 8.9](https://github.com/gradle/gradle/tree/v8.9.0), também sob Apache 2.0, é usado só na compilação. [Licença](LICENSE). O JAR do wrapper tem SHA-256 `498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17`.
