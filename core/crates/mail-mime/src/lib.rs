use std::borrow::Cow;
use std::collections::HashSet;

use base64::Engine;
use lettre::address::Envelope;
use lettre::message::header::ContentType;
use lettre::message::{
    Attachment as LettreAttachment, Mailbox as LettreMailbox, MessageBuilder, MultiPart, SinglePart,
};
use mail_model::{
    Address, Attachment, Error, ParsedHeaders, RenderedBody, Result, SavedMessage, SendingSignals,
    Unsubscribe, normalize_list_id, normalize_mailing_list,
};
use mail_parser::{AddressList, HeaderForm, Message, MessagePart};

mod charsets;
mod code_pages;
mod images;
mod sanitize;
mod tnef;

pub use images::readable_png;

const PREVIEW_LENGTH: usize = 180;
const INLINE_IMAGE_LIMIT: usize = 2 * 1024 * 1024;

fn header_section(bytes: &[u8]) -> &[u8] {
    for (i, window) in bytes.windows(2).enumerate() {
        if window == b"\n\n" {
            return &bytes[..i + 2];
        }
        if window == b"\r\n" && bytes.get(i + 2..i + 4) == Some(b"\r\n") {
            return &bytes[..i + 4];
        }
    }
    bytes
}

fn header_block(bytes: &[u8]) -> Cow<'_, [u8]> {
    let header = header_section(bytes);
    if header.ends_with(b"\r\n\r\n") || header.ends_with(b"\n\n") {
        Cow::Borrowed(header)
    } else {
        let mut raw = Vec::with_capacity(header.len() + 2);
        raw.extend_from_slice(header);
        raw.extend_from_slice(b"\r\n");
        Cow::Owned(raw)
    }
}

pub fn parse_summary(header: &[u8], partial_text: &[u8]) -> ParsedHeaders {
    let owned: Cow<'_, [u8]> = if partial_text.is_empty() {
        header_block(header)
    } else {
        let mut raw = Vec::with_capacity(header.len() + partial_text.len() + 2);
        raw.extend_from_slice(header);
        if !header.ends_with(b"\r\n\r\n") && !header.ends_with(b"\n\n") {
            raw.extend_from_slice(b"\r\n");
        }
        raw.extend_from_slice(partial_text);
        Cow::Owned(raw)
    };
    let Some(message) = charsets::parse(&owned) else {
        return ParsedHeaders::default();
    };
    let empty_cids = HashSet::new();
    let has_attachment = !partial_text.is_empty()
        && message
            .attachments()
            .any(|part| is_user_attachment(&part, &empty_cids));
    let has_calendar = (!partial_text.is_empty() && calendar(&message).is_some())
        || message
            .parts()
            .any(|part| part.is_content_type("text", "calendar"))
        || message
            .headers()
            .value("Content-Type")
            .and_then(|value| value.as_content_type())
            .is_some_and(|ct| {
                ct.ctype().eq_ignore_ascii_case("text")
                    && ct
                        .subtype()
                        .is_some_and(|sub| sub.eq_ignore_ascii_case("calendar"))
            });
    ParsedHeaders {
        message_id: message.message_id().map(str::to_owned),
        in_reply_to: message
            .in_reply_to()
            .and_then(|ids| ids.first().map(str::to_owned)),
        references: message
            .references()
            .map(|ids| ids.iter().map(str::to_owned).collect())
            .unwrap_or_default(),
        subject: message.subject().map(str::to_owned),
        from: addresses(message.from()),
        to: addresses(message.to()),
        cc: addresses(message.cc()),
        reply_to: addresses(message.reply_to()),
        date: message.date().map(|date| date.to_timestamp() * 1000),
        has_attachment,
        preview: message.body_preview(PREVIEW_LENGTH * 2).map(|preview| {
            normalize_whitespace(preview.trim_end_matches('\u{fffd}'), PREVIEW_LENGTH)
        }),
        signals: sending_signals(&message),
        original_sender: original_sender(&message),
        list_id: header_text(&message, "List-Id").and_then(|value| normalize_list_id(&value)),
        mailing_list: header_text(&message, "Mailing-List")
            .and_then(|value| normalize_mailing_list(&value)),
        has_calendar,
    }
}

fn header_text(message: &Message, name: &str) -> Option<String> {
    let header = message.headers().get(name)?;
    if let Some(text) = header.value().as_text() {
        return Some(text.to_owned());
    }
    let parsed = header.parse_as(HeaderForm::Text);
    parsed.value().as_text().map(str::to_owned)
}

