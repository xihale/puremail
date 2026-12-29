use super::*;
use tokio::io::AsyncReadExt;

#[test]
fn xoauth2_payload() {
    assert_eq!(
        xoauth2("alice@outlook.com", "tok"),
        "user=alice@outlook.com\x01auth=Bearer tok\x01\x01"
    );
}

async fn xoauth2_server(accept: bool) -> tokio::io::DuplexStream {
    use base64::Engine;
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client, server) = tokio::io::duplex(4096);
    tokio::spawn(async move {
        let (read, mut write) = tokio::io::split(server);
        let mut lines = BufReader::new(read).lines();
        let command = lines.next_line().await.unwrap().unwrap();
        let (tag, rest) = command.split_once(' ').unwrap();
        assert_eq!(rest, "AUTHENTICATE XOAUTH2");
        write.write_all(b"+ \r\n").await.unwrap();
        let response = lines.next_line().await.unwrap().unwrap();
        let decoded = base64::engine::general_purpose::STANDARD
            .decode(response.trim())
            .unwrap();
        assert_eq!(decoded, xoauth2("alice@outlook.com", "tok").as_bytes());
        if accept {
            write
                .write_all(format!("{tag} OK AUTHENTICATE completed\r\n").as_bytes())
                .await
                .unwrap();
        } else {
            let error = base64::engine::general_purpose::STANDARD
                    .encode(r#"{"status":"401","schemes":"bearer","scope":"https://outlook.office.com/IMAP.AccessAsUser.All"}"#);
            write
                .write_all(format!("+ {error}\r\n").as_bytes())
                .await
                .unwrap();
            assert_eq!(lines.next_line().await.unwrap().unwrap().trim(), "");
            write
                .write_all(format!("{tag} NO AUTHENTICATE failed.\r\n").as_bytes())
                .await
                .unwrap();
        }
        let _ = lines.next_line().await;
    });
    client
}

fn stalwart() -> ServerEndpoint {
    ServerEndpoint {
        host: "mail.example.org".into(),
        port: 993,
        security: Security::Tls,
    }
}

#[test]
fn oauthbearer_payload() {
    assert_eq!(
        oauthbearer("alice@example.org", &stalwart(), "tok"),
        "n,a=alice@example.org,\x01host=mail.example.org\x01port=993\x01auth=Bearer tok\x01\x01"
    );
}

async fn oauthbearer_server(error: Option<&'static str>) -> tokio::io::DuplexStream {
    use base64::Engine;
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client, server) = tokio::io::duplex(4096);
    tokio::spawn(async move {
        let (read, mut write) = tokio::io::split(server);
        let mut lines = BufReader::new(read).lines();
        let command = lines.next_line().await.unwrap().unwrap();
        let (tag, rest) = command.split_once(' ').unwrap();
        assert_eq!(rest, "AUTHENTICATE OAUTHBEARER");
        write.write_all(b"+ \r\n").await.unwrap();
        let response = lines.next_line().await.unwrap().unwrap();
        let decoded = base64::engine::general_purpose::STANDARD
            .decode(response.trim())
            .unwrap();
        assert!(decoded.starts_with(b"n,a=alice@example.org,"));
        match error {
            None => write
                .write_all(format!("{tag} OK AUTHENTICATE completed\r\n").as_bytes())
                .await
                .unwrap(),
            Some(json) => {
                let challenge = base64::engine::general_purpose::STANDARD.encode(json);
                write
                    .write_all(format!("+ {challenge}\r\n").as_bytes())
                    .await
                    .unwrap();
                let answer = lines.next_line().await.unwrap().unwrap();
                assert_eq!(
                    base64::engine::general_purpose::STANDARD
                        .decode(answer.trim())
                        .unwrap(),
                    b"\x01"
                );
                write
                    .write_all(format!("{tag} NO [AUTHENTICATIONFAILED] failed\r\n").as_bytes())
                    .await
                    .unwrap();
            }
        }
        let _ = lines.next_line().await;
    });
    client
}

#[tokio::test]
async fn connect_authenticates_with_oauthbearer() {
    let token = Credential::OAuthBearer("tok".into());
    let client = async_imap::Client::new(oauthbearer_server(None).await);
    assert!(
        log_in(client, &stalwart(), "alice@example.org", &token)
            .await
            .is_ok()
    );
}

