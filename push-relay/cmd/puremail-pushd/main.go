// SPDX-License-Identifier: AGPL-3.0-only
// Command puremail-pushd runs a lightweight, multi-user, self-hosted push relay
// server for PureMail Android clients.
package main

import (
	"bytes"
	"context"
	"crypto/subtle"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"maps"
	"math"
	"math/rand/v2"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"os/signal"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/xihale/puremail-push-relay/internal/imap"
	"github.com/xihale/puremail-push-relay/internal/netutil"
	"github.com/xihale/puremail-push-relay/internal/relay"
	"github.com/xihale/puremail-push-relay/internal/store"
)

type ctxKeyUser struct{}

type registerRequest struct {
	Endpoint  string `json:"endpoint"`
	Mode      string `json:"mode"`
	WakeupKey string `json:"wakeup_key,omitempty"`
}

type unregisterRequest struct {
	Endpoint string `json:"endpoint"`
}

type syncAccountsRequest struct {
	Accounts []store.AccountRecord `json:"accounts"`
}

const (
	maxDevicesPerUser             = 20
	deviceInactiveTTL             = 30 * 24 * time.Hour
	deviceSuccessRefreshInterval  = 24 * time.Hour
	maxDeviceConsecutiveFailures  = 20
	deviceFailurePruneAge         = 7 * 24 * time.Hour
	maxAccountsPerUser            = 20
	defaultWakeupDebounce         = 2 * time.Second
	defaultBootStaggerWindow      = 10 * time.Second
	defaultPersistCoalesceDelay   = 250 * time.Millisecond
	defaultPersistCoalesceMaxWait = 1 * time.Second
	maxWakeupFanout               = 8
	maxAccountIDLen               = 128
	maxAccountEmailLen            = 320
	maxAccountHostLen             = 255
	maxAccountUserLen             = 320
	maxRateLimitEntries           = 4096
	rateLimitStaleTTL             = 5 * time.Minute
	rateLimitStalePruneCap        = 4
	defaultIPRatePerSec           = 10.0
	defaultIPBurst                = 60.0
	defaultUserRatePerSec         = 10.0
	defaultUserBurst              = 40.0
)

type tokenBucket struct {
	key      string
	tokens   float64
	lastSeen time.Time
	prev     *tokenBucket
	next     *tokenBucket
}

// keyRateLimiter enforces a memory-bounded per-key token bucket rate limit.
type keyRateLimiter struct {
	mu      sync.Mutex
	rate    float64
	burst   float64
	buckets map[string]*tokenBucket
	head    *tokenBucket // most-recently-used
	tail    *tokenBucket // least-recently-used
}

func newKeyRateLimiter(ratePerSec, burst float64) *keyRateLimiter {
	return &keyRateLimiter{
		rate:    ratePerSec,
		burst:   burst,
		buckets: make(map[string]*tokenBucket),
	}
}

func (l *keyRateLimiter) pushFront(b *tokenBucket) {
	b.prev = nil
	b.next = l.head
	if l.head != nil {
		l.head.prev = b
	} else {
		l.tail = b
	}
	l.head = b
}

func (l *keyRateLimiter) moveToFront(b *tokenBucket) {
	if b == l.head {
		return
	}
	if b.prev != nil {
		b.prev.next = b.next
	}
	if b.next != nil {
		b.next.prev = b.prev
	} else {
		l.tail = b.prev
	}
	b.prev = nil
	b.next = l.head
	if l.head != nil {
		l.head.prev = b
	} else {
		l.tail = b
	}
	l.head = b
}

func (l *keyRateLimiter) removeTail() {
	b := l.tail
	if b == nil {
		return
	}
	if b.prev != nil {
		b.prev.next = nil
		l.tail = b.prev
	} else {
		l.head = nil
		l.tail = nil
	}
	b.prev = nil
	b.next = nil
	delete(l.buckets, b.key)
}

func (l *keyRateLimiter) Allow(key string) bool {
	if l == nil || l.rate <= 0 || l.burst <= 0 {
		return true
	}
	now := time.Now()
	l.mu.Lock()
	defer l.mu.Unlock()

	if b, ok := l.buckets[key]; ok {
		elapsed := now.Sub(b.lastSeen).Seconds()
		if elapsed > 0 {
			b.tokens += elapsed * l.rate
			if b.tokens > l.burst {
				b.tokens = l.burst
			}
		}
		if now.After(b.lastSeen) {
			b.lastSeen = now
		}
		l.moveToFront(b)
		if b.tokens < 1.0 {
			return false
		}
		b.tokens -= 1.0
		return true
	}

	for len(l.buckets) >= maxRateLimitEntries && l.tail != nil {
		l.removeTail()
	}
	for range rateLimitStalePruneCap {
		if l.tail == nil || now.Sub(l.tail.lastSeen) <= rateLimitStaleTTL {
			break
		}
		l.removeTail()
	}

	b := &tokenBucket{
		key:      key,
		tokens:   l.burst,
		lastSeen: now,
	}
	l.buckets[key] = b
	l.pushFront(b)
	if b.tokens < 1.0 {
		return false
	}
	b.tokens -= 1.0
	return true
}

func clientIPFromRequest(r *http.Request) string {
	host, _, err := net.SplitHostPort(strings.TrimSpace(r.RemoteAddr))
	if err == nil && host != "" {
		return host
	}
	if r.RemoteAddr != "" {
		return strings.TrimSpace(r.RemoteAddr)
	}
	return "unknown"
}

var responseBufPool = sync.Pool{
	New: func() any {
		return bytes.NewBuffer(make([]byte, 0, 256))
	},
}

type authEntry struct {
	tokenBytes []byte
	userID     string
}

type persistWaiter struct {
	targetSeq uint64
	done      chan error
}

type relayServer struct {
	authEntries            []authEntry // precomputed token byte slices for zero-alloc constant-time auth
	allowUnauth            bool
	store                  *store.EncryptedStore
	saveState              func(store.PersistentState) error // optional test hook; defaults to store.Save
	watchers               *imap.Manager
	provider               relay.PushProvider
	rootCtx                context.Context
	wakeupDebounce         time.Duration
	bootStaggerWindow      time.Duration
	persistCoalesceDelay   time.Duration
	persistCoalesceMaxWait time.Duration
	randFloat64            func() float64 // optional [0.0, 1.0) source for deterministic tests
	ipLimiter              *keyRateLimiter
	userLimiter            *keyRateLimiter
	wakeupDebounceTracker  *wakeupDebounceTracker

	mu       sync.RWMutex
	users    map[string]store.UserState
	stateSeq uint64

	persistMu        sync.Mutex
	lastPersistedSeq uint64

	persistStateMu   sync.Mutex
	persistIdleCond  *sync.Cond
	persistWakeCh    chan struct{}
	dirtySeq         uint64
	persistedSeq     uint64
	persisterRunning bool
	persistDraining  int
	asyncDirtySince  time.Time
	asyncLastDirtyAt time.Time
	persistWaiters   []persistWaiter
}