const ORIGINAL_SENDER_HEADERS: &[&str] =
    &["X-SimpleLogin-Original-From", "X-AnonAddy-Original-Sender"];

fn original_sender(message: &Message) -> Option<String> {
    ORIGINAL_SENDER_HEADERS.iter().find_map(|name| {
        let parsed = message
            .headers()
            .get(*name)?
            .parse_as(HeaderForm::Addresses);
        addresses(parsed.value().as_address())
            .into_iter()
            .next()
            .map(|address| address.email)
    })
}

const MARKETING_MAILERS: &[&str] = &[
    "mailchimp",
    "sendinblue",
    "brevo",
    "klaviyo",
    "hubspot",
    "exacttarget",
    "salesforce",
    "campaign monitor",
    "emarsys",
    "selligent",
    "sarbacane",
    "mailerlite",
    "constant contact",
    "acoustic",
    "mailjet campaign",
];

const CAMPAIGN_HEADERS: &[&str] = &[
    "X-CSA-Complaints",
    "X-Campaign",
    "X-CampaignID",
    "X-Mailin-Campaign",
    "X-Mailjet-Campaign",
];

fn sending_signals(message: &Message) -> SendingSignals {
    let headers = message.headers();
    let text = |name: &str| {
        headers
            .value(name)
            .and_then(|value| value.as_text().map(str::to_ascii_lowercase))
    };
    let precedence = text("Precedence").unwrap_or_default();
    let auto_submitted = text("Auto-Submitted").unwrap_or_default();
    let mailer = text("X-Mailer").unwrap_or_default();
    SendingSignals {
        bulk: message.list_unsubscribe().is_some()
            || headers.contains("List-Id")
            || headers.contains("Mailing-List")
            || ["bulk", "list", "junk"].contains(&precedence.trim()),
        automated: (!auto_submitted.is_empty() && auto_submitted.trim() != "no")
            || precedence.trim() == "auto_reply"
            || headers.contains("X-Auto-Response-Suppress"),
        marketing: CAMPAIGN_HEADERS.iter().any(|name| headers.contains(*name))
            || MARKETING_MAILERS
                .iter()
                .any(|platform| mailer.contains(platform)),
        one_click: text("List-Unsubscribe-Post").is_some_and(|value| value.contains("one-click")),
    }
}

fn addresses(list: Option<AddressList>) -> Vec<Address> {
    list.map(|list| {
        list.mailboxes()
            .filter_map(|mailbox| {
                Some(Address {
                    name: mailbox
                        .name()
                        .map(str::to_owned)
                        .filter(|name| !name.trim().is_empty()),
                    email: mailbox.address()?.to_owned(),
                })
            })
            .collect()
    })
    .unwrap_or_default()
}

pub fn server_preview(text: &str) -> Option<String> {
    Some(normalize_whitespace(text, PREVIEW_LENGTH)).filter(|preview| !preview.is_empty())
}

fn normalize_whitespace(text: &str, max_characters: usize) -> String {
    if max_characters == 0 {
        return String::new();
    }
    let mut out = String::with_capacity(max_characters.min(text.len()));
    let mut count = 0;
    for word in text.split_whitespace() {
        if count > 0 {
            if count >= max_characters {
                break;
            }
            out.push(' ');
            count += 1;
        }
        for ch in word.chars() {
            if count >= max_characters {
                return out;
            }
            out.push(ch);
            count += 1;
        }
    }
    out
}

pub fn bcc_header_prefix(raw: &[u8], recipients: &[String]) -> Option<Vec<u8>> {
    if recipients.is_empty() {
        return None;
    }
    let header = header_block(raw);
    let visible: HashSet<String> = charsets::parse(&header)
        .map(|message| {
            addresses(message.to())
                .into_iter()
                .chain(addresses(message.cc()))
                .map(|address| address.email.to_lowercase())
                .collect()
        })
        .unwrap_or_default();
    let hidden: Vec<String> = recipients
        .iter()
        .filter(|recipient| !recipient.chars().any(char::is_control))
        .filter_map(|recipient| recipient.trim().parse::<lettre::Address>().ok())
        .map(|address| address.to_string())
        .filter(|address| !visible.contains(&address.to_lowercase()))
        .collect();
    if hidden.is_empty() {
        return None;
    }
    Some(format!("Bcc: {}\r\n", hidden.join(", ")).into_bytes())
}

pub fn with_bcc_header(raw: &[u8], recipients: &[String]) -> Vec<u8> {
    let Some(mut prefix) = bcc_header_prefix(raw, recipients) else {
        return raw.to_vec();
    };
    prefix.reserve_exact(raw.len());
    prefix.extend_from_slice(raw);
    prefix
}