#[tokio::test]
async fn a_failed_oauthbearer_attempt_tells_where_the_oauth_server_is() {
    let error = r#"{"status":"invalid_token","scope":"urn:ietf:params:oauth:scope:mail","openid-configuration":"https://mail.example.org/.well-known/openid-configuration"}"#;
    let client = async_imap::Client::new(oauthbearer_server(Some(error)).await);
    assert_eq!(
        probe(client, &stalwart(), "alice@example.org")
            .await
            .as_deref(),
        Some("https://mail.example.org/.well-known/openid-configuration")
    );
    let client =
        async_imap::Client::new(oauthbearer_server(Some(r#"{"status":"invalid_token"}"#)).await);
    assert_eq!(probe(client, &stalwart(), "alice@example.org").await, None);
}

#[tokio::test]
async fn connect_authenticates_with_xoauth2() {
    let token = Credential::AccessToken("tok".into());
    let client = async_imap::Client::new(xoauth2_server(true).await);
    assert!(
        log_in(client, &stalwart(), "alice@outlook.com", &token)
            .await
            .is_ok()
    );
    let client = async_imap::Client::new(xoauth2_server(false).await);
    assert!(matches!(
        log_in(client, &stalwart(), "alice@outlook.com", &token).await,
        Err(Error::Auth)
    ));
}

#[test]
fn uid_set_collapses_consecutive_uids() {
    assert_eq!(uid_set(&[7, 1, 2, 3, 5, 9, 8]), "1:3,5,7:9");
}

#[test]
fn roles_fall_back_to_localized_names() {
    assert_eq!(role_of("INBOX", &[]), Some(MailboxRole::Inbox));
    assert_eq!(role_of("INBOX.Envoy&AOk-s", &[]), Some(MailboxRole::Sent));
    assert_eq!(role_of("归档", &[]), Some(MailboxRole::Archive));
    assert_eq!(role_of("已归档", &[]), Some(MailboxRole::Archive));
    assert_eq!(
        role_of("[Gmail]/Tous les messages", &[NameAttribute::All]),
        Some(MailboxRole::All)
    );
    assert_eq!(role_of("Projets", &[]), None);
}

#[test]
fn declared_and_shallow_mailboxes_win_a_role() {
    let mailbox = |remote_name: &str, depth| RemoteMailbox {
        remote_name: remote_name.into(),
        name: remote_name.into(),
        depth,
        role: role_of(remote_name, &[]),
        selectable: true,
    };
    let mut mailboxes = vec![
        mailbox("INBOX", 0),
        mailbox("INBOX.INBOX.Sent", 2),
        mailbox("INBOX.INBOX.Trash", 2),
        mailbox("INBOX.Sent Messages", 1),
        mailbox("INBOX.Trash", 1),
        mailbox("INBOX.Deleted Messages", 1),
    ];
    mailboxes[5].role = Some(MailboxRole::Trash);
    keep_one_mailbox_per_role(&mut mailboxes, &[false, false, false, false, false, true]);
    let roles: Vec<_> = mailboxes.iter().map(|mailbox| mailbox.role).collect();
    assert_eq!(
        roles,
        vec![
            Some(MailboxRole::Inbox),
            None,
            None,
            Some(MailboxRole::Sent),
            None,
            Some(MailboxRole::Trash),
        ]
    );
}

#[test]
fn large_appends_get_time_for_a_slow_uplink() {
    assert_eq!(transfer_timeout(0), NETWORK_TIMEOUT);
    assert!(transfer_timeout(34_000_000) >= Duration::from_secs(17 * 60));
}

async fn scripted_session(
    reply: &'static str,
    hang_up: bool,
) -> async_imap::Session<tokio::io::DuplexStream> {
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client, server) = tokio::io::duplex(4096);
    tokio::spawn(async move {
        let (read, mut write) = tokio::io::split(server);
        let mut read = BufReader::new(read);
        let mut line = String::new();
        let mut answered = false;
        while read.read_line(&mut line).await.unwrap_or(0) > 0 {
            let tag = line.split(' ').next().unwrap_or_default().to_owned();
            let answer = if line.contains(" LOGIN ") {
                format!("{tag} OK LOGIN completed\r\n")
            } else if line.contains("NOOP") {
                format!("{tag} OK NOOP completed\r\n")
            } else if !answered {
                answered = true;
                reply.replace("{tag}", &tag)
            } else {
                format!("{tag} BAD unexpected\r\n")
            };
            write.write_all(answer.as_bytes()).await.unwrap();
            if answered && hang_up {
                return;
            }
            line.clear();
        }
    });
    async_imap::Client::new(client)
        .login("alice", "secret")
        .await
        .map_err(|(error, _)| error)
        .unwrap()
}

#[tokio::test]
async fn a_select_cut_off_by_the_server_is_a_lost_connection_not_an_empty_mailbox() {
    let mut session = scripted_session("* 147 EXISTS\r\n", true).await;
    let mut poisoned = false;
    let result = select_complete(&mut session, &mut poisoned, "INBOX", false).await;
    assert!(matches!(result, Err(Error::Network(_))), "{result:?}");
    assert!(poisoned);
}

#[tokio::test]
async fn a_complete_select_reports_its_uidvalidity() {
    let reply = "* 147 EXISTS\r\n* OK [UIDVALIDITY 1794294172] UIDs valid\r\n* OK [UIDNEXT 148] next\r\n{tag} OK [READ-WRITE] SELECT completed\r\n";
    let mut session = scripted_session(reply, false).await;
    let mut poisoned = false;
    let mailbox = select_complete(&mut session, &mut poisoned, "INBOX", false)
        .await
        .unwrap();
    assert_eq!(
        (mailbox.exists, mailbox.uid_validity),
        (147, Some(1_794_294_172))
    );
}

#[tokio::test]
async fn the_selected_mailbox_status_includes_mail_delivered_since_it_was_selected() {
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client, server) = tokio::io::duplex(4096);
    tokio::spawn(async move {
        let (read, mut write) = tokio::io::split(server);
        let mut read = BufReader::new(read);
        let mut line = String::new();
        let mut uid_next = 16;
        while read.read_line(&mut line).await.unwrap_or(0) > 0 {
            let tag = line.split(' ').next().unwrap_or_default().to_owned();
            let answer = if line.contains("NOOP") {
                uid_next = 17;
                format!("* 16 EXISTS\r\n{tag} OK NOOP completed\r\n")
            } else if line.contains("STATUS") {
                format!(
                    "* STATUS INBOX (MESSAGES {} UIDNEXT {uid_next} UIDVALIDITY 1)\r\n{tag} OK STATUS completed\r\n",
                    uid_next - 1
                )
            } else {
                format!("{tag} OK completed\r\n")
            };
            write.write_all(answer.as_bytes()).await.unwrap();
            line.clear();
        }
    });
    let mut session = async_imap::Client::new(client)
        .login("alice", "secret")
        .await
        .map_err(|(error, _)| error)
        .unwrap();
    let mut poisoned = false;
    let mailbox = status_complete(
        &mut session,
        &mut poisoned,
        "INBOX",
        "(MESSAGES UIDNEXT UIDVALIDITY)",
        true,
    )
    .await
    .unwrap();
    assert_eq!((mailbox.exists, mailbox.uid_next), (16, Some(17)));
}

#[tokio::test]
async fn a_search_cut_off_by_the_server_is_a_lost_connection_not_an_empty_result() {
    let mut session = scripted_session("", true).await;
    let mut poisoned = false;
    let result = search_complete(&mut session, &mut poisoned, "SINCE 01-Oct-2026".into()).await;
    assert!(matches!(result, Err(Error::Network(_))), "{result:?}");
    assert!(poisoned);
}

#[tokio::test]
async fn a_search_that_found_nothing_stays_empty() {
    let mut session = scripted_session("* SEARCH\r\n{tag} OK SEARCH completed\r\n", false).await;
    let mut poisoned = false;
    let uids = search_complete(&mut session, &mut poisoned, "SINCE 01-Oct-2026".into())
        .await
        .unwrap();
    assert!(uids.is_empty());
}

#[tokio::test]
async fn append_waits_past_untagged_responses_for_the_continuation() {
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client, server) = tokio::io::duplex(4096);
    let server = tokio::spawn(async move {
        let (read, mut write) = tokio::io::split(server);
        let mut read = BufReader::new(read);
        let mut line = String::new();
        read.read_line(&mut line).await.unwrap();
        let tag = line.split(' ').next().unwrap().to_owned();
        write
            .write_all(format!("{tag} OK LOGIN completed\r\n").as_bytes())
            .await
            .unwrap();
        line.clear();
        read.read_line(&mut line).await.unwrap();
        let tag = line.split(' ').next().unwrap().to_owned();
        assert!(line.ends_with("APPEND \"Sent\" (\\Seen) {5}\r\n"), "{line}");
        write
            .write_all(b"* 146 EXISTS\r\n* 1 RECENT\r\n+ Ready\r\n")
            .await
            .unwrap();
        let mut literal = [0u8; 7];
        read.read_exact(&mut literal).await.unwrap();
        write
            .write_all(format!("{tag} OK APPEND completed\r\n").as_bytes())
            .await
            .unwrap();
        literal
    });
    let mut session = async_imap::Client::new(client)
        .login("alice", "secret")
        .await
        .map_err(|(error, _)| error)
        .unwrap();

    append_flagged(&mut session, "Sent", "\\Seen", b"hello")
        .await
        .unwrap();

    assert_eq!(&server.await.unwrap(), b"hello\r\n");
}

