// SPDX-License-Identifier: AGPL-3.0-only
package netutil

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"net/url"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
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

type trackingConn struct {
	net.Conn
	peer   net.Conn
	target string
	closed atomic.Bool
}

func newTrackingConn(target string) *trackingConn {
	c1, c2 := net.Pipe()
	return &trackingConn{
		Conn:   c1,
		peer:   c2,
		target: target,
	}
}

func (c *trackingConn) Close() error {
	c.closed.Store(true)
	_ = c.peer.Close()
	return c.Conn.Close()
}

// newMockDNSResolver starts an in-process UDP DNS server that answers A and AAAA
// queries using the provided hostname-to-IP map, allowing SafeDialer.DialContext
// to execute the full ResolveAndValidateHost path without external network access.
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
		Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
			return (&net.Dialer{}).DialContext(ctx, "udp", dnsAddr)
		},
	}
}

func buildMockDNSResponse(query []byte, records map[string][]netip.Addr) []byte {
	if len(query) < 17 {
		return nil
	}
	// Parse QNAME starting at offset 12.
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
	// Header: ID, Flags (QR=1, RD=1, RA=1), QDCOUNT=1, ANCOUNT, NSCOUNT=0, ARCOUNT=0
	resp = append(resp, query[0], query[1], 0x81, 0x80, 0x00, 0x01)
	resp = binary.BigEndian.AppendUint16(resp, uint16(len(answers)))
	resp = append(resp, 0x00, 0x00, 0x00, 0x00)
	// Question section echoed verbatim.
	resp = append(resp, query[12:qEnd]...)
	// Answer records using name compression pointer 0xc00c (offset 12).
	for _, ip := range answers {
		resp = append(resp, 0xc0, 0x0c)
		resp = binary.BigEndian.AppendUint16(resp, qtype)
		resp = binary.BigEndian.AppendUint16(resp, 1) // IN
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

func TestInterleaveIPFamilies(t *testing.T) {
	v4a := netip.MustParseAddr("93.184.216.34")
	v4b := netip.MustParseAddr("1.1.1.1")
	v6a := netip.MustParseAddr("2606:4700:4700::1111")
	v6b := netip.MustParseAddr("2606:4700:4700::1001")

	tests := []struct {
		name       string
		in         []netip.Addr
		preferIPv4 bool
		want       []netip.Addr
	}{
		{
			name:       "v6-first dual-stack interleaved",
			in:         []netip.Addr{v6a, v6b, v4a, v4b},
			preferIPv4: false,
			want:       []netip.Addr{v6a, v4a, v6b, v4b},
		},
		{
			name:       "preferIPv4 interleaves v4 first",
			in:         []netip.Addr{v6a, v6b, v4a, v4b},
			preferIPv4: true,
			want:       []netip.Addr{v4a, v6a, v4b, v6b},
		},
		{
			name:       "v4-first without preferIPv4 preserves initial family",
			in:         []netip.Addr{v4a, v4b, v6a},
			preferIPv4: false,
			want:       []netip.Addr{v4a, v6a, v4b},
		},
		{
			name:       "single family preserved",
			in:         []netip.Addr{v4a, v4b},
			preferIPv4: true,
			want:       []netip.Addr{v4a, v4b},
		},
		{
			name:       "duplicates removed",
			in:         []netip.Addr{v4a, v4a, v6a, v6a},
			preferIPv4: true,
			want:       []netip.Addr{v4a, v6a},
		},
	}

	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			got := interleaveIPFamilies(tc.in, tc.preferIPv4)
			if !slices.Equal(got, tc.want) {
				t.Fatalf("interleaveIPFamilies(%v, %v) = %v, want %v", tc.in, tc.preferIPv4, got, tc.want)
			}
		})
	}
}

