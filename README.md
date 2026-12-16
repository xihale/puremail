<br />
<div align="center">

# OpenMailbox — Android Native (Material 3 Expressive)

**An open-source Android mail client built with Kotlin, Jetpack Compose, Material 3 Expressive, and a Rust IMAP/SMTP core — with zero middle servers.**

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue)](https://www.gnu.org/licenses/agpl-3.0)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203%20Expressive-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![Rust](https://img.shields.io/badge/Core-Rust-B7410E?logo=rust&logoColor=white)](https://www.rust-lang.org)
[![Protocols](https://img.shields.io/badge/Protocols-IMAP%20%7C%20SMTP-4A90D9)](https://www.rfc-editor.org/rfc/rfc9051)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white)](#build)

</div>

---

## Overview

This repository is a **pure Android-native** fork of [SoluceTechnologies/openmailbox](https://github.com/SoluceTechnologies/openmailbox) (`AGPL-3.0-only`). It preserves the complete Rust mail engine (`core/`, 8 crates: IMAP, SMTP, MIME, OAuth, SQLite + FTS5, Sync) bridged directly to Kotlin via **UniFFI + JNA**, and replaces the cross-platform frontend with 100% native **Jetpack Compose** and **Material 3 Expressive** (`material3:1.5.0`, Dynamic Color with Cerulean `#109BE6` fallback, `MotionScheme.expressive()`).

**Direct IMAP & SMTP, zero middle servers:** your messages and credentials only travel between your Android device and your mail providers. Secrets are encrypted on-device with Android Keystore (`AES/GCM/NoPadding`).

---

## Features

- **Unified & Per-Account Mailboxes**: `ModalNavigationDrawer` with collapsible per-account folder trees, unread counters, and sync status.
- **Material 3 Expressive Inbox**: Docked `SearchBar`, connected `ButtonGroup` category tabs (Primary, Transactions, Updates, Promotions), `PullToRefreshBox` with morphing `LoadingIndicator`, configurable swipe gestures with 5-second Undo, multi-select `HorizontalFloatingToolbar`, and `ExtendedFloatingActionButton`.
- **Offline Full-Text Search & Filters**: Local SQLite FTS5 search plus a `ModalBottomSheet` filter grid (Unread, Flagged, To Me, Cc Me, Attachments, Accounts).
- **Rich Thread Reader**: Collapsible message cards, sandboxed `WebView` HTML reader, remote-image privacy banner, one-tap unsubscribe, calendar `.ics` preview cards, `SplitButtonLayout` (Reply / Reply All / Forward), reminders, `.eml` file viewer, and attachment preview/share via `FileProvider`.
- **Compose & Accounts**: Chrome Custom Tabs OAuth (Google, Microsoft, OAuth-enabled IMAP servers), manual IMAP/SMTP setup with auto-discovery & connection test, `mailto:` and Android Share (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) support, recipient chips + autocomplete, attachments, and per-account signatures & send-as aliases.
- **Background Push & Notifications**: Native `PushService` (IMAP IDLE foreground service), `WorkManager` periodic sync, and actionable notifications (Mark Read, Archive, Reply).

---

## Architecture

| Path | Content |
| --- | --- |
| `core/` | Upstream Rust workspace (8 crates: `mail-auth`, `mail-ffi`, `mail-mime`, `mail-model`, `mail-store`, `mail-sync`, `proto-imap`, `proto-smtp`) |
| `core-bridge/` | Android library module hosting compiled Android `.so` (`arm64-v8a` only), UniFFI Kotlin bindings (`uniffi.mail_ffi`), `MailCoreGateway`, `NativeMailCoreGateway`, and `FakeMailCoreGateway` |
| `app/` | Pure Android Jetpack Compose + Material 3 Expressive app (`data/`, `push/`, `theme/`, `ui/components/`, `navigation/`, `feature/*`) |
| `tools/` | `build-core-android.sh` (NDK cross-compile + UniFFI Kotlin generation) and local Docker test mail servers (`tools/mail-server/`) |

---

## Build

### Requirements

- JDK 21 & Android SDK (`minSdk = 26`, `targetSdk = 36`, NDK 27 for rebuilding Rust `.so`)
- Rust toolchain via `rustup` (`core/rust-toolchain.toml` pins Android `arm64-v8a` target `aarch64-linux-android` only)

### Build & Test

```bash
# 1. (Optional, only after changes in core/) Build stripped release arm64-v8a Rust JNI library & UniFFI Kotlin bindings
#    Auto-uses sccache when installed and skips redundant host uniffi-bindgen rebuilds when bindings are up to date
#    (pass --skip-bindgen or --force-bindgen to override).
./tools/build-core-android.sh

# 2. Build debug & size-optimized release APKs (R8 full mode + optimized resource shrinking, arm64-v8a only)
#    Uses Gradle Build Cache, Parallel Configuration Cache, VFS watching, and parallel Kotlin codegen.
./gradlew assembleDebug assembleRelease testDebugUnitTest
```

### Local Test Server

See `tools/mail-server/` for running a local GreenMail / Stalwart Docker mail server for end-to-end IMAP/SMTP testing.

---

## License & Attribution

Licensed under **GNU AGPL-3.0-only** — see [LICENSE](LICENSE).  
Based on [OpenMailbox](https://openmailbox.eu) by Soluce Technologies (`SoluceTechnologies/openmailbox`).