pub struct DecodedAttachment {
    pub index: u32,
    pub filename: String,
    pub mime_type: String,
    pub bytes: Vec<u8>,
}

pub struct ParsedMessageWithAttachments {
    pub message: SavedMessage,
    pub attachments: Vec<DecodedAttachment>,
}

pub fn render(raw: &[u8]) -> Result<RenderedBody> {
    let message = charsets::parse(raw).ok_or_else(|| Error::Server("unreadable message".into()))?;
    Ok(render_parsed(&message, false).0)
}

fn render_parsed(
    message: &Message,
    extract_attachments: bool,
) -> (RenderedBody, Vec<DecodedAttachment>) {
    let has_html = message
        .html_body()
        .any(|part| part.is_content_type("text", "html"));
    let text = message.text_bodies().collect::<Vec<_>>().join("\n");
    let mut inline_content_ids = HashSet::new();
    let mut has_remote_content = false;
    let html = has_html.then(|| {
        let joined = message.html_bodies().collect::<Vec<_>>().join("\n");
        let sanitized = sanitize::sanitize_html(&joined);
        has_remote_content = references_remote_content(&sanitized);
        embed_inline_images(message, sanitized, &mut inline_content_ids)
    });
    let mut attachments = Vec::new();
    let mut decoded_attachments = Vec::new();
    for (index, part) in message
        .attachments()
        .enumerate()
        .filter(|(_, part)| is_user_attachment(part, &inline_content_ids))
    {
        let filename = attachment_filename(&part, index);
        let mime_type = attachment_mime_type(&part, &filename);
        let size = if extract_attachments {
            let bytes = part.decoded().into_owned();
            let size = bytes.len() as u64;
            decoded_attachments.push(DecodedAttachment {
                index: index as u32,
                filename: filename.clone(),
                mime_type: mime_type.clone(),
                bytes,
            });
            size
        } else {
            part.decoded_len() as u64
        };
        attachments.push(Attachment {
            index: index as u32,
            mime_type,
            filename,
            size,
        });
    }
    let body = RenderedBody {
        html,
        text,
        bcc: addresses(message.bcc()),
        has_remote_content,
        attachments,
        unsubscribe: unsubscribe(message),
        calendar: calendar(message),
    };
    (body, decoded_attachments)
}

fn calendar(message: &Message) -> Option<String> {
    let inline = message
        .parts()
        .find(|part| part.is_content_type("text", "calendar"));
    let attached = || {
        message.attachments().find(|part| {
            part.is_content_type("application", "ics")
                || part
                    .attachment_name()
                    .is_some_and(|name| name.to_ascii_lowercase().ends_with(".ics"))
        })
    };
    let part = inline.or_else(attached)?;
    Some(match part.text() {
        Some(text) => text.into_owned(),
        None => String::from_utf8_lossy(&part.decoded()).into_owned(),
    })
}

fn unsubscribe(message: &Message) -> Option<Unsubscribe> {
    let list = message.list_unsubscribe()?;
    let targets: Vec<&str> = list
        .mailboxes()
        .filter_map(|mailbox| mailbox.address())
        .collect();
    let https_url = targets
        .iter()
        .find(|target| target.to_ascii_lowercase().starts_with("https://"))
        .map(|target| (*target).to_owned());
    let mailto = targets
        .iter()
        .find(|target| target.to_ascii_lowercase().starts_with("mailto:"))
        .map(|target| (*target).to_owned());
    if https_url.is_none() && mailto.is_none() {
        return None;
    }
    let one_click = https_url.is_some()
        && message
            .headers()
            .get("List-Unsubscribe-Post")
            .is_some_and(|post| {
                String::from_utf8_lossy(post.raw_value()).contains("List-Unsubscribe=One-Click")
            });
    Some(Unsubscribe {
        https_url,
        mailto,
        one_click,
    })
}

fn contains_cid_prefix(html: &str) -> bool {
    html.as_bytes()
        .windows(4)
        .any(|window| window.eq_ignore_ascii_case(b"cid:"))
}

