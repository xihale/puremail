<br />
<div align="center">

# PureMail

**An open-source Android-native email client (`top.xihale.puremail` · `v0.0.1-beta.1`) built with Kotlin, Jetpack Compose, Material 3 Expressive, and a Rust IMAP/SMTP core — with zero middle servers.**

[![Status: WIP](https://img.shields.io/badge/Status-WIP-orange)](#overview)
[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue)](https://www.gnu.org/licenses/agpl-3.0)
[![Version](https://img.shields.io/badge/Version-0.0.1--beta.1-109BE6)](#overview)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203%20Expressive-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![Rust](https://img.shields.io/badge/Core-Rust-B7410E?logo=rust&logoColor=white)](https://www.rust-lang.org)
[![Protocols](https://img.shields.io/badge/Protocols-IMAP%20%7C%20SMTP-4A90D9)](https://www.rfc-editor.org/rfc/rfc9051)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(arm64--v8a)-3DDC84?logo=android&logoColor=white)](#build)

</div>

> [!WARNING]
> **Work in Progress (WIP):** PureMail is currently under active development. Features, APIs, and UI may change frequently, and you may encounter rough edges or incomplete functionality. Use with caution.

---

## Overview

**PureMail** (`top.xihale.puremail`, `v0.0.1-beta.1`) is a pure Android-native email client derived from [OpenMailbox](https://github.com/SoluceTechnologies/openmailbox) under **GNU AGPL-3.0-only**. It pairs a Rust IMAP/SMTP/MIME/SQLite engine (`core/`, 8 crates) bridged via **UniFFI + JNA** with a 100% native **Jetpack Compose** and **Material 3 Expressive** interface.

**Direct IMAP & SMTP, zero middle servers:** your messages and credentials only travel between your Android device and your mail providers. Secrets are encrypted on-device with Android Keystore (`AES/GCM/NoPadding`).

---

## Features

- **Unified & Per-Account Mailboxes**: `ModalNavigationDrawer` with collapsible per-account folder trees, unread counters, and sync status.
- **Material 3 Expressive Inbox**: Docked `SearchBar`, connected `ButtonGroup` category tabs (Primary, Transactions, Updates, Promotions), `PullToRefreshBox` with morphing `LoadingIndicator`, configurable swipe gestures with Undo, multi-select `HorizontalFloatingToolbar`, and `ExtendedFloatingActionButton`.
- **OTP Auto-Extraction**: Automatic detection and one-tap copy of verification codes / OTPs from incoming emails.
- **Offline Full-Text Search & Filters**: Local SQLite FTS5 search plus a filter grid (Unread, Flagged, To Me, Cc Me, Attachments, Accounts).
- **Safe & Fast Thread Reader**: Collapsible message cards, HTML/CSS sanitization powered by standard `ammonia`, `cssparser`, and `html5ever` crates, sandboxed `WebView` rendering, remote-image privacy banner, one-tap unsubscribe, calendar `.ics` preview cards, `SplitButtonLayout` (Reply / Reply All / Forward), reminders, `.eml` file viewer, and attachment preview/share via `FileProvider`.
- **Security & Privacy**: Biometric app lock, Android Keystore secret encryption, and encrypted `.ombak` backup & restore for accounts and settings.
- **Compose & Accounts**: Chrome Custom Tabs OAuth (`puremail://oauth`, `top.xihale.puremail:/oauth2redirect`, `top.xihale.puremail:/oauth`) for Google, Microsoft, and OAuth-enabled IMAP servers, manual IMAP/SMTP setup with auto-discovery & connection test, `mailto:` and Android Share (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) support, recipient chips + autocomplete, attachments, and per-account signatures & send-as aliases.
- **Background Push & Notifications**: Native `PushService` (IMAP IDLE foreground service), `WorkManager` periodic sync, and actionable notifications (Mark Read, Archive, Reply).
- **Android Performance & Packaging**: `arm64-v8a` only with 16 KB page-size alignment, startup and rendering optimizations, and R8 full-mode shrinking.

---

## Architecture

| Path | Content |
| --- | --- |
| `core/` | Rust mail workspace (8 crates: `mail-auth`, `mail-ffi`, `mail-mime`, `mail-model`, `mail-store`, `mail-sync`, `proto-imap`, `proto-smtp`) |
| `core-bridge/` | Android library module hosting compiled `arm64-v8a` `.so` (16 KB aligned), UniFFI Kotlin bindings (`uniffi.mail_ffi`), `MailCoreGateway`, `NativeMailCoreGateway`, and `FakeMailCoreGateway` |
| `app/` | Pure Android Jetpack Compose + Material 3 Expressive application (`top.xihale.puremail`) |
| `tools/` | `build-core-android.sh` (NDK cross-compile + UniFFI Kotlin generation) and local Docker test mail servers (`tools/mail-server/`) |

---

## Build

### Requirements

- JDK 21 & Android SDK (`minSdk = 26`, `targetSdk = 37`, NDK 27 for rebuilding Rust `.so`)
- Rust toolchain via `rustup` (`core/rust-toolchain.toml` pins Android `arm64-v8a` target `aarch64-linux-android`)

### Build & Test

```bash
# 1. (Optional, only after changes in core/) Build stripped release arm64-v8a Rust JNI library & UniFFI Kotlin bindings
#    Auto-uses sccache when installed and skips redundant host uniffi-bindgen rebuilds when bindings are up to date
#    (pass --skip-bindgen or --force-bindgen to override).
./tools/build-core-android.sh

# 2. Run Rust workspace unit tests
cargo +1.98.1 test --manifest-path core/Cargo.toml --workspace --exclude mail-ffi

# 3. Build debug & size-optimized release APKs (R8 full mode + optimized resource shrinking, arm64-v8a only)
./gradlew assembleDebug assembleRelease testDebugUnitTest
```

### Local Test Server

See `tools/mail-server/` for running a local GreenMail / Stalwart Docker mail server for end-to-end IMAP/SMTP testing.

---

## Acknowledgements (致谢)

PureMail is built upon and modified from **[OpenMailbox](https://github.com/SoluceTechnologies/openmailbox)** ([openmailbox.eu](https://openmailbox.eu)), created by **Charles Gauthereau** and **Soluce Technologies**. Sincere thanks to the upstream authors for building and open-sourcing the Rust mail engine and architecture that made PureMail possible.

- **Upstream Copyright**: `Copyright (C) Charles Gauthereau & Soluce Technologies`
- **Modification Notice (2026-12-16)**: Modified by `xihale` into PureMail (`top.xihale.puremail`, `v0.0.1-beta.1`) — an Android-only Jetpack Compose + Material 3 Expressive rewrite removing iOS/React Native, targeting `arm64-v8a` with 16 KB page alignment, adding `.ombak` encrypted backup, biometric app lock, OTP auto-extraction, standard `ammonia`/`cssparser`/`html5ever` sanitization, and startup/rendering optimizations. See [NOTICE](NOTICE) for full details.

---

## License

PureMail is free software licensed strictly under **GNU AGPL-3.0-only** (`GNU Affero General Public License v3.0 only`).

- Full license text: [LICENSE](LICENSE) (and [core/LICENSE](core/LICENSE))
- Copyright, upstream attribution, and modification notice: [NOTICE](NOTICE)
