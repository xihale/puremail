// SPDX-License-Identifier: AGPL-3.0-only
package imap

import (
	"bufio"
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/xihale/puremail-push-relay/internal/netutil"
)

// ProxyConfig controls optional outbound SOCKS5 / HTTP CONNECT proxying for IMAP connections.
type ProxyConfig struct {
	ProxyURL   string        // e.g. "socks5h://127.0.0.1:7890" or "http://127.0.0.1:7890"
	ProxyHosts []string      // optional suffix allowlist (e.g. "gmail.com,googlemail.com"); empty = all non-bypassed hosts
	NoProxy    []string      // optional suffix bypass list (e.g. "qq.com,163.com")
	Resolver   *net.Resolver // optional DNS resolver for local SSRF validation before dialing proxy
}

// ProxyConfigFromEnv loads ProxyConfig from IMAP_PROXY, IMAP_PROXY_HOSTS, and IMAP_NO_PROXY.
func ProxyConfigFromEnv() (ProxyConfig, error) {
	cfg := ProxyConfig{
		ProxyURL:   strings.TrimSpace(os.Getenv("IMAP_PROXY")),
		ProxyHosts: splitHostPatterns(os.Getenv("IMAP_PROXY_HOSTS")),
		NoProxy:    splitHostPatterns(os.Getenv("IMAP_NO_PROXY")),
	}
	if err := cfg.Validate(); err != nil {
		return ProxyConfig{}, err
	}
	return cfg, nil
}

// Validate checks that ProxyURL (when non-empty) has a supported scheme and host.
func (c ProxyConfig) Validate() error {
	if strings.TrimSpace(c.ProxyURL) == "" {
		return nil
	}
	u, err := url.Parse(strings.TrimSpace(c.ProxyURL))
	if err != nil {
		return fmt.Errorf("invalid IMAP_PROXY URL: %w", netutil.SanitizeError(err))
	}
	switch strings.ToLower(u.Scheme) {
	case "socks5", "socks5h", "http":
	default:
		return fmt.Errorf("unsupported IMAP_PROXY scheme %q (use socks5, socks5h, or http)", u.Scheme)
	}
	if u.Host == "" {
		return errors.New("IMAP_PROXY must include host:port")
	}
	return nil
}

// Enabled reports whether a proxy URL is configured.
func (c ProxyConfig) Enabled() bool {
	return strings.TrimSpace(c.ProxyURL) != ""
}

// ShouldProxy decides whether targetHost should be routed through ProxyURL.
// NoProxy always takes precedence; if ProxyHosts is non-empty, only matching hosts are proxied.
func (c ProxyConfig) ShouldProxy(targetHost string) bool {
	if !c.Enabled() {
		return false
	}
	host := strings.ToLower(strings.TrimSpace(targetHost))
	if host == "" {
		return false
	}
	for _, pat := range c.NoProxy {
		if hostMatchesPattern(host, pat) {
			return false
		}
	}
	if len(c.ProxyHosts) > 0 {
		for _, pat := range c.ProxyHosts {
			if hostMatchesPattern(host, pat) {
				return true
			}
		}
		return false
	}
	return true
}

// DialContext connects to targetAddr directly or through the configured proxy.
// Returns (conn, usedProxy, err).
func (c ProxyConfig) DialContext(ctx context.Context, targetAddr string) (net.Conn, bool, error) {
	host, portStr, err := net.SplitHostPort(targetAddr)
	if err != nil {
		return nil, false, fmt.Errorf("invalid target address %q: %w", targetAddr, err)
	}
	portNum, pErr := strconv.Atoi(portStr)
	if pErr != nil || portNum < 1 || portNum > 65535 {
		return nil, false, fmt.Errorf("invalid target port %q", portStr)
	}
	if err := netutil.ValidateIMAPHostPort(host, portNum); err != nil {
		return nil, false, fmt.Errorf("blocked target address %q: %w", targetAddr, err)
	}
	if !c.ShouldProxy(host) {
		conn, err := dialIPv4Preferred(ctx, targetAddr)
		return conn, false, err
	}

	u, err := url.Parse(strings.TrimSpace(c.ProxyURL))
	if err != nil {
		return nil, true, fmt.Errorf("parse proxy URL: %w", netutil.SanitizeError(err))
	}
	proxyAddr := u.Host
	if _, _, splitErr := net.SplitHostPort(proxyAddr); splitErr != nil {
		if strings.EqualFold(u.Scheme, "http") {
			proxyAddr = net.JoinHostPort(proxyAddr, "8080")
		} else {
			proxyAddr = net.JoinHostPort(proxyAddr, "1080")
		}
	}

	dialCtx, cancel := context.WithTimeout(ctx, dialTimeout)
	defer cancel()

	// Resolve and validate the target host locally before dialing the proxy so a
	// malicious DNS record pointing to a private/loopback/metadata IP cannot bypass
	// SSRF protection via remote proxy resolution. The caller preserves the original
	// hostname in tls.Config.ServerName for TLS SNI and certificate verification.
	if netutil.AllowPrivateTargets() {
		conn, err := dialThroughProxy(dialCtx, u, proxyAddr, host, portStr, uint16(portNum))
		if err != nil {
			return nil, true, err
		}
		return conn, true, nil
	}

	ips, resErr := netutil.ResolveAndValidateHost(dialCtx, c.Resolver, host, true)
	if resErr != nil {
		return nil, true, fmt.Errorf("blocked target address %q: %w", targetAddr, resErr)
	}

	conn, err := netutil.DialStaggered(dialCtx, ips, true, 0, func(attemptCtx context.Context, ip netip.Addr) (net.Conn, error) {
		return dialThroughProxy(attemptCtx, u, proxyAddr, ip.String(), portStr, uint16(portNum))
	})
	if err != nil {
		return nil, true, err
	}
	return conn, true, nil
}

