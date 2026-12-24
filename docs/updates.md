# Publishing versions and self-update

Kodo Music looks for new versions in GitHub Releases, downloads the APK, checks it and hands it to Android, which
replaces the app keeping its data.

## Why nothing is renamed

A Windows program such as LiteZapp has to rename its own files to replace them, and undo it if something fails. On
Android an app cannot touch its own APK, and does not need to: the system installs the new version at once or not at
all, and refuses a file signed with another key. If it fails, the current version keeps working.

## What the app checks

1. `SHA256SUMS` has the version that was offered, so an old list does not pass as a new version.
2. The SHA-256 of the APK is the one in the list.
3. The APK is this app, is newer, and has the **same signing certificate** as the installed copy.
4. Android checks the signature again.

A dropped download continues from where it stopped. Android asks for confirmation the first time; from Android 12 on it
may skip it in the next ones.

## Channels

| Channel | Versions | Example |
|---|---|---|
| Stable | Final versions only. The default for who installs one. | `1.0.0` |
| Tests | Test versions and final ones. The default for who installs a test version. | `1.5.0-alpha.1` |

The channel is in *Settings → Updates*. Changing from tests to stable never installs an older version.

## Tokens and keys

| What | Where | Who creates it |
|---|---|---|
| `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` | Secrets of the repository | `tools/setup_github_secrets.py` |
| `GITHUB_TOKEN` | Created by GitHub for each run, to publish the release | Nobody |
| A token inside the app | **Never.** Anyone can open an APK and read it | — |

Without a token in the app, the repository of the releases must be **public**.

The signing key (`keystore/` and `keystore.properties`) is the only thing that cannot be made again: without it,
installed copies can never update. Keep a copy in a safe place outside the computer. Never commit or send it.

## First time

1. Push the commit of `native.lock` to the videourl repository: the release builds the library from it.
2. Create the public repository and push:
   ```
   gh repo create kodo-music --public --source . --push
   ```
   With another name, change `updateRepository` in `gradle.properties`.
3. Send the signing key to its secrets:
   ```
   python tools/setup_github_secrets.py <owner>/kodo-music
   ```

## Each version

1. Set `appVersion` in `gradle.properties`. It is the only place; the version code comes from it.
2. Write the notes. Final version: rename `release-notes/pt-BR/unreleased.md` to the version, change the first line to
   `## [1.5.0] - 2027-01-20`, and create a new `unreleased.md` with only its first line. Test version: `unreleased.md`
   is used as it is. These notes are shown inside the app, so they are in Portuguese. In `CHANGELOG.md`, in English,
   move what is in *Unreleased* to the version.
3. `python tools/release.py check`, and merge into `main`.
4. `git tag v1.5.0 && git push origin v1.5.0`.

`.github/workflows/release.yml` builds, tests, signs and publishes. The release stays a draft until every file is there.

### By hand

On a computer with the signing key, instead of step 4. The workflow sees that the version is published and does nothing.

```
./gradlew testDebugUnitTest lintDebug assembleRelease
python tools/release.py pack dist
gh release create v1.5.0 dist/KodoMusic.apk dist/SHA256SUMS --title "Kodo Music 1.5.0" --notes-file dist/release-notes.md --target main
```

Add `--prerelease` for a test version.
