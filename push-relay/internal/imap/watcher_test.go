// SPDX-License-Identifier: AGPL-3.0-only
package imap

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"errors"
	"fmt"
	"io"
	"math"
	"math/big"
	"net"
	"net/netip"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	goimap "github.com/emersion/go-imap/v2"
	"github.com/emersion/go-imap/v2/imapclient"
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
	ctx := t.Context()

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
	ctx := t.Context()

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

func TestJitterHelpersRespectBounds(t *testing.T) {
	// Reconnect backoff: equal jitter in [base/2, base], capped at maxCap.
	for _, r := range []float64{-0.5, 0.0, 0.25, 0.5, 0.999999, 1.5, math.NaN()} {
		fn := func() float64 { return r }
		d := jitterBackoff(2*time.Second, 60*time.Second, fn)
		if d < 1*time.Second || d > 2*time.Second {
			t.Fatalf("jitterBackoff(2s, 60s, r=%v) = %v, want [1s, 2s]", r, d)
		}
		dCap := jitterBackoff(120*time.Second, 60*time.Second, fn)
		if dCap < 30*time.Second || dCap > 60*time.Second {
			t.Fatalf("jitterBackoff(120s, 60s, r=%v) = %v, want [30s, 60s]", r, dCap)
		}

		// Standard IDLE refresh: downward jitter in [7m30s, 10m].
		drStd := jitterIdleRefresh(defaultIdleRefresh, fn)
		if drStd < 7*time.Minute+30*time.Second || drStd > defaultIdleRefresh {
			t.Fatalf("jitterIdleRefresh(10m, r=%v) = %v, want [7m30s, 10m]", r, drStd)
		}

		// Short IDLE refresh (QQ Mail): downward jitter in [22.5s, 30s], strictly <= 30s.
		drShort := jitterIdleRefresh(defaultShortIdleRefresh, fn)
		if drShort < 22500*time.Millisecond || drShort > defaultShortIdleRefresh {
			t.Fatalf("jitterIdleRefresh(30s, r=%v) = %v, want [22.5s, 30s]", r, drShort)
		}

		// Poll interval: symmetric jitter in [0.80*interval, 1.20*interval].
		dp := jitterPollInterval(defaultPollInterval, fn)
		if dp < 12*time.Second || dp > 18*time.Second {
			t.Fatalf("jitterPollInterval(15s, r=%v) = %v, want [12s, 18s]", r, dp)
		}
	}

	// Default concurrency-safe random source produces distinct values across samples.
	seenBackoff := make(map[time.Duration]struct{})
	seenRefreshStd := make(map[time.Duration]struct{})
	seenRefreshShort := make(map[time.Duration]struct{})
	seenPoll := make(map[time.Duration]struct{})
	for range 32 {
		b := jitterBackoff(2*time.Second, 60*time.Second, nil)
		if b < 1*time.Second || b > 2*time.Second {
			t.Fatalf("default jitterBackoff out of range: %v", b)
		}
		seenBackoff[b] = struct{}{}

		rfStd := jitterIdleRefresh(defaultIdleRefresh, nil)
		if rfStd < 7*time.Minute+30*time.Second || rfStd > defaultIdleRefresh {
			t.Fatalf("default standard jitterIdleRefresh out of range: %v", rfStd)
		}
		seenRefreshStd[rfStd] = struct{}{}

		rfShort := jitterIdleRefresh(defaultShortIdleRefresh, nil)
		if rfShort < 22500*time.Millisecond || rfShort > defaultShortIdleRefresh {
			t.Fatalf("default short jitterIdleRefresh out of range: %v", rfShort)
		}
		seenRefreshShort[rfShort] = struct{}{}

		pl := jitterPollInterval(defaultPollInterval, nil)
		if pl < 12*time.Second || pl > 18*time.Second {
			t.Fatalf("default jitterPollInterval out of range: %v", pl)
		}
		seenPoll[pl] = struct{}{}
	}
	if len(seenBackoff) < 8 || len(seenRefreshStd) < 8 || len(seenRefreshShort) < 8 || len(seenPoll) < 8 {
		t.Fatalf("expected varied jitter values, got unique counts backoff=%d refreshStd=%d refreshShort=%d poll=%d",
			len(seenBackoff), len(seenRefreshStd), len(seenRefreshShort), len(seenPoll))
	}
}

func TestIDLEWatcherWatchReconnectBackoffJitterResetCapAndCancel(t *testing.T) {
	// 1. Verify exponential progression, cap at MaxBackoff, and reset after connected=true.
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var (
		mu         sync.Mutex
		attemptAt  []time.Time
		attemptNum int
	)
	// Fixed r=0.5 => equal jitter yields 0.75 * backoff.
	// InitialBackoff=40ms, MaxBackoff=80ms:
	//   attempt 0 fails (connected=false) -> sleeps 0.75*40ms = 30ms, backoff -> 80ms
	//   attempt 1 fails (connected=false) -> sleeps 0.75*80ms = 60ms, backoff -> 80ms (capped)
	//   attempt 2 connects then drops (connected=true) -> resets backoff to 40ms -> sleeps 30ms
	//   attempt 3 cancels ctx.
	w := IDLEWatcher{
		InitialBackoff: 40 * time.Millisecond,
		MaxBackoff:     80 * time.Millisecond,
		RandFloat64:    func() float64 { return 0.5 },
		sessionFunc: func(
			_ context.Context,
			_ AccountSpec,
			_ string,
			_ int,
			_ time.Duration,
			_ time.Duration,
			_ *mailboxState,
			_ WakeupHandler,
		) (bool, error) {
			mu.Lock()
			idx := attemptNum
			attemptNum++
			attemptAt = append(attemptAt, time.Now())
			mu.Unlock()
			switch idx {
			case 0, 1:
				return false, errors.New("dial failed")
			case 2:
				return true, errors.New("session dropped")
			default:
				cancel()
				return false, context.Canceled
			}
		},
	}

	err := w.Watch(ctx, AccountSpec{AccountID: "acc-1", Host: "imap.example.com", TLSMode: "tls"}, nil)
	if err != nil {
		t.Fatalf("Watch returned unexpected error: %v", err)
	}
	if len(attemptAt) != 4 {
		t.Fatalf("expected 4 attempts, got %d", len(attemptAt))
	}
	gap1 := attemptAt[1].Sub(attemptAt[0]) // ~30ms
	gap2 := attemptAt[2].Sub(attemptAt[1]) // ~60ms
	gap3 := attemptAt[3].Sub(attemptAt[2]) // ~30ms (reset!)
	if gap1 < 20*time.Millisecond || gap1 > 45*time.Millisecond {
		t.Fatalf("first jittered backoff gap=%v, want ~30ms (in [20ms, 45ms])", gap1)
	}
	if gap2 < 45*time.Millisecond || gap2 > 95*time.Millisecond {
		t.Fatalf("second doubled jittered backoff gap=%v, want ~60ms (in [45ms, 95ms])", gap2)
	}
	if gap3 < 20*time.Millisecond || gap3 > 45*time.Millisecond {
		t.Fatalf("post-connected reset backoff gap=%v, want ~30ms (in [20ms, 45ms])", gap3)
	}

	// 2. Verify N concurrent watchers disconnect simultaneously and reconnect at distinct times
	//    (regression test: fails if jitter is removed).
	const nWatchers = 4
	rVals := []float64{0.0, 0.33, 0.66, 0.99}
	reconnectDelays := make([]time.Duration, nWatchers)
	var wg sync.WaitGroup
	startBarrier := make(chan struct{})

	for i := range nWatchers {
		wg.Go(func() {
			wCtx, wCancel := context.WithCancel(context.Background())
			defer wCancel()
			var firstAt time.Time
			calls := 0
			watcher := IDLEWatcher{
				InitialBackoff: 120 * time.Millisecond, // jitter range [60ms, 120ms]
				MaxBackoff:     240 * time.Millisecond,
				RandFloat64:    func() float64 { return rVals[i] },
				sessionFunc: func(
					_ context.Context,
					_ AccountSpec,
					_ string,
					_ int,
					_ time.Duration,
					_ time.Duration,
					_ *mailboxState,
					_ WakeupHandler,
				) (bool, error) {
					calls++
					if calls == 1 {
						<-startBarrier
						firstAt = time.Now()
						return false, errors.New("outage")
					}
					reconnectDelays[i] = time.Since(firstAt)
					wCancel()
					return false, context.Canceled
				},
			}
			_ = watcher.Watch(wCtx, AccountSpec{AccountID: fmt.Sprintf("acc-%d", i), Host: "imap.example.com", TLSMode: "tls"}, nil)
		})
	}
	close(startBarrier)
	wg.Wait()

	slices.Sort(reconnectDelays)
	spread := reconnectDelays[len(reconnectDelays)-1] - reconnectDelays[0]
	if spread < 35*time.Millisecond {
		t.Fatalf("expected concurrent reconnect delays to spread across jitter window, got delays=%v (spread=%v)", reconnectDelays, spread)
	}
	for _, d := range reconnectDelays {
		if d > 160*time.Millisecond {
			t.Fatalf("reconnect delay %v exceeded expected jittered bound", d)
		}
	}

	// 3. Verify immediate exit when ctx is canceled during a long backoff sleep.
	cancelCtx, cancelNow := context.WithCancel(context.Background())
	sleeping := make(chan struct{})
	longW := IDLEWatcher{
		InitialBackoff: 10 * time.Second,
		MaxBackoff:     60 * time.Second,
		sessionFunc: func(
			_ context.Context,
			_ AccountSpec,
			_ string,
			_ int,
			_ time.Duration,
			_ time.Duration,
			_ *mailboxState,
			_ WakeupHandler,
		) (bool, error) {
			close(sleeping)
			return false, errors.New("fail once")
		},
	}
	done := make(chan error, 1)
	go func() {
		done <- longW.Watch(cancelCtx, AccountSpec{AccountID: "acc-cancel", Host: "imap.example.com", TLSMode: "tls"}, nil)
	}()
	<-sleeping
	time.Sleep(15 * time.Millisecond)
	cancelStart := time.Now()
	cancelNow()
	select {
	case err := <-done:
		if err != nil {
			t.Fatalf("Watch after cancel returned error: %v", err)
		}
		if elapsed := time.Since(cancelStart); elapsed > 200*time.Millisecond {
			t.Fatalf("Watch did not exit promptly on ctx cancel (took %v)", elapsed)
		}
	case <-time.After(time.Second):
		t.Fatal("Watch blocked after ctx cancellation during backoff sleep")
	}
}

