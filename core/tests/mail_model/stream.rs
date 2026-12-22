use crate::{Address, ParsedHeaders, SendingSignals, StreamKey, extract_structural_subject_token, normalize_list_id, normalize_mailing_list};

const PLAIN: SendingSignals = SendingSignals {
    bulk: false,
    automated: false,
    marketing: false,
    one_click: false,
};

const AUTOMATED: SendingSignals = SendingSignals {
    automated: true,
    ..PLAIN
};

const BULK: SendingSignals = SendingSignals {
    bulk: true,
    ..PLAIN
};

#[test]
fn normalizes_list_id_and_mailing_list_headers() {
    assert_eq!(
        normalize_list_id("\"Core Engineering\" <Core-Dev.Example.ORG>").as_deref(),
        Some("core-dev.example.org")
    );
    assert_eq!(
        normalize_list_id("  <alerts.service.example>  ").as_deref(),
        Some("alerts.service.example")
    );
    assert_eq!(normalize_list_id("   "), None);

    assert_eq!(
        normalize_mailing_list("list ops@example.org; contact ops+owners@example.org").as_deref(),
        Some("ops@example.org")
    );
    assert_eq!(
        normalize_mailing_list("contact <dev-list.example.net>; run by ezmlm").as_deref(),
        Some("dev-list.example.net")
    );
    assert_eq!(normalize_mailing_list(";"), None);
}

#[test]
fn stream_key_priority_prefers_list_id_then_mailing_list_over_sender() {
    let key = StreamKey::derive(
        Some("\"CI Feed\" <ci-feed.internal.example>"),
        Some("list other@internal.example; contact admin@internal.example"),
        Some("noreply@internal.example"),
        Some("[pipeline] Build #123 failed"),
        BULK,
    )
    .unwrap();
    assert_eq!(key.as_str(), "list:ci-feed.internal.example");

    let mailing_list_key = StreamKey::derive(
        None,
        Some("list releases@internal.example; contact owner@internal.example"),
        Some("noreply@internal.example"),
        Some("[releases] v2.4.1"),
        BULK,
    )
    .unwrap();
    assert_eq!(mailing_list_key.as_str(), "list:releases@internal.example");
}

#[test]
fn human_sender_without_signals_or_list_headers_has_no_stream_key() {
    assert_eq!(
        StreamKey::derive(
            None,
            None,
            Some("alice@example.com"),
            Some("[Project] Lunch tomorrow?"),
            PLAIN,
        ),
        None
    );
}

#[test]
fn automated_sender_separates_distinct_topics_via_generic_subject_tokens() {
    let ci_a = StreamKey::derive(
        None,
        None,
        Some("noreply@example.org"),
        Some("[ci-runner] Build #1042 failed"),
        AUTOMATED,
    )
    .unwrap();
    let ci_b = StreamKey::derive(
        None,
        None,
        Some("noreply@example.org"),
        Some("Re: [ci-runner] Build #1043 failed"),
        AUTOMATED,
    )
    .unwrap();
    let billing = StreamKey::derive(
        None,
        None,
        Some("noreply@example.org"),
        Some("[billing] Monthly invoice 2026-04"),
        AUTOMATED,
    )
    .unwrap();

    assert_eq!(ci_a.as_str(), "sender:noreply@example.org#ci-runner");
    assert_eq!(ci_a, ci_b);
    assert_eq!(billing.as_str(), "sender:noreply@example.org#billing");
    assert_ne!(ci_a, billing);
}

#[test]
fn strips_reply_prefixes_uuids_hex_hashes_and_numeric_ids_for_template_stems() {
    let a = StreamKey::derive(
        None,
        None,
        Some("notifications+tag1@alerts.example.net"),
        Some("Re: Fwd: Build 48291 failed for commit a1b2c3d4e5f6"),
        AUTOMATED,
    )
    .unwrap();
    let b = StreamKey::derive(
        None,
        None,
        Some("notifications+tag2@alerts.example.net"),
        Some("Build 48292 failed for commit 9f8e7d6c5b4a"),
        AUTOMATED,
    )
    .unwrap();
    assert_eq!(a, b);
    assert_eq!(
        a.as_str(),
        "sender:notifications@alerts.example.net#build-failed-for-commit"
    );

    let uuid_a = extract_structural_subject_token(
        "Job 550e8400-e29b-41d4-a716-446655440000 finished",
    );
    let uuid_b = extract_structural_subject_token(
        "Job 123e4567-e89b-12d3-a456-426614174000 finished",
    );
    assert_eq!(uuid_a.as_deref(), Some("job-finished"));
    assert_eq!(uuid_a, uuid_b);
}

#[test]
fn falls_back_to_sender_only_when_no_stable_structural_token_exists() {
    let key = StreamKey::derive(
        None,
        None,
        Some("noreply@service.example"),
        Some("Hello there"),
        AUTOMATED,
    )
    .unwrap();
    assert_eq!(key.as_str(), "sender:noreply@service.example");

    let numeric_only = StreamKey::derive(
        None,
        None,
        Some("noreply@service.example"),
        Some("123456"),
        AUTOMATED,
    )
    .unwrap();
    assert_eq!(numeric_only.as_str(), "sender:noreply@service.example");
}

#[test]
fn relayed_alias_prefers_original_sender_in_stream_key_derivation() {
    let headers = ParsedHeaders {
        from: vec![Address {
            name: None,
            email: "alias+xyz@relay.example".into(),
        }],
        original_sender: Some("NoReply@Logistics.Example".into()),
        subject: Some("[dispatch] Parcel #88412 updated".into()),
        signals: AUTOMATED,
        ..ParsedHeaders::default()
    };
    let key = StreamKey::derive_from_headers(&headers).unwrap();
    assert_eq!(key.as_str(), "sender:noreply@logistics.example#dispatch");
}
