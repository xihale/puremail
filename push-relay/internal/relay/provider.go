// SPDX-License-Identifier: AGPL-3.0-only
// Package relay defines zero-knowledge push wake-up payloads and delivery providers.
package relay

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"time"
)

// WakeupPayload is the zero-knowledge JSON message sent to wake up PureMail.
// It intentionally contains only routing metadata and never email subjects or bodies.
type WakeupPayload struct {
	AccountID string `json:"account_id"`
	Mailbox   string `json:"mailbox"`
	UID       uint32 `json:"uid,omitempty"`
	Timestamp int64  `json:"ts"`
}

// PushProvider delivers a zero-knowledge WakeupPayload to a registered device endpoint.
type PushProvider interface {
	Name() string
	Send(ctx context.Context, endpoint string, payload WakeupPayload) error
}

// UnifiedPushProvider delivers wake-up payloads via HTTP POST to a UnifiedPush endpoint
// (such as ntfy, Sunup, or NextPush).
type UnifiedPushProvider struct {
	Client *http.Client
}

// NewUnifiedPushProvider creates a UnifiedPushProvider with sensible default timeouts.
func NewUnifiedPushProvider() *UnifiedPushProvider {
	return &UnifiedPushProvider{
		Client: &http.Client{Timeout: 10 * time.Second},
	}
}

func (p *UnifiedPushProvider) Name() string { return "unifiedpush" }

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

	raw, err := json.Marshal(payload)
	if err != nil {
		return fmt.Errorf("unifiedpush: marshal payload: %w", err)
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(raw))
	if err != nil {
		return fmt.Errorf("unifiedpush: build request: %w", err)
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("TTL", "86400")

	client := p.Client
	if client == nil {
		client = http.DefaultClient
	}
	resp, err := client.Do(req)
	if err != nil {
		return fmt.Errorf("unifiedpush: send request: %w", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("unifiedpush: distributor returned HTTP %d", resp.StatusCode)
	}
	return nil
}

// FCMProvider is a stub provider reserved for future self-hosted FCM HTTP v1 support.
type FCMProvider struct {
	ProjectID string
}

func (p *FCMProvider) Name() string { return "fcm-v1-stub" }

func (p *FCMProvider) Send(_ context.Context, _ string, _ WakeupPayload) error {
	return errors.New("fcm: HTTP v1 provider not implemented in skeleton; use UnifiedPush")
}
