use super::*;

const HEADER: &[u8] = b"From: =?UTF-8?Q?Ren=C3=A9e?= <renee@example.com>\r\n\
To: bob@example.com\r\n\
Subject: Hello\r\n\
Message-ID: <reply@example.com>\r\n\
References: <root@example.com> <middle@example.com>\r\n\
In-Reply-To: <middle@example.com>\r\n\
Date: Tue, 3 Nov 2026 10:00:00 +0000\r\n\
Content-Type: multipart/alternative; boundary=\"b\"\r\n\r\n";

#[test]
fn summary_extracts_threading_headers_and_preview_from_a_truncated_body() {
    let text = b"--b\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nBonjour   Bob,\r\nvoici le\r\n--b\r\nContent-Type: text/html\r\n\r\n<p>trunc";
    let headers = parse_summary(HEADER, text);
    assert_eq!(headers.from[0].name.as_deref(), Some("Renée"));
    assert_eq!(headers.thread_root(), Some("root@example.com"));
    assert_eq!(headers.in_reply_to.as_deref(), Some("middle@example.com"));
    assert_eq!(headers.preview.as_deref(), Some("Bonjour Bob, voici le"));
    assert!(!headers.has_attachment);
}

#[test]
fn summary_keeps_the_sender_behind_an_alias_service() {
    let header = b"From: \"Claire - claire at atlas.example\" <reply+abc@simplelogin.co>\r\n\
X-SimpleLogin-Original-From: =?utf-8?q?Claire_Dubois?= <Claire@Atlas.example>\r\n\r\n";
    let headers = parse_summary(header, b"");
    assert_eq!(headers.from[0].email, "reply+abc@simplelogin.co");
    assert_eq!(
        headers.original_sender.as_deref(),
        Some("Claire@Atlas.example")
    );
    assert_eq!(parse_summary(HEADER, b"").original_sender, None);

    let header = b"From: <shop+hello=store.example@johndoe.addy.io>\r\n\
X-AnonAddy-Original-Sender: hello@store.example\r\n\r\n";
    assert_eq!(
        parse_summary(header, b"").original_sender.as_deref(),
        Some("hello@store.example")
    );
}

#[test]
fn summary_decodes_multi_byte_charsets() {
    let header = b"From: =?ISO-2022-JP?B?GyRCOzNFRBsoQiAbJEJCQE86GyhC?= <yamada@example.jp>\r\n\
Subject: =?ISO-2022-JP?B?GyRCMnE1RCROJCpDTiRpJDsbKEI=?=\r\n\
Content-Type: text/plain; charset=ISO-2022-JP\r\n\r\n";
    let headers = parse_summary(header, b"\x1b$BL@F|$O\x1b(B10\x1b$B;~$G$9!#\x1b(B");
    assert_eq!(headers.from[0].name.as_deref(), Some("山田 太郎"));
    assert_eq!(headers.subject.as_deref(), Some("会議のお知らせ"));
    assert_eq!(headers.preview.as_deref(), Some("明日は10時です。"));

    let header = b"Content-Type: text/plain; charset=Shift_JIS\r\n\r\n";
    let headers = parse_summary(
        header,
        b"\x90\xbf\x8b\x81\x8f\x91\x82\xcc\x82\xb2\x88\xc4\x93\xe0",
    );
    assert_eq!(headers.preview.as_deref(), Some("請求書のご案内"));

    let header = b"Content-Type: text/plain; charset=ks_c_5601-1987\r\nContent-Transfer-Encoding: base64\r\n\r\n";
    let headers = parse_summary(header, b"yLjAxyDAz8GkIL7Is7s=");
    assert_eq!(headers.preview.as_deref(), Some("회의 일정 안내"));

    let header = b"Content-Type: text/plain; charset=gbk\r\n\r\n";
    let headers = parse_summary(header, b"\xc4\xe3\xba\xc3\xc4");
    assert_eq!(headers.preview.as_deref(), Some("你好"));
}

#[test]
fn render_sanitizes_html_and_flags_remote_images() {
    let raw = b"From: a@example.com\r\nContent-Type: text/html\r\n\r\n<p onclick=\"x()\" style=\"color:red\">Hi<script>alert(1)</script><img src=\"https://t.example/p.gif\"></p>";
    let body = render(raw).unwrap();
    let html = body.html.unwrap();
    assert!(!html.contains("script"));
    assert!(!html.contains("onclick"));
    assert!(html.contains("color:red"));
    assert!(body.has_remote_content);
}

#[test]
fn render_drops_the_document_title() {
    let raw = b"From: a@example.com\r\nContent-Type: text/html\r\n\r\n<html><head><title>Weekly deals</title></head><body><p>Hello</p></body></html>";
    let html = render(raw).unwrap().html.unwrap();
    assert!(!html.contains("Weekly deals"));
    assert!(html.contains("Hello"));
}

#[test]
fn built_reply_keeps_bcc_out_of_the_headers() {
    let from = Address {
        name: Some("Alice".into()),
        email: "alice@example.com".into(),
    };
    let bob = Address {
        name: None,
        email: "bob@example.com".into(),
    };
    let carol = Address {
        name: None,
        email: "carol@example.com".into(),
    };
    let built = build_message(OutgoingMessage {
        message_id: "new@example.com",
        from: &from,
        reply_to: None,
        to: &[bob],
        cc: &[],
        bcc: &[carol],
        subject: "Re: Hello",
        body_text: "Merci !",
        body_html: None,
        in_reply_to: Some("reply@example.com"),
        references: &["root@example.com".into(), "reply@example.com".into()],
        attachments: vec![],
        calendar: None,
        draft: false,
    })
    .unwrap();
    let raw = String::from_utf8(built.raw).unwrap();
    assert!(raw.contains("In-Reply-To: <reply@example.com>"));
    assert!(!raw.contains("carol@example.com"));
    assert_eq!(
        built.recipients,
        vec!["bob@example.com", "carol@example.com"]
    );
}

#[test]
fn bcc_recipients_become_a_header_only_when_asked() {
    let from = Address {
        name: None,
        email: "alice@example.com".into(),
    };
    let bob = Address {
        name: None,
        email: "Bob@example.com".into(),
    };
    let carol = Address {
        name: None,
        email: "carol@example.com".into(),
    };
    let built = build_message(OutgoingMessage {
        message_id: "new@example.com",
        from: &from,
        reply_to: None,
        to: &[bob],
        cc: &[],
        bcc: &[carol],
        subject: "Hello",
        body_text: "Hi",
        body_html: None,
        in_reply_to: None,
        references: &[],
        attachments: vec![],
        calendar: None,
        draft: false,
    })
    .unwrap();
    let raw = String::from_utf8(with_bcc_header(&built.raw, &built.recipients)).unwrap();
    assert!(raw.starts_with("Bcc: carol@example.com\r\n"));
    assert!(!raw.contains("Bcc: carol@example.com, bob"));
    assert_eq!(
        with_bcc_header(&built.raw, &["bob@example.com".into()]),
        built.raw
    );
}

