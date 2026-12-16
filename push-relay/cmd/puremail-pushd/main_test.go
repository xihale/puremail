// SPDX-License-Identifier: AGPL-3.0-only
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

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
