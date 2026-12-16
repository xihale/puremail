# puremail-pushd — Self-Hosted Push Relay Skeleton

Lightweight, zero-dependency Go push relay skeleton for **PureMail**.

PureMail does **not** operate or bundle any official push notification server or Google/FCM SDK.
If you want instant push wake-ups without keeping an IMAP IDLE foreground service open on Android,
deploy this relay on your own server behind HTTPS (e.g., Caddy or Nginx) and pair it with a
[UnifiedPush](https://unifiedpush.org/) distributor such as **ntfy**, **Sunup**, or **NextPush**.

## Architecture (Zero-Knowledge Wake-Up)

1. `puremail-pushd` watches your IMAP inbox (via `internal/imap.AccountWatcher`, ready for `go-imap/v2` IDLE).
2. On new mail, it sends a tiny JSON wake-up payload containing **only** routing metadata:
   ```json
   {"account_id":"<id>","mailbox":"INBOX","uid":123,"ts":1765900000}
   ```
   No email subjects, senders, or bodies ever pass through the push transport.
3. PureMail's `UnifiedPushReceiver` receives the wake-up and triggers `SyncWorker` to fetch the
   message directly from your IMAP server.

## Quick Start

### Run with Go (Go 1.23+, zero external dependencies)

```bash
cd push-relay
AUTH_TOKEN="replace-with-strong-random-token" LISTEN_ADDR=":8080" go run ./cmd/puremail-pushd
```

### Run with Docker

```bash
cd push-relay
docker build -t puremail-pushd .
docker run -d --name puremail-pushd \
  -p 8080:8080 \
  -e AUTH_TOKEN="replace-with-strong-random-token" \
  puremail-pushd
```

### Connect from PureMail Android

1. Expose `puremail-pushd` over HTTPS (e.g. `https://push.example.com`).
2. In PureMail, open **Settings → Push Relay (Self-Hosted)** (设置 → 自建推送中转).
3. Enter your Relay Server URL and `AUTH_TOKEN`, tap **Test Connection**, and **Save**.

## HTTP API

All endpoints require `Authorization: Bearer <AUTH_TOKEN>` when `AUTH_TOKEN` is set:

- `GET /healthz` — health check & registered device count
- `POST /v1/devices/register` — `{"endpoint":"https://...","mode":"unified_push"}`
- `POST /v1/devices/unregister` — `{"endpoint":"https://..."}`

## License

Licensed under **AGPL-3.0-only** (`SPDX-License-Identifier: AGPL-3.0-only`).
