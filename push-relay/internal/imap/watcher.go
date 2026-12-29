// SPDX-License-Identifier: AGPL-3.0-only
// Package imap maintains persistent go-imap/v2 sessions (IDLE when supported, or
// 15-second NOOP+STATUS polling fallback on servers that do not advertise IDLE)
// and emits content-free wake-up events whenever new mail arrives in a watched mailbox.
package imap

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"io"
	"log"
	"math"
	"math/rand/v2"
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
	defaultIdleRefresh      = 10 * time.Minute // Well below RFC 2177 Section 2's 29-minute IDLE refresh limit
	defaultShortIdleRefresh = 30 * time.Second // Keeps QQ Mail IDLE alive & guarantees <=30s catch-up
	// DefaultShortIdleRefresh is the default IDLE refresh ceiling for short-refresh hosts such as QQ Mail.
	DefaultShortIdleRefresh = defaultShortIdleRefresh
	defaultPollInterval     = 15 * time.Second // Fallback poll interval when server lacks IDLE
	dialTimeout             = 15 * time.Second
	stepTimeout             = 20 * time.Second
	initialBackoff          = 2 * time.Second
	maxBackoff              = 60 * time.Second
	maxConcurrentWakeup     = 4
)

var defaultShortIdleHosts = []string{"qq.com", "foxmail.com"}

var (
	imapNetDialer = &net.Dialer{
		Timeout:   dialTimeout,
		KeepAlive: 30 * time.Second,
	}
	imapTLSSessionCache = tls.NewLRUClientSessionCache(128)
	pollCmdTimeout      = 15 * time.Second
	setupStepTimeout    = stepTimeout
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
	Host      string
	Port      int
	TLSMode   string // "tls" (default) or "starttls"; plaintext "none" is disallowed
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
	IdleRefresh      time.Duration
	ShortIdleRefresh time.Duration
	ShortIdleHosts   []string
	PollInterval     time.Duration
	InitialBackoff   time.Duration
	MaxBackoff       time.Duration
	DebugWriter      io.Writer
	Proxy            ProxyConfig
	RandFloat64      func() float64 // optional [0.0, 1.0) random source for tests; defaults to math/rand/v2.Float64

	// tlsRootCAs optionally overrides tls.Config.RootCAs in unit tests.
	tlsRootCAs *x509.CertPool

	// sessionFunc optionally overrides runSession in unit tests.
	sessionFunc func(
		ctx context.Context,
		spec AccountSpec,
		mailbox string,
		port int,
		refreshInterval time.Duration,
		pollInterval time.Duration,
		state *mailboxState,
		onWakeup WakeupHandler,
	) (bool, error)
}

func unitRand(fn func() float64) float64 {
	var r float64
	if fn != nil {
		r = fn()
	} else {
		r = rand.Float64()
	}
	if r < 0 || math.IsNaN(r) {
		return 0
	}
	if r >= 1 {
		return math.Nextafter(1, 0)
	}
	return r
}

// jitterBackoff applies equal jitter in [base/2, base], capped at maxCap.
func jitterBackoff(base, maxCap time.Duration, randFn func() float64) time.Duration {
	if base <= 0 {
		return 0
	}
	if maxCap > 0 && base > maxCap {
		base = maxCap
	}
	half := base / 2
	span := base - half
	delay := half + time.Duration(unitRand(randFn)*float64(span))
	if maxCap > 0 && delay > maxCap {
		delay = maxCap
	}
	if delay <= 0 {
		delay = time.Nanosecond
	}
	return delay
}

// jitterIdleRefresh applies downward bounded jitter in [0.75*interval, interval]
// so IDLE refresh stays strictly at or below interval (preserving QQ Mail's 30s bound).
func jitterIdleRefresh(interval time.Duration, randFn func() float64) time.Duration {
	if interval <= 0 {
		return 0
	}
	minInterval := interval - interval/4
	span := interval - minInterval
	delay := min(minInterval+time.Duration(unitRand(randFn)*float64(span)), interval)
	if delay <= 0 {
		delay = interval
	}
	return delay
}

// jitterPollInterval applies symmetric bounded jitter in [0.80*interval, 1.20*interval].
func jitterPollInterval(interval time.Duration, randFn func() float64) time.Duration {
	if interval <= 0 {
		return 0
	}
	delta := interval / 5
	minInterval := interval - delta
	maxInterval := interval + delta
	delay := minInterval + time.Duration(unitRand(randFn)*float64(maxInterval-minInterval))
	if delay <= 0 {
		delay = time.Nanosecond
	}
	return delay
}

