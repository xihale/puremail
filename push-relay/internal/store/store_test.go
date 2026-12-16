// SPDX-License-Identifier: AGPL-3.0-only
package store

import (
	"path/filepath"
	"strings"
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