func isEnvFlagTrue(v string) bool {
	v = strings.TrimSpace(v)
	return v == "1" || strings.EqualFold(v, "true")
}

func validateStartupAuth(tokens map[string]string, allowUnauth bool) error {
	if len(tokens) == 0 && !allowUnauth {
		return errors.New("AUTH_TOKENS or AUTH_TOKEN must be set (set ALLOW_UNAUTHENTICATED=1 to explicitly allow unauthenticated mode)")
	}
	for tok := range tokens {
		lower := strings.ToLower(strings.TrimSpace(tok))
		for _, bad := range []string{"replace-with", "changeme", "placeholder", "your-token", "example-token"} {
			if strings.Contains(lower, bad) {
				return errors.New("AUTH_TOKENS / AUTH_TOKEN contains a placeholder or example token; generate a random token with: openssl rand -hex 32")
			}
		}
	}
	return nil
}

func isLoopbackListenAddr(listenAddr string) (bool, error) {
	host, _, err := net.SplitHostPort(strings.TrimSpace(listenAddr))
	if err != nil {
		return false, fmt.Errorf("invalid LISTEN_ADDR %q: %w", listenAddr, err)
	}
	if host == "" {
		return false, nil
	}
	lower := strings.ToLower(strings.TrimSuffix(host, "."))
	if lower == "localhost" {
		return true, nil
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		return ip.Unmap().IsLoopback(), nil
	}
	return false, nil
}

func validateListenConfig(listenAddr, tlsCertFile, tlsKeyFile string, insecurePlaintext bool) (useTLS bool, err error) {
	listenAddr = strings.TrimSpace(listenAddr)
	tlsCertFile = strings.TrimSpace(tlsCertFile)
	tlsKeyFile = strings.TrimSpace(tlsKeyFile)

	if (tlsCertFile == "") != (tlsKeyFile == "") {
		return false, errors.New("both TLS_CERT_FILE and TLS_KEY_FILE must be set together")
	}
	if tlsCertFile != "" {
		return true, nil
	}

	loopback, err := isLoopbackListenAddr(listenAddr)
	if err != nil {
		return false, err
	}
	if !loopback && !insecurePlaintext {
		return false, fmt.Errorf("refusing to serve plaintext HTTP on non-loopback address %q without TLS_CERT_FILE/TLS_KEY_FILE (set ALLOW_INSECURE_HTTP=true to override)", listenAddr)
	}
	return false, nil
}

func hasControlChars(s string) bool {
	for i := 0; i < len(s); i++ {
		if s[i] < 0x20 || s[i] == 0x7f {
			return true
		}
	}
	return false
}

func parseAuthTokens(authTokensEnv, legacyAuthTokenEnv string) map[string]string {
	tokens := make(map[string]string)
	for entry := range strings.SplitSeq(authTokensEnv, ",") {
		entry = strings.TrimSpace(entry)
		if entry == "" {
			continue
		}
		user, tok, ok := strings.Cut(entry, ":")
		user = strings.TrimSpace(user)
		tok = strings.TrimSpace(tok)
		if ok && user != "" && tok != "" {
			tokens[tok] = user
		}
	}
	if legacy := strings.TrimSpace(legacyAuthTokenEnv); legacy != "" {
		if _, exists := tokens[legacy]; !exists {
			tokens[legacy] = "default"
		}
	}
	return tokens
}

func newRelayServer(
	rootCtx context.Context,
	tokens map[string]string,
	encStore *store.EncryptedStore,
	watchers *imap.Manager,
	provider relay.PushProvider,
) *relayServer {
	if watchers == nil {
		watchers = imap.NewManager(nil)
	}
	if provider == nil {
		provider = relay.NewUnifiedPushProvider()
	}
	authEntries := make([]authEntry, 0, len(tokens))
	for tok, uid := range tokens {
		authEntries = append(authEntries, authEntry{
			tokenBytes: []byte(tok),
			userID:     uid,
		})
	}
	return &relayServer{
		authEntries:            authEntries,
		store:                  encStore,
		watchers:               watchers,
		provider:               provider,
		rootCtx:                rootCtx,
		wakeupDebounce:         defaultWakeupDebounce,
		bootStaggerWindow:      defaultBootStaggerWindow,
		persistCoalesceDelay:   defaultPersistCoalesceDelay,
		persistCoalesceMaxWait: defaultPersistCoalesceMaxWait,
		ipLimiter:              newKeyRateLimiter(defaultIPRatePerSec, defaultIPBurst),
		userLimiter:            newKeyRateLimiter(defaultUserRatePerSec, defaultUserBurst),
		wakeupDebounceTracker:  newWakeupDebounceTracker(),
		users:                  make(map[string]store.UserState),
	}
}