// fakeIMAPEvent records a command observed by the in-memory pipe IMAP server.
type fakeIMAPEvent struct {
	cmd string
	at  time.Time
}

// startPipeIMAPServer starts a lightweight IMAP server over net.Pipe that handles
// IDLE/DONE, NOOP, and STATUS and records command names and timestamps.
func startPipeIMAPServer(t *testing.T) (client *imapclient.Client, abort func(), events func() []fakeIMAPEvent, closeSrv func()) {
	t.Helper()
	cConn, sConn := net.Pipe()

	var (
		mu   sync.Mutex
		evts []fakeIMAPEvent
	)
	record := func(cmd string) {
		mu.Lock()
		evts = append(evts, fakeIMAPEvent{cmd: cmd, at: time.Now()})
		mu.Unlock()
	}

	go func() {
		defer sConn.Close()
		_, _ = sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1 IDLE] fake ready\r\n"))
		reader := bufio.NewReader(sConn)
		for {
			line, err := reader.ReadString('\n')
			if err != nil {
				return
			}
			line = strings.TrimSpace(line)
			fields := strings.Fields(line)
			if len(fields) < 2 {
				continue
			}
			tag := fields[0]
			cmd := strings.ToUpper(fields[1])
			switch cmd {
			case "IDLE":
				record("IDLE")
				if _, err := sConn.Write([]byte("+ idling\r\n")); err != nil {
					return
				}
				doneLine, err := reader.ReadString('\n')
				if err != nil {
					return
				}
				if strings.EqualFold(strings.TrimSpace(doneLine), "DONE") {
					record("DONE")
				}
				if _, err := fmt.Fprintf(sConn, "%s OK IDLE completed\r\n", tag); err != nil {
					return
				}
			case "NOOP":
				record("NOOP")
				if _, err := fmt.Fprintf(sConn, "%s OK NOOP completed\r\n", tag); err != nil {
					return
				}
			case "STATUS":
				record("STATUS")
				if _, err := fmt.Fprintf(sConn, "* STATUS INBOX (MESSAGES 5 UIDNEXT 10)\r\n%s OK STATUS completed\r\n", tag); err != nil {
					return
				}
			default:
				if _, err := fmt.Fprintf(sConn, "%s OK %s completed\r\n", tag, cmd); err != nil {
					return
				}
			}
		}
	}()

	client = imapclient.New(cConn, nil)
	if err := client.WaitGreeting(); err != nil {
		_ = cConn.Close()
		_ = sConn.Close()
		t.Fatalf("WaitGreeting: %v", err)
	}

	abort = func() {
		_ = cConn.Close()
		_ = client.Close()
	}
	events = func() []fakeIMAPEvent {
		mu.Lock()
		defer mu.Unlock()
		out := make([]fakeIMAPEvent, len(evts))
		copy(out, evts)
		return out
	}
	closeSrv = func() {
		_ = cConn.Close()
		_ = sConn.Close()
		_ = client.Close()
	}
	return client, abort, events, closeSrv
}

func TestRunIdleLoopAppliesDownwardJitterAndPreservesCommandSequence(t *testing.T) {
	const (
		nWatchers       = 4
		refreshInterval = 200 * time.Millisecond // downward jitter in [150ms, 200ms]
	)
	rVals := []float64{0.0, 0.33, 0.66, 0.99}
	doneElapsed := make([]time.Duration, nWatchers)
	var wg sync.WaitGroup

	for i := range nWatchers {
		wg.Go(func() {
			client, abort, getEvents, closeSrv := startPipeIMAPServer(t)
			defer closeSrv()

			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()

			w := IDLEWatcher{
				RandFloat64: func() float64 { return rVals[i] },
			}
			updates := make(chan uint32, 4)
			state := &mailboxState{}
			start := time.Now()

			loopDone := make(chan error, 1)
			go func() {
				_, err := w.runIdleLoop(ctx, client, abort, "INBOX", refreshInterval, updates, state, func(uint32) {})
				loopDone <- err
			}()

			// Wait until the watcher has completed one refresh cycle (IDLE -> DONE -> NOOP -> STATUS -> IDLE).
			deadline := time.Now().Add(2 * time.Second)
			for time.Now().Before(deadline) {
				evts := getEvents()
				if len(evts) >= 5 {
					break
				}
				time.Sleep(5 * time.Millisecond)
			}
			cancel()
			<-loopDone

			evts := getEvents()
			if len(evts) < 5 {
				t.Errorf("watcher %d: expected at least 5 IMAP commands (IDLE,DONE,NOOP,STATUS,IDLE), got %d: %+v", i, len(evts), evts)
				return
			}
			wantSeq := []string{"IDLE", "DONE", "NOOP", "STATUS", "IDLE"}
			for k, want := range wantSeq {
				if evts[k].cmd != want {
					t.Errorf("watcher %d: cmd[%d] = %s, want %s", i, k, evts[k].cmd, want)
				}
			}
			doneElapsed[i] = evts[1].at.Sub(start)
		})
	}
	wg.Wait()

	slices.Sort(doneElapsed)
	spread := doneElapsed[len(doneElapsed)-1] - doneElapsed[0]
	if spread < 30*time.Millisecond {
		t.Fatalf("expected IDLE refresh timestamps to spread across downward jitter window, got=%v (spread=%v)", doneElapsed, spread)
	}
	// Verify upper bound stays at or below refreshInterval (allowing small scheduler slack).
	for _, d := range doneElapsed {
		if d > refreshInterval+25*time.Millisecond {
			t.Fatalf("IDLE refresh delay %v exceeded refreshInterval %v", d, refreshInterval)
		}
	}
}

func TestRunPollLoopAppliesPerCycleJitterAndPreservesCommandSequence(t *testing.T) {
	const (
		nWatchers    = 4
		pollInterval = 150 * time.Millisecond // ±20% jitter in [120ms, 180ms]
	)
	rVals := []float64{0.0, 0.33, 0.66, 0.99}
	firstPollElapsed := make([]time.Duration, nWatchers)
	var wg sync.WaitGroup

	for i := range nWatchers {
		wg.Go(func() {
			client, abort, getEvents, closeSrv := startPipeIMAPServer(t)
			defer closeSrv()

			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()

			w := IDLEWatcher{
				RandFloat64: func() float64 { return rVals[i] },
			}
			updates := make(chan uint32, 4)
			state := &mailboxState{}
			start := time.Now()

			loopDone := make(chan error, 1)
			go func() {
				loopDone <- w.runPollLoop(ctx, client, abort, "INBOX", pollInterval, updates, state, func(uint32) {})
			}()

			// Wait for 2 complete poll cycles (NOOP, STATUS, NOOP, STATUS).
			deadline := time.Now().Add(2 * time.Second)
			for time.Now().Before(deadline) {
				if len(getEvents()) >= 4 {
					break
				}
				time.Sleep(5 * time.Millisecond)
			}
			cancel()
			if err := <-loopDone; err != nil && !errors.Is(err, context.Canceled) {
				t.Errorf("watcher %d: runPollLoop error: %v", i, err)
				return
			}

			evts := getEvents()
			if len(evts) < 4 {
				t.Errorf("watcher %d: expected at least 4 poll commands (NOOP,STATUS,NOOP,STATUS), got %d", i, len(evts))
				return
			}
			wantSeq := []string{"NOOP", "STATUS", "NOOP", "STATUS"}
			for k, want := range wantSeq {
				if evts[k].cmd != want {
					t.Errorf("watcher %d: cmd[%d] = %s, want %s", i, k, evts[k].cmd, want)
				}
			}
			firstPollElapsed[i] = evts[0].at.Sub(start)
		})
	}
	wg.Wait()

	slices.Sort(firstPollElapsed)
	spread := firstPollElapsed[len(firstPollElapsed)-1] - firstPollElapsed[0]
	if spread < 35*time.Millisecond {
		t.Fatalf("expected poll timestamps to spread across jitter window, got=%v (spread=%v)", firstPollElapsed, spread)
	}
}

