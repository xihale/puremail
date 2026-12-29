use std::sync::{Arc, Mutex, mpsc};
use std::time::{Duration, Instant};

use super::*;

fn autoconfig_xml(imap_host: &str, smtp_host: &str) -> String {
    format!(
        r#"<clientConfig version="1.1"><emailProvider id="example.org">
            <incomingServer type="imap"><hostname>{imap_host}</hostname><port>993</port><socketType>SSL</socketType><username>%EMAILADDRESS%</username></incomingServer>
            <outgoingServer type="smtp"><hostname>{smtp_host}</hostname><port>465</port><socketType>SSL</socketType><username>%EMAILADDRESS%</username></outgoingServer>
        </emailProvider></clientConfig>"#
    )
}

#[test]
fn autoconfig_prefers_implicit_tls_and_expands_username() {
    let xml = r#"<clientConfig version="1.1"><emailProvider id="example.org">
            <incomingServer type="pop3"><hostname>pop.example.org</hostname><port>995</port><socketType>SSL</socketType></incomingServer>
            <incomingServer type="imap"><hostname>imap.example.org</hostname><port>143</port><socketType>STARTTLS</socketType><username>%EMAILLOCALPART%</username></incomingServer>
            <incomingServer type="imap"><hostname>imap.example.org</hostname><port>993</port><socketType>SSL</socketType><username>%EMAILLOCALPART%</username></incomingServer>
            <outgoingServer type="smtp"><hostname>smtp.example.org</hostname><port>587</port><socketType>STARTTLS</socketType></outgoingServer>
            <outgoingServer type="smtp"><hostname>smtp.example.org</hostname><port>25</port><socketType>plain</socketType></outgoingServer>
        </emailProvider></clientConfig>"#;
    let config = parse_autoconfig(xml, "jane@example.org", "jane", "example.org").unwrap();
    assert_eq!(config.imap.port, 993);
    assert_eq!(
        config.smtp,
        ServerEndpoint {
            host: "smtp.example.org".into(),
            port: 587,
            security: Security::StartTls
        }
    );
    assert_eq!(config.username, "jane");
    assert_eq!(config.smtp_username, None);
}

#[test]
fn autoconfig_keeps_a_distinct_outgoing_username() {
    let xml = r#"<clientConfig version="1.1"><emailProvider id="example.org">
            <incomingServer type="imap"><hostname>imap.example.org</hostname><port>993</port><socketType>SSL</socketType><username>%EMAILLOCALPART%</username></incomingServer>
            <outgoingServer type="smtp"><hostname>smtp.example.org</hostname><port>465</port><socketType>SSL</socketType><username>%EMAILADDRESS%</username></outgoingServer>
        </emailProvider></clientConfig>"#;
    let config = parse_autoconfig(xml, "jane@example.org", "jane", "example.org").unwrap();
    assert_eq!(config.username, "jane");
    assert_eq!(config.smtp_username.as_deref(), Some("jane@example.org"));
}

#[tokio::test]
async fn discover_returns_fast_ispdb_hit_while_domain_probe_hangs() {
    let (release_tx, release_rx) = mpsc::channel::<()>();
    let release_rx = Arc::new(Mutex::new(release_rx));
    let started = Instant::now();

    let config = tokio::time::timeout(
        Duration::from_secs(1),
        discover_with("jane@example.org", move |url| {
            if url.starts_with("https://autoconfig.example.org/") {
                let _ = release_rx
                    .lock()
                    .unwrap()
                    .recv_timeout(Duration::from_secs(5));
                None
            } else if url == "https://autoconfig.thunderbird.net/v1.1/example.org" {
                Some(autoconfig_xml(
                    "imap.ispdb.example.org",
                    "smtp.ispdb.example.org",
                ))
            } else {
                None
            }
        }),
    )
    .await
    .expect("fast ISPDB hit must finish before slow domain probe times out")
    .unwrap();

    assert!(started.elapsed() < Duration::from_secs(1));
    assert_eq!(config.imap.host, "imap.ispdb.example.org");
    assert_eq!(config.smtp.host, "smtp.ispdb.example.org");

    // Unblock the detached domain probe thread so runtime teardown is immediate.
    let _ = release_tx.send(());
}

