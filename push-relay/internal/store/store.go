// SPDX-License-Identifier: AGPL-3.0-only
// Package store provides AES-256-GCM encrypted persistence for per-user devices and IMAP accounts.
package store

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/crypto/argon2"
)

const (
	stateMagic             = "PMST02"
	statePurpose           = "puremail-pushd:state:v2"
	saltLen                = 16
	argon2Time             = 2
	argon2Memory           = 19 * 1024 // 19 MiB (OWASP Argon2id minimum)
	argon2Threads          = 1
	aes256KeyLen           = 32
	gcmNonceLen            = 12
	gcmTagLen              = 16
	defaultMaxSavesPerSalt = 1 << 20 // well below 2^32 AES-GCM random-nonce limit
)

var (
	stateMagicBytes = []byte(stateMagic)
	jsonBufPool     = sync.Pool{
		New: func() any {
			return bytes.NewBuffer(make([]byte, 0, 1024))
		},
	}
)

// DeviceRecord stores a registered push endpoint for a user.
type DeviceRecord struct {
	Endpoint            string    `json:"endpoint"`
	Mode                string    `json:"mode"`
	WakeupKey           string    `json:"wakeup_key,omitempty"`
	RegisteredAt        time.Time `json:"registered_at"`
	LastSuccessAt       time.Time `json:"last_success_at,omitempty"`
	LastFailureAt       time.Time `json:"last_failure_at,omitempty"`
	ConsecutiveFailures int       `json:"consecutive_failures,omitempty"`
}

// AccountRecord stores an IMAP account configuration for a user's IDLE watcher.
type AccountRecord struct {
	ID       string `json:"id"`
	Email    string `json:"email"`
	IMAPHost string `json:"imap_host"`
	IMAPPort int    `json:"imap_port"`
	IMAPTLS  string `json:"imap_tls"`
	Username string `json:"username"`
	Password string `json:"password"`
}

// UserState holds all isolated push state for a single authenticated user.
type UserState struct {
	Devices  map[string]DeviceRecord `json:"devices"`
	Accounts []AccountRecord         `json:"accounts"`
}

// PersistentState is the top-level serialized state snapshot.
type PersistentState struct {
	Users map[string]UserState `json:"users"`
}

// EncryptedStore persists PersistentState encrypted with Argon2id + AES-256-GCM (PMST02).
// When Path or Key is empty, Load/Save operate as clean in-memory no-ops.
type EncryptedStore struct {
	enabled atomic.Bool

	mu              sync.RWMutex
	secret          []byte
	cachedSalt      []byte
	cachedKey       []byte
	cachedSaves     uint64
	maxSavesPerSalt uint64

	kdfMu sync.Mutex

	ioMu      sync.Mutex
	path      string
	dir       string
	dirReady  bool
	syncDirFn func(string) error // optional test hook; defaults to syncDir
}

// ValidateEncryptionKey rejects weak keys (<32 chars) and known example/placeholder keys.
func ValidateEncryptionKey(keySpec string) error {
	keySpec = strings.TrimSpace(keySpec)
	if len(keySpec) < 32 {
		return errors.New("store: STATE_ENCRYPTION_KEY must be at least 32 characters (generate with: openssl rand -hex 32)")
	}
	lower := strings.ToLower(keySpec)
	for _, bad := range []string{
		"replace-with",
		"changeme",
		"placeholder",
		"your-secret",
		"your-key",
		"example-key",
		"0123456789abcdef0123456789abcdef",
	} {
		if strings.Contains(lower, bad) {
			return errors.New("store: STATE_ENCRYPTION_KEY appears to be a placeholder or example key; generate a random key with: openssl rand -hex 32")
		}
	}
	if strings.Trim(lower, "0") == "" {
		return errors.New("store: STATE_ENCRYPTION_KEY must not be all zeros")
	}
	return nil
}