func TestManagerSyncUserStaggeredRespectsCancellationAndEquality(t *testing.T) {
	ctx := t.Context()

	tw := &trackingWatcher{}
	mgr := NewManager(tw)

	specA := AccountSpec{AccountID: "acc-a", Host: "imap.a.example", Port: 993}
	specB := AccountSpec{AccountID: "acc-b", Host: "imap.b.example", Port: 993}

	// Start with a long stagger delay, then cancel via StopUser before Watch runs.
	mgr.SyncUserStaggered(ctx, "alice", []AccountSpec{specA, specB}, nil, func() time.Duration {
		return 5 * time.Second
	})
	if got := mgr.ActiveCount("alice"); got != 2 {
		t.Fatalf("expected ActiveCount=2 immediately after SyncUserStaggered, got %d", got)
	}
	// Re-syncing identical specs must not spawn new watchers.
	mgr.SyncUser(ctx, "alice", []AccountSpec{specA, specB}, nil)
	time.Sleep(20 * time.Millisecond)
	if got := tw.starts.Load(); got != 0 {
		t.Fatalf("expected 0 Watch starts during 5s stagger delay, got %d", got)
	}

	stopStart := time.Now()
	mgr.StopUser("alice")
	if elapsed := time.Since(stopStart); elapsed > 100*time.Millisecond {
		t.Fatalf("StopUser blocked during stagger delay (%v)", elapsed)
	}
	if got := mgr.ActiveCount("alice"); got != 0 {
		t.Fatalf("expected ActiveCount=0 after StopUser, got %d", got)
	}
	time.Sleep(30 * time.Millisecond)
	if got := tw.starts.Load(); got != 0 {
		t.Fatalf("canceled staggered watchers should never invoke Watch, got %d starts", got)
	}
}

func TestPollMailboxStatusPipelinesNoopAndStatus(t *testing.T) {
	cConn, sConn := net.Pipe()
	serverErr := make(chan error, 1)
	var seenCmds []string

	go func() {
		defer sConn.Close()
		if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
			serverErr <- fmt.Errorf("write greeting: %w", err)
			return
		}
		reader := bufio.NewReader(sConn)

		// Barrier: require both NOOP and STATUS on the wire before sending either response.
		// If pollMailboxStatus reverts to sequential waits, the second read hits the deadline.
		_ = sConn.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
		noopLine, err := reader.ReadString('\n')
		if err != nil {
			serverErr <- fmt.Errorf("read NOOP: %w", err)
			return
		}
		noopFields := strings.Fields(strings.TrimSpace(noopLine))
		if len(noopFields) < 2 || !strings.EqualFold(noopFields[1], "NOOP") {
			serverErr <- fmt.Errorf("expected NOOP first, got %q", strings.TrimSpace(noopLine))
			return
		}
		seenCmds = append(seenCmds, strings.ToUpper(noopFields[1]))

		statusLine, err := reader.ReadString('\n')
		if err != nil {
			serverErr <- fmt.Errorf("read pipelined STATUS before NOOP reply: %w", err)
			return
		}
		statusFields := strings.Fields(strings.TrimSpace(statusLine))
		if len(statusFields) < 2 || !strings.EqualFold(statusFields[1], "STATUS") {
			serverErr <- fmt.Errorf("expected STATUS second, got %q", strings.TrimSpace(statusLine))
			return
		}
		seenCmds = append(seenCmds, strings.ToUpper(statusFields[1]))
		_ = sConn.SetReadDeadline(time.Time{})

		if _, err := fmt.Fprintf(sConn, "%s OK NOOP completed\r\n", noopFields[0]); err != nil {
			serverErr <- fmt.Errorf("write NOOP response: %w", err)
			return
		}
		if _, err := fmt.Fprintf(sConn, "* STATUS INBOX (MESSAGES 7 UIDNEXT 42)\r\n%s OK STATUS completed\r\n", statusFields[0]); err != nil {
			serverErr <- fmt.Errorf("write STATUS response: %w", err)
			return
		}
		serverErr <- nil
	}()

	client := imapclient.New(cConn, nil)
	defer func() {
		_ = cConn.Close()
		_ = sConn.Close()
		_ = client.Close()
	}()
	if err := client.WaitGreeting(); err != nil {
		t.Fatalf("WaitGreeting: %v", err)
	}

	abort := func() {
		_ = cConn.Close()
		_ = client.Close()
	}

	state := &mailboxState{initialized: true, lastCount: 5, lastUIDNext: 10}
	var wakeups []uint32
	err := pollMailboxStatus(
		context.Background(),
		client,
		abort,
		"INBOX",
		state,
		func(uid uint32) { wakeups = append(wakeups, uid) },
		"poll noop",
		"poll status INBOX",
	)
	if err != nil {
		t.Fatalf("pollMailboxStatus returned unexpected error: %v", err)
	}
	if srvErr := <-serverErr; srvErr != nil {
		t.Fatalf("fake server failed: %v", srvErr)
	}
	if len(seenCmds) != 2 || seenCmds[0] != "NOOP" || seenCmds[1] != "STATUS" {
		t.Fatalf("expected pipelined command order [NOOP STATUS], got %v", seenCmds)
	}
	if state.lastCount != 7 || state.lastUIDNext != 42 {
		t.Fatalf("expected state (count=7, uidNext=42), got (count=%d, uidNext=%d)", state.lastCount, state.lastUIDNext)
	}
	if len(wakeups) != 1 || wakeups[0] != 42 {
		t.Fatalf("expected single wakeup with uid=42, got %v", wakeups)
	}
}

func TestPollMailboxStatusReturnsNoopError(t *testing.T) {
	cConn, sConn := net.Pipe()
	serverErr := make(chan error, 1)

	go func() {
		defer sConn.Close()
		if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
			serverErr <- err
			return
		}
		reader := bufio.NewReader(sConn)
		_ = sConn.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
		noopLine, err := reader.ReadString('\n')
		if err != nil {
			serverErr <- err
			return
		}
		statusLine, err := reader.ReadString('\n')
		if err != nil {
			serverErr <- err
			return
		}
		_ = sConn.SetReadDeadline(time.Time{})

		noopTag := strings.Fields(strings.TrimSpace(noopLine))[0]
		_ = statusLine
		// Fail NOOP immediately without replying to the in-flight STATUS command.
		_, err = fmt.Fprintf(sConn, "%s NO noop failed\r\n", noopTag)
		serverErr <- err
		// Keep server side open until client closes to verify pollMailboxStatus does not block on STATUS.
		_, _ = reader.ReadString('\n')
	}()

	client := imapclient.New(cConn, nil)
	defer func() {
		_ = cConn.Close()
		_ = sConn.Close()
		_ = client.Close()
	}()
	if err := client.WaitGreeting(); err != nil {
		t.Fatalf("WaitGreeting: %v", err)
	}

	state := &mailboxState{initialized: true, lastCount: 5, lastUIDNext: 10}
	var woke bool
	err := pollMailboxStatus(
		context.Background(),
		client,
		func() {
			_ = cConn.Close()
			_ = client.Close()
		},
		"INBOX",
		state,
		func(uint32) { woke = true },
		"noop after idle refresh",
		"status INBOX after idle refresh",
	)
	if err == nil {
		t.Fatal("expected NOOP error, got nil")
	}
	if !strings.Contains(err.Error(), "noop after idle refresh") {
		t.Fatalf("expected error wrapped with noopErrLabel, got: %v", err)
	}
	if strings.Contains(err.Error(), "status INBOX after idle refresh") {
		t.Fatalf("expected NOOP error without statusErrLabel, got: %v", err)
	}
	if woke {
		t.Fatal("did not expect wakeup on NOOP error")
	}
	if state.lastCount != 5 || state.lastUIDNext != 10 {
		t.Fatalf("expected mailbox state unchanged, got count=%d uidNext=%d", state.lastCount, state.lastUIDNext)
	}
	if srvErr := <-serverErr; srvErr != nil {
		t.Fatalf("fake server error: %v", srvErr)
	}
}

func TestPollMailboxStatusReturnsStatusError(t *testing.T) {
	cConn, sConn := net.Pipe()
	serverErr := make(chan error, 1)

	go func() {
		defer sConn.Close()
		if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
			serverErr <- err
			return
		}
		reader := bufio.NewReader(sConn)
		_ = sConn.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
		noopLine, err := reader.ReadString('\n')
		if err != nil {
			serverErr <- err
			return
		}
		statusLine, err := reader.ReadString('\n')
		if err != nil {
			serverErr <- err
			return
		}
		_ = sConn.SetReadDeadline(time.Time{})

		noopTag := strings.Fields(strings.TrimSpace(noopLine))[0]
		statusTag := strings.Fields(strings.TrimSpace(statusLine))[0]
		if _, err := fmt.Fprintf(sConn, "%s OK NOOP completed\r\n%s NO status failed\r\n", noopTag, statusTag); err != nil {
			serverErr <- err
			return
		}
		serverErr <- nil
	}()

	client := imapclient.New(cConn, nil)
	defer func() {
		_ = cConn.Close()
		_ = sConn.Close()
		_ = client.Close()
	}()
	if err := client.WaitGreeting(); err != nil {
		t.Fatalf("WaitGreeting: %v", err)
	}

	state := &mailboxState{initialized: true, lastCount: 5, lastUIDNext: 10}
	var woke bool
	err := pollMailboxStatus(
		context.Background(),
		client,
		func() {
			_ = cConn.Close()
			_ = client.Close()
		},
		"INBOX",
		state,
		func(uint32) { woke = true },
		"poll noop",
		"poll status INBOX",
	)
	if err == nil {
		t.Fatal("expected STATUS error, got nil")
	}
	if !strings.Contains(err.Error(), "poll status INBOX") {
		t.Fatalf("expected error wrapped with statusErrLabel, got: %v", err)
	}
	if strings.Contains(err.Error(), "poll noop") {
		t.Fatalf("expected STATUS error without noopErrLabel, got: %v", err)
	}
	if woke {
		t.Fatal("did not expect wakeup on STATUS error")
	}
	if state.lastCount != 5 || state.lastUIDNext != 10 {
		t.Fatalf("expected mailbox state unchanged, got count=%d uidNext=%d", state.lastCount, state.lastUIDNext)
	}
	if srvErr := <-serverErr; srvErr != nil {
		t.Fatalf("fake server error: %v", srvErr)
	}
}

