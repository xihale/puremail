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