fn with_attachments(attachments: Vec<AttachmentContent>) -> Vec<u8> {
    let from = Address {
        name: Some("Alice".into()),
        email: "alice@example.com".into(),
    };
    let bob = Address {
        name: None,
        email: "bob@example.com".into(),
    };
    build_message(OutgoingMessage {
        message_id: "files@example.com",
        from: &from,
        reply_to: None,
        to: &[bob],
        cc: &[],
        bcc: &[],
        subject: "Documents",
        body_text: "Voici les documents.",
        body_html: None,
        in_reply_to: None,
        references: &[],
        attachments,
        calendar: None,
        draft: false,
    })
    .unwrap()
    .raw
}

#[test]
fn a_reply_with_html_keeps_the_quoted_formatting() {
    let alice = Address {
        name: None,
        email: "alice@example.com".into(),
    };
    let built = build_message(OutgoingMessage {
        message_id: "html@example.com",
        from: &alice,
        reply_to: None,
        to: std::slice::from_ref(&alice),
        cc: &[],
        bcc: &[],
        subject: "Re: Menu",
        body_text: "Oui\n\n> <b>Pizza</b>",
        body_html: Some("<p>Oui</p><blockquote type=\"cite\"><b>Pizza</b></blockquote>"),
        in_reply_to: None,
        references: &[],
        attachments: vec![],
        calendar: None,
        draft: false,
    })
    .unwrap();
    let rendered = render(&built.raw).unwrap();
    assert!(rendered.html.unwrap().contains("<b>Pizza</b>"));
    assert!(rendered.text.contains("Oui"));
}

#[test]
fn builds_multipart_mixed_with_attachments() {
    let raw = with_attachments(vec![
        AttachmentContent {
            filename: "devis.pdf".into(),
            mime_type: "application/pdf".into(),
            bytes: vec![7; 4_000],
            content_id: None,
            is_inline: false,
        },
        AttachmentContent {
            filename: "photo.jpg".into(),
            mime_type: "image/jpeg".into(),
            bytes: vec![1, 2, 3],
            content_id: None,
            is_inline: false,
        },
    ]);
    let rendered = render(&raw).unwrap();
    assert!(rendered.text.contains("Voici les documents."));
    let listed: Vec<(String, String, u64)> = rendered
        .attachments
        .iter()
        .map(|attachment| {
            (
                attachment.filename.clone(),
                attachment.mime_type.clone(),
                attachment.size,
            )
        })
        .collect();
    assert_eq!(
        listed,
        vec![
            ("devis.pdf".into(), "application/pdf".into(), 4_000),
            ("photo.jpg".into(), "image/jpeg".into(), 3),
        ]
    );
}

#[test]
fn keeps_non_ascii_and_slashed_filenames() {
    let raw = with_attachments(vec![AttachmentContent {
        filename: "Facture n°12/2026.pdf".into(),
        mime_type: "application/pdf".into(),
        bytes: vec![0; 10],
        content_id: None,
        is_inline: false,
    }]);
    assert_eq!(
        render(&raw).unwrap().attachments[0].filename,
        "Facture n°12/2026.pdf"
    );
}

#[test]
fn an_unknown_mime_type_is_sent_as_octet_stream() {
    let raw = with_attachments(vec![AttachmentContent {
        filename: "notes".into(),
        mime_type: "not a type".into(),
        bytes: vec![0; 10],
        content_id: None,
        is_inline: false,
    }]);
    assert_eq!(
        render(&raw).unwrap().attachments[0].mime_type,
        "application/octet-stream"
    );
}

fn unsubscribe_of(headers: &str) -> Option<Unsubscribe> {
    let raw = format!(
        "From: news@x.example\r\nTo: bob@example.com\r\nSubject: News\r\n{headers}Content-Type: text/plain\r\n\r\nHello\r\n"
    );
    render(raw.as_bytes()).unwrap().unsubscribe
}

#[test]
fn reads_how_a_message_was_sent_from_its_headers() {
    let signals = |headers: &[u8]| parse_summary(headers, b"").signals;
    let newsletter = signals(
            b"From: News <news@brand.example>\r\nSubject: Hi\r\nList-Unsubscribe: <https://brand.example/u>\r\nX-Mailer: Mailchimp Mailer\r\n\r\n",
        );
    assert!(newsletter.bulk && newsletter.marketing && !newsletter.automated);
    let robot = signals(
        b"From: robot@ci.example\r\nSubject: Build\r\nAuto-Submitted: auto-generated\r\n\r\n",
    );
    assert!(robot.automated && !robot.bulk);
    assert!(
        signals(b"From: list@lists.example\r\nSubject: Digest\r\nPrecedence: bulk\r\n\r\n").bulk
    );
    assert!(
        signals(
            b"From: list@lists.example\r\nSubject: Digest\r\nList-Id: <dev.lists.example>\r\n\r\n"
        )
        .bulk
    );
    assert!(signals(b"From: shop@brand.example\r\nSubject: Hi\r\nX-CSA-Complaints: csa-complaints@eco.de\r\n\r\n").marketing);
    assert!(
        signals(b"From: shop@brand.example\r\nSubject: Hi\r\nX-Mailin-Campaign: 42\r\n\r\n")
            .marketing
    );
    let one_click = signals(
            b"From: news@brand.example\r\nSubject: Hi\r\nList-Unsubscribe: <https://brand.example/u>\r\nList-Unsubscribe-Post: List-Unsubscribe=One-Click\r\n\r\n",
        );
    assert!(one_click.bulk && one_click.one_click && !one_click.marketing);
    assert!(
            signals(b"From: gitlab@code.example\r\nSubject: Pipeline\r\nX-Auto-Response-Suppress: All\r\n\r\n")
                .automated
        );
    assert_eq!(
        signals(b"From: bob@example.com\r\nSubject: Lunch\r\nAuto-Submitted: no\r\n\r\n"),
        SendingSignals::default()
    );
}