func TestPollMailboxStatusWatchdogTimeoutAndContextCancel(t *testing.T) {
	startHangingServer := func(t *testing.T) (client *imapclient.Client, abort func(), aborted *atomic.Bool, bothReceived <-chan struct{}, cleanup func()) {
		t.Helper()
		cConn, sConn := net.Pipe()
		received := make(chan struct{})
		go func() {
			defer sConn.Close()
			if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
				return
			}
			reader := bufio.NewReader(sConn)
			if _, err := reader.ReadString('\n'); err != nil {
				return
			}
			if _, err := reader.ReadString('\n'); err != nil {
				return
			}
			close(received)
			// Stall without replying until the watchdog aborts the connection.
			_, _ = reader.ReadString('\n')
		}()

		client = imapclient.New(cConn, nil)
		if err := client.WaitGreeting(); err != nil {
			_ = cConn.Close()
			_ = sConn.Close()
			t.Fatalf("WaitGreeting: %v", err)
		}

		aborted = &atomic.Bool{}
		abort = func() {
			aborted.Store(true)
			_ = cConn.Close()
			_ = client.Close()
		}
		cleanup = func() {
			_ = cConn.Close()
			_ = sConn.Close()
			_ = client.Close()
		}
		return client, abort, aborted, received, cleanup
	}

	t.Run("watchdog_timeout", func(t *testing.T) {
		origTimeout := pollCmdTimeout
		pollCmdTimeout = 60 * time.Millisecond
		defer func() { pollCmdTimeout = origTimeout }()

		client, abort, aborted, received, cleanup := startHangingServer(t)
		defer cleanup()

		start := time.Now()
		err := pollMailboxStatus(
			context.Background(),
			client,
			abort,
			"INBOX",
			&mailboxState{},
			nil,
			"poll noop",
			"poll status INBOX",
		)
		elapsed := time.Since(start)
		if err == nil {
			t.Fatal("expected watchdog timeout error, got nil")
		}
		if !strings.Contains(err.Error(), "timed out after") {
			t.Fatalf("expected timeout error, got: %v", err)
		}
		if !aborted.Load() {
			t.Fatal("expected abortConn to be invoked on watchdog timeout")
		}
		if elapsed > 500*time.Millisecond {
			t.Fatalf("pollMailboxStatus took too long to time out: %v", elapsed)
		}
		select {
		case <-received:
		case <-time.After(200 * time.Millisecond):
			t.Fatal("expected both NOOP and STATUS to be sent before timeout")
		}
	})

	t.Run("context_cancel", func(t *testing.T) {
		client, abort, aborted, received, cleanup := startHangingServer(t)
		defer cleanup()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()

		go func() {
			<-received
			cancel()
		}()

		start := time.Now()
		err := pollMailboxStatus(
			ctx,
			client,
			abort,
			"INBOX",
			&mailboxState{},
			nil,
			"poll noop",
			"poll status INBOX",
		)
		elapsed := time.Since(start)
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("expected context.Canceled, got: %v", err)
		}
		if !aborted.Load() {
			t.Fatal("expected abortConn to be invoked on context cancel")
		}
		if elapsed > 500*time.Millisecond {
			t.Fatalf("pollMailboxStatus took too long to cancel: %v", elapsed)
		}
	})
}

type delayedChunk struct {
	deliverAt time.Time
	data      []byte
}

// delayedConn wraps a net.Conn and delays outbound writes by oneWay to simulate
// symmetric network RTT (2 * oneWay) while preserving in-order pipelined writes.
type delayedConn struct {
	net.Conn
	oneWay    time.Duration
	ch        chan delayedChunk
	closed    chan struct{}
	closeOnce sync.Once
	wg        sync.WaitGroup
}

func newDelayedConn(conn net.Conn, oneWay time.Duration) *delayedConn {
	dc := &delayedConn{
		Conn:   conn,
		oneWay: oneWay,
		ch:     make(chan delayedChunk, 64),
		closed: make(chan struct{}),
	}
	dc.wg.Go(func() {
		for {
			select {
			case <-dc.closed:
				return
			case chunk := <-dc.ch:
				wait := time.Until(chunk.deliverAt)
				if wait > 0 {
					timer := time.NewTimer(wait)
					select {
					case <-dc.closed:
						timer.Stop()
						return
					case <-timer.C:
					}
				}
				if _, err := dc.Conn.Write(chunk.data); err != nil {
					return
				}
			}
		}
	})
	return dc
}

func (d *delayedConn) Write(p []byte) (int, error) {
	buf := make([]byte, len(p))
	copy(buf, p)
	chunk := delayedChunk{
		deliverAt: time.Now().Add(d.oneWay),
		data:      buf,
	}
	select {
	case <-d.closed:
		return 0, net.ErrClosed
	case d.ch <- chunk:
		return len(p), nil
	}
}

func (d *delayedConn) Close() error {
	var err error
	d.closeOnce.Do(func() {
		close(d.closed)
		err = d.Conn.Close()
		d.wg.Wait()
	})
	return err
}

func startRTTIMAPServer(b *testing.B, oneWay time.Duration) (client *imapclient.Client, abort func(), closeSrv func()) {
	b.Helper()
	rawClient, rawServer := net.Pipe()
	cConn := newDelayedConn(rawClient, oneWay)
	sConn := newDelayedConn(rawServer, oneWay)

	go func() {
		defer sConn.Close()
		if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
			return
		}
		reader := bufio.NewReader(sConn)
		for {
			line, err := reader.ReadString('\n')
			if err != nil {
				return
			}
			fields := strings.Fields(strings.TrimSpace(line))
			if len(fields) < 2 {
				continue
			}
			tag := fields[0]
			switch strings.ToUpper(fields[1]) {
			case "NOOP":
				if _, err := fmt.Fprintf(sConn, "%s OK NOOP completed\r\n", tag); err != nil {
					return
				}
			case "STATUS":
				if _, err := fmt.Fprintf(sConn, "* STATUS INBOX (MESSAGES 5 UIDNEXT 10)\r\n%s OK STATUS completed\r\n", tag); err != nil {
					return
				}
			default:
				if _, err := fmt.Fprintf(sConn, "%s OK %s completed\r\n", tag, fields[1]); err != nil {
					return
				}
			}
		}
	}()

	client = imapclient.New(cConn, nil)
	if err := client.WaitGreeting(); err != nil {
		_ = cConn.Close()
		_ = sConn.Close()
		b.Fatalf("WaitGreeting: %v", err)
	}

	abort = func() {
		_ = cConn.Close()
		_ = client.Close()
	}
	closeSrv = func() {
		_ = cConn.Close()
		_ = sConn.Close()
		_ = client.Close()
	}
	return client, abort, closeSrv
}

func BenchmarkPollMailboxStatusSimulatedRTT(b *testing.B) {
	const oneWay = 10 * time.Millisecond // 20ms simulated RTT

	b.Run("Sequential", func(b *testing.B) {
		client, abort, closeSrv := startRTTIMAPServer(b, oneWay)
		defer closeSrv()

		state := &mailboxState{}
		for b.Loop() {
			var statusData *goimap.StatusData
			err := runWithWatchdog(context.Background(), pollCmdTimeout, abort, func() error {
				if err := client.Noop().Wait(); err != nil {
					return err
				}
				var stErr error
				statusData, stErr = client.Status("INBOX", &goimap.StatusOptions{
					NumMessages: true,
					UIDNext:     true,
				}).Wait()
				return stErr
			})
			if err != nil {
				b.Fatalf("sequential poll failed: %v", err)
			}
			if statusData != nil {
				state.observe(statusData.NumMessages, statusData.UIDNext)
			}
		}
	})

	b.Run("Pipelined", func(b *testing.B) {
		client, abort, closeSrv := startRTTIMAPServer(b, oneWay)
		defer closeSrv()

		state := &mailboxState{}
		for b.Loop() {
			if err := pollMailboxStatus(
				context.Background(),
				client,
				abort,
				"INBOX",
				state,
				nil,
				"poll noop",
				"poll status INBOX",
			); err != nil {
				b.Fatalf("pipelined poll failed: %v", err)
			}
		}
	})
}

