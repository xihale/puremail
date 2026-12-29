// SPDX-License-Identifier: AGPL-3.0-only
// Package netutil provides SSRF-safe host/URL validation and dialing helpers.
package netutil

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	defaultFallbackDelay = 300 * time.Millisecond
	maxConcurrentDials   = 8
)

var (
	blockedPrefixes = []netip.Prefix{
		netip.MustParsePrefix("0.0.0.0/8"),      // RFC 1122 "this network"
		netip.MustParsePrefix("100.64.0.0/10"),  // RFC 6598 CGNAT
		netip.MustParsePrefix("198.18.0.0/15"),  // RFC 2544 benchmarking
		netip.MustParsePrefix("240.0.0.0/4"),    // RFC 1112 reserved
		netip.MustParsePrefix("64:ff9b::/96"),   // RFC 6052 NAT64 well-known prefix
		netip.MustParsePrefix("64:ff9b:1::/48"), // RFC 8215 NAT64 local-use prefix
		netip.MustParsePrefix("2002::/16"),      // RFC 3056 6to4
	}
	ErrBlockedHost   = errors.New("target host or IP is not allowed")
	defaultNetDialer = &net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
)

// RedactAccountID returns a short, non-reversible SHA-256 hex prefix for safe logging
// so raw account identifiers (which may contain email addresses) are never written to logs.
func RedactAccountID(accountID string) string {
	accountID = strings.TrimSpace(accountID)
	if accountID == "" {
		return "<empty>"
	}
	sum := sha256.Sum256([]byte(accountID))
	return hex.EncodeToString(sum[:6])
}

// SanitizeError strips raw URLs (which may contain credentials, bearer tokens, or secret
// UnifiedPush topic paths) from *url.Error values before returning or logging them.
func SanitizeError(err error) error {
	if err == nil {
		return nil
	}
	if urlErr, ok := errors.AsType[*url.Error](err); ok {
		inner := SanitizeError(urlErr.Err)
		if urlErr.Op != "" {
			return fmt.Errorf("%s: %w", urlErr.Op, inner)
		}
		return inner
	}
	return err
}

// AllowPrivateTargets reports whether SSRF private/loopback IP blocking is explicitly bypassed
// via ALLOW_PRIVATE_TARGETS=1 (intended only for local test environments).
func AllowPrivateTargets() bool {
	v := strings.TrimSpace(os.Getenv("ALLOW_PRIVATE_TARGETS"))
	return v == "1" || strings.EqualFold(v, "true")
}

// IsBlockedIP reports whether ip is a loopback, private, link-local, unspecified,
// multicast, CGNAT, or otherwise non-global-unicast address.
func IsBlockedIP(ip netip.Addr) bool {
	if !ip.IsValid() {
		return true
	}
	ip = ip.Unmap()
	if ip.IsLoopback() ||
		ip.IsPrivate() ||
		ip.IsLinkLocalUnicast() ||
		ip.IsLinkLocalMulticast() ||
		ip.IsInterfaceLocalMulticast() ||
		ip.IsMulticast() ||
		ip.IsUnspecified() ||
		!ip.IsGlobalUnicast() {
		return true
	}
	for _, pfx := range blockedPrefixes {
		if pfx.Contains(ip) {
			return true
		}
	}
	return false
}

// ValidatePublicHost checks that host is a syntactically valid public hostname or IP literal.
func ValidatePublicHost(host string) error {
	h := strings.TrimSpace(host)
	if h == "" || strings.ContainsAny(h, " \t\r\n/@?#\\") {
		return fmt.Errorf("%w: invalid host %q", ErrBlockedHost, host)
	}
	h = strings.TrimPrefix(h, "[")
	h = strings.TrimSuffix(h, "]")
	if h == "" {
		return fmt.Errorf("%w: empty host", ErrBlockedHost)
	}

	if AllowPrivateTargets() {
		return nil
	}

	if ip, err := netip.ParseAddr(h); err == nil {
		if IsBlockedIP(ip) {
			return fmt.Errorf("%w: blocked IP %s", ErrBlockedHost, ip)
		}
		return nil
	}

	lower := strings.ToLower(strings.TrimSuffix(h, "."))
	if lower == "localhost" ||
		strings.HasSuffix(lower, ".localhost") ||
		strings.HasSuffix(lower, ".local") ||
		strings.HasSuffix(lower, ".internal") {
		return fmt.Errorf("%w: blocked hostname %q", ErrBlockedHost, host)
	}
	return nil
}

// ValidateIMAPHostPort validates a user-supplied IMAP host and port against SSRF targets.
func ValidateIMAPHostPort(host string, port int) error {
	if port < 1 || port > 65535 {
		return fmt.Errorf("invalid IMAP port %d", port)
	}
	return ValidatePublicHost(host)
}

