// SPDX-License-Identifier: AGPL-3.0-only
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"maps"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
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
	ctx := t.Context()

	statePath := filepath.Join(t.TempDir(), "state.enc")
	encKey := strings.Repeat("12", 32)
	encStore, err := store.NewEncryptedStore(statePath, encKey)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "tok-legacy")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})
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
	s2 := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})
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

	ctx := t.Context()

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
	if rec.Header().Get("Referrer-Policy") != "no-referrer" {
		t.Fatalf("missing Referrer-Policy header")
	}
	if rec.Header().Get("Content-Security-Policy") != "default-src 'none'" {
		t.Fatalf("missing Content-Security-Policy header")
	}

	// 3. Per-user device cap (20 max)
	for i := range maxDevicesPerUser {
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

func TestSSRFRejectionOnRegisterAndSyncAccounts(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	h := s.routes()

	for _, endpoint := range []string{
		"https://127.0.0.1/up",
		"https://[::1]/up",
		"https://169.254.169.254/latest/meta-data/",
		"https://10.0.0.1/up",
		"https://192.168.1.5/up",
		"https://localhost/up",
		"https://0.0.0.0/up",
		"https://224.0.0.1/up",
	} {
		body := fmt.Sprintf(`{"endpoint":%q}`, endpoint)
		req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(body))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusBadRequest {
			t.Errorf("expected 400 for SSRF endpoint %s, got %d", endpoint, rec.Code)
		}
	}

	for _, tc := range []struct {
		host string
		port int
	}{
		{"127.0.0.1", 993},
		{"::1", 993},
		{"169.254.169.254", 993},
		{"10.0.0.1", 993},
		{"localhost", 993},
		{"imap.example.com", 70000},
	} {
		body := fmt.Sprintf(`{"accounts":[{"id":"a1","email":"a@ex.com","imap_host":%q,"imap_port":%d,"imap_tls":"tls","username":"a","password":"pw"}]}`, tc.host, tc.port)
		req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(body))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusBadRequest {
			t.Errorf("expected 400 for SSRF IMAP %s:%d, got %d", tc.host, tc.port, rec.Code)
		}
	}
}

func TestPersistErrorPropagatedByHandlers(t *testing.T) {
	ctx := t.Context()

	// Point store at a non-empty directory so Save always fails on atomic rename.
	badPath := filepath.Join(t.TempDir(), "state.enc")
	if err := os.MkdirAll(filepath.Join(badPath, "nested"), 0o700); err != nil {
		t.Fatalf("mkdir: %v", err)
	}
	badStore, err := store.NewEncryptedStore(badPath, strings.Repeat("aa", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, badStore, imap.NewManager(fakeWatcher{}), &countingProvider{})
	h := s.routes()

	// 1. Register fails with 500 and rolls back in-memory device.
	req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(`{"endpoint":"https://ntfy.example/a"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusInternalServerError {
		t.Fatalf("expected 500 on register persist failure, got %d", rec.Code)
	}
	if len(s.users["alice"].Devices) != 0 {
		t.Fatalf("expected in-memory device rollback on persist failure")
	}

	// Seed a device & account directly in memory to test unregister and delete failure paths.
	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			"https://ntfy.example/a": {Endpoint: "https://ntfy.example/a"},
		},
		Accounts: []store.AccountRecord{
			{ID: "acc-1", IMAPHost: "imap.example.com", IMAPPort: 993, Username: "a", Password: "pw"},
		},
	}
	s.mu.Unlock()

	// 2. Unregister fails with 500 and restores device.
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/unregister", bytes.NewBufferString(`{"endpoint":"https://ntfy.example/a"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusInternalServerError {
		t.Fatalf("expected 500 on unregister persist failure, got %d", rec.Code)
	}
	if _, ok := s.users["alice"].Devices["https://ntfy.example/a"]; !ok {
		t.Fatalf("expected device to be restored after unregister persist failure")
	}

	// 3. Delete accounts fails with 500 and restores accounts.
	req = httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusInternalServerError {
		t.Fatalf("expected 500 on delete accounts persist failure, got %d", rec.Code)
	}
	if len(s.users["alice"].Accounts) != 1 {
		t.Fatalf("expected accounts to be restored after delete persist failure")
	}

	// 4. Sync accounts fails with 500 and restores previous accounts.
	syncBody := `{"accounts":[{"id":"acc-2","email":"b@ex.com","imap_host":"imap.example.com","imap_port":993,"imap_tls":"tls","username":"b","password":"pw2"}]}`
	req = httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(syncBody))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusInternalServerError {
		t.Fatalf("expected 500 on sync accounts persist failure, got %d", rec.Code)
	}
	if len(s.users["alice"].Accounts) != 1 || s.users["alice"].Accounts[0].ID != "acc-1" {
		t.Fatalf("expected previous accounts to be restored after sync persist failure, got %+v", s.users["alice"].Accounts)
	}
}

func TestLastWakeupPruningOnTTLAndUnregister(t *testing.T) {
	ctx := t.Context()

	provider := &countingProvider{}
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 50 * time.Millisecond
	h := s.routes()

	// Register one device for alice.
	req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(`{"endpoint":"https://ntfy.example/a"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("register failed: %d", rec.Code)
	}

	// Fire wakeups for acc-old and acc-keep.
	_ = s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: "acc-old", Mailbox: "INBOX"})
	time.Sleep(60 * time.Millisecond)
	_ = s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: "acc-keep", Mailbox: "INBOX"})

	oldExists := s.wakeupDebounceTracker.Has("alice", "acc-old")
	keepExists := s.wakeupDebounceTracker.Has("alice", "acc-keep")
	if oldExists {
		t.Fatal("expected expired debounce entry alice/acc-old to be pruned by TTL")
	}
	if !keepExists {
		t.Fatal("expected fresh debounce entry alice/acc-keep to exist")
	}

	// Unregistering the last device prunes remaining debounce entries for alice.
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/unregister", bytes.NewBufferString(`{"endpoint":"https://ntfy.example/a"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("unregister failed: %d", rec.Code)
	}

	if remaining := s.wakeupDebounceTracker.Len(); remaining != 0 {
		t.Fatalf("expected wakeupDebounceTracker to be empty after last device unregistered, got %d", remaining)
	}
}

type slowProvider struct {
	delay time.Duration
	sent  atomic.Int32
}

func (p *slowProvider) Send(ctx context.Context, _ string, _ relay.WakeupPayload) error {
	select {
	case <-time.After(p.delay):
		p.sent.Add(1)
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func TestDispatchWakeupConcurrentFanout(t *testing.T) {
	ctx := t.Context()

	provider := &slowProvider{delay: 60 * time.Millisecond}
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 0

	devs := make(map[string]store.DeviceRecord, 6)
	for i := range 6 {
		ep := fmt.Sprintf("https://ntfy.example/dev-%d", i)
		devs[ep] = store.DeviceRecord{Endpoint: ep, Mode: "unified_push"}
	}
	s.mu.Lock()
	s.users["alice"] = store.UserState{Devices: devs}
	s.mu.Unlock()

	start := time.Now()
	if err := s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX"}); err != nil {
		t.Fatalf("dispatchWakeup: %v", err)
	}
	elapsed := time.Since(start)
	if got := provider.sent.Load(); got != 6 {
		t.Fatalf("expected 6 deliveries, got %d", got)
	}
	// Serial delivery would take >= 360ms; concurrent fan-out should complete well under 250ms.
	if elapsed >= 250*time.Millisecond {
		t.Fatalf("expected concurrent fan-out (<250ms), took %s", elapsed)
	}
}

func BenchmarkHealthzAuth(b *testing.B) {
	ctx := b.Context()

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob,carol:tok-carol,dave:tok-dave", "tok-legacy")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	h := s.routes()

	b.ReportAllocs()
	for b.Loop() {
		req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
		req.Header.Set("Authorization", "Bearer tok-dave")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			b.Fatalf("unexpected status %d", rec.Code)
		}
	}
}

func TestFailClosedAuthStartupAndMiddleware(t *testing.T) {
	if err := validateStartupAuth(nil, false); err == nil {
		t.Fatal("expected validateStartupAuth to fail when tokens empty and ALLOW_UNAUTHENTICATED is false")
	}
	if err := validateStartupAuth(map[string]string{}, false); err == nil {
		t.Fatal("expected validateStartupAuth to fail for empty token map")
	}
	if err := validateStartupAuth(nil, true); err != nil {
		t.Fatalf("expected validateStartupAuth to allow empty tokens when allowUnauth=true, got %v", err)
	}
	if err := validateStartupAuth(parseAuthTokens("alice:tok", ""), false); err != nil {
		t.Fatalf("expected validateStartupAuth to succeed with configured token, got %v", err)
	}
	if err := validateStartupAuth(parseAuthTokens("alice:replace-with-32-hex-token", ""), false); err == nil {
		t.Fatal("expected validateStartupAuth to reject placeholder token")
	}

	ctx := t.Context()

	// Default server with empty tokens fails closed (401).
	sClosed := newRelayServer(ctx, nil, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	rec := httptest.NewRecorder()
	sClosed.routes().ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/healthz", nil))
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 when no tokens and allowUnauth=false, got %d", rec.Code)
	}

	// Explicit allowUnauth=true permits requests without bearer token.
	sOpen := newRelayServer(ctx, nil, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	sOpen.allowUnauth = true
	rec = httptest.NewRecorder()
	sOpen.routes().ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/healthz", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 when allowUnauth=true, got %d", rec.Code)
	}
}

func TestPersistDropsStaleOutOfOrderSnapshot(t *testing.T) {
	ctx := t.Context()

	statePath := filepath.Join(t.TempDir(), "state.enc")
	encStore, err := store.NewEncryptedStore(statePath, strings.Repeat("34", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})

	staleSnapshot := store.PersistentState{
		Users: map[string]store.UserState{
			"alice": {
				Devices: map[string]store.DeviceRecord{},
				Accounts: []store.AccountRecord{
					{ID: "acc-deleted", Email: "a@ex.com", IMAPHost: "imap.ex.com", IMAPPort: 993, IMAPTLS: "tls", Username: "a", Password: "pw"},
				},
			},
		},
	}
	newerSnapshot := store.PersistentState{
		Users: map[string]store.UserState{
			"alice": {
				Devices:  map[string]store.DeviceRecord{},
				Accounts: nil,
			},
		},
	}

	// Simulate out-of-order completion: seq=2 (delete) persists before seq=1 (older sync).
	if err := s.persist(2, newerSnapshot); err != nil {
		t.Fatalf("persist seq 2: %v", err)
	}
	if err := s.persist(1, staleSnapshot); err != nil {
		t.Fatalf("persist seq 1: %v", err)
	}

	loaded, err := encStore.Load()
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if len(loaded.Users["alice"].Accounts) != 0 {
		t.Fatalf("stale snapshot resurrected deleted account: %+v", loaded.Users["alice"].Accounts)
	}

	// Concurrent sync + delete race test: final on-disk state must match latest in-memory state.
	h := s.routes()
	var wg sync.WaitGroup
	for i := range 8 {
		wg.Go(func() {
			body := fmt.Sprintf(`{"accounts":[{"id":"acc-%d","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`, i)
			req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(body))
			req.Header.Set("Authorization", "Bearer tok-alice")
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				t.Errorf("sync #%d status %d", i, rec.Code)
			}
		})
		wg.Go(func() {
			req := httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
			req.Header.Set("Authorization", "Bearer tok-alice")
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				t.Errorf("delete status %d", rec.Code)
			}
		})
	}
	wg.Wait()

	// Final explicit delete must leave 0 accounts on disk.
	req := httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("final delete status %d", rec.Code)
	}
	loaded, err = encStore.Load()
	if err != nil {
		t.Fatalf("final Load: %v", err)
	}
	if len(loaded.Users["alice"].Accounts) != 0 {
		t.Fatalf("expected 0 accounts after final delete, got %+v", loaded.Users["alice"].Accounts)
	}
}

func TestValidateListenConfigTLSAndLoopback(t *testing.T) {
	cases := []struct {
		name      string
		addr      string
		cert      string
		key       string
		insecure  bool
		wantTLS   bool
		wantError bool
	}{
		{"loopback ipv4 plaintext", "127.0.0.1:8080", "", "", false, false, false},
		{"loopback localhost plaintext", "localhost:8080", "", "", false, false, false},
		{"loopback ipv6 plaintext", "[::1]:8080", "", "", false, false, false},
		{"wildcard plaintext rejected", ":8080", "", "", false, false, true},
		{"all-ipv4 plaintext rejected", "0.0.0.0:8080", "", "", false, false, true},
		{"all-ipv6 plaintext rejected", "[::]:8080", "", "", false, false, true},
		{"lan ip plaintext rejected", "192.168.1.10:8080", "", "", false, false, true},
		{"wildcard plaintext with opt-in", ":8080", "", "", true, false, false},
		{"wildcard with tls", ":8443", "/etc/tls/cert.pem", "/etc/tls/key.pem", false, true, false},
		{"cert without key rejected", ":8443", "/etc/tls/cert.pem", "", false, false, true},
		{"key without cert rejected", ":8443", "", "/etc/tls/key.pem", false, false, true},
		{"malformed listen addr", "not-a-host-port", "", "", false, false, true},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			gotTLS, err := validateListenConfig(tc.addr, tc.cert, tc.key, tc.insecure)
			if tc.wantError {
				if err == nil {
					t.Fatalf("expected error, got nil (useTLS=%v)", gotTLS)
				}
				return
			}
			if err != nil {
				t.Fatalf("unexpected error: %v", err)
			}
			if gotTLS != tc.wantTLS {
				t.Fatalf("useTLS = %v, want %v", gotTLS, tc.wantTLS)
			}
		})
	}
}

