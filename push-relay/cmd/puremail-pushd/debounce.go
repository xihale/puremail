// SPDX-License-Identifier: AGPL-3.0-only
package main

import (
	"sync"
	"time"
)

const (
	// maxDebouncePrunePerCall caps expired-entry cleanup per Allow call so
	// dispatchWakeup performs strictly O(1) work regardless of active account count.
	maxDebouncePrunePerCall = 8
	debounceQueueCompactMin = 64
)

type debounceExpiryEntry struct {
	userID    string
	accountID string
	ts        time.Time
}

// wakeupDebounceTracker tracks transient per-(userID, accountID) wakeup debounce
// timestamps under its own lock, keeping wakeup bursts and per-user cleanup
// decoupled from relayServer.mu.
type wakeupDebounceTracker struct {
	mu      sync.RWMutex
	entries map[string]map[string]time.Time
	queue   []debounceExpiryEntry
	head    int
}

func newWakeupDebounceTracker() *wakeupDebounceTracker {
	return &wakeupDebounceTracker{
		entries: make(map[string]map[string]time.Time),
	}
}

// Allow reports whether a wakeup for (userID, accountID) at now is outside the
// debounce window. When allowed, it records now and prunes a bounded batch of
// expired entries from the front of the expiry queue.
func (t *wakeupDebounceTracker) Allow(userID, accountID string, now time.Time, window time.Duration) bool {
	if t == nil || window <= 0 {
		return true
	}

	// Fast-path RLock check for debounced bursts.
	t.mu.RLock()
	if accs, ok := t.entries[userID]; ok {
		if prev, ok := accs[accountID]; ok && now.Sub(prev) < window {
			t.mu.RUnlock()
			return false
		}
	}
	t.mu.RUnlock()

	t.mu.Lock()
	defer t.mu.Unlock()

	if accs, ok := t.entries[userID]; ok {
		if prev, ok := accs[accountID]; ok && now.Sub(prev) < window {
			return false
		}
	}

	t.pruneExpiredBoundedLocked(now, window, maxDebouncePrunePerCall)

	accs := t.entries[userID]
	if accs == nil {
		accs = make(map[string]time.Time)
		t.entries[userID] = accs
	}
	accs[accountID] = now
	t.queue = append(t.queue, debounceExpiryEntry{
		userID:    userID,
		accountID: accountID,
		ts:        now,
	})
	return true
}

func (t *wakeupDebounceTracker) pruneExpiredBoundedLocked(now time.Time, window time.Duration, limit int) {
	pruned := 0
	for pruned < limit && t.head < len(t.queue) {
		e := t.queue[t.head]
		if now.Sub(e.ts) < window {
			break
		}
		t.queue[t.head] = debounceExpiryEntry{}
		t.head++
		pruned++

		if accs, ok := t.entries[e.userID]; ok {
			if cur, ok := accs[e.accountID]; ok && now.Sub(cur) >= window {
				delete(accs, e.accountID)
				if len(accs) == 0 {
					delete(t.entries, e.userID)
				}
			}
		}
	}
	t.compactQueueLocked()
}

func (t *wakeupDebounceTracker) compactQueueLocked() {
	if t.head == 0 {
		return
	}
	if t.head == len(t.queue) {
		if cap(t.queue) > 1024 {
			t.queue = nil
		} else {
			t.queue = t.queue[:0]
		}
		t.head = 0
		return
	}
	if t.head >= debounceQueueCompactMin && t.head*2 >= len(t.queue) {
		remaining := copy(t.queue, t.queue[t.head:])
		clear(t.queue[remaining:])
		t.queue = t.queue[:remaining]
		t.head = 0
	}
}

func (t *wakeupDebounceTracker) resetQueueIfEmptyLocked() {
	if len(t.entries) == 0 && len(t.queue) > 0 {
		clear(t.queue[t.head:])
		if cap(t.queue) > 1024 {
			t.queue = nil
		} else {
			t.queue = t.queue[:0]
		}
		t.head = 0
	}
}

// ClearUser removes all debounce entries for userID in O(1) time without
// touching unrelated users.
func (t *wakeupDebounceTracker) ClearUser(userID string) {
	if t == nil {
		return
	}
	t.mu.Lock()
	delete(t.entries, userID)
	t.resetQueueIfEmptyLocked()
	t.mu.Unlock()
}

// PruneUserAccounts removes debounce entries for userID whose account IDs are
// not in keepAccountIDs. It inspects only userID's accounts and returns the
// number of account entries visited (0 when clearing the entire user in O(1)).
func (t *wakeupDebounceTracker) PruneUserAccounts(userID string, keepAccountIDs map[string]struct{}) int {
	if t == nil {
		return 0
	}
	t.mu.Lock()
	defer t.mu.Unlock()

	if len(keepAccountIDs) == 0 {
		delete(t.entries, userID)
		t.resetQueueIfEmptyLocked()
		return 0
	}

	accs, ok := t.entries[userID]
	if !ok {
		return 0
	}
	visited := 0
	for accID := range accs {
		visited++
		if _, keep := keepAccountIDs[accID]; !keep {
			delete(accs, accID)
		}
	}
	if len(accs) == 0 {
		delete(t.entries, userID)
		t.resetQueueIfEmptyLocked()
	}
	return visited
}

// Has reports whether an entry currently exists for (userID, accountID).
func (t *wakeupDebounceTracker) Has(userID, accountID string) bool {
	if t == nil {
		return false
	}
	t.mu.RLock()
	defer t.mu.RUnlock()
	accs, ok := t.entries[userID]
	if !ok {
		return false
	}
	_, exists := accs[accountID]
	return exists
}

// Len returns the total number of tracked (userID, accountID) entries.
func (t *wakeupDebounceTracker) Len() int {
	if t == nil {
		return 0
	}
	t.mu.RLock()
	defer t.mu.RUnlock()
	total := 0
	for _, accs := range t.entries {
		total += len(accs)
	}
	return total
}

// UserLen returns the number of tracked account entries for userID.
func (t *wakeupDebounceTracker) UserLen(userID string) int {
	if t == nil {
		return 0
	}
	t.mu.RLock()
	defer t.mu.RUnlock()
	return len(t.entries[userID])
}

// QueueLen returns the number of pending entries in the expiry queue.
func (t *wakeupDebounceTracker) QueueLen() int {
	if t == nil {
		return 0
	}
	t.mu.RLock()
	defer t.mu.RUnlock()
	return len(t.queue) - t.head
}