func (s *relayServer) unitRand() float64 {
	var r float64
	if s.randFloat64 != nil {
		r = s.randFloat64()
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

func (s *relayServer) loadAndResume() error {
	if s.store == nil || !s.store.Enabled() {
		return nil
	}
	st, err := s.store.Load()
	if err != nil {
		return err
	}
	s.mu.Lock()
	s.users = st.Users
	s.mu.Unlock()

	totalAccounts := 0
	for _, u := range st.Users {
		seen := make(map[string]struct{}, len(u.Accounts))
		for _, acc := range u.Accounts {
			if strings.TrimSpace(acc.ID) == "" || strings.TrimSpace(acc.IMAPHost) == "" {
				continue
			}
			if _, dup := seen[acc.ID]; dup {
				continue
			}
			seen[acc.ID] = struct{}{}
			totalAccounts++
		}
	}

	var delayFn func() time.Duration
	if totalAccounts > 1 && s.bootStaggerWindow > 0 {
		window := s.bootStaggerWindow
		slot := window / time.Duration(totalAccounts)
		idx := 0
		delayFn = func() time.Duration {
			if idx >= totalAccounts {
				return time.Duration(s.unitRand() * float64(window))
			}
			delay := time.Duration(idx)*slot + time.Duration(s.unitRand()*float64(slot))
			idx++
			if delay > window {
				delay = window
			}
			return delay
		}
	}

	for userID, u := range st.Users {
		if len(u.Accounts) > 0 {
			s.syncWatchersForUserWithDelay(userID, u.Accounts, delayFn)
		}
	}
	if totalAccounts > 1 && s.bootStaggerWindow > 0 {
		log.Printf("loaded encrypted state for %d user(s) (%d account(s), staggering boot resume over %s)", len(st.Users), totalAccounts, s.bootStaggerWindow)
	} else {
		log.Printf("loaded encrypted state for %d user(s)", len(st.Users))
	}
	return nil
}

func setSecurityHeaders(h http.Header) {
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Cache-Control", "no-store")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("Content-Security-Policy", "default-src 'none'")
}

func (s *relayServer) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", s.withAuth(s.handleHealthz))
	mux.HandleFunc("POST /v1/devices/register", s.withAuth(s.handleRegister))
	mux.HandleFunc("POST /v1/devices/unregister", s.withAuth(s.handleUnregister))
	mux.HandleFunc("POST /v1/accounts/sync", s.withAuth(s.handleSyncAccounts))
	mux.HandleFunc("DELETE /v1/accounts", s.withAuth(s.handleDeleteAccounts))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		setSecurityHeaders(w.Header())
		if s.ipLimiter != nil && !s.ipLimiter.Allow(clientIPFromRequest(r)) {
			w.Header().Set("Retry-After", "1")
			writeJSON(w, http.StatusTooManyRequests, map[string]string{"error": "rate limit exceeded"})
			return
		}
		mux.ServeHTTP(w, r)
	})
}

func (s *relayServer) withAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		userID := "default"
		if len(s.authEntries) == 0 {
			if !s.allowUnauth {
				writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "authentication not configured"})
				return
			}
		} else {
			header := r.Header.Get("Authorization")
			const prefix = "Bearer "
			if !strings.HasPrefix(header, prefix) {
				writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "missing bearer token"})
				return
			}
			provided := []byte(strings.TrimSpace(strings.TrimPrefix(header, prefix)))
			matchedUser := ""
			for _, entry := range s.authEntries {
				if subtle.ConstantTimeCompare(provided, entry.tokenBytes) == 1 {
					matchedUser = entry.userID
				}
			}
			clear(provided)
			if matchedUser == "" {
				writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "invalid bearer token"})
				return
			}
			userID = matchedUser
		}
		if s.userLimiter != nil && !s.userLimiter.Allow(userID) {
			w.Header().Set("Retry-After", "1")
			writeJSON(w, http.StatusTooManyRequests, map[string]string{"error": "rate limit exceeded"})
			return
		}
		ctx := context.WithValue(r.Context(), ctxKeyUser{}, userID)
		next(w, r.WithContext(ctx))
	}
}

func decodeJSONBody(w http.ResponseWriter, r *http.Request, maxBytes int64, dst any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, maxBytes)
	if err := json.NewDecoder(r.Body).Decode(dst); err != nil {
		if _, ok := errors.AsType[*http.MaxBytesError](err); ok {
			writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "request body too large"})
			return false
		}
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid JSON body"})
		return false
	}
	return true
}

func userFromContext(ctx context.Context) string {
	if v, ok := ctx.Value(ctxKeyUser{}).(string); ok && v != "" {
		return v
	}
	return "default"
}

func (s *relayServer) handleHealthz(w http.ResponseWriter, r *http.Request) {
	userID := userFromContext(r.Context())
	s.mu.RLock()
	deviceCount := len(s.users[userID].Devices)
	s.mu.RUnlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"status":             "ok",
		"service":            "puremail-pushd",
		"user":               userID,
		"registered_devices": deviceCount,
		"active_watchers":    s.watchers.ActiveCount(userID),
	})
}

// mutateAndPersist runs mutate under s.mu, persists the updated snapshot when
// persistence is enabled and mutate reports a state change, and rolls back on
// persist failure (when no newer mutation has superseded seq).
// It returns false if persistence failed and an HTTP 500 response was written.
func (s *relayServer) mutateAndPersist(
	w http.ResponseWriter,
	userID string,
	op string,
	mutate func(needPersist bool) (changed bool, rollback func()),
) bool {
	needPersist := s.persistEnabled()
	var seq uint64

	s.mu.Lock()
	changed, rollback := mutate(needPersist)
	persistNow := needPersist && changed
	if persistNow {
		s.stateSeq++
		seq = s.stateSeq
	}
	s.mu.Unlock()

	if persistNow {
		if err := s.persistSync(seq); err != nil {
			s.mu.Lock()
			if s.stateSeq == seq && rollback != nil {
				rollback()
			}
			s.mu.Unlock()
			log.Printf("persist error on %s [%s]: %v", op, userID, err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "failed to persist state"})
			return false
		}
	}

	return true
}

func (s *relayServer) handleRegister(w http.ResponseWriter, r *http.Request) {
	userID := userFromContext(r.Context())
	var req registerRequest
	if !decodeJSONBody(w, r, 16*1024, &req) {
		return
	}
	endpoint := strings.TrimSpace(req.Endpoint)
	if !validateEndpointURL(endpoint) {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "endpoint must be a valid https:// URL"})
		return
	}
	mode := strings.TrimSpace(req.Mode)
	if mode == "" {
		mode = "unified_push"
	}

	wakeupKey := strings.TrimSpace(strings.ToLower(req.WakeupKey))
	if wakeupKey != "" {
		if _, err := relay.ValidateWakeupKeyHex(wakeupKey); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "wakeup_key must be a 64-character hex string"})
			return
		}
	}

	now := time.Now().UTC()

	s.mu.RLock()
	if u, ok := s.users[userID]; ok {
		if prevRec, existed := u.Devices[endpoint]; existed &&
			!deviceNeedsRegisterWrite(prevRec, mode, wakeupKey, now) &&
			!hasPrunableDevice(u.Devices, now) {
			s.mu.RUnlock()
			writeJSON(w, http.StatusOK, map[string]any{
				"status": "registered",
				"user":   userID,
				"device": prevRec,
			})
			return
		}
	}
	s.mu.RUnlock()

	var respRec store.DeviceRecord
	maxDevicesReached := false
	if !s.mutateAndPersist(w, userID, "register", func(bool) (bool, func()) {
		pruned := s.pruneStaleDevicesLocked(userID, now)
		u := s.ensureUserLocked(userID)
		prevRec, existed := u.Devices[endpoint]
		if existed && !deviceNeedsRegisterWrite(prevRec, mode, wakeupKey, now) {
			respRec = prevRec
			return pruned > 0, nil
		}
		if !existed && len(u.Devices) >= maxDevicesPerUser {
			maxDevicesReached = true
			return false, nil
		}
		rec := store.DeviceRecord{
			Endpoint:     endpoint,
			Mode:         mode,
			WakeupKey:    wakeupKey,
			RegisteredAt: now,
		}
		if existed {
			rec.LastSuccessAt = prevRec.LastSuccessAt
		}
		u.Devices[endpoint] = rec
		s.users[userID] = u
		respRec = rec
		return true, func() {
			cur := s.ensureUserLocked(userID)
			if existed {
				cur.Devices[endpoint] = prevRec
			} else {
				delete(cur.Devices, endpoint)
			}
			s.users[userID] = cur
		}
	}) {
		return
	}
	if maxDevicesReached {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "maximum registered devices reached"})
		return
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"status": "registered",
		"user":   userID,
		"device": respRec,
	})
}

