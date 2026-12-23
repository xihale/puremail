// SPDX-License-Identifier: AGPL-3.0-only
package store

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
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
	if !bytes.HasPrefix(raw, stateMagicBytes) {
		t.Fatalf("expected PMST02 header for all keys, got %q", raw[:min(len(raw), 6)])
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

	const workers = 8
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

func TestEncryptedStorePassphraseRoundTripAndTamperRejection(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	passphrase := "correct-horse-battery-staple-9f8e7d"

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
	if !bytes.HasPrefix(raw1, stateMagicBytes) {
		t.Fatalf("expected PMST02 header, got %q", raw1[:min(len(raw1), 6)])
	}
	prefixLen := len(stateMagic) + saltLen
	headerLen := prefixLen + gcmNonceLen
	salt1 := append([]byte(nil), raw1[len(stateMagic):prefixLen]...)
	nonce1 := append([]byte(nil), raw1[prefixLen:headerLen]...)
	ct1 := append([]byte(nil), raw1[headerLen:]...)

	if err := st.Save(in); err != nil {
		t.Fatalf("second Save: %v", err)
	}
	raw2, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile 2: %v", err)
	}
	salt2 := raw2[len(stateMagic):prefixLen]
	nonce2 := raw2[prefixLen:headerLen]
	ct2 := raw2[headerLen:]
	if !bytes.Equal(salt1, salt2) {
		t.Fatal("expected cached epoch salt to be reused across consecutive saves within epoch")
	}
	if bytes.Equal(nonce1, nonce2) {
		t.Fatal("expected distinct random 12-byte GCM nonce on each Save")
	}
	if bytes.Equal(ct1, ct2) {
		t.Fatal("expected distinct ciphertext on each Save")
	}

	// Verify automatic salt rotation on epoch rollover.
	st.mu.Lock()
	st.maxSavesPerSalt = 2
	st.mu.Unlock()

	if err := st.Save(in); err != nil {
		t.Fatalf("third Save (epoch rollover): %v", err)
	}
	raw3, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile 3: %v", err)
	}
	salt3 := raw3[len(stateMagic):prefixLen]
	nonce3 := raw3[prefixLen:headerLen]
	if bytes.Equal(salt2, salt3) {
		t.Fatal("expected salt rotation when maxSavesPerSalt epoch rolls over")
	}
	if bytes.Equal(nonce2, nonce3) {
		t.Fatal("expected distinct nonce after epoch rollover")
	}
	raw2 = raw3

	loaded, err := st.Load()
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if len(loaded.Users["alice"].Accounts) != 1 || loaded.Users["alice"].Accounts[0].Password != "pw" {
		t.Fatalf("unexpected loaded state: %+v", loaded)
	}

	// Wrong passphrase fails.
	wrongSt, err := NewEncryptedStore(path, "wrong-passphrase-for-decryption-test")
	if err != nil {
		t.Fatalf("NewEncryptedStore wrong: %v", err)
	}
	if _, err := wrongSt.Load(); err == nil {
		t.Fatal("expected decryption failure with wrong passphrase")
	}

	// Tampered salt byte fails AEAD authentication.
	tamperedSalt := append([]byte(nil), raw2...)
	tamperedSalt[len(stateMagic)] ^= 0xff
	if err := os.WriteFile(path, tamperedSalt, 0o600); err != nil {
		t.Fatalf("WriteFile tampered salt: %v", err)
	}
	if _, err := st.Load(); err == nil {
		t.Fatal("expected decryption failure when salt is tampered")
	}

	// Tampered ciphertext/tag byte fails AEAD authentication.
	tamperedCT := append([]byte(nil), raw2...)
	tamperedCT[len(tamperedCT)-1] ^= 0x01
	if err := os.WriteFile(path, tamperedCT, 0o600); err != nil {
		t.Fatalf("WriteFile tampered ciphertext: %v", err)
	}
	if _, err := st.Load(); err == nil {
		t.Fatal("expected decryption failure when ciphertext/tag is tampered")
	}
}