#[test]
fn a_server_preview_is_read_past_a_header_literal_that_mentions_it() {
    let header = "Subject: PREVIEW \"fake\"\r\n\r\n";
    let raw = format!(
        "* 1 FETCH (UID 7 FLAGS (\\Seen) BODY[HEADER.FIELDS (SUBJECT DATE)] {{{}}}\r\n{header} PREVIEW \"Hello \\\"Carol\\\" \\\\o/\")\r\n",
        header.len()
    );
    assert_eq!(
        preview_in(raw.as_bytes()).as_deref(),
        Some("Hello \"Carol\" \\o/")
    );
}

#[test]
fn a_server_preview_can_come_as_a_literal_or_be_nil() {
    let text = "Déjà vu";
    let literal = format!("* 2 FETCH (PREVIEW {{{}}}\r\n{text} UID 8)\r\n", text.len());
    assert_eq!(preview_in(literal.as_bytes()).as_deref(), Some(text));
    assert_eq!(preview_in(b"* 3 FETCH (UID 9 PREVIEW NIL)\r\n"), None);
    assert_eq!(preview_in(b"* 4 FETCH (UID 10 FLAGS ())\r\n"), None);
}

#[tokio::test]
async fn summaries_take_the_preview_the_server_made() {
    let reply = "* 1 FETCH (UID 7 FLAGS (\\Seen) INTERNALDATE \"24-Nov-2026 10:00:00 +0000\" RFC822.SIZE 2900 BODY[HEADER.FIELDS (SUBJECT)] {21}\r\nSubject: Hi there\r\n\r\n PREVIEW \"Lunch at noon?\")\r\n* 2 FETCH (UID 99 FLAGS (\\Flagged))\r\n{tag} OK FETCH completed\r\n";
    let mut session = scripted_session(reply, false).await;
    let summaries = timed(fetch_summaries_with_preview(&mut session, &[7], true))
        .await
        .unwrap();
    assert_eq!(summaries.len(), 1);
    let summary = &summaries[0];
    assert_eq!((summary.uid, summary.size), (7, 2900));
    assert!(summary.flags.seen && !summary.flags.flagged);
    assert_eq!(summary.internal_date, Some(1_795_514_400_000));
    assert_eq!(summary.header, b"Subject: Hi there\r\n\r\n");
    assert!(summary.text.is_empty());
    assert_eq!(summary.preview.as_deref(), Some("Lunch at noon?"));
}

#[tokio::test]
async fn a_message_answered_in_several_fetch_responses_makes_one_summary() {
    let reply = "* 1 FETCH (UID 7 RFC822.SIZE 2900 BODY[HEADER.FIELDS (SUBJECT)] {21}\r\nSubject: Hi there\r\n\r\n)\r\n* 1 FETCH (UID 7 FLAGS (\\Seen) PREVIEW \"Lunch at noon?\")\r\n{tag} OK FETCH completed\r\n";
    let mut session = scripted_session(reply, false).await;
    let summaries = timed(fetch_summaries_with_preview(&mut session, &[7], true))
        .await
        .unwrap();
    assert_eq!(summaries.len(), 1);
    assert!(summaries[0].flags.seen);
    assert_eq!(summaries[0].header, b"Subject: Hi there\r\n\r\n");
    assert_eq!(summaries[0].preview.as_deref(), Some("Lunch at noon?"));
}

