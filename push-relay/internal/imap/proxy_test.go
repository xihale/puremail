// SPDX-License-Identifier: AGPL-3.0-only
package imap

import (
	"bufio"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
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
		NoProxy:  splitHostPatterns("*.qq.com,.163.com"),
	}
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

// newMockDNSResolver starts an in-process UDP DNS server answering A and AAAA
// queries from records so ProxyConfig.DialContext exercises ResolveAndValidateHost.
func newMockDNSResolver(tb testing.TB, records map[string][]netip.Addr) *net.Resolver {
	tb.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		tb.Fatalf("listen mock dns: %v", err)
	}
	tb.Cleanup(func() {
		_ = pc.Close()
	})

	go func() {
		buf := make([]byte, 1500)
		for {
			n, addr, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			resp := buildMockDNSResponse(buf[:n], records)
			if resp != nil {
				_, _ = pc.WriteTo(resp, addr)
			}
		}
	}()

	dnsAddr := pc.LocalAddr().String()
	return &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return (&net.Dialer{}).DialContext(ctx, "udp", dnsAddr)
		},
	}
}

func buildMockDNSResponse(query []byte, records map[string][]netip.Addr) []byte {
	if len(query) < 17 {
		return nil
	}
	offset := 12
	var labels []string
	for offset < len(query) {
		l := int(query[offset])
		offset++
		if l == 0 {
			break
		}
		if offset+l > len(query) {
			return nil
		}
		labels = append(labels, strings.ToLower(string(query[offset:offset+l])))
		offset += l
	}
	if offset+4 > len(query) {
		return nil
	}
	qtype := binary.BigEndian.Uint16(query[offset : offset+2])
	qEnd := offset + 4
	host := strings.Join(labels, ".")

	var answers []netip.Addr
	for _, ip := range records[host] {
		if qtype == 1 && ip.Is4() {
			answers = append(answers, ip)
		} else if qtype == 28 && ip.Is6() {
			answers = append(answers, ip)
		}
	}

	resp := make([]byte, 0, qEnd+len(answers)*28)
	resp = append(resp, query[0], query[1], 0x81, 0x80, 0x00, 0x01)
	resp = binary.BigEndian.AppendUint16(resp, uint16(len(answers)))
	resp = append(resp, 0x00, 0x00, 0x00, 0x00)
	resp = append(resp, query[12:qEnd]...)
	for _, ip := range answers {
		resp = append(resp, 0xc0, 0x0c)
		resp = binary.BigEndian.AppendUint16(resp, qtype)
		resp = binary.BigEndian.AppendUint16(resp, 1)
		resp = binary.BigEndian.AppendUint32(resp, 60)
		if ip.Is4() {
			b := ip.As4()
			resp = binary.BigEndian.AppendUint16(resp, 4)
			resp = append(resp, b[:]...)
		} else {
			b := ip.As16()
			resp = binary.BigEndian.AppendUint16(resp, 16)
			resp = append(resp, b[:]...)
		}
	}
	return resp
}

type mockProxyStats struct {
	mu          sync.Mutex
	attempts    []string
	activeConns atomic.Int32
	closedBlack atomic.Int32
}

func (s *mockProxyStats) recordAttempt(target string) {
	s.mu.Lock()
	s.attempts = append(s.attempts, target)
	s.mu.Unlock()
}

func (s *mockProxyStats) snapshotAttempts() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]string, len(s.attempts))
	copy(out, s.attempts)
	return out
}