#[test]
fn parses_list_unsubscribe_variants() {
    assert_eq!(
        unsubscribe_of(
            "List-Unsubscribe: <https://x.example/u?id=1>, <mailto:leave@x.example?subject=stop>\r\nList-Unsubscribe-Post: List-Unsubscribe=One-Click\r\n"
        ),
        Some(Unsubscribe {
            https_url: Some("https://x.example/u?id=1".into()),
            mailto: Some("mailto:leave@x.example?subject=stop".into()),
            one_click: true,
        })
    );
    assert_eq!(
        unsubscribe_of("List-Unsubscribe: <mailto:leave@x.example>\r\n"),
        Some(Unsubscribe {
            https_url: None,
            mailto: Some("mailto:leave@x.example".into()),
            one_click: false,
        })
    );
    assert_eq!(
        unsubscribe_of("List-Unsubscribe: <http://x.example/u>\r\n"),
        None
    );
    assert_eq!(unsubscribe_of(""), None);
}

#[test]
fn a_server_preview_is_trimmed_like_a_computed_one() {
    assert_eq!(
        server_preview("  Lunch\r\n   at noon?  ").as_deref(),
        Some("Lunch at noon?")
    );
    assert_eq!(server_preview(" \r\n "), None);
    assert_eq!(
        server_preview(&"word ".repeat(100)).map(|preview| preview.chars().count()),
        Some(PREVIEW_LENGTH)
    );
}

const INVITATION: &str = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nMETHOD:REQUEST\r\nBEGIN:VEVENT\r\nUID:kickoff@atlas\r\nSUMMARY:Atlas kickoff\r\nDTSTART:20261203T090000Z\r\nDTEND:20261203T100000Z\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";

#[test]
fn render_keeps_the_invitation_of_an_outlook_mail() {
    let raw = format!(
        "From: c@atlas.example\r\nTo: b@example.com\r\nSubject: Kickoff\r\nMIME-Version: 1.0\r\nContent-Type: multipart/alternative; boundary=\"a\"\r\n\r\n--a\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nWhen: Thursday\r\n--a\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n<p>When: Thursday</p>\r\n--a\r\nContent-Type: text/calendar; charset=UTF-8; method=REQUEST\r\n\r\n{INVITATION}\r\n--a--\r\n"
    );
    let body = render(raw.as_bytes()).unwrap();
    assert!(
        body.calendar
            .as_deref()
            .unwrap()
            .starts_with("BEGIN:VCALENDAR")
    );
    assert!(
        body.calendar
            .as_deref()
            .unwrap()
            .contains("SUMMARY:Atlas kickoff")
    );
    assert_eq!(
        body.attachments
            .iter()
            .map(|attachment| (attachment.filename.as_str(), attachment.mime_type.as_str()))
            .collect::<Vec<_>>(),
        [("invite.ics", "text/calendar")]
    );
}

#[test]
fn render_reads_an_ics_attachment() {
    let raw = format!(
        "From: c@atlas.example\r\nTo: b@example.com\r\nSubject: Kickoff\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"m\"\r\n\r\n--m\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nSee attached\r\n--m\r\nContent-Type: application/ics; name=\"invite.ics\"\r\nContent-Disposition: attachment; filename=\"invite.ics\"\r\n\r\n{INVITATION}\r\n--m--\r\n"
    );
    assert!(
        render(raw.as_bytes())
            .unwrap()
            .calendar
            .unwrap()
            .contains("UID:kickoff@atlas")
    );
}

#[test]
fn render_without_invitation_has_no_calendar() {
    let raw = b"From: a@example.com\r\nSubject: Hi\r\nContent-Type: text/plain\r\n\r\nHello\r\n";
    assert_eq!(render(raw).unwrap().calendar, None);
}

const REPLY: &str = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nMETHOD:REPLY\r\nBEGIN:VEVENT\r\nUID:kickoff@atlas\r\nATTENDEE;PARTSTAT=ACCEPTED:mailto:bob@example.com\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";

fn calendar_reply(attachments: Vec<AttachmentContent>) -> String {
    let bob = Address {
        name: Some("Bob".into()),
        email: "bob@example.com".into(),
    };
    let claire = Address {
        name: None,
        email: "claire@atlas.example".into(),
    };
    let built = build_message(OutgoingMessage {
        message_id: "answer@example.com",
        from: &bob,
        reply_to: None,
        to: &[claire],
        cc: &[],
        bcc: &[],
        subject: "Accepted: Atlas kickoff",
        body_text: "Bob accepted the invitation.",
        body_html: None,
        in_reply_to: Some("invite@atlas.example"),
        references: &[],
        attachments,
        calendar: Some(REPLY),
        draft: false,
    })
    .unwrap();
    String::from_utf8(built.raw).unwrap()
}

#[test]
fn builds_a_calendar_reply_as_an_alternative() {
    let raw = calendar_reply(vec![]);
    assert!(raw.contains("Content-Type: multipart/alternative"), "{raw}");
    assert!(!raw.contains("multipart/mixed"));
    assert!(
        raw.contains("Content-Type: text/calendar; charset=utf-8; method=REPLY"),
        "{raw}"
    );
    let body = render(raw.as_bytes()).unwrap();
    assert_eq!(body.text.trim(), "Bob accepted the invitation.");
    assert_eq!(body.calendar.as_deref(), Some(REPLY));
}

#[test]
fn keeps_the_calendar_reply_next_to_attachments() {
    let raw = calendar_reply(vec![AttachmentContent {
        filename: "agenda.pdf".into(),
        mime_type: "application/pdf".into(),
        bytes: b"%PDF-1.7".to_vec(),
        content_id: None,
        is_inline: false,
    }]);
    assert!(raw.contains("Content-Type: multipart/mixed"));
    let body = render(raw.as_bytes()).unwrap();
    assert!(body.calendar.unwrap().contains("PARTSTAT=ACCEPTED"));
    assert!(
        body.attachments
            .iter()
            .any(|attachment| attachment.filename == "agenda.pdf")
    );
}

const QUOTE: &str = "From: Claire <claire@atlas.example>\r\nTo: bob@example.com\r\nCc: Nadia <nadia@atlas.example>\r\nSubject: Original quote\r\nDate: Tue, 24 Nov 2026 10:00:00 +0100\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"i\"\r\n\r\n--i\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>Here is the <b>quote</b>.</p>\r\n--i\r\nContent-Type: application/pdf; name=\"quote.pdf\"\r\nContent-Disposition: attachment; filename=\"quote.pdf\"\r\n\r\n%PDF-1.7\r\n--i--\r\n";

fn forwarding(part_headers: &str, inner: &str) -> String {
    format!(
        "From: Bob <bob@example.com>\r\nTo: alice@example.com\r\nSubject: Fwd: quote\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"o\"\r\n\r\n--o\r\nContent-Type: text/plain\r\n\r\nSee attached.\r\n--o\r\n{part_headers}\r\n\r\n{inner}\r\n--o--\r\n"
    )
}