func TestSafeDialerHappyEyeballsBlackholedPrimary(t *testing.T) {
	blackholedV4 := netip.MustParseAddr("1.1.1.1")
	healthyV6 := netip.MustParseAddr("2606:4700:4700::1111")
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"dualstack.example": {blackholedV4, healthyV6},
	})

	var active atomic.Int32
	var primaryCanceled atomic.Bool

	d := SafeDialer{
		Dialer: &net.Dialer{
			Timeout: 10 * time.Second,
		},
		Resolver:   resolver,
		PreferIPv4: true,
		dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
			active.Add(1)
			defer active.Add(-1)

			if strings.HasPrefix(addr, blackholedV4.String()+":") {
				<-ctx.Done()
				primaryCanceled.Store(true)
				return nil, ctx.Err()
			}
			return newTrackingConn(addr), nil
		},
	}

	start := time.Now()
	conn, err := d.DialContext(context.Background(), "tcp", "dualstack.example:443")
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("DialContext failed: %v", err)
	}
	defer conn.Close()

	tc := conn.(*trackingConn)
	wantTarget := net.JoinHostPort(healthyV6.String(), "443")
	if tc.target != wantTarget {
		t.Fatalf("winning target = %q, want %q", tc.target, wantTarget)
	}
	if elapsed < 250*time.Millisecond || elapsed > time.Second {
		t.Fatalf("expected failover near 300ms (<1s), got %v", elapsed)
	}
	if !primaryCanceled.Load() {
		t.Fatal("expected blackholed primary dial context to be canceled")
	}
	if got := active.Load(); got != 0 {
		t.Fatalf("expected 0 active dial goroutines after return, got %d", got)
	}
}

func TestSafeDialerHappyEyeballsDualStackBrokenIPv6(t *testing.T) {
	brokenV6a := netip.MustParseAddr("2606:4700:4700::1111")
	brokenV6b := netip.MustParseAddr("2606:4700:4700::1001")
	healthyV4 := netip.MustParseAddr("93.184.216.34")
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"push.example": {brokenV6a, brokenV6b, healthyV4},
	})

	var active atomic.Int32
	d := SafeDialer{
		Dialer: &net.Dialer{
			Timeout: 10 * time.Second,
		},
		Resolver:   resolver,
		PreferIPv4: false,
		dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
			active.Add(1)
			defer active.Add(-1)

			if network == "tcp6" {
				<-ctx.Done()
				return nil, ctx.Err()
			}
			return newTrackingConn(addr), nil
		},
	}

	start := time.Now()
	conn, err := d.DialContext(context.Background(), "tcp", "push.example:443")
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("DialContext failed: %v", err)
	}
	defer conn.Close()

	tc := conn.(*trackingConn)
	wantTarget := net.JoinHostPort(healthyV4.String(), "443")
	if tc.target != wantTarget {
		t.Fatalf("winning target = %q, want %q", tc.target, wantTarget)
	}
	if elapsed > 500*time.Millisecond {
		t.Fatalf("expected failover to healthy IPv4 in under 500ms, got %v", elapsed)
	}
	if got := active.Load(); got != 0 {
		t.Fatalf("expected 0 active dial goroutines after return, got %d", got)
	}
}

func TestSafeDialerHappyEyeballsFastRefusal(t *testing.T) {
	refusedIP := netip.MustParseAddr("1.1.1.1")
	healthyIP := netip.MustParseAddr("8.8.8.8")
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"fastfail.example": {refusedIP, healthyIP},
	})

	d := SafeDialer{
		Dialer: &net.Dialer{
			Timeout:       10 * time.Second,
			FallbackDelay: 500 * time.Millisecond,
		},
		Resolver:   resolver,
		PreferIPv4: true,
		dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
			if strings.HasPrefix(addr, refusedIP.String()+":") {
				return nil, errors.New("connection refused")
			}
			return newTrackingConn(addr), nil
		},
	}

	start := time.Now()
	conn, err := d.DialContext(context.Background(), "tcp", "fastfail.example:993")
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("DialContext failed: %v", err)
	}
	defer conn.Close()

	if elapsed >= 200*time.Millisecond {
		t.Fatalf("expected immediate failover on fast refusal without waiting for 500ms fallback delay, took %v", elapsed)
	}
	tc := conn.(*trackingConn)
	if tc.target != "8.8.8.8:993" {
		t.Fatalf("winning target = %q, want 8.8.8.8:993", tc.target)
	}
}

