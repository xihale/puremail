// SPDX-License-Identifier: AGPL-3.0-only
// Package store provides AES-256-GCM encrypted persistence for per-user devices and IMAP accounts.
package store

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const stateMagic = "PMST01"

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
	Endpoint     string    `json:"endpoint"`
	Mode         string    `json:"mode"`
	RegisteredAt time.Time `json:"registered_at"`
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

// EncryptedStore persists PersistentState encrypted with AES-256-GCM.
// When Path or Key is empty, Load/Save operate as clean in-memory no-ops.
type EncryptedStore struct {
	mu       sync.RWMutex
	path     string
	dir      string
	dirReady bool
	key      []byte
	gcm      cipher.AEAD
}

// NewEncryptedStore constructs a store for path and keySpec.
// If keySpec is a 64-character hex string, it is decoded directly to 32 bytes;
// otherwise, if non-empty, its SHA-256 digest is used as the 32-byte AES-256 key.
func NewEncryptedStore(path, keySpec string) (*EncryptedStore, error) {
	path = strings.TrimSpace(path)
	keySpec = strings.TrimSpace(keySpec)
	if path == "" || keySpec == "" {
		return &EncryptedStore{}, nil
	}

	var key []byte
	if len(keySpec) == 64 {
		decoded, err := hex.DecodeString(keySpec)
		if err == nil && len(decoded) == 32 {
			key = decoded
		}
	}
	if key == nil {
		sum := sha256.Sum256([]byte(keySpec))
		key = sum[:]
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, fmt.Errorf("store: init cipher: %w", err)
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, fmt.Errorf("store: init gcm: %w", err)
	}
	return &EncryptedStore{
		path: path,
		dir:  filepath.Dir(path),
		key:  key,
		gcm:  gcm,
	}, nil
}

// Enabled reports whether disk persistence is active.
func (s *EncryptedStore) Enabled() bool {
	return s != nil && s.path != "" && len(s.key) == 32 && s.gcm != nil
}

// Load reads and decrypts state from disk. Returns an empty PersistentState if the file
// does not exist yet or if persistence is disabled.
func (s *EncryptedStore) Load() (PersistentState, error) {
	empty := PersistentState{Users: make(map[string]UserState)}
	if !s.Enabled() {
		return empty, nil
	}

	s.mu.RLock()
	raw, err := os.ReadFile(s.path)
	s.mu.RUnlock()
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return empty, nil
		}
		return empty, fmt.Errorf("store: read state file: %w", err)
	}

	gcm := s.gcm
	headerLen := len(stateMagic) + gcm.NonceSize()
	if len(raw) < headerLen+gcm.Overhead() {
		return empty, errors.New("store: state file is truncated or corrupt")
	}
	if !bytes.Equal(raw[:len(stateMagic)], stateMagicBytes) {
		return empty, errors.New("store: unrecognized state file header")
	}

	nonce := raw[len(stateMagic):headerLen]
	ciphertext := raw[headerLen:]
	plaintext, err := gcm.Open(nil, nonce, ciphertext, stateMagicBytes)
	if err != nil {
		return empty, fmt.Errorf("store: decrypt state (wrong STATE_ENCRYPTION_KEY?): %w", err)
	}

	var st PersistentState
	if err := json.Unmarshal(plaintext, &st); err != nil {
		return empty, fmt.Errorf("store: decode state json: %w", err)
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

// Save encrypts and atomically writes state to disk (0600 permissions).
func (s *EncryptedStore) Save(st PersistentState) error {
	if !s.Enabled() {
		return nil
	}

	// Marshal JSON and encrypt outside the filesystem lock so concurrent readers/writers
	// do not block on CPU-bound serialization or AES-GCM encryption.
	buf := jsonBufPool.Get().(*bytes.Buffer)
	buf.Reset()
	enc := json.NewEncoder(buf)
	enc.SetEscapeHTML(false)
	err := enc.Encode(st)
	if err != nil {
		if buf.Cap() <= 64*1024 {
			jsonBufPool.Put(buf)
		}
		return fmt.Errorf("store: encode state json: %w", err)
	}
	plaintext := bytes.TrimSuffix(buf.Bytes(), []byte{'\n'})

	gcm := s.gcm
	nonceSize := gcm.NonceSize()
	var nonceStack [12]byte
	var nonce []byte
	if nonceSize == len(nonceStack) {
		nonce = nonceStack[:]
	} else {
		nonce = make([]byte, nonceSize)
	}
	if _, err := io.ReadFull(rand.Reader, nonce); err != nil {
		if buf.Cap() <= 64*1024 {
			jsonBufPool.Put(buf)
		}
		return fmt.Errorf("store: generate nonce: %w", err)
	}

	out := make([]byte, 0, len(stateMagic)+nonceSize+len(plaintext)+gcm.Overhead())
	out = append(out, stateMagicBytes...)
	out = append(out, nonce...)
	out = gcm.Seal(out, nonce, plaintext, stateMagicBytes)
	if buf.Cap() <= 64*1024 {
		jsonBufPool.Put(buf)
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	if !s.dirReady {
		if err := os.MkdirAll(s.dir, 0o700); err != nil {
			return fmt.Errorf("store: mkdir %s: %w", s.dir, err)
		}
		s.dirReady = true
	}

	tmpFile, err := os.CreateTemp(s.dir, filepath.Base(s.path)+".*.tmp")
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			if mkErr := os.MkdirAll(s.dir, 0o700); mkErr != nil {
				return fmt.Errorf("store: mkdir %s: %w", s.dir, mkErr)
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
	return nil
}