#[tokio::test]
async fn a_refused_preview_fetch_is_a_server_error() {
    let mut session = scripted_session("{tag} NO [SERVERBUG] preview failed\r\n", false).await;
    let result = timed(fetch_summaries_with_preview(&mut session, &[7], true)).await;
    assert!(matches!(result, Err(Error::Server(_))), "{result:?}");
}

#[test]
fn body_structure_has_calendar_detects_calendar_parts_without_marking_inline_as_attachment() {
    use async_imap::imap_proto::{
        BodyContentCommon, BodyContentSinglePart, BodyStructure, ContentDisposition,
        ContentEncoding, ContentType,
    };
    use std::borrow::Cow;

    let single_part = || BodyContentSinglePart {
        id: None,
        md5: None,
        description: None,
        transfer_encoding: ContentEncoding::SevenBit,
        octets: 256,
    };

    let inline_calendar = BodyStructure::Text {
        common: BodyContentCommon {
            ty: ContentType {
                ty: Cow::Borrowed("TEXT"),
                subtype: Cow::Borrowed("CALENDAR"),
                params: Some(vec![(Cow::Borrowed("method"), Cow::Borrowed("REQUEST"))]),
            },
            disposition: Some(ContentDisposition {
                ty: Cow::Borrowed("INLINE"),
                params: None,
            }),
            language: None,
            location: None,
        },
        other: single_part(),
        lines: 12,
        extension: None,
    };
    assert!(body_structure_has_calendar(&inline_calendar));
    assert!(!body_structure_has_attachment(&inline_calendar));

    let app_ics = BodyStructure::Basic {
        common: BodyContentCommon {
            ty: ContentType {
                ty: Cow::Borrowed("APPLICATION"),
                subtype: Cow::Borrowed("ICS"),
                params: None,
            },
            disposition: None,
            language: None,
            location: None,
        },
        other: single_part(),
        extension: None,
    };
    assert!(body_structure_has_calendar(&app_ics));

    let octet_with_ics_disposition = BodyStructure::Basic {
        common: BodyContentCommon {
            ty: ContentType {
                ty: Cow::Borrowed("APPLICATION"),
                subtype: Cow::Borrowed("OCTET-STREAM"),
                params: None,
            },
            disposition: Some(ContentDisposition {
                ty: Cow::Borrowed("ATTACHMENT"),
                params: Some(vec![(
                    Cow::Borrowed("filename"),
                    Cow::Borrowed("standup.ICS"),
                )]),
            }),
            language: None,
            location: None,
        },
        other: single_part(),
        extension: None,
    };
    assert!(body_structure_has_calendar(&octet_with_ics_disposition));
    assert!(body_structure_has_attachment(&octet_with_ics_disposition));

    let octet_with_ics_type_param = BodyStructure::Basic {
        common: BodyContentCommon {
            ty: ContentType {
                ty: Cow::Borrowed("APPLICATION"),
                subtype: Cow::Borrowed("OCTET-STREAM"),
                params: Some(vec![(Cow::Borrowed("name"), Cow::Borrowed("invite.ics"))]),
            },
            disposition: None,
            language: None,
            location: None,
        },
        other: single_part(),
        extension: None,
    };
    assert!(body_structure_has_calendar(&octet_with_ics_type_param));

    let plain_text = BodyStructure::Text {
        common: BodyContentCommon {
            ty: ContentType {
                ty: Cow::Borrowed("TEXT"),
                subtype: Cow::Borrowed("PLAIN"),
                params: None,
            },
            disposition: None,
            language: None,
            location: None,
        },
        other: single_part(),
        lines: 4,
        extension: None,
    };
    assert!(!body_structure_has_calendar(&plain_text));

    let multipart = BodyStructure::Multipart {
        common: BodyContentCommon {
            ty: ContentType {
                ty: Cow::Borrowed("MULTIPART"),
                subtype: Cow::Borrowed("ALTERNATIVE"),
                params: None,
            },
            disposition: None,
            language: None,
            location: None,
        },
        bodies: vec![plain_text, inline_calendar],
        extension: None,
    };
    assert!(body_structure_has_calendar(&multipart));
    assert!(!body_structure_has_attachment(&multipart));
}

#[tokio::test]
async fn summary_fetch_with_preview_detects_calendar_from_bodystructure() {
    let reply = "* 1 FETCH (UID 7 FLAGS () BODYSTRUCTURE ((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 12 1 NIL NIL NIL NIL)(\"TEXT\" \"CALENDAR\" (\"METHOD\" \"REQUEST\") NIL NIL \"7BIT\" 120 8 NIL (\"INLINE\" NIL) NIL NIL) \"ALTERNATIVE\" (\"BOUNDARY\" \"b\") NIL NIL NIL) BODY[HEADER.FIELDS (SUBJECT)] {22}\r\nSubject: Team sync\r\n\r\n PREVIEW \"Join at 10am\")\r\n{tag} OK FETCH completed\r\n";
    let mut session = scripted_session(reply, false).await;
    let summaries = timed(fetch_summaries_with_preview(&mut session, &[7], true))
        .await
        .unwrap();
    assert_eq!(summaries.len(), 1);
    assert_eq!(summaries[0].has_calendar, Some(true));
    assert_eq!(summaries[0].has_attachment, Some(false));
}

#[test]
fn validate_section_accepts_rfc3501_sections_and_rejects_injection() {
    assert_eq!(validate_section("1").unwrap(), vec![1]);
    assert_eq!(validate_section("2.1.3").unwrap(), vec![2, 1, 3]);
    assert!(validate_section("").is_err());
    assert!(validate_section("0").is_err());
    assert!(validate_section("1.0").is_err());
    assert!(validate_section("01").is_err());
    assert!(validate_section("1.").is_err());
    assert!(validate_section(".1").is_err());
    assert!(validate_section("1] (BODY[]").is_err());
    assert!(validate_section("1\r\nA2 LOGOUT").is_err());
    let deep = vec!["1"; MAX_BODYSTRUCTURE_DEPTH + 1].join(".");
    assert!(validate_section(&deep).is_err());
}