func TestSyncAccountsIMAPTLSAllowlistAndInputValidation(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	h := s.routes()

	postSync := func(body string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(body))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		return rec
	}

	// tls and starttls are allowed.
	for _, tlsMode := range []string{"tls", "starttls"} {
		body := fmt.Sprintf(`{"accounts":[{"id":"a1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":%q,"username":"a","password":"pw"}]}`, tlsMode)
		if rec := postSync(body); rec.Code != http.StatusOK {
			t.Fatalf("expected 200 for imap_tls=%q, got %d (%s)", tlsMode, rec.Code, rec.Body.String())
		}
	}

	// imap_tls=none rejected by default, and unknown values rejected.
	for _, tlsMode := range []string{"none", "sslv3", "plaintext"} {
		body := fmt.Sprintf(`{"accounts":[{"id":"a1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":143,"imap_tls":%q,"username":"a","password":"pw"}]}`, tlsMode)
		if rec := postSync(body); rec.Code != http.StatusBadRequest {
			t.Fatalf("expected 400 for imap_tls=%q without opt-in, got %d", tlsMode, rec.Code)
		}
	}

	// imap_tls=none is always rejected (even if ALLOW_PLAINTEXT_IMAP=1 is set).
	t.Run("reject_plaintext_imap_even_with_env", func(t *testing.T) {
		t.Setenv("ALLOW_PLAINTEXT_IMAP", "1")
		body := `{"accounts":[{"id":"a1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":143,"imap_tls":"none","username":"a","password":"pw"}]}`
		if rec := postSync(body); rec.Code != http.StatusBadRequest {
			t.Fatalf("expected 400 for imap_tls=none, got %d (%s)", rec.Code, rec.Body.String())
		}
	})

	// Control characters (\r, \n, \x00) rejected on id, email, imap_host, username.
	ctrlBodies := []string{
		`{"accounts":[{"id":"a1\nforged","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`,
		`{"accounts":[{"id":"a1","email":"a@ex.com\r\n","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`,
		`{"accounts":[{"id":"a1","email":"a@ex.com","imap_host":"imap.ex.com\u0000","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`,
		`{"accounts":[{"id":"a1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"user\nline","password":"pw"}]}`,
	}
	for i, body := range ctrlBodies {
		if rec := postSync(body); rec.Code != http.StatusBadRequest {
			t.Fatalf("case %d: expected 400 for control chars, got %d", i, rec.Code)
		}
	}

	// Length caps enforced on id, email, imap_host.
	longID := strings.Repeat("a", maxAccountIDLen+1)
	longEmail := strings.Repeat("b", maxAccountEmailLen+1)
	longHost := strings.Repeat("c", maxAccountHostLen+1)
	lenBodies := []string{
		fmt.Sprintf(`{"accounts":[{"id":%q,"email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`, longID),
		fmt.Sprintf(`{"accounts":[{"id":"a1","email":%q,"imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`, longEmail),
		fmt.Sprintf(`{"accounts":[{"id":"a1","email":"a@ex.com","imap_host":%q,"imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`, longHost),
	}
	for i, body := range lenBodies {
		if rec := postSync(body); rec.Code != http.StatusBadRequest {
			t.Fatalf("length case %d: expected 400 for oversized field, got %d", i, rec.Code)
		}
	}
}

func TestRateLimitingBodyLimitsAndAccountIDLogRedaction(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = newKeyRateLimiter(0.01, 2)
	s.userLimiter = newKeyRateLimiter(100, 100)
	h := s.routes()

	// 1. Per-IP rate limit triggers 429 on 3rd request from same IP.
	for i := range 3 {
		req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
		req.RemoteAddr = "203.0.113.10:12345"
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if i < 2 && rec.Code != http.StatusOK {
			t.Fatalf("request %d: expected 200, got %d", i, rec.Code)
		}
		if i == 2 {
			if rec.Code != http.StatusTooManyRequests {
				t.Fatalf("request 3: expected 429, got %d", rec.Code)
			}
			if rec.Header().Get("Retry-After") == "" {
				t.Fatal("expected Retry-After header on 429")
			}
			if rec.Header().Get("Content-Security-Policy") != "default-src 'none'" {
				t.Fatal("expected CSP header on 429")
			}
		}
	}

	// 2. Per-user rate limit triggers 429 even across different IPs.
	s.ipLimiter = newKeyRateLimiter(100, 100)
	s.userLimiter = newKeyRateLimiter(0.01, 2)
	for i := range 3 {
		req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
		req.RemoteAddr = fmt.Sprintf("203.0.113.%d:12345", 20+i)
		req.Header.Set("Authorization", "Bearer tok-bob")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if i < 2 && rec.Code != http.StatusOK {
			t.Fatalf("user limit request %d: expected 200, got %d", i, rec.Code)
		}
		if i == 2 && rec.Code != http.StatusTooManyRequests {
			t.Fatalf("user limit request 3: expected 429, got %d", rec.Code)
		}
	}

	// 3. Oversized JSON request body returns 413 Request Entity Too Large.
	s.ipLimiter = nil
	s.userLimiter = nil
	huge := `{"endpoint":"https://ntfy.example/` + strings.Repeat("a", 20*1024) + `"}`
	req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(huge))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("expected 413 for oversized body, got %d", rec.Code)
	}

	// 4. Wakeup logs never contain raw AccountID.
	var logBuf bytes.Buffer
	origOut := log.Writer()
	log.SetOutput(&logBuf)
	defer log.SetOutput(origOut)

	s.wakeupDebounce = 0
	rawAccountID := "sensitive-user@example.com-account-42"
	_ = s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: rawAccountID, Mailbox: "INBOX"})
	if strings.Contains(logBuf.String(), rawAccountID) || strings.Contains(logBuf.String(), "sensitive-user@example.com") {
		t.Fatalf("wakeup log leaked raw AccountID: %q", logBuf.String())
	}
}

func TestLoadAndResumeRejectsLegacyV1StateFile(t *testing.T) {
	ctx := t.Context()

	statePath := filepath.Join(t.TempDir(), "state.enc")
	// Write a legacy PMST01-prefixed blob; server startup must fail closed with a clear error.
	if err := os.WriteFile(statePath, append([]byte("PMST01"), make([]byte, 48)...), 0o600); err != nil {
		t.Fatalf("WriteFile legacy state: %v", err)
	}
	encStore, err := store.NewEncryptedStore(statePath, strings.Repeat("9a", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	s := newRelayServer(ctx, parseAuthTokens("alice:tok-alice", ""), encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})
	if err := s.loadAndResume(); err == nil || !strings.Contains(err.Error(), "unsupported or legacy") {
		t.Fatalf("expected loadAndResume to reject legacy PMST01 state file, got: %v", err)
	}
}

func TestDeviceZombiePruning(t *testing.T) {
	ctx := t.Context()

	s := newRelayServer(ctx, parseAuthTokens("alice:tok-alice", ""), nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	now := time.Now().UTC()

	epGone := "https://ntfy.example/up_gone"
	epDead := "https://ntfy.example/up_dead"
	epOld := "https://ntfy.example/up_old"
	epLive := "https://ntfy.example/up_live"

	s.mu.Lock()
	u := s.ensureUserLocked("alice")
	u.Devices[epGone] = store.DeviceRecord{Endpoint: epGone, RegisteredAt: now}
	u.Devices[epDead] = store.DeviceRecord{
		Endpoint:            epDead,
		RegisteredAt:        now.Add(-deviceFailurePruneAge - time.Hour),
		ConsecutiveFailures: maxDeviceConsecutiveFailures - 1,
	}
	u.Devices[epOld] = store.DeviceRecord{
		Endpoint:     epOld,
		RegisteredAt: now.Add(-deviceInactiveTTL - time.Hour),
	}
	u.Devices[epLive] = store.DeviceRecord{
		Endpoint:     epLive,
		RegisteredAt: now.Add(-time.Hour),
	}
	s.users["alice"] = u
	s.mu.Unlock()

	if pruned, _ := s.recordDeliveryOutcome("alice", epGone, now, &relay.HTTPStatusError{StatusCode: http.StatusGone}); !pruned {
		t.Fatal("expected HTTP 410 device to be pruned immediately")
	}
	if pruned, _ := s.recordDeliveryOutcome("alice", epDead, now, &relay.HTTPStatusError{StatusCode: http.StatusBadGateway}); !pruned {
		t.Fatal("expected chronically failing device to be pruned")
	}

	s.mu.Lock()
	removed := s.pruneStaleDevicesLocked("alice", now)
	remaining := len(s.users["alice"].Devices)
	_, hasLive := s.users["alice"].Devices[epLive]
	s.mu.Unlock()

	if removed != 1 {
		t.Fatalf("expected 1 inactive device pruned, got %d", removed)
	}
	if remaining != 1 || !hasLive {
		t.Fatalf("expected only epLive to remain, got %d devices (hasLive=%v)", remaining, hasLive)
	}
}

type countingWatcher struct {
	starts atomic.Int32
}

func (w *countingWatcher) Watch(ctx context.Context, _ imap.AccountSpec, _ imap.WakeupHandler) error {
	w.starts.Add(1)
	<-ctx.Done()
	return nil
}

func TestSyncAccountsEmailChangeKeepsWatcher(t *testing.T) {
	ctx := t.Context()

	watcher := &countingWatcher{}
	s := newRelayServer(ctx, parseAuthTokens("alice:tok-alice", ""), nil, imap.NewManager(watcher), &countingProvider{})
	h := s.routes()

	syncAccount := func(email, password string) {
		t.Helper()
		body := fmt.Sprintf(`{"accounts":[{"id":"acc-1","email":%q,"imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"user@ex.com","password":%q}]}`, email, password)
		req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(body))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200 on sync, got %d (%s)", rec.Code, rec.Body.String())
		}
	}

	waitForStarts := func(want int32) {
		t.Helper()
		deadline := time.Now().Add(2 * time.Second)
		for time.Now().Before(deadline) {
			if watcher.starts.Load() == want {
				return
			}
			time.Sleep(5 * time.Millisecond)
		}
		t.Fatalf("expected watcher starts=%d, got %d", want, watcher.starts.Load())
	}

	syncAccount("old@ex.com", "pw1")
	waitForStarts(1)

	// Changing only display email should update stored account state without restarting the watcher.
	syncAccount("new@ex.com", "pw1")
	time.Sleep(50 * time.Millisecond)
	if got := watcher.starts.Load(); got != 1 {
		t.Fatalf("expected watcher not to restart on email-only change, got starts=%d", got)
	}

	s.mu.RLock()
	gotEmail := s.users["alice"].Accounts[0].Email
	s.mu.RUnlock()
	if gotEmail != "new@ex.com" {
		t.Fatalf("expected stored account email to update to new@ex.com, got %q", gotEmail)
	}

	// Changing a connection parameter should still restart the watcher.
	syncAccount("new@ex.com", "pw2")
	waitForStarts(2)
}

func TestDispatchWakeupAsyncPersistNonBlockingAndCoalesced(t *testing.T) {
	ctx := t.Context()

	provider := &countingProvider{}
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 0

	var saveCalls atomic.Int32
	saveStarted := make(chan struct{}, 1)
	releaseSave := make(chan struct{})
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		select {
		case saveStarted <- struct{}{}:
		default:
		}
		<-releaseSave
		return nil
	}

	// Register 8 devices with zero LastSuccessAt so every delivery triggers a daily health refresh persist.
	devs := make(map[string]store.DeviceRecord, 8)
	for i := range 8 {
		ep := fmt.Sprintf("https://ntfy.example/dev-%d", i)
		devs[ep] = store.DeviceRecord{Endpoint: ep, Mode: "unified_push", RegisteredAt: time.Now().UTC()}
	}
	s.mu.Lock()
	s.users["alice"] = store.UserState{Devices: devs}
	s.mu.Unlock()

	start := time.Now()
	if err := s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX"}); err != nil {
		t.Fatalf("dispatchWakeup: %v", err)
	}
	elapsed := time.Since(start)
	if got := provider.sent.Load(); got != 8 {
		t.Fatalf("expected 8 deliveries, got %d", got)
	}
	// dispatchWakeup must return immediately without waiting on releaseSave.
	if elapsed >= 200*time.Millisecond {
		t.Fatalf("dispatchWakeup blocked on slow saveState (%s)", elapsed)
	}

	// Wait for the background writer to start, then release it and drain.
	select {
	case <-saveStarted:
	case <-time.After(time.Second):
		t.Fatal("expected background persister to invoke saveState")
	}
	close(releaseSave)
	s.shutdownPersister()

	if calls := saveCalls.Load(); calls < 1 || calls > 2 {
		t.Fatalf("expected 8 async updates to coalesce into 1 or 2 saves, got %d", calls)
	}
}

func TestConcurrentHTTPMutationsCoalesceSaves(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil

	var saveCalls atomic.Int32
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		time.Sleep(40 * time.Millisecond)
		return nil
	}
	h := s.routes()

	const workers = 8
	startBarrier := make(chan struct{})
	var wg sync.WaitGroup
	errs := make(chan error, workers)
	for i := range workers {
		wg.Go(func() {
			<-startBarrier
			body := fmt.Sprintf(`{"endpoint":"https://ntfy.example/concurrent-%d"}`, i)
			req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(body))
			req.Header.Set("Authorization", "Bearer tok-alice")
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				errs <- fmt.Errorf("worker %d: status %d (%s)", i, rec.Code, rec.Body.String())
			}
		})
	}
	close(startBarrier)
	wg.Wait()
	close(errs)

	for err := range errs {
		t.Fatal(err)
	}
	if calls := saveCalls.Load(); calls < 1 || calls > 2 {
		t.Fatalf("expected 8 concurrent HTTP mutations to coalesce into 1 or 2 saves, got %d", calls)
	}
	s.mu.RLock()
	deviceCount := len(s.users["alice"].Devices)
	s.mu.RUnlock()
	if deviceCount != workers {
		t.Fatalf("expected %d registered devices, got %d", workers, deviceCount)
	}
}