// NewEncryptedStore constructs a store for path and keySpec.
// The store derives a 32-byte AES-256 key using Argon2id once per salt epoch,
// reuses it across saves with a fresh random 12-byte GCM nonce on every Save,
// rotates the salt automatically after a bounded save count, and authenticates
// the format magic, purpose binding, and salt via AES-GCM AAD.
func NewEncryptedStore(path, keySpec string) (*EncryptedStore, error) {
	path = strings.TrimSpace(path)
	keySpec = strings.TrimSpace(keySpec)
	if path == "" || keySpec == "" {
		return &EncryptedStore{}, nil
	}
	if err := ValidateEncryptionKey(keySpec); err != nil {
		return nil, err
	}

	st := &EncryptedStore{
		path:            path,
		dir:             filepath.Dir(path),
		secret:          []byte(keySpec),
		maxSavesPerSalt: defaultMaxSavesPerSalt,
	}
	st.enabled.Store(true)
	return st, nil
}

func buildStateAAD(headerPrefix []byte) []byte {
	aad := make([]byte, 0, len(statePurpose)+1+len(headerPrefix))
	aad = append(aad, statePurpose...)
	aad = append(aad, 0)
	aad = append(aad, headerPrefix...)
	return aad
}

func deriveAES256Key(secret, salt []byte) []byte {
	return argon2.IDKey(secret, salt, argon2Time, argon2Memory, argon2Threads, aes256KeyLen)
}

func newAESGCM(key []byte) (cipher.AEAD, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, fmt.Errorf("store: init cipher: %w", err)
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, fmt.Errorf("store: init gcm: %w", err)
	}
	return gcm, nil
}

// Close clears the enabled flag and zeroizes in-memory key material held by the store.
func (s *EncryptedStore) Close() {
	if s == nil {
		return
	}
	s.enabled.Store(false)
	s.mu.Lock()
	defer s.mu.Unlock()
	clear(s.secret)
	s.secret = nil
	clear(s.cachedKey)
	s.cachedKey = nil
	clear(s.cachedSalt)
	s.cachedSalt = nil
	s.cachedSaves = 0
}

// Enabled reports whether disk persistence is active without acquiring any mutex.
func (s *EncryptedStore) Enabled() bool {
	return s != nil && s.enabled.Load()
}

// Load reads and decrypts state from disk. Returns an empty PersistentState if the file
// does not exist yet or if persistence is disabled.
func (s *EncryptedStore) Load() (PersistentState, error) {
	empty := PersistentState{Users: make(map[string]UserState)}
	if s == nil {
		return empty, nil
	}

	s.mu.RLock()
	if s.path == "" || len(s.secret) < 32 {
		s.mu.RUnlock()
		return empty, nil
	}
	path := s.path
	secret := bytes.Clone(s.secret)
	s.mu.RUnlock()
	defer clear(secret)

	raw, err := os.ReadFile(path)

	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return empty, nil
		}
		return empty, fmt.Errorf("store: read state file: %w", err)
	}

	if len(raw) < len(stateMagic) {
		return empty, errors.New("store: state file is truncated or corrupt")
	}
	if !bytes.HasPrefix(raw, stateMagicBytes) {
		return empty, fmt.Errorf("store: unsupported or legacy state file header (expected %s)", stateMagic)
	}

	prefixLen := len(stateMagic) + saltLen
	headerLen := prefixLen + gcmNonceLen
	if len(raw) < headerLen+gcmTagLen {
		return empty, errors.New("store: state file is truncated or corrupt")
	}

	salt := raw[len(stateMagic):prefixLen]
	aad := buildStateAAD(raw[:prefixLen])
	nonce := raw[prefixLen:headerLen]
	ciphertext := raw[headerLen:]

	var (
		derivedKey []byte
		cacheHit   bool
	)
	s.mu.RLock()
	if len(s.cachedKey) == aes256KeyLen && len(s.cachedSalt) == saltLen && bytes.Equal(s.cachedSalt, salt) {
		derivedKey = bytes.Clone(s.cachedKey)
		cacheHit = true
	}
	s.mu.RUnlock()

	if !cacheHit {
		derivedKey = deriveAES256Key(secret, salt)
	}
	defer clear(derivedKey)

	gcm, err := newAESGCM(derivedKey)
	if err != nil {
		return empty, err
	}

	plaintext, err := gcm.Open(nil, nonce, ciphertext, aad)
	defer clear(plaintext)
	if err != nil {
		return empty, fmt.Errorf("store: decrypt state (wrong STATE_ENCRYPTION_KEY?): %w", err)
	}

	var st PersistentState
	if err := json.Unmarshal(plaintext, &st); err != nil {
		return empty, fmt.Errorf("store: decode state json: %w", err)
	}
	if !cacheHit {
		s.mu.Lock()
		if s.enabled.Load() && len(s.secret) >= 32 {
			clear(s.cachedKey)
			clear(s.cachedSalt)
			s.cachedSalt = bytes.Clone(salt)
			s.cachedKey = bytes.Clone(derivedKey)
			s.cachedSaves = 1
		}
		s.mu.Unlock()
	}
	if st.Users == nil {
		st.Users = make(map[string]UserState)
	}
	for uid, u := range st.Users {
		if u.Devices == nil {
			u.Devices = make(map[string]DeviceRecord)
			st.Users[uid] = u
		}
	}
	return st, nil
}

