// SPDX-License-Identifier: AGPL-3.0-only
package store

import (
	"fmt"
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