func TestSetupPostGreetingSessionReusesLoginCapabilityCode(t *testing.T) {
	cConn, sConn := net.Pipe()
	serverErr := make(chan error, 1)
	var (
		mu       sync.Mutex
		seenCmds []string
	)

	go func() {
		defer sConn.Close()
		if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
			serverErr <- fmt.Errorf("write greeting: %w", err)
			return
		}
		reader := bufio.NewReader(sConn)
		for {
			line, err := reader.ReadString('\n')
			if err != nil {
				serverErr <- nil
				return
			}
			fields := strings.Fields(strings.TrimSpace(line))
			if len(fields) < 2 {
				continue
			}
			tag := fields[0]
			cmd := strings.ToUpper(fields[1])
			mu.Lock()
			seenCmds = append(seenCmds, cmd)
			mu.Unlock()

			switch cmd {
			case "LOGIN":
				if _, err := fmt.Fprintf(sConn, "%s OK [CAPABILITY IMAP4rev1 IDLE] Logged in\r\n", tag); err != nil {
					serverErr <- fmt.Errorf("write LOGIN response: %w", err)
					return
				}
			case "EXAMINE":
				if _, err := fmt.Fprintf(sConn, "* 7 EXISTS\r\n* OK [UIDNEXT 42] Predicted next UID\r\n%s OK [READ-ONLY] EXAMINE completed\r\n", tag); err != nil {
					serverErr <- fmt.Errorf("write EXAMINE response: %w", err)
					return
				}
			default:
				serverErr <- fmt.Errorf("unexpected command %q on wire", cmd)
				return
			}
		}
	}()

	client := imapclient.New(cConn, nil)
	defer func() {
		_ = cConn.Close()
		_ = sConn.Close()
		_ = client.Close()
	}()
	if err := client.WaitGreeting(); err != nil {
		t.Fatalf("WaitGreeting: %v", err)
	}

	abort := func() {
		_ = cConn.Close()
		_ = client.Close()
	}

	state := &mailboxState{initialized: true, lastCount: 5, lastUIDNext: 10}
	var wakeups []uint32
	connected, hasIdle, err := setupPostGreetingSession(
		context.Background(),
		client,
		abort,
		"acc-test",
		AccountSpec{Host: "imap.example.com", Username: "alice", Password: "secret"},
		"INBOX",
		state,
		func(uid uint32) { wakeups = append(wakeups, uid) },
	)
	if err != nil {
		t.Fatalf("setupPostGreetingSession returned unexpected error: %v", err)
	}
	if !connected {
		t.Fatal("expected connected=true")
	}
	if !hasIdle {
		t.Fatal("expected hasIdle=true from LOGIN [CAPABILITY IMAP4rev1 IDLE]")
	}
	if state.lastCount != 7 || state.lastUIDNext != 42 {
		t.Fatalf("expected state (count=7, uidNext=42), got (count=%d, uidNext=%d)", state.lastCount, state.lastUIDNext)
	}
	if len(wakeups) != 1 || wakeups[0] != 42 {
		t.Fatalf("expected single reconnect wakeup with uid=42, got %v", wakeups)
	}

	_ = cConn.Close()
	if srvErr := <-serverErr; srvErr != nil {
		t.Fatalf("fake server failed: %v", srvErr)
	}

	mu.Lock()
	gotCmds := append([]string(nil), seenCmds...)
	mu.Unlock()
	if len(gotCmds) != 2 || gotCmds[0] != "LOGIN" || gotCmds[1] != "EXAMINE" {
		t.Fatalf("expected wire commands [LOGIN EXAMINE] with 0 CAPABILITY commands, got %v", gotCmds)
	}
}

func TestSetupPostGreetingSessionExaminesBeforeCapabilityRefresh(t *testing.T) {
	cConn, sConn := net.Pipe()
	serverErr := make(chan error, 1)
	wakeupFired := make(chan uint32, 1)
	capReplySent := make(chan struct{})

	var (
		mu       sync.Mutex
		writeMu  sync.Mutex
		capCount int
		seenCmds []string
	)
	writeServer := func(format string, args ...any) error {
		writeMu.Lock()
		defer writeMu.Unlock()
		_, err := fmt.Fprintf(sConn, format, args...)
		return err
	}

	go func() {
		defer sConn.Close()
		if err := writeServer("* OK [CAPABILITY IMAP4rev1] fake ready\r\n"); err != nil {
			serverErr <- fmt.Errorf("write greeting: %w", err)
			return
		}
		reader := bufio.NewReader(sConn)
		var capWG sync.WaitGroup
		defer capWG.Wait()

		for {
			line, err := reader.ReadString('\n')
			if err != nil {
				serverErr <- nil
				return
			}
			fields := strings.Fields(strings.TrimSpace(line))
			if len(fields) < 2 {
				continue
			}
			tag := fields[0]
			cmd := strings.ToUpper(fields[1])
			mu.Lock()
			seenCmds = append(seenCmds, cmd)
			if cmd == "CAPABILITY" {
				capCount++
			}
			mu.Unlock()

			switch cmd {
			case "LOGIN":
				// QQ Mail pattern: LOGIN OK without [CAPABILITY ...] response code.
				if err := writeServer("%s OK Logged in\r\n", tag); err != nil {
					serverErr <- fmt.Errorf("write LOGIN response: %w", err)
					return
				}
			case "EXAMINE":
				// Reply immediately to EXAMINE while CAPABILITY is still held.
				if err := writeServer("* 7 EXISTS\r\n* OK [UIDNEXT 42] Predicted next UID\r\n%s OK [READ-ONLY] EXAMINE completed\r\n", tag); err != nil {
					serverErr <- fmt.Errorf("write EXAMINE response: %w", err)
					return
				}
			case "CAPABILITY":
				// Hold the CAPABILITY response until after EXAMINE's missed-mail wakeup
				// has already fired, proving EXAMINE and fireWakeup do not wait on CAPABILITY.
				capTag := tag
				capWG.Go(func() {
					select {
					case <-wakeupFired:
					case <-time.After(2 * time.Second):
						return
					}
					if err := writeServer("* CAPABILITY IMAP4rev1 IDLE\r\n%s OK CAPABILITY completed\r\n", capTag); err == nil {
						close(capReplySent)
					}
				})
			default:
				serverErr <- fmt.Errorf("unexpected command %q on wire", cmd)
				return
			}
		}
	}()

	client := imapclient.New(cConn, nil)
	defer func() {
		_ = cConn.Close()
		_ = sConn.Close()
		_ = client.Close()
	}()
	if err := client.WaitGreeting(); err != nil {
		t.Fatalf("WaitGreeting: %v", err)
	}

	abort := func() {
		_ = cConn.Close()
		_ = client.Close()
	}

	state := &mailboxState{initialized: true, lastCount: 5, lastUIDNext: 10}
	var wokeBeforeCapReply atomic.Bool
	connected, hasIdle, err := setupPostGreetingSession(
		context.Background(),
		client,
		abort,
		"acc-qq",
		AccountSpec{Host: "imap.qq.com", Username: "alice", Password: "secret"},
		"INBOX",
		state,
		func(uid uint32) {
			select {
			case <-capReplySent:
				wokeBeforeCapReply.Store(false)
			default:
				wokeBeforeCapReply.Store(true)
			}
			select {
			case wakeupFired <- uid:
			default:
			}
		},
	)
	if err != nil {
		t.Fatalf("setupPostGreetingSession returned unexpected error: %v", err)
	}
	if !connected {
		t.Fatal("expected connected=true")
	}
	if !hasIdle {
		t.Fatal("expected hasIdle=true from go-imap/v2 background CAPABILITY refresh")
	}
	if !wokeBeforeCapReply.Load() {
		t.Fatal("expected missed-mail wakeup to fire before CAPABILITY response completed")
	}
	if state.lastCount != 7 || state.lastUIDNext != 42 {
		t.Fatalf("expected state (count=7, uidNext=42), got (count=%d, uidNext=%d)", state.lastCount, state.lastUIDNext)
	}

	_ = cConn.Close()
	if srvErr := <-serverErr; srvErr != nil {
		t.Fatalf("fake server failed: %v", srvErr)
	}

	mu.Lock()
	gotCapCount := capCount
	gotCmds := append([]string(nil), seenCmds...)
	mu.Unlock()
	if gotCapCount != 1 {
		t.Fatalf("expected exactly 1 CAPABILITY command on wire, got %d (cmds=%v)", gotCapCount, gotCmds)
	}
}