func TestEncryptedStoreRejectsLegacyV1AndUnauthenticatedAndWrongAAD(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	passphrase := "strict-modern-store-passphrase-987654321"

	st, err := NewEncryptedStore(path, passphrase)
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}

	in := PersistentState{
		Users: map[string]UserState{
			"bob": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/bob": {Endpoint: "https://ntfy.example/bob", Mode: "unified_push"},
				},
			},
		},
	}
	plaintext, err := json.Marshal(in)
	if err != nil {
		t.Fatalf("json.Marshal: %v", err)
	}

	// 1. Legacy PMST01 blob encrypted with unsalted SHA-256(passphrase) must be rejected.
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
	legacyV1 := append([]byte("PMST01"), nonce...)
	legacyV1 = gcm.Seal(legacyV1, nonce, plaintext, []byte("PMST01"))
	if err := os.WriteFile(path, legacyV1, 0o600); err != nil {
		t.Fatalf("WriteFile legacyV1: %v", err)
	}
	if _, err := st.Load(); err == nil || !strings.Contains(err.Error(), "unsupported or legacy") {
		t.Fatalf("expected legacy PMST01 rejection error, got: %v", err)
	}

	// 2. Plaintext / unversioned JSON blob must be rejected.
	if err := os.WriteFile(path, plaintext, 0o600); err != nil {
		t.Fatalf("WriteFile plaintext: %v", err)
	}
	if _, err := st.Load(); err == nil || !strings.Contains(err.Error(), "unsupported or legacy") {
		t.Fatalf("expected unversioned blob rejection error, got: %v", err)
	}

	// 3. Valid Argon2id key + PMST02 header, but sealed with wrong/missing purpose AAD must be rejected.
	var salt [saltLen]byte
	if _, err := io.ReadFull(rand.Reader, salt[:]); err != nil {
		t.Fatalf("rand salt: %v", err)
	}
	derived := deriveAES256Key([]byte(passphrase), salt[:])
	gcm2, err := newAESGCM(derived)
	clear(derived)
	if err != nil {
		t.Fatalf("newAESGCM: %v", err)
	}
	var nonce2 [gcmNonceLen]byte
	if _, err := io.ReadFull(rand.Reader, nonce2[:]); err != nil {
		t.Fatalf("rand nonce2: %v", err)
	}
	wrongAADBlob := make([]byte, 0, len(stateMagic)+saltLen+gcmNonceLen+len(plaintext)+gcm2.Overhead())
	wrongAADBlob = append(wrongAADBlob, stateMagicBytes...)
	wrongAADBlob = append(wrongAADBlob, salt[:]...)
	legacyAADWithoutPurpose := wrongAADBlob[:len(stateMagic)+saltLen]
	wrongAADBlob = append(wrongAADBlob, nonce2[:]...)
	wrongAADBlob = gcm2.Seal(wrongAADBlob, nonce2[:], plaintext, legacyAADWithoutPurpose)
	if err := os.WriteFile(path, wrongAADBlob, 0o600); err != nil {
		t.Fatalf("WriteFile wrongAADBlob: %v", err)
	}
	if _, err := st.Load(); err == nil {
		t.Fatal("expected decryption failure when purpose-bound AAD is missing or mismatched")
	}

	// 4. Truncated PMST02 blob must be rejected.
	if err := os.WriteFile(path, append([]byte(stateMagic), make([]byte, 10)...), 0o600); err != nil {
		t.Fatalf("WriteFile truncated: %v", err)
	}
	if _, err := st.Load(); err == nil || !strings.Contains(err.Error(), "truncated") {
		t.Fatalf("expected truncated error, got: %v", err)
	}
}

func TestValidateEncryptionKeyRejectsWeakAndPlaceholderKeys(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")

	badKeys := []string{
		"short",
		"31-characters-is-still-too-shrt",
		"replace-with-64-hex-key-0000000000000000000000000000000000000000",
		"changeme-super-long-key-value-1234567890",
		"placeholder-key-value-with-32-plus-chars",
		"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
		strings.Repeat("00", 32),
	}
	for _, k := range badKeys {
		if _, err := NewEncryptedStore(path, k); err == nil {
			t.Errorf("expected weak/placeholder key %q to be rejected", k)
		}
	}
}

