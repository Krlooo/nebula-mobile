# Nebula Mobile

An Android app that sends a file from your AllDebrid or TorBox library to your 1fichier account.
The file streams through the phone. The app does not save a full copy.

The app interface is in Spanish. [docs/design-review.md](docs/design-review.md) explains the screens.

## Current limits

Read these before you try it.

- **Live transfers are disabled in every build.** The app cannot move your files yet.
- Browsing is not disabled. With a real AllDebrid or TorBox key, listing your library contacts the live service in every build.
- There is no release. You can only build it yourself.
- The debug build has a test mode ("Modo de prueba"). It uses generated data served inside the phone. Nothing leaves the device.
- Provider behaviour has never been tested against the live services. See [docs/providers.md](docs/providers.md).
- The automated checks do not cover a physical device, and no device results are recorded here.
- Sources are AllDebrid and TorBox. The only destination is 1fichier. Local files are not a source.
- A transfer that stops starts again from the first byte, and only when you ask.
- A transfer uses about twice the file size in traffic: the download plus the upload.

## Build

You need:

- JDK 21
- Android SDK with platform 36 and build-tools 36.0.0
- `ANDROID_HOME` set to the SDK directory

```sh
./gradlew :app:assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. It runs on Android 10 (API 29) or later.

`./gradlew :app:assembleRelease` produces an unsigned APK, which Android does not install.

## Install

With a device connected and USB debugging on:

```sh
adb install app/build/outputs/apk/debug/app-debug.apk
```

## Check

```sh
scripts/check.sh all
```

This is what CI runs. It needs Linux x86_64, `git`, `curl` and `jq` in addition to the build tools.

## Releases

No release exists. When there is one, it will be a signed APK with `SHA256SUMS` on the GitHub Releases page.
[docs/releasing.md](docs/releasing.md) describes the process.

## Map

| Path | Content |
| --- | --- |
| `app/` | The Android application (single module) |
| `scripts/` | Checks and release scripts |
| `.github/` | CI, release workflow, issue and pull request templates |
| `docs/` | [Index of the documentation](docs/README.md) |
| `VERSION` | The only version source |

## Project

[Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) · [Changelog](CHANGELOG.md) · [Apache License 2.0](LICENSE)

Nebula Mobile is not affiliated with AllDebrid, TorBox or 1fichier.
