// SPDX-License-Identifier: AGPL-3.0-only
// Package imap maintains persistent go-imap/v2 sessions (IDLE when supported, or
// 15-second NOOP+STATUS polling fallback on servers that do not advertise IDLE)
// and emits zero-knowledge wake-up events whenever new mail arrives in a watched mailbox.
package imap

import (
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	goimap "github.com/emersion/go-imap/v2"
	"github.com/emersion/go-imap/v2/imapclient"
	"github.com/xihale/puremail-push-relay/internal/netutil"
	"github.com/xihale/puremail-push-relay/internal/relay"
)

const (
	defaultIdleRefresh  = 30 * time.Second // Keeps QQ Mail IDLE alive & guarantees <=30s catch-up
	defaultPollInterval = 15 * time.Second // Fallback poll interval when server lacks IDLE
	dialTimeout         = 15 * time.Second
	stepTimeout         = 20 * time.Second
	pollCmdTimeout      = 15 * time.Second
	initialBackoff      = 2 * time.Second
	maxBackoff          = 60 * time.Second
	maxConcurrentWakeup = 4
)

var (
	imapNetDialer = &net.Dialer{
		Timeout:   dialTimeout,
		KeepAlive: 30 * time.Second,
	}
	imapTLSSessionCache = tls.NewLRUClientSessionCache(128)
)

// mailboxState tracks the observed INBOX high-water marks across IDLE refreshes and reconnects.
type mailboxState struct {
	initialized bool
	lastCount   uint32
	lastUIDNext goimap.UID
}

// observe updates the state with a newly observed (count, uidNext) pair and returns true if
// new mail arrived since the previous observation.
func (s *mailboxState) observe(count *uint32, uidNext goimap.UID) bool {
	if !s.initialized {
		s.initialized = true
		if count != nil {
			s.lastCount = *count
		}
		if uidNext > 0 {
			s.lastUIDNext = uidNext
		}
		return false
	}

	shouldWake := false
	if count != nil {
		if *count > s.lastCount {
			shouldWake = true
		}
		s.lastCount = *count
	}
	if uidNext > 0 {
		if s.lastUIDNext > 0 && uidNext > s.lastUIDNext {
			shouldWake = true
		}
		s.lastUIDNext = uidNext
	}
	return shouldWake
}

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

// WakeupHandler is invoked whenever an IMAP session observes a new message.
type WakeupHandler func(ctx context.Context, payload relay.WakeupPayload) error

// AccountWatcher maintains a persistent IMAP connection for one account.
type AccountWatcher interface {
	Watch(ctx context.Context, spec AccountSpec, onWakeup WakeupHandler) error
}

// IDLEWatcher implements AccountWatcher using github.com/emersion/go-imap/v2 with
// strict greeting synchronization, hard command watchdogs, optional SOCKS5/HTTP proxy,
// and automatic NOOP+STATUS fallback.
type IDLEWatcher struct {
	IdleRefresh  time.Duration
	PollInterval time.Duration
	DebugWriter  io.Writer
	Proxy        ProxyConfig
}