#[test]
fn names_an_attached_message_after_its_subject() {
    let raw = forwarding(
        "Content-Type: message/rfc822\r\nContent-Disposition: attachment",
        QUOTE,
    );
    let body = render(raw.as_bytes()).unwrap();
    assert_eq!(body.attachments[0].filename, "Original quote.eml");
    assert_eq!(body.attachments[0].mime_type, "message/rfc822");
    assert_eq!(
        crate::attachment(raw.as_bytes(), 0).unwrap().0,
        "Original quote.eml"
    );
}

#[test]
fn names_a_message_without_subject_message_eml() {
    let raw = forwarding(
        "Content-Type: message/rfc822",
        "From: a@example.com\r\nTo: b@example.com\r\n\r\nHi\r\n",
    );
    assert_eq!(
        render(raw.as_bytes()).unwrap().attachments[0].filename,
        "message.eml"
    );
}

#[test]
fn reports_an_eml_file_as_a_message() {
    let raw = forwarding(
        "Content-Type: application/octet-stream; name=\"old.EML\"\r\nContent-Disposition: attachment; filename=\"old.EML\"",
        QUOTE,
    );
    let body = render(raw.as_bytes()).unwrap();
    assert_eq!(
        (
            body.attachments[0].filename.as_str(),
            body.attachments[0].mime_type.as_str()
        ),
        ("old.EML", "message/rfc822")
    );
}

#[test]
fn reads_a_saved_message() {
    let message = crate::read_message(QUOTE.as_bytes()).unwrap();
    assert_eq!(message.subject, "Original quote");
    assert_eq!(message.from[0].email, "claire@atlas.example");
    assert_eq!(message.to[0].email, "bob@example.com");
    assert_eq!(message.cc[0].name.as_deref(), Some("Nadia"));
    assert_eq!(message.date, Some(1_795_510_800_000));
    assert!(message.body.html.unwrap().contains("<b>quote</b>"));
    assert_eq!(message.body.attachments[0].filename, "quote.pdf");
}

#[test]
fn previews_a_message_whose_attachment_is_cut_by_the_partial_fetch() {
    let header = b"Content-Type: multipart/mixed; boundary=\"==b==\"\r\nMIME-Version: 1.0\r\n\
From: Claire Dubois <claire@atlas.example>\r\nSubject: Scan from the copier\r\n\r\n";
    let mut text = b"--==b==\r\nContent-Type: text/plain; charset=\"us-ascii\"\r\n\
MIME-Version: 1.0\r\nContent-Transfer-Encoding: 7bit\r\n\r\nScanned page attached.\r\n\
--==b==\r\nContent-Type: image/tiff\r\nMIME-Version: 1.0\r\nContent-Transfer-Encoding: base64\r\n\
Content-Disposition: attachment; filename=\"Scan copier.tif\"\r\n\r\n"
        .to_vec();
    while text.len() < 2048 {
        text.extend_from_slice(
            b"SUkqAAgAAAAJAAABAwABAAAAoAAAAAEBAwABAAAAZAAAAAIBAwABAAAACAAAAAMBAwAB\r\n",
        );
    }
    text.truncate(2048);
    assert_eq!(
        parse_summary(header, &text).preview.as_deref(),
        Some("Scanned page attached.")
    );
}

#[test]
fn multipart_mixed_without_attachments_is_not_flagged_as_having_attachment() {
    let header = b"From: news@example.com\r\nSubject: Weekly digest\r\n\
Content-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n";
    let text = b"--mix\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nHello world\r\n\
--mix\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nUnsubscribe footer\r\n--mix--\r\n";
    let headers = parse_summary(header, text);
    assert!(!headers.has_attachment);
}

#[test]
fn inline_images_and_signatures_are_not_counted_as_attachments() {
    let raw = b"From: alice@example.com\r\nSubject: Logo and sig\r\n\
Content-Type: multipart/mixed; boundary=\"m\"\r\n\r\n\
--m\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>Hi</p>\r\n\
--m\r\nContent-Type: image/png; name=\"logo.png\"\r\nContent-Disposition: inline; filename=\"logo.png\"\r\nContent-ID: <logo@example.com>\r\nContent-Transfer-Encoding: base64\r\n\r\niVBORw0KGgo=\r\n\
--m\r\nContent-Type: application/pkcs7-signature; name=\"smime.p7s\"\r\nContent-Disposition: attachment; filename=\"smime.p7s\"\r\nContent-Transfer-Encoding: base64\r\n\r\nAAAA\r\n\
--m--\r\n";
    let headers = parse_summary(
        b"From: alice@example.com\r\nContent-Type: multipart/mixed; boundary=\"m\"\r\n\r\n",
        &raw[raw.windows(4).position(|w| w == b"\r\n\r\n").unwrap() + 4..],
    );
    assert!(!headers.has_attachment);
    let body = render(raw).unwrap();
    assert!(body.attachments.is_empty());
}

#[test]
fn real_pdf_attachment_is_detected_in_summary_and_render() {
    let header =
        b"From: alice@example.com\r\nContent-Type: multipart/mixed; boundary=\"m\"\r\n\r\n";
    let text = b"--m\r\nContent-Type: text/plain\r\n\r\nSee attached\r\n\
--m\r\nContent-Type: application/pdf; name=\"invoice.pdf\"\r\nContent-Disposition: attachment; filename=\"invoice.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nJVBERi0xLjQK\r\n\
--m--\r\n";
    let headers = parse_summary(header, text);
    assert!(headers.has_attachment);
    let mut raw = header.to_vec();
    raw.extend_from_slice(text);
    let body = render(&raw).unwrap();
    assert_eq!(body.attachments.len(), 1);
    assert_eq!(body.attachments[0].filename, "invoice.pdf");
}

#[test]
fn decode_transfer_encoding_handles_base64_qp_passthrough_and_unknown() {
    let original = b"%PDF-1.7\n\x00\x01\x02hello world = caf\xc3\xa9\r\n";
    let b64 = format!(
        "{}\r\n{}",
        &base64::engine::general_purpose::STANDARD.encode(original)[..12],
        &base64::engine::general_purpose::STANDARD.encode(original)[12..]
    );
    assert_eq!(
        decode_transfer_encoding(b64.as_bytes(), "BASE64").unwrap(),
        original
    );

    let qp = b"hello=20world=\r\n=20=3D=20caf=C3=A9\r\n";
    assert_eq!(
        decode_transfer_encoding(qp, "quoted-printable").unwrap(),
        "hello world = café\r\n".as_bytes()
    );

    for passthrough in ["7bit", "8BIT", "binary", ""] {
        assert_eq!(
            decode_transfer_encoding(original, passthrough).unwrap(),
            original
        );
    }

    assert!(matches!(
        decode_transfer_encoding(b"abc", "x-uuencode"),
        Err(Error::InvalidInput(_))
    ));
}

