# Native Rust Libraries (`libvideourl.so`)

This directory receives the compiled Android shared libraries built from `../../videourl_rust` via `cargo-ndk`:
- `arm64-v8a/libvideourl.so`
- `armeabi-v7a/libvideourl.so`
- `x86_64/libvideourl.so`

GitHub Actions (`.github/workflows/android.yml`) compiles `videourl_rust` automatically into these folders before building the APK.