// ValidatePushEndpointURL validates a UnifiedPush endpoint URL (https:// and public host).
func ValidatePushEndpointURL(raw string) error {
	if raw == "" || strings.ContainsAny(raw, " \t\r\n") {
		return errors.New("endpoint must be a valid https:// URL")
	}
	u, err := url.Parse(raw)
	if err != nil {
		return fmt.Errorf("invalid endpoint URL: %w", err)
	}
	if !strings.EqualFold(u.Scheme, "https") || u.Host == "" {
		return errors.New("endpoint must be a valid https:// URL")
	}
	if u.User != nil {
		return errors.New("endpoint URL must not contain credentials")
	}
	if p := u.Port(); p != "" {
		portNum, err := strconv.Atoi(p)
		if err != nil || portNum < 1 || portNum > 65535 {
			return fmt.Errorf("invalid endpoint port %q", p)
		}
	}
	return ValidatePublicHost(u.Hostname())
}

// SafeDialer dials TCP targets after resolving DNS and verifying every resolved IP
// is public, then dialing the resolved IP directly to prevent DNS rebinding.
type SafeDialer struct {
	Dialer     *net.Dialer
	Resolver   *net.Resolver
	PreferIPv4 bool

	// dialFn is an optional test hook overriding dialer.DialContext for validated IP targets.
	dialFn func(ctx context.Context, network, addr string) (net.Conn, error)
}

// ResolveAndValidateHost validates host syntactically, resolves DNS locally via resolver
// (defaulting to net.DefaultResolver), verifies every resolved IP is public (not blocked by
// IsBlockedIP), and returns the validated IPs (optionally ordered IPv4-first).
func ResolveAndValidateHost(ctx context.Context, resolver *net.Resolver, host string, preferIPv4 bool) ([]netip.Addr, error) {
	if err := ValidatePublicHost(host); err != nil {
		return nil, err
	}

	var ips []netip.Addr
	if ip, err := netip.ParseAddr(host); err == nil {
		unmapped := ip.Unmap()
		if !AllowPrivateTargets() && IsBlockedIP(unmapped) {
			return nil, fmt.Errorf("%w: blocked IP %s", ErrBlockedHost, unmapped)
		}
		ips = []netip.Addr{unmapped}
	} else {
		if resolver == nil {
			resolver = net.DefaultResolver
		}
		resolved, err := resolver.LookupNetIP(ctx, "ip", host)
		if err != nil {
			return nil, fmt.Errorf("resolve %s: %w", host, err)
		}
		if len(resolved) == 0 {
			return nil, fmt.Errorf("resolve %s: no addresses found", host)
		}
		ips = make([]netip.Addr, 0, len(resolved))
		for _, ip := range resolved {
			unmapped := ip.Unmap()
			if !AllowPrivateTargets() && IsBlockedIP(unmapped) {
				return nil, fmt.Errorf("%w: %s resolved to blocked IP %s", ErrBlockedHost, host, unmapped)
			}
			ips = append(ips, unmapped)
		}
	}

	ordered := ips
	if preferIPv4 && len(ips) > 1 {
		hasV4, hasV6 := false, false
		for _, ip := range ips {
			if ip.Is4() {
				hasV4 = true
			} else {
				hasV6 = true
			}
		}
		if hasV4 && hasV6 {
			ordered = make([]netip.Addr, 0, len(ips))
			for _, ip := range ips {
				if ip.Is4() {
					ordered = append(ordered, ip)
				}
			}
			for _, ip := range ips {
				if !ip.Is4() {
					ordered = append(ordered, ip)
				}
			}
		}
	}
	return ordered, nil
}

// interleaveIPFamilies deduplicates validated IPs while preserving relative order
// within each address family and interleaving primary and secondary families
// (RFC 8305 style), honoring preferIPv4 for the initial family.
func interleaveIPFamilies(ips []netip.Addr, preferIPv4 bool) []netip.Addr {
	if len(ips) <= 1 {
		return ips
	}
	seen := make(map[netip.Addr]struct{}, len(ips))
	var v4, v6 []netip.Addr
	var firstIsV4 bool
	firstSet := false
	for _, ip := range ips {
		if _, ok := seen[ip]; ok {
			continue
		}
		seen[ip] = struct{}{}
		if !firstSet {
			firstIsV4 = ip.Is4()
			firstSet = true
		}
		if ip.Is4() {
			v4 = append(v4, ip)
		} else {
			v6 = append(v6, ip)
		}
	}

	if len(v4) == 0 {
		return v6
	}
	if len(v6) == 0 {
		return v4
	}

	primary, secondary := v6, v4
	if preferIPv4 || firstIsV4 {
		primary, secondary = v4, v6
	}

	out := make([]netip.Addr, 0, len(primary)+len(secondary))
	maxLen := max(len(secondary), len(primary))
	for i := range maxLen {
		if i < len(primary) {
			out = append(out, primary[i])
		}
		if i < len(secondary) {
			out = append(out, secondary[i])
		}
	}
	return out
}