// Watch connects to the IMAP server, waits for the greeting, logs in, checks post-auth
// capabilities, enters IDLE (or 15s NOOP+STATUS polling if IDLE is unsupported), and
// reconnects with exponential backoff until ctx is canceled.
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
	pollInterval := w.PollInterval
	if pollInterval <= 0 {
		pollInterval = defaultPollInterval
	}

	backoff := initialBackoff
	state := &mailboxState{}
	for {
		if ctx.Err() != nil {
			return nil
		}

		connected, err := w.runSession(ctx, spec, mailbox, port, refreshInterval, pollInterval, state, onWakeup)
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

func dialIPv4Preferred(ctx context.Context, addr string) (net.Conn, error) {
	dialCtx, cancel := context.WithTimeout(ctx, dialTimeout)
	defer cancel()

	// Prefer IPv4 first to avoid stalled IPv6 routes on some VPSes (e.g. imap.qq.com AAAA),
	// while enforcing SSRF IP checks at dial time after DNS resolution.
	safe := netutil.SafeDialer{
		Dialer:     imapNetDialer,
		PreferIPv4: true,
	}
	return safe.DialContext(dialCtx, "tcp", addr)
}

// runWithWatchdog executes fn and forcefully invokes onTimeout (closing the underlying socket)
// if fn does not return within timeout or if ctx is canceled.
func runWithWatchdog(ctx context.Context, timeout time.Duration, onTimeout func(), fn func() error) error {
	done := make(chan error, 1)
	go func() {
		done <- fn()
	}()

	timer := time.NewTimer(timeout)
	defer timer.Stop()

	select {
	case err := <-done:
		return err
	case <-ctx.Done():
		if onTimeout != nil {
			onTimeout()
		}
		return ctx.Err()
	case <-timer.C:
		if onTimeout != nil {
			onTimeout()
		}
		return fmt.Errorf("timed out after %s", timeout)
	}
}

func (w IDLEWatcher) resolveDebugWriter() io.Writer {
	if w.DebugWriter != nil {
		return w.DebugWriter
	}
	if strings.TrimSpace(os.Getenv("IMAP_DEBUG")) == "1" {
		return os.Stderr
	}
	return nil
}

func (w IDLEWatcher) runSession(
	ctx context.Context,
	spec AccountSpec,
	mailbox string,
	port int,
	refreshInterval time.Duration,
	pollInterval time.Duration,
	state *mailboxState,
	onWakeup WakeupHandler,
) (bool, error) {
	addr := net.JoinHostPort(spec.Host, strconv.Itoa(port))
	updates := make(chan uint32, 16)

	tlsCfg := &tls.Config{
		ServerName:         spec.Host,
		MinVersion:         tls.VersionTLS12,
		ClientSessionCache: imapTLSSessionCache,
	}
	options := &imapclient.Options{
		TLSConfig:   tlsCfg,
		Dialer:      imapNetDialer,
		DebugWriter: w.resolveDebugWriter(),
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
		client    *imapclient.Client
		conn      net.Conn
		usedProxy bool
		err       error
	)

	switch strings.ToLower(strings.TrimSpace(spec.TLSMode)) {
	case "starttls":
		conn, usedProxy, err = w.Proxy.DialContext(ctx, addr)
		if err != nil {
			return false, fmt.Errorf("dial starttls %s: %w", addr, err)
		}
		client, err = imapclient.NewStartTLS(conn, options)
		if err != nil {
			_ = conn.Close()
			return false, fmt.Errorf("starttls handshake %s: %w", addr, err)
		}
	case "none":
		conn, usedProxy, err = w.Proxy.DialContext(ctx, addr)
		if err != nil {
			return false, fmt.Errorf("dial tcp %s: %w", addr, err)
		}
		client = imapclient.New(conn, options)
	default:
		var rawConn net.Conn
		rawConn, usedProxy, err = w.Proxy.DialContext(ctx, addr)
		if err != nil {
			return false, fmt.Errorf("dial tls %s: %w", addr, err)
		}
		tlsConn := tls.Client(rawConn, tlsCfg)
		hsCtx, hsCancel := context.WithTimeout(ctx, dialTimeout)
		hsErr := tlsConn.HandshakeContext(hsCtx)
		hsCancel()
		if hsErr != nil {
			_ = rawConn.Close()
			return false, fmt.Errorf("tls handshake %s: %w", addr, hsErr)
		}
		conn = tlsConn
		client = imapclient.New(conn, options)
	}
	defer client.Close()

	abortConn := func() {
		if conn != nil {
			_ = conn.Close()
		}
		_ = client.Close()
	}

	remoteStr := addr
	if conn != nil {
		remoteStr = conn.RemoteAddr().String()
	}
	if usedProxy {
		log.Printf("imap watcher [%s/%s]: dialed via proxy (%s)", spec.AccountID, spec.Host, remoteStr)
	} else {
		log.Printf("imap watcher [%s/%s]: dialed (%s)", spec.AccountID, spec.Host, remoteStr)
	}

	// CRITICAL: Always wait for the server's initial * OK greeting before sending LOGIN.
	// Servers like QQ Mail (XMIMAP4Server) silently discard pipelined bytes received
	// before their greeting is sent, causing Login().Wait() to block forever.
	if err := runWithWatchdog(ctx, stepTimeout, abortConn, func() error {
		return client.WaitGreeting()
	}); err != nil {
		return false, fmt.Errorf("wait greeting: %w", err)
	}

	if err := runWithWatchdog(ctx, stepTimeout, abortConn, func() error {
		return client.Login(spec.Username, spec.Password).Wait()
	}); err != nil {
		return false, fmt.Errorf("login: %w", err)
	}
	log.Printf("imap watcher [%s/%s]: logged in", spec.AccountID, spec.Host)

	// Explicitly request post-auth CAPABILITY because servers like QQ Mail omit IDLE
	// from the pre-auth greeting banner and only advertise it in CAPABILITY responses.
	var caps goimap.CapSet
	if err := runWithWatchdog(ctx, stepTimeout, abortConn, func() error {
		var capErr error
		caps, capErr = client.Capability().Wait()
		return capErr
	}); err != nil {
		log.Printf("imap watcher [%s/%s]: capability query failed (%v), falling back to cached caps", spec.AccountID, spec.Host, err)
		caps = client.Caps()
	}
	hasIdle := caps != nil && caps.Has(goimap.CapIdle)

	var selectData *goimap.SelectData
	if err := runWithWatchdog(ctx, stepTimeout, abortConn, func() error {
		var selErr error
		selectData, selErr = client.Select(mailbox, nil).Wait()
		return selErr
	}); err != nil {
		return false, fmt.Errorf("select %s: %w", mailbox, err)
	}

	wakeupSem := make(chan struct{}, maxConcurrentWakeup)
	fireWakeup := func(uid uint32) {
		select {
		case wakeupSem <- struct{}{}:
		default:
			// Delivery workers for this account are saturated; coalesce burst wakeup.
			return
		}
		payload := relay.WakeupPayload{
			AccountID: spec.AccountID,
			Mailbox:   mailbox,
			UID:       uid,
			Timestamp: time.Now().Unix(),
		}
		go func(p relay.WakeupPayload) {
			defer func() { <-wakeupSem }()
			wakeCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
			defer cancel()
			if err := onWakeup(wakeCtx, p); err != nil {
				log.Printf("imap watcher [%s]: wakeup delivery error: %v", spec.AccountID, err)
			}
		}(payload)
	}

	selCount := selectData.NumMessages
	missedDuringReconnect := state.observe(&selCount, selectData.UIDNext)
	log.Printf(
		"imap watcher [%s/%s]: selected %s (messages=%d, uidnext=%d, idle=%v)",
		spec.AccountID,
		spec.Host,
		mailbox,
		selectData.NumMessages,
		selectData.UIDNext,
		hasIdle,
	)
	if missedDuringReconnect {
		log.Printf("imap watcher [%s/%s]: detected new mail on reconnect select; firing wakeup", spec.AccountID, spec.Host)
		fireWakeup(uint32(state.lastUIDNext))
	}

	if hasIdle {
		fallback, err := w.runIdleLoop(
			ctx,
			client,
			abortConn,
			mailbox,
			refreshInterval,
			updates,
			state,
			fireWakeup,
		)
		if !fallback {
			return true, err
		}
		log.Printf("imap watcher [%s/%s]: IDLE unavailable (%v), falling back to %s NOOP+STATUS polling", spec.AccountID, spec.Host, err, pollInterval)
	} else {
		log.Printf("imap watcher [%s/%s]: server does not advertise IDLE; using %s NOOP+STATUS polling", spec.AccountID, spec.Host, pollInterval)
	}

	err = w.runPollLoop(
		ctx,
		client,
		abortConn,
		mailbox,
		pollInterval,
		updates,
		state,
		fireWakeup,
	)
	return true, err
}

func (w IDLEWatcher) runIdleLoop(
	ctx context.Context,
	client *imapclient.Client,
	abortConn func(),
	mailbox string,
	refreshInterval time.Duration,
	updates <-chan uint32,
	state *mailboxState,
	fireWakeup func(uid uint32),
) (fallbackToPoll bool, err error) {
	idleEnteredOnce := false
	for {
		if ctx.Err() != nil {
			return false, nil
		}

		var idleCmd *imapclient.IdleCommand
		if err := runWithWatchdog(ctx, stepTimeout, abortConn, func() error {
			var idleErr error
			idleCmd, idleErr = client.Idle()
			return idleErr
		}); err != nil {
			if !idleEnteredOnce {
				return true, fmt.Errorf("start idle: %w", err)
			}
			return false, fmt.Errorf("start idle: %w", err)
		}
		idleEnteredOnce = true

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
				return false, nil

			case err := <-idleDone:
				refreshTimer.Stop()
				if err != nil {
					return false, fmt.Errorf("idle ended: %w", err)
				}
				break idleLoop

			case <-refreshTimer.C:
				refreshNeeded = true
				if err := runWithWatchdog(ctx, stepTimeout, abortConn, func() error {
					if closeErr := idleCmd.Close(); closeErr != nil {
						return closeErr
					}
					return <-idleDone
				}); err != nil {
					return false, fmt.Errorf("idle refresh close: %w", err)
				}
				break idleLoop

			case count := <-updates:
				c := count
				if state.observe(&c, 0) {
					fireWakeup(uint32(state.lastUIDNext))
				}
			}
		}

		if refreshNeeded {
			var statusData *goimap.StatusData
			if err := runWithWatchdog(ctx, pollCmdTimeout, abortConn, func() error {
				if err := client.Noop().Wait(); err != nil {
					return fmt.Errorf("noop after idle refresh: %w", err)
				}
				var stErr error
				statusData, stErr = client.Status(mailbox, &goimap.StatusOptions{
					NumMessages: true,
					UIDNext:     true,
				}).Wait()
				if stErr != nil {
					return fmt.Errorf("status %s after idle refresh: %w", mailbox, stErr)
				}
				return nil
			}); err != nil {
				return false, err
			}
			if statusData != nil && state.observe(statusData.NumMessages, statusData.UIDNext) {
				fireWakeup(uint32(state.lastUIDNext))
			}
		}
	}
}

