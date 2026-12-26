# Contributing to PureMail

Thanks for considering a contribution! For anything larger than a fix, open an issue first so we
can agree on the approach.

---

## Setup

Full requirements and architecture details are in the [README](../README.md):

- **Android**: JDK 21 and Android SDK (`minSdk = 26`, `targetSdk = 36`), plus NDK 27 when
  rebuilding the Rust JNI library.
- **Rust (`core/`)**: Toolchain pinned in `core/rust-toolchain.toml` (`1.98.1` with `rustfmt`,
  `clippy`, and the `aarch64-linux-android` target).
- **Go (`push-relay/`)**: Go `1.27` (see `push-relay/go.mod`) if you are working on the optional
  self-hosted push relay.

In short:

```bash
# 1. Only needed after changes in core/: rebuild the arm64-v8a JNI library and UniFFI Kotlin bindings
./tools/build-core-android.sh

# 2. Build the Android app
./gradlew assembleDebug
```

- Run `./tools/build-core-android.sh` again after any change in `core/`, then rebuild the Android
  app. Supported flags: `--release` (default), `--debug`, `--test-ca`, `--skip-bindgen`, and
  `--force-bindgen`.
- UniFFI Kotlin bindings are generated into `core-bridge/src/main/java/uniffi/mail_ffi/`. Do not
  hand-edit generated bindings; change `core/crates/mail-ffi/` and re-run
  `./tools/build-core-android.sh`.

### Local test server

Test anything that deletes, moves, or sends mail against a local Docker mail server (`justfile` /
`tools/mail-server/`), not a real account:

```bash
just greenmail                                  # GreenMail in Docker, seeded with demo mail
./tools/build-core-android.sh --debug --test-ca # trusts tools/mail-server/.certificates/ca.pem
```

- Passing `--test-ca` to `./tools/build-core-android.sh` enables the `test-ca` Cargo feature and
  populates `OPENMAILBOX_TEST_CA` from `tools/mail-server/.certificates/ca.pem` if the variable is
  not already set. (`test-ca` is rejected in release builds by `compile_error!`, so combine
  `--test-ca` with `--debug`.)
- **Never ship or release a `--test-ca` build.** It trusts a local test certificate authority.
- Run `just` with no arguments to list all local server recipes (`greenmail`, `stalwart`, `dovecot`,
  `seed`, `status`, `stop`).

---

## Tests & Verification

Run the relevant checks locally before pushing.

### Rust core (`core/`)

CI (`.github/workflows/test.yml`) runs formatting, Clippy, and the workspace test suite on every
pull request:

```bash
cd core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked
```

To auto-format Rust code before re-running checks:

```bash
cd core && cargo fmt --all
```

You can also run the host workspace tests excluding `mail-ffi` (as shown in `README.md`):

```bash
cargo +1.98.1 test --manifest-path core/Cargo.toml --workspace --exclude mail-ffi
```

The `mail-sync` GreenMail integration tests are ignored by default; run them while `just greenmail`
is up (`OPENMAILBOX_TEST_CA` is read by `proto-imap`, `proto-smtp`, and `mail-auth`):

```bash
cd core
OPENMAILBOX_TEST_CA="$(cat ../tools/mail-server/.certificates/ca.pem)" \
  cargo test -p mail-sync --features test-ca -- --ignored
```

### Android (`app/` & `core-bridge/`)

Unit tests live in `app/src/test/` and `core-bridge/src/test/` (using `FakeMailCoreGateway` where
native FFI is not needed):

```bash
./gradlew testDebugUnitTest lintDebug
```

### Push relay (`push-relay/`)

If your changes touch the Go push relay:

```bash
cd push-relay
test -z "$(gofmt -l .)"
go vet ./...
go test -race ./...
```

To auto-format Go code before re-running checks:

```bash
cd push-relay && gofmt -w .
```

### Pre-commit hooks (`pre-commit`)

`.pre-commit-config.yaml` runs `gitleaks` (matching `.github/workflows/security.yml`) plus local
hooks for Rust (`cargo fmt`, `cargo clippy`) and Go (`gofmt`, `go vet`):

```bash
pre-commit run --all-files
```

### Required CI status check (`CI Gate`)

The `main` branch ruleset is codified in `.github/rulesets/main-ci-gate.json` and requires the
single **`CI Gate`** status check (`ci-gate` in `.github/workflows/test.yml`) to pass before
merging, while blocking force pushes and branch deletion. `CI Gate` runs with `if: always()` and
aggregates the results of all 5 upstream jobs in `.github/workflows/test.yml` (`core`,
`core-integration`, `android`, `push-relay`, and `push-relay-docker`).

- If you add, rename, or remove a job in `.github/workflows/test.yml`, update `ci-gate`'s `needs`
  list and result check in the same pull request so branch protection stays synchronized without
  manual repository ruleset edits.
- Do not add `secrets-gitleaks` or `plumber` to the required status checks in
  `.github/rulesets/main-ci-gate.json`, as fork pull requests or external score-push checks could
  permanently block merges.
- `.github/workflows/ci-governance.yml` runs a daily read-only governance drift audit on `main` (and
  via `workflow_dispatch`). When the optional repository secret `CI_GOVERNANCE_READ_TOKEN` (a
  read-only fine-grained token with `actions: read` and `administration: read`) is configured, it
  audits both workflow activation and the `main-ci-gate` ruleset. When unset, it falls back to
  `--workflows-only` with `GITHUB_TOKEN` and emits a warning that ruleset checks require the
  read-only token. Never store an admin write token in GitHub Actions secrets.
