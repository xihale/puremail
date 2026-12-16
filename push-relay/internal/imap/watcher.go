// SPDX-License-Identifier: AGPL-3.0-only
// Package imap maintains persistent go-imap/v2 IDLE sessions and emits zero-knowledge
// wake-up events whenever new mail arrives in a watched mailbox.
package imap

import (
	"context"
	"crypto/tls"
	"fmt"
	"log"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/emersion/go-imap/v2/imapclient"
	"github.com/xihale/puremail-push-relay/internal/relay"
)

const (
	defaultIdleRefresh = 20 * time.Minute // RFC 2177 recommends < 29 minutes
	initialBackoff     = 2 * time.Second
	maxBackoff         = 60 * time.Second
)

// AccountSpec describes an IMAP account watched by the self-hosted relay.
type AccountSpec struct {
	AccountID string
	Email     string
	Host      string
	Port      int
	TLSMode   string // "tls" (default), "starttls", or "none"
	Username  string
	Password  string
	Mailbox   string // defaults to "INBOX"
}

// WakeupHandler is invoked whenever an IMAP IDLE session observes a new message.
type WakeupHandler func(ctx context.Context, payload relay.WakeupPayload) error

// AccountWatcher maintains a persistent IMAP IDLE connection for one account.
type AccountWatcher interface {
	Watch(ctx context.Context, spec AccountSpec, onWakeup WakeupHandler) error
}

// IDLEWatcher implements AccountWatcher using github.com/emersion/go-imap/v2.
type IDLEWatcher struct {
	IdleRefresh time.Duration
}

// Watch connects to the IMAP server, enters IDLE on INBOX, refreshes every 20 minutes,
// and reconnects with exponential backoff until ctx is canceled.
func (w IDLEWatcher) Watch(ctx context.Context, spec AccountSpec, onWakeup WakeupHandler) error {
	mailbox := strings.TrimSpace(spec.Mailbox)
	if mailbox == "" {
		mailbox = "INBOX"
	}
	port := spec.Port
	if port <= 0 {
		if strings.EqualFold(spec.TLSMode, "starttls") {
			port = 143
		} else {
			port = 993
		}
	}
	refreshInterval := w.IdleRefresh
	if refreshInterval <= 0 {
		refreshInterval = defaultIdleRefresh
	}

	backoff := initialBackoff
	for {
		if ctx.Err() != nil {
			return nil
		}

		connected, err := w.runSession(ctx, spec, mailbox, port, refreshInterval, onWakeup)
		if ctx.Err() != nil {
			return nil
		}
		if connected {
			backoff = initialBackoff
		}
		if err != nil {
			log.Printf("imap watcher [%s/%s]: %v (reconnecting in %s)", spec.AccountID, spec.Host, err, backoff)
		}

		timer := time.NewTimer(backoff)
		select {
		case <-ctx.Done():
			timer.Stop()
			return nil
		case <-timer.C:
		}
		backoff *= 2
		if backoff > maxBackoff {
			backoff = maxBackoff
		}
	}
}