#[test]
fn decode_transfer_encoding_matches_mail_mime_attachment_byte_for_byte() {
    let pdf_b64 = b"JVBERi0xLjQKJcOkw7zDtsOf\r\nCg==";
    let csv_qp = b"name,note\r\nAlice,caf=C3=A9=\r\n=20order\r\n";
    let raw_8bit = "plain 8bit résumé line\r\n".as_bytes();

    let mut msg = Vec::new();
    msg.extend_from_slice(
        b"From: alice@example.com\r\nSubject: Multi\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"m\"\r\n\r\n\
--m\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nHello\r\n\
--m\r\nContent-Type: application/pdf; name=\"doc.pdf\"\r\nContent-Disposition: attachment; filename=\"doc.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\n",
    );
    msg.extend_from_slice(pdf_b64);
    msg.extend_from_slice(
        b"\r\n--m\r\nContent-Type: text/csv; name=\"table.csv\"\r\nContent-Disposition: attachment; filename=\"table.csv\"\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n",
    );
    msg.extend_from_slice(csv_qp);
    msg.extend_from_slice(
        b"\r\n--m\r\nContent-Type: text/plain; name=\"note.txt\"\r\nContent-Disposition: attachment; filename=\"note.txt\"\r\nContent-Transfer-Encoding: 8bit\r\n\r\n",
    );
    msg.extend_from_slice(raw_8bit);
    msg.extend_from_slice(b"\r\n--m--\r\n");

    let (_, expected_pdf) = attachment(&msg, 0).unwrap();
    let (_, expected_csv) = attachment(&msg, 1).unwrap();
    let (_, expected_txt) = attachment(&msg, 2).unwrap();

    assert_eq!(
        decode_transfer_encoding(pdf_b64, "base64").unwrap(),
        expected_pdf
    );
    assert_eq!(
        decode_transfer_encoding(csv_qp, "quoted-printable").unwrap(),
        expected_csv
    );
    assert_eq!(
        decode_transfer_encoding(raw_8bit, "8bit").unwrap(),
        expected_txt
    );
}

#[test]
fn read_message_with_attachments_parses_once_for_multiple_attachments() {
    let built = build_message(OutgoingMessage {
        message_id: "multi@example.com",
        from: &Address {
            name: Some("Alice".into()),
            email: "alice@example.com".into(),
        },
        reply_to: None,
        to: &[Address {
            name: Some("Bob".into()),
            email: "bob@example.com".into(),
        }],
        cc: &[Address {
            name: None,
            email: "carol@example.com".into(),
        }],
        bcc: &[],
        subject: "Five attachments",
        body_text: "Hello with five attachments.",
        body_html: Some("<p>Hello with five attachments.</p>"),
        in_reply_to: None,
        references: &[],
        attachments: (0..5)
            .map(|i| AttachmentContent {
                filename: format!("file-{i}.bin"),
                mime_type: "application/octet-stream".into(),
                bytes: vec![i as u8 + 1; 4096],
                content_id: None,
                is_inline: false,
            })
            .collect(),
        calendar: None,
        draft: false,
    })
    .unwrap();

    crate::charsets::reset_parse_count();
    let single_pass = read_message_with_attachments(&built.raw).unwrap();
    assert_eq!(
        crate::charsets::parse_count(),
        1,
        "read_message_with_attachments must parse the RFC822 message exactly once"
    );

    crate::charsets::reset_parse_count();
    let expected_message = read_message(&built.raw).unwrap();
    assert_eq!(
        crate::charsets::parse_count(),
        1,
        "read_message must parse the RFC822 message exactly once"
    );

    assert_eq!(single_pass.message.subject, expected_message.subject);
    assert_eq!(single_pass.message.from, expected_message.from);
    assert_eq!(single_pass.message.to, expected_message.to);
    assert_eq!(single_pass.message.cc, expected_message.cc);
    assert_eq!(single_pass.message.body.text, expected_message.body.text);
    assert_eq!(single_pass.message.body.html, expected_message.body.html);
    assert_eq!(
        single_pass.message.body.attachments.len(),
        expected_message.body.attachments.len()
    );
    for (actual, expected) in single_pass
        .message
        .body
        .attachments
        .iter()
        .zip(&expected_message.body.attachments)
    {
        assert_eq!(actual.index, expected.index);
        assert_eq!(actual.filename, expected.filename);
        assert_eq!(actual.mime_type, expected.mime_type);
        assert_eq!(actual.size, expected.size);
    }
    assert_eq!(single_pass.attachments.len(), 5);
    for (i, att) in single_pass.attachments.iter().enumerate() {
        let (expected_name, expected_bytes) = attachment(&built.raw, att.index).unwrap();
        assert_eq!(att.filename, expected_name);
        assert_eq!(att.bytes, expected_bytes);
        assert_eq!(att.bytes, vec![i as u8 + 1; 4096]);
    }
}

#[test]
fn parse_summary_slices_at_header_boundary_when_partial_text_is_empty() {
    let payload = "A".repeat(4 * 1024 * 1024);
    let crlf_msg = format!(
        "From: Alice <alice@example.com>\r\n\
         To: bob@example.com\r\n\
         Subject: Header Only CRLF\r\n\
         Message-ID: <crlf@example.com>\r\n\
         Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n\
         --b\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=\"big.bin\"\r\n\r\n\
         {payload}\r\n--b--\r\n"
    );
    let sliced = crate::header_section(crlf_msg.as_bytes());
    assert!(sliced.len() < 256, "header_section must not include body");
    assert!(sliced.ends_with(b"\r\n\r\n"));

    let headers = parse_summary(crlf_msg.as_bytes(), b"");
    assert_eq!(headers.subject.as_deref(), Some("Header Only CRLF"));
    assert_eq!(headers.message_id.as_deref(), Some("crlf@example.com"));
    assert_eq!(headers.from[0].email, "alice@example.com");
    assert!(!headers.has_attachment);

    let lf_msg = format!(
        "From: alice@example.com\n\
         Subject: Header Only LF\n\n\
         {payload}\n"
    );
    let lf_sliced = crate::header_section(lf_msg.as_bytes());
    assert!(lf_sliced.len() < 128);
    assert!(lf_sliced.ends_with(b"\n\n"));
    let lf_headers = parse_summary(lf_msg.as_bytes(), b"");
    assert_eq!(lf_headers.subject.as_deref(), Some("Header Only LF"));
}