#[tokio::test]
async fn discover_returns_fast_domain_hit_while_ispdb_probe_hangs() {
    let (release_tx, release_rx) = mpsc::channel::<()>();
    let release_rx = Arc::new(Mutex::new(release_rx));

    let config = tokio::time::timeout(
        Duration::from_secs(1),
        discover_with("jane@example.org", move |url| {
            if url.starts_with("https://autoconfig.example.org/") {
                Some(autoconfig_xml(
                    "imap.domain.example.org",
                    "smtp.domain.example.org",
                ))
            } else {
                let _ = release_rx
                    .lock()
                    .unwrap()
                    .recv_timeout(Duration::from_secs(5));
                None
            }
        }),
    )
    .await
    .expect("fast domain hit must finish before slow ISPDB probe times out")
    .unwrap();

    assert_eq!(config.imap.host, "imap.domain.example.org");
    assert_eq!(config.smtp.host, "smtp.domain.example.org");

    let _ = release_tx.send(());
}

#[tokio::test]
async fn discover_ignores_invalid_xml_from_domain_and_awaits_ispdb() {
    let config = discover_with("jane@example.org", |url| {
        if url.starts_with("https://autoconfig.example.org/") {
            Some("<html><body>Not autoconfig XML</body></html>".into())
        } else {
            std::thread::sleep(Duration::from_millis(40));
            Some(autoconfig_xml(
                "imap.ispdb.example.org",
                "smtp.ispdb.example.org",
            ))
        }
    })
    .await
    .unwrap();

    assert_eq!(config.imap.host, "imap.ispdb.example.org");
    assert_eq!(config.smtp.host, "smtp.ispdb.example.org");
}

#[tokio::test]
async fn discover_ignores_invalid_xml_from_ispdb_and_awaits_domain() {
    let config = discover_with("jane@example.org", |url| {
        if url.starts_with("https://autoconfig.example.org/") {
            std::thread::sleep(Duration::from_millis(40));
            Some(autoconfig_xml(
                "imap.domain.example.org",
                "smtp.domain.example.org",
            ))
        } else {
            Some("<clientConfig><broken".into())
        }
    })
    .await
    .unwrap();

    assert_eq!(config.imap.host, "imap.domain.example.org");
    assert_eq!(config.smtp.host, "smtp.domain.example.org");
}

#[tokio::test]
async fn discover_falls_back_to_default_hosts_when_both_probes_fail() {
    let config = discover_with("jane@example.org", |url| {
        if url.starts_with("https://autoconfig.example.org/") {
            Some("<html><body>502 Bad Gateway</body></html>".into())
        } else {
            None
        }
    })
    .await
    .unwrap();

    assert_eq!(
        config,
        ServerConfig {
            imap: ServerEndpoint {
                host: "imap.example.org".into(),
                port: 993,
                security: Security::Tls,
            },
            smtp: ServerEndpoint {
                host: "smtp.example.org".into(),
                port: 465,
                security: Security::Tls,
            },
            username: "jane@example.org".into(),
            smtp_username: None,
        }
    );
}

#[tokio::test]
async fn discover_prefers_domain_result_when_both_probes_succeed_together() {
    let start_barrier = Arc::new(std::sync::Barrier::new(3));
    let (done_tx, done_rx) = mpsc::channel();
    let barrier = Arc::clone(&start_barrier);

    let mut fut = Box::pin(discover_with("jane@example.org", move |url| {
        barrier.wait();
        let xml = if url.starts_with("https://autoconfig.example.org/") {
            autoconfig_xml("imap.domain.example.org", "smtp.domain.example.org")
        } else {
            autoconfig_xml("imap.ispdb.example.org", "smtp.ispdb.example.org")
        };
        let _ = done_tx.send(());
        Some(xml)
    }));

    let mut cx = std::task::Context::from_waker(std::task::Waker::noop());
    assert!(fut.as_mut().poll(&mut cx).is_pending());

    start_barrier.wait();
    done_rx.recv_timeout(Duration::from_secs(1)).unwrap();
    done_rx.recv_timeout(Duration::from_secs(1)).unwrap();
    std::thread::sleep(Duration::from_millis(20));

    let config = fut.await.unwrap();
    assert_eq!(config.imap.host, "imap.domain.example.org");
    assert_eq!(config.smtp.host, "smtp.domain.example.org");
}
