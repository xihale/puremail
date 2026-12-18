// SPDX-License-Identifier: AGPL-3.0-only
// Package netutil provides SSRF-safe host/URL validation and dialing helpers.
package netutil

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

var (
	cgnatPrefix      = netip.MustParsePrefix("100.64.0.0/10")
	ipv4Reserved     = netip.MustParsePrefix("240.0.0.0/4")
	ErrBlockedHost   = errors.New("target host or IP is not allowed")
	defaultNetDialer = &net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
)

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
	if cgnatPrefix.Contains(ip) || ipv4Reserved.Contains(ip) {
		return true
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
}

// DialContext resolves addr, rejects any non-public IP (unless AllowPrivateTargets() is true),
// and dials the validated IP directly.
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

	if err := ValidatePublicHost(host); err != nil {
		return nil, err
	}

	var ips []netip.Addr
	if ip, err := netip.ParseAddr(host); err == nil {
		ips = []netip.Addr{ip.Unmap()}
	} else {
		resolver := d.Resolver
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
			if IsBlockedIP(unmapped) {
				return nil, fmt.Errorf("%w: %s resolved to blocked IP %s", ErrBlockedHost, host, unmapped)
			}
			ips = append(ips, unmapped)
		}
	}

	ordered := ips
	if d.PreferIPv4 && len(ips) > 1 {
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

	var lastErr error
	for _, ip := range ordered {
		target := net.JoinHostPort(ip.String(), port)
		dialNet := "tcp"
		if ip.Is4() {
			dialNet = "tcp4"
		} else if ip.Is6() {
			dialNet = "tcp6"
		}
		conn, err := dialer.DialContext(ctx, dialNet, target)
		if err == nil {
			return conn, nil
		}
		lastErr = err
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("dial %s: no usable addresses", addr)
	}
	return nil, lastErr
}