// validateTLSMode normalizes and validates spec.TLSMode, rejecting plaintext "none".
func validateTLSMode(mode string) (string, error) {
	switch strings.ToLower(strings.TrimSpace(mode)) {
	case "", "tls":
		return "tls", nil
	case "starttls":
		return "starttls", nil
	default:
		return "", fmt.Errorf("plaintext or unsupported IMAP TLS mode %q is disallowed; use \"tls\" or \"starttls\"", mode)
	}
}

// isShortIdleHost reports whether host matches the built-in short-refresh host list
// (qq.com, foxmail.com) or any operator-configured ShortIdleHosts pattern.
func (w IDLEWatcher) isShortIdleHost(host string) bool {
	normalized := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(host)), ".")
	if normalized == "" {
		return false
	}
	for _, pat := range defaultShortIdleHosts {
		if hostMatchesPattern(normalized, pat) {
			return true
		}
	}
	for _, raw := range w.ShortIdleHosts {
		for _, pat := range splitHostPatterns(raw) {
			if hostMatchesPattern(normalized, pat) {
				return true
			}
		}
	}
	return false
}

// resolveIdleRefresh selects the IDLE refresh ceiling for host.
// When a caller sets an explicit positive IdleRefresh without ShortIdleRefresh or
// ShortIdleHosts overrides, that explicit IdleRefresh is preserved for all hosts.
// Otherwise, hosts matching defaultShortIdleHosts or ShortIdleHosts use the short
// refresh interval (default 30s) and standard RFC 2177 hosts use the standard
// refresh interval (default 10m).
func (w IDLEWatcher) resolveIdleRefresh(host string) time.Duration {
	if w.IdleRefresh > 0 && w.ShortIdleRefresh <= 0 && len(w.ShortIdleHosts) == 0 {
		return w.IdleRefresh
	}
	standard := w.IdleRefresh
	if standard <= 0 {
		standard = defaultIdleRefresh
	}
	if w.isShortIdleHost(host) {
		if w.ShortIdleRefresh > 0 {
			return w.ShortIdleRefresh
		}
		return min(defaultShortIdleRefresh, standard)
	}
	return standard
}