fn embed_inline_images(
    message: &Message,
    html: String,
    inline_content_ids: &mut HashSet<String>,
) -> String {
    if !contains_cid_prefix(&html) {
        return html;
    }
    let html_lower = html.to_ascii_lowercase();
    let mut data_uris: Vec<String> = Vec::new();
    let mut needles: Vec<(String, usize)> = Vec::new();

    for part in message.attachments() {
        let Some(content_id) = part.content_id() else {
            continue;
        };
        let cid_plain = format!("cid:{}", content_id.to_ascii_lowercase());
        let cid_encoded = content_id.contains('@').then(|| {
            format!(
                "cid:{}",
                content_id.replace('@', "%40").to_ascii_lowercase()
            )
        });
        let has_plain = html_lower.contains(&cid_plain);
        let has_encoded = cid_encoded
            .as_deref()
            .is_some_and(|encoded| html_lower.contains(encoded));
        if (!has_plain && !has_encoded) || part.decoded_len() > INLINE_IMAGE_LIMIT {
            continue;
        }
        let Some(content_type) = part.content_type() else {
            continue;
        };
        if !content_type.ctype().eq_ignore_ascii_case("image") {
            continue;
        }
        let decoded = part.decoded();
        let (mime_type, bytes) = match readable_png(&decoded) {
            Some(png) if png.len() <= INLINE_IMAGE_LIMIT => ("image/png".to_owned(), png),
            Some(_) => continue,
            None => {
                let Some(subtype) = content_type.subtype() else {
                    continue;
                };
                let candidate = format!("image/{}", subtype.to_ascii_lowercase());
                if !sanitize::is_safe_raster_mime(&candidate) {
                    continue;
                }
                (candidate, decoded.into_owned())
            }
        };
        let encoded = base64::engine::general_purpose::STANDARD.encode(bytes);
        let data_uri = format!("data:{mime_type};base64,{encoded}");
        let uri_index = data_uris.len();
        data_uris.push(data_uri);
        if has_plain {
            needles.push((cid_plain, uri_index));
        }
        if has_encoded && let Some(encoded_needle) = cid_encoded {
            needles.push((encoded_needle, uri_index));
        }
        inline_content_ids.insert(content_id.to_owned());
    }

    if needles.is_empty() {
        return html;
    }
    needles.sort_by_key(|a| std::cmp::Reverse(a.0.len()));

    let extra_capacity: usize = data_uris.iter().map(String::len).sum();
    let mut out = String::with_capacity(html.len() + extra_capacity);
    let mut last = 0;
    let mut cursor = 0;
    while let Some(rel) = html_lower[cursor..].find("cid:") {
        let pos = cursor + rel;
        let tail = &html_lower[pos..];
        if let Some((needle, uri_index)) = needles
            .iter()
            .find(|(needle, _)| tail.starts_with(needle.as_str()))
        {
            out.push_str(&html[last..pos]);
            out.push_str(&data_uris[*uri_index]);
            last = pos + needle.len();
            cursor = last;
        } else {
            cursor = pos + 4;
        }
    }
    out.push_str(&html[last..]);
    out
}

fn ends_with_ignore_ascii_case(haystack: &[u8], suffix: &[u8]) -> bool {
    haystack.len() >= suffix.len()
        && haystack[haystack.len() - suffix.len()..].eq_ignore_ascii_case(suffix)
}

fn references_remote_content(html: &str) -> bool {
    const PREFIXES: &[&[u8]] = &[
        b"src=\"",
        b"src='",
        b"url(",
        b"url(\"",
        b"url('",
        b"background=\"",
        b"srcset=\"",
    ];
    let bytes = html.as_bytes();
    if bytes.len() < 8 {
        return false;
    }
    let mut i = 4;
    while i + 4 <= bytes.len() {
        if (bytes[i] | 0x20) == b'h'
            && (bytes[i + 1] | 0x20) == b't'
            && (bytes[i + 2] | 0x20) == b't'
            && (bytes[i + 3] | 0x20) == b'p'
        {
            let before = &bytes[..i];
            if PREFIXES
                .iter()
                .any(|prefix| ends_with_ignore_ascii_case(before, prefix))
            {
                return true;
            }
            i += 4;
        } else {
            i += 1;
        }
    }
    false
}

fn is_signature_part(part: &MessagePart) -> bool {
    let Some(ct) = part.content_type() else {
        return false;
    };
    if !ct.ctype().eq_ignore_ascii_case("application") {
        return false;
    }
    ct.subtype().is_some_and(|sub| {
        sub.eq_ignore_ascii_case("pgp-signature")
            || sub.eq_ignore_ascii_case("pkcs7-signature")
            || sub.eq_ignore_ascii_case("x-pkcs7-signature")
            || sub.eq_ignore_ascii_case("pgp-encrypted")
    })
}

