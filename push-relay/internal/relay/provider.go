// SPDX-License-Identifier: AGPL-3.0-only
// Package relay defines content-free push wake-up payloads and delivery providers.
package relay

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"sync"
	"time"

	"github.com/xihale/puremail-push-relay/internal/netutil"
)

// WakeupPayload is the content-free JSON message sent to wake up PureMail.
// It intentionally contains only routing metadata and never email subjects or bodies.
type WakeupPayload struct {
	AccountID string `json:"account_id"`
	Mailbox   string `json:"mailbox"`
	UID       uint32 `json:"uid,omitempty"`
	Timestamp int64  `json:"ts"`
}

// PushProvider delivers a content-free WakeupPayload to a registered device endpoint.
type PushProvider interface {
	Send(ctx context.Context, endpoint string, payload WakeupPayload) error
}

// UnifiedPushProvider delivers wake-up payloads via HTTP POST to a UnifiedPush endpoint
// (such as ntfy, Sunup, or NextPush).
type UnifiedPushProvider struct {
	Client *http.Client
}

const maxDrainBytes = 64 * 1024

var (
	defaultClientOnce sync.Once
	defaultClient     *http.Client

	payloadBufPool = sync.Pool{
		New: func() any {
			return bytes.NewBuffer(make([]byte, 0, 256))
		},
	}
)

func defaultSafeHTTPClient() *http.Client {
	transport := http.DefaultTransport.(*http.Transport).Clone()
	// Disable environment proxy (HTTP_PROXY/HTTPS_PROXY) so outbound requests
	// cannot bypass SSRF-pinned dialing.
	transport.Proxy = nil
	safeDialer := netutil.SafeDialer{
		Dialer: &net.Dialer{
			Timeout:   10 * time.Second,
			KeepAlive: 30 * time.Second,
		},
	}
	transport.DialContext = safeDialer.DialContext
	transport.MaxIdleConns = 100
	transport.MaxIdleConnsPerHost = 32
	transport.MaxConnsPerHost = 64
	transport.IdleConnTimeout = 90 * time.Second
	transport.TLSHandshakeTimeout = 10 * time.Second
	transport.ResponseHeaderTimeout = 10 * time.Second
	transport.ExpectContinueTimeout = 1 * time.Second
	transport.ForceAttemptHTTP2 = true
	transport.TLSClientConfig = &tls.Config{
		MinVersion:         tls.VersionTLS12,
		ClientSessionCache: tls.NewLRUClientSessionCache(64),
	}
	return &http.Client{
		Timeout:   10 * time.Second,
		Transport: transport,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
}

func sharedDefaultHTTPClient() *http.Client {
	defaultClientOnce.Do(func() {
		defaultClient = defaultSafeHTTPClient()
	})
	return defaultClient
}

// NewUnifiedPushProvider creates a UnifiedPushProvider with SSRF-safe dialing,
// disabled redirects, and sensible default timeouts.
func NewUnifiedPushProvider() *UnifiedPushProvider {
	return &UnifiedPushProvider{
		Client: defaultSafeHTTPClient(),
	}
}

func (p *UnifiedPushProvider) Send(ctx context.Context, endpoint string, payload WakeupPayload) error {
	if endpoint == "" {
		return errors.New("unifiedpush: empty endpoint")
	}
	if payload.AccountID == "" {
		return errors.New("unifiedpush: empty account_id")
	}
	if payload.Mailbox == "" {
		payload.Mailbox = "INBOX"
	}
	if payload.Timestamp == 0 {
		payload.Timestamp = time.Now().Unix()
	}

	buf := payloadBufPool.Get().(*bytes.Buffer)
	buf.Reset()
	defer func() {
		clear(buf.Bytes())
		buf.Reset()
		if buf.Cap() <= 4096 {
			payloadBufPool.Put(buf)
		}
	}()
	if err := json.NewEncoder(buf).Encode(payload); err != nil {
		return fmt.Errorf("unifiedpush: marshal payload: %w", err)
	}
	raw := bytes.TrimSuffix(buf.Bytes(), []byte{'\n'})

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(raw))
	if err != nil {
		return fmt.Errorf("unifiedpush: build request: %w", netutil.SanitizeError(err))
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("TTL", "86400")

	client := p.Client
	if client == nil {
		client = sharedDefaultHTTPClient()
	}
	resp, err := client.Do(req)
	if err != nil {
		return fmt.Errorf("unifiedpush: send request: %w", netutil.SanitizeError(err))
	}
	defer func() {
		// Drain bounded response body so HTTP/1.1 keep-alive connections can be reused.
		_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, maxDrainBytes))
		_ = resp.Body.Close()
	}()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("unifiedpush: distributor returned HTTP %d", resp.StatusCode)
	}
	return nil
}