#[test]
fn bcc_header_prefix_handles_crlf_lf_headerless_and_sanitization() {
    // CRLF headers with visible To/Cc (case-insensitive) and hidden Bcc.
    let crlf = b"From: alice@example.com\r\nTo: Bob@Example.com\r\nCc: carol@example.com\r\nSubject: Hi\r\n\r\nBody";
    let recipients = vec![
        "bob@example.com".to_owned(),
        "CAROL@example.com".to_owned(),
        "dave@example.com".to_owned(),
        "erin@example.com".to_owned(),
    ];
    assert_eq!(
        bcc_header_prefix(crlf, &recipients),
        Some(b"Bcc: dave@example.com, erin@example.com\r\n".to_vec())
    );
    let mut expected = b"Bcc: dave@example.com, erin@example.com\r\n".to_vec();
    expected.extend_from_slice(crlf);
    assert_eq!(with_bcc_header(crlf, &recipients), expected);

    // Visible-only recipient list returns None and leaves raw untouched.
    let visible_only = vec!["bob@example.com".to_owned(), "carol@example.com".to_owned()];
    assert_eq!(bcc_header_prefix(crlf, &visible_only), None);
    assert_eq!(with_bcc_header(crlf, &visible_only), crlf);

    // LF headers.
    let lf = b"From: alice@example.com\nTo: bob@example.com\nSubject: Hi\n\nBody";
    assert_eq!(
        bcc_header_prefix(
            lf,
            &[
                "bob@example.com".to_owned(),
                "hidden@example.com".to_owned()
            ]
        ),
        Some(b"Bcc: hidden@example.com\r\n".to_vec())
    );

    // Header block without blank-line terminator.
    let no_blank = b"From: alice@example.com\r\nTo: bob@example.com\r\n";
    assert_eq!(
        bcc_header_prefix(no_blank, &["bob@example.com".to_owned()]),
        None
    );
    assert_eq!(
        bcc_header_prefix(
            no_blank,
            &[
                "bob@example.com".to_owned(),
                "hidden@example.com".to_owned()
            ]
        ),
        Some(b"Bcc: hidden@example.com\r\n".to_vec())
    );

    // Headerless / empty edge cases.
    assert_eq!(
        bcc_header_prefix(b"", &["hidden@example.com".to_owned()]),
        Some(b"Bcc: hidden@example.com\r\n".to_vec())
    );
    assert_eq!(
        bcc_header_prefix(
            b"just a body without headers",
            &["hidden@example.com".to_owned()]
        ),
        Some(b"Bcc: hidden@example.com\r\n".to_vec())
    );
    assert_eq!(bcc_header_prefix(crlf, &[]), None);

    // Control-character injection attempts are rejected identically.
    let injected = vec![
        "evil@example.com\r\nX-Injected: yes".to_owned(),
        "bad\naddr@example.com".to_owned(),
        "null\0@example.com".to_owned(),
        "not-an-email".to_owned(),
    ];
    assert_eq!(bcc_header_prefix(crlf, &injected), None);
    assert_eq!(with_bcc_header(crlf, &injected), crlf);
}

#[test]
fn bcc_header_prefix_scans_only_headers_on_large_attachment_payload() {
    let attachment_body = "A".repeat(8 * 1024 * 1024);
    let raw = format!(
        "From: alice@example.com\r\n\
         To: bob@example.com\r\n\
         Subject: Large attachment\r\n\
         Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n\
         --b\r\n\
         Content-Type: text/plain\r\n\r\n\
         To: hidden@example.com\r\n\
         --b\r\n\
         Content-Type: application/octet-stream\r\n\
         Content-Transfer-Encoding: base64\r\n\r\n\
         {attachment_body}\r\n\
         --b--\r\n"
    );
    let recipients = vec![
        "bob@example.com".to_owned(),
        "hidden@example.com".to_owned(),
    ];

    assert!(
        header_section(raw.as_bytes()).len() < 256,
        "header_section must stop at the header boundary"
    );

    let start = std::time::Instant::now();
    let prefix = bcc_header_prefix(raw.as_bytes(), &recipients);
    let elapsed = start.elapsed();

    assert_eq!(prefix, Some(b"Bcc: hidden@example.com\r\n".to_vec()));
    assert!(
        elapsed < std::time::Duration::from_millis(100),
        "bcc_header_prefix should run in O(header size), took {elapsed:?}"
    );
}

#[test]
fn build_message_emits_reply_to_header_when_present() {
    let from = Address {
        name: Some("Alex Chen (Press)".into()),
        email: "press@studio.io".into(),
    };
    let reply_to = Address {
        name: Some("Media Team".into()),
        email: "media-team@studio.io".into(),
    };
    let to = Address {
        name: None,
        email: "reporter@news.example".into(),
    };
    let built = build_message(OutgoingMessage {
        message_id: "reply-to-1@studio.io",
        from: &from,
        reply_to: Some(&reply_to),
        to: &[to],
        cc: &[],
        bcc: &[],
        subject: "Press Release",
        body_text: "Hello!",
        body_html: Some("<div><p>Hello!</p></div>"),
        in_reply_to: None,
        references: &[],
        attachments: vec![],
        calendar: None,
        draft: false,
    })
    .unwrap();
    let raw = String::from_utf8(built.raw.clone()).unwrap();
    assert!(
        raw.contains("Reply-To: \"Media Team\" <media-team@studio.io>"),
        "{raw}"
    );
    assert!(raw.contains("Content-Type: multipart/alternative"), "{raw}");
    let parsed_headers = parse_summary(&built.raw, &[]);
    assert_eq!(parsed_headers.reply_to.len(), 1);
    assert_eq!(parsed_headers.reply_to[0].email, "media-team@studio.io");
}

#[test]
fn build_message_rejects_invalid_reply_to_address() {
    let from = Address {
        name: None,
        email: "press@studio.io".into(),
    };
    let invalid_reply_to = Address {
        name: None,
        email: "not-an-email".into(),
    };
    let to = Address {
        name: None,
        email: "reporter@news.example".into(),
    };
    let result = build_message(OutgoingMessage {
        message_id: "reply-to-invalid@studio.io",
        from: &from,
        reply_to: Some(&invalid_reply_to),
        to: &[to],
        cc: &[],
        bcc: &[],
        subject: "Invalid",
        body_text: "Body",
        body_html: None,
        in_reply_to: None,
        references: &[],
        attachments: vec![],
        calendar: None,
        draft: false,
    });
    assert!(matches!(result, Err(Error::InvalidInput(_))));
}

