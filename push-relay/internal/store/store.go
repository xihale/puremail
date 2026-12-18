// SPDX-License-Identifier: AGPL-3.0-only
// Package store provides AES-256-GCM encrypted persistence for per-user devices and IMAP accounts.
package store

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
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

const (
	stateMagicV1     = "PMST01"
	stateMagicV2     = "PMST02"
	pbkdf2SaltLen    = 16
	pbkdf2Iterations = 210_000
	aes256KeyLen     = 32
)

var (
	stateMagicV1Bytes = []byte(stateMagicV1)
	stateMagicV2Bytes = []byte(stateMagicV2)
	jsonBufPool       = sync.Pool{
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
	mu         sync.RWMutex
	path       string
	dir        string
	dirReady   bool
	isRawKey   bool
	passphrase []byte
	key        []byte
	gcm        cipher.AEAD
}

// NewEncryptedStore constructs a store for path and keySpec.
// If keySpec is a 64-character hex string, it is decoded directly to a 32-byte AES-256 key
// (PMST01 fast path). Otherwise, if non-empty, Save derives a 32-byte key per write using
// salted PBKDF2-HMAC-SHA256 (PMST02 format), while Load retains backward-compatible PMST01
// decryption using the legacy SHA-256 digest.
func NewEncryptedStore(path, keySpec string) (*EncryptedStore, error) {
	path = strings.TrimSpace(path)
	keySpec = strings.TrimSpace(keySpec)
	if path == "" || keySpec == "" {
		return &EncryptedStore{}, nil
	}

	var (
		key      []byte
		isRawKey bool
	)
	if len(keySpec) == 64 {
		decoded, err := hex.DecodeString(keySpec)
		if err == nil && len(decoded) == aes256KeyLen {
			key = decoded
			isRawKey = true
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
		path:       path,
		dir:        filepath.Dir(path),
		isRawKey:   isRawKey,
		passphrase: []byte(keySpec),
		key:        key,
		gcm:        gcm,
	}, nil
}

// pbkdf2SHA256 derives a key of length keyLen using RFC 2898 PBKDF2-HMAC-SHA256.
func pbkdf2SHA256(password, salt []byte, iter, keyLen int) []byte {
	prf := hmac.New(sha256.New, password)
	hashLen := prf.Size()
	numBlocks := (keyLen + hashLen - 1) / hashLen

	var buf [4]byte
	dk := make([]byte, 0, numBlocks*hashLen)
	u := make([]byte, hashLen)
	for block := 1; block <= numBlocks; block++ {
		prf.Reset()
		prf.Write(salt)
		buf[0] = byte(block >> 24)
		buf[1] = byte(block >> 16)
		buf[2] = byte(block >> 8)
		buf[3] = byte(block)
		prf.Write(buf[:4])
		dk = prf.Sum(dk)
		t := dk[len(dk)-hashLen:]
		copy(u, t)

		for n := 2; n <= iter; n++ {
			prf.Reset()
			prf.Write(u)
			u = u[:0]
			u = prf.Sum(u)
			for x := range u {
				t[x] ^= u[x]
			}
		}
	}
	return dk[:keyLen]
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

	var plaintext []byte
	switch {
	case bytes.HasPrefix(raw, stateMagicV2Bytes):
		prefixLen := len(stateMagicV2) + pbkdf2SaltLen
		nonceSize := s.gcm.NonceSize()
		headerLen := prefixLen + nonceSize
		if len(raw) < headerLen+s.gcm.Overhead() {
			return empty, errors.New("store: state file is truncated or corrupt")
		}
		salt := raw[len(stateMagicV2):prefixLen]
		aad := raw[:prefixLen]
		nonce := raw[prefixLen:headerLen]
		ciphertext := raw[headerLen:]

		derivedKey := pbkdf2SHA256(s.passphrase, salt, pbkdf2Iterations, aes256KeyLen)
		gcm, err := newAESGCM(derivedKey)
		if err != nil {
			return empty, err
		}
		plaintext, err = gcm.Open(nil, nonce, ciphertext, aad)
		if err != nil {
			return empty, fmt.Errorf("store: decrypt state (wrong STATE_ENCRYPTION_KEY?): %w", err)
		}
	case bytes.HasPrefix(raw, stateMagicV1Bytes):
		gcm := s.gcm
		headerLen := len(stateMagicV1) + gcm.NonceSize()
		if len(raw) < headerLen+gcm.Overhead() {
			return empty, errors.New("store: state file is truncated or corrupt")
		}
		nonce := raw[len(stateMagicV1):headerLen]
		ciphertext := raw[headerLen:]
		plaintext, err = gcm.Open(nil, nonce, ciphertext, stateMagicV1Bytes)
		if err != nil {
			return empty, fmt.Errorf("store: decrypt state (wrong STATE_ENCRYPTION_KEY?): %w", err)
		}
	default:
		if len(raw) < len(stateMagicV1) {
			return empty, errors.New("store: state file is truncated or corrupt")
		}
		return empty, errors.New("store: unrecognized state file header")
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

	var out []byte
	if s.isRawKey {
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

		out = make([]byte, 0, len(stateMagicV1)+nonceSize+len(plaintext)+gcm.Overhead())
		out = append(out, stateMagicV1Bytes...)
		out = append(out, nonce...)
		out = gcm.Seal(out, nonce, plaintext, stateMagicV1Bytes)
	} else {
		var salt [pbkdf2SaltLen]byte
		if _, err := io.ReadFull(rand.Reader, salt[:]); err != nil {
			if buf.Cap() <= 64*1024 {
				jsonBufPool.Put(buf)
			}
			return fmt.Errorf("store: generate salt: %w", err)
		}
		derivedKey := pbkdf2SHA256(s.passphrase, salt[:], pbkdf2Iterations, aes256KeyLen)
		gcm, err := newAESGCM(derivedKey)
		if err != nil {
			if buf.Cap() <= 64*1024 {
				jsonBufPool.Put(buf)
			}
			return err
		}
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

		out = make([]byte, 0, len(stateMagicV2)+pbkdf2SaltLen+nonceSize+len(plaintext)+gcm.Overhead())
		out = append(out, stateMagicV2Bytes...)
		out = append(out, salt[:]...)
		aad := out[:len(stateMagicV2)+pbkdf2SaltLen]
		out = append(out, nonce...)
		out = gcm.Seal(out, nonce, plaintext, aad)
	}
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
