// SPDX-License-Identifier: AGPL-3.0-only
// Package imap defines the AccountWatcher interface for maintaining IMAP IDLE sessions
// and emitting zero-knowledge wake-up events when new messages arrive.
package imap

import (
	"context"

	"github.com/xihale/puremail-push-relay/internal/relay"
)

// AccountSpec describes an IMAP account watched by the self-hosted relay.
type AccountSpec struct {
	AccountID string
	Host      string
	Port      int
	Username  string
	Mailbox   string
}

// WakeupHandler is invoked whenever an IMAP IDLE session observes a new message.
type WakeupHandler func(ctx context.Context, payload relay.WakeupPayload) error

// AccountWatcher maintains persistent IMAP IDLE connections (ready for go-imap/v2 integration).
type AccountWatcher interface {
	Watch(ctx context.Context, spec AccountSpec, onWakeup WakeupHandler) error
}

// NoopWatcher is a placeholder AccountWatcher that blocks until ctx is canceled.
// Replace with a go-imap/v2 IDLE implementation when wiring live IMAP accounts.
type NoopWatcher struct{}

func (NoopWatcher) Watch(ctx context.Context, _ AccountSpec, _ WakeupHandler) error {
	<-ctx.Done()
	return ctx.Err()
}
