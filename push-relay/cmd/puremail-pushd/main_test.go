// SPDX-License-Identifier: AGPL-3.0-only
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/xihale/puremail-push-relay/internal/imap"
	"github.com/xihale/puremail-push-relay/internal/relay"
	"github.com/xihale/puremail-push-relay/internal/store"
)

type fakeWatcher struct{}

func (fakeWatcher) Watch(ctx context.Context, _ imap.AccountSpec, _ imap.WakeupHandler) error {
	<-ctx.Done()
	return nil
}

func TestMultiUserIsolationAndPersistence(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	statePath := filepath.Join(t.TempDir(), "state.enc")
	encKey := strings.Repeat("12", 32)
	encStore, err := store.NewEncryptedStore(statePath, encKey)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "tok-legacy")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &relay.FCMProvider{})
	h := s.routes()

	// 1. Unauthorized healthz
	req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 without token, got %d", rec.Code)
	}

	// 2. Alice registers a device & syncs 1 account
	regBody := bytes.NewBufferString(`{"endpoint":"https://ntfy.example/alice","mode":"unified_push"}`)
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/register", regBody)
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on alice register, got %d", rec.Code)
	}

	syncBody := bytes.NewBufferString(`{"accounts":[{"id":"acc-a1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a@ex.com","password":"pw"}]}`)
	req = httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", syncBody)
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on alice sync, got %d (%s)", rec.Code, rec.Body.String())
	}

	// 3. Alice's /healthz sees 1 device + 1 watcher; Bob sees 0 devices + 0 watchers
	checkHealth := func(tok, expectedUser string, expectedDev, expectedWatch int) {
		t.Helper()
		req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
		req.Header.Set("Authorization", "Bearer "+tok)
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("healthz %s: status %d", expectedUser, rec.Code)
		}
		var payload struct {
			User              string `json:"user"`
			RegisteredDevices int    `json:"registered_devices"`
			ActiveWatchers    int    `json:"active_watchers"`
		}
		if err := json.Unmarshal(rec.Body.Bytes(), &payload); err != nil {
			t.Fatalf("decode healthz: %v", err)
		}
		if payload.User != expectedUser || payload.RegisteredDevices != expectedDev || payload.ActiveWatchers != expectedWatch {
			t.Fatalf("healthz mismatch for %s: got %+v", expectedUser, payload)
		}
	}

	checkHealth("tok-alice", "alice", 1, 1)
	checkHealth("tok-bob", "bob", 0, 0)
	checkHealth("tok-legacy", "default", 0, 0)

	// 4. Reload encrypted state in a fresh server instance -> Alice's device & watcher resume
	s2 := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &relay.FCMProvider{})
	if err := s2.loadAndResume(); err != nil {
		t.Fatalf("loadAndResume: %v", err)
	}
	if s2.watchers.ActiveCount("alice") != 1 {
		t.Fatalf("expected 1 resumed watcher for alice, got %d", s2.watchers.ActiveCount("alice"))
	}

	// 5. Alice clears accounts via DELETE /v1/accounts
	req = httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	s2.routes().ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on DELETE /v1/accounts, got %d", rec.Code)
	}
	if s2.watchers.ActiveCount("alice") != 0 {
		t.Fatalf("expected 0 watchers after DELETE /v1/accounts, got %d", s2.watchers.ActiveCount("alice"))
	}
}

type countingProvider struct {
	sent atomic.Int32
}

func (*countingProvider) Name() string { return "counting" }

func (c *countingProvider) Send(_ context.Context, _ string, _ relay.WakeupPayload) error {
	c.sent.Add(1)
	return nil
}

func TestHardeningRedactionValidationCapsHeadersAndDebounce(t *testing.T) {
	// 1. Endpoint URL redaction & validation
	if got := redactEndpointURL("https://up.xeed.ink/upQLF1A6ml16vE?up=1"); got != "https://up.xeed.ink/up…vE" {
		t.Fatalf("unexpected redacted URL: %q", got)
	}
	if validateEndpointURL("http://insecure.example/up") {
		t.Fatal("expected http:// endpoint to be rejected")
	}
	if !validateEndpointURL("https://up.xeed.ink/up123456") {
		t.Fatal("expected https:// endpoint to be accepted")
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	provider := &countingProvider{}
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 80 * time.Millisecond
	h := s.routes()

	// 2. Security headers on JSON responses + rejecting non-HTTPS endpoint
	req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(`{"endpoint":"http://evil.local/up"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for http:// endpoint, got %d", rec.Code)
	}
	if rec.Header().Get("X-Content-Type-Options") != "nosniff" {
		t.Fatalf("missing nosniff header")
	}
	if rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("missing no-store header")
	}

	// 3. Per-user device cap (20 max)
	for i := 0; i < maxDevicesPerUser; i++ {
		body := fmt.Sprintf(`{"endpoint":"https://up.xeed.ink/dev%02d"}`, i)
		req = httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(body))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec = httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("register #%d failed: %d", i, rec.Code)
		}
	}
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(`{"endpoint":"https://up.xeed.ink/overflow"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 when exceeding max devices, got %d", rec.Code)
	}

	// 4. Per-account wakeup debounce coalesces rapid bursts
	payload := relay.WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX"}
	if err := s.dispatchWakeup(ctx, "alice", payload); err != nil {
		t.Fatalf("first wakeup: %v", err)
	}
	firstCount := provider.sent.Load()
	if err := s.dispatchWakeup(ctx, "alice", payload); err != nil {
		t.Fatalf("debounced wakeup: %v", err)
	}
	if provider.sent.Load() != firstCount {
		t.Fatalf("expected second burst wakeup to be debounced")
	}
	time.Sleep(100 * time.Millisecond)
	if err := s.dispatchWakeup(ctx, "alice", payload); err != nil {
		t.Fatalf("post-debounce wakeup: %v", err)
	}
	if provider.sent.Load() != firstCount*2 {
		t.Fatalf("expected post-debounce wakeup to fire")
	}
}
