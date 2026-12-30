# AGENTS.md

Instructions for coding agents working in **PureMail** (`top.xihale.puremail`), an Android-native
email client built with Kotlin/Jetpack Compose (`app/`, `core-bridge/`), a Rust IMAP/SMTP/MIME/SQLite
engine (`core/`), and an optional self-hosted Go push relay (`push-relay/`).

## Repository Layout

- `core/` — Rust workspace (8 crates: `mail-auth`, `mail-ffi`, `mail-mime`, `mail-model`,
  `mail-store`, `mail-sync`, `proto-imap`, `proto-smtp`).
- `core-bridge/` — Android library module hosting `arm64-v8a` JNI `.so`, generated UniFFI Kotlin
  bindings (`core-bridge/src/main/java/uniffi/mail_ffi/`), `MailCoreGateway`,
  `NativeMailCoreGateway`, and `FakeMailCoreGateway`.
- `app/` — Android Jetpack Compose + Material 3 Expressive application.
- `push-relay/` — Self-hosted Go push relay (`puremail-pushd`).
- `tools/` — `./tools/build-core-android.sh` (NDK cross-compile + UniFFI bindgen) and local Docker
  test mail servers (`tools/mail-server/`, driven by `justfile`).

## Pinned Toolchains & Configs

- **Rust**: `core/rust-toolchain.toml` pins channel `1.98.1`, components `rustfmt` and `clippy`, and
  target `aarch64-linux-android`.
- **Android / JVM**: `README.md` specifies JDK 21, Android SDK (`minSdk = 26`, `targetSdk = 36`),
  and NDK 27 (required when running `./tools/build-core-android.sh`).
- **Go**: `push-relay/go.mod` specifies Go `1.27`.
- **Pre-commit**: `.pre-commit-config.yaml` pins `gitleaks` `v8.24.2` (matching
  `.github/workflows/security.yml`) plus local Rust (`rustfmt`, `clippy`), Kotlin (`spotlessCheck`),
  and Go (`gofmt`, `go vet`) format/lint hooks.

## Local CI Verification Commands

Run the native formatting, linting, and testing commands matching `.github/workflows/test.yml`,
`.pre-commit-config.yaml`, and the modified subsystems before committing, opening a pull request, or
finishing:

### Rust (`core/`)

```bash
cd core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked
```

Verify UniFFI Kotlin binding freshness (host-only, no Android NDK required):

```bash
cd core
cargo build --locked -p mail-ffi --lib --bin uniffi-bindgen --features bindgen-cli
tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT
./target/debug/uniffi-bindgen generate \
  --library target/debug/libmail_ffi.so \
  --language kotlin \
  --out-dir "$tmp_dir"
diff -u ../core-bridge/src/main/java/uniffi/mail_ffi/mail_ffi.kt "$tmp_dir/uniffi/mail_ffi/mail_ffi.kt"
```

To auto-format Rust code before re-running checks:

```bash
cd core && cargo fmt --all
```

Host workspace tests excluding mail-ffi (README.md):

```bash
cargo +1.98.1 test --manifest-path core/Cargo.toml --workspace --exclude mail-ffi
```

### Android (repository root)

```bash
./gradlew spotlessCheck :app:lintDebug :core-bridge:lintDebug
./gradlew testDebugUnitTest
```

To auto-format Kotlin and Gradle Kotlin DSL files before re-running checks:

```bash
./gradlew spotlessApply
```

To build debug and release APKs:

```bash
./gradlew assembleDebug assembleRelease testDebugUnitTest
```

Notes:
- `spotlessCheck` enforces ktlint formatting (configured via `.editorconfig`, aligned with
  `kotlin.code.style=official`) across `app/`, `core-bridge/`, and root Gradle scripts while
  excluding `core-bridge/src/main/java/uniffi/**`.
- `:app:lintDebug` and `:core-bridge:lintDebug` run with `abortOnError = true`,
  `warningsAsErrors = true`, and `checkTestSources = true`, so any new Android Lint warning fails
  the build.
- JVM unit tests and debug APK builds use the committed UniFFI Kotlin bindings in
  `core-bridge/src/main/java/uniffi/mail_ffi/mail_ffi.kt` and do not require Android NDK
  cross-compilation (`tools/build-core-android.sh`), because `core-bridge/src/main/jniLibs/` is
  gitignored.
- Do not invoke `*Release*` Gradle tasks in CI or unsigned environments; `app/build.gradle.kts`
  fails release tasks when signing secrets are not configured.
- `app/build.gradle.kts` accepts optional `-PpuremailVersionName=<version>` and
  `-PpuremailVersionCode=<positive-int>` Gradle properties (falling back to the checked-in defaults
  when omitted, and failing at configuration time on blank `puremailVersionName` or non-positive /
  non-integer / `>= 2100000000` `puremailVersionCode`).
- To verify tagged release version derivation and APK manifest metadata locally:

```bash
RELEASE_TAG=v0.0.1-beta.1 ./tools/release-version.sh
./gradlew :app:assembleDebug -PpuremailVersionName=0.0.1-beta.2 -PpuremailVersionCode=1202
"$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)/aapt2" \
  dump badging app/build/outputs/apk/debug/app-debug.apk | grep '^package: '
```

- Preserve `app/lint.xml` and `core-bridge/lint.xml` (generated UniFFI `NewApi` ignore rule).
- In memory-constrained environments (such as GitHub-hosted runners), override the default heaps
  from `gradle.properties`:

