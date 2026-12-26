use crate::Store;
use crate::test_support;

fn setup() -> (Store, std::path::PathBuf) {
    let (store, directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    (store, directory)
}

#[test]
fn delete_outbox_operation_respects_in_flight_and_kind_guards() {
    let (store, directory) = setup();

    let send_id = store
        .enqueue_operation(
            "alice",
            "send",
            r#"{"kind":"send","state":"queued"}"#,
            &[],
            0,
        )
        .unwrap();
    let other_id = store
        .enqueue_operation("alice", "flags", r#"{"kind":"flags"}"#, &[], 0)
        .unwrap();

    // Non-'send' operations must not be deleted.
    assert_eq!(store.delete_outbox_operation(other_id).unwrap(), None);
    assert_eq!(store.waiting_operations("alice", "flags").unwrap().len(), 1);

    // In-flight 'send' operations must not be deleted.
    assert!(store.begin_operation(send_id).unwrap().is_some());
    assert_eq!(store.delete_outbox_operation(send_id).unwrap(), None);
    let in_flight_op = store.outbox_operation(send_id).unwrap().unwrap();
    assert!(in_flight_op.in_flight);

    // Once no longer in-flight (e.g. failed), delete returns the mapped OutboxOperation.
    store.fail_operation(send_id, "smtp rejected").unwrap();
    let deleted = store.delete_outbox_operation(send_id).unwrap().unwrap();
    assert_eq!(deleted.id, send_id);
    assert_eq!(deleted.account_id, "alice");
    assert_eq!(deleted.payload, r#"{"kind":"send","state":"queued"}"#);
    assert_eq!(deleted.attempts, 0);
    assert!(!deleted.in_flight);
    assert!(deleted.failed);
    assert_eq!(deleted.last_error.as_deref(), Some("smtp rejected"));
    assert_eq!(store.outbox_operation(send_id).unwrap(), None);

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn take_outbox_operation_with_blob_respects_guards_and_returns_blob_before_cascade() {
    let (store, directory) = setup();

    let send_id = store
        .enqueue_operation_with_blob(
            "alice",
            "send",
            r#"{"kind":"send","state":"queued"}"#,
            b"raw-rfc822-send",
            &[],
            0,
        )
        .unwrap();
    let other_id = store
        .enqueue_operation_with_blob(
            "alice",
            "append_sent",
            r#"{"kind":"append_sent"}"#,
            b"raw-rfc822-sent",
            &[],
            0,
        )
        .unwrap();
    let no_blob_id = store
        .enqueue_operation(
            "alice",
            "send",
            r#"{"kind":"send","state":"queued"}"#,
            &[],
            0,
        )
        .unwrap();

    // Non-'send' operations must return None and leave the row and blob intact.
    assert_eq!(
        store.take_outbox_operation_with_blob(other_id).unwrap(),
        None
    );
    assert_eq!(
        store.operation_blob(other_id).unwrap().as_deref(),
        Some(b"raw-rfc822-sent".as_slice())
    );

    // In-flight 'send' operations must return None and leave the row and blob intact.
    assert!(store.begin_operation(send_id).unwrap().is_some());
    assert_eq!(
        store.take_outbox_operation_with_blob(send_id).unwrap(),
        None
    );
    assert_eq!(
        store.operation_blob(send_id).unwrap().as_deref(),
        Some(b"raw-rfc822-send".as_slice())
    );

    // Once not in-flight, taking returns both the operation and its blob before ON DELETE CASCADE.
    store.postpone_operation(send_id, 2, 0, "temp err").unwrap();
    let (taken, blob) = store
        .take_outbox_operation_with_blob(send_id)
        .unwrap()
        .unwrap();
    assert_eq!(taken.id, send_id);
    assert_eq!(taken.account_id, "alice");
    assert_eq!(taken.attempts, 2);
    assert!(!taken.in_flight);
    assert!(!taken.failed);
    assert_eq!(taken.last_error.as_deref(), Some("temp err"));
    assert_eq!(blob.as_deref(), Some(b"raw-rfc822-send".as_slice()));
    assert_eq!(store.outbox_operation(send_id).unwrap(), None);
    assert_eq!(store.operation_blob(send_id).unwrap(), None);

    // Taking an outbox operation without a blob returns Some((op, None)).
    let (taken_no_blob, missing_blob) = store
        .take_outbox_operation_with_blob(no_blob_id)
        .unwrap()
        .unwrap();
    assert_eq!(taken_no_blob.id, no_blob_id);
    assert_eq!(missing_blob, None);
    assert_eq!(store.outbox_operation(no_blob_id).unwrap(), None);

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}