fn is_user_attachment(part: &MessagePart, inline_content_ids: &HashSet<String>) -> bool {
    if part
        .content_id()
        .is_some_and(|content_id| inline_content_ids.contains(content_id))
    {
        return false;
    }
    if is_signature_part(part) {
        return false;
    }
    let disposition = part.content_disposition();
    let is_explicit_attachment = disposition
        .as_ref()
        .is_some_and(|d| d.ctype().eq_ignore_ascii_case("attachment"));
    if is_explicit_attachment {
        return true;
    }
    let is_explicit_inline = disposition
        .as_ref()
        .is_some_and(|d| d.ctype().eq_ignore_ascii_case("inline"));
    let is_image = part
        .content_type()
        .is_some_and(|ct| ct.ctype().eq_ignore_ascii_case("image"));
    let is_text = part
        .content_type()
        .is_some_and(|ct| ct.ctype().eq_ignore_ascii_case("text"));
    if is_explicit_inline && (is_image || is_text) {
        return false;
    }
    if is_image && part.content_id().is_some() {
        return false;
    }
    true
}

fn attachment_filename(part: &MessagePart, index: usize) -> String {
    if let Some(name) = part.attachment_name() {
        return name.to_owned();
    }
    match part.nested() {
        Some(nested) => {
            let subject = nested
                .subject()
                .map(str::trim)
                .filter(|subject| !subject.is_empty())
                .unwrap_or("message");
            format!("{}.eml", subject.replace(['/', '\\'], "-"))
        }
        None if part.is_content_type("text", "calendar") => "invite.ics".to_owned(),
        None => format!("attachment-{}", index + 1),
    }
}

fn attachment_mime_type(part: &MessagePart, filename: &str) -> String {
    let declared = part
        .content_type()
        .map(|content_type| match content_type.subtype() {
            Some(subtype) => format!("{}/{}", content_type.ctype(), subtype),
            None => content_type.ctype().to_owned(),
        })
        .unwrap_or_else(|| "application/octet-stream".into())
        .to_ascii_lowercase();
    if declared == "application/octet-stream" && filename.to_ascii_lowercase().ends_with(".eml") {
        return "message/rfc822".into();
    }
    declared
}

pub fn attachment(raw: &[u8], index: u32) -> Option<(String, Vec<u8>)> {
    if let Some(tnef) = tnef::read(raw) {
        let file = tnef.files.into_iter().nth(index as usize)?;
        return Some((file.filename, file.data));
    }
    let message = charsets::parse(raw)?;
    let part = message.attachments().nth(index as usize)?;
    Some((
        attachment_filename(&part, index as usize),
        part.decoded().into_owned(),
    ))
}

pub fn attachments(raw: &[u8], indices: &[u32]) -> Vec<Option<(String, Vec<u8>)>> {
    if indices.is_empty() {
        return Vec::new();
    }
    if let Some(tnef) = tnef::read(raw) {
        return indices
            .iter()
            .map(|&index| {
                tnef.files
                    .get(index as usize)
                    .map(|file| (file.filename.clone(), file.data.clone()))
            })
            .collect();
    }
    let Some(message) = charsets::parse(raw) else {
        return vec![None; indices.len()];
    };
    let parts: Vec<_> = message.attachments().collect();
    indices
        .iter()
        .map(|&index| {
            let part = parts.get(index as usize)?;
            Some((
                attachment_filename(part, index as usize),
                part.decoded().into_owned(),
            ))
        })
        .collect()
}

pub fn decode_transfer_encoding(raw: &[u8], transfer_encoding: &str) -> Result<Vec<u8>> {
    let normalized = transfer_encoding.trim();
    if normalized.is_empty()
        || normalized.eq_ignore_ascii_case("7bit")
        || normalized.eq_ignore_ascii_case("8bit")
        || normalized.eq_ignore_ascii_case("binary")
    {
        return Ok(raw.to_vec());
    }
    if normalized.eq_ignore_ascii_case("base64") {
        return Ok(mail_parser::Encoding::Base64.decode(raw).into_owned());
    }
    if normalized.eq_ignore_ascii_case("quoted-printable") {
        return Ok(mail_parser::Encoding::QuotedPrintable
            .decode(raw)
            .into_owned());
    }
    Err(Error::InvalidInput(format!(
        "unsupported transfer encoding: {transfer_encoding}"
    )))
}

pub fn read_message(raw: &[u8]) -> Result<SavedMessage> {
    if let Some(tnef) = tnef::read(raw) {
        return tnef_message(tnef);
    }
    let message = charsets::parse(raw).ok_or_else(|| Error::Server("unreadable message".into()))?;
    let (body, _) = render_parsed(&message, false);
    Ok(saved_message_from_parsed(&message, body))
}

