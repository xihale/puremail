// SPDX-License-Identifier: AGPL-3.0-only
package relay

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
)

func TestUnifiedPushProviderSend(t *testing.T) {
	t.Setenv("ALLOW_PRIVATE_TARGETS", "1")

	var received WakeupPayload
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			t.Errorf("expected POST, got %s", r.Method)
		}
		if err := json.NewDecoder(r.Body).Decode(&received); err != nil {
			t.Errorf("decode payload: %v", err)
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		w.WriteHeader(http.StatusCreated)
	}))
	defer srv.Close()

	p := NewUnifiedPushProvider()
	err := p.Send(context.Background(), srv.URL, WakeupPayload{
		AccountID: "acc-1",
		Mailbox:   "INBOX",
		UID:       99,
		Timestamp: 1765900000,
	})
	if err != nil {
		t.Fatalf("Send failed: %v", err)
	}
	if received.AccountID != "acc-1" || received.Mailbox != "INBOX" || received.UID != 99 {
		t.Fatalf("unexpected payload: %+v", received)
	}
}

func TestUnifiedPushProviderBlocksLoopbackSSRF(t *testing.T) {
	var hit atomic.Bool
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		hit.Store(true)
		w.WriteHeader(http.StatusOK)
	}))
	defer srv.Close()

	p := NewUnifiedPushProvider()
	if err := p.Send(context.Background(), srv.URL, WakeupPayload{AccountID: "acc-1"}); err == nil {
		t.Fatal("expected SSRF block error for loopback endpoint")
	}
	if hit.Load() {
		t.Fatal("loopback server should never have been contacted")
	}
}

func TestUnifiedPushProviderDisablesRedirects(t *testing.T) {
	t.Setenv("ALLOW_PRIVATE_TARGETS", "1")

	var targetHit atomic.Bool
	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		targetHit.Store(true)
		w.WriteHeader(http.StatusOK)
	}))
	defer target.Close()

	redirector := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, target.URL, http.StatusFound)
	}))
	defer redirector.Close()

	p := NewUnifiedPushProvider()
	if err := p.Send(context.Background(), redirector.URL, WakeupPayload{AccountID: "acc-1"}); err == nil {
		t.Fatal("expected error when distributor returns HTTP 302 redirect")
	}
	if targetHit.Load() {
		t.Fatal("redirect target must never be contacted")
	}
}