func dialCandidate(
	ctx context.Context,
	dialer *net.Dialer,
	dialFn func(ctx context.Context, network, addr string) (net.Conn, error),
	ip netip.Addr,
	port string,
) (net.Conn, error) {
	target := net.JoinHostPort(ip.String(), port)
	dialNet := "tcp"
	if ip.Is4() {
		dialNet = "tcp4"
	} else if ip.Is6() {
		dialNet = "tcp6"
	}
	if dialFn != nil {
		return dialFn(ctx, dialNet, target)
	}
	return dialer.DialContext(ctx, dialNet, target)
}

type dialResult struct {
	conn net.Conn
	err  error
}

// DialStaggered dials candidate IPs using RFC 8305-style IP-family interleaving,
// a staggered fallback delay, bounded concurrency, and cleanup of losing connections.
// When fallbackDelay <= 0, defaultFallbackDelay (300ms) is used.
func DialStaggered(
	ctx context.Context,
	ips []netip.Addr,
	preferIPv4 bool,
	fallbackDelay time.Duration,
	dialFn func(ctx context.Context, ip netip.Addr) (net.Conn, error),
) (net.Conn, error) {
	if dialFn == nil {
		return nil, errors.New("dial function is nil")
	}
	candidates := interleaveIPFamilies(ips, preferIPv4)
	if len(candidates) == 0 {
		return nil, errors.New("no usable addresses")
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if len(candidates) == 1 {
		return dialFn(ctx, candidates[0])
	}

	if fallbackDelay <= 0 {
		fallbackDelay = defaultFallbackDelay
	}

	attemptCtx, cancel := context.WithCancel(ctx)
	results := make(chan dialResult)
	done := make(chan struct{})
	var wg sync.WaitGroup
	var closeOnce sync.Once
	defer func() {
		cancel()
		closeOnce.Do(func() {
			close(done)
		})
		wg.Wait()
	}()

	nextIdx := 0
	inFlight := 0
	completed := 0
	var lastErr error

	launchNext := func() {
		ip := candidates[nextIdx]
		nextIdx++
		inFlight++
		wg.Go(func() {
			conn, err := dialFn(attemptCtx, ip)
			if err == nil && conn != nil {
				select {
				case results <- dialResult{conn: conn}:
					return
				case <-done:
					_ = conn.Close()
					return
				}
			}
			if err == nil {
				err = errors.New("dial returned nil connection")
			}
			select {
			case results <- dialResult{err: err}:
			case <-done:
			}
		})
	}

	var timer *time.Timer
	var timerC <-chan time.Time
	stopTimer := func() {
		if timer != nil {
			timer.Stop()
			timer = nil
			timerC = nil
		}
	}
	resetTimer := func() {
		stopTimer()
		if nextIdx < len(candidates) && inFlight < maxConcurrentDials {
			timer = time.NewTimer(fallbackDelay)
			timerC = timer.C
		}
	}
	defer stopTimer()

	launchNext()
	resetTimer()

	for completed < len(candidates) {
		select {
		case res := <-results:
			inFlight--
			completed++
			if res.err == nil {
				return res.conn, nil
			}
			lastErr = res.err
			if nextIdx < len(candidates) && inFlight < maxConcurrentDials {
				launchNext()
				resetTimer()
			}
		case <-timerC:
			timer = nil
			timerC = nil
			if nextIdx < len(candidates) && inFlight < maxConcurrentDials {
				launchNext()
				resetTimer()
			}
		case <-attemptCtx.Done():
			return nil, attemptCtx.Err()
		}
	}

	if lastErr == nil {
		lastErr = errors.New("no usable addresses")
	}
	return nil, lastErr
}

// DialContext resolves addr, rejects any non-public IP (unless AllowPrivateTargets() is true),
// and dials the validated IP directly using staggered Happy Eyeballs failover when multiple
// addresses are returned.
func (d SafeDialer) DialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	dialer := d.Dialer
	if dialer == nil {
		dialer = defaultNetDialer
	}

	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return nil, fmt.Errorf("invalid address %q: %w", addr, err)
	}

	if AllowPrivateTargets() {
		if d.PreferIPv4 {
			if conn, err := dialer.DialContext(ctx, "tcp4", addr); err == nil {
				return conn, nil
			}
		}
		return dialer.DialContext(ctx, network, addr)
	}

	ordered, err := ResolveAndValidateHost(ctx, d.Resolver, host, d.PreferIPv4)
	if err != nil {
		return nil, err
	}

	var dialCtx context.Context
	var cancel context.CancelFunc
	if dialer.Timeout > 0 {
		dialCtx, cancel = context.WithTimeout(ctx, dialer.Timeout)
	} else {
		dialCtx, cancel = context.WithCancel(ctx)
	}
	defer cancel()

	conn, err := DialStaggered(dialCtx, ordered, d.PreferIPv4, dialer.FallbackDelay, func(attemptCtx context.Context, ip netip.Addr) (net.Conn, error) {
		return dialCandidate(attemptCtx, dialer, d.dialFn, ip, port)
	})
	if err != nil {
		if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
			return nil, fmt.Errorf("dial %s: %w", addr, err)
		}
		return nil, err
	}
	return conn, nil
}