func (s *relayServer) handleUnregister(w http.ResponseWriter, r *http.Request) {
	userID := userFromContext(r.Context())
	var req unregisterRequest
	if !decodeJSONBody(w, r, 16*1024, &req) {
		return
	}
	endpoint := strings.TrimSpace(req.Endpoint)
	if endpoint == "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "endpoint is required"})
		return
	}

	var existed bool
	if !s.mutateAndPersist(w, userID, "unregister", func(bool) (bool, func()) {
		u := s.ensureUserLocked(userID)
		var prevRec store.DeviceRecord
		prevRec, existed = u.Devices[endpoint]
		if !existed {
			return false, nil
		}
		delete(u.Devices, endpoint)
		s.users[userID] = u
		return true, func() {
			cur := s.ensureUserLocked(userID)
			cur.Devices[endpoint] = prevRec
			s.users[userID] = cur
		}
	}) {
		return
	}
	if existed {
		s.mu.RLock()
		noDevices := len(s.users[userID].Devices) == 0
		s.mu.RUnlock()
		if noDevices {
			s.wakeupDebounceTracker.ClearUser(userID)
		}
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"status":  "unregistered",
		"user":    userID,
		"removed": existed,
	})
}

func (s *relayServer) handleSyncAccounts(w http.ResponseWriter, r *http.Request) {
	userID := userFromContext(r.Context())
	var req syncAccountsRequest
	if !decodeJSONBody(w, r, 256*1024, &req) {
		return
	}

	if len(req.Accounts) > maxAccountsPerUser {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "too many accounts"})
		return
	}
	cleaned := make([]store.AccountRecord, 0, len(req.Accounts))
	for _, acc := range req.Accounts {
		if hasControlChars(acc.ID) || hasControlChars(acc.Email) || hasControlChars(acc.IMAPHost) || hasControlChars(acc.Username) {
			writeJSON(w, http.StatusBadRequest, map[string]string{
				"error": "account fields must not contain control characters",
			})
			return
		}
		acc.ID = strings.TrimSpace(acc.ID)
		acc.Email = strings.TrimSpace(acc.Email)
		acc.IMAPHost = strings.TrimSpace(acc.IMAPHost)
		acc.IMAPTLS = strings.ToLower(strings.TrimSpace(acc.IMAPTLS))
		acc.Username = strings.TrimSpace(acc.Username)
		if len(acc.ID) > maxAccountIDLen || len(acc.Email) > maxAccountEmailLen || len(acc.IMAPHost) > maxAccountHostLen || len(acc.Username) > maxAccountUserLen {
			writeJSON(w, http.StatusBadRequest, map[string]string{
				"error": "account field exceeds maximum allowed length",
			})
			return
		}
		if acc.IMAPTLS == "" {
			acc.IMAPTLS = "tls"
		}
		switch acc.IMAPTLS {
		case "tls", "starttls":
		default:
			writeJSON(w, http.StatusBadRequest, map[string]string{
				"error": "imap_tls must be tls or starttls (plaintext IMAP is disallowed)",
			})
			return
		}
		if acc.IMAPPort <= 0 {
			if acc.IMAPTLS == "starttls" {
				acc.IMAPPort = 143
			} else {
				acc.IMAPPort = 993
			}
		}
		if acc.ID == "" || acc.IMAPHost == "" || acc.Username == "" || acc.Password == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{
				"error": "each account requires id, imap_host, username, and password",
			})
			return
		}
		if err := netutil.ValidateIMAPHostPort(acc.IMAPHost, acc.IMAPPort); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{
				"error": "invalid or disallowed imap_host/imap_port",
			})
			return
		}
		cleaned = append(cleaned, acc)
	}

	s.mu.RLock()
	unchanged := slices.Equal(s.users[userID].Accounts, cleaned)
	s.mu.RUnlock()
	if unchanged {
		writeJSON(w, http.StatusOK, map[string]any{
			"status":          "synced",
			"user":            userID,
			"accounts":        len(cleaned),
			"active_watchers": s.watchers.ActiveCount(userID),
		})
		return
	}

	accountsChanged := false
	if !s.mutateAndPersist(w, userID, "sync accounts", func(needPersist bool) (bool, func()) {
		if slices.Equal(s.users[userID].Accounts, cleaned) {
			return false, nil
		}
		u := s.ensureUserLocked(userID)
		accountsChanged = true
		var prevAccounts []store.AccountRecord
		if needPersist {
			prevAccounts = append([]store.AccountRecord(nil), u.Accounts...)
		}
		u.Accounts = cleaned
		s.users[userID] = u
		return true, func() {
			cur := s.ensureUserLocked(userID)
			cur.Accounts = prevAccounts
			s.users[userID] = cur
		}
	}) {
		return
	}
	if accountsChanged {
		activeIDs := make(map[string]struct{}, len(cleaned))
		for _, acc := range cleaned {
			activeIDs[acc.ID] = struct{}{}
		}
		s.wakeupDebounceTracker.PruneUserAccounts(userID, activeIDs)
		s.syncWatchersForUser(userID, cleaned)
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"status":          "synced",
		"user":            userID,
		"accounts":        len(cleaned),
		"active_watchers": s.watchers.ActiveCount(userID),
	})
}

