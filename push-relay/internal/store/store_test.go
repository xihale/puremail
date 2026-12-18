// SPDX-License-Identifier: AGPL-3.0-only
package store

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestEncryptedStoreRoundTripAndWrongKey(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	key := strings.Repeat("ab", 32) // 64 hex chars

	st, err := NewEncryptedStore(path, key)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	if !st.Enabled() {
		t.Fatal("expected store to be enabled")
	}

	in := PersistentState{
		Users: map[string]UserState{
			"alice": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/a": {
						Endpoint:     "https://ntfy.example/a",
						Mode:         "unified_push",
						RegisteredAt: time.Unix(1765900000, 0).UTC(),
					},
				},
				Accounts: []AccountRecord{
					{
						ID:       "acc-1",
						Email:    "alice@example.com",
						IMAPHost: "imap.example.com",
						IMAPPort: 993,
						IMAPTLS:  "tls",
						Username: "alice@example.com",
						Password: "super-secret-app-password",
					},
				},
			},
		},
	}

	if err := st.Save(in); err != nil {
		t.Fatalf("Save: %v", err)
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile: %v", err)
	}
	if !bytes.HasPrefix(raw, stateMagicV1Bytes) {
		t.Fatalf("expected 64-hex raw key fast path to write PMST01 header, got %q", raw[:min(len(raw), 6)])
	}

	loaded, err := st.Load()
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	alice := loaded.Users["alice"]
	if len(alice.Devices) != 1 || len(alice.Accounts) != 1 {
		t.Fatalf("unexpected loaded state: %+v", alice)
	}
	if alice.Accounts[0].Password != "super-secret-app-password" {
		t.Fatalf("password mismatch: %q", alice.Accounts[0].Password)
	}

	wrongStore, err := NewEncryptedStore(path, strings.Repeat("cd", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore wrong key: %v", err)
	}
	if _, err := wrongStore.Load(); err == nil {
		t.Fatal("expected decryption failure with wrong key")
	}
}

func TestEncryptedStoreInMemoryWhenUnset(t *testing.T) {
	st, err := NewEncryptedStore("", "")
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	if st.Enabled() {
		t.Fatal("expected store to be disabled when path/key unset")
	}
	loaded, err := st.Load()
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if len(loaded.Users) != 0 {
		t.Fatalf("expected empty state, got %+v", loaded)
	}
}

