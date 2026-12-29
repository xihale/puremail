use std::alloc::{GlobalAlloc, Layout, System};
use std::cell::Cell;

use mail_model::{
    Address, CompiledInboxRule, InboxRule, InboxRuleAction, InboxRuleCondition, InboxRuleMatchMode,
    NormalizedInboxRuleHeaders, ParsedHeaders,
};

struct CountingAllocator;

thread_local! {
    static ALLOC_COUNT: Cell<usize> = const { Cell::new(0) };
    static ALLOC_BYTES: Cell<usize> = const { Cell::new(0) };
    static TRACKING: Cell<bool> = const { Cell::new(false) };
}

unsafe impl GlobalAlloc for CountingAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        TRACKING.with(|tracking| {
            if tracking.get() {
                ALLOC_COUNT.with(|count| count.set(count.get() + 1));
                ALLOC_BYTES.with(|bytes| bytes.set(bytes.get() + layout.size()));
            }
        });
        unsafe { System.alloc(layout) }
    }

    unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
        unsafe { System.dealloc(ptr, layout) }
    }

    unsafe fn realloc(&self, ptr: *mut u8, layout: Layout, new_size: usize) -> *mut u8 {
        TRACKING.with(|tracking| {
            if tracking.get() {
                ALLOC_COUNT.with(|count| count.set(count.get() + 1));
                ALLOC_BYTES.with(|bytes| bytes.set(bytes.get() + new_size));
            }
        });
        unsafe { System.realloc(ptr, layout, new_size) }
    }
}

#[global_allocator]
static GLOBAL: CountingAllocator = CountingAllocator;

fn measure_allocations<R>(f: impl FnOnce() -> R) -> (R, usize, usize) {
    ALLOC_COUNT.with(|count| count.set(0));
    ALLOC_BYTES.with(|bytes| bytes.set(0));
    TRACKING.with(|tracking| tracking.set(true));
    let result = f();
    TRACKING.with(|tracking| tracking.set(false));
    let count = ALLOC_COUNT.with(Cell::get);
    let bytes = ALLOC_BYTES.with(Cell::get);
    (result, count, bytes)
}

fn build_fixture(message_count: usize, rule_count: usize) -> (Vec<ParsedHeaders>, Vec<InboxRule>) {
    let messages = (0..message_count)
        .map(|i| ParsedHeaders {
            subject: Some(format!("Monthly Statement #{i} - Invoice Summary")),
            from: vec![Address {
                name: Some(format!("Billing Team {i}")),
                email: format!("Sender-{i}@Example.COM"),
            }],
            to: vec![Address {
                name: Some("Operations Team".into()),
                email: format!("ops-{}@Team.IO", i % 10),
            }],
            cc: vec![Address {
                name: Some("Finance Dept".into()),
                email: format!("finance-{}@Team.IO", i % 7),
            }],
            has_attachment: i % 3 == 0,
            original_sender: Some(format!("bounce-{i}@Mailer.Example.COM")),
            ..ParsedHeaders::default()
        })
        .collect();

    let rules = (0..rule_count)
        .map(|r| InboxRule {
            id: r as i64 + 1,
            name: format!("Rule {r}"),
            account_id: None,
            priority: r as i32,
            enabled: true,
            match_mode: InboxRuleMatchMode::All,
            stop_processing: false,
            conditions: vec![
                InboxRuleCondition::FromContains {
                    value: format!("  NO-MATCH-SENDER-{r}@EXAMPLE.COM  "),
                },
                InboxRuleCondition::SubjectContains {
                    value: format!("  Invoice Summary #{r}  "),
                },
                InboxRuleCondition::ToOrCcContains {
                    value: format!("  FINANCE-{r}@TEAM.IO  "),
                },
            ],
            actions: vec![InboxRuleAction::MarkAsRead],
            created_at: 0,
            updated_at: 0,
        })
        .collect();

    (messages, rules)
}

#[test]
fn compiled_inbox_rule_batch_avoids_per_check_allocations() {
    let (messages, rules) = build_fixture(250, 20);

    let (uncompiled_matches, uncompiled_allocs, _) = measure_allocations(|| {
        let mut matches = 0usize;
        for msg in &messages {
            for rule in &rules {
                if rule.matches(msg) {
                    matches += 1;
                }
            }
        }
        matches
    });

    let (compiled_matches, compiled_allocs, _) = measure_allocations(|| {
        let compiled_rules: Vec<CompiledInboxRule<'_>> =
            rules.iter().map(InboxRule::compile).collect();
        let mut matches = 0usize;
        for msg in &messages {
            let normalized = NormalizedInboxRuleHeaders::new(msg);
            for rule in &compiled_rules {
                if rule.matches(&normalized) {
                    matches += 1;
                }
            }
        }
        matches
    });

    assert_eq!(compiled_matches, uncompiled_matches);
    // Uncompiled path reallocates rule needles and message headers on every (message, rule) check.
    // Compiled path should allocate at most ~10x fewer strings (in practice ~15-20x fewer).
    assert!(
        compiled_allocs * 10 < uncompiled_allocs,
        "expected compiled batch matching to perform >10x fewer allocations than repeated InboxRule::matches \
         (compiled={compiled_allocs}, uncompiled={uncompiled_allocs})"
    );
}

#[test]
#[ignore]
fn benchmark_5000_messages_by_20_rules() {
    use std::time::Instant;

    let (messages, rules) = build_fixture(5_000, 20);

    let start_uncompiled = Instant::now();
    let (uncompiled_matches, uncompiled_allocs, uncompiled_bytes) = measure_allocations(|| {
        let mut matches = 0usize;
        for msg in &messages {
            for rule in &rules {
                if rule.matches(msg) {
                    matches += 1;
                }
            }
        }
        matches
    });
    let uncompiled_ms = start_uncompiled.elapsed().as_secs_f64() * 1000.0;

    let start_compiled = Instant::now();
    let (compiled_matches, compiled_allocs, compiled_bytes) = measure_allocations(|| {
        let compiled_rules: Vec<CompiledInboxRule<'_>> =
            rules.iter().map(InboxRule::compile).collect();
        let mut matches = 0usize;
        for msg in &messages {
            let normalized = NormalizedInboxRuleHeaders::new(msg);
            for rule in &compiled_rules {
                if rule.matches(&normalized) {
                    matches += 1;
                }
            }
        }
        matches
    });
    let compiled_ms = start_compiled.elapsed().as_secs_f64() * 1000.0;

    assert_eq!(compiled_matches, uncompiled_matches);
    println!(
        "uncompiled: {uncompiled_allocs} allocs ({:.2} MiB) in {:.2} ms",
        uncompiled_bytes as f64 / (1024.0 * 1024.0),
        uncompiled_ms
    );
    println!(
        "compiled:   {compiled_allocs} allocs ({:.2} MiB) in {:.2} ms",
        compiled_bytes as f64 / (1024.0 * 1024.0),
        compiled_ms
    );
    println!(
        "speedup: {:.2}x, alloc reduction: {:.2}x",
        uncompiled_ms / compiled_ms,
        uncompiled_allocs as f64 / compiled_allocs as f64
    );
}