pub fn read_message_with_attachments(raw: &[u8]) -> Result<ParsedMessageWithAttachments> {
    if let Some(tnef) = tnef::read(raw) {
        return tnef_message_with_attachments(tnef);
    }
    let message = charsets::parse(raw).ok_or_else(|| Error::Server("unreadable message".into()))?;
    let (body, attachments) = render_parsed(&message, true);
    Ok(ParsedMessageWithAttachments {
        message: saved_message_from_parsed(&message, body),
        attachments,
    })
}

fn saved_message_from_parsed(message: &Message, body: RenderedBody) -> SavedMessage {
    SavedMessage {
        subject: message.subject().map(str::to_owned).unwrap_or_default(),
        from: addresses(message.from()),
        to: addresses(message.to()),
        cc: addresses(message.cc()),
        date: message.date().map(|date| date.to_timestamp() * 1000),
        body,
    }
}

fn tnef_message(tnef: tnef::Tnef) -> Result<SavedMessage> {
    tnef_message_with_attachments(tnef).map(|parsed| parsed.message)
}

fn tnef_message_with_attachments(tnef: tnef::Tnef) -> Result<ParsedMessageWithAttachments> {
    if tnef.files.is_empty() {
        return Err(Error::NotFound);
    }
    let mut attachments = Vec::with_capacity(tnef.files.len());
    let mut decoded_attachments = Vec::with_capacity(tnef.files.len());
    for (index, file) in tnef.files.into_iter().enumerate() {
        let mime_type = file
            .mime_type
            .unwrap_or_else(|| tnef::guessed_mime_type(&file.filename).to_owned());
        let size = file.data.len() as u64;
        attachments.push(Attachment {
            index: index as u32,
            mime_type: mime_type.clone(),
            size,
            filename: file.filename.clone(),
        });
        decoded_attachments.push(DecodedAttachment {
            index: index as u32,
            filename: file.filename,
            mime_type,
            bytes: file.data,
        });
    }
    Ok(ParsedMessageWithAttachments {
        message: SavedMessage {
            subject: tnef.subject.unwrap_or_default(),
            from: Vec::new(),
            to: Vec::new(),
            cc: Vec::new(),
            date: None,
            body: RenderedBody {
                html: None,
                text: String::new(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments,
                unsubscribe: None,
                calendar: None,
            },
        },
        attachments: decoded_attachments,
    })
}

pub struct OutgoingMessage<'a> {
    pub message_id: &'a str,
    pub from: &'a Address,
    pub to: &'a [Address],
    pub cc: &'a [Address],
    pub bcc: &'a [Address],
    pub subject: &'a str,
    pub body_text: &'a str,
    pub body_html: Option<&'a str>,
    pub in_reply_to: Option<&'a str>,
    pub references: &'a [String],
    pub attachments: Vec<AttachmentContent>,
    pub calendar: Option<&'a str>,
    pub draft: bool,
}

pub struct AttachmentContent {
    pub filename: String,
    pub mime_type: String,
    pub bytes: Vec<u8>,
}

pub struct BuiltMessage {
    pub raw: Vec<u8>,
    pub envelope_from: String,
    pub recipients: Vec<String>,
}

fn alternative_body(
    text: &str,
    html: Option<&str>,
    calendar: Option<&str>,
) -> Result<Option<MultiPart>> {
    let Some(calendar) = calendar else {
        return Ok(
            html.map(|html| MultiPart::alternative_plain_html(text.to_owned(), html.to_owned()))
        );
    };
    let method = calendar
        .lines()
        .find_map(|line| line.strip_prefix("METHOD:"))
        .map(str::trim)
        .filter(|method| !method.is_empty())
        .unwrap_or("REQUEST");
    let content_type =
        ContentType::parse(&format!("text/calendar; charset=UTF-8; method={method}"))
            .map_err(|error| Error::InvalidInput(error.to_string()))?;
    let mut alternative = MultiPart::alternative().singlepart(SinglePart::plain(text.to_owned()));
    if let Some(html) = html {
        alternative = alternative.singlepart(SinglePart::html(html.to_owned()));
    }
    Ok(Some(
        alternative.singlepart(
            SinglePart::builder()
                .header(content_type)
                .body(calendar.to_owned()),
        ),
    ))
}

