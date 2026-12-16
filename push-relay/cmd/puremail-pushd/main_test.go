// SPDX-License-Identifier: AGPL-3.0-only
package main

import (
	"bytes"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestRelayServerAuthAndDeviceLifecycle(t *testing.T) {
	s := newRelayServer("secret-token")
	h := s.routes()

	// Unauthorized healthz
	req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 without token, got %d", rec.Code)
	}

	// Authorized healthz
	req = httptest.NewRequest(http.MethodGet, "/healthz", nil)
	req.Header.Set("Authorization", "Bearer secret-token")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 with valid token, got %d", rec.Code)
	}

	// Register device
	body := bytes.NewBufferString(`{"endpoint":"https://ntfy.sh/up_test","mode":"unified_push"}`)
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/register", body)
	req.Header.Set("Authorization", "Bearer secret-token")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on register, got %d", rec.Code)
	}
	if len(s.devices) != 1 {
		t.Fatalf("expected 1 registered device, got %d", len(s.devices))
	}

	// Unregister device
	body = bytes.NewBufferString(`{"endpoint":"https://ntfy.sh/up_test"}`)
	req = httptest.NewRequest(http.MethodPost, "/v1/devices/unregister", body)
	req.Header.Set("Authorization", "Bearer secret-token")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on unregister, got %d", rec.Code)
	}
	if len(s.devices) != 0 {
		t.Fatalf("expected 0 registered devices after unregister, got %d", len(s.devices))
	}
}
