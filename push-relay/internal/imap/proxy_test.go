// SPDX-License-Identifier: AGPL-3.0-only
package imap

import (
	"bufio"
	"context"
	"io"
	"net"
	"strings"
	"sync/atomic"
	"testing"
)

func TestProxyConfigHostRouting(t *testing.T) {
	cfg := ProxyConfig{
		ProxyURL:   "socks5h://127.0.0.1:7890",
		ProxyHosts: []string{"gmail.com", "googlemail.com"},
		NoProxy:    []string{"qq.com"},
	}
	if err := cfg.Validate(); err != nil {
		t.Fatalf("Validate failed: %v", err)
	}
	if !cfg.ShouldProxy("imap.gmail.com") {
		t.Fatal("expected imap.gmail.com to be proxied")
	}
	if !cfg.ShouldProxy("googlemail.com") {
		t.Fatal("expected googlemail.com to be proxied")
	}
	if cfg.ShouldProxy("imap.qq.com") {
		t.Fatal("expected imap.qq.com to stay direct")
	}
	if cfg.ShouldProxy("imap.fastmail.com") {
		t.Fatal("expected non-allowlisted host to stay direct when ProxyHosts is set")
	}

	// Global proxy with NoProxy override
	global := ProxyConfig{
		ProxyURL: "http://127.0.0.1:7890",
		NoProxy:  []string{"*.qq.com", ".163.com"},
	}
	global.NoProxy = splitHostPatterns("*.qq.com,.163.com")
	if !global.ShouldProxy("imap.gmail.com") {
		t.Fatal("expected global proxy for imap.gmail.com")
	}
	if global.ShouldProxy("imap.qq.com") || global.ShouldProxy("imap.163.com") {
		t.Fatal("expected NoProxy hosts to bypass global proxy")
	}

	// Invalid scheme rejected
	bad := ProxyConfig{ProxyURL: "ftp://127.0.0.1:21"}
	if err := bad.Validate(); err == nil {
		t.Fatal("expected Validate error for unsupported scheme")
	}
}

func TestSOCKS5hConnectHandshake(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()

	gotTarget := make(chan string, 1)
	go func() {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		defer conn.Close()

		// Read greeting: 0x05 0x02 0x00 0x02
		buf := make([]byte, 4)
		if _, err := io.ReadFull(conn, buf); err != nil {
			return
		}
		// Select username/password auth (0x02)
		_, _ = conn.Write([]byte{0x05, 0x02})

		// Read RFC 1929 auth
		verLen := make([]byte, 2)
		if _, err := io.ReadFull(conn, verLen); err != nil {
			return
		}
		u := make([]byte, verLen[1])
		_, _ = io.ReadFull(conn, u)
		pLen := make([]byte, 1)
		_, _ = io.ReadFull(conn, pLen)
		p := make([]byte, pLen[0])
		_, _ = io.ReadFull(conn, p)
		if string(u) != "alice" || string(p) != "secret" {
			_, _ = conn.Write([]byte{0x01, 0x01})
			return
		}
		_, _ = conn.Write([]byte{0x01, 0x00})

		// Read CONNECT request (ATYP=0x01 IPv4 for locally validated IP)
		hdr := make([]byte, 4)
		if _, err := io.ReadFull(conn, hdr); err != nil {
			return
		}
		if hdr[3] != 0x01 {
			return
		}
		ipBytes := make([]byte, 4)
		if _, err := io.ReadFull(conn, ipBytes); err != nil {
			return
		}
		portBytes := make([]byte, 2)
		_, _ = io.ReadFull(conn, portBytes)
		gotTarget <- net.IP(ipBytes).String()

		// Reply success (0x05 0x00 0x00 0x01 127.0.0.1 0)
		_, _ = conn.Write([]byte{0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0})
		_, _ = conn.Write([]byte("HELLO"))
	}()

	cfg := ProxyConfig{ProxyURL: "socks5h://alice:secret@" + ln.Addr().String()}
	conn, usedProxy, err := cfg.DialContext(context.Background(), "93.184.216.34:993")
	if err != nil {
		t.Fatalf("DialContext socks5h failed: %v", err)
	}
	defer conn.Close()
	if !usedProxy {
		t.Fatal("expected usedProxy=true")
	}
	if target := <-gotTarget; target != "93.184.216.34" {
		t.Fatalf("expected validated IP 93.184.216.34, got %q", target)
	}
	msg := make([]byte, 5)
	if _, err := io.ReadFull(conn, msg); err != nil || string(msg) != "HELLO" {
		t.Fatalf("expected HELLO over tunnel, got %q (err=%v)", msg, err)
	}
}