// startMockSOCKS5Proxy starts a local SOCKS5 proxy that blackholes any target IP
// in blackholed (blocking until the client closes the socket) and succeeds for all
// other targets by sending banner after the CONNECT reply.
func startMockSOCKS5Proxy(
	tb testing.TB,
	blackholed map[string]bool,
	banner string,
	onTunnel func(conn net.Conn, targetIP string),
) (string, *mockProxyStats) {
	tb.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		tb.Fatalf("listen mock socks5: %v", err)
	}
	tb.Cleanup(func() {
		_ = ln.Close()
	})

	stats := &mockProxyStats{}
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			stats.activeConns.Add(1)
			go func(c net.Conn) {
				defer func() {
					_ = c.Close()
					stats.activeConns.Add(-1)
				}()
				// Read greeting: VER, NMETHODS, METHODS...
				var hdr [2]byte
				if _, err := io.ReadFull(c, hdr[:]); err != nil {
					return
				}
				methods := make([]byte, hdr[1])
				if _, err := io.ReadFull(c, methods); err != nil {
					return
				}
				if _, err := c.Write([]byte{0x05, 0x00}); err != nil {
					return
				}
				// Read CONNECT request: VER, CMD, RSV, ATYP
				var reqHdr [4]byte
				if _, err := io.ReadFull(c, reqHdr[:]); err != nil {
					return
				}
				var targetIP string
				switch reqHdr[3] {
				case 0x01:
					var b [4]byte
					if _, err := io.ReadFull(c, b[:]); err != nil {
						return
					}
					targetIP = netip.AddrFrom4(b).String()
				case 0x04:
					var b [16]byte
					if _, err := io.ReadFull(c, b[:]); err != nil {
						return
					}
					targetIP = netip.AddrFrom16(b).String()
				default:
					return
				}
				var portBuf [2]byte
				if _, err := io.ReadFull(c, portBuf[:]); err != nil {
					return
				}
				stats.recordAttempt(targetIP)

				if blackholed[targetIP] {
					// Hang until client aborts/closes the connection.
					_, _ = io.Copy(io.Discard, c)
					stats.closedBlack.Add(1)
					return
				}

				if _, err := c.Write([]byte{0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0}); err != nil {
					return
				}
				if onTunnel != nil {
					onTunnel(c, targetIP)
					return
				}
				if banner != "" {
					_, _ = io.WriteString(c, banner)
				}
				_, _ = io.Copy(io.Discard, c)
			}(conn)
		}
	}()
	return ln.Addr().String(), stats
}

// startMockHTTPProxy starts a local HTTP CONNECT proxy that blackholes any target IP
// in blackholed (blocking until the client closes the socket) and succeeds for all
// other targets by sending banner after 200 Connection Established.
func startMockHTTPProxy(
	tb testing.TB,
	blackholed map[string]bool,
	banner string,
) (string, *mockProxyStats) {
	tb.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		tb.Fatalf("listen mock http proxy: %v", err)
	}
	tb.Cleanup(func() {
		_ = ln.Close()
	})

	stats := &mockProxyStats{}
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			stats.activeConns.Add(1)
			go func(c net.Conn) {
				defer func() {
					_ = c.Close()
					stats.activeConns.Add(-1)
				}()
				br := bufio.NewReader(c)
				reqLine, err := br.ReadString('\n')
				if err != nil {
					return
				}
				fields := strings.Fields(reqLine)
				if len(fields) < 2 || fields[0] != "CONNECT" {
					return
				}
				for {
					line, err := br.ReadString('\n')
					if err != nil || line == "\r\n" {
						break
					}
				}
				targetHost, _, err := net.SplitHostPort(fields[1])
				if err != nil {
					return
				}
				stats.recordAttempt(targetHost)

				if blackholed[targetHost] {
					_, _ = io.Copy(io.Discard, br)
					stats.closedBlack.Add(1)
					return
				}

				_, _ = io.WriteString(c, "HTTP/1.1 200 Connection Established\r\n\r\n"+banner)
				_, _ = io.Copy(io.Discard, br)
			}(conn)
		}
	}()
	return ln.Addr().String(), stats
}