// dialThroughProxy opens a TCP connection to proxyAddr and runs the SOCKS5 or
// HTTP CONNECT handshake, strictly bounded by ctx's deadline and cancellation.
func dialThroughProxy(
	ctx context.Context,
	u *url.URL,
	proxyAddr string,
	connectHost string,
	portStr string,
	portNum uint16,
) (net.Conn, error) {
	rawConn, err := imapNetDialer.DialContext(ctx, "tcp", proxyAddr)
	if err != nil {
		return nil, fmt.Errorf("dial proxy %s: %w", proxyAddr, err)
	}

	stopCancel := context.AfterFunc(ctx, func() {
		_ = rawConn.SetDeadline(time.Now())
		_ = rawConn.Close()
	})

	conn := rawConn
	connectAddr := net.JoinHostPort(connectHost, portStr)
	var hsErr error
	switch strings.ToLower(u.Scheme) {
	case "socks5", "socks5h":
		hsErr = socks5Connect(rawConn, u.User, connectHost, portNum)
	case "http":
		var tunConn net.Conn
		tunConn, hsErr = httpConnect(rawConn, u.User, connectAddr)
		if hsErr == nil && tunConn != nil {
			conn = tunConn
		}
	default:
		hsErr = fmt.Errorf("unsupported proxy scheme %q", u.Scheme)
	}

	if !stopCancel() {
		_ = rawConn.Close()
		if ctxErr := ctx.Err(); ctxErr != nil {
			return nil, ctxErr
		}
		if hsErr != nil {
			return nil, hsErr
		}
		return nil, context.Canceled
	}
	if hsErr != nil {
		_ = rawConn.Close()
		return nil, hsErr
	}
	_ = conn.SetDeadline(time.Time{})
	return conn, nil
}