func TestEncryptedStoreConcurrentSaveAtomic(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	st, err := NewEncryptedStore(path, strings.Repeat("ef", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	const workers = 12
	var wg sync.WaitGroup
	errCh := make(chan error, workers)
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			state := PersistentState{
				Users: map[string]UserState{
					fmt.Sprintf("user-%d", id): {
						Devices: map[string]DeviceRecord{
							"https://ntfy.example/dev": {Endpoint: "https://ntfy.example/dev", Mode: "unified_push"},
						},
					},
				},
			}
			if err := st.Save(state); err != nil {
				errCh <- err
			}
		}(i)
	}
	wg.Wait()
	close(errCh)

	for err := range errCh {
		t.Fatalf("concurrent Save error: %v", err)
	}
	if _, err := st.Load(); err != nil {
		t.Fatalf("Load after concurrent Save failed: %v", err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatalf("ReadDir: %v", err)
	}
	for _, e := range entries {
		if strings.HasSuffix(e.Name(), ".tmp") {
			t.Fatalf("leftover temp file found: %s", e.Name())
		}
	}
}

func TestEncryptedStoreSaveErrorCleansUpTempFile(t *testing.T) {
	dir := t.TempDir()
	// Make target path an existing non-empty directory so os.Rename fails.
	badTarget := filepath.Join(dir, "state.enc")
	if err := os.MkdirAll(filepath.Join(badTarget, "nested"), 0o700); err != nil {
		t.Fatalf("mkdir: %v", err)
	}

	st, err := NewEncryptedStore(badTarget, strings.Repeat("11", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	if err := st.Save(PersistentState{Users: map[string]UserState{}}); err == nil {
		t.Fatal("expected Save error when target path is a directory")
	}

	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatalf("ReadDir: %v", err)
	}
	for _, e := range entries {
		if strings.HasSuffix(e.Name(), ".tmp") {
			t.Fatalf("temp file not cleaned up after failed Save: %s", e.Name())
		}
	}
}

func TestPBKDF2SHA256Vectors(t *testing.T) {
	// Standard PBKDF2-HMAC-SHA256 test vectors.
	cases := []struct {
		password string
		salt     string
		iter     int
		keyLen   int
		wantHex  string
	}{
		{"password", "salt", 1, 32, "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"},
		{"password", "salt", 2, 32, "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43"},
	}
	for _, tc := range cases {
		got := pbkdf2SHA256([]byte(tc.password), []byte(tc.salt), tc.iter, tc.keyLen)
		if gotHex := hex.EncodeToString(got); gotHex != tc.wantHex {
			t.Fatalf("pbkdf2SHA256(%q,%q,%d) = %s, want %s", tc.password, tc.salt, tc.iter, gotHex, tc.wantHex)
		}
	}
}

func TestEncryptedStorePassphrasePMST02RoundTripAndTamper(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	passphrase := "correct-horse-battery-staple"

	st, err := NewEncryptedStore(path, passphrase)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	in := PersistentState{
		Users: map[string]UserState{
			"alice": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/a": {Endpoint: "https://ntfy.example/a", Mode: "unified_push"},
				},
				Accounts: []AccountRecord{
					{ID: "acc-1", Email: "alice@example.com", IMAPHost: "imap.example.com", IMAPPort: 993, IMAPTLS: "tls", Username: "alice", Password: "pw"},
				},
			},
		},
	}

	if err := st.Save(in); err != nil {
		t.Fatalf("first Save: %v", err)
	}
	raw1, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile 1: %v", err)
	}
	if !bytes.HasPrefix(raw1, stateMagicV2Bytes) {
		t.Fatalf("expected PMST02 header for passphrase store, got %q", raw1[:min(len(raw1), 6)])
	}
	salt1 := append([]byte(nil), raw1[len(stateMagicV2):len(stateMagicV2)+pbkdf2SaltLen]...)

	if err := st.Save(in); err != nil {
		t.Fatalf("second Save: %v", err)
	}
	raw2, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile 2: %v", err)
	}
	salt2 := raw2[len(stateMagicV2) : len(stateMagicV2)+pbkdf2SaltLen]
	if bytes.Equal(salt1, salt2) {
		t.Fatal("expected distinct random 16-byte salt on each Save")
	}

	loaded, err := st.Load()
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if len(loaded.Users["alice"].Accounts) != 1 || loaded.Users["alice"].Accounts[0].Password != "pw" {
		t.Fatalf("unexpected loaded state: %+v", loaded)
	}

	// Wrong passphrase fails.
	wrongSt, err := NewEncryptedStore(path, "wrong-passphrase")
	if err != nil {
		t.Fatalf("NewEncryptedStore wrong: %v", err)
	}
	if _, err := wrongSt.Load(); err == nil {
		t.Fatal("expected decryption failure with wrong passphrase")
	}

	// Tampered salt byte fails AEAD authentication.
	tampered := append([]byte(nil), raw2...)
	tampered[len(stateMagicV2)] ^= 0xff
	if err := os.WriteFile(path, tampered, 0o600); err != nil {
		t.Fatalf("WriteFile tampered: %v", err)
	}
	if _, err := st.Load(); err == nil {
		t.Fatal("expected decryption failure when PMST02 salt is tampered")
	}
}