func TestEncryptedStorePermissionsAndClose(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "nested-state")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatalf("mkdir: %v", err)
	}
	path := filepath.Join(dir, "state.enc")
	st, err := NewEncryptedStore(path, strings.Repeat("5a", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	if err := st.Save(PersistentState{Users: map[string]UserState{}}); err != nil {
		t.Fatalf("Save: %v", err)
	}

	dirInfo, err := os.Stat(dir)
	if err != nil {
		t.Fatalf("stat dir: %v", err)
	}
	if perm := dirInfo.Mode().Perm(); perm != 0o700 {
		t.Fatalf("expected dir perm 0700, got %04o", perm)
	}
	fileInfo, err := os.Stat(path)
	if err != nil {
		t.Fatalf("stat file: %v", err)
	}
	if perm := fileInfo.Mode().Perm(); perm != 0o600 {
		t.Fatalf("expected file perm 0600, got %04o", perm)
	}

	st.Close()
	if st.Enabled() {
		t.Fatal("expected store to be disabled after Close()")
	}
	if err := st.Save(PersistentState{Users: map[string]UserState{}}); err == nil || err.Error() != "store: closed" {
		t.Fatalf("expected Save() after Close() to return \"store: closed\", got: %v", err)
	}
	st.mu.RLock()
	hasCachedKey := len(st.cachedKey) > 0
	hasCachedSalt := len(st.cachedSalt) > 0
	cachedSaves := st.cachedSaves
	st.mu.RUnlock()
	if hasCachedKey || hasCachedSalt || cachedSaves != 0 {
		t.Fatalf("expected Close() to zeroize cached KDF material (key=%v, salt=%v, saves=%d)", hasCachedKey, hasCachedSalt, cachedSaves)
	}
}

func TestEncryptedStoreEnabledAndLoadDoNotBlockDuringSaveIO(t *testing.T) {
	var nilStore *EncryptedStore
	if nilStore.Enabled() {
		t.Fatal("expected nil store to report Enabled() == false")
	}
	disabledStore, err := NewEncryptedStore("", "")
	if err != nil {
		t.Fatalf("NewEncryptedStore disabled: %v", err)
	}
	if disabledStore.Enabled() {
		t.Fatal("expected disabled store to report Enabled() == false")
	}
	if err := disabledStore.Save(PersistentState{Users: map[string]UserState{}}); err != nil {
		t.Fatalf("expected Save() on disabled store to be a no-op, got: %v", err)
	}

	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	st, err := NewEncryptedStore(path, strings.Repeat("9d", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	defer st.Close()

	in1 := PersistentState{
		Users: map[string]UserState{
			"alice": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/a": {Endpoint: "https://ntfy.example/a", Mode: "unified_push"},
				},
			},
		},
	}
	if err := st.Save(in1); err != nil {
		t.Fatalf("initial Save: %v", err)
	}

	inIO := make(chan struct{})
	releaseIO := make(chan struct{})
	var hookOnce sync.Once
	st.syncDirFn = func(d string) error {
		hookOnce.Do(func() {
			close(inIO)
			<-releaseIO
		})
		return syncDir(d)
	}

	in2 := PersistentState{
		Users: map[string]UserState{
			"alice": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/b": {Endpoint: "https://ntfy.example/b", Mode: "unified_push"},
				},
			},
		},
	}

	saveErrCh := make(chan error, 1)
	go func() {
		saveErrCh <- st.Save(in2)
	}()

	select {
	case <-inIO:
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for Save to enter disk I/O")
	}

	// Enabled() must complete immediately without blocking on Save's disk I/O lock.
	enabledDone := make(chan bool, 1)
	go func() {
		enabledDone <- st.Enabled()
	}()
	select {
	case got := <-enabledDone:
		if !got {
			t.Fatal("expected Enabled() == true during active Save")
		}
	case <-time.After(200 * time.Millisecond):
		close(releaseIO)
		t.Fatal("Enabled() blocked behind active Save disk I/O")
	}

	// Load() must complete without blocking on Save's disk I/O lock or holding mu across os.ReadFile.
	loadDone := make(chan error, 1)
	go func() {
		_, err := st.Load()
		loadDone <- err
	}()
	select {
	case err := <-loadDone:
		if err != nil {
			close(releaseIO)
			t.Fatalf("Load() during active Save failed: %v", err)
		}
	case <-time.After(500 * time.Millisecond):
		close(releaseIO)
		t.Fatal("Load() blocked behind active Save disk I/O")
	}

	// Unblock Save and verify it completes cleanly.
	close(releaseIO)
	if err := <-saveErrCh; err != nil {
		t.Fatalf("blocked Save failed: %v", err)
	}

	// Close() clears atomic enabled flag and causes subsequent Save() to fail with "store: closed".
	st.Close()
	if st.Enabled() {
		t.Fatal("expected Enabled() == false after Close()")
	}
	if err := st.Save(in2); err == nil || err.Error() != "store: closed" {
		t.Fatalf("expected Save() after Close() to return \"store: closed\", got: %v", err)
	}
}

