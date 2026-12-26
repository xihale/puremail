use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;

use mail_auth::oauth::Grant;
use mail_model::CoreEvent;

use super::*;
use crate::events::Events;

fn recorded(events: &Events) -> Arc<Mutex<Vec<CoreEvent>>> {
    let seen: Arc<Mutex<Vec<CoreEvent>>> = Arc::default();
    let sink = seen.clone();
    events.set_sink(Arc::new(move |event| sink.lock().unwrap().push(event)));
    seen
}

fn grant(access_token: &str, refresh_token: Option<&str>) -> Grant {
    Grant {
        access_token: access_token.into(),
        refresh_token: refresh_token.map(str::to_owned),
        expires_at: now_millis() + 3_600_000,
        identity: None,
    }
}

#[test]
fn a_token_is_fresh_with_more_than_five_minutes_left() {
    assert!(fresh(1_000 + 5 * 60 * 1000 + 1, 1_000));
    assert!(!fresh(1_000 + 5 * 60 * 1000, 1_000));
    assert!(!fresh(0, 1_000));
}

#[test]
fn a_new_refresh_token_replaces_the_secret_and_is_announced_once() {
    let events = Events::start();
    let seen = recorded(&events);
    let secret: Secret = Arc::new(RwLock::new(Some("old".into())));
    let mut cached = None;
    assert_eq!(
        keep_grant(
            "a",
            grant("at1", Some("new")),
            &secret,
            &mut cached,
            &events
        ),
        "at1"
    );
    keep_grant(
        "a",
        grant("at2", Some("new")),
        &secret,
        &mut cached,
        &events,
    );
    keep_grant("a", grant("at3", None), &secret, &mut cached, &events);
    std::thread::sleep(Duration::from_millis(200));
    assert_eq!(secret.read().unwrap().as_deref(), Some("new"));
    assert_eq!(
        cached.as_ref().map(|(token, _)| token.as_str()),
        Some("at3")
    );
    assert_eq!(
        *seen.lock().unwrap(),
        vec![CoreEvent::SecretChanged {
            account_id: "a".into(),
            secret: "new".into()
        }]
    );
}