func TestSetupPostGreetingSessionCapabilityFallbacks(t *testing.T) {
	t.Run("login_without_idle", func(t *testing.T) {
		cConn, sConn := net.Pipe()
		serverErr := make(chan error, 1)
		var (
			mu       sync.Mutex
			seenCmds []string
		)

		go func() {
			defer sConn.Close()
			if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
				serverErr <- err
				return
			}
			reader := bufio.NewReader(sConn)
			for {
				line, err := reader.ReadString('\n')
				if err != nil {
					serverErr <- nil
					return
				}
				fields := strings.Fields(strings.TrimSpace(line))
				if len(fields) < 2 {
					continue
				}
				tag := fields[0]
				cmd := strings.ToUpper(fields[1])
				mu.Lock()
				seenCmds = append(seenCmds, cmd)
				mu.Unlock()

				switch cmd {
				case "LOGIN":
					if _, err := fmt.Fprintf(sConn, "%s OK [CAPABILITY IMAP4rev1] Logged in\r\n", tag); err != nil {
						serverErr <- err
						return
					}
				case "EXAMINE":
					if _, err := fmt.Fprintf(sConn, "* 3 EXISTS\r\n* OK [UIDNEXT 10] Predicted next UID\r\n%s OK [READ-ONLY] EXAMINE completed\r\n", tag); err != nil {
						serverErr <- err
						return
					}
				default:
					serverErr <- fmt.Errorf("unexpected command %q", cmd)
					return
				}
			}
		}()

		client := imapclient.New(cConn, nil)
		defer func() {
			_ = cConn.Close()
			_ = sConn.Close()
			_ = client.Close()
		}()
		if err := client.WaitGreeting(); err != nil {
			t.Fatalf("WaitGreeting: %v", err)
		}

		connected, hasIdle, err := setupPostGreetingSession(
			context.Background(),
			client,
			func() { _ = cConn.Close(); _ = client.Close() },
			"acc-no-idle",
			AccountSpec{Host: "imap.example.com", Username: "alice", Password: "secret"},
			"INBOX",
			&mailboxState{},
			nil,
		)
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
		if !connected {
			t.Fatal("expected connected=true")
		}
		if hasIdle {
			t.Fatal("expected hasIdle=false when LOGIN capabilities omit IDLE")
		}

		_ = cConn.Close()
		if srvErr := <-serverErr; srvErr != nil {
			t.Fatalf("fake server failed: %v", srvErr)
		}
		mu.Lock()
		gotCmds := append([]string(nil), seenCmds...)
		mu.Unlock()
		if len(gotCmds) != 2 || gotCmds[0] != "LOGIN" || gotCmds[1] != "EXAMINE" {
			t.Fatalf("expected [LOGIN EXAMINE], got %v", gotCmds)
		}
	})

	t.Run("capability_command_failed", func(t *testing.T) {
		cConn, sConn := net.Pipe()
		serverErr := make(chan error, 1)
		var capCount atomic.Int32

		go func() {
			defer sConn.Close()
			if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
				serverErr <- err
				return
			}
			reader := bufio.NewReader(sConn)
			for {
				line, err := reader.ReadString('\n')
				if err != nil {
					serverErr <- nil
					return
				}
				fields := strings.Fields(strings.TrimSpace(line))
				if len(fields) < 2 {
					continue
				}
				tag := fields[0]
				switch strings.ToUpper(fields[1]) {
				case "LOGIN":
					if _, err := fmt.Fprintf(sConn, "%s OK Logged in\r\n", tag); err != nil {
						serverErr <- err
						return
					}
				case "EXAMINE":
					if _, err := fmt.Fprintf(sConn, "* 3 EXISTS\r\n* OK [UIDNEXT 10] Predicted next UID\r\n%s OK [READ-ONLY] EXAMINE completed\r\n", tag); err != nil {
						serverErr <- err
						return
					}
				case "CAPABILITY":
					capCount.Add(1)
					if _, err := fmt.Fprintf(sConn, "%s NO capability failed\r\n", tag); err != nil {
						serverErr <- err
						return
					}
				default:
					serverErr <- fmt.Errorf("unexpected command %q", fields[1])
					return
				}
			}
		}()

		client := imapclient.New(cConn, nil)
		defer func() {
			_ = cConn.Close()
			_ = sConn.Close()
			_ = client.Close()
		}()
		if err := client.WaitGreeting(); err != nil {
			t.Fatalf("WaitGreeting: %v", err)
		}

		connected, hasIdle, err := setupPostGreetingSession(
			context.Background(),
			client,
			func() { _ = cConn.Close(); _ = client.Close() },
			"acc-cap-fail",
			AccountSpec{Host: "imap.example.com", Username: "alice", Password: "secret"},
			"INBOX",
			&mailboxState{},
			nil,
		)
		if err != nil {
			t.Fatalf("expected nil error on CAPABILITY NO fallback, got: %v", err)
		}
		if !connected {
			t.Fatal("expected connected=true")
		}
		if hasIdle {
			t.Fatal("expected hasIdle=false when CAPABILITY fails")
		}
		if got := capCount.Load(); got != 1 {
			t.Fatalf("expected 1 CAPABILITY command, got %d", got)
		}

		_ = cConn.Close()
		if srvErr := <-serverErr; srvErr != nil {
			t.Fatalf("fake server failed: %v", srvErr)
		}
	})

	startStalledCapServer := func(t *testing.T) (client *imapclient.Client, abort func(), aborted *atomic.Bool, capReceived <-chan struct{}, cleanup func()) {
		t.Helper()
		cConn, sConn := net.Pipe()
		capRecv := make(chan struct{})
		var capOnce sync.Once
		go func() {
			defer sConn.Close()
			if _, err := sConn.Write([]byte("* OK [CAPABILITY IMAP4rev1] fake ready\r\n")); err != nil {
				return
			}
			reader := bufio.NewReader(sConn)
			for {
				line, err := reader.ReadString('\n')
				if err != nil {
					return
				}
				fields := strings.Fields(strings.TrimSpace(line))
				if len(fields) < 2 {
					continue
				}
				tag := fields[0]
				switch strings.ToUpper(fields[1]) {
				case "LOGIN":
					if _, err := fmt.Fprintf(sConn, "%s OK Logged in\r\n", tag); err != nil {
						return
					}
				case "EXAMINE":
					if _, err := fmt.Fprintf(sConn, "* 3 EXISTS\r\n* OK [UIDNEXT 10] Predicted next UID\r\n%s OK [READ-ONLY] EXAMINE completed\r\n", tag); err != nil {
						return
					}
				case "CAPABILITY":
					capOnce.Do(func() { close(capRecv) })
					// Stall without replying until watchdog aborts the connection.
				}
			}
		}()

		client = imapclient.New(cConn, nil)
		if err := client.WaitGreeting(); err != nil {
			_ = cConn.Close()
			_ = sConn.Close()
			t.Fatalf("WaitGreeting: %v", err)
		}

		aborted = &atomic.Bool{}
		abort = func() {
			aborted.Store(true)
			_ = cConn.Close()
			_ = client.Close()
		}
		cleanup = func() {
			_ = cConn.Close()
			_ = sConn.Close()
			_ = client.Close()
		}
		return client, abort, aborted, capRecv, cleanup
	}

	t.Run("capability_watchdog_timeout", func(t *testing.T) {
		origTimeout := setupStepTimeout
		setupStepTimeout = 60 * time.Millisecond
		defer func() { setupStepTimeout = origTimeout }()

		client, abort, aborted, capRecv, cleanup := startStalledCapServer(t)
		defer cleanup()

		start := time.Now()
		connected, hasIdle, err := setupPostGreetingSession(
			context.Background(),
			client,
			abort,
			"acc-cap-timeout",
			AccountSpec{Host: "imap.example.com", Username: "alice", Password: "secret"},
			"INBOX",
			&mailboxState{},
			nil,
		)
		elapsed := time.Since(start)
		if err == nil || !strings.Contains(err.Error(), "timed out after") {
			t.Fatalf("expected watchdog timeout error, got: %v", err)
		}
		if !connected {
			t.Fatal("expected connected=true after EXAMINE succeeded")
		}
		if hasIdle {
			t.Fatal("expected hasIdle=false on watchdog timeout")
		}
		if !aborted.Load() {
			t.Fatal("expected abortConn to be invoked on watchdog timeout")
		}
		if elapsed > 500*time.Millisecond {
			t.Fatalf("setupPostGreetingSession took too long to time out: %v", elapsed)
		}
		select {
		case <-capRecv:
		case <-time.After(200 * time.Millisecond):
			t.Fatal("expected background CAPABILITY command to be sent before timeout")
		}
	})

	t.Run("capability_context_cancel", func(t *testing.T) {
		client, abort, aborted, capRecv, cleanup := startStalledCapServer(t)
		defer cleanup()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		examineDone := make(chan struct{})
		go func() {
			<-examineDone
			<-capRecv
			cancel()
		}()

		start := time.Now()
		connected, hasIdle, err := setupPostGreetingSession(
			ctx,
			client,
			abort,
			"acc-cap-cancel",
			AccountSpec{Host: "imap.example.com", Username: "alice", Password: "secret"},
			"INBOX",
			&mailboxState{initialized: true, lastCount: 1, lastUIDNext: 5},
			func(uint32) { close(examineDone) },
		)
		elapsed := time.Since(start)
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("expected context.Canceled, got: %v", err)
		}
		if !connected {
			t.Fatal("expected connected=true after EXAMINE succeeded")
		}
		if hasIdle {
			t.Fatal("expected hasIdle=false on context cancel")
		}
		if !aborted.Load() {
			t.Fatal("expected abortConn to be invoked on context cancel")
		}
		if elapsed > 500*time.Millisecond {
			t.Fatalf("setupPostGreetingSession took too long to cancel: %v", elapsed)
		}
	})
}