func TestEncryptedStoreLoadWarmsCacheAndPreservesPMST02Compatibility(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.enc")
	key := strings.Repeat("7c", 32)

	writer, err := NewEncryptedStore(path, key)
	if err != nil {
		t.Fatalf("NewEncryptedStore writer: %v", err)
	}
	defer writer.Close()

	in := PersistentState{
		Users: map[string]UserState{
			"alice": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/a": {Endpoint: "https://ntfy.example/a", Mode: "unified_push"},
				},
			},
		},
	}
	if err := writer.Save(in); err != nil {
		t.Fatalf("writer.Save: %v", err)
	}
	rawBefore, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile before: %v", err)
	}
	saltBefore := rawBefore[len(stateMagic) : len(stateMagic)+saltLen]

	// Fresh reader loads pre-existing PMST02 file, warming its KDF cache.
	reader, err := NewEncryptedStore(path, key)
	if err != nil {
		t.Fatalf("NewEncryptedStore reader: %v", err)
	}
	defer reader.Close()

	loaded, err := reader.Load()
	if err != nil {
		t.Fatalf("reader.Load: %v", err)
	}
	if len(loaded.Users["alice"].Devices) != 1 {
		t.Fatalf("unexpected loaded state: %+v", loaded)
	}

	// Next Save on reader reuses the salt learned during Load with a fresh nonce.
	if err := reader.Save(loaded); err != nil {
		t.Fatalf("reader.Save: %v", err)
	}
	rawAfter, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile after: %v", err)
	}
	saltAfter := rawAfter[len(stateMagic) : len(stateMagic)+saltLen]
	if !bytes.Equal(saltBefore, saltAfter) {
		t.Fatal("expected reader.Save to reuse salt cached by reader.Load")
	}
	nonceBefore := rawBefore[len(stateMagic)+saltLen : len(stateMagic)+saltLen+gcmNonceLen]
	nonceAfter := rawAfter[len(stateMagic)+saltLen : len(stateMagic)+saltLen+gcmNonceLen]
	if bytes.Equal(nonceBefore, nonceAfter) {
		t.Fatal("expected fresh nonce on reader.Save")
	}

	// Independent store can still decrypt the newly written PMST02 file.
	verifier, err := NewEncryptedStore(path, key)
	if err != nil {
		t.Fatalf("NewEncryptedStore verifier: %v", err)
	}
	defer verifier.Close()
	if _, err := verifier.Load(); err != nil {
		t.Fatalf("verifier.Load: %v", err)
	}
}

func TestEncryptedStoreWarmSaveNoArgon2AllocationRegression(t *testing.T) {
	path := filepath.Join(t.TempDir(), "state.enc")
	st, err := NewEncryptedStore(path, strings.Repeat("ab", 32))
	if err != nil {
		t.Fatalf("NewEncryptedStore: %v", err)
	}
	defer st.Close()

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

	// Warm up KDF cache with one save and record initial epoch salt.
	if err := st.Save(sample); err != nil {
		t.Fatalf("warmup Save: %v", err)
	}
	st.mu.RLock()
	initialSalt := bytes.Clone(st.cachedSalt)
	st.mu.RUnlock()

	res := testing.Benchmark(func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if err := st.Save(sample); err != nil {
				b.Fatalf("Save: %v", err)
			}
		}
	})

	const maxBytesPerOp = 1 << 20 // 1 MiB (baseline was 19.0 MiB/op)
	if got := res.AllocedBytesPerOp(); got >= maxBytesPerOp {
		t.Fatalf("warm Save allocated %d B/op, want < %d B/op (1 MiB)", got, maxBytesPerOp)
	}
	st.mu.RLock()
	sameSalt := bytes.Equal(initialSalt, st.cachedSalt)
	gotSaves := st.cachedSaves
	st.mu.RUnlock()
	if !sameSalt {
		t.Fatal("expected warm Save benchmark to reuse cached salt without re-running Argon2id")
	}
	if gotSaves < uint64(res.N)+1 {
		t.Fatalf("expected cachedSaves >= %d, got %d", res.N+1, gotSaves)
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

func BenchmarkEncryptedStoreEnabledDuringSave(b *testing.B) {
	path := filepath.Join(b.TempDir(), "state.enc")
	st, err := NewEncryptedStore(path, strings.Repeat("ab", 32))
	if err != nil {
		b.Fatalf("NewEncryptedStore: %v", err)
	}
	defer st.Close()

	sample := PersistentState{
		Users: map[string]UserState{
			"alice": {
				Devices: map[string]DeviceRecord{
					"https://ntfy.example/a": {Endpoint: "https://ntfy.example/a", Mode: "unified_push", RegisteredAt: time.Unix(1765900000, 0).UTC()},
				},
			},
		},
	}
	if err := st.Save(sample); err != nil {
		b.Fatalf("warmup Save: %v", err)
	}

	stop := make(chan struct{})
	started := make(chan struct{}, 1)
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		select {
		case started <- struct{}{}:
		default:
		}
		for {
			select {
			case <-stop:
				return
			default:
				_ = st.Save(sample)
			}
		}
	}()
	<-started

	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if !st.Enabled() {
			b.Fatal("expected store to remain enabled")
		}
	}
	b.StopTimer()

	close(stop)
	wg.Wait()
}