#[test]
fn builds_multipart_alternative_related_for_inline_images_without_mixed() {
    // 1x1 PNG
    let png_bytes: Vec<u8> = vec![
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00,
        0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49,
        0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];
    let cid = "receipt-1@puremail.local";
    let built = build_message(OutgoingMessage {
        message_id: "inline-only@example.com",
        from: &Address {
            name: Some("Alex".into()),
            email: "alex@example.com".into(),
        },
        reply_to: None,
        to: &[Address {
            name: Some("Maya".into()),
            email: "maya@example.com".into(),
        }],
        cc: &[],
        bcc: &[],
        subject: "Inline receipt",
        body_text: "Here is the receipt.\n\n[Image: receipt.png]",
        body_html: Some(
            "<p>Here is the receipt.</p><p><img src=\"cid:receipt-1@puremail.local\" alt=\"receipt.png\" /></p>",
        ),
        in_reply_to: None,
        references: &[],
        attachments: vec![AttachmentContent {
            filename: "receipt.png".into(),
            mime_type: "image/png".into(),
            bytes: png_bytes,
            content_id: Some(cid.into()),
            is_inline: true,
        }],
        calendar: None,
        draft: false,
    })
    .unwrap();

    let raw_str = String::from_utf8_lossy(&built.raw);
    assert!(raw_str.contains("multipart/alternative"), "{raw_str}");
    assert!(raw_str.contains("multipart/related"), "{raw_str}");
    assert!(!raw_str.contains("multipart/mixed"), "{raw_str}");
    assert!(
        raw_str.contains("Content-ID: <receipt-1@puremail.local>")
            || raw_str.contains("Content-Id: <receipt-1@puremail.local>"),
        "{raw_str}"
    );
    assert!(raw_str.contains("Content-Disposition: inline"), "{raw_str}");

    let rendered = render(&built.raw).unwrap();
    let html = rendered.html.expect("html body");
    assert!(html.contains("data:image/png;base64,"), "{html}");
    assert!(!html.contains("cid:receipt-1@puremail.local"), "{html}");
    assert!(
        rendered.attachments.is_empty(),
        "inline image must not appear as duplicate file attachment: {:?}",
        rendered.attachments
    );
}

#[test]
fn builds_multipart_mixed_wrapping_alternative_related_when_regular_attachments_exist() {
    let png_bytes: Vec<u8> = vec![
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00,
        0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49,
        0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];
    let built = build_message(OutgoingMessage {
        message_id: "inline-and-file@example.com",
        from: &Address {
            name: Some("Alex".into()),
            email: "alex@example.com".into(),
        },
        reply_to: None,
        to: &[Address {
            name: Some("Maya".into()),
            email: "maya@example.com".into(),
        }],
        cc: &[],
        bcc: &[],
        subject: "Q4 notes",
        body_text: "See photo [Image: desk.png] and attached PDF.",
        body_html: Some(
            "<p>See photo</p><p><img src=\"cid:desk-1@puremail.local\" alt=\"desk.png\" /></p>",
        ),
        in_reply_to: None,
        references: &[],
        attachments: vec![
            AttachmentContent {
                filename: "desk.png".into(),
                mime_type: "image/png".into(),
                bytes: png_bytes,
                content_id: Some("desk-1@puremail.local".into()),
                is_inline: true,
            },
            AttachmentContent {
                filename: "Q4-plan.pdf".into(),
                mime_type: "application/pdf".into(),
                bytes: b"%PDF-1.7".to_vec(),
                content_id: None,
                is_inline: false,
            },
        ],
        calendar: None,
        draft: false,
    })
    .unwrap();

    let raw_str = String::from_utf8_lossy(&built.raw);
    assert!(raw_str.contains("multipart/mixed"), "{raw_str}");
    assert!(raw_str.contains("multipart/alternative"), "{raw_str}");
    assert!(raw_str.contains("multipart/related"), "{raw_str}");

    let rendered = render(&built.raw).unwrap();
    let html = rendered.html.expect("html body");
    assert!(html.contains("data:image/png;base64,"), "{html}");
    assert_eq!(rendered.attachments.len(), 1);
    assert_eq!(rendered.attachments[0].filename, "Q4-plan.pdf");
}

#[test]
fn decode_filename_handles_rfc2047_rfc2231_and_plain_names() {
    assert_eq!(decode_filename("report.pdf"), "report.pdf");
    assert_eq!(decode_filename("bob's'notes.txt"), "bob's'notes.txt");
    assert_eq!(
        decode_filename("UTF-8''%E6%B5%8B%E8%AF%95%20file.pdf"),
        "测试 file.pdf"
    );
    assert_eq!(
        decode_filename("iso-8859-1'en'%A3%20rates.pdf"),
        "£ rates.pdf"
    );
    assert_eq!(
        decode_filename("=?UTF-8?Q?Ren=C3=A9e_report.pdf?="),
        "Renée report.pdf"
    );
    assert_eq!(
        decode_filename("=?ISO-2022-JP?B?GyRCMnE1RCROJCpDTiRpJDsbKEI=?=.pdf"),
        "会議のお知らせ.pdf"
    );
}

