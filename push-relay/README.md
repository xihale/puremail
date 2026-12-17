# puremail-pushd — Self-Hosted Multi-User Push Relay

Lightweight, self-hosted, multi-user Go push relay for **PureMail** with real `go-imap/v2` IMAP IDLE watchers and AES-256-GCM encrypted state persistence.

PureMail does **not** operate or bundle any official push notification server or Google/FCM SDK.
Deploy `puremail-pushd` on your own server behind HTTPS (e.g. Caddy or Nginx) and pair it with a
[UnifiedPush](https://unifiedpush.org/) distributor such as **ntfy**, **Sunup**, or **NextPush**.

## Features

- **Multi-user isolation**: Configure `AUTH_TOKENS=alice:tok1,bob:tok2` (or single-user `AUTH_TOKEN=tok` mapped to `default`). Devices, IMAP accounts, and watchers are strictly isolated per user.
- **Encrypted persistence**: Set `STATE_ENCRYPTION_KEY` (64-hex AES-256 key) and `STATE_FILE` (default `/data/state.enc`) to persist devices & synced IMAP accounts encrypted with AES-256-GCM.
- **Real IMAP IDLE**: Uses `github.com/emersion/go-imap/v2` (`DialTLS` / `DialStartTLS`) with 30-second IDLE refresh + `STATUS` check and exponential backoff (`2s..60s`).
- **Optional SOCKS5 / HTTP CONNECT Proxy**: Set `IMAP_PROXY=socks5h://127.0.0.1:7890` (or `http://...`) plus optional `IMAP_PROXY_HOSTS=gmail.com,googlemail.com` and `IMAP_NO_PROXY=qq.com` to selectively proxy overseas IMAP servers while keeping domestic servers direct (zero extra Go dependencies).
- **Zero-knowledge wake-up**: Only `{"account_id":"...","mailbox":"INBOX","uid":0,"ts":...}` is sent over UnifiedPush — never email subjects, senders, or bodies.

## Quick Start

```bash
cd push-relay
AUTH_TOKENS="alice:$(openssl rand -hex 16)" \
STATE_ENCRYPTION_KEY="$(openssl rand -hex 32)" \
STATE_FILE="/tmp/puremail-state.enc" \
LISTEN_ADDR=":8080" \
go run ./cmd/puremail-pushd
```

## HTTP API

All endpoints require `Authorization: Bearer <token>`:

- `GET /healthz` — returns `{"status":"ok","service":"puremail-pushd","user":"...","registered_devices":N,"active_watchers":M}`
- `POST /v1/devices/register` — `{"endpoint":"https://...","mode":"unified_push"}`
- `POST /v1/devices/unregister` — `{"endpoint":"https://..."}`
- `POST /v1/accounts/sync` — `{"accounts":[{"id":"...","email":"...","imap_host":"...","imap_port":993,"imap_tls":"tls","username":"...","password":"..."}]}`
- `DELETE /v1/accounts` — removes all caller accounts and stops IDLE watchers

## License

Licensed under **AGPL-3.0-only** (`SPDX-License-Identifier: AGPL-3.0-only`).