func TestResolveIdleRefresh(t *testing.T) {
	if defaultIdleRefresh != 10*time.Minute {
		t.Fatalf("defaultIdleRefresh = %v, want 10m", defaultIdleRefresh)
	}
	if defaultShortIdleRefresh != 30*time.Second {
		t.Fatalf("defaultShortIdleRefresh = %v, want 30s", defaultShortIdleRefresh)
	}

	t.Run("default_host_aware_intervals", func(t *testing.T) {
		w := IDLEWatcher{}
		shortHosts := []string{
			"imap.qq.com",
			"imap.exmail.qq.com",
			"imap.foxmail.com",
			"IMAP.QQ.COM",
			" imap.exmail.qq.com. ",
			"qq.com",
			"foxmail.com",
		}
		for _, host := range shortHosts {
			if got := w.resolveIdleRefresh(host); got != 30*time.Second {
				t.Errorf("resolveIdleRefresh(%q) = %v, want 30s", host, got)
			}
		}

		standardHosts := []string{
			"imap.gmail.com",
			"imap.fastmail.com",
			"outlook.office365.com",
			"notqq.com",
			"myfoxmail.com",
			"",
		}
		for _, host := range standardHosts {
			if got := w.resolveIdleRefresh(host); got != 10*time.Minute {
				t.Errorf("resolveIdleRefresh(%q) = %v, want 10m", host, got)
			}
		}
	})

	t.Run("custom_short_idle_hosts_and_intervals", func(t *testing.T) {
		w := IDLEWatcher{
			IdleRefresh:      12 * time.Minute,
			ShortIdleRefresh: 20 * time.Second,
			ShortIdleHosts:   []string{"mail.custom.example", "*.corp.local"},
		}
		cases := []struct {
			host string
			want time.Duration
		}{
			{"imap.qq.com", 20 * time.Second},
			{"imap.exmail.qq.com", 20 * time.Second},
			{"imap.foxmail.com", 20 * time.Second},
			{"mail.custom.example", 20 * time.Second},
			{"imap.corp.local", 20 * time.Second},
			{"imap.gmail.com", 12 * time.Minute},
			{"imap.fastmail.com", 12 * time.Minute},
		}
		for _, tc := range cases {
			if got := w.resolveIdleRefresh(tc.host); got != tc.want {
				t.Errorf("resolveIdleRefresh(%q) = %v, want %v", tc.host, got, tc.want)
			}
		}
	})

	t.Run("custom_short_hosts_with_default_intervals", func(t *testing.T) {
		w := IDLEWatcher{
			ShortIdleHosts: []string{"custom.nonpush.example"},
		}
		if got := w.resolveIdleRefresh("imap.custom.nonpush.example"); got != 30*time.Second {
			t.Fatalf("resolveIdleRefresh(custom) = %v, want 30s", got)
		}
		if got := w.resolveIdleRefresh("imap.qq.com"); got != 30*time.Second {
			t.Fatalf("resolveIdleRefresh(imap.qq.com) = %v, want 30s", got)
		}
		if got := w.resolveIdleRefresh("imap.gmail.com"); got != 10*time.Minute {
			t.Fatalf("resolveIdleRefresh(imap.gmail.com) = %v, want 10m", got)
		}
	})

	t.Run("explicit_idle_refresh_without_short_overrides_preserved", func(t *testing.T) {
		w := IDLEWatcher{IdleRefresh: 45 * time.Second}
		for _, host := range []string{"imap.gmail.com", "imap.qq.com", "imap.foxmail.com"} {
			if got := w.resolveIdleRefresh(host); got != 45*time.Second {
				t.Errorf("explicit IdleRefresh: resolveIdleRefresh(%q) = %v, want 45s", host, got)
			}
		}
	})

	t.Run("watch_passes_resolved_interval_to_session", func(t *testing.T) {
		for _, tc := range []struct {
			host string
			want time.Duration
		}{
			{"imap.qq.com", 30 * time.Second},
			{"imap.gmail.com", 10 * time.Minute},
		} {
			ctx, cancel := context.WithCancel(context.Background())
			var gotInterval time.Duration
			w := IDLEWatcher{
				sessionFunc: func(
					_ context.Context,
					_ AccountSpec,
					_ string,
					_ int,
					refreshInterval time.Duration,
					_ time.Duration,
					_ *mailboxState,
					_ WakeupHandler,
				) (bool, error) {
					gotInterval = refreshInterval
					cancel()
					return true, context.Canceled
				},
			}
			if err := w.Watch(ctx, AccountSpec{AccountID: "acc", Host: tc.host, TLSMode: "tls"}, nil); err != nil {
				t.Fatalf("Watch(%s): %v", tc.host, err)
			}
			if gotInterval != tc.want {
				t.Errorf("Watch(%s) passed refreshInterval=%v, want %v", tc.host, gotInterval, tc.want)
			}
		}
	})
}

func TestIdleRefreshSteadyStateReduction(t *testing.T) {
	// Scale real intervals by 1/1200 (10m -> 500ms, 30s -> 25ms) over a fixed 520ms window
	// using deterministic midpoint jitter (r=0.5 => 0.875*interval, matching the 525s vs 26.25s mean).
	const (
		scale  = 1200
		window = 520 * time.Millisecond
	)

	w := IDLEWatcher{
		RandFloat64: func() float64 { return 0.5 },
	}

	if ratio := defaultIdleRefresh / defaultShortIdleRefresh; ratio != 20 {
		t.Fatalf("expected 20x ratio between defaultIdleRefresh (%v) and defaultShortIdleRefresh (%v), got %dx",
			defaultIdleRefresh, defaultShortIdleRefresh, ratio)
	}

	measure := func(refreshInterval time.Duration) (cycles int, totalCmds int) {
		client, abort, getEvents, closeSrv := startPipeIMAPServer(t)
		defer closeSrv()

		ctx, cancel := context.WithTimeout(context.Background(), window)
		defer cancel()

		updates := make(chan uint32, 4)
		state := &mailboxState{}
		_, _ = w.runIdleLoop(ctx, client, abort, "INBOX", refreshInterval, updates, state, func(uint32) {})

		for _, ev := range getEvents() {
			totalCmds++
			// Count refresh cycles via STATUS (sent once per refresh after DONE+NOOP,
			// excluding the final graceful-shutdown DONE on ctx.Done()).
			if ev.cmd == "STATUS" {
				cycles++
			}
		}
		return cycles, totalCmds
	}

	var (
		beforeStdCycles, beforeStdCmds int
		afterStdCycles, afterStdCmds   int
		afterQQCycles, afterQQCmds     int
		wg                             sync.WaitGroup
	)
	wg.Go(func() {
		beforeStdCycles, beforeStdCmds = measure(defaultShortIdleRefresh / scale)
	})
	wg.Go(func() {
		afterStdCycles, afterStdCmds = measure(w.resolveIdleRefresh("imap.gmail.com") / scale)
	})
	wg.Go(func() {
		afterQQCycles, afterQQCmds = measure(w.resolveIdleRefresh("imap.qq.com") / scale)
	})
	wg.Wait()

	t.Logf("steady-state scaled window=%v (1/%dx): before(30s global)=%d cycles/%d cmds, after(gmail 10m)=%d cycles/%d cmds, after(qq 30s)=%d cycles/%d cmds",
		window, scale, beforeStdCycles, beforeStdCmds, afterStdCycles, afterStdCmds, afterQQCycles, afterQQCmds)

	if afterStdCycles != 1 {
		t.Fatalf("expected standard host (imap.gmail.com) to perform 1 refresh cycle in %v, got %d (cmds=%d)",
			window, afterStdCycles, afterStdCmds)
	}
	if beforeStdCycles < 15 {
		t.Fatalf("expected before (30s global) to perform >=15 refresh cycles in %v, got %d (cmds=%d)",
			window, beforeStdCycles, beforeStdCmds)
	}
	if afterQQCycles < 15 {
		t.Fatalf("expected QQ Mail (imap.qq.com) to stay at 30s rate (>=15 refresh cycles in %v), got %d (cmds=%d)",
			window, afterQQCycles, afterQQCmds)
	}
	if beforeStdCmds/afterStdCmds < 10 {
		t.Fatalf("expected major command reduction for standard host: before=%d cmds, after=%d cmds",
			beforeStdCmds, afterStdCmds)
	}
}

func TestRunSessionStartTLSMidHandshakeCancellation(t *testing.T) {
	tunnelEstablished := make(chan struct{})
	serverClosed := make(chan struct{})

	proxyAddr, _ := startMockSOCKS5Proxy(t, nil, "", func(conn net.Conn, _ string) {
		close(tunnelEstablished)
		defer close(serverClosed)
		// Stall indefinitely before sending IMAP greeting / STARTTLS response.
		_, _ = io.Copy(io.Discard, conn)
	})

	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		"starttls.stall.example": {netip.MustParseAddr("93.184.216.34")},
	})

	w := IDLEWatcher{
		Proxy: ProxyConfig{
			ProxyURL: "socks5h://" + proxyAddr,
			Resolver: resolver,
		},
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	go func() {
		<-tunnelEstablished
		time.Sleep(15 * time.Millisecond)
		cancel()
	}()

	start := time.Now()
	connected, err := w.runSession(
		ctx,
		AccountSpec{
			AccountID: "acc-starttls-cancel",
			Host:      "starttls.stall.example",
			Port:      143,
			TLSMode:   "starttls",
			Username:  "alice",
			Password:  "secret",
		},
		"INBOX",
		143,
		time.Minute,
		time.Minute,
		&mailboxState{},
		nil,
	)
	elapsed := time.Since(start)
	if connected {
		t.Fatal("expected connected=false on canceled STARTTLS handshake")
	}
	if !errors.Is(err, context.Canceled) {
		t.Fatalf("expected context.Canceled from STARTTLS handshake, got %v", err)
	}
	if elapsed >= 100*time.Millisecond {
		t.Fatalf("expected STARTTLS cancellation in <100ms, took %v", elapsed)
	}

	select {
	case <-serverClosed:
	case <-time.After(500 * time.Millisecond):
		t.Fatal("expected underlying STARTTLS socket to close promptly on cancellation")
	}
}

