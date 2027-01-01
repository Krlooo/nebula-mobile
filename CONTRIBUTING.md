# Contributing

## Setup

Follow the build section of the [README](README.md). Then run:

```sh
scripts/check.sh all
```

Single parts: `lint-repo`, `app`, `release`.
`lint-repo` downloads pinned versions of actionlint and shellcheck.
To download them once, run `scripts/install-lint-tools.sh <dir>` and set `LINT_TOOLS_DIR=<dir>`.

## Rules

- Open an issue before a large change.
- Test behaviour changes. Write the failing test first when you can.
- Never put real keys, links or file names in code, tests, issues or screenshots. Use generated data.
- Do not add logging, analytics or crash reporting.
- Do not add permissions or exported components without a written reason.
- Use only documented provider APIs. Record anything you could not verify in [docs/providers.md](docs/providers.md).
- Add user-visible text to `res/values/strings.xml`, in Spanish.
- Pin GitHub Actions to a full commit SHA.

## Pull requests

- Keep each one focused. Use short commit messages in English.
- Update the docs and `CHANGELOG.md` in the same pull request.
- The `ci` check must pass.

## Version

`VERSION` holds `X.Y.Z`, with minor and patch below 1000. The build derives the version code from it.

## License

Contributions are licensed under [Apache License 2.0](LICENSE).