func (s *relayServer) handleDeleteAccounts(w http.ResponseWriter, r *http.Request) {
	userID := userFromContext(r.Context())
	r.Body = http.MaxBytesReader(w, r.Body, 4*1024)

	s.mu.RLock()
	empty := len(s.users[userID].Accounts) == 0
	s.mu.RUnlock()
	if empty {
		writeJSON(w, http.StatusOK, map[string]any{
			"status":          "cleared",
			"user":            userID,
			"active_watchers": s.watchers.ActiveCount(userID),
		})
		return
	}

	accountsRemoved := false
	if !s.mutateAndPersist(w, userID, "delete accounts", func(needPersist bool) (bool, func()) {
		if len(s.users[userID].Accounts) == 0 {
			return false, nil
		}
		u := s.ensureUserLocked(userID)
		accountsRemoved = true
		var prevAccounts []store.AccountRecord
		if needPersist {
			prevAccounts = append([]store.AccountRecord(nil), u.Accounts...)
		}
		u.Accounts = nil
		s.users[userID] = u
		return true, func() {
			cur := s.ensureUserLocked(userID)
			cur.Accounts = prevAccounts
			s.users[userID] = cur
		}
	}) {
		return
	}
	if accountsRemoved {
		s.wakeupDebounceTracker.ClearUser(userID)
		s.watchers.StopUser(userID)
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"status":          "cleared",
		"user":            userID,
		"active_watchers": s.watchers.ActiveCount(userID),
	})
}

func (s *relayServer) syncWatchersForUser(userID string, accounts []store.AccountRecord) {
	s.syncWatchersForUserWithDelay(userID, accounts, nil)
}

func (s *relayServer) syncWatchersForUserWithDelay(userID string, accounts []store.AccountRecord, delayFn func() time.Duration) {
	specs := make([]imap.AccountSpec, 0, len(accounts))
	for _, acc := range accounts {
		specs = append(specs, imap.AccountSpec{
			AccountID: acc.ID,
			Host:      acc.IMAPHost,
			Port:      acc.IMAPPort,
			TLSMode:   acc.IMAPTLS,
			Username:  acc.Username,
			Password:  acc.Password,
			Mailbox:   "INBOX",
		})
	}
	onWakeup := func(ctx context.Context, payload relay.WakeupPayload) error {
		return s.dispatchWakeup(ctx, userID, payload)
	}
	if delayFn != nil {
		s.watchers.SyncUserStaggered(s.rootCtx, userID, specs, onWakeup, delayFn)
		return
	}
	s.watchers.SyncUser(s.rootCtx, userID, specs, onWakeup)
}

func (s *relayServer) dispatchWakeup(ctx context.Context, userID string, payload relay.WakeupPayload) error {
	if s.wakeupDebounce > 0 && !s.wakeupDebounceTracker.Allow(userID, payload.AccountID, time.Now(), s.wakeupDebounce) {
		return nil
	}

	s.mu.RLock()
	userDevices := s.users[userID].Devices
	devices := make([]store.DeviceRecord, 0, len(userDevices))
	for _, d := range userDevices {
		devices = append(devices, d)
	}
	s.mu.RUnlock()

	accLogID := netutil.RedactAccountID(payload.AccountID)
	if len(devices) == 0 {
		log.Printf("wakeup [%s/%s]: no registered devices", userID, accLogID)
		return nil
	}

	deliver := func(dev store.DeviceRecord) error {
		redacted := redactEndpointURL(dev.Endpoint)
		var sendErr error
		if encProvider, ok := s.provider.(relay.EncryptedPushProvider); ok && dev.WakeupKey != "" {
			env, encErr := relay.EncryptWakeupPayload(dev.WakeupKey, payload)
			if encErr != nil {
				sendErr = encErr
			} else {
				sendErr = encProvider.SendEncrypted(ctx, dev.Endpoint, env)
			}
		} else {
			sendErr = s.provider.Send(ctx, dev.Endpoint, payload)
		}
		if sendErr != nil {
			pruned, reason := s.recordDeliveryOutcome(userID, dev.Endpoint, time.Now().UTC(), sendErr)
			if pruned {
				log.Printf("wakeup [%s/%s] -> %s failed (%v); pruned zombie device (%s)", userID, accLogID, redacted, netutil.SanitizeError(sendErr), reason)
			} else {
				log.Printf("wakeup [%s/%s] -> %s failed: %v", userID, accLogID, redacted, netutil.SanitizeError(sendErr))
			}
			return sendErr
		}
		_, _ = s.recordDeliveryOutcome(userID, dev.Endpoint, time.Now().UTC(), nil)
		log.Printf("wakeup [%s/%s] -> %s delivered", userID, accLogID, redacted)
		return nil
	}

	// Single-device common case: avoid goroutine/channel overhead.
	if len(devices) == 1 {
		return deliver(devices[0])
	}

	// Fan out concurrently across multiple devices with bounded parallelism so one
	// slow or unreachable distributor endpoint cannot stall delivery to other devices.
	concurrency := min(len(devices), maxWakeupFanout)
	sem := make(chan struct{}, concurrency)
	var (
		wg       sync.WaitGroup
		errMu    sync.Mutex
		firstErr error
	)
	for _, dev := range devices {
		sem <- struct{}{}
		wg.Go(func() {
			defer func() { <-sem }()
			if err := deliver(dev); err != nil {
				errMu.Lock()
				if firstErr == nil {
					firstErr = err
				}
				errMu.Unlock()
			}
		})
	}
	wg.Wait()
	return firstErr
}

func validateEndpointURL(raw string) bool {
	return netutil.ValidatePushEndpointURL(raw) == nil
}

func redactEndpointURL(raw string) string {
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" {
		return "<redacted>"
	}
	trimmedPath := strings.TrimPrefix(u.Path, "/")
	if len(trimmedPath) <= 4 {
		return u.Scheme + "://" + u.Host + "/…"
	}
	return u.Scheme + "://" + u.Host + "/" + trimmedPath[:2] + "…" + trimmedPath[len(trimmedPath)-2:]
}

func deviceLastActive(d store.DeviceRecord) time.Time {
	lastActive := d.RegisteredAt
	if d.LastSuccessAt.After(lastActive) {
		lastActive = d.LastSuccessAt
	}
	return lastActive
}

func hasPrunableDevice(devices map[string]store.DeviceRecord, now time.Time) bool {
	for _, d := range devices {
		lastActive := deviceLastActive(d)
		if !lastActive.IsZero() && now.Sub(lastActive) >= deviceInactiveTTL {
			return true
		}
	}
	return false
}

