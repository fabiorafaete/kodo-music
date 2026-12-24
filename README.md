# Youtube Lite (Android 11–16)

Interface nativa em **Kotlin + Media3 (ExoPlayer)** comunicando via **JNI** com a biblioteca em Rust (`videourl_rust` compilada para `libvideourl.so`).

## Arquitetura
- `nativebridge/NativeBridge.kt`: declarações JNI de `libvideourl.so`.
- `data/`: `NativeGateway.kt` (única porta para a biblioteca: limite de tempo e erros com código), `MediaRepository.kt`, `CookieStorage.kt`, `Models.kt`.
- `download/`: `DownloadEngine.kt` (fila, tentativas, retomada), `RangeDownloader.kt` (HTTP `Range` para `.part`), `TrackFetcher.kt` (uma música do começo ao fim), `DownloadService.kt` (primeiro plano e notificações), `MediaPublisher.kt` (pasta de destino).
- `settings/AppSettings.kt`: preferências e `NativeFeatures` (o que a biblioteca instalada suporta).
- `player/PlaybackService.kt`: `MediaSessionService` + `ExoPlayer` (suporte a reprodução contínua, controles nativos de mídia/Bluetooth/tela de bloqueio e gestos).
- `ui/`: `MainActivity.kt`, `MainViewModel.kt`, `TrackAdapter.kt`, `ConnectWebViewActivity.kt` (login anônimo via WebView capturando cookies automaticamente).

## Build no GitHub Actions (Zero uso local)
O workflow [android.yml](../.github/workflows/android.yml) compila:
1. Testes unitários Rust (`cargo test`).
2. `libvideourl.so` para `arm64-v8a`, `armeabi-v7a` e `x86_64` via `cargo-ndk` (Android API 30–36).
3. Testes unitários Kotlin (`gradle testDebugUnitTest`).
4. APK final (`app-debug.apk` e `app-release-unsigned.apk`) disponível nos Artifacts do GitHub.