func (w IDLEWatcher) runPollLoop(
	ctx context.Context,
	client *imapclient.Client,
	abortConn func(),
	mailbox string,
	pollInterval time.Duration,
	updates <-chan uint32,
	state *mailboxState,
	fireWakeup func(uid uint32),
) error {
	ticker := time.NewTicker(pollInterval)
	defer ticker.Stop()

	for {
		select {
		case <-ctx.Done():
			return nil

		case count := <-updates:
			c := count
			if state.observe(&c, 0) {
				fireWakeup(uint32(state.lastUIDNext))
			}

		case <-ticker.C:
			var statusData *goimap.StatusData
			if err := runWithWatchdog(ctx, pollCmdTimeout, abortConn, func() error {
				if err := client.Noop().Wait(); err != nil {
					return fmt.Errorf("poll noop: %w", err)
				}
				var stErr error
				statusData, stErr = client.Status(mailbox, &goimap.StatusOptions{
					NumMessages: true,
					UIDNext:     true,
				}).Wait()
				if stErr != nil {
					return fmt.Errorf("poll status %s: %w", mailbox, stErr)
				}
				return nil
			}); err != nil {
				return err
			}

			if statusData != nil && state.observe(statusData.NumMessages, statusData.UIDNext) {
				fireWakeup(uint32(state.lastUIDNext))
			}
		}
	}
}

