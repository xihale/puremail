// SPDX-License-Identifier: AGPL-3.0-only
package relay

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestUnifiedPushProviderSend(t *testing.T) {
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

func TestFCMProviderStubReturnsError(t *testing.T) {
	p := &FCMProvider{ProjectID: "demo"}
	if err := p.Send(context.Background(), "token", WakeupPayload{AccountID: "acc-1"}); err == nil {
		t.Fatal("expected stub error from FCMProvider")
	}
}