func TestSyncAccountsSkipsUnchangedAndPropagatesCoalescedFailure(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil

	var saveCalls atomic.Int32
	var failSave atomic.Bool
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		if failSave.Load() {
			time.Sleep(25 * time.Millisecond)
			return errors.New("simulated disk full")
		}
		return nil
	}
	h := s.routes()

	syncBody := `{"accounts":[{"id":"acc-1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a@ex.com","password":"pw"}]}`
	for i := range 2 {
		req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(syncBody))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("sync #%d: expected 200, got %d (%s)", i+1, rec.Code, rec.Body.String())
		}
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected identical second POST /v1/accounts/sync to skip saveState (1 total), got %d", got)
	}

	// Now simulate a failed coalesced write shared by two concurrent API callers.
	failSave.Store(true)
	startBarrier := make(chan struct{})
	var wg sync.WaitGroup
	codes := make([]int, 2)
	for i, tc := range []struct {
		tok  string
		body string
	}{
		{"tok-alice", `{"accounts":[{"id":"acc-2","email":"a2@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a2@ex.com","password":"pw"}]}`},
		{"tok-bob", `{"accounts":[{"id":"acc-b1","email":"b@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"b@ex.com","password":"pw"}]}`},
	} {
		wg.Go(func() {
			<-startBarrier
			req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(tc.body))
			req.Header.Set("Authorization", "Bearer "+tc.tok)
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			codes[i] = rec.Code
		})
	}
	close(startBarrier)
	wg.Wait()

	for i, code := range codes {
		if code != http.StatusInternalServerError {
			t.Fatalf("caller %d: expected HTTP 500 on failed coalesced write, got %d", i, code)
		}
	}
}

func TestShutdownPersisterFlushesPendingAsyncUpdatesBeforeClose(t *testing.T) {
	ctx := t.Context()

	statePath := filepath.Join(t.TempDir(), "state.enc")
	encKey := strings.Repeat("55", 32)
	encStore, err := store.NewEncryptedStore(statePath, encKey)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})

	now := time.Now().UTC().Truncate(time.Second)
	epLive := "https://ntfy.example/live"
	epGone := "https://ntfy.example/gone"
	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			epLive: {Endpoint: epLive, Mode: "unified_push", RegisteredAt: now.Add(-48 * time.Hour)},
			epGone: {Endpoint: epGone, Mode: "unified_push", RegisteredAt: now.Add(-48 * time.Hour)},
		},
	}
	s.mu.Unlock()

	// Trigger pending async device health updates: one success refresh, one 410 prune.
	s.recordDeliveryOutcome("alice", epLive, now, nil)
	if pruned, _ := s.recordDeliveryOutcome("alice", epGone, now, &relay.HTTPStatusError{StatusCode: http.StatusGone}); !pruned {
		t.Fatal("expected epGone to be pruned")
	}

	// Drain persister before closing the encrypted store (matching main() shutdown order).
	s.shutdownPersister()
	encStore.Close()

	// Reload from disk with a fresh store to verify all async updates were durably flushed.
	verifyStore, err := store.NewEncryptedStore(statePath, encKey)
	if err != nil {
		t.Fatalf("NewEncryptedStore verify: %v", err)
	}
	defer verifyStore.Close()

	loaded, err := verifyStore.Load()
	if err != nil {
		t.Fatalf("verifyStore.Load: %v", err)
	}
	devs := loaded.Users["alice"].Devices
	if _, stillPresent := devs[epGone]; stillPresent {
		t.Fatal("expected pruned device epGone to be absent on disk after shutdown flush")
	}
	liveRec, ok := devs[epLive]
	if !ok {
		t.Fatal("expected epLive to be persisted on disk after shutdown flush")
	}
	if !liveRec.LastSuccessAt.Equal(now) {
		t.Fatalf("expected epLive LastSuccessAt=%v, got %v", now, liveRec.LastSuccessAt)
	}
}

func TestWakeupAndHealthzDoNotBlockDuringStoreSave(t *testing.T) {
	ctx := t.Context()

	statePath := filepath.Join(t.TempDir(), "state.enc")
	encStore, err := store.NewEncryptedStore(statePath, strings.Repeat("66", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	provider := &countingProvider{}
	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 0
	s.ipLimiter = nil
	s.userLimiter = nil
	h := s.routes()

	now := time.Now().UTC()
	epAlice := "https://ntfy.example/alice-healthy"
	epBob := "https://ntfy.example/bob-stale"
	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			epAlice: {
				Endpoint:      epAlice,
				Mode:          "unified_push",
				RegisteredAt:  now.Add(-time.Hour),
				LastSuccessAt: now,
			},
		},
	}
	s.users["bob"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			epBob: {
				Endpoint:     epBob,
				Mode:         "unified_push",
				RegisteredAt: now.Add(-48 * time.Hour),
			},
		},
	}
	snapshot := s.cloneStateLocked()
	s.mu.Unlock()

	if err := encStore.Save(snapshot); err != nil {
		t.Fatalf("warmup Save: %v", err)
	}

	// Continuously flush encrypted state to disk in the background to keep disk I/O active.
	stopSaver := make(chan struct{})
	saverStarted := make(chan struct{}, 1)
	var saverWG sync.WaitGroup
	saverWG.Go(func() {
		select {
		case saverStarted <- struct{}{}:
		default:
		}
		for {
			select {
			case <-stopSaver:
				return
			default:
				_ = encStore.Save(snapshot)
			}
		}
	})
	<-saverStarted

	// Trigger runPersistLoop via bob's stale device delivery while background disk flushes are active.
	if err := s.dispatchWakeup(ctx, "bob", relay.WakeupPayload{AccountID: "acc-bob", Mailbox: "INBOX"}); err != nil {
		t.Fatalf("bob dispatchWakeup: %v", err)
	}

	// Healthy wakeups for alice and /healthz checks must complete without stalling on disk fsync.
	const iterations = 20
	start := time.Now()
	for i := range iterations {
		if err := s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: "acc-alice", Mailbox: "INBOX"}); err != nil {
			t.Fatalf("alice dispatchWakeup #%d: %v", i, err)
		}
		req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("healthz #%d: expected 200, got %d (%s)", i, rec.Code, rec.Body.String())
		}
	}
	elapsed := time.Since(start)
	if elapsed > 200*time.Millisecond {
		t.Fatalf("%d healthy wakeups + healthz stalled during active store saves (%s)", iterations, elapsed)
	}

	close(stopSaver)
	saverWG.Wait()
	s.shutdownPersister()
	encStore.Close()

	if encStore.Enabled() {
		t.Fatal("expected encStore.Enabled() == false after Close()")
	}
	if err := encStore.Save(snapshot); err == nil || err.Error() != "store: closed" {
		t.Fatalf("expected Save after Close to return \"store: closed\", got: %v", err)
	}
}

func BenchmarkHealthyWakeupDuringActiveStoreSave(b *testing.B) {
	prevLogOut := log.Writer()
	log.SetOutput(io.Discard)
	defer log.SetOutput(prevLogOut)

	ctx := b.Context()

	statePath := filepath.Join(b.TempDir(), "state.enc")
	encStore, err := store.NewEncryptedStore(statePath, strings.Repeat("77", 32))
	if err != nil {
		b.Fatalf("NewEncryptedStore: %v", err)
	}
	defer encStore.Close()

	provider := &countingProvider{}
	s := newRelayServer(ctx, parseAuthTokens("alice:tok-alice", ""), encStore, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 0

	now := time.Now().UTC()
	ep := "https://ntfy.example/healthy-bench"
	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			ep: {
				Endpoint:      ep,
				Mode:          "unified_push",
				RegisteredAt:  now.Add(-time.Hour),
				LastSuccessAt: now,
			},
		},
	}
	snapshot := s.cloneStateLocked()
	s.mu.Unlock()

	if err := encStore.Save(snapshot); err != nil {
		b.Fatalf("warmup Save: %v", err)
	}

	stop := make(chan struct{})
	started := make(chan struct{}, 1)
	var wg sync.WaitGroup
	wg.Go(func() {
		select {
		case started <- struct{}{}:
		default:
		}
		for {
			select {
			case <-stop:
				return
			default:
				_ = encStore.Save(snapshot)
			}
		}
	})
	<-started

	payload := relay.WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX"}
	b.ReportAllocs()
	for b.Loop() {
		if err := s.dispatchWakeup(ctx, "alice", payload); err != nil {
			b.Fatalf("dispatchWakeup: %v", err)
		}
	}

	close(stop)
	wg.Wait()
}

type recordingWatcher struct {
	mu     sync.Mutex
	starts map[string]time.Time
	count  atomic.Int32
}

func newRecordingWatcher() *recordingWatcher {
	return &recordingWatcher{
		starts: make(map[string]time.Time),
	}
}

func (w *recordingWatcher) Watch(ctx context.Context, spec imap.AccountSpec, _ imap.WakeupHandler) error {
	w.mu.Lock()
	w.starts[spec.AccountID] = time.Now()
	w.mu.Unlock()
	w.count.Add(1)
	<-ctx.Done()
	return nil
}

func (w *recordingWatcher) snapshot() map[string]time.Time {
	w.mu.Lock()
	defer w.mu.Unlock()
	out := make(map[string]time.Time, len(w.starts))
	maps.Copy(out, w.starts)
	return out
}

func TestLoadAndResumeStaggersPersistedAccountsWithoutBlockingAndCancelsOnRootCtx(t *testing.T) {
	statePath := filepath.Join(t.TempDir(), "state.enc")
	encKey := strings.Repeat("34", 32)
	encStore, err := store.NewEncryptedStore(statePath, encKey)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	defer encStore.Close()

	// Seed 2 users with 6 total persisted accounts.
	persisted := store.PersistentState{
		Users: map[string]store.UserState{
			"alice": {
				Accounts: []store.AccountRecord{
					{ID: "a1", Email: "a1@ex.com", IMAPHost: "imap.ex.com", IMAPPort: 993, IMAPTLS: "tls", Username: "a1", Password: "pw"},
					{ID: "a2", Email: "a2@ex.com", IMAPHost: "imap.ex.com", IMAPPort: 993, IMAPTLS: "tls", Username: "a2", Password: "pw"},
					{ID: "a3", Email: "a3@ex.com", IMAPHost: "imap.ex.com", IMAPPort: 993, IMAPTLS: "tls", Username: "a3", Password: "pw"},
				},
			},
			"bob": {
				Accounts: []store.AccountRecord{
					{ID: "b1", Email: "b1@ex.com", IMAPHost: "imap.ex.com", IMAPPort: 993, IMAPTLS: "tls", Username: "b1", Password: "pw"},
					{ID: "b2", Email: "b2@ex.com", IMAPHost: "imap.ex.com", IMAPPort: 993, IMAPTLS: "tls", Username: "b2", Password: "pw"},
					{ID: "b3", Email: "b3@ex.com", IMAPHost: "imap.ex.com", IMAPPort: 993, IMAPTLS: "tls", Username: "b3", Password: "pw"},
				},
			},
		},
	}
	if err := encStore.Save(persisted); err != nil {
		t.Fatalf("encStore.Save: %v", err)
	}

	// 1. Verify loadAndResume returns immediately and spreads Watch starts across bootStaggerWindow.
	ctx := t.Context()

	rw := newRecordingWatcher()
	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(rw), &countingProvider{})
	s.bootStaggerWindow = 180 * time.Millisecond
	s.randFloat64 = func() float64 { return 0.5 }

	resumeStart := time.Now()
	if err := s.loadAndResume(); err != nil {
		t.Fatalf("loadAndResume: %v", err)
	}
	resumeReturnElapsed := time.Since(resumeStart)
	if resumeReturnElapsed > 50*time.Millisecond {
		t.Fatalf("loadAndResume blocked startup for %v (should return immediately before stagger completes)", resumeReturnElapsed)
	}
	if got := s.watchers.ActiveCount("alice") + s.watchers.ActiveCount("bob"); got != 6 {
		t.Fatalf("expected 6 active watcher registrations immediately, got %d", got)
	}

	// Wait for all 6 staggered watchers to invoke Watch.
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) && rw.count.Load() < 6 {
		time.Sleep(5 * time.Millisecond)
	}
	if got := rw.count.Load(); got != 6 {
		t.Fatalf("expected all 6 watchers to start within stagger window, got %d", got)
	}

	starts := rw.snapshot()
	var earliest, latest time.Time
	for _, ts := range starts {
		if earliest.IsZero() || ts.Before(earliest) {
			earliest = ts
		}
		if latest.IsZero() || ts.After(latest) {
			latest = ts
		}
	}
	spread := latest.Sub(earliest)
	// With 6 accounts over 180ms (30ms slots, r=0.5), slots are 15, 45, 75, 105, 135, 165ms -> spread ~150ms.
	if spread < 90*time.Millisecond {
		t.Fatalf("expected staggered boot start timestamps to spread across window, got spread=%v", spread)
	}
	if latest.Sub(resumeStart) > 350*time.Millisecond {
		t.Fatalf("staggered boot resume exceeded bounded window: %v", latest.Sub(resumeStart))
	}

	// 2. Verify canceling rootCtx aborts pending staggered starts before Watch is called.
	ctx2, cancel2 := context.WithCancel(context.Background())
	rw2 := newRecordingWatcher()
	s2 := newRelayServer(ctx2, tokens, encStore, imap.NewManager(rw2), &countingProvider{})
	s2.bootStaggerWindow = 5 * time.Second
	s2.randFloat64 = func() float64 { return 0.9 } // even slot 0 waits ~750ms

	if err := s2.loadAndResume(); err != nil {
		t.Fatalf("loadAndResume (cancel test): %v", err)
	}
	cancel2()
	time.Sleep(40 * time.Millisecond)
	if got := rw2.count.Load(); got != 0 {
		t.Fatalf("expected 0 watchers to start after rootCtx canceled during boot stagger, got %d", got)
	}
}