type watcherEntry struct {
	spec   AccountSpec
	cancel context.CancelFunc
}

// Manager coordinates per-user IMAP watcher goroutines.
type Manager struct {
	watcher AccountWatcher

	mu       sync.RWMutex
	watchers map[string]map[string]watcherEntry // userID -> accountID -> entry
}

// NewManager creates a Manager backed by watcher (defaults to IDLEWatcher).
func NewManager(watcher AccountWatcher) *Manager {
	if watcher == nil {
		watcher = IDLEWatcher{}
	}
	return &Manager{
		watcher:  watcher,
		watchers: make(map[string]map[string]watcherEntry),
	}
}

// SyncUser reconciles active watchers for userID with accounts.
// Unchanged AccountSpec entries keep their existing live IMAP session; only removed
// or modified accounts are restarted.
func (m *Manager) SyncUser(parentCtx context.Context, userID string, accounts []AccountSpec, onWakeup WakeupHandler) {
	desired := make(map[string]AccountSpec, len(accounts))
	for _, spec := range accounts {
		if strings.TrimSpace(spec.AccountID) == "" || strings.TrimSpace(spec.Host) == "" {
			continue
		}
		desired[spec.AccountID] = spec
	}

	var toCancel []context.CancelFunc

	m.mu.Lock()
	existing := m.watchers[userID]
	if len(desired) == 0 {
		for _, entry := range existing {
			toCancel = append(toCancel, entry.cancel)
		}
		delete(m.watchers, userID)
		m.mu.Unlock()
		for _, cancel := range toCancel {
			cancel()
		}
		return
	}

	userMap := make(map[string]watcherEntry, len(desired))
	for accID, entry := range existing {
		newSpec, stillWanted := desired[accID]
		if stillWanted && newSpec == entry.spec {
			userMap[accID] = entry
		} else {
			toCancel = append(toCancel, entry.cancel)
		}
	}

	for accID, spec := range desired {
		if _, kept := userMap[accID]; kept {
			continue
		}
		ctx, cancel := context.WithCancel(parentCtx)
		userMap[accID] = watcherEntry{spec: spec, cancel: cancel}
		specCopy := spec
		go func() {
			_ = m.watcher.Watch(ctx, specCopy, onWakeup)
		}()
	}

	m.watchers[userID] = userMap
	m.mu.Unlock()

	for _, cancel := range toCancel {
		cancel()
	}
}

// StopUser cancels all watchers for userID.
func (m *Manager) StopUser(userID string) {
	var toCancel []context.CancelFunc
	m.mu.Lock()
	if existing, ok := m.watchers[userID]; ok {
		toCancel = make([]context.CancelFunc, 0, len(existing))
		for _, entry := range existing {
			toCancel = append(toCancel, entry.cancel)
		}
		delete(m.watchers, userID)
	}
	m.mu.Unlock()

	for _, cancel := range toCancel {
		cancel()
	}
}

// ActiveCount returns the number of active watchers for userID.
func (m *Manager) ActiveCount(userID string) int {
	m.mu.RLock()
	n := len(m.watchers[userID])
	m.mu.RUnlock()
	return n
}

// StopAll cancels every active watcher across all users.
func (m *Manager) StopAll() {
	var toCancel []context.CancelFunc
	m.mu.Lock()
	for uid, userMap := range m.watchers {
		for _, entry := range userMap {
			toCancel = append(toCancel, entry.cancel)
		}
		delete(m.watchers, uid)
	}
	m.mu.Unlock()

	for _, cancel := range toCancel {
		cancel()
	}
}