```bash
./gradlew :core-bridge:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :core-bridge:lintDebug \
  -Dorg.gradle.jvmargs="-Xmx4096m -XX:MaxMetaspaceSize=1024m -XX:+UseParallelGC -Dfile.encoding=UTF-8" \
  -Pkotlin.daemon.jvmargs="-Xmx2048m -XX:+UseParallelGC"
```

### Go (`push-relay/`)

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

### Pre-commit / Security Scanning (repository root)

```bash
pre-commit run --all-files
trivy fs --severity CRITICAL,HIGH --ignore-unfixed --exit-code 1 .
```

### Required CI Status Check (`CI Gate`)

The `main` branch ruleset is declaratively defined in `.github/rulesets/main-ci-gate.json` and
requires the single **`CI Gate`** status check (`ci-gate` in `.github/workflows/test.yml`, GitHub
Actions integration) to pass before merge, while blocking force pushes and branch deletion.
`ci-gate` runs with `if: always()`, depends on all CI jobs in `.github/workflows/test.yml` (`core`,
`core-integration`, `android`, `push-relay`, `push-relay-docker`), and fails if any upstream job does
not conclude with `success`.

- Audit workflow and ruleset governance in read-only mode with
  `./tools/configure-github-ci.sh --check` (or `--repo OWNER/REPO`), audit workflow activation only
  without calling the rulesets endpoint with
  `./tools/configure-github-ci.sh --check --workflows-only` (requires only `actions: read`), and
  idempotently re-enable disabled workflows and upsert the ruleset with
  `./tools/configure-github-ci.sh --apply`.
- `.github/workflows/ci-governance.yml` runs on a daily `schedule` and `workflow_dispatch` on
  `main` with least-privilege read-only permissions (`contents: read` at workflow level;
  `contents: read` and `actions: read` at job level). It uses an optional read-only fine-grained
  secret `CI_GOVERNANCE_READ_TOKEN` (`actions: read`, `administration: read`) to run full workflow
  and ruleset checks; when unset, it falls back to `GITHUB_TOKEN` with `--workflows-only` and emits
  a warning that ruleset checks require `CI_GOVERNANCE_READ_TOKEN`. Never grant write permissions
  or store an admin write token in GitHub Actions secrets.
- Enabling GitHub Actions workflows and creating or updating repository rulesets require repository
  admin privileges (`actions: write` and `administration: write`) outside git; git commits alone
  cannot activate workflows or rulesets.
- Do not add `.github/workflows/ci-governance.yml` or require
  `./tools/configure-github-ci.sh --check` inside pull request triggers or `main-ci-gate` required
  status checks, because the default `GITHUB_TOKEN` lacks repository ruleset read permissions on
  some plans.
- Whenever you add, rename, or remove a job in `.github/workflows/test.yml`, update `ci-gate`'s
  `needs` list and result check in the same pull request so `CI Gate` stays in sync without
  requiring manual GitHub ruleset changes.
- Do not add fork-conditional or external score-push jobs (such as `secrets-gitleaks` in
  `.github/workflows/security.yml` or `plumber` in `.github/workflows/plumber.yml`) to the `main`
  required status checks, as fork pull requests or external checks could permanently block merges.

## Rebuilding the Rust Core & Local Mail Server Tests

After editing `core/`, rebuild the `arm64-v8a` JNI library and UniFFI Kotlin bindings:

```bash
./tools/build-core-android.sh
```

Supported flags in `tools/build-core-android.sh`: `--release` (default), `--debug`, `--test-ca`,
`--skip-bindgen`, `--force-bindgen`, `--nightly-build-std`.

For local integration testing against Docker GreenMail (`just greenmail`):

```bash
just greenmail
./tools/build-core-android.sh --debug --test-ca
```

- `--test-ca` reads `OPENMAILBOX_TEST_CA` (defaulting to `tools/mail-server/.certificates/ca.pem`).
- Because `proto-imap`, `proto-smtp`, and `mail-auth` reject `test-ca` in release builds via
  `compile_error!`, combine `--test-ca` with `--debug`.
- **Never ship or release a `--test-ca` build.**

To run the ignored `mail-sync` GreenMail integration tests (matching the GreenMail leg of the `core-integration` matrix CI job):

```bash
docker compose config -q
tools/mail-server/mail-server.sh start # or: just greenmail
cd core
OPENMAILBOX_TEST_CA="$(cat ../tools/mail-server/.certificates/ca.pem)" \
  cargo test -p mail-sync --test greenmail --features test-ca --locked -- --ignored
```

To run the ignored `mail-sync` Stalwart integration tests (matching the Stalwart leg of the `core-integration` matrix CI job):

```bash
docker compose --profile oauth config -q
tools/mail-server/mail-server.sh oauth # or: just stalwart
cd core
OPENMAILBOX_TEST_CA="$(cat ../tools/mail-server/.certificates/ca.pem)" \
  cargo test -p mail-sync --test stalwart --features test-ca --locked -- --ignored
```

Stop the container afterward with `tools/mail-server/mail-server.sh stop` (or `just stop`).

## Guardrails

- Do not hand-edit generated UniFFI bindings under `core-bridge/src/main/java/uniffi/mail_ffi/`.
- Do not commit `core-bridge/src/main/jniLibs/`, keystores (`*.jks`, `*.keystore`), `.env`, or
  secrets.
- Follow Conventional Commits (`feat:`, `fix:`, `perf:`, `docs:`, etc.) and preserve the
  `AGPL-3.0-only` license headers/notices.