func deviceNeedsRegisterWrite(prev store.DeviceRecord, mode, wakeupKey string, now time.Time) bool {
	if prev.Mode != mode ||
		prev.WakeupKey != wakeupKey ||
		prev.ConsecutiveFailures > 0 ||
		!prev.LastFailureAt.IsZero() {
		return true
	}
	lastActive := deviceLastActive(prev)
	return lastActive.IsZero() || now.Sub(lastActive) >= deviceSuccessRefreshInterval
}

func (s *relayServer) pruneStaleDevicesLocked(userID string, now time.Time) int {
	u, ok := s.users[userID]
	if !ok || len(u.Devices) == 0 {
		return 0
	}
	pruned := 0
	for ep, d := range u.Devices {
		lastActive := deviceLastActive(d)
		if !lastActive.IsZero() && now.Sub(lastActive) >= deviceInactiveTTL {
			delete(u.Devices, ep)
			pruned++
		}
	}
	if pruned > 0 {
		s.users[userID] = u
		log.Printf("pruned %d inactive device(s) for user [%s]", pruned, userID)
	}
	return pruned
}

func needsSuccessOutcomeWrite(dev store.DeviceRecord, now time.Time) bool {
	return dev.ConsecutiveFailures > 0 ||
		!dev.LastFailureAt.IsZero() ||
		dev.LastSuccessAt.IsZero() ||
		now.Sub(dev.LastSuccessAt) >= deviceSuccessRefreshInterval
}

func (s *relayServer) recordDeliveryOutcome(userID, endpoint string, now time.Time, sendErr error) (bool, string) {
	if sendErr == nil {
		s.mu.RLock()
		u, ok := s.users[userID]
		if !ok {
			s.mu.RUnlock()
			return false, ""
		}
		dev, exists := u.Devices[endpoint]
		if !exists || !needsSuccessOutcomeWrite(dev, now) {
			s.mu.RUnlock()
			return false, ""
		}
		s.mu.RUnlock()
	}

	needPersist := false
	var (
		seq    uint64
		pruned bool
		reason string
	)

	s.mu.Lock()
	u, ok := s.users[userID]
	if !ok {
		s.mu.Unlock()
		return false, ""
	}
	dev, exists := u.Devices[endpoint]
	if !exists {
		s.mu.Unlock()
		return false, ""
	}
	if sendErr == nil {
		if !needsSuccessOutcomeWrite(dev, now) {
			s.mu.Unlock()
			return false, ""
		}
		dev.LastSuccessAt = now
		dev.LastFailureAt = time.Time{}
		dev.ConsecutiveFailures = 0
		u.Devices[endpoint] = dev
		s.users[userID] = u
		needPersist = s.persistEnabled()
	} else {
		if statusErr, ok := errors.AsType[*relay.HTTPStatusError](sendErr); ok && (statusErr.StatusCode == http.StatusNotFound || statusErr.StatusCode == http.StatusGone) {
			delete(u.Devices, endpoint)
			s.users[userID] = u
			pruned = true
			reason = fmt.Sprintf("HTTP %d", statusErr.StatusCode)
			needPersist = s.persistEnabled()
		} else {
			dev.ConsecutiveFailures++
			dev.LastFailureAt = now
			lastGood := dev.RegisteredAt
			if dev.LastSuccessAt.After(lastGood) {
				lastGood = dev.LastSuccessAt
			}
			if dev.ConsecutiveFailures >= maxDeviceConsecutiveFailures && !lastGood.IsZero() && now.Sub(lastGood) >= deviceFailurePruneAge {
				delete(u.Devices, endpoint)
				s.users[userID] = u
				pruned = true
				reason = fmt.Sprintf("%d consecutive failures", dev.ConsecutiveFailures)
				needPersist = s.persistEnabled()
			} else {
				u.Devices[endpoint] = dev
				s.users[userID] = u
			}
		}
	}
	if needPersist {
		s.stateSeq++
		seq = s.stateSeq
	}
	s.mu.Unlock()

	if needPersist {
		s.markDirtyAsync(seq)
	}
	return pruned, reason
}

func (s *relayServer) ensureUserLocked(userID string) store.UserState {
	u, ok := s.users[userID]
	if !ok {
		u = store.UserState{Devices: make(map[string]store.DeviceRecord)}
	}
	if u.Devices == nil {
		u.Devices = make(map[string]store.DeviceRecord)
	}
	return u
}

func (s *relayServer) cloneStateLocked() store.PersistentState {
	out := store.PersistentState{Users: make(map[string]store.UserState, len(s.users))}
	for uid, u := range s.users {
		devs := make(map[string]store.DeviceRecord, len(u.Devices))
		maps.Copy(devs, u.Devices)
		accs := append([]store.AccountRecord(nil), u.Accounts...)
		out.Users[uid] = store.UserState{Devices: devs, Accounts: accs}
	}
	return out
}

func (s *relayServer) persistEnabled() bool {
	return s.saveState != nil || (s.store != nil && s.store.Enabled())
}

func (s *relayServer) ensurePersistCondLocked() {
	if s.persistIdleCond == nil {
		s.persistIdleCond = sync.NewCond(&s.persistStateMu)
	}
}

func (s *relayServer) ensurePersistWakeChLocked() chan struct{} {
	if s.persistWakeCh == nil {
		s.persistWakeCh = make(chan struct{}, 1)
	}
	return s.persistWakeCh
}

func (s *relayServer) signalPersistWakeLocked() {
	ch := s.ensurePersistWakeChLocked()
	select {
	case ch <- struct{}{}:
	default:
	}
}

func (s *relayServer) asyncCoalesceDeadlineLocked() (time.Time, bool) {
	if s.persistDraining > 0 || len(s.persistWaiters) > 0 {
		return time.Time{}, false
	}
	delay := s.persistCoalesceDelay
	if delay <= 0 {
		return time.Time{}, false
	}
	if s.asyncDirtySince.IsZero() || s.asyncLastDirtyAt.IsZero() {
		return time.Time{}, false
	}
	deadline := s.asyncLastDirtyAt.Add(delay)
	if maxWait := s.persistCoalesceMaxWait; maxWait > 0 {
		if maxDeadline := s.asyncDirtySince.Add(maxWait); maxDeadline.Before(deadline) {
			deadline = maxDeadline
		}
	}
	return deadline, true
}

func (s *relayServer) markDirtyAsync(seq uint64) {
	if !s.persistEnabled() {
		return
	}
	now := time.Now()
	s.persistStateMu.Lock()
	if seq <= s.persistedSeq {
		s.persistStateMu.Unlock()
		return
	}
	if seq > s.dirtySeq {
		s.dirtySeq = seq
	}
	if s.asyncDirtySince.IsZero() {
		s.asyncDirtySince = now
	}
	s.asyncLastDirtyAt = now
	s.signalPersistWakeLocked()
	if !s.persisterRunning {
		s.persisterRunning = true
		go s.runPersistLoop()
	}
	s.persistStateMu.Unlock()
}

