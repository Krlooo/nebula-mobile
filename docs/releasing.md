# Releasing

No release has been made. Set up GitHub first.

## GitHub settings (repository owner)

1. **Environment `release`:** add a required reviewer. Limit deployments to tags that match `v*.*.*`.
   Turn off "Allow administrators to bypass configured protection rules". With only one reviewer,
   do not enable "Prevent self-review": nobody could approve your own release.
2. **Tag rule:** create a ruleset so that only you can create, move or delete `v*` tags.
3. **Environment secrets** in `release`:

   | Name | Value |
   | --- | --- |
   | `RELEASE_KEYSTORE_BASE64` | The PKCS12 keystore, base64 encoded |
   | `RELEASE_KEYSTORE_PASSWORD` | Keystore password |
   | `RELEASE_KEY_PASSWORD` | Key password (for PKCS12, the same as the keystore password) |

4. **Environment variables** in `release`:

   | Name | Value |
   | --- | --- |
   | `RELEASE_KEY_ALIAS` | Alias of the key in the keystore |
   | `RELEASE_CERT_SHA256` | SHA-256 fingerprint of the signing certificate |

5. **Branch rule for `main`:** require pull requests and the status check `ci`. Choose GitHub Actions as its source.
6. **Private vulnerability reporting:** enable it under code security settings.

The environment reviewer and the tag rule are the real protection of the key.
A workflow runs from the tagged commit, so whoever can push a tag can also change the checks in it.
Review the commit before you approve the signing job.

Create the keystore on a trusted machine, keep an offline backup, and never commit it.
`keytool -list -v -keystore <file>` shows the certificate fingerprint.

## Make a release

1. In a pull request, set `VERSION` and give the `CHANGELOG.md` section its date: `## [X.Y.Z] - YYYY-MM-DD`.
2. Merge it. Wait for the CI run of that push to pass on `main`.
3. Tag that commit `vX.Y.Z` and push the tag.
4. Approve the `release` environment within 5 days. After that the unsigned APK artifact is gone.

## What the workflow does

| Job | Work |
| --- | --- |
| `verify` | Tag equals `VERSION`, changelog section has a date, commit is on `main`, the latest CI run of the push to `main` for that commit succeeded (pull request runs do not count) |
| `build` | Builds and checks the unsigned APK. No secrets |
| `sign` | Checks the APK digest, aligns and signs, checks certificate, package, version and that it is not debuggable or test-only |
| `publish` | Checks the digest and the tag again, then creates the release. Fails if it exists (drafts included) or the release list cannot be read |

## Dry run

Run the Release workflow manually. It checks the version format and builds. It never signs or publishes.

To test the release scripts locally with a throwaway key: `scripts/check.sh release`.
