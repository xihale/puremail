// SPDX-License-Identifier: AGPL-3.0-only
package imap

import (
	"bytes"
	"context"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestRunWithWatchdogAbortsOnTimeout(t *testing.T) {
	var aborted atomic.Bool
	block := make(chan struct{})
	defer close(block)

	err := runWithWatchdog(
		context.Background(),
		50*time.Millisecond,
		func() { aborted.Store(true) },
		func() error {
			<-block
			return nil
		},
	)
	if err == nil {
		t.Fatal("expected timeout error")
	}
	if !aborted.Load() {
		t.Fatal("expected onTimeout abort callback to be invoked")
	}
}

func TestRunWithWatchdogReturnsResult(t *testing.T) {
	var aborted atomic.Bool
	err := runWithWatchdog(
		context.Background(),
		time.Second,
		func() { aborted.Store(true) },
		func() error { return nil },
	)
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if aborted.Load() {
		t.Fatal("did not expect onTimeout to run")
	}
}

func TestMailboxStateTracksAcrossReconnects(t *testing.T) {
	var st mailboxState
	u32 := func(v uint32) *uint32 { return &v }

	// First observation initializes baseline without waking.
	if st.observe(u32(7861), 8008) {
		t.Fatal("initial observe should not trigger wakeup")
	}
	// Identical count/uidnext does not wake.
	if st.observe(u32(7861), 8008) {
		t.Fatal("unchanged state should not trigger wakeup")
	}
	// Increased count/uidnext after reconnect or STATUS refresh wakes.
	if !st.observe(u32(7864), 8011) {
		t.Fatal("increased count/uidnext should trigger wakeup")
	}
	// Deletion (count decreases, same uidnext) updates baseline without waking.
	if st.observe(u32(7862), 8011) {
		t.Fatal("decreased count with same uidnext should not trigger wakeup")
	}
	// New arrival with same count (e.g. 1 deleted + 1 arrived) detected via uidnext increase!
	if !st.observe(u32(7862), 8012) {
		t.Fatal("increased uidnext with unchanged count should trigger wakeup")
	}
}

func TestHandleUnilateralUpdate(t *testing.T) {
	var st mailboxState
	var wakeups []uint32
	fireWakeup := func(uid uint32) {
		wakeups = append(wakeups, uid)
	}

	// First observation initializes baseline without triggering wakeup.
	handleUnilateralUpdate(10, &st, fireWakeup)
	if !st.initialized || st.lastCount != 10 {
		t.Fatalf("expected initialized baseline count=10, got initialized=%v lastCount=%d", st.initialized, st.lastCount)
	}
	if len(wakeups) != 0 {
		t.Fatalf("initial unilateral update should not trigger wakeup, got %v", wakeups)
	}

	// Unchanged count does not trigger wakeup.
	handleUnilateralUpdate(10, &st, fireWakeup)
	if len(wakeups) != 0 {
		t.Fatalf("unchanged count should not trigger wakeup, got %v", wakeups)
	}

	// Seed lastUIDNext as EXAMINE/STATUS would, then verify unilateral updates preserve it.
	count := uint32(10)
	if st.observe(&count, 42) {
		t.Fatal("setting initial uidNext without count increase should not trigger wakeup")
	}

	// Decreased count updates baseline without waking.
	handleUnilateralUpdate(9, &st, fireWakeup)
	if st.lastCount != 9 {
		t.Fatalf("expected lastCount=9 after decrease, got %d", st.lastCount)
	}
	if len(wakeups) != 0 {
		t.Fatalf("decreased count should not trigger wakeup, got %v", wakeups)
	}

	// Increased count triggers wakeup with preserved lastUIDNext.
	handleUnilateralUpdate(11, &st, fireWakeup)
	if st.lastCount != 11 {
		t.Fatalf("expected lastCount=11 after increase, got %d", st.lastCount)
	}
	if st.lastUIDNext != 42 {
		t.Fatalf("expected lastUIDNext=42 to be preserved, got %d", st.lastUIDNext)
	}
	if len(wakeups) != 1 || wakeups[0] != 42 {
		t.Fatalf("expected single wakeup with uid=42, got %v", wakeups)
	}
}

type trackingWatcher struct {
	active atomic.Int32
	starts atomic.Int32
}

func (w *trackingWatcher) Watch(ctx context.Context, _ AccountSpec, _ WakeupHandler) error {
	w.starts.Add(1)
	w.active.Add(1)
	defer w.active.Add(-1)
	<-ctx.Done()
	return nil
}

func TestManagerSyncUserCancelsDuplicateAccountID(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	tw := &trackingWatcher{}
	mgr := NewManager(tw)

	mgr.SyncUser(ctx, "alice", []AccountSpec{
		{AccountID: "acc-dup", Host: "imap.example.com", Port: 993},
		{AccountID: "acc-dup", Host: "imap.example.com", Port: 993},
		{AccountID: "acc-dup", Host: "imap.example.com", Port: 993},
	}, nil)

	if got := mgr.ActiveCount("alice"); got != 1 {
		t.Fatalf("expected ActiveCount=1 for duplicate AccountID, got %d", got)
	}

	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if tw.active.Load() == 1 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if got := tw.active.Load(); got != 1 {
		t.Fatalf("expected exactly 1 running watcher goroutine after dedup, got %d", got)
	}

	mgr.StopUser("alice")
	deadline = time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if tw.active.Load() == 0 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if got := tw.active.Load(); got != 0 {
		t.Fatalf("expected 0 running watcher goroutines after StopUser, got %d", got)
	}
}

func TestManagerSyncUserKeepsUnchangedWatchers(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	tw := &trackingWatcher{}
	mgr := NewManager(tw)

	specA := AccountSpec{AccountID: "acc-a", Host: "imap.a.example", Port: 993, Username: "a", Password: "pw1"}
	specB := AccountSpec{AccountID: "acc-b", Host: "imap.b.example", Port: 993, Username: "b", Password: "pw1"}

	mgr.SyncUser(ctx, "alice", []AccountSpec{specA, specB}, nil)
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) && tw.active.Load() != 2 {
		time.Sleep(5 * time.Millisecond)
	}
	if got := tw.starts.Load(); got != 2 {
		t.Fatalf("expected 2 initial starts, got %d", got)
	}

	// Re-syncing identical accounts must not restart existing watchers.
	mgr.SyncUser(ctx, "alice", []AccountSpec{specA, specB}, nil)
	time.Sleep(20 * time.Millisecond)
	if got := tw.starts.Load(); got != 2 {
		t.Fatalf("expected unchanged watchers to stay alive (starts=2), got %d", got)
	}
	if got := tw.active.Load(); got != 2 {
		t.Fatalf("expected 2 active watchers, got %d", got)
	}

	// Modifying specB restarts only specB; specA stays alive.
	specBUpdated := specB
	specBUpdated.Password = "pw2"
	mgr.SyncUser(ctx, "alice", []AccountSpec{specA, specBUpdated}, nil)
	deadline = time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) && (tw.starts.Load() != 3 || tw.active.Load() != 2) {
		time.Sleep(5 * time.Millisecond)
	}
	if got := tw.starts.Load(); got != 3 {
		t.Fatalf("expected only modified account to restart (starts=3), got %d", got)
	}
	if got := tw.active.Load(); got != 2 {
		t.Fatalf("expected 2 active watchers after update, got %d", got)
	}
}