#[tokio::test]
async fn fetch_body_structure_parses_nested_multipart_and_message_rfc822() {
    // multipart/mixed:
    //   1: multipart/alternative
    //      1.1: text/plain
    //      1.2: multipart/related
    //           1.2.1: text/html
    //           1.2.2: image/png (inline cid)
    //   2: application/pdf (base64, report.pdf)
    //   3: text/csv (quoted-printable, data.csv)
    //   4: message/rfc822 (7bit, forwarded message)
    let bs = concat!(
        "(",
        "(",
        "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 12 1 NIL NIL NIL NIL)",
        "(",
        "(\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"QUOTED-PRINTABLE\" 40 2 NIL NIL NIL NIL)",
        "(\"IMAGE\" \"PNG\" (\"NAME\" \"logo.png\") \"<logo@cid>\" NIL \"BASE64\" 120 NIL (\"INLINE\" (\"FILENAME\" \"logo.png\")) NIL NIL)",
        " \"RELATED\" (\"BOUNDARY\" \"rel\") NIL NIL NIL",
        ")",
        " \"ALTERNATIVE\" (\"BOUNDARY\" \"alt\") NIL NIL NIL",
        ")",
        "(\"APPLICATION\" \"PDF\" (\"NAME\" \"report.pdf\") NIL NIL \"BASE64\" 4096 NIL (\"ATTACHMENT\" (\"FILENAME\" \"report.pdf\")) NIL NIL)",
        "(\"TEXT\" \"CSV\" (\"CHARSET\" \"UTF-8\" \"NAME\" \"data.csv\") NIL NIL \"QUOTED-PRINTABLE\" 512 10 NIL (\"ATTACHMENT\" (\"FILENAME\" \"data.csv\")) NIL NIL)",
        "(\"MESSAGE\" \"RFC822\" NIL NIL NIL \"7BIT\" 2048 (\"Mon, 1 Jan 2026 00:00:00 +0000\" \"Fwd: Hi\" NIL NIL NIL NIL NIL NIL NIL NIL) (\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 5 1 NIL NIL NIL NIL) 20 NIL (\"ATTACHMENT\" NIL) NIL NIL)",
        " \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL",
        ")"
    );
    let reply = format!("* 1 FETCH (UID 42 BODYSTRUCTURE {bs})\r\n{{tag}} OK FETCH completed\r\n");
    let reply_static: &'static str = Box::leak(reply.into_boxed_str());
    let mut session = scripted_session(reply_static, false).await;
    let mut poisoned = false;
    let parts = fetch_body_structure_on_session(&mut session, &mut poisoned, 42, NETWORK_TIMEOUT)
        .await
        .unwrap()
        .expect("expected parsed BODYSTRUCTURE parts");
    assert!(!poisoned);

    let summary: Vec<(&str, &str, &str, Option<&str>, bool)> = parts
        .iter()
        .map(|p| {
            (
                p.section.as_str(),
                p.mime_type.as_str(),
                p.transfer_encoding.as_str(),
                p.filename.as_deref(),
                p.is_attachment,
            )
        })
        .collect();
    assert_eq!(
        summary,
        vec![
            ("1.1", "text/plain", "7bit", None, false),
            ("1.2.1", "text/html", "quoted-printable", None, false),
            ("1.2.2", "image/png", "base64", Some("logo.png"), true),
            ("2", "application/pdf", "base64", Some("report.pdf"), true),
            ("3", "text/csv", "quoted-printable", Some("data.csv"), true),
            ("4", "message/rfc822", "7bit", None, true),
        ]
    );
}

#[tokio::test]
async fn fetch_section_uses_body_peek_section_and_enforces_max_bytes() {
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client_stream, server_stream) = tokio::io::duplex(4096);
    let server = tokio::spawn(async move {
        let (read_half, mut write_half) = tokio::io::split(server_stream);
        let mut reader = BufReader::new(read_half);
        write_half.write_all(b"* OK ready\r\n").await.unwrap();
        let mut commands = Vec::new();
        let mut line = String::new();
        while reader.read_line(&mut line).await.unwrap() > 0 {
            let trimmed = line.trim().to_owned();
            let tag = trimmed.split_whitespace().next().unwrap_or("A0").to_owned();
            commands.push(trimmed.clone());
            if trimmed.contains("BODY.PEEK[2.1]<0.11>") {
                write_half
                    .write_all(
                        format!(
                            "* 1 FETCH (UID 42 BODY[2.1]<0> {{5}}\r\nhello)\r\n{tag} OK done\r\n"
                        )
                        .as_bytes(),
                    )
                    .await
                    .unwrap();
            } else if trimmed.contains("BODY.PEEK[3]<0.11>") {
                write_half
                    .write_all(
                        format!(
                            "* 1 FETCH (UID 42 BODY[3]<0> {{11}}\r\n0123456789X)\r\n{tag} OK done\r\n"
                        )
                        .as_bytes(),
                    )
                    .await
                    .unwrap();
            } else {
                write_half
                    .write_all(format!("{tag} OK done\r\n").as_bytes())
                    .await
                    .unwrap();
            }
            line.clear();
        }
        commands
    });

    let client = async_imap::Client::new(client_stream);
    let mut session = client.login("user", "pass").await.unwrap();
    let mut poisoned = false;

    let bytes =
        fetch_section_on_session(&mut session, &mut poisoned, 42, "2.1", 10, NETWORK_TIMEOUT)
            .await
            .unwrap();
    assert_eq!(bytes, b"hello");
    assert!(!poisoned);

    let err = fetch_section_on_session(&mut session, &mut poisoned, 42, "3", 10, NETWORK_TIMEOUT)
        .await
        .unwrap_err();
    assert!(
        matches!(err, Error::Server(ref m) if m.contains("maximum size")),
        "{err:?}"
    );
    assert!(!poisoned);

    drop(session);
    let commands = server.await.unwrap();
    assert!(
        commands
            .iter()
            .any(|c| c.contains("UID FETCH 42 (UID BODY.PEEK[2.1]<0.11>)")),
        "expected section peek fetch command, got {commands:?}"
    );
    assert!(
        !commands.iter().any(|c| c.contains("BODY.PEEK[]")),
        "must not issue full-message BODY.PEEK[], got {commands:?}"
    );
}