func (w IDLEWatcher) runSession(
	ctx context.Context,
	spec AccountSpec,
	mailbox string,
	port int,
	refreshInterval time.Duration,
	onWakeup WakeupHandler,
) (bool, error) {
	addr := net.JoinHostPort(spec.Host, strconv.Itoa(port))
	updates := make(chan uint32, 16)

	options := &imapclient.Options{
		TLSConfig: &tls.Config{
			ServerName: spec.Host,
			MinVersion: tls.VersionTLS12,
		},
		Dialer: &net.Dialer{Timeout: 20 * time.Second},
		UnilateralDataHandler: &imapclient.UnilateralDataHandler{
			Mailbox: func(data *imapclient.UnilateralDataMailbox) {
				if data != nil && data.NumMessages != nil {
					select {
					case updates <- *data.NumMessages:
					default:
					}
				}
			},
		},
	}

	var (
		client *imapclient.Client
		err    error
	)
	switch strings.ToLower(strings.TrimSpace(spec.TLSMode)) {
	case "starttls":
		client, err = imapclient.DialStartTLS(addr, options)
	case "none":
		client, err = imapclient.DialInsecure(addr, options)
	default:
		client, err = imapclient.DialTLS(addr, options)
	}
	if err != nil {
		return false, fmt.Errorf("dial %s: %w", addr, err)
	}
	defer client.Close()

	if err := client.Login(spec.Username, spec.Password).Wait(); err != nil {
		return false, fmt.Errorf("login: %w", err)
	}

	selectData, err := client.Select(mailbox, nil).Wait()
	if err != nil {
		return false, fmt.Errorf("select %s: %w", mailbox, err)
	}

	lastCount := selectData.NumMessages
	log.Printf("imap watcher [%s/%s]: IDLE started on %s (messages=%d)", spec.AccountID, spec.Host, mailbox, lastCount)

	for {
		if ctx.Err() != nil {
			return true, nil
		}

		idleCmd, err := client.Idle()
		if err != nil {
			return true, fmt.Errorf("start idle: %w", err)
		}

		idleDone := make(chan error, 1)
		go func() {
			idleDone <- idleCmd.Wait()
		}()

		refreshTimer := time.NewTimer(refreshInterval)
		refreshNeeded := false

	idleLoop:
		for {
			select {
			case <-ctx.Done():
				refreshTimer.Stop()
				_ = idleCmd.Close()
				<-idleDone
				return true, nil

			case err := <-idleDone:
				refreshTimer.Stop()
				if err != nil {
					return true, fmt.Errorf("idle ended: %w", err)
				}
				break idleLoop

			case <-refreshTimer.C:
				refreshNeeded = true
				_ = idleCmd.Close()
				if err := <-idleDone; err != nil {
					return true, fmt.Errorf("idle refresh close: %w", err)
				}
				break idleLoop

			case count := <-updates:
				if count > lastCount {
					lastCount = count
					payload := relay.WakeupPayload{
						AccountID: spec.AccountID,
						Mailbox:   mailbox,
						UID:       0,
						Timestamp: time.Now().Unix(),
					}
					go func(p relay.WakeupPayload) {
						wakeCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
						defer cancel()
						if err := onWakeup(wakeCtx, p); err != nil {
							log.Printf("imap watcher [%s]: wakeup delivery error: %v", spec.AccountID, err)
						}
					}(payload)
				} else if count < lastCount {
					lastCount = count
				}
			}
		}

		if refreshNeeded {
			// Periodic NOOP keeps NAT/firewalls alive between IDLE cycles.
			if err := client.Noop().Wait(); err != nil {
				return true, fmt.Errorf("noop after idle refresh: %w", err)
			}
		}
	}
}

// Manager coordinates per-user IMAP IDLE watcher goroutines.
type Manager struct {
	watcher AccountWatcher

	mu       sync.Mutex
	watchers map[string]map[string]context.CancelFunc // userID -> accountID -> cancel
}

// NewManager creates a Manager backed by watcher (defaults to IDLEWatcher).
func NewManager(watcher AccountWatcher) *Manager {
	if watcher == nil {
		watcher = IDLEWatcher{}
	}
	return &Manager{
		watcher:  watcher,
		watchers: make(map[string]map[string]context.CancelFunc),
	}
}

// SyncUser replaces all active watchers for userID with accounts.
func (m *Manager) SyncUser(parentCtx context.Context, userID string, accounts []AccountSpec, onWakeup WakeupHandler) {
	m.mu.Lock()
	defer m.mu.Unlock()

	if existing, ok := m.watchers[userID]; ok {
		for _, cancel := range existing {
			cancel()
		}
		delete(m.watchers, userID)
	}

	if len(accounts) == 0 {
		return
	}

	userMap := make(map[string]context.CancelFunc, len(accounts))
	for _, spec := range accounts {
		if strings.TrimSpace(spec.AccountID) == "" || strings.TrimSpace(spec.Host) == "" {
			continue
		}
		ctx, cancel := context.WithCancel(parentCtx)
		userMap[spec.AccountID] = cancel
		specCopy := spec
		go func() {
			_ = m.watcher.Watch(ctx, specCopy, onWakeup)
		}()
	}
	if len(userMap) > 0 {
		m.watchers[userID] = userMap
	}
}

// StopUser cancels all watchers for userID.
func (m *Manager) StopUser(userID string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if existing, ok := m.watchers[userID]; ok {
		for _, cancel := range existing {
			cancel()
		}
		delete(m.watchers, userID)
	}
}

// ActiveCount returns the number of active watchers for userID.
func (m *Manager) ActiveCount(userID string) int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.watchers[userID])
}

// StopAll cancels every active watcher across all users.
func (m *Manager) StopAll() {
	m.mu.Lock()
	defer m.mu.Unlock()
	for uid, userMap := range m.watchers {
		for _, cancel := range userMap {
			cancel()
		}
		delete(m.watchers, uid)
	}
}