func TestSafeDialerHappyEyeballsClosesLosingConnAndCleansUpGoroutines(t *testing.T) {
	ip1 := netip.MustParseAddr("1.1.1.1")
	ip2 := netip.MustParseAddr("8.8.8.8")
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"race.example": {ip1, ip2},
	})

	var (
		mu      sync.Mutex
		created []*trackingConn
		active  atomic.Int32
		ready   sync.WaitGroup
	)
	ready.Add(2)

	d := SafeDialer{
		Dialer: &net.Dialer{
			Timeout:       5 * time.Second,
			FallbackDelay: 10 * time.Millisecond,
		},
		Resolver:   resolver,
		PreferIPv4: true,
		dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
			active.Add(1)
			defer active.Add(-1)

			// Wait until both dial attempts are running concurrently, then both succeed together.
			ready.Done()
			ready.Wait()

			c := newTrackingConn(addr)
			mu.Lock()
			created = append(created, c)
			mu.Unlock()
			return c, nil
		},
	}

	winner, err := d.DialContext(context.Background(), "tcp", "race.example:443")
	if err != nil {
		t.Fatalf("DialContext failed: %v", err)
	}
	defer winner.Close()

	if got := active.Load(); got != 0 {
		t.Fatalf("expected 0 dial goroutines remaining after return, got %d", got)
	}

	mu.Lock()
	defer mu.Unlock()
	if len(created) != 2 {
		t.Fatalf("expected 2 connections created, got %d", len(created))
	}
	closedCount := 0
	for _, c := range created {
		if c == winner {
			if c.closed.Load() {
				t.Fatal("winning connection was unexpectedly closed")
			}
			continue
		}
		if c.closed.Load() {
			closedCount++
		}
	}
	if closedCount != 1 {
		t.Fatalf("expected 1 losing connection to be closed, got %d", closedCount)
	}
}

func TestSafeDialerRejectsBlockedIPBeforeDialing(t *testing.T) {
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"mixed.example": {
			netip.MustParseAddr("93.184.216.34"),
			netip.MustParseAddr("127.0.0.1"),
		},
	})

	var dialCalls atomic.Int32
	d := SafeDialer{
		Dialer:   &net.Dialer{Timeout: 5 * time.Second},
		Resolver: resolver,
		dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
			dialCalls.Add(1)
			return newTrackingConn(addr), nil
		},
	}

	_, err := d.DialContext(context.Background(), "tcp", "mixed.example:443")
	if !errors.Is(err, ErrBlockedHost) {
		t.Fatalf("expected ErrBlockedHost, got %v", err)
	}
	if got := dialCalls.Load(); got != 0 {
		t.Fatalf("expected 0 dial attempts when any resolved IP is blocked, got %d", got)
	}
}

func TestSafeDialerHappyEyeballsAllFailAndCallerCancel(t *testing.T) {
	ip1 := netip.MustParseAddr("1.1.1.1")
	ip2 := netip.MustParseAddr("8.8.8.8")
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"fail.example": {ip1, ip2},
	})

	t.Run("all candidates fail", func(t *testing.T) {
		var active atomic.Int32
		d := SafeDialer{
			Dialer: &net.Dialer{
				Timeout:       5 * time.Second,
				FallbackDelay: 20 * time.Millisecond,
			},
			Resolver: resolver,
			dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
				active.Add(1)
				defer active.Add(-1)
				return nil, fmt.Errorf("dial %s: unreachable", addr)
			},
		}

		_, err := d.DialContext(context.Background(), "tcp", "fail.example:443")
		if err == nil || !strings.Contains(err.Error(), "unreachable") {
			t.Fatalf("expected unreachable dial error, got %v", err)
		}
		if got := active.Load(); got != 0 {
			t.Fatalf("expected 0 active goroutines, got %d", got)
		}
	})

	t.Run("caller context canceled", func(t *testing.T) {
		var active atomic.Int32
		d := SafeDialer{
			Dialer: &net.Dialer{
				Timeout:       5 * time.Second,
				FallbackDelay: 20 * time.Millisecond,
			},
			Resolver: resolver,
			dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
				active.Add(1)
				defer active.Add(-1)
				<-ctx.Done()
				return nil, ctx.Err()
			},
		}

		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Millisecond)
		defer cancel()

		_, err := d.DialContext(ctx, "tcp", "fail.example:443")
		if !errors.Is(err, context.DeadlineExceeded) {
			t.Fatalf("expected context.DeadlineExceeded, got %v", err)
		}
		if got := active.Load(); got != 0 {
			t.Fatalf("expected 0 active goroutines after cancellation, got %d", got)
		}
	})
}