#[tokio::test]
async fn fetch_sections_batches_single_uid_fetch_handles_split_responses_and_isolates_max_bytes() {
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client_stream, server_stream) = tokio::io::duplex(8192);
    let server = tokio::spawn(async move {
        let (read_half, mut write_half) = tokio::io::split(server_stream);
        let mut reader = BufReader::new(read_half);
        write_half.write_all(b"* OK ready\r\n").await.unwrap();
        let mut commands = Vec::new();
        let mut line = String::new();
        while reader.read_line(&mut line).await.unwrap() > 0 {
            let trimmed = line.trim().to_owned();
            let tag = trimmed.split_whitespace().next().unwrap_or("A0").to_owned();
            commands.push(trimmed.clone());
            if trimmed.contains("BODY.PEEK[2]<0.11> BODY.PEEK[3]<0.11> BODY.PEEK[4.1]<0.11>") {
                // Split response across multiple untagged * FETCH lines, with section 3 oversized
                // and an unrelated UID 999 response that must be ignored.
                write_half
                    .write_all(
                        format!(
                            "* 99 FETCH (UID 999 BODY[2]<0> {{5}}\r\nwrong)\r\n\
                             * 1 FETCH (UID 42 BODY[2]<0> {{5}}\r\nalpha)\r\n\
                             * 1 FETCH (UID 42 BODY[3]<0> {{11}}\r\n0123456789X BODY[4.1]<0> {{4}}\r\nbeta)\r\n\
                             {tag} OK done\r\n"
                        )
                        .as_bytes(),
                    )
                    .await
                    .unwrap();
            } else if trimmed.contains("BODY.PEEK[2] BODY.PEEK[3]") {
                write_half
                    .write_all(
                        format!(
                            "* 1 FETCH (UID 42 BODY[2] {{5}}\r\ngamma BODY[3] {{5}}\r\ndelta)\r\n\
                             {tag} OK done\r\n"
                        )
                        .as_bytes(),
                    )
                    .await
                    .unwrap();
            } else {
                write_half
                    .write_all(format!("{tag} OK done\r\n").as_bytes())
                    .await
                    .unwrap();
            }
            line.clear();
        }
        commands
    });

    let client = async_imap::Client::new(client_stream);
    let mut session = client.login("user", "pass").await.unwrap();
    let mut poisoned = false;

    // Duplicate section "2" is deduplicated while preserving order.
    let results = fetch_sections_on_session(
        &mut session,
        &mut poisoned,
        42,
        &["2", "3", "2", "4.1"],
        10,
        NETWORK_TIMEOUT,
    )
    .await
    .unwrap();
    assert!(!poisoned);
    assert_eq!(results.len(), 3);
    assert_eq!(results["2"].as_ref().unwrap(), b"alpha");
    assert!(
        matches!(results["3"], Err(Error::Server(ref m)) if m.contains("maximum size")),
        "{:?}",
        results["3"]
    );
    assert_eq!(results["4.1"].as_ref().unwrap(), b"beta");

    // Non-partial mode omits <0.limit>.
    let non_partial = fetch_sections_with_mode(
        &mut session,
        &mut poisoned,
        42,
        &["2", "3"],
        10,
        NETWORK_TIMEOUT,
        false,
    )
    .await
    .unwrap();
    assert!(!poisoned);
    assert_eq!(non_partial["2"].as_ref().unwrap(), b"gamma");
    assert_eq!(non_partial["3"].as_ref().unwrap(), b"delta");

    // Empty section list sends no command.
    let empty =
        fetch_sections_on_session(&mut session, &mut poisoned, 42, &[], 10, NETWORK_TIMEOUT)
            .await
            .unwrap();
    assert!(empty.is_empty());

    // Invalid section token is rejected before sending any command.
    let invalid = fetch_sections_on_session(
        &mut session,
        &mut poisoned,
        42,
        &["2", "3] BAD"],
        10,
        NETWORK_TIMEOUT,
    )
    .await
    .unwrap_err();
    assert!(matches!(invalid, Error::InvalidInput(_)), "{invalid:?}");

    drop(session);
    let commands = server.await.unwrap();
    assert!(
        commands.iter().any(|c| {
            c.contains(
                "UID FETCH 42 (UID BODY.PEEK[2]<0.11> BODY.PEEK[3]<0.11> BODY.PEEK[4.1]<0.11>)",
            )
        }),
        "expected single multi-section UID FETCH command, got {commands:?}"
    );
    assert!(
        commands
            .iter()
            .any(|c| c.contains("UID FETCH 42 (UID BODY.PEEK[2] BODY.PEEK[3])")),
        "expected non-partial multi-section UID FETCH command, got {commands:?}"
    );
    assert!(
        !commands.iter().any(|c| c.contains("BAD")),
        "invalid section must not be sent over wire, got {commands:?}"
    );
}

