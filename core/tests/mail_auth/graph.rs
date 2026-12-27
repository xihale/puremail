use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use base64::Engine;
use mail_model::Error;

use super::*;

#[test]
fn graph_takes_the_message_as_base64_mime() {
    assert_eq!(
        request_body(None, b"Subject: Hi\r\n\r\nBody"),
        "U3ViamVjdDogSGkNCg0KQm9keQ=="
    );
}

#[test]
fn request_body_matches_concatenated_encode_with_and_without_prefix() {
    let raw = b"From: alice@example.com\r\nTo: bob@example.com\r\n\r\nHello world!";
    assert_eq!(request_body(None, raw), STANDARD.encode(raw));

    let prefixes: &[&[u8]] = &[
        b"",
        b"a",
        b"ab",
        b"abc",
        b"abcd",
        b"Bcc: carol@example.com\r\n",
        b"Bcc: carol@example.com, dave@example.com\r\n",
    ];
    for prefix in prefixes {
        let mut combined = Vec::with_capacity(prefix.len() + raw.len());
        combined.extend_from_slice(prefix);
        combined.extend_from_slice(raw);
        assert_eq!(
            request_body(Some(prefix), raw),
            STANDARD.encode(&combined),
            "mismatch for prefix len {}",
            prefix.len()
        );
    }

    assert_eq!(
        request_body(Some(b"Bcc: a@b.c\r\n"), b""),
        STANDARD.encode(b"Bcc: a@b.c\r\n")
    );
    assert_eq!(request_body(None, b""), "");
}

#[test]
fn graph_payload_encoding_on_spawn_blocking_does_not_starve_two_thread_runtime() {
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_time()
        .build()
        .unwrap();

    runtime.block_on(async {
        let payload: Arc<[u8]> = vec![b'X'; 4 * 1024 * 1024].into();
        let prefix = Some(b"Bcc: hidden@example.com\r\n".to_vec());
        let expected_len =
            base64::encoded_len(prefix.as_ref().unwrap().len() + payload.len(), true).unwrap();

        let ticks = Arc::new(AtomicUsize::new(0));
        let ticks_counter = Arc::clone(&ticks);
        let timer = tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(2));
            for _ in 0..10 {
                interval.tick().await;
                ticks_counter.fetch_add(1, Ordering::SeqCst);
            }
        });

        // Saturate blocking pool with 2 concurrent large-payload encodings while timer ticks on the 2-thread runtime.
        let mut encoders = Vec::new();
        for _ in 0..2 {
            let mime = Arc::clone(&payload);
            let pfx = prefix.clone();
            encoders.push(tokio::task::spawn_blocking(move || {
                let encoded = request_body(pfx.as_deref(), &mime);
                drop(pfx);
                drop(mime);
                encoded.len()
            }));
        }

        tokio::time::timeout(Duration::from_secs(2), timer)
            .await
            .expect("timer task was starved on 2-thread runtime")
            .unwrap();
        assert_eq!(ticks.load(Ordering::SeqCst), 10);

        for handle in encoders {
            assert_eq!(handle.await.unwrap(), expected_len);
        }
    });
}

#[test]
fn graph_answers_become_sent_temporary_or_final() {
    assert!(send_result(202, "").is_ok());
    assert!(matches!(send_result(503, "<html>"), Err(Error::Network(_))));
    assert!(matches!(send_result(429, "{}"), Err(Error::Network(_))));
    let denied = r#"{"error":{"code":"ErrorAccessDenied","message":"Access is denied."}}"#;
    assert!(
        matches!(send_result(403, denied), Err(Error::Server(message)) if message == "Access is denied.")
    );
    assert!(
        matches!(send_result(413, "too big"), Err(Error::Server(message)) if message.contains("413"))
    );
}