func TestEncryptedStoreBackwardCompatPMST01Passphrase(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	passphrase := "legacy-user-passphrase"

	in := PersistentState{
		Users: map[string]UserState{
			"bob": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/bob": {Endpoint: "https://ntfy.example/bob", Mode: "unified_push"},
				},
				Accounts: []AccountRecord{
					{ID: "acc-legacy", Email: "bob@example.com", IMAPHost: "imap.example.com", IMAPPort: 993, IMAPTLS: "tls", Username: "bob", Password: "old-password"},
				},
			},
		},
	}

	// Manually craft a legacy PMST01 file using unsalted SHA-256(passphrase).
	plaintext, err := json.Marshal(in)
	if err != nil {
		t.Fatalf("json.Marshal: %v", err)
	}
	sum := sha256.Sum256([]byte(passphrase))
	block, err := aes.NewCipher(sum[:])
	if err != nil {
		t.Fatalf("aes.NewCipher: %v", err)
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		t.Fatalf("cipher.NewGCM: %v", err)
	}
	nonce := make([]byte, gcm.NonceSize())
	if _, err := io.ReadFull(rand.Reader, nonce); err != nil {
		t.Fatalf("rand nonce: %v", err)
	}
	legacyRaw := append([]byte(nil), stateMagicV1Bytes...)
	legacyRaw = append(legacyRaw, nonce...)
	legacyRaw = gcm.Seal(legacyRaw, nonce, plaintext, stateMagicV1Bytes)
	if err := os.WriteFile(path, legacyRaw, 0o600); err != nil {
		t.Fatalf("WriteFile legacy: %v", err)
	}

	st, err := NewEncryptedStore(path, passphrase)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	loaded, err := st.Load()
	if err != nil {
		t.Fatalf("Load legacy PMST01: %v", err)
	}
	if len(loaded.Users["bob"].Accounts) != 1 || loaded.Users["bob"].Accounts[0].Password != "old-password" {
		t.Fatalf("unexpected legacy loaded state: %+v", loaded)
	}

	// Re-saving upgrades the on-disk format to PMST02.
	if err := st.Save(loaded); err != nil {
		t.Fatalf("Save upgrade: %v", err)
	}
	upgradedRaw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile upgraded: %v", err)
	}
	if !bytes.HasPrefix(upgradedRaw, stateMagicV2Bytes) {
		t.Fatalf("expected upgraded file to have PMST02 header, got %q", upgradedRaw[:min(len(upgradedRaw), 6)])
	}
	reloaded, err := st.Load()
	if err != nil {
		t.Fatalf("Load upgraded PMST02: %v", err)
	}
	if len(reloaded.Users["bob"].Accounts) != 1 || reloaded.Users["bob"].Accounts[0].ID != "acc-legacy" {
		t.Fatalf("unexpected reloaded upgraded state: %+v", reloaded)
	}
}

func BenchmarkEncryptedStoreSaveLoad(b *testing.B) {
	path := filepath.Join(b.TempDir(), "state.enc")
	st, err := NewEncryptedStore(path, strings.Repeat("ab", 32))
	if err != nil {
		b.Fatalf("NewEncryptedStore: %v", err)
	}
	sample := PersistentState{
		Users: map[string]UserState{
			"alice": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/a": {Endpoint: "https://ntfy.example/a", Mode: "unified_push", RegisteredAt: time.Unix(1765900000, 0).UTC()},
				},
				Accounts: []AccountRecord{
					{ID: "acc-1", Email: "alice@example.com", IMAPHost: "imap.example.com", IMAPPort: 993, IMAPTLS: "tls", Username: "alice@example.com", Password: "secret"},
				},
			},
		},
	}

	b.Run("Save", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if err := st.Save(sample); err != nil {
				b.Fatalf("Save: %v", err)
			}
		}
	})

	if err := st.Save(sample); err != nil {
		b.Fatalf("seed Save: %v", err)
	}
	b.Run("Load", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if _, err := st.Load(); err != nil {
				b.Fatalf("Load: %v", err)
			}
		}
	})
}