func (s *EncryptedStore) maxSavesLimitLocked() uint64 {
	if s.maxSavesPerSalt > 0 {
		return s.maxSavesPerSalt
	}
	return defaultMaxSavesPerSalt
}

func (s *EncryptedStore) acquireEpochKey() (salt []byte, derivedKey []byte, enabled bool, err error) {
	if s.path == "" {
		return nil, nil, false, nil
	}
	s.mu.Lock()
	if !s.enabled.Load() || len(s.secret) < 32 {
		s.mu.Unlock()
		return nil, nil, false, errors.New("store: closed")
	}
	limit := s.maxSavesLimitLocked()
	if len(s.cachedKey) == aes256KeyLen && len(s.cachedSalt) == saltLen && s.cachedSaves < limit {
		salt = bytes.Clone(s.cachedSalt)
		derivedKey = bytes.Clone(s.cachedKey)
		s.cachedSaves++
		s.mu.Unlock()
		return salt, derivedKey, true, nil
	}
	s.mu.Unlock()

	s.kdfMu.Lock()
	defer s.kdfMu.Unlock()

	s.mu.Lock()
	if !s.enabled.Load() || len(s.secret) < 32 {
		s.mu.Unlock()
		return nil, nil, false, errors.New("store: closed")
	}
	limit = s.maxSavesLimitLocked()
	if len(s.cachedKey) == aes256KeyLen && len(s.cachedSalt) == saltLen && s.cachedSaves < limit {
		salt = bytes.Clone(s.cachedSalt)
		derivedKey = bytes.Clone(s.cachedKey)
		s.cachedSaves++
		s.mu.Unlock()
		return salt, derivedKey, true, nil
	}
	secret := bytes.Clone(s.secret)
	s.mu.Unlock()
	defer clear(secret)

	var freshSalt [saltLen]byte
	defer clear(freshSalt[:])
	if _, err := io.ReadFull(rand.Reader, freshSalt[:]); err != nil {
		return nil, nil, true, fmt.Errorf("store: generate salt: %w", err)
	}

	freshKey := deriveAES256Key(secret, freshSalt[:])

	s.mu.Lock()
	if !s.enabled.Load() || len(s.secret) < 32 {
		s.mu.Unlock()
		clear(freshKey)
		return nil, nil, true, errors.New("store: closed")
	}
	clear(s.cachedKey)
	clear(s.cachedSalt)
	s.cachedSalt = bytes.Clone(freshSalt[:])
	s.cachedKey = bytes.Clone(freshKey)
	s.cachedSaves = 1
	s.mu.Unlock()

	return bytes.Clone(freshSalt[:]), freshKey, true, nil
}