#[test]
fn render_from_parts_matches_render_across_mime_features() {
    use base64::Engine;

    let png_bytes: Vec<u8> = vec![
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00,
        0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49,
        0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];
    let png_b64 = base64::engine::general_purpose::STANDARD.encode(&png_bytes);
    let pdf_bytes = b"%PDF-1.7\nhello binary attachment payload";
    let pdf_b64 = base64::engine::general_purpose::STANDARD.encode(pdf_bytes);
    let ics_body = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nSUMMARY:Sync\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
    let plain_body = "Hello plain world";
    let html_body = "<p onclick=\"evil()\">Hello <b>HTML</b> <img src=\"cid:logo@example.com\"> <img src=\"https://remote.example/px.gif\"></p><script>alert(1)</script>";

    // 1. Complex multipart: alternative + related inline cid image + calendar + PGP signature + PDF attachment + Bcc + List-Unsubscribe
    let headers = concat!(
        "From: Alice <alice@example.com>\r\n",
        "To: Bob <bob@example.com>\r\n",
        "Bcc: Secret <secret@example.com>\r\n",
        "Subject: Differential Test\r\n",
        "List-Unsubscribe: <https://unsub.example/one>, <mailto:unsub@example.com>\r\n",
        "List-Unsubscribe-Post: List-Unsubscribe=One-Click\r\n",
        "MIME-Version: 1.0\r\n",
        "Content-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n"
    );
    let raw = format!(
        "{headers}\
--mix\r\n\
Content-Type: multipart/alternative; boundary=\"alt\"\r\n\r\n\
--alt\r\n\
Content-Type: text/plain; charset=utf-8\r\n\r\n\
{plain_body}\r\n\
--alt\r\n\
Content-Type: multipart/related; boundary=\"rel\"\r\n\r\n\
--rel\r\n\
Content-Type: text/html; charset=utf-8\r\n\r\n\
{html_body}\r\n\
--rel\r\n\
Content-Type: image/png; name=\"logo.png\"\r\n\
Content-Transfer-Encoding: base64\r\n\
Content-ID: <logo@example.com>\r\n\
Content-Disposition: inline; filename=\"logo.png\"\r\n\r\n\
{png_b64}\r\n\
--rel--\r\n\
--alt--\r\n\
--mix\r\n\
Content-Type: text/calendar; charset=utf-8; method=REQUEST\r\n\
Content-Disposition: inline\r\n\r\n\
{ics_body}\r\n\
--mix\r\n\
Content-Type: application/pgp-signature; name=\"signature.asc\"\r\n\
Content-Disposition: attachment; filename=\"signature.asc\"\r\n\r\n\
-----BEGIN PGP SIGNATURE-----\r\n-----END PGP SIGNATURE-----\r\n\
--mix\r\n\
Content-Type: application/pdf; name=\"report.pdf\"\r\n\
Content-Transfer-Encoding: base64\r\n\
Content-Disposition: attachment; filename=\"report.pdf\"\r\n\r\n\
{pdf_b64}\r\n\
--mix--\r\n"
    );

    let expected = render(raw.as_bytes()).unwrap();

    let parts = vec![
        PartDescriptor {
            section: "1.1".into(),
            mime_type: "text/plain".into(),
            transfer_encoding: "7bit".into(),
            charset: Some("utf-8".into()),
            disposition: None,
            filename: None,
            content_id: None,
            octets: plain_body.len() as u32,
            is_attachment: false,
        },
        PartDescriptor {
            section: "1.2.1".into(),
            mime_type: "text/html".into(),
            transfer_encoding: "7bit".into(),
            charset: Some("utf-8".into()),
            disposition: None,
            filename: None,
            content_id: None,
            octets: html_body.len() as u32,
            is_attachment: false,
        },
        PartDescriptor {
            section: "1.2.2".into(),
            mime_type: "image/png".into(),
            transfer_encoding: "base64".into(),
            charset: None,
            disposition: Some("inline".into()),
            filename: Some("logo.png".into()),
            content_id: Some("logo@example.com".into()),
            octets: png_b64.len() as u32,
            is_attachment: true,
        },
        PartDescriptor {
            section: "2".into(),
            mime_type: "text/calendar".into(),
            transfer_encoding: "7bit".into(),
            charset: Some("utf-8".into()),
            disposition: Some("inline".into()),
            filename: None,
            content_id: None,
            octets: ics_body.len() as u32,
            is_attachment: true,
        },
        PartDescriptor {
            section: "3".into(),
            mime_type: "application/pgp-signature".into(),
            transfer_encoding: "7bit".into(),
            charset: None,
            disposition: Some("attachment".into()),
            filename: Some("signature.asc".into()),
            content_id: None,
            octets: 58,
            is_attachment: true,
        },
        PartDescriptor {
            section: "4".into(),
            mime_type: "application/pdf".into(),
            transfer_encoding: "base64".into(),
            charset: None,
            disposition: Some("attachment".into()),
            filename: Some("report.pdf".into()),
            content_id: None,
            octets: pdf_b64.len() as u32,
            is_attachment: true,
        },
    ];
    // Notice: PDF section "4" and PGP signature section "3" are NOT fetched!
    let fetched_sections = HashMap::from([
        ("1.1".to_owned(), plain_body.as_bytes().to_vec()),
        ("1.2.1".to_owned(), html_body.as_bytes().to_vec()),
        ("1.2.2".to_owned(), png_b64.as_bytes().to_vec()),
        ("2".to_owned(), ics_body.as_bytes().to_vec()),
    ]);

    let actual = render_from_parts(headers.as_bytes(), &parts, &fetched_sections).unwrap();

    assert_eq!(actual.html, expected.html);
    assert_eq!(actual.text, expected.text);
    assert_eq!(actual.bcc, expected.bcc);
    assert_eq!(actual.has_remote_content, expected.has_remote_content);
    assert_eq!(actual.unsubscribe, expected.unsubscribe);
    assert_eq!(actual.calendar, expected.calendar);
    assert_eq!(actual.attachments.len(), expected.attachments.len());
    assert_eq!(actual.attachments[0].index, expected.attachments[0].index);
    assert_eq!(
        actual.attachments[0].filename,
        expected.attachments[0].filename
    );
    assert_eq!(
        actual.attachments[0].mime_type,
        expected.attachments[0].mime_type
    );
    assert!(actual.attachments[0].size >= expected.attachments[0].size);

    // 2. Legacy charsets (Shift_JIS, ISO-2022-JP, GBK) match render(&raw) identically.
    for (charset_name, body_bytes) in [
        (
            "Shift_JIS",
            b"\x90\xbf\x8b\x81\x8f\x91\x82\xcc\x82\xb2\x88\xc4\x93\xe0".as_slice(),
        ),
        (
            "ISO-2022-JP",
            b"\x1b$BL@F|$O\x1b(B10\x1b$B;~$G$9!#\x1b(B".as_slice(),
        ),
        ("gbk", b"\xc4\xe3\xba\xc3".as_slice()),
    ] {
        let legacy_headers = format!(
            "From: sender@example.com\r\nSubject: Legacy\r\nContent-Type: text/plain; charset={charset_name}\r\n\r\n"
        );
        let mut legacy_raw = legacy_headers.as_bytes().to_vec();
        legacy_raw.extend_from_slice(body_bytes);
        let expected_legacy = render(&legacy_raw).unwrap();
        let legacy_parts = vec![PartDescriptor {
            section: "1".into(),
            mime_type: "text/plain".into(),
            transfer_encoding: "8bit".into(),
            charset: Some(charset_name.into()),
            disposition: None,
            filename: None,
            content_id: None,
            octets: body_bytes.len() as u32,
            is_attachment: false,
        }];
        let legacy_sections = HashMap::from([("1".to_owned(), body_bytes.to_vec())]);
        let actual_legacy =
            render_from_parts(legacy_headers.as_bytes(), &legacy_parts, &legacy_sections).unwrap();
        assert_eq!(
            actual_legacy.text, expected_legacy.text,
            "charset={charset_name}"
        );
        assert_eq!(
            actual_legacy.html, expected_legacy.html,
            "charset={charset_name}"
        );
        assert_eq!(
            actual_legacy.bcc, expected_legacy.bcc,
            "charset={charset_name}"
        );
        assert_eq!(
            actual_legacy.has_remote_content, expected_legacy.has_remote_content,
            "charset={charset_name}"
        );
        assert_eq!(
            actual_legacy.unsubscribe, expected_legacy.unsubscribe,
            "charset={charset_name}"
        );
        assert_eq!(
            actual_legacy.calendar, expected_legacy.calendar,
            "charset={charset_name}"
        );
        assert_eq!(
            actual_legacy.attachments.len(),
            expected_legacy.attachments.len(),
            "charset={charset_name}"
        );
    }
}