func TestHandleSyncAccountsStartsImmediatelyWithoutBootStagger(t *testing.T) {
	ctx := t.Context()

	rw := newRecordingWatcher()
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(rw), &countingProvider{})
	s.bootStaggerWindow = 5 * time.Second
	h := s.routes()

	syncBody := bytes.NewBufferString(`{"accounts":[{"id":"live-1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a@ex.com","password":"pw"},{"id":"live-2","email":"b@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"b@ex.com","password":"pw"}]}`)
	req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", syncBody)
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	start := time.Now()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on live sync, got %d (%s)", rec.Code, rec.Body.String())
	}

	deadline := time.Now().Add(200 * time.Millisecond)
	for time.Now().Before(deadline) && rw.count.Load() < 2 {
		time.Sleep(5 * time.Millisecond)
	}
	if got := rw.count.Load(); got != 2 {
		t.Fatalf("expected live handleSyncAccounts to start both watchers immediately without boot stagger, got %d in %v", got, time.Since(start))
	}
}

func BenchmarkDispatchWakeupConcurrentHealthzAndOutcome(b *testing.B) {
	prevLogOut := log.Writer()
	log.SetOutput(io.Discard)
	defer log.SetOutput(prevLogOut)

	for _, activeAccounts := range []int{100, 1000, 5000} {
		b.Run(fmt.Sprintf("accounts=%d", activeAccounts), func(b *testing.B) {
			ctx := b.Context()
			tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
			provider := &countingProvider{}
			s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), provider)
			s.ipLimiter = nil
			s.userLimiter = nil
			// Small positive debounce keeps the non-debounced wakeup path active on every
			// iteration while seeded active accounts stay unexpired in the debounce map.
			s.wakeupDebounce = time.Nanosecond

			now := time.Now().UTC()
			future := time.Now().Add(time.Hour)
			aliceEP := "https://ntfy.example/alice-bench"
			bobEP := "https://ntfy.example/bob-bench"

			s.mu.Lock()
			s.users["alice"] = store.UserState{
				Devices: map[string]store.DeviceRecord{
					aliceEP: {
						Endpoint:      aliceEP,
						Mode:          "unified_push",
						RegisteredAt:  now.Add(-time.Hour),
						LastSuccessAt: now,
					},
				},
			}
			s.users["bob"] = store.UserState{
				Devices: map[string]store.DeviceRecord{
					bobEP: {
						Endpoint:      bobEP,
						Mode:          "unified_push",
						RegisteredAt:  now.Add(-time.Hour),
						LastSuccessAt: now,
					},
				},
			}
			s.mu.Unlock()
			const accountsPerUser = 5
			for i := range activeAccounts {
				uid := fmt.Sprintf("user-%d", i/accountsPerUser)
				aid := fmt.Sprintf("acc-%d", i%accountsPerUser)
				s.wakeupDebounceTracker.Allow(uid, aid, future, time.Hour)
			}

			h := s.routes()
			stop := make(chan struct{})
			var bgWG sync.WaitGroup

			var (
				latMu       sync.Mutex
				healthzLats []time.Duration
			)
			// Concurrent /healthz reader goroutine recording request latencies.
			bgWG.Go(func() {
				localLats := make([]time.Duration, 0, 4096)
				for {
					select {
					case <-stop:
						latMu.Lock()
						healthzLats = append(healthzLats, localLats...)
						latMu.Unlock()
						return
					default:
						req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
						req.Header.Set("Authorization", "Bearer tok-alice")
						rec := httptest.NewRecorder()
						t0 := time.Now()
						h.ServeHTTP(rec, req)
						localLats = append(localLats, time.Since(t0))
					}
				}
			})

			// Concurrent recordDeliveryOutcome writer goroutine.
			bgWG.Go(func() {
				for {
					select {
					case <-stop:
						return
					default:
						s.recordDeliveryOutcome("bob", bobEP, now, nil)
					}
				}
			})

			payload := relay.WakeupPayload{AccountID: "acc-target", Mailbox: "INBOX"}
			b.ReportAllocs()
			for b.Loop() {
				if err := s.dispatchWakeup(ctx, "alice", payload); err != nil {
					b.Fatalf("dispatchWakeup: %v", err)
				}
			}

			close(stop)
			bgWG.Wait()

			if len(healthzLats) > 0 {
				slices.Sort(healthzLats)
				p50 := healthzLats[len(healthzLats)/2]
				p99Idx := (len(healthzLats) * 99) / 100
				if p99Idx >= len(healthzLats) {
					p99Idx = len(healthzLats) - 1
				}
				p99 := healthzLats[p99Idx]
				b.ReportMetric(float64(p50.Nanoseconds())/1000.0, "healthz-p50-us")
				b.ReportMetric(float64(p99.Nanoseconds())/1000.0, "healthz-p99-us")
			}
		})
	}
}

type hookProvider struct {
	onSend func()
}

func (p *hookProvider) Send(_ context.Context, _ string, _ relay.WakeupPayload) error {
	if p.onSend != nil {
		p.onSend()
	}
	return nil
}

func TestWakeupDebouncePerUserIsolationAndBoundedExpiry(t *testing.T) {
	tracker := newWakeupDebounceTracker()
	window := 2 * time.Second
	t0 := time.Now()

	// Seed 2,000 unrelated users with 2 accounts each (4,000 entries) plus target user "alice" with 3 accounts.
	const unrelatedUsers = 2000
	for i := range unrelatedUsers {
		uid := fmt.Sprintf("other-%d", i)
		tracker.Allow(uid, "acc-1", t0, window)
		tracker.Allow(uid, "acc-2", t0, window)
	}
	tracker.Allow("alice", "keep-1", t0, window)
	tracker.Allow("alice", "drop-1", t0, window)
	tracker.Allow("alice", "drop-2", t0, window)

	// 1. PruneUserAccounts must inspect only alice's 3 accounts, never scanning the 2,000 unrelated users.
	visited := tracker.PruneUserAccounts("alice", map[string]struct{}{"keep-1": {}})
	if visited != 3 {
		t.Fatalf("expected PruneUserAccounts to visit only alice's 3 accounts, visited %d", visited)
	}
	if !tracker.Has("alice", "keep-1") || tracker.Has("alice", "drop-1") || tracker.Has("alice", "drop-2") {
		t.Fatalf("unexpected alice entries after PruneUserAccounts: userLen=%d", tracker.UserLen("alice"))
	}
	if got := tracker.Len(); got != unrelatedUsers*2+1 {
		t.Fatalf("expected unrelated users to remain untouched (%d entries), got %d", unrelatedUsers*2+1, got)
	}

	// 2. ClearUser removes alice in O(1) without affecting unrelated users.
	tracker.ClearUser("alice")
	if tracker.UserLen("alice") != 0 {
		t.Fatalf("expected 0 entries for alice after ClearUser, got %d", tracker.UserLen("alice"))
	}
	if got := tracker.Len(); got != unrelatedUsers*2 {
		t.Fatalf("expected %d unrelated entries after ClearUser(alice), got %d", unrelatedUsers*2, got)
	}

	// 3. Expired entries are reclaimed in bounded batches and do not leak unboundedly.
	// Advance time past window and issue 600 non-debounced wakeups across a rotating set of 10 accounts;
	// each allowed call pops up to maxDebouncePrunePerCall (8) expired entries, draining all 4,000+
	// expired entries within 600 calls.
	tExpired := t0.Add(window + time.Second)
	for i := range 600 {
		aid := fmt.Sprintf("fresh-%d", i%10)
		ts := tExpired.Add(time.Duration(i/10) * (window + time.Millisecond))
		if !tracker.Allow("active-user", aid, ts, window) {
			t.Fatalf("expected wakeup %d (%s) to be allowed", i, aid)
		}
	}
	// None of the 2,000 expired unrelated users should remain in entries.
	if got := tracker.Has("other-0", "acc-1"); got {
		t.Fatal("expected expired entry other-0/acc-1 to be reclaimed")
	}
	if got := tracker.Has("other-1999", "acc-2"); got {
		t.Fatal("expected expired entry other-1999/acc-2 to be reclaimed")
	}
	if got := tracker.Len(); got > 10 {
		t.Fatalf("expired entries leaked: expected <= 10 active entries, got %d", got)
	}
	if qLen := tracker.QueueLen(); qLen > 600 {
		t.Fatalf("expiry queue leaked unboundedly: got queueLen=%d", qLen)
	}
}

func TestDispatchWakeupDoesNotAcquireWriteLockOnServerMu(t *testing.T) {
	ctx := t.Context()

	sendReached := make(chan struct{})
	releaseSend := make(chan struct{})
	provider := &hookProvider{
		onSend: func() {
			close(sendReached)
			<-releaseSend
		},
	}

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 2 * time.Second

	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			"https://ntfy.example/a": {Endpoint: "https://ntfy.example/a", Mode: "unified_push"},
		},
	}
	s.mu.Unlock()

	// Hold s.mu.RLock() while invoking dispatchWakeup. If dispatchWakeup attempted
	// s.mu.Lock(), it would block forever before reaching provider.Send.
	s.mu.RLock()
	done := make(chan error, 1)
	go func() {
		done <- s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX"})
	}()

	select {
	case <-sendReached:
		// dispatchWakeup completed debounce check and device lookup without acquiring s.mu.Lock().
	case <-time.After(time.Second):
		s.mu.RUnlock()
		close(releaseSend)
		t.Fatal("dispatchWakeup stalled while s.mu.RLock() was held; must not call s.mu.Lock()")
	}

	// Release RLock so recordDeliveryOutcome after Send can complete.
	s.mu.RUnlock()
	close(releaseSend)

	if err := <-done; err != nil {
		t.Fatalf("dispatchWakeup: %v", err)
	}
	if !s.wakeupDebounceTracker.Has("alice", "acc-1") {
		t.Fatal("expected wakeupDebounceTracker to record alice/acc-1")
	}
}

func TestSyncAndDeleteAccountsPruneDebounceOnlyForTargetUser(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.wakeupDebounce = time.Minute
	h := s.routes()

	// Seed debounce entries for alice (acc-1, acc-2) and bob (acc-b1).
	now := time.Now()
	s.wakeupDebounceTracker.Allow("alice", "acc-1", now, s.wakeupDebounce)
	s.wakeupDebounceTracker.Allow("alice", "acc-2", now, s.wakeupDebounce)
	s.wakeupDebounceTracker.Allow("bob", "acc-b1", now, s.wakeupDebounce)

	// Sync alice to keep only acc-1 -> acc-2 is pruned, acc-1 and bob/acc-b1 remain.
	syncBody := `{"accounts":[{"id":"acc-1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`
	req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(syncBody))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on sync, got %d (%s)", rec.Code, rec.Body.String())
	}
	if !s.wakeupDebounceTracker.Has("alice", "acc-1") {
		t.Fatal("expected alice/acc-1 debounce entry to remain after sync")
	}
	if s.wakeupDebounceTracker.Has("alice", "acc-2") {
		t.Fatal("expected removed alice/acc-2 debounce entry to be pruned after sync")
	}
	if !s.wakeupDebounceTracker.Has("bob", "acc-b1") {
		t.Fatal("expected bob/acc-b1 debounce entry to remain untouched after alice sync")
	}

	// Delete alice's accounts -> alice's remaining entry is cleared, bob's entry remains.
	req = httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on delete, got %d", rec.Code)
	}
	if s.wakeupDebounceTracker.UserLen("alice") != 0 {
		t.Fatalf("expected 0 debounce entries for alice after delete, got %d", s.wakeupDebounceTracker.UserLen("alice"))
	}
	if !s.wakeupDebounceTracker.Has("bob", "acc-b1") {
		t.Fatal("expected bob/acc-b1 debounce entry to remain untouched after alice delete")
	}
}

func assertRateLimiterListInvariants(t *testing.T, l *keyRateLimiter) {
	t.Helper()
	l.mu.Lock()
	defer l.mu.Unlock()

	if len(l.buckets) == 0 {
		if l.head != nil || l.tail != nil {
			t.Fatalf("empty limiter must have nil head and tail, got head=%v tail=%v", l.head, l.tail)
		}
		return
	}
	if l.head == nil || l.tail == nil {
		t.Fatalf("non-empty limiter must have non-nil head and tail, got head=%v tail=%v", l.head, l.tail)
	}
	if l.head.prev != nil {
		t.Fatalf("head.prev must be nil, got %v", l.head.prev)
	}
	if l.tail.next != nil {
		t.Fatalf("tail.next must be nil, got %v", l.tail.next)
	}

	seen := make(map[string]struct{}, len(l.buckets))
	var prev *tokenBucket
	for cur := l.head; cur != nil; cur = cur.next {
		if cur.prev != prev {
			t.Fatalf("broken prev pointer at key %q", cur.key)
		}
		if _, dup := seen[cur.key]; dup {
			t.Fatalf("cycle or duplicate key %q in LRU list", cur.key)
		}
		if l.buckets[cur.key] != cur {
			t.Fatalf("list node %q does not match map entry", cur.key)
		}
		seen[cur.key] = struct{}{}
		prev = cur
	}
	if prev != l.tail {
		t.Fatalf("list traversal did not end at tail")
	}
	if len(seen) != len(l.buckets) {
		t.Fatalf("LRU list length %d != map length %d", len(seen), len(l.buckets))
	}
}