func TestProxyDialContextBlackholedPrimaryFailover(t *testing.T) {
	blackV4 := netip.MustParseAddr("93.184.216.1")
	healthyV4 := netip.MustParseAddr("93.184.216.2")
	healthyV6 := netip.MustParseAddr("2606:4700:4700::1111")

	cases := []struct {
		name      string
		scheme    string
		ips       []netip.Addr
		blackhole string
		wantWinIP string
	}{
		{
			name:      "socks5_ipv4_to_ipv4",
			scheme:    "socks5h",
			ips:       []netip.Addr{blackV4, healthyV4},
			blackhole: blackV4.String(),
			wantWinIP: healthyV4.String(),
		},
		{
			name:      "socks5_ipv4_to_ipv6",
			scheme:    "socks5h",
			ips:       []netip.Addr{blackV4, healthyV6},
			blackhole: blackV4.String(),
			wantWinIP: healthyV6.String(),
		},
		{
			name:      "http_connect_ipv4_to_ipv4",
			scheme:    "http",
			ips:       []netip.Addr{blackV4, healthyV4},
			blackhole: blackV4.String(),
			wantWinIP: healthyV4.String(),
		},
		{
			name:      "http_connect_ipv4_to_ipv6",
			scheme:    "http",
			ips:       []netip.Addr{blackV4, healthyV6},
			blackhole: blackV4.String(),
			wantWinIP: healthyV6.String(),
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			resolver := newMockDNSResolver(t, map[string][]netip.Addr{
				"imap.failover.example": tc.ips,
			})
			black := map[string]bool{tc.blackhole: true}

			var proxyAddr string
			var stats *mockProxyStats
			if tc.scheme == "http" {
				proxyAddr, stats = startMockHTTPProxy(t, black, "OK")
			} else {
				proxyAddr, stats = startMockSOCKS5Proxy(t, black, "OK", nil)
			}

			cfg := ProxyConfig{
				ProxyURL: tc.scheme + "://" + proxyAddr,
				Resolver: resolver,
			}

			start := time.Now()
			conn, usedProxy, err := cfg.DialContext(context.Background(), "imap.failover.example:993")
			elapsed := time.Since(start)
			if err != nil {
				t.Fatalf("DialContext failed: %v", err)
			}
			defer conn.Close()

			if !usedProxy {
				t.Fatal("expected usedProxy=true")
			}
			if elapsed >= time.Second {
				t.Fatalf("expected failover in <1s, took %v", elapsed)
			}

			buf := make([]byte, 2)
			if _, err := io.ReadFull(conn, buf); err != nil || string(buf) != "OK" {
				t.Fatalf("expected OK over tunnel, got %q (err=%v)", buf, err)
			}

			attempts := stats.snapshotAttempts()
			if len(attempts) < 2 || attempts[0] != tc.blackhole || attempts[1] != tc.wantWinIP {
				t.Fatalf("unexpected proxy attempt sequence: got %v, want [%s, %s]", attempts, tc.blackhole, tc.wantWinIP)
			}

			deadline := time.Now().Add(time.Second)
			for time.Now().Before(deadline) && stats.closedBlack.Load() == 0 {
				time.Sleep(5 * time.Millisecond)
			}
			if stats.closedBlack.Load() == 0 {
				t.Fatal("expected blackholed losing proxy socket to be closed cleanly")
			}
		})
	}
}

func TestProxyDialContextIPv4IPv6InterleavingFailover(t *testing.T) {
	blackV4a := netip.MustParseAddr("93.184.216.10")
	blackV4b := netip.MustParseAddr("93.184.216.11")
	healthyV6 := netip.MustParseAddr("2606:4700:4700::1001")

	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"dual.failover.example": {blackV4a, blackV4b, healthyV6},
	})
	black := map[string]bool{
		blackV4a.String(): true,
		blackV4b.String(): true,
	}
	proxyAddr, stats := startMockSOCKS5Proxy(t, black, "OK", nil)

	cfg := ProxyConfig{
		ProxyURL: "socks5h://" + proxyAddr,
		Resolver: resolver,
	}

	start := time.Now()
	conn, usedProxy, err := cfg.DialContext(context.Background(), "dual.failover.example:993")
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("DialContext failed: %v", err)
	}
	defer conn.Close()

	if !usedProxy {
		t.Fatal("expected usedProxy=true")
	}
	// RFC 8305 interleaving places healthyV6 second (after blackV4a, before blackV4b),
	// so failover succeeds after one fallbackDelay (~300ms) rather than two (~600ms).
	if elapsed >= 550*time.Millisecond {
		t.Fatalf("expected interleaved IPv6 failover after single 300ms delay, took %v", elapsed)
	}
	attempts := stats.snapshotAttempts()
	if len(attempts) < 2 || attempts[0] != blackV4a.String() || attempts[1] != healthyV6.String() {
		t.Fatalf("expected interleaved attempt order [%s %s], got %v", blackV4a, healthyV6, attempts)
	}
}

