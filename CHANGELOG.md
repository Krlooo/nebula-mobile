# Changelog

This file follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions follow [Semantic Versioning](https://semver.org/).

## [0.1.0] - Unreleased

### Added

- Streaming transfer from AllDebrid or TorBox to 1fichier without a full temporary file. Live transfers are disabled in every build.
- Persistent transfer queue with cancel, stop, and receipt check. An uncertain upload is never retried on its own.
- Network policy: unmetered Wi-Fi by default, one-time consent for metered networks (separately for listing files), and backoff for battery and temperature.
- Provider keys encrypted with a key in the Android Keystore.
- Optional background transfer with a notification and a stop action. Off by default.
- Test mode with generated data in debug builds.
- Spanish interface: transfers, source, files, review, task and settings screens, with a two-pane layout on wide windows.