// Save encrypts and atomically writes state to disk (0600 permissions).
func (s *EncryptedStore) Save(st PersistentState) error {
	if s == nil || s.path == "" {
		return nil
	}
	if !s.enabled.Load() {
		return errors.New("store: closed")
	}

	salt, derivedKey, enabled, err := s.acquireEpochKey()
	if err != nil {
		return err
	}
	if !enabled {
		return nil
	}
	defer clear(salt)
	defer clear(derivedKey)

	// Marshal JSON and encrypt outside the filesystem lock so concurrent readers/writers
	// do not block on CPU-bound serialization or AES-GCM encryption.
	buf := jsonBufPool.Get().(*bytes.Buffer)
	buf.Reset()
	releaseBuf := func() {
		if buf == nil {
			return
		}
		clear(buf.Bytes())
		buf.Reset()
		if buf.Cap() <= 64*1024 {
			jsonBufPool.Put(buf)
		}
		buf = nil
	}
	defer releaseBuf()

	enc := json.NewEncoder(buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(st); err != nil {
		return fmt.Errorf("store: encode state json: %w", err)
	}
	plaintext := bytes.TrimSuffix(buf.Bytes(), []byte{'\n'})

	gcm, err := newAESGCM(derivedKey)
	clear(derivedKey)
	if err != nil {
		return err
	}

	var nonce [gcmNonceLen]byte
	if _, err := io.ReadFull(rand.Reader, nonce[:]); err != nil {
		return fmt.Errorf("store: generate nonce: %w", err)
	}

	prefixLen := len(stateMagic) + saltLen
	out := make([]byte, 0, prefixLen+gcmNonceLen+len(plaintext)+gcm.Overhead())
	out = append(out, stateMagicBytes...)
	out = append(out, salt...)
	aad := buildStateAAD(out[:prefixLen])
	out = append(out, nonce[:]...)
	out = gcm.Seal(out, nonce[:], plaintext, aad)

	// Zeroize plaintext buffer immediately after encryption.
	releaseBuf()

	s.ioMu.Lock()
	defer s.ioMu.Unlock()
	if !s.enabled.Load() {
		return errors.New("store: closed")
	}

	if !s.dirReady {
		if err := ensurePrivateDir(s.dir); err != nil {
			return err
		}
		s.dirReady = true
	}

	tmpFile, err := os.CreateTemp(s.dir, filepath.Base(s.path)+".*.tmp")
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			if mkErr := ensurePrivateDir(s.dir); mkErr != nil {
				return mkErr
			}
			tmpFile, err = os.CreateTemp(s.dir, filepath.Base(s.path)+".*.tmp")
		}
		if err != nil {
			return fmt.Errorf("store: create temp file: %w", err)
		}
	}
	tmpPath := tmpFile.Name()
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.Remove(tmpPath)
		}
	}()

	if err := tmpFile.Chmod(0o600); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("store: chmod temp file: %w", err)
	}
	if _, err := tmpFile.Write(out); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("store: write temp file: %w", err)
	}
	if err := tmpFile.Sync(); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("store: sync temp file: %w", err)
	}
	if err := tmpFile.Close(); err != nil {
		return fmt.Errorf("store: close temp file: %w", err)
	}
	if err := os.Rename(tmpPath, s.path); err != nil {
		return fmt.Errorf("store: atomic rename: %w", err)
	}
	cleanup = false
	syncFn := s.syncDirFn
	if syncFn == nil {
		syncFn = syncDir
	}
	if err := syncFn(s.dir); err != nil {
		return fmt.Errorf("store: sync directory: %w", err)
	}
	return nil
}

func ensurePrivateDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("store: mkdir %s: %w", dir, err)
	}
	if err := os.Chmod(dir, 0o700); err != nil {
		return fmt.Errorf("store: chmod dir %s: %w", dir, err)
	}
	return nil
}

func syncDir(dir string) error {
	d, err := os.Open(dir)
	if err != nil {
		return err
	}
	syncErr := d.Sync()
	closeErr := d.Close()
	if syncErr != nil {
		return syncErr
	}
	return closeErr
}