func (s *relayServer) persistSync(seq uint64) error {
	if !s.persistEnabled() {
		return nil
	}
	s.persistStateMu.Lock()
	if s.persistedSeq >= seq {
		s.persistStateMu.Unlock()
		return nil
	}
	if seq > s.dirtySeq {
		s.dirtySeq = seq
	}
	done := make(chan error, 1)
	s.persistWaiters = append(s.persistWaiters, persistWaiter{
		targetSeq: seq,
		done:      done,
	})
	s.signalPersistWakeLocked()
	if !s.persisterRunning {
		s.persisterRunning = true
		go s.runPersistLoop()
	}
	s.persistStateMu.Unlock()
	return <-done
}

func (s *relayServer) runPersistLoop() {
	var timer *time.Timer
	defer func() {
		if timer != nil {
			timer.Stop()
		}
	}()

	for {
		s.persistStateMu.Lock()
		for {
			if s.dirtySeq <= s.persistedSeq {
				s.asyncDirtySince = time.Time{}
				s.asyncLastDirtyAt = time.Time{}
				s.persisterRunning = false
				if s.persistIdleCond != nil {
					s.persistIdleCond.Broadcast()
				}
				s.persistStateMu.Unlock()
				return
			}
			deadline, shouldWait := s.asyncCoalesceDeadlineLocked()
			if !shouldWait {
				break
			}
			wait := time.Until(deadline)
			if wait <= 0 {
				break
			}
			wakeCh := s.ensurePersistWakeChLocked()
			select {
			case <-wakeCh:
			default:
			}
			s.persistStateMu.Unlock()

			if timer == nil {
				timer = time.NewTimer(wait)
			} else {
				timer.Reset(wait)
			}
			select {
			case <-timer.C:
			case <-wakeCh:
				timer.Stop()
			}
			s.persistStateMu.Lock()
		}
		s.asyncDirtySince = time.Time{}
		s.asyncLastDirtyAt = time.Time{}
		s.persistStateMu.Unlock()

		s.mu.RLock()
		snapSeq := s.stateSeq
		snapshot := s.cloneStateLocked()
		s.mu.RUnlock()

		err := s.persist(snapSeq, snapshot)

		var notified int
		s.persistStateMu.Lock()
		if err == nil {
			if snapSeq > s.persistedSeq {
				s.persistedSeq = snapSeq
			}
			remaining := s.persistWaiters[:0]
			for _, w := range s.persistWaiters {
				if w.targetSeq <= s.persistedSeq {
					w.done <- nil
					notified++
				} else {
					remaining = append(remaining, w)
				}
			}
			s.persistWaiters = remaining
		} else {
			remaining := s.persistWaiters[:0]
			for _, w := range s.persistWaiters {
				if w.targetSeq <= snapSeq {
					w.done <- err
					notified++
				} else {
					remaining = append(remaining, w)
				}
			}
			s.persistWaiters = remaining
			if s.dirtySeq <= snapSeq {
				s.dirtySeq = s.persistedSeq
			}
		}
		s.persistStateMu.Unlock()

		if err != nil && notified == 0 {
			log.Printf("persist error updating device health: %v", err)
		}
	}
}

func (s *relayServer) shutdownPersister() {
	s.persistStateMu.Lock()
	s.ensurePersistCondLocked()
	s.persistDraining++
	s.signalPersistWakeLocked()
	if s.dirtySeq > s.persistedSeq && !s.persisterRunning && s.persistEnabled() {
		s.persisterRunning = true
		go s.runPersistLoop()
	}
	for s.persisterRunning {
		s.persistIdleCond.Wait()
	}
	s.persistDraining--
	s.persistStateMu.Unlock()
}

func (s *relayServer) persist(seq uint64, st store.PersistentState) error {
	if !s.persistEnabled() {
		return nil
	}
	s.persistMu.Lock()
	defer s.persistMu.Unlock()

	if seq < s.lastPersistedSeq {
		// A newer snapshot has already been persisted; drop this stale snapshot
		// so out-of-order writes cannot resurrect deleted state.
		return nil
	}
	var err error
	if s.saveState != nil {
		err = s.saveState(st)
	} else {
		err = s.store.Save(st)
	}
	if err != nil {
		return err
	}
	s.lastPersistedSeq = seq
	return nil
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	buf := responseBufPool.Get().(*bytes.Buffer)
	buf.Reset()
	defer func() {
		if buf.Cap() <= 16*1024 {
			responseBufPool.Put(buf)
		}
	}()
	_ = json.NewEncoder(buf).Encode(v)

	h := w.Header()
	h.Set("Content-Type", "application/json; charset=utf-8")
	setSecurityHeaders(h)
	h.Set("Content-Length", strconv.Itoa(buf.Len()))
	w.WriteHeader(status)
	_, _ = w.Write(buf.Bytes())
}

func parsePositiveDurationEnv(name, raw string) (time.Duration, error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return 0, nil
	}
	d, err := time.ParseDuration(trimmed)
	if err != nil {
		return 0, fmt.Errorf("invalid %s %q: %w", name, trimmed, err)
	}
	if d <= 0 {
		return 0, fmt.Errorf("invalid %s %q: duration must be positive", name, trimmed)
	}
	return d, nil
}

func parseIdleWatcherConfig(proxyCfg imap.ProxyConfig, idleRefreshRaw, shortIdleRefreshRaw, shortIdleHostsRaw string) (imap.IDLEWatcher, error) {
	idleRefresh, err := parsePositiveDurationEnv("IMAP_IDLE_REFRESH", idleRefreshRaw)
	if err != nil {
		return imap.IDLEWatcher{}, err
	}
	shortIdleRefresh, err := parsePositiveDurationEnv("IMAP_SHORT_IDLE_REFRESH", shortIdleRefreshRaw)
	if err != nil {
		return imap.IDLEWatcher{}, err
	}
	var shortIdleHosts []string
	for part := range strings.SplitSeq(shortIdleHostsRaw, ",") {
		if trimmed := strings.TrimSpace(part); trimmed != "" {
			shortIdleHosts = append(shortIdleHosts, trimmed)
		}
	}
	if idleRefresh > 0 && shortIdleRefresh == 0 {
		shortIdleRefresh = min(imap.DefaultShortIdleRefresh, idleRefresh)
	}
	return imap.IDLEWatcher{
		IdleRefresh:      idleRefresh,
		ShortIdleRefresh: shortIdleRefresh,
		ShortIdleHosts:   shortIdleHosts,
		Proxy:            proxyCfg,
	}, nil
}