#[tokio::test]
async fn empty_uid_search_sends_zero_noop_commands() {
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client, server) = tokio::io::duplex(4096);
    let server_task = tokio::spawn(async move {
        let (read, mut write) = tokio::io::split(server);
        let mut read = BufReader::new(read);
        let mut line = String::new();
        let mut commands = Vec::new();
        while read.read_line(&mut line).await.unwrap_or(0) > 0 {
            let trimmed = line.trim().to_owned();
            let tag = trimmed.split(' ').next().unwrap_or_default().to_owned();
            if trimmed.contains(" LOGIN ") {
                write
                    .write_all(format!("{tag} OK LOGIN completed\r\n").as_bytes())
                    .await
                    .unwrap();
            } else {
                commands.push(trimmed.clone());
                if trimmed.contains("UID SEARCH") {
                    write
                        .write_all(format!("* SEARCH\r\n{tag} OK SEARCH completed\r\n").as_bytes())
                        .await
                        .unwrap();
                } else {
                    write
                        .write_all(format!("{tag} OK completed\r\n").as_bytes())
                        .await
                        .unwrap();
                }
            }
            line.clear();
        }
        commands
    });

    let mut session = async_imap::Client::new(client)
        .login("alice", "secret")
        .await
        .map_err(|(error, _)| error)
        .unwrap();
    let mut poisoned = false;
    let uids = search_complete(&mut session, &mut poisoned, "UNSEEN UNDELETED".into())
        .await
        .unwrap();
    drop(session);

    let commands = server_task.await.unwrap();
    assert!(uids.is_empty());
    assert!(!poisoned);
    assert_eq!(
        commands.len(),
        1,
        "expected exactly 1 command: {commands:?}"
    );
    assert!(commands[0].ends_with("UID SEARCH UNSEEN UNDELETED"));
    assert!(
        !commands.iter().any(|cmd| cmd.contains("NOOP")),
        "empty UID SEARCH must not send trailing NOOP: {commands:?}"
    );
}

#[tokio::test]
async fn uid_search_eof_after_untagged_search_returns_network_error_and_poisons() {
    let mut session = scripted_session("* SEARCH 4 9\r\n", true).await;
    let mut poisoned = false;
    let result = search_complete(&mut session, &mut poisoned, "UNSEEN".into()).await;
    assert!(matches!(result, Err(Error::Network(_))), "{result:?}");
    assert!(poisoned);
}

#[tokio::test]
async fn uid_search_collects_multiple_search_lines_and_reports_server_no() {
    let mut session = scripted_session(
        "* SEARCH 3 7\r\n* SEARCH 12\r\n{tag} OK SEARCH completed\r\n",
        false,
    )
    .await;
    let mut poisoned = false;
    let uids = search_complete(&mut session, &mut poisoned, "ALL".into())
        .await
        .unwrap();
    assert!(!poisoned);
    assert_eq!(uids, HashSet::from([3, 7, 12]));

    let mut session = scripted_session("{tag} NO search rejected\r\n", false).await;
    let mut poisoned = false;
    let err = search_complete(&mut session, &mut poisoned, "ALL".into()).await;
    assert!(matches!(err, Err(Error::Server(_))), "{err:?}");
    assert!(!poisoned);
}

#[test]
fn batched_message_id_search_queries_use_or_terms_validate_and_chunk() {
    assert!(
        build_message_id_search_queries(&[], 2048)
            .unwrap()
            .is_empty()
    );

    let single = build_message_id_search_queries(&["a@x"], 2048).unwrap();
    assert_eq!(single, vec!["HEADER Message-ID \"<a@x>\""]);

    let combined =
        build_message_id_search_queries(&["a@x", "b@x", "a@x", "c\"d\\e@x"], 2048).unwrap();
    assert_eq!(
        combined,
        vec![
            "OR HEADER Message-ID \"<a@x>\" OR HEADER Message-ID \"<b@x>\" HEADER Message-ID \"<c\\\"d\\\\e@x>\""
        ]
    );

    // Bounded chunking respects max_query_bytes.
    let ids = [
        "m1@example.com",
        "m2@example.com",
        "m3@example.com",
        "m4@example.com",
    ];
    let chunked = build_message_id_search_queries(&ids, 90).unwrap();
    assert_eq!(chunked.len(), 2, "{chunked:?}");
    assert!(chunked.iter().all(|q| q.len() <= 90), "{chunked:?}");

    // Sanitization rejects unsafe Message-IDs even when batched.
    assert!(matches!(
        build_message_id_search_queries(&["ok@x", "bad\r\nA2 LOGOUT"], 2048),
        Err(Error::InvalidInput(_))
    ));
    assert!(matches!(
        build_message_id_search_queries(&["<wrapped@x>"], 2048),
        Err(Error::InvalidInput(_))
    ));
}

#[tokio::test]
async fn fetch_message_id_headers_parses_uid_and_header_bytes() {
    let h1 = "Message-ID: <a@example.com>\r\n\r\n";
    let h2 = "Message-ID: <b@example.com>\r\n\r\n";
    let reply = Box::leak(
        format!(
            "* 1 FETCH (UID 4 BODY[HEADER.FIELDS (MESSAGE-ID)] {{{}}}\r\n{h1})\r\n\
             * 2 FETCH (UID 9 BODY[HEADER.FIELDS (MESSAGE-ID)] {{{}}}\r\n{h2})\r\n\
             {{tag}} OK FETCH completed\r\n",
            h1.len(),
            h2.len()
        )
        .into_boxed_str(),
    );
    let mut session = scripted_session(reply, false).await;
    let mut poisoned = false;
    let headers = fetch_message_id_headers_on_session(&mut session, &mut poisoned, &[4, 9])
        .await
        .unwrap();
    assert!(!poisoned);
    assert_eq!(
        headers,
        vec![(4, h1.as_bytes().to_vec()), (9, h2.as_bytes().to_vec())]
    );
}