func TestKeyRateLimiterExistingKeyHitsAtCapacityDoNotEvict(t *testing.T) {
	l := newKeyRateLimiter(10, 10)
	keys := make([]string, maxRateLimitEntries)
	for i := range keys {
		keys[i] = fmt.Sprintf("ip-%d", i)
		if !l.Allow(keys[i]) {
			t.Fatalf("initial Allow(%q) unexpectedly denied", keys[i])
		}
	}
	assertRateLimiterListInvariants(t, l)
	if len(l.buckets) != maxRateLimitEntries {
		t.Fatalf("expected %d buckets, got %d", maxRateLimitEntries, len(l.buckets))
	}
	if l.tail.key != keys[0] {
		t.Fatalf("expected oldest key %q at tail, got %q", keys[0], l.tail.key)
	}

	// Hit existing keys at capacity; none of the 4,096 active buckets may be evicted.
	for i := range 100 {
		k := keys[i]
		if !l.Allow(k) {
			t.Fatalf("existing key %q unexpectedly denied", k)
		}
		if l.head.key != k {
			t.Fatalf("expected hit key %q at head, got %q", k, l.head.key)
		}
	}
	assertRateLimiterListInvariants(t, l)
	if len(l.buckets) != maxRateLimitEntries {
		t.Fatalf("expected %d buckets after hits, got %d", maxRateLimitEntries, len(l.buckets))
	}
	for _, k := range keys {
		if _, ok := l.buckets[k]; !ok {
			t.Fatalf("active key %q was evicted on existing-key hit", k)
		}
	}
	if l.tail.key != keys[100] {
		t.Fatalf("expected %q to now be LRU tail, got %q", keys[100], l.tail.key)
	}
}

func TestKeyRateLimiterFloodEvictsLeastRecentlyUsed(t *testing.T) {
	l := newKeyRateLimiter(10, 10)
	for i := range maxRateLimitEntries {
		l.Allow(fmt.Sprintf("orig-%d", i))
	}

	// Touch orig-0 so it moves to MRU; orig-1 becomes the oldest (LRU) entry.
	if !l.Allow("orig-0") {
		t.Fatal("expected orig-0 to be allowed")
	}

	// Flood with 10 new keys; orig-1..orig-10 should be evicted in LRU order while orig-0 survives.
	for i := range 10 {
		newKey := fmt.Sprintf("flood-%d", i)
		if !l.Allow(newKey) {
			t.Fatalf("expected %q to be allowed", newKey)
		}
		if len(l.buckets) > maxRateLimitEntries {
			t.Fatalf("bucket count %d exceeded cap %d", len(l.buckets), maxRateLimitEntries)
		}
	}
	assertRateLimiterListInvariants(t, l)
	if len(l.buckets) != maxRateLimitEntries {
		t.Fatalf("expected %d buckets after flood, got %d", maxRateLimitEntries, len(l.buckets))
	}
	if _, ok := l.buckets["orig-0"]; !ok {
		t.Fatal("recently used orig-0 should not have been evicted")
	}
	for i := 1; i <= 10; i++ {
		evicted := fmt.Sprintf("orig-%d", i)
		if _, ok := l.buckets[evicted]; ok {
			t.Fatalf("expected LRU key %q to be evicted", evicted)
		}
	}
	if _, ok := l.buckets["orig-11"]; !ok {
		t.Fatal("expected orig-11 to remain in buckets")
	}
}

func TestKeyRateLimiterPrunesStaleTailEntriesOnInsert(t *testing.T) {
	l := newKeyRateLimiter(10, 10)
	for i := range 6 {
		l.Allow(fmt.Sprintf("k-%d", i))
	}

	// Backdate the oldest 3 entries past rateLimitStaleTTL.
	staleTime := time.Now().Add(-rateLimitStaleTTL - time.Minute)
	for i := range 3 {
		l.buckets[fmt.Sprintf("k-%d", i)].lastSeen = staleTime
	}

	// Inserting a new key should prune the 3 stale tail entries while keeping fresh entries.
	if !l.Allow("fresh-new") {
		t.Fatal("expected fresh-new to be allowed")
	}
	assertRateLimiterListInvariants(t, l)
	for i := range 3 {
		staleKey := fmt.Sprintf("k-%d", i)
		if _, ok := l.buckets[staleKey]; ok {
			t.Fatalf("expected stale tail key %q to be pruned on insert", staleKey)
		}
	}
	for i := 3; i < 6; i++ {
		freshKey := fmt.Sprintf("k-%d", i)
		if _, ok := l.buckets[freshKey]; !ok {
			t.Fatalf("expected fresh key %q to remain", freshKey)
		}
	}
	if _, ok := l.buckets["fresh-new"]; !ok {
		t.Fatal("expected fresh-new to be present")
	}
}

func TestKeyRateLimiterEdgeCases(t *testing.T) {
	// Nil, zero-rate, and zero-burst limiters allow all requests.
	var nilLimiter *keyRateLimiter
	if !nilLimiter.Allow("any") {
		t.Fatal("nil limiter must allow")
	}
	if !newKeyRateLimiter(0, 10).Allow("any") {
		t.Fatal("zero-rate limiter must allow")
	}
	if !newKeyRateLimiter(10, 0).Allow("any") {
		t.Fatal("zero-burst limiter must allow")
	}

	// Single-element transitions (head == tail) and non-positive elapsed duration.
	l := newKeyRateLimiter(1, 5)
	if !l.Allow("solo") {
		t.Fatal("expected first solo request to be allowed")
	}
	assertRateLimiterListInvariants(t, l)
	if l.head != l.tail || l.head.key != "solo" {
		t.Fatal("expected head == tail == solo")
	}

	// Set lastSeen into the future so elapsed < 0; tokens must not be reduced before consumption.
	l.buckets["solo"].lastSeen = time.Now().Add(time.Hour)
	beforeTokens := l.buckets["solo"].tokens
	if !l.Allow("solo") {
		t.Fatal("expected second solo request to be allowed")
	}
	assertRateLimiterListInvariants(t, l)
	if l.buckets["solo"].tokens != beforeTokens-1.0 {
		t.Fatalf("expected tokens=%v after non-positive elapsed, got %v", beforeTokens-1.0, l.buckets["solo"].tokens)
	}

	// Single-element removeTail leaves head and tail nil without dangling references.
	l.removeTail()
	assertRateLimiterListInvariants(t, l)
	if len(l.buckets) != 0 {
		t.Fatalf("expected 0 buckets after single-element removeTail, got %d", len(l.buckets))
	}
}

func BenchmarkKeyRateLimiterAllowAtCapacity(b *testing.B) {
	limiter := newKeyRateLimiter(1e9, 1e9)
	keys := make([]string, maxRateLimitEntries)
	for i := range keys {
		keys[i] = fmt.Sprintf("203.0.%d.%d", i/256, i%256)
		limiter.Allow(keys[i])
	}

	var counter atomic.Uint64
	b.ResetTimer()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			idx := counter.Add(1) % uint64(len(keys))
			limiter.Allow(keys[idx])
		}
	})
}

func TestRecordDeliveryOutcomeAndDispatchWakeupRLockFastPath(t *testing.T) {
	ctx := t.Context()

	var saveCalls atomic.Int32
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.wakeupDebounce = 0
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		return nil
	}

	now := time.Now().UTC().Truncate(time.Second)
	freshAt := now.Add(-time.Hour)
	epFresh := "https://ntfy.example/fresh"
	epZero := "https://ntfy.example/zero"
	epStale := "https://ntfy.example/stale"
	epRecovering := "https://ntfy.example/recovering"

	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			epFresh: {
				Endpoint:      epFresh,
				Mode:          "unified_push",
				RegisteredAt:  now.Add(-48 * time.Hour),
				LastSuccessAt: freshAt,
			},
		},
	}
	s.mu.Unlock()

	// Hold s.mu.RLock() while invoking recordDeliveryOutcome and dispatchWakeup for a
	// healthy, fresh device. Neither may block on s.mu.Lock().
	s.mu.RLock()
	outcomeDone := make(chan struct{})
	go func() {
		defer close(outcomeDone)
		if pruned, reason := s.recordDeliveryOutcome("alice", epFresh, now, nil); pruned || reason != "" {
			t.Errorf("unexpected prune for fresh device: pruned=%v reason=%q", pruned, reason)
		}
		if pruned, reason := s.recordDeliveryOutcome("missing-user", epFresh, now, nil); pruned || reason != "" {
			t.Errorf("unexpected prune for missing user: pruned=%v reason=%q", pruned, reason)
		}
		if pruned, reason := s.recordDeliveryOutcome("alice", "https://ntfy.example/missing", now, nil); pruned || reason != "" {
			t.Errorf("unexpected prune for missing device: pruned=%v reason=%q", pruned, reason)
		}
	}()
	select {
	case <-outcomeDone:
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("recordDeliveryOutcome blocked on s.mu.Lock() while s.mu.RLock() was held")
	}

	wakeupDone := make(chan error, 1)
	go func() {
		wakeupDone <- s.dispatchWakeup(ctx, "alice", relay.WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX"})
	}()
	select {
	case err := <-wakeupDone:
		if err != nil {
			s.mu.RUnlock()
			t.Fatalf("dispatchWakeup: %v", err)
		}
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("dispatchWakeup blocked on s.mu.Lock() while s.mu.RLock() was held")
	}
	s.mu.RUnlock()

	s.shutdownPersister()
	if got := saveCalls.Load(); got != 0 {
		t.Fatalf("expected 0 persist calls for healthy fresh device, got %d", got)
	}
	s.mu.RLock()
	if got := s.users["alice"].Devices[epFresh].LastSuccessAt; !got.Equal(freshAt) {
		s.mu.RUnlock()
		t.Fatalf("expected fresh device LastSuccessAt unchanged (%v), got %v", freshAt, got)
	}
	s.mu.RUnlock()

	// Verify slow-path updates still mutate state and schedule async persistence for:
	// 1. zero LastSuccessAt
	// 2. stale LastSuccessAt (>= deviceSuccessRefreshInterval)
	// 3. recovering device with ConsecutiveFailures > 0
	s.mu.Lock()
	s.users["alice"].Devices[epZero] = store.DeviceRecord{
		Endpoint:     epZero,
		Mode:         "unified_push",
		RegisteredAt: now.Add(-time.Hour),
	}
	s.users["alice"].Devices[epStale] = store.DeviceRecord{
		Endpoint:      epStale,
		Mode:          "unified_push",
		RegisteredAt:  now.Add(-48 * time.Hour),
		LastSuccessAt: now.Add(-deviceSuccessRefreshInterval),
	}
	s.users["alice"].Devices[epRecovering] = store.DeviceRecord{
		Endpoint:            epRecovering,
		Mode:                "unified_push",
		RegisteredAt:        now.Add(-48 * time.Hour),
		LastSuccessAt:       freshAt,
		LastFailureAt:       now.Add(-5 * time.Minute),
		ConsecutiveFailures: 3,
	}
	s.mu.Unlock()

	for _, tc := range []struct {
		name     string
		endpoint string
	}{
		{name: "zero LastSuccessAt", endpoint: epZero},
		{name: "stale LastSuccessAt", endpoint: epStale},
		{name: "recovering after failures", endpoint: epRecovering},
	} {
		beforeSaves := saveCalls.Load()
		if pruned, reason := s.recordDeliveryOutcome("alice", tc.endpoint, now, nil); pruned || reason != "" {
			t.Fatalf("%s: unexpected prune: pruned=%v reason=%q", tc.name, pruned, reason)
		}
		s.shutdownPersister()

		if got := saveCalls.Load(); got <= beforeSaves {
			t.Fatalf("%s: expected async persistence to be scheduled (saves before=%d after=%d)", tc.name, beforeSaves, got)
		}
		s.mu.RLock()
		rec := s.users["alice"].Devices[tc.endpoint]
		s.mu.RUnlock()
		if !rec.LastSuccessAt.Equal(now) {
			t.Fatalf("%s: expected LastSuccessAt=%v, got %v", tc.name, now, rec.LastSuccessAt)
		}
		if rec.ConsecutiveFailures != 0 || !rec.LastFailureAt.IsZero() {
			t.Fatalf("%s: expected failure state reset, got failures=%d lastFailureAt=%v", tc.name, rec.ConsecutiveFailures, rec.LastFailureAt)
		}
	}
}