#[tokio::test]
async fn concurrent_logins_refresh_once() {
    let events = Events::start();
    let secret: Secret = Arc::new(RwLock::new(Some("rt".into())));
    let tokens = TokenCache::default();
    let calls = AtomicUsize::new(0);
    let refresh = |_: String| async {
        calls.fetch_add(1, Ordering::SeqCst);
        tokio::time::sleep(Duration::from_millis(50)).await;
        Ok(grant("at", Some("rt")))
    };
    let (first, second) = tokio::join!(
        access_token("a", &tokens, &secret, &events, refresh),
        access_token("a", &tokens, &secret, &events, refresh),
    );
    assert_eq!(first.unwrap(), "at");
    assert_eq!(second.unwrap(), "at");
    assert_eq!(calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn a_refused_refresh_stops_asking_until_signed_in_again() {
    let events = Events::start();
    let seen = recorded(&events);
    let secret: Secret = Arc::new(RwLock::new(Some("dead".into())));
    let tokens = TokenCache::default();
    let calls = AtomicUsize::new(0);
    let refuse = |_: String| async {
        calls.fetch_add(1, Ordering::SeqCst);
        Err(Error::Auth)
    };
    assert!(matches!(
        access_token("a", &tokens, &secret, &events, refuse).await,
        Err(Error::Auth)
    ));
    assert!(matches!(
        access_token("a", &tokens, &secret, &events, refuse).await,
        Err(Error::Auth)
    ));
    assert_eq!(calls.load(Ordering::SeqCst), 1);
    assert_eq!(*secret.read().unwrap(), None);
    tokio::time::sleep(Duration::from_millis(200)).await;
    assert!(seen.lock().unwrap().contains(&CoreEvent::AuthRequired {
        account_id: "a".into()
    }));
}

#[tokio::test]
async fn a_graph_token_leaves_the_mail_token_and_saves_a_rotated_secret() {
    let events = Events::start();
    let seen = recorded(&events);
    let secret: Secret = Arc::new(RwLock::new(Some("rt".into())));
    let tokens = TokenCache::with_mail(Some(("mail-at".into(), now_millis() + 3_600_000)));
    let token = graph_access_token("a", &tokens, &secret, &events, |_| async {
        Ok(grant("graph-at", Some("rt2")))
    })
    .await
    .unwrap();
    assert_eq!(token, "graph-at");
    assert_eq!(
        tokens
            .mail
            .lock()
            .await
            .as_ref()
            .map(|(token, _)| token.clone()),
        Some("mail-at".into())
    );
    assert_eq!(secret.read().unwrap().as_deref(), Some("rt2"));
    tokio::time::sleep(Duration::from_millis(200)).await;
    assert!(seen.lock().unwrap().contains(&CoreEvent::SecretChanged {
        account_id: "a".into(),
        secret: "rt2".into()
    }));
}

#[tokio::test]
async fn a_graph_refusal_asks_to_sign_in_again_without_signing_out() {
    let events = Events::start();
    let seen = recorded(&events);
    let secret: Secret = Arc::new(RwLock::new(Some("rt".into())));
    let result = graph_access_token("a", &TokenCache::default(), &secret, &events, |_| async {
        Err(Error::Auth)
    })
    .await;
    assert!(matches!(result, Err(Error::Server(message)) if message.contains("Sign in Again")));
    assert_eq!(secret.read().unwrap().as_deref(), Some("rt"));
    tokio::time::sleep(Duration::from_millis(200)).await;
    assert!(seen.lock().unwrap().is_empty());
}

#[tokio::test]
async fn a_server_account_logs_in_with_oauthbearer() {
    let events = Events::start();
    let secret: Secret = Arc::new(RwLock::new(Some("rt".into())));
    let tokens = TokenCache::with_mail(Some(("at".into(), now_millis() + 3_600_000)));
    let mut account = crate::test_support::account("a");
    account.authentication = Authentication::Server;
    assert_eq!(
        credential(&account, &secret, &tokens, &events)
            .await
            .unwrap(),
        Credential::OAuthBearer("at".into())
    );
    account.authentication = Authentication::Microsoft;
    assert_eq!(
        credential(&account, &secret, &tokens, &events)
            .await
            .unwrap(),
        Credential::AccessToken("at".into())
    );
}

#[tokio::test]
async fn a_missing_secret_needs_a_new_sign_in() {
    let events = Events::start();
    let secret: Secret = Arc::new(RwLock::new(None));
    let result = access_token("a", &TokenCache::default(), &secret, &events, |_| async {
        Ok(grant("at", None))
    })
    .await;
    assert!(matches!(result, Err(Error::Auth)));
}

#[tokio::test]
async fn graph_tokens_are_cached_and_concurrent_sends_redeem_once() {
    let events = Events::start();
    let secret: Secret = Arc::new(RwLock::new(Some("rt".into())));
    let tokens = TokenCache::default();
    let calls = AtomicUsize::new(0);
    let redeem = |_: String| async {
        let call = calls.fetch_add(1, Ordering::SeqCst) + 1;
        tokio::time::sleep(Duration::from_millis(50)).await;
        Ok(grant(&format!("graph-at-{call}"), Some("rt")))
    };
    let (first, second) = tokio::join!(
        graph_access_token("a", &tokens, &secret, &events, redeem),
        graph_access_token("a", &tokens, &secret, &events, redeem),
    );
    assert_eq!(first.unwrap(), "graph-at-1");
    assert_eq!(second.unwrap(), "graph-at-1");
    assert_eq!(calls.load(Ordering::SeqCst), 1);

    let third = graph_access_token("a", &tokens, &secret, &events, redeem)
        .await
        .unwrap();
    assert_eq!(third, "graph-at-1");
    assert_eq!(calls.load(Ordering::SeqCst), 1);

    *tokens.graph.lock().await = Some(("graph-at-1".into(), now_millis()));
    let refreshed = graph_access_token("a", &tokens, &secret, &events, redeem)
        .await
        .unwrap();
    assert_eq!(refreshed, "graph-at-2");
    assert_eq!(calls.load(Ordering::SeqCst), 2);
}

#[tokio::test]
async fn mail_access_token_does_not_wait_for_slow_graph_redeem() {
    let events = Events::start();
    let secret: Secret = Arc::new(RwLock::new(Some("rt".into())));
    let tokens = TokenCache::with_mail(Some(("mail-at".into(), now_millis() + 3_600_000)));
    let started = Arc::new(tokio::sync::Notify::new());
    let started_graph = started.clone();
    let graph_future = graph_access_token("a", &tokens, &secret, &events, |_| async move {
        started_graph.notify_one();
        tokio::time::sleep(Duration::from_millis(200)).await;
        Ok(grant("graph-at", None))
    });
    let mail_future = async {
        started.notified().await;
        let t0 = std::time::Instant::now();
        let token = access_token("a", &tokens, &secret, &events, |_| async {
            panic!("fresh mail token should not refresh");
        })
        .await
        .unwrap();
        (token, t0.elapsed())
    };
    let (graph_res, (mail_token, elapsed)) = tokio::join!(graph_future, mail_future);
    assert_eq!(graph_res.unwrap(), "graph-at");
    assert_eq!(mail_token, "mail-at");
    assert!(
        elapsed < Duration::from_millis(50),
        "access_token waited {elapsed:?} while graph_access_token was in flight"
    );
}

#[tokio::test]
async fn set_mail_replaces_mail_token_and_clears_cached_graph_token() {
    let events = Events::start();
    let secret: Secret = Arc::new(RwLock::new(Some("rt".into())));
    let tokens = TokenCache::with_mail(Some(("old-mail-at".into(), now_millis() + 3_600_000)));
    let calls = AtomicUsize::new(0);
    let redeem = |_: String| async {
        let call = calls.fetch_add(1, Ordering::SeqCst) + 1;
        Ok(grant(&format!("graph-at-{call}"), None))
    };

    assert_eq!(
        graph_access_token("a", &tokens, &secret, &events, redeem)
            .await
            .unwrap(),
        "graph-at-1"
    );
    assert_eq!(calls.load(Ordering::SeqCst), 1);

    tokens
        .set_mail("new-mail-at".into(), now_millis() + 3_600_000)
        .await;

    assert_eq!(
        access_token("a", &tokens, &secret, &events, |_| async {
            panic!("fresh mail token should not refresh");
        })
        .await
        .unwrap(),
        "new-mail-at"
    );
    assert_eq!(
        graph_access_token("a", &tokens, &secret, &events, redeem)
            .await
            .unwrap(),
        "graph-at-2"
    );
    assert_eq!(calls.load(Ordering::SeqCst), 2);
}
