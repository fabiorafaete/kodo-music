# AGENTS.md

Mandatory rules for any change made to this repository by an AI agent.

## 1. Accessibility is mandatory

The person using this app may be blind. Every screen must work with TalkBack alone.

- Every control has a label that says what it does, a touch target of at least 48dp and a logical focus order.
- **Never change an existing label**, `contentDescription` or `MediaSession` metadata without being asked: people know
  them by heart, and Alexa and Bluetooth read them.
- **A track change is silent.** No live region, announcement or event on the title, the artist or the rows. The state
  "playing now" is only given when the person reaches the row (see `TrackAdapter`).
- Live regions are only for what the person is waiting for: status, errors and update progress. Progress is spoken
  every 10 percent, never on every change. Do not set the same text again (`setTextIfChanged`).
- Update rows in place. Recreating a row makes the screen reader lose its focus.
- Up is next and down is previous, in songs and videos, with one finger or two.
- Gestures always have another way: the buttons, and the actions "Próxima música" and "Música anterior". On Realme and
  Oppo the two-finger gesture does not arrive whole; `GesturePad` exists for that. The app decides when to show it
  (`GestureSupport`): there is no setting for gestures.
- Never give information only by color or position. Text contrast is at least 4.5:1.
- Before finishing, ask: could a person do this without seeing the screen?

## 2. Language

- Code, file names, identifiers, comments, tests, documentation and commit messages: **English**.
- What the person sees or hears: **Portuguese**, only in `res/values/strings.xml`, or in `text/InterfaceText.kt` when
  code without a `Context` builds the sentence.
- `release-notes/pt-BR` is shown inside the app: Portuguese, saying what the person can do now. `CHANGELOG.md` has the
  same changes in English.
- The code is in `com.kodomusic.app`. The identity of the installed app is another one, the `applicationId` of
  `app/build.gradle.kts`, and never changes. An older name may only be there and in `CookieStorage`.
- Never rename what is saved or seen from outside: the `applicationId`, keys of preferences, fields of the JSON files,
  names of `ListSource.Kind`, session commands, JNI functions, `Music/Kodo Music`, `KodoMusic.apk`. It breaks installed
  copies. The app was called Music Lite: `MediaPublisher.OLD_FOLDER` still finds its songs.

## 3. Architecture

- One responsibility per class. The table in `README.md` says what each package does.
- `data`, `library`, `download`, `player`, `voice`, `settings`, `update`, `tv` and `text` never import from `ui`. A service or receiver may only
  open `MainActivity` from its notification.
- Only `NativeGateway` calls `libvideourl.so`, and only `VoiceEngine.kt` calls `libkodovoice.so`. Every call of the first has a time limit and returns an error code; none may block
  the main thread.
- Only `tv/LanHttp` speaks plain HTTP, and only with addresses of the home network. The app keeps cleartext forbidden.
- What the native library cannot do yet is a flag in `NativeFeatures`, shown as unavailable instead of failing.
- `PlaybackService` owns the queue and does not depend on the screen. The screen only sends commands.
- Put decisions in classes without Android, with tests (`RetryRules`, `SwipeTracker`, `SpeakerProfile`, `SemVer`).
- Reuse what exists before creating: `File.replaceText` to save, `TrackJson` for songs, `RangeDownloader` to download,
  the collection screen for any list of songs.
- Do not add a dependency or a pattern when the project already has a way.

## 4. Playback and sound

- Music never stops because of one error: the native library is asked for another address, and then the next song plays.
- Do not change audio focus, media session or notification without testing the screen off, Bluetooth and headset
  buttons.
- The sound stays stereo. An effect treats both channels alike, never raises the peak of the song, and can be turned
  off.
- Downloads always resume, are checked before they reach the person's folder, and one failure never stops the queue.
- The assistant is off until the person turns it on. It never opens the microphone of a Bluetooth device, which would
  ruin the music, never keeps or logs sound, and always gives the music its volume back.
- Never delete the person's songs without asking.

## 5. Security

- Never commit or show `keystore/`, `keystore.properties`, cookies or tokens. Never log cookies.
- No token inside the app: anyone can open an APK.
- The signing key never changes. `signingCertificateSha256` stops a release signed with another one.
- The updater only installs a file with the right hash, package, version and certificate. Do not relax this.

## 6. Tests

- **Mandatory: every new function, rule or fix comes with its tests in the same commit**, for what it does and for how it
  fails (no network, empty or strange answer). Without them the work is not finished. Tests do not use the internet: imitate the server.
- Before finishing, run `cargo test` in `voice` when it changes, `./gradlew testDebugUnitTest lintDebug`, and look at the pictures in `app/build/screens` when a
  layout changes. `ProjectRulesTest` checks part of this file.
- TalkBack, Bluetooth, volume with the screen off and installing an update can only be tested on a phone. Say clearly
  what was not tested there.
- Report failures as they are.

## 7. Git

- Start with `git status`. Never discard changes that are not yours without asking.
- Work on a branch and merge by pull request. Before pushing, `git fetch origin` and merge or rebase `origin/main`,
  resolving every conflict. Never use `git push --force` over conflicts, nor `--no-verify`.
- **Mandatory: every adjustment and every implementation has its own commit, written in English.** Commit each one as
  soon as it is done and tested, before starting the next. Never join two subjects in one commit, nor leave finished
  work uncommitted.
- Push, tag and publish only when the person asks.
- The commit title is a short English sentence starting with a verb in the present, without prefixes:
  `Plays downloaded playlists offline`. The body says why and what changes. End with `Co-Authored-By` of the tool.
- A change the person notices goes into `CHANGELOG.md` and `release-notes/pt-BR/unreleased.md` in the same commit.
- Never commit `libvideourl.so` nor `libkodovoice.so`. After changing the library, update `native.lock` to a commit that is already pushed.
- Versions and releases follow `docs/updates.md`.

## 8. This file

Keep it in English, short and direct. Change a rule here in the same commit that changes what it describes.
