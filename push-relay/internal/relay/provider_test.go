// SPDX-License-Identifier: AGPL-3.0-only
package relay

import (
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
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

func TestUnifiedPushProviderReusesKeepAliveConnection(t *testing.T) {
	t.Setenv("ALLOW_PRIVATE_TARGETS", "1")

	var newConns atomic.Int32
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		// Non-empty response body (like ntfy) must be drained for HTTP/1.1 connection reuse.
		_, _ = w.Write([]byte(`{"id":"msg-123","event":"message","topic":"up-test"}`))
	}))
	srv.Config.ConnState = func(_ net.Conn, state http.ConnState) {
		if state == http.StateNew {
			newConns.Add(1)
		}
	}
	srv.Start()
	defer srv.Close()

	p := NewUnifiedPushProvider()
	for i := 0; i < 5; i++ {
		if err := p.Send(context.Background(), srv.URL, WakeupPayload{AccountID: "acc-1", UID: uint32(i + 1)}); err != nil {
			t.Fatalf("Send #%d failed: %v", i, err)
		}
	}
	if got := newConns.Load(); got != 1 {
		t.Fatalf("expected HTTP keep-alive connection reuse (1 TCP conn), got %d new conns", got)
	}
}

func TestUnifiedPushProviderDisablesEnvProxy(t *testing.T) {
	t.Setenv("ALLOW_PRIVATE_TARGETS", "1")
	t.Setenv("HTTP_PROXY", "http://127.0.0.1:1")
	t.Setenv("HTTPS_PROXY", "http://127.0.0.1:1")

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))
	defer srv.Close()

	p := NewUnifiedPushProvider()
	tr, ok := p.Client.Transport.(*http.Transport)
	if !ok {
		t.Fatalf("expected *http.Transport, got %T", p.Client.Transport)
	}
	if tr.Proxy != nil {
		t.Fatal("expected transport.Proxy to be explicitly nil to prevent SSRF proxy bypass")
	}
	if err := p.Send(context.Background(), srv.URL, WakeupPayload{AccountID: "acc-1"}); err != nil {
		t.Fatalf("Send should ignore HTTP_PROXY/HTTPS_PROXY, got error: %v", err)
	}
}

func TestUnifiedPushProviderSanitizesURLErrors(t *testing.T) {
	p := NewUnifiedPushProvider()
	secretEndpoint := "https://127.0.0.1:1/secret-up-topic-xyz123?token=topsecret"
	err := p.Send(context.Background(), secretEndpoint, WakeupPayload{AccountID: "acc-1"})
	if err == nil {
		t.Fatal("expected error for blocked loopback endpoint")
	}
	msg := err.Error()
	if strings.Contains(msg, "secret-up-topic-xyz123") || strings.Contains(msg, "topsecret") {
		t.Fatalf("Send error leaked secret UnifiedPush URL/token: %q", msg)
	}
}

func BenchmarkUnifiedPushProviderSend(b *testing.B) {
	b.Setenv("ALLOW_PRIVATE_TARGETS", "1")
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	defer srv.Close()

	p := NewUnifiedPushProvider()
	payload := WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX", UID: 42, Timestamp: 1765900000}
	ctx := context.Background()

	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if err := p.Send(ctx, srv.URL, payload); err != nil {
			b.Fatalf("Send: %v", err)
		}
	}
}

func TestUnifiedPushProviderAuthTokenHostScoped(t *testing.T) {
	t.Setenv("ALLOW_PRIVATE_TARGETS", "1")
	var gotAuth string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		w.WriteHeader(http.StatusOK)
	}))
	defer srv.Close()

	ctx := context.Background()
	payload := WakeupPayload{AccountID: "acc-1", Mailbox: "INBOX", UID: 1}

	// Empty AuthHosts must fail closed (never send token).
	pEmpty := NewUnifiedPushProvider()
	pEmpty.AuthToken = "tk_secret_test"
	if err := pEmpty.Send(ctx, srv.URL, payload); err != nil {
		t.Fatalf("Send with empty AuthHosts: %v", err)
	}
	if gotAuth != "" {
		t.Fatalf("expected no Authorization header with empty AuthHosts, got %q", gotAuth)
	}

	// Non-matching host must NOT receive token.
	pOther := NewUnifiedPushProvider()
	pOther.AuthToken = "tk_secret_test"
	pOther.AuthHosts = []string{"ntfy.xeed.ink"}
	if err := pOther.Send(ctx, srv.URL, payload); err != nil {
		t.Fatalf("Send with non-matching host: %v", err)
	}
	if gotAuth != "" {
		t.Fatalf("expected no Authorization header for non-matching host, got %q", gotAuth)
	}

	// Matching host (case-insensitive) receives Bearer token.
	pMatch := NewUnifiedPushProvider()
	pMatch.AuthToken = "tk_secret_test"
	pMatch.AuthHosts = []string{"127.0.0.1"}
	if err := pMatch.Send(ctx, srv.URL, payload); err != nil {
		t.Fatalf("Send with matching host: %v", err)
	}
	if gotAuth != "Bearer tk_secret_test" {
		t.Fatalf("expected Authorization 'Bearer tk_secret_test', got %q", gotAuth)
	}
}
