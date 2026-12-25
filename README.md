# Kodo Music

Accessible music player for Android 11 to 16, made to be used with TalkBack. It searches and plays YouTube and YouTube
Music, downloads playlists to listen offline, and keeps playing with the screen off.

The app is in Portuguese. Code, comments, documentation and commits are in English.

## Structure

Kotlin, Media3 (ExoPlayer) and two native libraries in Rust: [videourl](https://github.com/fabiorafaete/videourl), and
the engine of the assistant, in the folder `voice`. The rest is in `app/src/main/java/com/kodomusic/app`:

| Package | What it does |
|---|---|
| `nativebridge` | JNI declarations of `libvideourl.so`. Only `data/NativeGateway` uses them. |
| `data` | Search, lists, account session and error codes. `NativeGateway` gives every native call a time limit. |
| `library` | What is on the phone: downloaded playlists and the file of each song. |
| `download` | Queue, resume by `Range`, retries, foreground service and destination folder. |
| `player` | Playback service, connection to it, queue, stream addresses, picture and the sound for speakers and TVs. |
| `tv` | Finds TVs in the home network, joins picture and sound into one file for them and follows what they do. |
| `session` | Silent renewal of the account session. |
| `settings` | Preferences and what the installed native library supports. |
| `voice` | The assistant "Kodo". See [docs/assistant.md](docs/assistant.md). |
| `update` | Self-update from GitHub Releases. |
| `text` | Portuguese sentences built by code. The others are in `res/values/strings.xml`. |
| `ui` | Screens, dialogs, gestures and their view model. |

`KodoMusicApp` creates the objects that outlive the screens. The `applicationId` in
`app/build.gradle.kts` never changes: it is the identity of the installed app.

## Build

Needs JDK 17, the Android SDK with NDK 27.2, Rust and `cargo-ndk`.

```
python tools/build_native.py --local     # with ../videourl_rust (or without --local, from native.lock)
cargo test --manifest-path voice/Cargo.toml
./gradlew testDebugUnitTest lintDebug
./gradlew assembleRelease                # signed when keystore.properties exists
```

The screen tests leave pictures in `app/build/screens`.

## More

- [AGENTS.md](AGENTS.md): rules for every change.
- [CONTRIBUTING.md](CONTRIBUTING.md): how to take part.
- [CHANGELOG.md](CHANGELOG.md): what changed in each version.
- [SECURITY.md](SECURITY.md): how to report a security problem.
- [docs/assistant.md](docs/assistant.md): how "Kodo" works, its model and its limits.
- [docs/updates.md](docs/updates.md): versions, signing key, GitHub secrets and self-update.

## License

[GNU Affero General Public License 3.0](LICENSE), the license of the videourl library that is part of the app.

This is an independent project, not affiliated with YouTube or Google. Download only what you have the right to.