#[tokio::test]
async fn fetch_body_structure_extracts_charset_and_rfc2231_continuations() {
    let bs = concat!(
        "(",
        "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"Shift_JIS\") NIL NIL \"7BIT\" 12 1 NIL NIL NIL NIL)",
        "(\"TEXT\" \"HTML\" (\"charset\" \"UTF-8\") NIL NIL \"QUOTED-PRINTABLE\" 40 2 NIL NIL NIL NIL)",
        "(\"APPLICATION\" \"PDF\" NIL NIL NIL \"BASE64\" 4096 NIL (\"ATTACHMENT\" (\"FILENAME*0*\" \"UTF-8''%E6%B5%8B\" \"FILENAME*1*\" \"%E8%AF%95.pdf\")) NIL NIL)",
        " \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL",
        ")"
    );
    let reply = format!("* 1 FETCH (UID 55 BODYSTRUCTURE {bs})\r\n{{tag}} OK FETCH completed\r\n");
    let reply_static: &'static str = Box::leak(reply.into_boxed_str());
    let mut session = scripted_session(reply_static, false).await;
    let mut poisoned = false;
    let parts = fetch_body_structure_on_session(&mut session, &mut poisoned, 55, NETWORK_TIMEOUT)
        .await
        .unwrap()
        .expect("expected parsed BODYSTRUCTURE");
    assert!(!poisoned);
    assert_eq!(parts.len(), 3);
    assert_eq!(parts[0].charset.as_deref(), Some("Shift_JIS"));
    assert_eq!(parts[1].charset.as_deref(), Some("UTF-8"));
    assert_eq!(parts[2].charset, None);
    assert_eq!(
        parts[2].filename.as_deref(),
        Some("UTF-8''%E6%B5%8B%E8%AF%95.pdf")
    );
}

#[tokio::test]
async fn fetch_sections_batches_header_and_numbered_parts_in_single_uid_fetch() {
    use tokio::io::{AsyncBufReadExt, BufReader};

    let (client_stream, server_stream) = tokio::io::duplex(8192);
    let server = tokio::spawn(async move {
        let (read_half, mut write_half) = tokio::io::split(server_stream);
        let mut reader = BufReader::new(read_half);
        write_half.write_all(b"* OK ready\r\n").await.unwrap();
        let mut commands = Vec::new();
        let mut line = String::new();
        while reader.read_line(&mut line).await.unwrap() > 0 {
            let trimmed = line.trim().to_owned();
            let tag = trimmed.split_whitespace().next().unwrap_or("A0").to_owned();
            commands.push(trimmed.clone());
            if trimmed
                .contains("BODY.PEEK[HEADER]<0.1025> BODY.PEEK[1.1]<0.1025> BODY.PEEK[1.2]<0.1025>")
            {
                let hdr = b"From: a@example.com\r\nSubject: Hi\r\n\r\n";
                let plain = b"Hello plain";
                let html = b"<p>Hello html</p>";
                let resp = format!(
                    "* 1 FETCH (UID 42 BODY[HEADER]<0> {{{}}}\r\n{} BODY[1.1]<0> {{{}}}\r\n{} BODY[1.2]<0> {{{}}}\r\n{})\r\n{tag} OK done\r\n",
                    hdr.len(),
                    std::str::from_utf8(hdr).unwrap(),
                    plain.len(),
                    std::str::from_utf8(plain).unwrap(),
                    html.len(),
                    std::str::from_utf8(html).unwrap(),
                );
                write_half.write_all(resp.as_bytes()).await.unwrap();
            } else if trimmed.contains("BODY.PEEK[HEADER] BODY.PEEK[1]") {
                let hdr = b"Subject: Non-partial\r\n\r\n";
                let body = b"Body";
                let resp = format!(
                    "* 1 FETCH (UID 42 BODY[HEADER] {{{}}}\r\n{} BODY[1] {{{}}}\r\n{})\r\n{tag} OK done\r\n",
                    hdr.len(),
                    std::str::from_utf8(hdr).unwrap(),
                    body.len(),
                    std::str::from_utf8(body).unwrap(),
                );
                write_half.write_all(resp.as_bytes()).await.unwrap();
            } else {
                write_half
                    .write_all(format!("{tag} OK done\r\n").as_bytes())
                    .await
                    .unwrap();
            }
            line.clear();
        }
        commands
    });

    let client = async_imap::Client::new(client_stream);
    let mut session = client.login("user", "pass").await.unwrap();
    let mut poisoned = false;

    let fetched = fetch_sections_on_session(
        &mut session,
        &mut poisoned,
        42,
        &["HEADER", "1.1", "1.2"],
        1024,
        NETWORK_TIMEOUT,
    )
    .await
    .unwrap();
    assert!(!poisoned);
    assert_eq!(
        fetched["HEADER"].as_ref().unwrap(),
        b"From: a@example.com\r\nSubject: Hi\r\n\r\n"
    );
    assert_eq!(fetched["1.1"].as_ref().unwrap(), b"Hello plain");
    assert_eq!(fetched["1.2"].as_ref().unwrap(), b"<p>Hello html</p>");

    let non_partial = fetch_sections_with_mode(
        &mut session,
        &mut poisoned,
        42,
        &["HEADER", "1"],
        1024,
        NETWORK_TIMEOUT,
        false,
    )
    .await
    .unwrap();
    assert!(!poisoned);
    assert_eq!(
        non_partial["HEADER"].as_ref().unwrap(),
        b"Subject: Non-partial\r\n\r\n"
    );
    assert_eq!(non_partial["1"].as_ref().unwrap(), b"Body");

    drop(session);
    let commands = server.await.unwrap();
    assert!(commands.iter().any(|c| {
        c.contains("UID FETCH 42 (UID BODY.PEEK[HEADER]<0.1025> BODY.PEEK[1.1]<0.1025> BODY.PEEK[1.2]<0.1025>)")
    }));
    assert!(
        commands
            .iter()
            .any(|c| { c.contains("UID FETCH 42 (UID BODY.PEEK[HEADER] BODY.PEEK[1])") })
    );
}
