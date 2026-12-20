// SPDX-License-Identifier: AGPL-3.0-only
// Package relay defines content-free push wake-up payloads and delivery providers.
package relay

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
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

// WakeupAAD binds encrypted wake-up envelopes to the v1 wake-up protocol.
const WakeupAAD = "puremail-wakeup-v1"

// EncryptedWakeupEnvelope wraps a WakeupPayload encrypted with a per-device
// AES-256-GCM key so UnifiedPush distributors cannot correlate accounts or devices.
type EncryptedWakeupEnvelope struct {
	Version    int    `json:"v"`
	Nonce      string `json:"n"`
	Ciphertext string `json:"ct"`
}

// ValidateWakeupKeyHex validates a 64-character hex-encoded AES-256 key.
func ValidateWakeupKeyHex(keyHex string) ([]byte, error) {
	if len(keyHex) != 64 {
		return nil, errors.New("unifiedpush: wakeup_key must be 64 hex characters (32 bytes)")
	}
	key, err := hex.DecodeString(keyHex)
	if err != nil || len(key) != 32 {
		return nil, errors.New("unifiedpush: wakeup_key must be valid hex")
	}
	return key, nil
}

// EncryptWakeupPayload encrypts payload with AES-256-GCM using the device's 32-byte hex key.
func EncryptWakeupPayload(keyHex string, payload WakeupPayload) (EncryptedWakeupEnvelope, error) {
	key, err := ValidateWakeupKeyHex(keyHex)
	if err != nil {
		return EncryptedWakeupEnvelope{}, err
	}
	if payload.AccountID == "" {
		return EncryptedWakeupEnvelope{}, errors.New("unifiedpush: empty account_id")
	}
	if payload.Mailbox == "" {
		payload.Mailbox = "INBOX"
	}
	if payload.Timestamp == 0 {
		payload.Timestamp = time.Now().Unix()
	}
	plaintext, err := json.Marshal(payload)
	if err != nil {
		return EncryptedWakeupEnvelope{}, fmt.Errorf("unifiedpush: marshal payload: %w", err)
	}
	defer clear(plaintext)

	block, err := aes.NewCipher(key)
	if err != nil {
		return EncryptedWakeupEnvelope{}, fmt.Errorf("unifiedpush: init cipher: %w", err)
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return EncryptedWakeupEnvelope{}, fmt.Errorf("unifiedpush: init gcm: %w", err)
	}
	nonce := make([]byte, gcm.NonceSize())
	if _, err := io.ReadFull(rand.Reader, nonce); err != nil {
		return EncryptedWakeupEnvelope{}, fmt.Errorf("unifiedpush: generate nonce: %w", err)
	}
	sealed := gcm.Seal(nil, nonce, plaintext, []byte(WakeupAAD))
	return EncryptedWakeupEnvelope{
		Version:    1,
		Nonce:      base64.RawURLEncoding.EncodeToString(nonce),
		Ciphertext: base64.RawURLEncoding.EncodeToString(sealed),
	}, nil
}

// PushProvider delivers a content-free WakeupPayload to a registered device endpoint.
type PushProvider interface {
	Send(ctx context.Context, endpoint string, payload WakeupPayload) error
}

// EncryptedPushProvider is an optional interface implemented by providers that can
// deliver per-device AES-256-GCM encrypted wake-up envelopes.
type EncryptedPushProvider interface {
	SendEncrypted(ctx context.Context, endpoint string, env EncryptedWakeupEnvelope) error
}

// HTTPStatusError is returned when a UnifiedPush distributor responds with a non-2xx status.
type HTTPStatusError struct {
	StatusCode int
}

func (e *HTTPStatusError) Error() string {
	return fmt.Sprintf("unifiedpush: distributor returned HTTP %d", e.StatusCode)
}

// UnifiedPushProvider delivers wake-up payloads via HTTP POST to a UnifiedPush endpoint
// (such as ntfy, Sunup, or NextPush).
//
// When AuthToken is set, it is sent as "Authorization: Bearer <token>" ONLY to endpoints
// whose hostname explicitly matches an entry in AuthHosts (fail-closed to prevent leaking
// private distributor tokens to third-party UnifiedPush servers).
type UnifiedPushProvider struct {
	Client    *http.Client
	AuthToken string
	AuthHosts []string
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
	return p.postJSON(ctx, endpoint, raw)
}

func (p *UnifiedPushProvider) SendEncrypted(ctx context.Context, endpoint string, env EncryptedWakeupEnvelope) error {
	if endpoint == "" {
		return errors.New("unifiedpush: empty endpoint")
	}
	if env.Version != 1 || env.Nonce == "" || env.Ciphertext == "" {
		return errors.New("unifiedpush: invalid encrypted envelope")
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
	if err := json.NewEncoder(buf).Encode(env); err != nil {
		return fmt.Errorf("unifiedpush: marshal envelope: %w", err)
	}
	raw := bytes.TrimSuffix(buf.Bytes(), []byte{'\n'})
	return p.postJSON(ctx, endpoint, raw)
}

func (p *UnifiedPushProvider) postJSON(ctx context.Context, endpoint string, raw []byte) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(raw))
	if err != nil {
		return fmt.Errorf("unifiedpush: build request: %w", netutil.SanitizeError(err))
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("TTL", "86400")
	if p.AuthToken != "" && matchesAuthHost(endpoint, p.AuthHosts) {
		req.Header.Set("Authorization", "Bearer "+p.AuthToken)
	}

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
		return &HTTPStatusError{StatusCode: resp.StatusCode}
	}
	return nil
}

func matchesAuthHost(rawURL string, allowedHosts []string) bool {
	if len(allowedHosts) == 0 {
		return false
	}
	u, err := url.Parse(rawURL)
	if err != nil {
		return false
	}
	host := strings.ToLower(strings.TrimSpace(u.Hostname()))
	if host == "" {
		return false
	}
	for _, allowed := range allowedHosts {
		if strings.ToLower(strings.TrimSpace(allowed)) == host {
			return true
		}
	}
	return false
}