pub fn build_message(outgoing: OutgoingMessage) -> Result<BuiltMessage> {
    let from = mailbox(outgoing.from)?;
    let mut builder = MessageBuilder::new()
        .from(from.clone())
        .subject(outgoing.subject)
        .message_id(Some(format!("<{}>", outgoing.message_id)));
    if outgoing.draft {
        builder = builder.keep_bcc().envelope(
            Envelope::new(Some(from.email.clone()), vec![from.email])
                .map_err(|error| Error::InvalidInput(error.to_string()))?,
        );
    }
    for address in outgoing.to {
        builder = builder.to(mailbox(address)?);
    }
    for address in outgoing.cc {
        builder = builder.cc(mailbox(address)?);
    }
    for address in outgoing.bcc {
        builder = builder.bcc(mailbox(address)?);
    }
    if let Some(in_reply_to) = outgoing.in_reply_to {
        builder = builder.in_reply_to(format!("<{in_reply_to}>"));
    }
    if !outgoing.references.is_empty() {
        let references = outgoing
            .references
            .iter()
            .map(|id| format!("<{id}>"))
            .collect::<Vec<_>>()
            .join(" ");
        builder = builder.references(references);
    }
    let text = outgoing.body_text.to_owned();
    let alternative = alternative_body(&text, outgoing.body_html, outgoing.calendar)?;
    let message = if outgoing.attachments.is_empty() {
        match alternative {
            Some(alternative) => builder.multipart(alternative),
            None => builder.header(ContentType::TEXT_PLAIN).body(text),
        }
    } else {
        let body = match alternative {
            Some(alternative) => MultiPart::mixed().multipart(alternative),
            None => MultiPart::mixed().singlepart(SinglePart::plain(text)),
        };
        let parts = outgoing
            .attachments
            .into_iter()
            .fold(body, |parts, attachment| {
                let content_type = ContentType::parse(&attachment.mime_type)
                    .unwrap_or_else(|_| ContentType::parse("application/octet-stream").unwrap());
                parts.singlepart(
                    LettreAttachment::new(attachment.filename).body(attachment.bytes, content_type),
                )
            });
        builder.multipart(parts)
    }
    .map_err(|error| Error::InvalidInput(error.to_string()))?;
    let envelope = message.envelope();
    Ok(BuiltMessage {
        raw: message.formatted(),
        envelope_from: envelope.from().map(ToString::to_string).unwrap_or_default(),
        recipients: envelope.to().iter().map(ToString::to_string).collect(),
    })
}

fn mailbox(address: &Address) -> Result<LettreMailbox> {
    let email = address
        .email
        .parse()
        .map_err(|_| Error::InvalidInput(format!("invalid address: {}", address.email)))?;
    Ok(LettreMailbox::new(address.name.clone(), email))
}

#[cfg(test)]
#[path = "../../../tests/mail_mime/lib.rs"]
mod tests;

#[cfg(test)]
mod regression_tests {
    use super::*;

    #[test]
    fn with_bcc_header_rejects_crlf_and_control_char_injection() {
        let raw = b"From: a@example.com\r\nTo: to@example.com\r\nSubject: Hi\r\n\r\nBody";
        let recipients = vec![
            "to@example.com".to_owned(),
            "evil@example.com\r\nX-Injected: yes\r\n\r\nPwned".to_owned(),
            "bad\naddr@example.com".to_owned(),
            "null\0@example.com".to_owned(),
            "not-an-email".to_owned(),
            "bcc@example.com".to_owned(),
        ];
        let result = String::from_utf8(with_bcc_header(raw, &recipients)).unwrap();
        assert!(result.starts_with("Bcc: bcc@example.com\r\n"));
        assert!(!result.contains("X-Injected"));
        assert!(!result.contains("evil@example.com"));
        assert!(!result.contains("not-an-email"));
    }

    #[test]
    fn with_bcc_header_returns_original_when_all_hidden_recipients_invalid() {
        let raw = b"From: a@example.com\r\nTo: to@example.com\r\n\r\nBody";
        let recipients = vec!["evil@example.com\r\nSubject: Spoof".to_owned()];
        assert_eq!(with_bcc_header(raw, &recipients), raw);
    }

    #[test]
    fn normalize_whitespace_streams_and_respects_char_limit() {
        assert_eq!(
            normalize_whitespace("  hello   world\t\nfoo  ", 100),
            "hello world foo"
        );
        assert_eq!(normalize_whitespace("hello   world", 5), "hello");
        assert_eq!(normalize_whitespace("hello   world", 6), "hello ");
        assert_eq!(normalize_whitespace("hello   world", 7), "hello w");
        assert_eq!(normalize_whitespace("héllo   wörld", 7), "héllo w");
        assert_eq!(normalize_whitespace("   ", 10), "");
        assert_eq!(normalize_whitespace("abc", 0), "");
    }

