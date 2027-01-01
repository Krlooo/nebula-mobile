# Security model

## What is protected

- Provider API keys.
- Signed download links, upload server details and receipt links.
- Your mobile data and battery.

## Measures

- Keys, upload details and receipt links are encrypted with AES-256-GCM. The key stays in the Android Keystore.
  An entry that cannot be decrypted is treated as absent. There is no plaintext fallback.
  If the Keystore fails while saving, nothing is stored. A key that is permanently unusable (invalidated, or
  unrecoverable on two loads in a row) is replaced once, and everything sealed with it reads as absent.
- The queue is an app-private database. File names, sizes and source references are stored in clear in it,
  including AllDebrid file links (the saved links, not the signed download links).
- The live-transfer gate does not cover browsing: with a real key, listing contacts the provider.
- Signed download links are never stored.
- Cloud backup and device transfer exclude all app data.
- A key is sent only to its provider: the fixed API host, and for 1fichier also the upload server that the API returns,
  which must be under `1fichier.com`.
- HTTPS only. No proxy, no cookies, no cache.
- DNS answers that point to local or private addresses are rejected. Redirects stay on the same scheme, host and port.
- The app writes no logs and has no analytics or crash reporter. Errors never contain links, tokens or file names.
- The key entry screen blocks screenshots and disables autofill and suggestions.
- One exported component: the launcher activity.

## Permissions

Internet, network state, notifications, foreground service (data sync) and wake lock.
No storage permission: the app reads no files on the phone.

## Not protected

- A rooted or compromised device, or a process that runs as the app.
- The providers themselves. They see your requests and your files.
- TorBox download links require the token in the query string, so TorBox and anything that logs that URL on their side see it.
- TorBox download hosts are not restricted to a list.
- Certificates are not pinned. The app trusts the system certificate store.

## Supply chain and releases

GitHub Actions are pinned to commit SHAs. The Gradle wrapper and distribution are checked by SHA-256.
Dependency artifacts have no checksum verification.
Signing runs in a separate job without Gradle. See [releasing.md](releasing.md).
