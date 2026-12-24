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
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	if rec.Header().Get("Referrer-Policy") != "no-referrer" {
		t.Fatalf("missing Referrer-Policy header")
	}
	if rec.Header().Get("Content-Security-Policy") != "default-src 'none'" {
		t.Fatalf("missing Content-Security-Policy header")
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

func TestSSRFRejectionOnRegisterAndSyncAccounts(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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

	s.mu.RLock()
	_, oldExists := s.lastWakeup["alice:acc-old"]
	_, keepExists := s.lastWakeup["alice:acc-keep"]
	s.mu.RUnlock()
	if oldExists {
		t.Fatal("expected expired lastWakeup entry alice:acc-old to be pruned by TTL")
	}
	if !keepExists {
		t.Fatal("expected fresh lastWakeup entry alice:acc-keep to exist")
	}

	// Unregistering the last device prunes remaining lastWakeup entries for alice.
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/unregister", bytes.NewBufferString(`{"endpoint":"https://ntfy.example/a"}`))
	req.Header.Set("Authorization", "Bearer tok-alice")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("unregister failed: %d", rec.Code)
	}

	s.mu.RLock()
	remaining := len(s.lastWakeup)
	s.mu.RUnlock()
	if remaining != 0 {
		t.Fatalf("expected lastWakeup map to be empty after last device unregistered, got %d", remaining)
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	provider := &slowProvider{delay: 60 * time.Millisecond}
	tokens := parseAuthTokens("alice:tok-alice", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), provider)
	s.wakeupDebounce = 0

	devs := make(map[string]store.DeviceRecord, 6)
	for i := 0; i < 6; i++ {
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob,carol:tok-carol,dave:tok-dave", "tok-legacy")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = nil
	s.userLimiter = nil
	h := s.routes()

	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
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

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	for i := 0; i < 8; i++ {
		wg.Add(2)
		go func(n int) {
			defer wg.Done()
			body := fmt.Sprintf(`{"accounts":[{"id":"acc-%d","email":"a@ex.com","imap_host":"imap.ex.com","imap_port":993,"imap_tls":"tls","username":"a","password":"pw"}]}`, n)
			req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(body))
			req.Header.Set("Authorization", "Bearer tok-alice")
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				t.Errorf("sync #%d status %d", n, rec.Code)
			}
		}(i)
		go func() {
			defer wg.Done()
			req := httptest.NewRequest(http.MethodDelete, "/v1/accounts", nil)
			req.Header.Set("Authorization", "Bearer tok-alice")
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				t.Errorf("delete status %d", rec.Code)
			}
		}()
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	tokens := parseAuthTokens("alice:tok-alice,bob:tok-bob", "")
	s := newRelayServer(ctx, tokens, nil, imap.NewManager(fakeWatcher{}), &countingProvider{})
	s.ipLimiter = newKeyRateLimiter(0.01, 2)
	s.userLimiter = newKeyRateLimiter(100, 100)
	h := s.routes()

	// 1. Per-IP rate limit triggers 429 on 3rd request from same IP.
	for i := 0; i < 3; i++ {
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
	for i := 0; i < 3; i++ {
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	for i := 0; i < 8; i++ {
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			<-startBarrier
			body := fmt.Sprintf(`{"endpoint":"https://ntfy.example/concurrent-%d"}`, id)
			req := httptest.NewRequest(http.MethodPost, "/v1/devices/register", bytes.NewBufferString(body))
			req.Header.Set("Authorization", "Bearer tok-alice")
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				errs <- fmt.Errorf("worker %d: status %d (%s)", id, rec.Code, rec.Body.String())
			}
		}(i)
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	for i := 0; i < 2; i++ {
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
		wg.Add(1)
		go func(idx int, tok, body string) {
			defer wg.Done()
			<-startBarrier
			req := httptest.NewRequest(http.MethodPost, "/v1/accounts/sync", bytes.NewBufferString(body))
			req.Header.Set("Authorization", "Bearer "+tok)
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			codes[idx] = rec.Code
		}(i, tc.tok, tc.body)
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	saverWG.Add(1)
	go func() {
		defer saverWG.Done()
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
	}()
	<-saverStarted

	// Trigger runPersistLoop via bob's stale device delivery while background disk flushes are active.
	if err := s.dispatchWakeup(ctx, "bob", relay.WakeupPayload{AccountID: "acc-bob", Mailbox: "INBOX"}); err != nil {
		t.Fatalf("bob dispatchWakeup: %v", err)
	}

	// Healthy wakeups for alice and /healthz checks must complete without stalling on disk fsync.
	const iterations = 20
	start := time.Now()
	for i := 0; i < iterations; i++ {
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

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	wg.Add(1)
	go func() {
		defer wg.Done()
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
	}()
	<-started

	payload := relay.WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX"}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if err := s.dispatchWakeup(ctx, "alice", payload); err != nil {
			b.Fatalf("dispatchWakeup: %v", err)
		}
	}
	b.StopTimer()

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
	for k, v := range w.starts {
		out[k] = v
	}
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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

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