    #[test]
    fn references_remote_content_matches_case_insensitively_without_false_positives() {
        assert!(references_remote_content(
            r#"<img SRC="HTTPS://cdn.example/a.png">"#
        ));
        assert!(references_remote_content(
            r#"<img src='Http://cdn.example/a.png'>"#
        ));
        assert!(references_remote_content(
            r#"<div style="background: URL(https://cdn.example/a.png)">"#
        ));
        assert!(references_remote_content(
            r#"<table BACKGROUND="https://cdn.example/a.png">"#
        ));
        assert!(references_remote_content(
            r#"<img SRCSET="https://cdn.example/a.png 2x">"#
        ));
        assert!(!references_remote_content(
            r#"<p>Visit https://example.com today</p>"#
        ));
        assert!(!references_remote_content(
            r#"<img src="data:image/png;base64,AAAA">"#
        ));
    }

    #[test]
    fn embed_inline_images_handles_prefix_overlapping_cids_in_single_pass() {
        let raw = concat!(
            "From: a@example.com\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/related; boundary=\"b1\"\r\n",
            "\r\n",
            "--b1\r\n",
            "Content-Type: text/html; charset=utf-8\r\n",
            "\r\n",
            "<p><img src=\"cid:img1\"><img src=\"cid:img10\"></p>\r\n",
            "--b1\r\n",
            "Content-Type: image/png\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <img1>\r\n",
            "\r\n",
            "AAAA\r\n",
            "--b1\r\n",
            "Content-Type: image/png\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <img10>\r\n",
            "\r\n",
            "BBBB\r\n",
            "--b1--\r\n"
        );
        let body = render(raw.as_bytes()).unwrap();
        let html = body.html.unwrap();
        assert!(html.contains("data:image/png;base64,AAAA"));
        assert!(html.contains("data:image/png;base64,BBBB"));
        assert!(!html.contains("cid:"));
        assert!(body.attachments.is_empty());
    }

    #[test]
    fn parse_summary_extracts_list_id_mailing_list_bulk_signal_and_calendar() {
        let with_list_id = concat!(
            "From: bot@example.org\r\n",
            "Subject: Build #1\r\n",
            "List-Id: \"CI Feed\" <CI-Feed.Example.ORG>\r\n",
            "\r\n"
        );
        let parsed = parse_summary(with_list_id.as_bytes(), b"");
        assert_eq!(parsed.list_id.as_deref(), Some("ci-feed.example.org"));
        assert_eq!(parsed.mailing_list, None);
        assert!(parsed.signals.bulk);
        assert!(!parsed.has_calendar);

        let with_mailing_list = concat!(
            "From: list@example.org\r\n",
            "Subject: Digest\r\n",
            "Mailing-List: list dev@example.org; contact dev+owners@example.org\r\n",
            "\r\n"
        );
        let parsed = parse_summary(with_mailing_list.as_bytes(), b"");
        assert_eq!(parsed.list_id, None);
        assert_eq!(parsed.mailing_list.as_deref(), Some("dev@example.org"));
        assert!(parsed.signals.bulk);

        let with_calendar = concat!(
            "From: calendar@example.org\r\n",
            "Subject: Sync\r\n",
            "Content-Type: text/calendar; method=REQUEST; charset=utf-8\r\n",
            "\r\n"
        );
        let parsed = parse_summary(
            with_calendar.as_bytes(),
            b"BEGIN:VCALENDAR\r\nEND:VCALENDAR",
        );
        assert!(parsed.has_calendar);
    }

    #[test]
    fn attachments_extracts_multiple_indices_in_order_with_duplicates_and_missing() {
        let raw = concat!(
            "From: a@example.com\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/mixed; boundary=\"mix\"\r\n",
            "\r\n",
            "--mix\r\n",
            "Content-Type: text/plain\r\n",
            "\r\n",
            "Body\r\n",
            "--mix\r\n",
            "Content-Type: application/pdf; name=\"first.pdf\"\r\n",
            "Content-Disposition: attachment; filename=\"first.pdf\"\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "\r\n",
            "JVBERi0xLjQK\r\n",
            "--mix\r\n",
            "Content-Type: text/plain; name=\"second.txt\"\r\n",
            "Content-Disposition: attachment; filename=\"second.txt\"\r\n",
            "\r\n",
            "hello world\r\n",
            "--mix--\r\n"
        );
        assert!(attachments(raw.as_bytes(), &[]).is_empty());

        let extracted = attachments(raw.as_bytes(), &[1, 0, 99, 1]);
        assert_eq!(extracted.len(), 4);
        assert_eq!(extracted[0], attachment(raw.as_bytes(), 1));
        assert_eq!(extracted[1], attachment(raw.as_bytes(), 0));
        assert_eq!(extracted[2], None);
        assert_eq!(extracted[3], attachment(raw.as_bytes(), 1));
    }
}
