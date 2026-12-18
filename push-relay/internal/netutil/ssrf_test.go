// SPDX-License-Identifier: AGPL-3.0-only
package netutil

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"net/url"
	"strings"
	"testing"
)

func TestIsBlockedIP(t *testing.T) {
	blocked := []string{
		"127.0.0.1",
		"127.255.255.254",
		"::1",
		"::ffff:127.0.0.1",
		"10.0.0.1",
		"172.16.0.1",
		"192.168.1.10",
		"fc00::1",
		"fd12:3456::1",
		"169.254.169.254",
		"::ffff:169.254.169.254",
		"fe80::1",
		"0.0.0.0",
		"0.1.2.3",
		"::",
		"224.0.0.1",
		"ff02::1",
		"100.64.0.1",
		"198.18.0.1",
		"198.19.255.254",
		"64:ff9b::7f00:1",
		"64:ff9b:1::1",
		"2002:7f00:1::1",
		"255.255.255.255",
	}
	for _, raw := range blocked {
		ip := netip.MustParseAddr(raw)
		if !IsBlockedIP(ip) {
			t.Errorf("expected %s to be blocked", raw)
		}
	}

	allowed := []string{
		"1.1.1.1",
		"8.8.8.8",
		"93.184.216.34",
		"2606:4700:4700::1111",
	}
	for _, raw := range allowed {
		ip := netip.MustParseAddr(raw)
		if IsBlockedIP(ip) {
			t.Errorf("expected %s to be allowed", raw)
		}
	}
}

func TestValidateIMAPHostPortAndEndpointURL(t *testing.T) {
	if err := ValidateIMAPHostPort("imap.gmail.com", 993); err != nil {
		t.Fatalf("expected public IMAP host to pass: %v", err)
	}
	for _, tc := range []struct {
		host string
		port int
	}{
		{"127.0.0.1", 993},
		{"::1", 993},
		{"169.254.169.254", 993},
		{"10.0.0.5", 993},
		{"localhost", 993},
		{"mail.internal", 993},
		{"imap.gmail.com", 0},
		{"imap.gmail.com", 70000},
	} {
		if err := ValidateIMAPHostPort(tc.host, tc.port); err == nil {
			t.Errorf("expected ValidateIMAPHostPort(%q, %d) to fail", tc.host, tc.port)
		}
	}

	if err := ValidatePushEndpointURL("https://ntfy.example/topic123"); err != nil {
		t.Fatalf("expected public https endpoint to pass: %v", err)
	}
	for _, bad := range []string{
		"http://ntfy.example/topic",
		"https://127.0.0.1/topic",
		"https://[::1]/topic",
		"https://169.254.169.254/latest/meta-data/",
		"https://192.168.1.1/up",
		"https://localhost/up",
		"https://user:pass@ntfy.example/up",
	} {
		if err := ValidatePushEndpointURL(bad); err == nil {
			t.Errorf("expected ValidatePushEndpointURL(%q) to fail", bad)
		}
	}
}

func TestSafeDialerBlocksLoopbackUnlessOptedIn(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()

	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			_ = c.Close()
		}
	}()

	d := SafeDialer{}
	if _, err := d.DialContext(context.Background(), "tcp", ln.Addr().String()); err == nil {
		t.Fatal("expected SafeDialer to block loopback target by default")
	}

	t.Setenv("ALLOW_PRIVATE_TARGETS", "1")
	conn, err := d.DialContext(context.Background(), "tcp", ln.Addr().String())
	if err != nil {
		t.Fatalf("expected SafeDialer to allow loopback with ALLOW_PRIVATE_TARGETS=1: %v", err)
	}
	_ = conn.Close()
}

func TestRedactAccountIDAndSanitizeError(t *testing.T) {
	rawID := "alice@example.com-secret-id"
	redacted := RedactAccountID(rawID)
	if len(redacted) != 12 {
		t.Fatalf("expected 12-hex redacted account ID, got %q", redacted)
	}
	if strings.Contains(redacted, "alice") || strings.Contains(redacted, "example") {
		t.Fatalf("redacted account ID leaked raw input: %q", redacted)
	}
	if RedactAccountID("") != "<empty>" {
		t.Fatalf("expected <empty> for empty account ID")
	}

	urlErr := &url.Error{
		Op:  "Post",
		URL: "https://user:supersecret@ntfy.example/private-topic-token",
		Err: errors.New("connection refused"),
	}
	sanitized := SanitizeError(urlErr)
	if sanitized == nil {
		t.Fatal("expected non-nil sanitized error")
	}
	msg := sanitized.Error()
	if strings.Contains(msg, "supersecret") || strings.Contains(msg, "private-topic-token") || strings.Contains(msg, "ntfy.example") {
		t.Fatalf("SanitizeError leaked URL/credentials: %q", msg)
	}
	if !strings.Contains(msg, "connection refused") {
		t.Fatalf("SanitizeError lost underlying cause: %q", msg)
	}
}