// Watch connects to the IMAP server, waits for the greeting, logs in, checks post-auth
// capabilities, enters IDLE (or 15s NOOP+STATUS polling if IDLE is unsupported), and
// reconnects with exponential backoff until ctx is canceled.
func (w IDLEWatcher) Watch(ctx context.Context, spec AccountSpec, onWakeup WakeupHandler) error {
	tlsMode, err := validateTLSMode(spec.TLSMode)
	if err != nil {
		log.Printf("imap watcher [%s/%s]: %v", netutil.RedactAccountID(spec.AccountID), spec.Host, err)
		return err
	}
	spec.TLSMode = tlsMode

	mailbox := strings.TrimSpace(spec.Mailbox)
	if mailbox == "" {
		mailbox = "INBOX"
	}
	port := spec.Port
	if port <= 0 {
		if tlsMode == "starttls" {
			port = 143
		} else {
			port = 993
		}
	}
	refreshInterval := w.resolveIdleRefresh(spec.Host)
	pollInterval := w.PollInterval
	if pollInterval <= 0 {
		pollInterval = defaultPollInterval
	}

	initBackoff := w.InitialBackoff
	if initBackoff <= 0 {
		initBackoff = initialBackoff
	}
	maxB := w.MaxBackoff
	if maxB <= 0 {
		maxB = maxBackoff
	}
	if initBackoff > maxB {
		initBackoff = maxB
	}
	runSess := w.runSession
	if w.sessionFunc != nil {
		runSess = w.sessionFunc
	}

	accLogID := netutil.RedactAccountID(spec.AccountID)
	backoff := initBackoff
	state := &mailboxState{}
	for {
		if ctx.Err() != nil {
			return nil
		}

		connected, err := runSess(ctx, spec, mailbox, port, refreshInterval, pollInterval, state, onWakeup)
		if ctx.Err() != nil {
			return nil
		}
		if connected {
			backoff = initBackoff
		}
		delay := jitterBackoff(backoff, maxB, w.RandFloat64)
		if err != nil {
			log.Printf("imap watcher [%s/%s]: %v (reconnecting in %s)", accLogID, spec.Host, err, delay)
		}

		timer := time.NewTimer(delay)
		select {
		case <-ctx.Done():
			timer.Stop()
			return nil
		case <-timer.C:
		}
		if backoff > maxB/2 {
			backoff = maxB
		} else {
			backoff *= 2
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

// redactingDebugWriter scrubs IMAP LOGIN and AUTHENTICATE credentials before
// writing wire debug output to the underlying writer.
type redactingDebugWriter struct {
	mu            sync.Mutex
	dst           io.Writer
	buf           bytes.Buffer
	redactSASLCon bool
}

func newRedactingDebugWriter(dst io.Writer) io.Writer {
	if dst == nil {
		return nil
	}
	return &redactingDebugWriter{dst: dst}
}

func (r *redactingDebugWriter) Write(p []byte) (int, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	total := len(p)
	r.buf.Write(p)
	for {
		data := r.buf.Bytes()
		idx := bytes.IndexByte(data, '\n')
		if idx < 0 {
			break
		}
		line := string(data[:idx+1])
		r.buf.Next(idx + 1)
		scrubbed := r.scrubLine(line)
		if _, err := io.WriteString(r.dst, scrubbed); err != nil {
			return 0, err
		}
	}
	return total, nil
}

func (r *redactingDebugWriter) scrubLine(line string) string {
	ending := "\n"
	trimmed := strings.TrimSuffix(line, "\n")
	if before, ok := strings.CutSuffix(trimmed, "\r"); ok {
		trimmed = before
		ending = "\r\n"
	}

	prefix := ""
	rest := trimmed
	if strings.HasPrefix(rest, "C: ") || strings.HasPrefix(rest, "S: ") {
		prefix = rest[:3]
		rest = rest[3:]
	}

	fields := strings.Fields(rest)
	if len(fields) >= 2 {
		cmd := strings.ToUpper(fields[1])
		if cmd == "LOGIN" || cmd == "AUTHENTICATE" {
			if cmd == "AUTHENTICATE" {
				r.redactSASLCon = true
			}
			return prefix + fields[0] + " " + fields[1] + " [REDACTED]" + ending
		}
	}

	if r.redactSASLCon {
		if strings.HasPrefix(rest, "+") {
			// Server continuation request; keep waiting to redact the client response.
			return line
		}
		if len(fields) >= 2 && (strings.EqualFold(fields[1], "OK") || strings.EqualFold(fields[1], "NO") || strings.EqualFold(fields[1], "BAD")) {
			r.redactSASLCon = false
			return line
		}
		r.redactSASLCon = false
		return prefix + "[REDACTED]" + ending
	}

	return line
}

func (w IDLEWatcher) resolveDebugWriter() io.Writer {
	if w.DebugWriter != nil {
		return newRedactingDebugWriter(w.DebugWriter)
	}
	if strings.TrimSpace(os.Getenv("IMAP_DEBUG")) == "1" {
		return newRedactingDebugWriter(os.Stderr)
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
	tlsMode, err := validateTLSMode(spec.TLSMode)
	if err != nil {
		return false, err
	}
	accLogID := netutil.RedactAccountID(spec.AccountID)
	addr := net.JoinHostPort(spec.Host, strconv.Itoa(port))
	updates := make(chan uint32, 16)

	tlsCfg := &tls.Config{
		ServerName:         spec.Host,
		MinVersion:         tls.VersionTLS12,
		ClientSessionCache: imapTLSSessionCache,
		RootCAs:            w.tlsRootCAs,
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
	)

	switch tlsMode {
	case "starttls":
		conn, usedProxy, err = w.Proxy.DialContext(ctx, addr)
		if err != nil {
			return false, fmt.Errorf("dial starttls %s: %w", addr, err)
		}
		hsCtx, hsCancel := context.WithTimeout(ctx, dialTimeout)
		stopCancel := context.AfterFunc(hsCtx, func() {
			_ = conn.SetDeadline(time.Now())
			_ = conn.Close()
		})
		client, err = imapclient.NewStartTLS(conn, options)
		stopped := stopCancel()
		hsErr := hsCtx.Err()
		hsCancel()
		if !stopped {
			if client != nil {
				_ = client.Close()
			}
			_ = conn.Close()
			if hsErr != nil {
				return false, fmt.Errorf("starttls handshake %s: %w", addr, hsErr)
			}
			if err != nil {
				return false, fmt.Errorf("starttls handshake %s: %w", addr, err)
			}
			return false, fmt.Errorf("starttls handshake %s: %w", addr, context.Canceled)
		}
		if err != nil {
			_ = conn.Close()
			return false, fmt.Errorf("starttls handshake %s: %w", addr, err)
		}
		_ = conn.SetDeadline(time.Time{})
	case "tls":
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
	default:
		return false, fmt.Errorf("unsupported IMAP TLS mode %q", tlsMode)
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
		log.Printf("imap watcher [%s/%s]: dialed via proxy (%s)", accLogID, spec.Host, remoteStr)
	} else {
		log.Printf("imap watcher [%s/%s]: dialed (%s)", accLogID, spec.Host, remoteStr)
	}

	// CRITICAL: Always wait for the server's initial * OK greeting before sending LOGIN.
	// Servers like QQ Mail (XMIMAP4Server) silently discard pipelined bytes received
	// before their greeting is sent, causing Login().Wait() to block forever.
	if err := runWithWatchdog(ctx, stepTimeout, abortConn, func() error {
		return client.WaitGreeting()
	}); err != nil {
		return false, fmt.Errorf("wait greeting: %w", err)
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
				log.Printf("imap watcher [%s]: wakeup delivery error: %v", accLogID, netutil.SanitizeError(err))
			}
		}(payload)
	}

	connected, hasIdle, err := setupPostGreetingSession(
		ctx,
		client,
		abortConn,
		accLogID,
		spec,
		mailbox,
		state,
		fireWakeup,
	)
	if err != nil {
		return connected, err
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
		log.Printf("imap watcher [%s/%s]: IDLE unavailable (%v), falling back to %s NOOP+STATUS polling", accLogID, spec.Host, err, pollInterval)
	} else {
		log.Printf("imap watcher [%s/%s]: server does not advertise IDLE; using %s NOOP+STATUS polling", accLogID, spec.Host, pollInterval)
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

func setupPostGreetingSession(
	ctx context.Context,
	client *imapclient.Client,
	abortConn func(),
	accLogID string,
	spec AccountSpec,
	mailbox string,
	state *mailboxState,
	fireWakeup func(uid uint32),
) (connected bool, hasIdle bool, err error) {
	if err := runWithWatchdog(ctx, setupStepTimeout, abortConn, func() error {
		return client.Login(spec.Username, spec.Password).Wait()
	}); err != nil {
		return false, false, fmt.Errorf("login: %w", err)
	}
	log.Printf("imap watcher [%s/%s]: logged in", accLogID, spec.Host)

	// Use read-only EXAMINE (SelectOptions{ReadOnly: true}) for least privilege so the
	// watcher never mutates mailbox state or \Seen flags. Running EXAMINE immediately
	// after LOGIN lets reconnect missed-mail detection fire without waiting on CAPABILITY.
	var selectData *goimap.SelectData
	if err := runWithWatchdog(ctx, setupStepTimeout, abortConn, func() error {
		var selErr error
		selectData, selErr = client.Select(mailbox, &goimap.SelectOptions{ReadOnly: true}).Wait()
		return selErr
	}); err != nil {
		return false, false, fmt.Errorf("examine %s: %w", mailbox, err)
	}

	selCount := selectData.NumMessages
	missedDuringReconnect := state.observe(&selCount, selectData.UIDNext)
	if missedDuringReconnect {
		log.Printf("imap watcher [%s/%s]: detected new mail on reconnect examine; firing wakeup", accLogID, spec.Host)
		if fireWakeup != nil {
			fireWakeup(uint32(state.lastUIDNext))
		}
	}

	// Reuse post-auth capabilities cached from LOGIN [CAPABILITY ...] responses, or
	// await go-imap/v2's background CAPABILITY refresh when LOGIN omits them.
	// Reading Caps() after EXAMINE avoids racing with Login().Wait() returning before
	// imapclient invalidates pre-auth capabilities.
	var caps goimap.CapSet
	if err := runWithWatchdog(ctx, setupStepTimeout, abortConn, func() error {
		caps = client.Caps()
		return nil
	}); err != nil {
		return true, false, fmt.Errorf("capabilities: %w", err)
	}
	hasIdle = caps != nil && caps.Has(goimap.CapIdle)

	log.Printf(
		"imap watcher [%s/%s]: examined %s (messages=%d, uidnext=%d, idle=%v)",
		accLogID,
		spec.Host,
		mailbox,
		selectData.NumMessages,
		selectData.UIDNext,
		hasIdle,
	)
	return true, hasIdle, nil
}

func handleUnilateralUpdate(count uint32, state *mailboxState, fireWakeup func(uid uint32)) {
	c := count
	if state.observe(&c, 0) && fireWakeup != nil {
		fireWakeup(uint32(state.lastUIDNext))
	}
}

func pollMailboxStatus(
	ctx context.Context,
	client *imapclient.Client,
	abortConn func(),
	mailbox string,
	state *mailboxState,
	fireWakeup func(uid uint32),
	noopErrLabel string,
	statusErrLabel string,
) error {
	var statusData *goimap.StatusData
	if err := runWithWatchdog(ctx, pollCmdTimeout, abortConn, func() error {
		noopCmd := client.Noop()
		statusCmd := client.Status(mailbox, &goimap.StatusOptions{
			NumMessages: true,
			UIDNext:     true,
		})
		if err := noopCmd.Wait(); err != nil {
			return fmt.Errorf("%s: %w", noopErrLabel, err)
		}
		var stErr error
		statusData, stErr = statusCmd.Wait()
		if stErr != nil {
			return fmt.Errorf("%s: %w", statusErrLabel, stErr)
		}
		return nil
	}); err != nil {
		return err
	}

	if statusData != nil && state.observe(statusData.NumMessages, statusData.UIDNext) && fireWakeup != nil {
		fireWakeup(uint32(state.lastUIDNext))
	}
	return nil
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
	statusErrLabel := fmt.Sprintf("status %s after idle refresh", mailbox)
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

		refreshTimer := time.NewTimer(jitterIdleRefresh(refreshInterval, w.RandFloat64))
		refreshNeeded := false

	idleLoop:
		for {
			select {
			case <-ctx.Done():
				refreshTimer.Stop()
				_ = runWithWatchdog(context.Background(), 2*time.Second, abortConn, func() error {
					_ = idleCmd.Close()
					<-idleDone
					return nil
				})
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
				handleUnilateralUpdate(count, state, fireWakeup)
			}
		}

		if refreshNeeded {
			if err := pollMailboxStatus(
				ctx,
				client,
				abortConn,
				mailbox,
				state,
				fireWakeup,
				"noop after idle refresh",
				statusErrLabel,
			); err != nil {
				return false, err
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
	timer := time.NewTimer(jitterPollInterval(pollInterval, w.RandFloat64))
	defer timer.Stop()
	statusErrLabel := fmt.Sprintf("poll status %s", mailbox)

	for {
		select {
		case <-ctx.Done():
			return nil

		case count := <-updates:
			handleUnilateralUpdate(count, state, fireWakeup)

		case <-timer.C:
			if err := pollMailboxStatus(
				ctx,
				client,
				abortConn,
				mailbox,
				state,
				fireWakeup,
				"poll noop",
				statusErrLabel,
			); err != nil {
				return err
			}
			timer.Reset(jitterPollInterval(pollInterval, w.RandFloat64))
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
// or modified accounts are restarted immediately.
func (m *Manager) SyncUser(parentCtx context.Context, userID string, accounts []AccountSpec, onWakeup WakeupHandler) {
	m.syncUser(parentCtx, userID, accounts, onWakeup, nil)
}

// SyncUserStaggered reconciles active watchers for userID with accounts, delaying
// the initial Watch invocation for each newly started watcher by the duration
// returned by delayFn while respecting context cancellation.
func (m *Manager) SyncUserStaggered(
	parentCtx context.Context,
	userID string,
	accounts []AccountSpec,
	onWakeup WakeupHandler,
	delayFn func() time.Duration,
) {
	m.syncUser(parentCtx, userID, accounts, onWakeup, delayFn)
}

func watchersMatchDesired(existing map[string]watcherEntry, desired map[string]AccountSpec) bool {
	if len(existing) != len(desired) {
		return false
	}
	for accID, spec := range desired {
		entry, ok := existing[accID]
		if !ok || entry.spec != spec {
			return false
		}
	}
	return true
}

func (m *Manager) syncUser(
	parentCtx context.Context,
	userID string,
	accounts []AccountSpec,
	onWakeup WakeupHandler,
	delayFn func() time.Duration,
) {
	var desired map[string]AccountSpec
	if len(accounts) > 0 {
		desired = make(map[string]AccountSpec, len(accounts))
		for _, spec := range accounts {
			if strings.TrimSpace(spec.AccountID) == "" || strings.TrimSpace(spec.Host) == "" {
				continue
			}
			desired[spec.AccountID] = spec
		}
	}

	m.mu.RLock()
	unchanged := watchersMatchDesired(m.watchers[userID], desired)
	m.mu.RUnlock()
	if unchanged {
		return
	}

	var toCancel []context.CancelFunc

	m.mu.Lock()
	existing := m.watchers[userID]
	if watchersMatchDesired(existing, desired) {
		m.mu.Unlock()
		return
	}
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
		var startDelay time.Duration
		if delayFn != nil {
			startDelay = delayFn()
		}
		ctx, cancel := context.WithCancel(parentCtx)
		userMap[accID] = watcherEntry{spec: spec, cancel: cancel}
		specCopy := spec
		go func() {
			if startDelay > 0 {
				timer := time.NewTimer(startDelay)
				select {
				case <-ctx.Done():
					timer.Stop()
					return
				case <-timer.C:
				}
			}
			if ctx.Err() != nil {
				return
			}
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