func TestSafeDialerHappyEyeballsConcurrencyBound(t *testing.T) {
	ips := make([]netip.Addr, 0, 12)
	for i := 1; i <= 12; i++ {
		ips = append(ips, netip.MustParseAddr(fmt.Sprintf("93.184.216.%d", i)))
	}
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"many.example": ips,
	})

	var current atomic.Int32
	var maxObserved atomic.Int32

	d := SafeDialer{
		Dialer: &net.Dialer{
			Timeout:       5 * time.Second,
			FallbackDelay: 5 * time.Millisecond,
		},
		Resolver: resolver,
		dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
			cur := current.Add(1)
			for {
				prev := maxObserved.Load()
				if cur <= prev || maxObserved.CompareAndSwap(prev, cur) {
					break
				}
			}
			defer current.Add(-1)
			<-ctx.Done()
			return nil, ctx.Err()
		},
	}

	ctx, cancel := context.WithTimeout(context.Background(), 120*time.Millisecond)
	defer cancel()

	_, err := d.DialContext(ctx, "tcp", "many.example:443")
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("expected context.DeadlineExceeded, got %v", err)
	}
	if got := maxObserved.Load(); got > maxConcurrentDials {
		t.Fatalf("max concurrent dials = %d, want <= %d", got, maxConcurrentDials)
	}
	if got := current.Load(); got != 0 {
		t.Fatalf("expected 0 active goroutines after return, got %d", got)
	}
}

func TestDialStaggeredEdgeCases(t *testing.T) {
	t.Run("nil dialFn returns error", func(t *testing.T) {
		_, err := DialStaggered(context.Background(), []netip.Addr{netip.MustParseAddr("1.1.1.1")}, true, 0, nil)
		if err == nil {
			t.Fatal("expected error for nil dialFn")
		}
	})

	t.Run("empty candidates returns error", func(t *testing.T) {
		_, err := DialStaggered(context.Background(), nil, true, 0, func(context.Context, netip.Addr) (net.Conn, error) {
			t.Fatal("dialFn should not be called for empty candidates")
			return nil, nil
		})
		if err == nil {
			t.Fatal("expected error for empty candidates")
		}
	})

	t.Run("pre-canceled context does not invoke dialFn", func(t *testing.T) {
		ctx, cancel := context.WithCancel(context.Background())
		cancel()
		var called atomic.Bool
		_, err := DialStaggered(ctx, []netip.Addr{netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("8.8.8.8")}, true, 0, func(context.Context, netip.Addr) (net.Conn, error) {
			called.Store(true)
			return nil, nil
		})
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("expected context.Canceled, got %v", err)
		}
		if called.Load() {
			t.Fatal("dialFn should not be called when context is already canceled")
		}
	})
}

func BenchmarkSafeDialerBlackholedPrimaryFailover(b *testing.B) {
	blackholedV4 := netip.MustParseAddr("1.1.1.1")
	healthyV6 := netip.MustParseAddr("2606:4700:4700::1111")
	resolver := newMockDNSResolver(b, map[string][]netip.Addr{
		"bench.example": {blackholedV4, healthyV6},
	})

	d := SafeDialer{
		Dialer: &net.Dialer{
			Timeout: 10 * time.Second,
		},
		Resolver:   resolver,
		PreferIPv4: true,
		dialFn: func(ctx context.Context, network, addr string) (net.Conn, error) {
			if strings.HasPrefix(addr, blackholedV4.String()+":") {
				<-ctx.Done()
				return nil, ctx.Err()
			}
			return newTrackingConn(addr), nil
		},
	}

	for b.Loop() {
		conn, err := d.DialContext(context.Background(), "tcp", "bench.example:443")
		if err != nil {
			b.Fatalf("DialContext failed: %v", err)
		}
		_ = conn.Close()
	}
}