func main() {
	listenAddr := strings.TrimSpace(os.Getenv("LISTEN_ADDR"))
	if listenAddr == "" {
		listenAddr = "127.0.0.1:8080"
	}

	tlsCertFile := strings.TrimSpace(os.Getenv("TLS_CERT_FILE"))
	tlsKeyFile := strings.TrimSpace(os.Getenv("TLS_KEY_FILE"))
	insecurePlaintext := isEnvFlagTrue(os.Getenv("ALLOW_INSECURE_HTTP"))
	useTLS, err := validateListenConfig(listenAddr, tlsCertFile, tlsKeyFile, insecurePlaintext)
	if err != nil {
		log.Fatalf("invalid listen/TLS configuration: %v", err)
	}
	if !useTLS {
		if loopback, lbErr := isLoopbackListenAddr(listenAddr); lbErr == nil && !loopback {
			log.Printf("WARNING: ALLOW_INSECURE_HTTP is enabled on non-loopback address %s without TLS; bearer tokens and IMAP credentials will be transmitted in plaintext unless terminated by a trusted TLS reverse proxy", listenAddr)
		}
	}
	if netutil.AllowPrivateTargets() {
		log.Println("WARNING: ALLOW_PRIVATE_TARGETS is enabled; SSRF protection against private, loopback, and metadata IPs is DISABLED (do not use in production)")
	}

	tokens := parseAuthTokens(os.Getenv("AUTH_TOKENS"), os.Getenv("AUTH_TOKEN"))
	allowUnauth := isEnvFlagTrue(os.Getenv("ALLOW_UNAUTHENTICATED"))
	if err := validateStartupAuth(tokens, allowUnauth); err != nil {
		log.Fatalf("invalid auth configuration: %v", err)
	}
	if len(tokens) == 0 {
		log.Println("WARNING: ALLOW_UNAUTHENTICATED=1 is set with empty AUTH_TOKENS / AUTH_TOKEN; endpoints are unauthenticated")
	}

	stateFile := strings.TrimSpace(os.Getenv("STATE_FILE"))
	if stateFile == "" && strings.TrimSpace(os.Getenv("STATE_ENCRYPTION_KEY")) != "" {
		stateFile = "/data/state.enc"
	}
	encStore, err := store.NewEncryptedStore(stateFile, os.Getenv("STATE_ENCRYPTION_KEY"))
	if err != nil {
		log.Fatalf("init encrypted store: %v", err)
	}
	if encStore.Enabled() {
		log.Printf("encrypted state persistence enabled at %s", stateFile)
	} else {
		log.Println("STATE_ENCRYPTION_KEY not set; running in-memory only")
	}

	proxyCfg, err := imap.ProxyConfigFromEnv()
	if err != nil {
		log.Fatalf("init IMAP proxy config: %v", err)
	}
	if proxyCfg.Enabled() {
		log.Printf("IMAP outbound proxy enabled (hosts=%v, no_proxy=%v)", proxyCfg.ProxyHosts, proxyCfg.NoProxy)
	}

	idleWatcher, err := parseIdleWatcherConfig(
		proxyCfg,
		os.Getenv("IMAP_IDLE_REFRESH"),
		os.Getenv("IMAP_SHORT_IDLE_REFRESH"),
		os.Getenv("IMAP_SHORT_IDLE_HOSTS"),
	)
	if err != nil {
		log.Fatalf("init IMAP IDLE refresh config: %v", err)
	}
	if idleWatcher.IdleRefresh > 0 || idleWatcher.ShortIdleRefresh > 0 || len(idleWatcher.ShortIdleHosts) > 0 {
		log.Printf("IMAP IDLE refresh overrides configured (default=%s, short=%s, short_hosts=%v)",
			idleWatcher.IdleRefresh, idleWatcher.ShortIdleRefresh, idleWatcher.ShortIdleHosts)
	}

	upProvider := relay.NewUnifiedPushProvider()
	if upAuthToken := strings.TrimSpace(os.Getenv("UP_AUTH_TOKEN")); upAuthToken != "" {
		var upAuthHosts []string
		for h := range strings.SplitSeq(os.Getenv("UP_AUTH_HOSTS"), ",") {
			if trimmed := strings.ToLower(strings.TrimSpace(h)); trimmed != "" {
				upAuthHosts = append(upAuthHosts, trimmed)
			}
		}
		if len(upAuthHosts) == 0 {
			log.Printf("WARNING: UP_AUTH_TOKEN is set without UP_AUTH_HOSTS; token will NOT be sent to any endpoint")
		} else {
			upProvider.AuthToken = upAuthToken
			upProvider.AuthHosts = upAuthHosts
			log.Printf("UnifiedPush bearer auth enabled (hosts=%v)", upAuthHosts)
		}
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	relaySrv := newRelayServer(
		ctx,
		tokens,
		encStore,
		imap.NewManager(idleWatcher),
		upProvider,
	)
	relaySrv.allowUnauth = allowUnauth
	if err := relaySrv.loadAndResume(); err != nil {
		log.Fatalf("load persisted state: %v", err)
	}

	srv := &http.Server{
		Addr:              listenAddr,
		Handler:           relaySrv.routes(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      15 * time.Second,
		IdleTimeout:       60 * time.Second,
	}
	if useTLS {
		srv.TLSConfig = &tls.Config{
			MinVersion: tls.VersionTLS12,
		}
	}

	go func() {
		if useTLS {
			log.Printf("puremail-pushd listening on https://%s (%d user token(s) configured)", listenAddr, len(tokens))
			if err := srv.ListenAndServeTLS(tlsCertFile, tlsKeyFile); err != nil && !errors.Is(err, http.ErrServerClosed) {
				log.Fatalf("https server error: %v", err)
			}
			return
		}
		log.Printf("puremail-pushd listening on http://%s (%d user token(s) configured)", listenAddr, len(tokens))
		if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Fatalf("http server error: %v", err)
		}
	}()

	<-ctx.Done()
	log.Println("shutting down puremail-pushd...")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		log.Printf("graceful shutdown error: %v", err)
	}
	relaySrv.watchers.StopAll()
	relaySrv.shutdownPersister()
	encStore.Close()
}