func TestWatcherRejectsPlaintextNoneTLSMode(t *testing.T) {
	w := IDLEWatcher{}
	for _, mode := range []string{"none", "NONE", "plaintext", "sslv3"} {
		err := w.Watch(context.Background(), AccountSpec{
			AccountID: "acc-plain",
			Host:      "imap.example.com",
			Port:      143,
			TLSMode:   mode,
			Username:  "alice",
			Password:  "secret",
		}, nil)
		if err == nil {
			t.Errorf("expected Watch to reject TLSMode=%q", mode)
		}
	}
}

func TestRedactingDebugWriterScrubsCredentials(t *testing.T) {
	var out bytes.Buffer
	rw := newRedactingDebugWriter(&out)
	lines := []string{
		"S: * OK IMAP4rev1 Service Ready\r\n",
		"C: A001 LOGIN \"alice@example.com\" \"super-secret-password\"\r\n",
		"S: A001 OK LOGIN completed\r\n",
		"C: A002 AUTHENTICATE PLAIN\r\n",
		"S: + \r\n",
		"C: AGFsaWNlAHN1cGVyLXNlY3JldA==\r\n",
		"S: A002 OK AUTHENTICATE completed\r\n",
		"C: A003 EXAMINE INBOX\r\n",
	}
	for _, l := range lines {
		if _, err := rw.Write([]byte(l)); err != nil {
			t.Fatalf("Write: %v", err)
		}
	}
	got := out.String()
	for _, secret := range []string{"super-secret-password", "alice@example.com", "AGFsaWNlAHN1cGVyLXNlY3JldA=="} {
		if strings.Contains(got, secret) {
			t.Fatalf("debug output leaked credential %q:\n%s", secret, got)
		}
	}
	if !strings.Contains(got, "C: A001 LOGIN [REDACTED]") {
		t.Fatalf("expected redacted LOGIN line, got:\n%s", got)
	}
	if !strings.Contains(got, "C: A002 AUTHENTICATE [REDACTED]") {
		t.Fatalf("expected redacted AUTHENTICATE line, got:\n%s", got)
	}
	if !strings.Contains(got, "C: A003 EXAMINE INBOX") {
		t.Fatalf("expected non-sensitive EXAMINE line preserved, got:\n%s", got)
	}
}