// socks5Connect performs an RFC 1928 SOCKS5 CONNECT handshake using ATYP=0x03 (domain name)
// so DNS resolution happens remotely on the proxy (socks5h semantics).
func socks5Connect(conn net.Conn, user *url.Userinfo, host string, port uint16) error {
	var username, password string
	hasAuth := false
	if user != nil {
		username = user.Username()
		password, _ = user.Password()
		hasAuth = username != "" || password != ""
	}

	// 1. Greeting
	var greetingBuf [4]byte
	var greeting []byte
	if hasAuth {
		greetingBuf = [4]byte{0x05, 0x02, 0x00, 0x02}
		greeting = greetingBuf[:4]
	} else {
		greetingBuf = [4]byte{0x05, 0x01, 0x00, 0x00}
		greeting = greetingBuf[:3]
	}
	if _, err := conn.Write(greeting); err != nil {
		return fmt.Errorf("socks5 greeting write: %w", err)
	}
	var methodResp [2]byte
	if _, err := io.ReadFull(conn, methodResp[:]); err != nil {
		return fmt.Errorf("socks5 greeting read: %w", err)
	}
	if methodResp[0] != 0x05 {
		return fmt.Errorf("socks5 invalid version 0x%02x", methodResp[0])
	}

	// 2. Optional RFC 1929 username/password auth
	switch methodResp[1] {
	case 0x00:
		// No authentication required
	case 0x02:
		if !hasAuth {
			return errors.New("socks5 proxy requires username/password authentication")
		}
		if len(username) > 255 || len(password) > 255 {
			return errors.New("socks5 credentials exceed 255 bytes")
		}
		authReq := make([]byte, 0, 3+len(username)+len(password))
		authReq = append(authReq, 0x01, byte(len(username)))
		authReq = append(authReq, username...)
		authReq = append(authReq, byte(len(password)))
		authReq = append(authReq, password...)
		if _, err := conn.Write(authReq); err != nil {
			return fmt.Errorf("socks5 auth write: %w", err)
		}
		var authResp [2]byte
		if _, err := io.ReadFull(conn, authResp[:]); err != nil {
			return fmt.Errorf("socks5 auth read: %w", err)
		}
		if authResp[1] != 0x00 {
			return fmt.Errorf("socks5 authentication failed (status 0x%02x)", authResp[1])
		}
	case 0xFF:
		return errors.New("socks5 proxy rejected all authentication methods")
	default:
		return fmt.Errorf("socks5 unsupported auth method 0x%02x", methodResp[1])
	}

	// 3. CONNECT request: use IPv4 (ATYP=0x01) / IPv6 (ATYP=0x04) for locally validated IP
	// addresses to prevent proxy-side DNS rebinding, falling back to ATYP=0x03 only for hostnames.
	var reqBuf [7 + 255]byte
	req := reqBuf[:0]
	if ip, err := netip.ParseAddr(host); err == nil {
		ip = ip.Unmap()
		if ip.Is4() {
			a4 := ip.As4()
			req = append(req, 0x05, 0x01, 0x00, 0x01)
			req = append(req, a4[:]...)
		} else {
			a16 := ip.As16()
			req = append(req, 0x05, 0x01, 0x00, 0x04)
			req = append(req, a16[:]...)
		}
	} else {
		if len(host) > 255 {
			return errors.New("socks5 target host exceeds 255 bytes")
		}
		req = append(req, 0x05, 0x01, 0x00, 0x03, byte(len(host)))
		req = append(req, host...)
	}
	req = append(req, byte(port>>8), byte(port&0xFF))
	if _, err := conn.Write(req); err != nil {
		return fmt.Errorf("socks5 connect write: %w", err)
	}

	// 4. CONNECT reply
	var hdr [4]byte
	if _, err := io.ReadFull(conn, hdr[:]); err != nil {
		return fmt.Errorf("socks5 connect reply read: %w", err)
	}
	if hdr[0] != 0x05 {
		return fmt.Errorf("socks5 invalid reply version 0x%02x", hdr[0])
	}
	if hdr[1] != 0x00 {
		return fmt.Errorf("socks5 connect failed (reply code 0x%02x)", hdr[1])
	}

	var addrLen int
	switch hdr[3] {
	case 0x01:
		addrLen = 4
	case 0x04:
		addrLen = 16
	case 0x03:
		var lenBuf [1]byte
		if _, err := io.ReadFull(conn, lenBuf[:]); err != nil {
			return fmt.Errorf("socks5 reply domain length: %w", err)
		}
		addrLen = int(lenBuf[0])
	default:
		return fmt.Errorf("socks5 unknown reply ATYP 0x%02x", hdr[3])
	}
	var discard [255 + 2]byte
	if _, err := io.ReadFull(conn, discard[:addrLen+2]); err != nil {
		return fmt.Errorf("socks5 reply addr discard: %w", err)
	}
	return nil
}

type bufferedConn struct {
	net.Conn
	r *bufio.Reader
}

func (b *bufferedConn) Read(p []byte) (int, error) {
	return b.r.Read(p)
}

// httpConnect establishes a TCP tunnel through an HTTP CONNECT proxy.
func httpConnect(conn net.Conn, user *url.Userinfo, targetAddr string) (net.Conn, error) {
	var b strings.Builder
	b.WriteString("CONNECT ")
	b.WriteString(targetAddr)
	b.WriteString(" HTTP/1.1\r\nHost: ")
	b.WriteString(targetAddr)
	b.WriteString("\r\n")
	if user != nil {
		u := user.Username()
		p, _ := user.Password()
		if u != "" || p != "" {
			cred := base64.StdEncoding.EncodeToString([]byte(u + ":" + p))
			b.WriteString("Proxy-Authorization: Basic ")
			b.WriteString(cred)
			b.WriteString("\r\n")
		}
	}
	b.WriteString("\r\n")

	if _, err := io.WriteString(conn, b.String()); err != nil {
		return nil, fmt.Errorf("http proxy connect write: %w", err)
	}

	br := bufio.NewReader(conn)
	resp, err := http.ReadResponse(br, &http.Request{Method: http.MethodConnect})
	if err != nil {
		if resp != nil && resp.Body != nil {
			_ = resp.Body.Close()
		}
		return nil, fmt.Errorf("http proxy connect read: %w", err)
	}
	if resp == nil {
		return nil, errors.New("http proxy connect read: nil response")
	}
	if resp.Body != nil {
		_ = resp.Body.Close()
	}
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("http proxy connect rejected: %s", resp.Status)
	}
	if br.Buffered() > 0 {
		return &bufferedConn{Conn: conn, r: br}, nil
	}
	return conn, nil
}

func splitHostPatterns(raw string) []string {
	var out []string
	for part := range strings.SplitSeq(raw, ",") {
		p := strings.ToLower(strings.TrimSpace(part))
		p = strings.TrimPrefix(p, "*.")
		p = strings.TrimPrefix(p, ".")
		if p != "" {
			out = append(out, p)
		}
	}
	return out
}

func hostMatchesPattern(host, pattern string) bool {
	if pattern == "*" || host == pattern {
		return true
	}
	return len(host) > len(pattern) && host[len(host)-len(pattern)-1] == '.' && strings.HasSuffix(host, pattern)
}