func TestParseIdleWatcherConfig(t *testing.T) {
	proxyCfg := imap.ProxyConfig{ProxyURL: "socks5h://127.0.0.1:7890"}

	t.Run("defaults_when_unset", func(t *testing.T) {
		w, err := parseIdleWatcherConfig(proxyCfg, "", "", "")
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
		if w.IdleRefresh != 0 || w.ShortIdleRefresh != 0 || len(w.ShortIdleHosts) != 0 {
			t.Fatalf("expected zero overrides, got %+v", w)
		}
		if w.Proxy.ProxyURL != proxyCfg.ProxyURL {
			t.Fatalf("expected ProxyConfig preserved, got %+v", w.Proxy)
		}
	})

	t.Run("standard_override_preserves_short_refresh_ceiling", func(t *testing.T) {
		w, err := parseIdleWatcherConfig(proxyCfg, "15m", "", "")
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
		if w.IdleRefresh != 15*time.Minute {
			t.Fatalf("IdleRefresh = %v, want 15m", w.IdleRefresh)
		}
		if w.ShortIdleRefresh != 30*time.Second {
			t.Fatalf("ShortIdleRefresh = %v, want 30s", w.ShortIdleRefresh)
		}
	})

	t.Run("standard_override_shorter_than_30s_caps_short_refresh", func(t *testing.T) {
		w, err := parseIdleWatcherConfig(proxyCfg, "15s", "", "")
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
		if w.IdleRefresh != 15*time.Second || w.ShortIdleRefresh != 15*time.Second {
			t.Fatalf("expected both intervals=15s, got default=%v short=%v", w.IdleRefresh, w.ShortIdleRefresh)
		}
	})

	t.Run("all_overrides_parsed", func(t *testing.T) {
		w, err := parseIdleWatcherConfig(proxyCfg, " 12m ", " 20s ", " mail.custom.example, , *.corp.local ")
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
		if w.IdleRefresh != 12*time.Minute {
			t.Fatalf("IdleRefresh = %v, want 12m", w.IdleRefresh)
		}
		if w.ShortIdleRefresh != 20*time.Second {
			t.Fatalf("ShortIdleRefresh = %v, want 20s", w.ShortIdleRefresh)
		}
		wantHosts := []string{"mail.custom.example", "*.corp.local"}
		if !slices.Equal(w.ShortIdleHosts, wantHosts) {
			t.Fatalf("ShortIdleHosts = %v, want %v", w.ShortIdleHosts, wantHosts)
		}
	})

	t.Run("rejects_malformed_zero_and_negative_durations", func(t *testing.T) {
		badCases := []struct {
			name        string
			idleRaw     string
			shortRaw    string
			wantContain string
		}{
			{"malformed_default", "ten-minutes", "", "IMAP_IDLE_REFRESH"},
			{"zero_default", "0s", "", "IMAP_IDLE_REFRESH"},
			{"negative_default", "-5m", "", "IMAP_IDLE_REFRESH"},
			{"malformed_short", "", "bad", "IMAP_SHORT_IDLE_REFRESH"},
			{"zero_short", "", "0s", "IMAP_SHORT_IDLE_REFRESH"},
			{"negative_short", "", "-10s", "IMAP_SHORT_IDLE_REFRESH"},
		}
		for _, tc := range badCases {
			if _, err := parseIdleWatcherConfig(proxyCfg, tc.idleRaw, tc.shortRaw, ""); err == nil {
				t.Errorf("%s: expected error, got nil", tc.name)
			} else if !strings.Contains(err.Error(), tc.wantContain) {
				t.Errorf("%s: error %q missing %q", tc.name, err.Error(), tc.wantContain)
			}
		}
	})
}

func BenchmarkHandleRegisterIdempotent(b *testing.B) {
	prevLogOut := log.Writer()
	log.SetOutput(io.Discard)
	defer log.SetOutput(prevLogOut)

	ctx := b.Context()
	statePath := filepath.Join(b.TempDir(), "state.enc")
	encStore, err := store.NewEncryptedStore(statePath, strings.Repeat("88", 32))
	if err != nil {
		b.Fatalf("NewEncryptedStore: %v", err)
	}
	defer encStore.Close()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})
	defer s.shutdownPersister()
	s.ipLimiter = nil
	s.userLimiter = nil

	var saveCalls atomic.Int64
	s.saveState = func(st store.PersistentState) error {
		saveCalls.Add(1)
		return encStore.Save(st)
	}

	h := s.routes()
	regBody := []byte(`{"endpoint":"https://ntfy.example/alice-bench","mode":"unified_push","wakeup_key":"` + strings.Repeat("ab", 32) + `"}`)

	// Initial registration warms up the store and registers the device.
	initReq := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewReader(regBody))
	initReq.Header.Set("Authorization", "Bearer tok-alice")
	initRec := httptest.NewRecorder()
	h.ServeHTTP(initRec, initReq)
	if initRec.Code != http.StatusOK {
		b.Fatalf("initial register failed: %d (%s)", initRec.Code, initRec.Body.String())
	}

	beforeSaves := saveCalls.Load()
	b.ReportAllocs()
	for b.Loop() {
		req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewReader(regBody))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			b.Fatalf("idempotent register failed: %d (%s)", rec.Code, rec.Body.String())
		}
	}
	totalSaves := saveCalls.Load() - beforeSaves
	b.ReportMetric(float64(totalSaves)/float64(b.N), "saves/op")
}

func TestHandleRegisterIdempotentSkipsPersistAndWriteLock(t *testing.T) {
	ctx := t.Context()

	var saveCalls atomic.Int32
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		return nil
	}
	h := s.routes()

	ep := "https://ntfy.example/alice-idempotent"
	wakeupKey := strings.Repeat("ab", 32)
	regBody := fmt.Sprintf(`{"endpoint":%q,"mode":"unified_push","wakeup_key":%q}`, ep, wakeupKey)

	// 1. Initial registration persists once.
	req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(regBody))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("initial register: expected 200, got %d (%s)", rec.Code, rec.Body.String())
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected 1 saveState call on initial register, got %d", got)
	}

	// Set a fresh LastSuccessAt on the registered device.
	freshSuccessAt := time.Now().UTC().Add(-time.Hour).Truncate(time.Second)
	s.mu.Lock()
	dev := s.users["alice"].Devices[ep]
	initialRegAt := dev.RegisteredAt
	dev.LastSuccessAt = freshSuccessAt
	s.users["alice"].Devices[ep] = dev
	s.mu.Unlock()

	// 2. Hold s.mu.RLock() while sending an identical registration.
	// If handleRegister attempted s.mu.Lock(), this would deadlock.
	s.mu.RLock()
	done := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		req2 := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(regBody))
		req2.Header.Set("Authorization", "Bearer tok-alice")
		rec2 := httptest.NewRecorder()
		h.ServeHTTP(rec2, req2)
		done <- rec2
	}()

	var respRec *httptest.ResponseRecorder
	select {
	case respRec = <-done:
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("idempotent handleRegister blocked on s.mu.Lock() while s.mu.RLock() was held")
	}
	s.mu.RUnlock()

	if respRec.Code != http.StatusOK {
		t.Fatalf("idempotent register: expected 200, got %d (%s)", respRec.Code, respRec.Body.String())
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected 0 additional saveState calls on idempotent register (1 total), got %d", got)
	}

	var payload struct {
		Status string             `json:"status"`
		User   string             `json:"user"`
		Device store.DeviceRecord `json:"device"`
	}
	if err := json.Unmarshal(respRec.Body.Bytes(), &payload); err != nil {
		t.Fatalf("decode response: %v", err)
	}
	if payload.Status != "registered" || payload.User != "alice" {
		t.Fatalf("unexpected response metadata: %+v", payload)
	}
	if !payload.Device.RegisteredAt.Equal(initialRegAt) {
		t.Fatalf("expected response RegisteredAt unchanged (%v), got %v", initialRegAt, payload.Device.RegisteredAt)
	}
	if !payload.Device.LastSuccessAt.Equal(freshSuccessAt) {
		t.Fatalf("expected response LastSuccessAt preserved (%v), got %v", freshSuccessAt, payload.Device.LastSuccessAt)
	}

	s.mu.RLock()
	stored := s.users["alice"].Devices[ep]
	s.mu.RUnlock()
	if !stored.RegisteredAt.Equal(initialRegAt) {
		t.Fatalf("expected stored RegisteredAt unchanged (%v), got %v", initialRegAt, stored.RegisteredAt)
	}
	if !stored.LastSuccessAt.Equal(freshSuccessAt) {
		t.Fatalf("expected stored LastSuccessAt preserved (%v), got %v", freshSuccessAt, stored.LastSuccessAt)
	}
}

func TestHandleRegisterPreservesLastSuccessAtForDeliveryFastPath(t *testing.T) {
	ctx := t.Context()

	var saveCalls atomic.Int32
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		return nil
	}
	h := s.routes()

	ep := "https://ntfy.example/alice-delivery-fastpath"
	key1 := strings.Repeat("11", 32)
	key2 := strings.Repeat("22", 32)

	// Register initially.
	req := httptest.NewRequest(http.MethodPost, "/v1/devices/register",
		bytes.NewBufferString(fmt.Sprintf(`{"endpoint":%q,"mode":"unified_push","wakeup_key":%q}`, ep, key1)))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("initial register: expected 200, got %d", rec.Code)
	}

	// Mark LastSuccessAt fresh.
	now := time.Now().UTC().Truncate(time.Second)
	freshSuccessAt := now.Add(-time.Hour)
	s.mu.Lock()
	dev := s.users["alice"].Devices[ep]
	dev.LastSuccessAt = freshSuccessAt
	s.users["alice"].Devices[ep] = dev
	s.mu.Unlock()

	// 1. Idempotent re-registration followed by recordDeliveryOutcome(..., nil) triggers 0 saves.
	beforeIdempotent := saveCalls.Load()
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/register",
		bytes.NewBufferString(fmt.Sprintf(`{"endpoint":%q,"mode":"unified_push","wakeup_key":%q}`, ep, key1)))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("idempotent register: expected 200, got %d", rec.Code)
	}
	if pruned, reason := s.recordDeliveryOutcome("alice", ep, now, nil); pruned || reason != "" {
		t.Fatalf("unexpected prune after idempotent register: pruned=%v reason=%q", pruned, reason)
	}
	s.shutdownPersister()
	if got := saveCalls.Load(); got != beforeIdempotent {
		t.Fatalf("expected 0 saves across idempotent register + delivery outcome, got %d", got-beforeIdempotent)
	}

	// 2. WakeupKey update triggers 1 sync save on register, preserves LastSuccessAt,
	// and subsequent recordDeliveryOutcome(..., nil) triggers 0 async saves.
	beforeKeyUpdate := saveCalls.Load()
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/register",
		bytes.NewBufferString(fmt.Sprintf(`{"endpoint":%q,"mode":"unified_push","wakeup_key":%q}`, ep, key2)))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("wakeup_key update: expected 200, got %d", rec.Code)
	}
	if got := saveCalls.Load(); got != beforeKeyUpdate+1 {
		t.Fatalf("expected 1 sync save on wakeup_key update, got %d", got-beforeKeyUpdate)
	}

	s.mu.RLock()
	stored := s.users["alice"].Devices[ep]
	s.mu.RUnlock()
	if stored.WakeupKey != key2 {
		t.Fatalf("expected WakeupKey=%q, got %q", key2, stored.WakeupKey)
	}
	if !stored.LastSuccessAt.Equal(freshSuccessAt) {
		t.Fatalf("expected LastSuccessAt preserved (%v) on wakeup_key update, got %v", freshSuccessAt, stored.LastSuccessAt)
	}

	// Hold RLock during recordDeliveryOutcome to prove delivery stays on RLock fast path.
	savesAfterUpdate := saveCalls.Load()
	s.mu.RLock()
	done := make(chan struct{})
	go func() {
		defer close(done)
		if pruned, reason := s.recordDeliveryOutcome("alice", ep, now, nil); pruned || reason != "" {
			t.Errorf("unexpected prune after wakeup_key update: pruned=%v reason=%q", pruned, reason)
		}
	}()
	select {
	case <-done:
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("recordDeliveryOutcome blocked on s.mu.Lock() after wakeup_key update")
	}
	s.mu.RUnlock()
	s.shutdownPersister()

	if got := saveCalls.Load(); got != savesAfterUpdate {
		t.Fatalf("expected 0 async saves on wakeup delivery after wakeup_key update, got %d", got-savesAfterUpdate)
	}
}