func generateSelfSignedCert(tb testing.TB, host string) (tls.Certificate, *x509.CertPool) {
	tb.Helper()
	priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		tb.Fatalf("generate key: %v", err)
	}
	tmpl := &x509.Certificate{
		SerialNumber: big.NewInt(1),
		Subject:      pkix.Name{CommonName: host},
		DNSNames:     []string{host},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &priv.PublicKey, priv)
	if err != nil {
		tb.Fatalf("create cert: %v", err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		tb.Fatalf("parse cert: %v", err)
	}
	pool := x509.NewCertPool()
	pool.AddCert(cert)
	return tls.Certificate{
		Certificate: [][]byte{der},
		PrivateKey:  priv,
	}, pool
}

func TestWatchProxiedBlackholedPrimaryConnectsWithoutBackoff(t *testing.T) {
	const imapHost = "imap.failover.example"
	blackV4 := netip.MustParseAddr("93.184.216.1")
	healthyV6 := netip.MustParseAddr("2606:4700:4700::1111")

	serverCert, rootPool := generateSelfSignedCert(t, imapHost)
	resolver := newMockDNSResolver(t, map[string][]netip.Addr{
		imapHost: {blackV4, healthyV6},
	})

	var (
		gotSNI        atomic.Value
		idleEntered   = make(chan struct{})
		idleOnce      sync.Once
		sessionStarts atomic.Int32
	)

	proxyAddr, stats := startMockSOCKS5Proxy(t, map[string]bool{blackV4.String(): true}, "", func(conn net.Conn, _ string) {
		sessionStarts.Add(1)
		tlsConn := tls.Server(conn, &tls.Config{
			Certificates: []tls.Certificate{serverCert},
			MinVersion:   tls.VersionTLS12,
		})
		if err := tlsConn.Handshake(); err != nil {
			return
		}
		gotSNI.Store(tlsConn.ConnectionState().ServerName)

		rw := bufio.NewReadWriter(bufio.NewReader(tlsConn), bufio.NewWriter(tlsConn))
		_, _ = rw.WriteString("* OK [CAPABILITY IMAP4rev1 IDLE] ready\r\n")
		_ = rw.Flush()

		for {
			line, err := rw.ReadString('\n')
			if err != nil {
				return
			}
			fields := strings.Fields(line)
			if len(fields) < 2 {
				continue
			}
			tag := fields[0]
			cmd := strings.ToUpper(fields[1])
			switch cmd {
			case "LOGIN":
				_, _ = rw.WriteString(tag + " OK [CAPABILITY IMAP4rev1 IDLE] logged in\r\n")
			case "EXAMINE", "SELECT":
				_, _ = rw.WriteString("* 1 EXISTS\r\n* OK [UIDNEXT 10] ok\r\n" + tag + " OK [READ-ONLY] examined\r\n")
			case "CAPABILITY":
				_, _ = rw.WriteString("* CAPABILITY IMAP4rev1 IDLE\r\n" + tag + " OK cap\r\n")
			case "IDLE":
				_, _ = rw.WriteString("+ idling\r\n")
				_ = rw.Flush()
				idleOnce.Do(func() { close(idleEntered) })
				// Wait for DONE or connection close.
				for {
					doneLine, err := rw.ReadString('\n')
					if err != nil {
						return
					}
					if strings.EqualFold(strings.TrimSpace(doneLine), "DONE") {
						_, _ = rw.WriteString(tag + " OK idle done\r\n")
						_ = rw.Flush()
						break
					}
				}
				continue
			default:
				_, _ = rw.WriteString(tag + " OK ok\r\n")
			}
			_ = rw.Flush()
		}
	})

	w := IDLEWatcher{
		InitialBackoff: 10 * time.Second,
		MaxBackoff:     10 * time.Second,
		Proxy: ProxyConfig{
			ProxyURL: "socks5h://" + proxyAddr,
			Resolver: resolver,
		},
		tlsRootCAs: rootPool,
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	watchDone := make(chan error, 1)
	start := time.Now()
	go func() {
		watchDone <- w.Watch(ctx, AccountSpec{
			AccountID: "acc-failover",
			Host:      imapHost,
			Port:      993,
			TLSMode:   "tls",
			Username:  "alice",
			Password:  "secret",
		}, nil)
	}()

	select {
	case <-idleEntered:
	case <-time.After(2 * time.Second):
		cancel()
		t.Fatal("timed out waiting for IDLEWatcher.Watch to connect and enter IDLE")
	}
	connectElapsed := time.Since(start)
	cancel()

	select {
	case err := <-watchDone:
		if err != nil {
			t.Fatalf("Watch returned error: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("Watch did not exit promptly after context cancel")
	}

	if connectElapsed >= time.Second {
		t.Fatalf("expected failover + TLS + IDLE in <1s without backoff, took %v", connectElapsed)
	}
	if sni, _ := gotSNI.Load().(string); sni != imapHost {
		t.Fatalf("TLS ServerName = %q, want %q", sni, imapHost)
	}
	if got := sessionStarts.Load(); got != 1 {
		t.Fatalf("expected exactly 1 IMAP session without reconnect backoff, got %d", got)
	}
	attempts := stats.snapshotAttempts()
	if len(attempts) < 2 || attempts[0] != blackV4.String() || attempts[1] != healthyV6.String() {
		t.Fatalf("unexpected proxy failover attempts: got %v, want [%s %s]", attempts, blackV4, healthyV6)
	}
}

func TestManagerSyncUserUnchangedRLockFastPath(t *testing.T) {
	ctx := t.Context()

	tw := &trackingWatcher{}
	mgr := NewManager(tw)

	specs := []AccountSpec{
		{AccountID: "acc-1", Host: "imap1.example.com", Port: 993, TLSMode: "tls", Username: "u1", Password: "p1", Mailbox: "INBOX"},
		{AccountID: "acc-2", Host: "imap2.example.com", Port: 993, TLSMode: "tls", Username: "u2", Password: "p2", Mailbox: "INBOX"},
	}

	mgr.SyncUser(ctx, "alice", specs, nil)
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) && tw.active.Load() != 2 {
		time.Sleep(5 * time.Millisecond)
	}
	if got := tw.starts.Load(); got != 2 {
		t.Fatalf("expected 2 initial starts, got %d", got)
	}

	// Hold mgr.mu.RLock() while calling SyncUser with identical specs.
	// If syncUser attempted mgr.mu.Lock(), this would deadlock.
	mgr.mu.RLock()
	done := make(chan struct{}, 1)
	go func() {
		mgr.SyncUser(ctx, "alice", specs, nil)
		done <- struct{}{}
	}()

	select {
	case <-done:
	case <-time.After(time.Second):
		mgr.mu.RUnlock()
		t.Fatal("unchanged Manager.SyncUser blocked on m.mu.Lock() while m.mu.RLock() was held")
	}
	mgr.mu.RUnlock()

	if got := tw.starts.Load(); got != 2 {
		t.Fatalf("expected no watcher restarts on unchanged sync (starts=2), got %d", got)
	}
	if got := mgr.ActiveCount("alice"); got != 2 {
		t.Fatalf("expected 2 active watchers, got %d", got)
	}

	// Empty sync for unknown user must also stay on RLock fast path without creating an entry.
	mgr.mu.RLock()
	emptyDone := make(chan struct{}, 1)
	go func() {
		mgr.SyncUser(ctx, "bob", nil, nil)
		emptyDone <- struct{}{}
	}()
	select {
	case <-emptyDone:
	case <-time.After(time.Second):
		mgr.mu.RUnlock()
		t.Fatal("empty Manager.SyncUser for unknown user blocked on m.mu.Lock() while m.mu.RLock() was held")
	}
	_, bobExists := mgr.watchers["bob"]
	mgr.mu.RUnlock()
	if bobExists {
		t.Fatal("empty Manager.SyncUser for unknown user must not create a watchers map entry")
	}

	// Real change still restarts only the modified account.
	updated := []AccountSpec{
		specs[0],
		{AccountID: "acc-2", Host: "imap2.example.com", Port: 993, TLSMode: "tls", Username: "u2", Password: "p2-new", Mailbox: "INBOX"},
	}
	mgr.SyncUser(ctx, "alice", updated, nil)
	deadline = time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) && (tw.starts.Load() != 3 || tw.active.Load() != 2) {
		time.Sleep(5 * time.Millisecond)
	}
	if got := tw.starts.Load(); got != 3 {
		t.Fatalf("expected modified account to restart (starts=3), got %d", got)
	}
}

func BenchmarkManagerSyncUserIdempotent(b *testing.B) {
	ctx := b.Context()
	tw := &trackingWatcher{}
	mgr := NewManager(tw)

	specs := []AccountSpec{
		{AccountID: "acc-1", Host: "imap1.example.com", Port: 993, TLSMode: "tls", Username: "u1", Password: "p1", Mailbox: "INBOX"},
		{AccountID: "acc-2", Host: "imap2.example.com", Port: 993, TLSMode: "tls", Username: "u2", Password: "p2", Mailbox: "INBOX"},
		{AccountID: "acc-3", Host: "imap3.example.com", Port: 993, TLSMode: "tls", Username: "u3", Password: "p3", Mailbox: "INBOX"},
		{AccountID: "acc-4", Host: "imap4.example.com", Port: 993, TLSMode: "tls", Username: "u4", Password: "p4", Mailbox: "INBOX"},
	}

	mgr.SyncUser(ctx, "alice", specs, nil)
	defer mgr.StopAll()

	b.ReportAllocs()
	for b.Loop() {
		mgr.SyncUser(ctx, "alice", specs, nil)
	}
}