- To audit that `test.yml`, `security.yml`, and `plumber.yml` are active and that the `main`
  ruleset matches `.github/rulesets/main-ci-gate.json` (read-only):

```bash
./tools/configure-github-ci.sh --check --repo xihale/puremail
```

- To audit workflow activation only (without calling the rulesets endpoint, requiring only
  `actions: read`):

```bash
./tools/configure-github-ci.sh --check --workflows-only --repo xihale/puremail
```

- To re-enable disabled workflows and idempotently create or update the `main` ruleset on GitHub:

```bash
./tools/configure-github-ci.sh --apply --repo xihale/puremail
```

> **Note:** Enabling GitHub Actions workflows and creating or updating repository rulesets require
> repository admin privileges (`actions: write` and `administration: write`) outside git—committing
> `.github/rulesets/main-ci-gate.json` alone does not activate workflows or rulesets.

### Admin activation checklist & post-recovery CI verification

After merging governance changes (or whenever `.github/workflows/ci-governance.yml` reports drift),
a repository administrator should run the following checklist:

1. **Enable workflows and apply the `main-ci-gate` ruleset**:
   ```bash
   ./tools/configure-github-ci.sh --apply --repo xihale/puremail
   ./tools/configure-github-ci.sh --check --repo xihale/puremail
   ```
   Confirm `--check` exits `0` with `Test`, `Security Checks`, and `Plumber` active and
   `main-ci-gate` enforced on `main`.
2. **Optional: configure `CI_GOVERNANCE_READ_TOKEN` for daily ruleset drift checks**:
   Create a read-only fine-grained personal access token scoped to `xihale/puremail` with only
   `Actions: Read-only` and `Administration: Read-only`, and save it as the repository Actions
   secret `CI_GOVERNANCE_READ_TOKEN` so `.github/workflows/ci-governance.yml` audits both workflows
   and the `main-ci-gate` ruleset daily.
3. **Run a smoke test of `test.yml` on `main`**:
   ```bash
   gh workflow run test.yml --ref main
   ```
   Confirm all 5 upstream jobs (`core`, `core-integration`, `android`, `push-relay`, and
   `push-relay-docker`) and `CI Gate` succeed.
   - **Note on `VerifyNativeCoreTask` (`core-bridge/build.gradle.kts`)**: Debug CI builds run
     `:app:assembleDebug` without `core-bridge/src/main/jniLibs/arm64-v8a/libmail_ffi.so`
     (which is gitignored). If the `android` job fails in `:core-bridge:verifyDebugNativeCore`
     because `VerifyNativeCoreTask` expects `libmail_ffi.so` on debug builds, apply the
     `VerifyNativeCoreTask` debug build fix in `core-bridge/build.gradle.kts` rather than disabling
     `test.yml`.
4. **Triage `plumber.yml` if prior failures recur**:
   Inspect the latest `Plumber` workflow run on `main` or pull requests. If the failure previously
   observed in run `50601498597` recurs, diagnose and fix the underlying workflow/configuration
   issue rather than disabling `.github/workflows/plumber.yml`.
5. **Trigger fresh CI runs on open Dependabot PRs**:
   Open Dependabot pull requests created while workflows were disabled will not have `CI Gate`
   results until re-triggered. List all currently open Dependabot PRs dynamically and comment
   `@dependabot rebase` on each (or close and reopen the PR) so `Test` (`CI Gate`), `Security
   Checks`, and `Plumber` run and report status before merge:
   ```bash
   gh pr list --repo xihale/puremail --state open --author "app/dependabot" --json number,title
   ```
   To trigger a rebase on each open Dependabot PR:
   ```bash
   for pr in $(gh pr list --repo xihale/puremail --state open --author "app/dependabot" --json number --jq '.[].number'); do
     gh pr comment "$pr" --repo xihale/puremail --body "@dependabot rebase"
   done
   ```

---

## Commits

Use [Conventional Commits](https://www.conventionalcommits.org):

```
feat: show the unread count on the app icon
fix: keep the draft when the SMTP server refuses the message
perf: batch flag updates during sync
docs: explain the test server
```

Use `feat:` for new features, `fix:` for bug fixes, `perf:` for performance improvements, and `!`
or `BREAKING CHANGE:` for breaking changes.

---

## Pull requests

1. Branch from `main` (`feat/<name>`, `fix/<name>`) and open the pull request against `main`.
2. Verify Cargo, Gradle, Go (if `push-relay/` changed), and `pre-commit` checks pass locally, and
   ensure the required `CI Gate` check passes on the pull request.
3. Say which Android device or emulator you tested on for runtime/UI changes, not only unit tests.
4. Explain what changed and why; link the issue (`Closes #123`).
5. Say so when you add a native dependency or change `core/`: reviewers need to rebuild with
   `./tools/build-core-android.sh`.
6. Do not commit built native libraries (`core-bridge/src/main/jniLibs/`), keystores (`*.jks`,
   `*.keystore`), certificates, or credentials.

---

## Community guidelines

- Be respectful and inclusive to all contributors.
- Ask early when unsure: a question beats a large rewrite.

By contributing, you agree that your contributions are licensed under the
[GNU Affero General Public License v3.0](../LICENSE).