func TestHandleRegisterSlowPathTriggers(t *testing.T) {
	ctx := t.Context()

	var saveCalls atomic.Int32
	var failSave atomic.Bool
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		if failSave.Load() {
			return errors.New("simulated persist failure")
		}
		return nil
	}
	h := s.routes()

	postRegister := func(endpoint, mode, wakeupKey string) *httptest.ResponseRecorder {
		t.Helper()
		body := fmt.Sprintf(`{"endpoint":%q,"mode":%q,"wakeup_key":%q}`, endpoint, mode, wakeupKey)
		req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(body))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		return rec
	}

	ep := "https://ntfy.example/alice-slowpath"
	key1 := strings.Repeat("aa", 32)
	key2 := strings.Repeat("bb", 32)
	now := time.Now().UTC().Truncate(time.Second)
	freshSuccessAt := now.Add(-time.Hour)

	t.Run("mode_change", func(t *testing.T) {
		s.mu.Lock()
		s.users["alice"] = store.UserState{
			Devices: map[string]store.DeviceRecord{
				ep: {
					Endpoint:      ep,
					Mode:          "unified_push",
					WakeupKey:     key1,
					RegisteredAt:  now.Add(-2 * time.Hour),
					LastSuccessAt: freshSuccessAt,
				},
			},
		}
		s.mu.Unlock()

		before := saveCalls.Load()
		rec := postRegister(ep, "custom_mode", key1)
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d (%s)", rec.Code, rec.Body.String())
		}
		if saveCalls.Load() != before+1 {
			t.Fatalf("expected 1 save on mode change, got %d", saveCalls.Load()-before)
		}
		s.mu.RLock()
		got := s.users["alice"].Devices[ep]
		s.mu.RUnlock()
		if got.Mode != "custom_mode" || !got.LastSuccessAt.Equal(freshSuccessAt) {
			t.Fatalf("unexpected device after mode change: %+v", got)
		}
	})

	t.Run("wakeup_key_change", func(t *testing.T) {
		s.mu.Lock()
		s.users["alice"] = store.UserState{
			Devices: map[string]store.DeviceRecord{
				ep: {
					Endpoint:      ep,
					Mode:          "unified_push",
					WakeupKey:     key1,
					RegisteredAt:  now.Add(-2 * time.Hour),
					LastSuccessAt: freshSuccessAt,
				},
			},
		}
		s.mu.Unlock()

		before := saveCalls.Load()
		rec := postRegister(ep, "unified_push", key2)
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d (%s)", rec.Code, rec.Body.String())
		}
		if saveCalls.Load() != before+1 {
			t.Fatalf("expected 1 save on wakeup_key change, got %d", saveCalls.Load()-before)
		}
		s.mu.RLock()
		got := s.users["alice"].Devices[ep]
		s.mu.RUnlock()
		if got.WakeupKey != key2 || !got.LastSuccessAt.Equal(freshSuccessAt) {
			t.Fatalf("unexpected device after wakeup_key change: %+v", got)
		}
	})

	t.Run("stale_last_active_refreshes_registered_at", func(t *testing.T) {
		staleReg := now.Add(-deviceSuccessRefreshInterval - time.Hour)
		staleSuccess := now.Add(-deviceSuccessRefreshInterval - 2*time.Hour)
		s.mu.Lock()
		s.users["alice"] = store.UserState{
			Devices: map[string]store.DeviceRecord{
				ep: {
					Endpoint:      ep,
					Mode:          "unified_push",
					WakeupKey:     key1,
					RegisteredAt:  staleReg,
					LastSuccessAt: staleSuccess,
				},
			},
		}
		s.mu.Unlock()

		before := saveCalls.Load()
		rec := postRegister(ep, "unified_push", key1)
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d (%s)", rec.Code, rec.Body.String())
		}
		if saveCalls.Load() != before+1 {
			t.Fatalf("expected 1 save on stale lastActive refresh, got %d", saveCalls.Load()-before)
		}
		s.mu.RLock()
		got := s.users["alice"].Devices[ep]
		s.mu.RUnlock()
		if !got.RegisteredAt.After(staleReg) {
			t.Fatalf("expected RegisteredAt to refresh past %v, got %v", staleReg, got.RegisteredAt)
		}
		if !got.LastSuccessAt.Equal(staleSuccess) {
			t.Fatalf("expected LastSuccessAt preserved (%v), got %v", staleSuccess, got.LastSuccessAt)
		}
		// Verify device survives pruneStaleDevicesLocked after refresh.
		s.mu.Lock()
		pruned := s.pruneStaleDevicesLocked("alice", now.Add(deviceInactiveTTL-time.Hour))
		s.mu.Unlock()
		if pruned != 0 {
			t.Fatalf("expected refreshed device not to be pruned, pruned=%d", pruned)
		}
	})

	t.Run("recovering_consecutive_failures", func(t *testing.T) {
		s.mu.Lock()
		s.users["alice"] = store.UserState{
			Devices: map[string]store.DeviceRecord{
				ep: {
					Endpoint:            ep,
					Mode:                "unified_push",
					WakeupKey:           key1,
					RegisteredAt:        now.Add(-time.Hour),
					LastSuccessAt:       freshSuccessAt,
					ConsecutiveFailures: 3,
					LastFailureAt:       now.Add(-5 * time.Minute),
				},
			},
		}
		s.mu.Unlock()

		before := saveCalls.Load()
		rec := postRegister(ep, "unified_push", key1)
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d (%s)", rec.Code, rec.Body.String())
		}
		if saveCalls.Load() != before+1 {
			t.Fatalf("expected 1 save on recovering device, got %d", saveCalls.Load()-before)
		}
		s.mu.RLock()
		got := s.users["alice"].Devices[ep]
		s.mu.RUnlock()
		if got.ConsecutiveFailures != 0 || !got.LastFailureAt.IsZero() {
			t.Fatalf("expected failure state cleared, got failures=%d lastFailureAt=%v", got.ConsecutiveFailures, got.LastFailureAt)
		}
		if !got.LastSuccessAt.Equal(freshSuccessAt) {
			t.Fatalf("expected LastSuccessAt preserved (%v), got %v", freshSuccessAt, got.LastSuccessAt)
		}
	})

	t.Run("recovering_nonzero_last_failure_at_only", func(t *testing.T) {
		s.mu.Lock()
		s.users["alice"] = store.UserState{
			Devices: map[string]store.DeviceRecord{
				ep: {
					Endpoint:            ep,
					Mode:                "unified_push",
					WakeupKey:           key1,
					RegisteredAt:        now.Add(-time.Hour),
					LastSuccessAt:       freshSuccessAt,
					ConsecutiveFailures: 0,
					LastFailureAt:       now.Add(-5 * time.Minute),
				},
			},
		}
		s.mu.Unlock()

		before := saveCalls.Load()
		rec := postRegister(ep, "unified_push", key1)
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d (%s)", rec.Code, rec.Body.String())
		}
		if saveCalls.Load() != before+1 {
			t.Fatalf("expected 1 save when LastFailureAt is non-zero, got %d", saveCalls.Load()-before)
		}
		s.mu.RLock()
		got := s.users["alice"].Devices[ep]
		s.mu.RUnlock()
		if !got.LastFailureAt.IsZero() || !got.LastSuccessAt.Equal(freshSuccessAt) {
			t.Fatalf("expected LastFailureAt cleared and LastSuccessAt preserved, got %+v", got)
		}
	})

	t.Run("expired_sibling_pruned_during_unchanged_register", func(t *testing.T) {
		expiredEP := "https://ntfy.example/alice-expired-sibling"
		origRegAt := now.Add(-2 * time.Hour)
		s.mu.Lock()
		s.users["alice"] = store.UserState{
			Devices: map[string]store.DeviceRecord{
				ep: {
					Endpoint:      ep,
					Mode:          "unified_push",
					WakeupKey:     key1,
					RegisteredAt:  origRegAt,
					LastSuccessAt: freshSuccessAt,
				},
				expiredEP: {
					Endpoint:     expiredEP,
					Mode:         "unified_push",
					RegisteredAt: now.Add(-deviceInactiveTTL - time.Hour),
				},
			},
		}
		s.mu.Unlock()

		before := saveCalls.Load()
		rec := postRegister(ep, "unified_push", key1)
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d (%s)", rec.Code, rec.Body.String())
		}
		if saveCalls.Load() != before+1 {
			t.Fatalf("expected 1 save when expired sibling is pruned, got %d", saveCalls.Load()-before)
		}
		s.mu.RLock()
		_, hasExpired := s.users["alice"].Devices[expiredEP]
		got := s.users["alice"].Devices[ep]
		s.mu.RUnlock()
		if hasExpired {
			t.Fatal("expected expired sibling device to be pruned")
		}
		if !got.RegisteredAt.Equal(origRegAt) || !got.LastSuccessAt.Equal(freshSuccessAt) {
			t.Fatalf("expected unchanged target device to remain untouched, got %+v", got)
		}
	})

	t.Run("rollback_restores_prev_record_on_persist_failure", func(t *testing.T) {
		orig := store.DeviceRecord{
			Endpoint:            ep,
			Mode:                "unified_push",
			WakeupKey:           key1,
			RegisteredAt:        now.Add(-2 * time.Hour),
			LastSuccessAt:       freshSuccessAt,
			ConsecutiveFailures: 2,
			LastFailureAt:       now.Add(-10 * time.Minute),
		}
		s.mu.Lock()
		s.users["alice"] = store.UserState{
			Devices: map[string]store.DeviceRecord{ep: orig},
		}
		s.mu.Unlock()

		failSave.Store(true)
		defer failSave.Store(false)

		rec := postRegister(ep, "unified_push", key2)
		if rec.Code != http.StatusInternalServerError {
			t.Fatalf("expected 500 on persist failure, got %d", rec.Code)
		}
		s.mu.RLock()
		got := s.users["alice"].Devices[ep]
		s.mu.RUnlock()
		if got != orig {
			t.Fatalf("expected rollback to restore %+v, got %+v", orig, got)
		}
	})
}

func TestHandleSyncAccountsUnchangedRLockFastPath(t *testing.T) {
	ctx := t.Context()

	var saveCalls atomic.Int32
	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		return nil
	}
	h := s.routes()

	syncBody := `{"accounts":[{"id":"acc-1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a@ex.com","password":"pw1"},{"id":"acc-2","email":"b@ex.com","imap_host":"imap2.ex.com","imap_port":993,"imap_tls":"tls","username":"b@ex.com","password":"pw2"}]}`

	// 1. Initial sync persists once and starts watchers.
	req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(syncBody))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("initial sync: expected 200, got %d (%s)", rec.Code, rec.Body.String())
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected 1 saveState call on initial sync, got %d", got)
	}
	if got := s.watchers.ActiveCount("alice"); got != 2 {
		t.Fatalf("expected 2 active watchers after initial sync, got %d", got)
	}

	// 2. Hold s.mu.RLock() while sending an identical sync.
	// If handleSyncAccounts attempted s.mu.Lock(), this would deadlock.
	s.mu.RLock()
	done := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		req2 := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(syncBody))
		req2.Header.Set("Authorization", "Bearer tok-alice")
		rec2 := httptest.NewRecorder()
		h.ServeHTTP(rec2, req2)
		done <- rec2
	}()

	var respRec *httptest.ResponseRecorder
	select {
	case respRec = <-done:
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("unchanged handleSyncAccounts blocked on s.mu.Lock() while s.mu.RLock() was held")
	}
	s.mu.RUnlock()

	if respRec.Code != http.StatusOK {
		t.Fatalf("unchanged sync: expected 200, got %d (%s)", respRec.Code, respRec.Body.String())
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected 0 additional saveState calls on unchanged sync (1 total), got %d", got)
	}
	var payload struct {
		Status         string `json:"status"`
		User           string `json:"user"`
		Accounts       int    `json:"accounts"`
		ActiveWatchers int    `json:"active_watchers"`
	}
	if err := json.Unmarshal(respRec.Body.Bytes(), &payload); err != nil {
		t.Fatalf("decode response: %v", err)
	}
	if payload.Status != "synced" || payload.User != "alice" || payload.Accounts != 2 || payload.ActiveWatchers != 2 {
		t.Fatalf("unexpected unchanged sync response: %+v", payload)
	}

	// 3. Empty sync for an unknown user must not block on s.mu.RLock() and must not create a user entry.
	s.mu.RLock()
	emptyDone := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		reqEmpty := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(`{"accounts":[]}`))
		reqEmpty.Header.Set("Authorization", "Bearer tok-bob")
		recEmpty := httptest.NewRecorder()
		h.ServeHTTP(recEmpty, reqEmpty)
		emptyDone <- recEmpty
	}()

	var emptyRec *httptest.ResponseRecorder
	select {
	case emptyRec = <-emptyDone:
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("empty handleSyncAccounts for unknown user blocked on s.mu.Lock() while s.mu.RLock() was held")
	}
	_, bobExists := s.users["bob"]
	s.mu.RUnlock()

	if emptyRec.Code != http.StatusOK {
		t.Fatalf("empty sync for unknown user: expected 200, got %d (%s)", emptyRec.Code, emptyRec.Body.String())
	}
	if bobExists {
		t.Fatal("empty sync for unknown user must not create a s.users entry")
	}
	if err := json.Unmarshal(emptyRec.Body.Bytes(), &payload); err != nil {
		t.Fatalf("decode empty sync response: %v", err)
	}
	if payload.Status != "synced" || payload.User != "bob" || payload.Accounts != 0 || payload.ActiveWatchers != 0 {
		t.Fatalf("unexpected empty sync response: %+v", payload)
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected 0 saves on empty sync for unknown user (1 total), got %d", got)
	}

	// 4. Real change persists and updates watchers.
	updatedBody := `{"accounts":[{"id":"acc-1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a@ex.com","password":"pw1-updated"}]}`
	req3 := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(updatedBody))
	req3.Header.Set("Authorization", "Bearer tok-alice")
	rec3 := httptest.NewRecorder()
	h.ServeHTTP(rec3, req3)
	if rec3.Code != http.StatusOK {
		t.Fatalf("updated sync: expected 200, got %d (%s)", rec3.Code, rec3.Body.String())
	}
	if got := saveCalls.Load(); got != 2 {
		t.Fatalf("expected 2 total saveState calls after account update, got %d", got)
	}
	if got := s.watchers.ActiveCount("alice"); got != 1 {
		t.Fatalf("expected 1 active watcher after removing acc-2, got %d", got)
	}
}