func TestProxyDialContextMidHandshakeCancellation(t *testing.T) {
	cases := []struct {
		name   string
		scheme string
	}{
		{name: "socks5", scheme: "socks5h"},
		{name: "http_connect", scheme: "http"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			ln, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatalf("listen: %v", err)
			}
			defer ln.Close()

			accepted := make(chan struct{})
			serverClosed := make(chan struct{})
			go func() {
				c, err := ln.Accept()
				if err != nil {
					return
				}
				close(accepted)
				defer func() {
					_ = c.Close()
					close(serverClosed)
				}()
				// Stall indefinitely without sending handshake response until client closes.
				_, _ = io.Copy(io.Discard, c)
			}()

			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()

			go func() {
				<-accepted
				time.Sleep(15 * time.Millisecond)
				cancel()
			}()

			cfg := ProxyConfig{
				ProxyURL: tc.scheme + "://" + ln.Addr().String(),
			}

			start := time.Now()
			conn, usedProxy, err := cfg.DialContext(ctx, "93.184.216.34:993")
			elapsed := time.Since(start)
			if err == nil {
				if conn != nil {
					_ = conn.Close()
				}
				t.Fatal("expected error when canceling mid-handshake")
			}
			if !usedProxy {
				t.Fatal("expected usedProxy=true")
			}
			if !errors.Is(err, context.Canceled) {
				t.Fatalf("expected context.Canceled, got %v", err)
			}
			if elapsed >= 100*time.Millisecond {
				t.Fatalf("expected handshake cancellation in <100ms, took %v", elapsed)
			}

			select {
			case <-serverClosed:
			case <-time.After(500 * time.Millisecond):
				t.Fatal("expected proxy socket to close promptly after cancellation")
			}
		})
	}
}

func TestProxyDialContextSharedTimeoutBudget(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()

	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		_, _ = io.Copy(io.Discard, c)
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 80*time.Millisecond)
	defer cancel()

	cfg := ProxyConfig{
		ProxyURL: "socks5h://" + ln.Addr().String(),
	}

	start := time.Now()
	conn, usedProxy, err := cfg.DialContext(ctx, "93.184.216.34:993")
	elapsed := time.Since(start)
	if err == nil {
		if conn != nil {
			_ = conn.Close()
		}
		t.Fatal("expected deadline exceeded error")
	}
	if !usedProxy {
		t.Fatal("expected usedProxy=true")
	}
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("expected context.DeadlineExceeded, got %v", err)
	}
	if elapsed >= 300*time.Millisecond {
		t.Fatalf("expected handshake to respect caller deadline (~80ms), took %v", elapsed)
	}
}

func BenchmarkProxyDialContextBlackholedPrimaryFailover(b *testing.B) {
	blackV4 := netip.MustParseAddr("93.184.216.1")
	healthyV6 := netip.MustParseAddr("2606:4700:4700::1111")
	resolver := newMockDNSResolver(b, map[string][]netip.Addr{
		"bench.proxy.example": {blackV4, healthyV6},
	})
	black := map[string]bool{blackV4.String(): true}

	b.Run("socks5", func(b *testing.B) {
		proxyAddr, _ := startMockSOCKS5Proxy(b, black, "OK", nil)
		cfg := ProxyConfig{
			ProxyURL: "socks5h://" + proxyAddr,
			Resolver: resolver,
		}
		for b.Loop() {
			conn, _, err := cfg.DialContext(context.Background(), "bench.proxy.example:993")
			if err != nil {
				b.Fatalf("DialContext failed: %v", err)
			}
			_ = conn.Close()
		}
	})

	b.Run("http_connect", func(b *testing.B) {
		proxyAddr, _ := startMockHTTPProxy(b, black, "OK")
		cfg := ProxyConfig{
			ProxyURL: "http://" + proxyAddr,
			Resolver: resolver,
		}
		for b.Loop() {
			conn, _, err := cfg.DialContext(context.Background(), "bench.proxy.example:993")
			if err != nil {
				b.Fatalf("DialContext failed: %v", err)
			}
			_ = conn.Close()
		}
	})
}
