# puremail-pushd — Self-Hosted Multi-User Push Relay

Lightweight, self-hosted, multi-user Go push relay for **PureMail** with real `go-imap/v2` IMAP IDLE watchers and AES-256-GCM encrypted state persistence.

PureMail does **not** operate or bundle any official push notification server or Google/FCM SDK.
Deploy `puremail-pushd` on your own server behind HTTPS (e.g. Caddy or Nginx) and pair it with a
[UnifiedPush](https://unifiedpush.org/) distributor such as **ntfy**, **Sunup**, or **NextPush**.

## Features

- **Multi-user isolation**: Configure `AUTH_TOKENS=alice:tok1,bob:tok2` (or single-user `AUTH_TOKEN=tok` mapped to `default`). Devices, IMAP accounts, and watchers are strictly isolated per user.
- **Encrypted persistence**: Set `STATE_ENCRYPTION_KEY` (64-hex AES-256 key) and `STATE_FILE` (default `/data/state.enc`) to persist devices & synced IMAP accounts encrypted with AES-256-GCM.
- **Real IMAP IDLE (read-only)**: Uses `github.com/emersion/go-imap/v2` over TLS/STARTTLS (`EXAMINE` read-only mode so `\Seen` flags are never mutated) with host-aware IDLE refresh + `STATUS` check (`10m` default for standard RFC 2177 hosts, `30s` for QQ Mail `qq.com`/`foxmail.com` and any configured short-refresh hosts; configurable via `IMAP_IDLE_REFRESH`, `IMAP_SHORT_IDLE_REFRESH`, and `IMAP_SHORT_IDLE_HOSTS`) and exponential backoff (`2s..60s`). Plaintext IMAP (`none`) is disallowed.
- **Optional SOCKS5 / HTTP CONNECT Proxy**: Set `IMAP_PROXY=socks5h://127.0.0.1:7890` (or `http://...`) plus optional `IMAP_PROXY_HOSTS=gmail.com,googlemail.com` and `IMAP_NO_PROXY=qq.com` to selectively proxy overseas IMAP servers while keeping domestic servers direct (zero extra Go dependencies; target hostnames are locally resolved and SSRF-validated before dialing the proxy).
- **Content-free wake-up payloads**: Only `{"account_id":"...","mailbox":"INBOX","uid":0,"ts":...}` is sent over UnifiedPush — never email subjects, senders, or bodies.

## Security & Threat Model

`puremail-pushd` is **not** a zero-knowledge relay: to maintain persistent IMAP IDLE sessions on your behalf, the server holds your IMAP credentials in memory and (when persistence is enabled) in an AES-256-GCM encrypted state file whose decryption key (`STATE_ENCRYPTION_KEY`) is present on the same host.

- **Compromised-server threat model**: Anyone with root/shell access to the host running `puremail-pushd` (or access to both `STATE_FILE` and `STATE_ENCRYPTION_KEY`) can recover synced IMAP credentials. Deploy `puremail-pushd` **only on a trusted self-hosted machine** that you control.
- **Credential hygiene**: Prefer **app-specific passwords** or **XOAUTH2** tokens over primary account passwords, and generate strong random secrets (`openssl rand -hex 32`) for `AUTH_TOKENS` and `STATE_ENCRYPTION_KEY`.
- **Transport security**: `puremail-pushd` binds to `127.0.0.1:8080` by default and refuses to listen on non-loopback interfaces without `TLS_CERT_FILE`/`TLS_KEY_FILE` (unless `ALLOW_INSECURE_HTTP=true` is explicitly set for a trusted local reverse proxy). Always terminate HTTPS via Caddy/Nginx or direct TLS before exposing the relay to the internet.

## Quick Start

```bash
cd push-relay
AUTH_TOKENS="alice:$(openssl rand -hex 32)" \
STATE_ENCRYPTION_KEY="$(openssl rand -hex 32)" \
STATE_FILE="/tmp/puremail-state.enc" \
LISTEN_ADDR="127.0.0.1:8080" \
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
