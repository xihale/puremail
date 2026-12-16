// SPDX-License-Identifier: AGPL-3.0-only
package imap

import (
	"context"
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