func TestHTTPConnectHandshake(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()

	gotAuth := make(chan string, 1)
	go func() {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		defer conn.Close()

		br := bufio.NewReader(conn)
		reqLine, err := br.ReadString('\n')
		if err != nil || !strings.HasPrefix(reqLine, "CONNECT 93.184.216.34:993 HTTP/1.1") {
			return
		}
		auth := ""
		for {
			line, err := br.ReadString('\n')
			if err != nil || line == "\r\n" {
				break
			}
			if strings.HasPrefix(strings.ToLower(line), "proxy-authorization:") {
				auth = strings.TrimSpace(line)
			}
		}
		gotAuth <- auth
		_, _ = io.WriteString(conn, "HTTP/1.1 200 Connection Established\r\n\r\nOK")
	}()

	cfg := ProxyConfig{ProxyURL: "http://bob:pw@" + ln.Addr().String()}
	conn, usedProxy, err := cfg.DialContext(context.Background(), "93.184.216.34:993")
	if err != nil {
		t.Fatalf("DialContext http connect failed: %v", err)
	}
	defer conn.Close()
	if !usedProxy {
		t.Fatal("expected usedProxy=true")
	}
	if auth := <-gotAuth; !strings.Contains(auth, "Basic ") {
		t.Fatalf("expected Basic Proxy-Authorization header, got %q", auth)
	}
	msg := make([]byte, 2)
	if _, err := io.ReadFull(conn, msg); err != nil || string(msg) != "OK" {
		t.Fatalf("expected OK over HTTP tunnel, got %q (err=%v)", msg, err)
	}
}

func TestHTTPConnectFailureDoesNotPanic(t *testing.T) {
	cases := []struct {
		name     string
		response string
	}{
		{name: "rejected_407", response: "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n"},
		{name: "unexpected_eof", response: ""},
		{name: "malformed_status", response: "GARBAGE\r\n\r\n"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			ln, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatalf("listen: %v", err)
			}
			defer ln.Close()

			go func() {
				conn, err := ln.Accept()
				if err != nil {
					return
				}
				defer conn.Close()
				br := bufio.NewReader(conn)
				for {
					line, err := br.ReadString('\n')
					if err != nil || line == "\r\n" {
						break
					}
				}
				if tc.response != "" {
					_, _ = io.WriteString(conn, tc.response)
				}
			}()

			cfg := ProxyConfig{ProxyURL: "http://" + ln.Addr().String()}
			conn, usedProxy, err := cfg.DialContext(context.Background(), "93.184.216.34:993")
			if err == nil {
				if conn != nil {
					_ = conn.Close()
				}
				t.Fatal("expected error on HTTP CONNECT failure")
			}
			if !usedProxy {
				t.Fatal("expected usedProxy=true")
			}
		})
	}
}

func TestProxyDialContextBlocksSSRFTargets(t *testing.T) {
	cfg := ProxyConfig{}
	for _, addr := range []string{"127.0.0.1:993", "169.254.169.254:993", "10.0.0.1:993", "[::1]:993"} {
		if conn, _, err := cfg.DialContext(context.Background(), addr); err == nil {
			if conn != nil {
				_ = conn.Close()
			}
			t.Errorf("expected SSRF target %s to be blocked", addr)
		}
	}
}

func TestProxyDialContextBlocksDNSRebindBeforeDialingProxy(t *testing.T) {
	// Start a mock proxy listener and assert it is NEVER dialed when DNS resolves to a private IP.
	proxyLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen proxy: %v", err)
	}
	defer proxyLn.Close()
	var proxyHit atomic.Bool
	go func() {
		c, err := proxyLn.Accept()
		if err == nil {
			proxyHit.Store(true)
			_ = c.Close()
		}
	}()

	// Mock UDP DNS server returning 127.0.0.1 for any A query.
	dnsPC, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen dns: %v", err)
	}
	defer dnsPC.Close()
	go func() {
		buf := make([]byte, 512)
		for {
			n, addr, err := dnsPC.ReadFrom(buf)
			if err != nil {
				return
			}
			if n < 12 {
				continue
			}
			// Build minimal DNS response with 1 A record = 127.0.0.1
			resp := make([]byte, 0, n+16)
			resp = append(resp, buf[0], buf[1]) // ID
			resp = append(resp, 0x81, 0x80)     // standard response, no error
			resp = append(resp, buf[4], buf[5]) // QDCOUNT
			resp = append(resp, 0x00, 0x01)     // ANCOUNT = 1
			resp = append(resp, 0x00, 0x00, 0x00, 0x00)
			resp = append(resp, buf[12:n]...) // echo question
			// Answer: pointer to offset 12, TYPE A, CLASS IN, TTL 60, RDLEN 4, 127.0.0.1
			resp = append(resp, 0xc0, 0x0c, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x3c, 0x00, 0x04, 127, 0, 0, 1)
			_, _ = dnsPC.WriteTo(resp, addr)
		}
	}()

	resolver := &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "udp", dnsPC.LocalAddr().String())
		},
	}

	cfg := ProxyConfig{
		ProxyURL: "socks5h://" + proxyLn.Addr().String(),
		Resolver: resolver,
	}
	conn, _, err := cfg.DialContext(context.Background(), "rebind.example.com:993")
	if err == nil {
		if conn != nil {
			_ = conn.Close()
		}
		t.Fatal("expected DNS rebinding target to be blocked before dialing proxy")
	}
	if proxyHit.Load() {
		t.Fatal("proxy should never be dialed for a hostname resolving to a blocked IP")
	}
}

func TestProxyValidateSanitizesCredentialsInURLError(t *testing.T) {
	bad := ProxyConfig{ProxyURL: "socks5h://alice:supersecretpassword@127.0.0.1:bad\x7fport"}
	err := bad.Validate()
	if err == nil {
		t.Fatal("expected Validate to fail on malformed proxy URL")
	}
	if strings.Contains(err.Error(), "supersecretpassword") {
		t.Fatalf("Validate error leaked proxy credentials: %q", err.Error())
	}
}