func TestHandleDeleteAccountsEmptyRLockFastPath(t *testing.T) {
	ctx := t.Context()

	var saveCalls atomic.Int32
	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		return nil
	}
	h := s.routes()

	// 1. Delete for unknown user under s.mu.RLock() succeeds without blocking or creating user entry.
	s.mu.RLock()
	done := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		req := httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
		req.Header.Set("Authorization", "Bearer tok-bob")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		done <- rec
	}()

	var respRec *httptest.ResponseRecorder
	select {
	case respRec = <-done:
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("empty handleDeleteAccounts for unknown user blocked on s.mu.Lock() while s.mu.RLock() was held")
	}
	_, bobExists := s.users["bob"]
	s.mu.RUnlock()

	if respRec.Code != http.StatusOK {
		t.Fatalf("unknown user delete: expected 200, got %d (%s)", respRec.Code, respRec.Body.String())
	}
	if bobExists {
		t.Fatal("empty delete for unknown user must not create a s.users entry")
	}
	if got := saveCalls.Load(); got != 0 {
		t.Fatalf("expected 0 saveState calls on empty delete, got %d", got)
	}
	var payload struct {
		Status         string `json:"status"`
		User           string `json:"user"`
		ActiveWatchers int    `json:"active_watchers"`
	}
	if err := json.Unmarshal(respRec.Body.Bytes(), &payload); err != nil {
		t.Fatalf("decode response: %v", err)
	}
	if payload.Status != "cleared" || payload.User != "bob" || payload.ActiveWatchers != 0 {
		t.Fatalf("unexpected empty delete response: %+v", payload)
	}

	// 2. Sync an account for alice, then delete it -> persists and stops watchers.
	syncBody := `{"accounts":[{"id":"acc-1","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a@ex.com","password":"pw1"}]}`
	reqSync := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(syncBody))
	reqSync.Header.Set("Authorization", "Bearer tok-alice")
	recSync := httptest.NewRecorder()
	h.ServeHTTP(recSync, reqSync)
	if recSync.Code != http.StatusOK || s.watchers.ActiveCount("alice") != 1 {
		t.Fatalf("setup sync failed: code=%d watchers=%d", recSync.Code, s.watchers.ActiveCount("alice"))
	}

	reqDel := httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
	reqDel.Header.Set("Authorization", "Bearer tok-alice")
	recDel := httptest.NewRecorder()
	h.ServeHTTP(recDel, reqDel)
	if recDel.Code != http.StatusOK {
		t.Fatalf("first delete: expected 200, got %d (%s)", recDel.Code, recDel.Body.String())
	}
	if got := s.watchers.ActiveCount("alice"); got != 0 {
		t.Fatalf("expected 0 watchers after delete, got %d", got)
	}
	if got := saveCalls.Load(); got != 2 {
		t.Fatalf("expected 2 saveState calls (sync + delete), got %d", got)
	}

	// 3. Second delete when accounts are already empty must not block on s.mu.RLock() or persist.
	s.mu.RLock()
	done2 := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		req := httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		done2 <- rec
	}()

	var respRec2 *httptest.ResponseRecorder
	select {
	case respRec2 = <-done2:
	case <-time.After(time.Second):
		s.mu.RUnlock()
		t.Fatal("repeat handleDeleteAccounts blocked on s.mu.Lock() while s.mu.RLock() was held")
	}
	s.mu.RUnlock()

	if respRec2.Code != http.StatusOK {
		t.Fatalf("repeat delete: expected 200, got %d (%s)", respRec2.Code, respRec2.Body.String())
	}
	if got := saveCalls.Load(); got != 2 {
		t.Fatalf("expected 0 additional saveState calls on repeat delete (2 total), got %d", got)
	}
}

func BenchmarkHandleSyncAccountsIdempotent(b *testing.B) {
	prevLogOut := log.Writer()
	log.SetOutput(io.Discard)
	defer log.SetOutput(prevLogOut)

	ctx := b.Context()
	statePath := filepath.Join(b.TempDir(), "state.enc")
	encStore, err := store.NewEncryptedStore(statePath, strings.Repeat("77", 32))
	if err != nil {
		b.Fatalf("NewEncryptedStore: %v", err)
	}
	defer encStore.Close()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})
	defer s.shutdownPersister()
	s.ipLimiter = nil
	s.userLimiter = nil

	var saveCalls atomic.Int64
	s.saveState = func(st store.PersistentState) error {
		saveCalls.Add(1)
		return encStore.Save(st)
	}

	h := s.routes()
	syncBody := []byte(`{"accounts":[` +
		`{"id":"acc-1","email":"a1@ex.com","imap_host":"imap1.ex.com","imap_port":993,"imap_tls":"tls","username":"a1@ex.com","password":"pw1"},` +
		`{"id":"acc-2","email":"a2@ex.com","imap_host":"imap2.ex.com","imap_port":993,"imap_tls":"tls","username":"a2@ex.com","password":"pw2"},` +
		`{"id":"acc-3","email":"a3@ex.com","imap_host":"imap3.ex.com","imap_port":993,"imap_tls":"tls","username":"a3@ex.com","password":"pw3"},` +
		`{"id":"acc-4","email":"a4@ex.com","imap_host":"imap4.ex.com","imap_port":993,"imap_tls":"tls","username":"a4@ex.com","password":"pw4"}` +
		`]}`)

	// Initial sync populates accounts and starts watchers.
	initReq := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewReader(syncBody))
	initReq.Header.Set("Authorization", "Bearer tok-alice")
	initRec := httptest.NewRecorder()
	h.ServeHTTP(initRec, initReq)
	if initRec.Code != http.StatusOK {
		b.Fatalf("initial sync failed: %d (%s)", initRec.Code, initRec.Body.String())
	}

	beforeSaves := saveCalls.Load()
	b.ReportAllocs()
	for b.Loop() {
		req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewReader(syncBody))
		req.Header.Set("Authorization", "Bearer tok-alice")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			b.Fatalf("idempotent sync failed: %d (%s)", rec.Code, rec.Body.String())
		}
	}
	totalSaves := saveCalls.Load() - beforeSaves
	b.ReportMetric(float64(totalSaves)/float64(b.N), "saves/op")
}

func TestAsyncPersistCoalescesStaggeredBurst(t *testing.T) {
	ctx := t.Context()

	statePath := filepath.Join(t.TempDir(), "state.enc")
	encKey := strings.Repeat("88", 32)
	encStore, err := store.NewEncryptedStore(statePath, encKey)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	defer encStore.Close()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, encStore, imap.NewManager(fakeWatcher{}), &countingProvider{})

	var saveCalls atomic.Int32
	saveDone := make(chan struct{}, 16)
	s.saveState = func(st store.PersistentState) error {
		saveCalls.Add(1)
		err := encStore.Save(st)
		select {
		case saveDone <- struct{}{}:
		default:
		}
		return err
	}

	const updates = 16
	const step = 25 * time.Millisecond // 15 intervals = 375 ms burst
	now := time.Now().UTC().Truncate(time.Second)

	for i := range updates {
		if i > 0 {
			time.Sleep(step)
		}
		ep := fmt.Sprintf("https://ntfy.example/burst-%d", i)
		s.mu.Lock()
		u := s.ensureUserLocked("alice")
		u.Devices[ep] = store.DeviceRecord{
			Endpoint:      ep,
			Mode:          "unified_push",
			RegisteredAt:  now,
			LastSuccessAt: now,
		}
		s.users["alice"] = u
		s.stateSeq++
		seq := s.stateSeq
		s.mu.Unlock()

		s.markDirtyAsync(seq)
	}

	// Wait for the coalescing window to flush naturally without forcing shutdown early.
	select {
	case <-saveDone:
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for coalesced async burst save")
	}
	s.shutdownPersister()

	if calls := saveCalls.Load(); calls < 1 || calls > 2 {
		t.Fatalf("expected 16 staggered async updates over 375ms to coalesce into 1 or 2 saves, got %d", calls)
	}

	loaded, err := encStore.Load()
	if err != nil {
		t.Fatalf("encStore.Load: %v", err)
	}
	if got := len(loaded.Users["alice"].Devices); got != updates {
		t.Fatalf("expected all %d devices persisted after burst, got %d", updates, got)
	}
}

func TestAsyncPersistFlushesWithinMaxWaitCapWithoutStarvation(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.persistCoalesceDelay = 80 * time.Millisecond
	s.persistCoalesceMaxWait = 180 * time.Millisecond

	var saveCalls atomic.Int32
	firstSave := make(chan time.Time, 1)
	s.saveState = func(_ store.PersistentState) error {
		saveCalls.Add(1)
		select {
		case firstSave <- time.Now():
		default:
		}
		return nil
	}

	stopUpdates := make(chan struct{})
	var wg sync.WaitGroup
	start := time.Now()
	wg.Go(func() {
		ticker := time.NewTicker(20 * time.Millisecond)
		defer ticker.Stop()
		for i := 0; ; i++ {
			s.mu.Lock()
			s.stateSeq++
			seq := s.stateSeq
			s.mu.Unlock()
			s.markDirtyAsync(seq)

			select {
			case <-stopUpdates:
				return
			case <-ticker.C:
			}
		}
	})

	var flushedAt time.Time
	select {
	case flushedAt = <-firstSave:
	case <-time.After(time.Second):
		close(stopUpdates)
		wg.Wait()
		s.shutdownPersister()
		t.Fatal("async persister starved under continuous updates and did not flush within max wait cap")
	}

	close(stopUpdates)
	wg.Wait()
	s.shutdownPersister()

	elapsed := flushedAt.Sub(start)
	if elapsed < 120*time.Millisecond || elapsed > 500*time.Millisecond {
		t.Fatalf("expected first flush near max wait cap (~180ms), got %s", elapsed)
	}
	if calls := saveCalls.Load(); calls < 1 {
		t.Fatalf("expected at least 1 save call, got %d", calls)
	}
}

func TestPersistSyncWakesCoalescingLoopImmediatelyInSingleSave(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	s.persistCoalesceDelay = 5 * time.Second
	s.persistCoalesceMaxWait = 10 * time.Second

	var (
		saveCalls atomic.Int32
		lastMu    sync.Mutex
		lastSaved store.PersistentState
	)
	s.saveState = func(st store.PersistentState) error {
		saveCalls.Add(1)
		lastMu.Lock()
		lastSaved = st
		lastMu.Unlock()
		return nil
	}
	h := s.routes()

	now := time.Now().UTC().Truncate(time.Second)
	epAsync := "https://ntfy.example/async-stale"
	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			epAsync: {
				Endpoint:     epAsync,
				Mode:         "unified_push",
				RegisteredAt: now.Add(-48 * time.Hour),
			},
		},
	}
	s.mu.Unlock()

	// Trigger an async update that enters the 5s coalescing window.
	s.recordDeliveryOutcome("alice", epAsync, now, nil)
	time.Sleep(25 * time.Millisecond)
	if got := saveCalls.Load(); got != 0 {
		t.Fatalf("expected 0 saves while coalescing, got %d", got)
	}

	// Send a synchronous HTTP mutation; it must wake the loop immediately and complete in 1 Save.
	epSync := "https://ntfy.example/sync-new"
	start := time.Now()
	req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(`{"endpoint":"`+epSync+`"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	elapsed := time.Since(start)
	s.shutdownPersister()

	if rec.Code != http.StatusOK {
		t.Fatalf("expected HTTP 200, got %d (%s)", rec.Code, rec.Body.String())
	}
	if elapsed >= 500*time.Millisecond {
		t.Fatalf("persistSync waited on async coalescing window (%s)", elapsed)
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected exactly 1 Save covering both async and sync updates, got %d", got)
	}

	lastMu.Lock()
	devs := lastSaved.Users["alice"].Devices
	lastMu.Unlock()
	if _, ok := devs[epSync]; !ok {
		t.Fatal("expected synced device to be present in persisted snapshot")
	}
	asyncRec, ok := devs[epAsync]
	if !ok || !asyncRec.LastSuccessAt.Equal(now) {
		t.Fatalf("expected pending async LastSuccessAt=%v in single persisted snapshot, got %+v", now, asyncRec)
	}
}

func TestShutdownPersisterWakesCoalescingLoopImmediately(t *testing.T) {
	ctx := t.Context()

	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.persistCoalesceDelay = 5 * time.Second
	s.persistCoalesceMaxWait = 10 * time.Second

	var (
		saveCalls atomic.Int32
		lastMu    sync.Mutex
		lastSaved store.PersistentState
	)
	s.saveState = func(st store.PersistentState) error {
		saveCalls.Add(1)
		lastMu.Lock()
		lastSaved = st
		lastMu.Unlock()
		return nil
	}

	now := time.Now().UTC().Truncate(time.Second)
	epLive := "https://ntfy.example/shutdown-live"
	epGone := "https://ntfy.example/shutdown-gone"
	s.mu.Lock()
	s.users["alice"] = store.UserState{
		Devices: map[string]store.DeviceRecord{
			epLive: {Endpoint: epLive, Mode: "unified_push", RegisteredAt: now.Add(-48 * time.Hour)},
			epGone: {Endpoint: epGone, Mode: "unified_push", RegisteredAt: now.Add(-48 * time.Hour)},
		},
	}
	s.mu.Unlock()

	s.recordDeliveryOutcome("alice", epLive, now, nil)
	if pruned, _ := s.recordDeliveryOutcome("alice", epGone, now, &relay.HTTPStatusError{StatusCode: http.StatusGone}); !pruned {
		t.Fatal("expected epGone to be pruned")
	}

	time.Sleep(25 * time.Millisecond)
	if got := saveCalls.Load(); got != 0 {
		t.Fatalf("expected 0 saves while coalescing before shutdown, got %d", got)
	}

	start := time.Now()
	s.shutdownPersister()
	elapsed := time.Since(start)

	if elapsed >= 500*time.Millisecond {
		t.Fatalf("shutdownPersister waited on async coalescing window (%s)", elapsed)
	}
	if got := saveCalls.Load(); got != 1 {
		t.Fatalf("expected exactly 1 Save during shutdown flush, got %d", got)
	}

	lastMu.Lock()
	devs := lastSaved.Users["alice"].Devices
	lastMu.Unlock()
	if _, stillPresent := devs[epGone]; stillPresent {
		t.Fatal("expected pruned device epGone to be absent after shutdown flush")
	}
	liveRec, ok := devs[epLive]
	if !ok || !liveRec.LastSuccessAt.Equal(now) {
		t.Fatalf("expected epLive LastSuccessAt=%v after shutdown flush, got %+v", now, liveRec)
	}
}
