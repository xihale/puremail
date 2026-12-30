use std::borrow::Cow;
use std::collections::{HashMap, HashSet};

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

mod auth;
mod charsets;
mod code_pages;
mod images;
mod sanitize;
mod tnef;

pub use images::readable_png;

const PREVIEW_LENGTH: usize = 180;
pub const INLINE_IMAGE_LIMIT: usize = 2 * 1024 * 1024;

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
        sender_auth: auth::parse_sender_auth(&message),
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

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PartDescriptor {
    pub section: String,
    pub mime_type: String,
    pub transfer_encoding: String,
    pub charset: Option<String>,
    pub disposition: Option<String>,
    pub filename: Option<String>,
    pub content_id: Option<String>,
    pub octets: u32,
    pub is_attachment: bool,
}

pub fn estimate_decoded_size(octets: u32, transfer_encoding: &str) -> u64 {
    if transfer_encoding.trim().eq_ignore_ascii_case("base64") {
        (u64::from(octets) * 3) / 4
    } else {
        u64::from(octets)
    }
}

fn percent_decode_bytes(input: &str) -> Vec<u8> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%'
            && let Some(hex) = bytes.get(i + 1..i + 3)
            && let Ok(hex_str) = std::str::from_utf8(hex)
            && let Ok(val) = u8::from_str_radix(hex_str, 16)
        {
            out.push(val);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    out
}

pub fn decode_filename(raw: &str) -> String {
    // RFC 2231 extended parameter value: charset'language'percent-encoded
    let mut split = raw.splitn(3, '\'');
    if let (Some(charset_part), Some(_lang), Some(encoded)) =
        (split.next(), split.next(), split.next())
        && !charset_part.is_empty()
        && charset_part
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"-_.:".contains(&b))
        && charsets::has_charset(charset_part)
    {
        let decoded_bytes = percent_decode_bytes(encoded);
        return charsets::decode_with_charset(&decoded_bytes, charset_part);
    }

    // RFC 2047 encoded words: =?charset?B/Q?...?=
    if raw.contains("=?") {
        let synthetic = format!("Subject: {raw}\r\n\r\n");
        if let Some(message) = charsets::parse(synthetic.as_bytes())
            && let Some(subject) = message.subject()
            && !subject.is_empty()
        {
            return subject.to_owned();
        }
    }

    raw.to_owned()
}

pub fn render(raw: &[u8]) -> Result<RenderedBody> {
    let message = charsets::parse(raw).ok_or_else(|| Error::Server("unreadable message".into()))?;
    Ok(render_parsed(&message, false).0)
}

pub fn render_from_parts(
    headers: &[u8],
    parts: &[PartDescriptor],
    fetched_sections: &HashMap<String, Vec<u8>>,
) -> Result<RenderedBody> {
    let header_raw = header_block(headers);
    let header_msg =
        charsets::parse(&header_raw).ok_or_else(|| Error::Server("unreadable message".into()))?;

    let fallback_label = charsets::fallback_charset_from_labels(
        parts.iter().filter_map(|part| part.charset.as_deref()),
    );

    let mut text_parts = Vec::new();
    let mut html_parts = Vec::new();
    for part in parts.iter().filter(|part| !part.is_attachment) {
        if part.mime_type.eq_ignore_ascii_case("text/plain") {
            if let Some(raw_section) = fetched_sections.get(&part.section) {
                let decoded = decode_transfer_encoding(raw_section, &part.transfer_encoding)?;
                text_parts.push(charsets::decode_text_bytes(
                    &decoded,
                    part.charset.as_deref(),
                    false,
                    fallback_label,
                ));
            }
        } else if part.mime_type.eq_ignore_ascii_case("text/html")
            && let Some(raw_section) = fetched_sections.get(&part.section)
        {
            let decoded = decode_transfer_encoding(raw_section, &part.transfer_encoding)?;
            html_parts.push(charsets::decode_text_bytes(
                &decoded,
                part.charset.as_deref(),
                true,
                fallback_label,
            ));
        }
    }

    let text = text_parts.join("\n");
    let mut inline_content_ids = HashSet::new();
    let mut has_remote_content = false;
    let html = (!html_parts.is_empty()).then(|| {
        let joined = html_parts.join("\n");
        let sanitized = sanitize::sanitize_html(&joined);
        has_remote_content = references_remote_content(&sanitized);
        embed_inline_images_from_parts(parts, fetched_sections, sanitized, &mut inline_content_ids)
    });

    let calendar_text = calendar_from_parts(parts, fetched_sections, fallback_label);

    let mut attachments = Vec::new();
    for (index, part) in parts
        .iter()
        .filter(|part| part.is_attachment)
        .enumerate()
        .filter(|(_, part)| is_user_attachment_descriptor(part, &inline_content_ids))
    {
        let filename = attachment_filename_from_descriptor(part, index);
        let mime_type = attachment_mime_type_from_descriptor(part, &filename);
        let size = fetched_sections
            .get(&part.section)
            .and_then(|raw_section| {
                decode_transfer_encoding(raw_section, &part.transfer_encoding).ok()
            })
            .map_or_else(
                || estimate_decoded_size(part.octets, &part.transfer_encoding),
                |decoded| decoded.len() as u64,
            );
        attachments.push(Attachment {
            index: index as u32,
            mime_type,
            filename,
            size,
        });
    }

    Ok(RenderedBody {
        html,
        text,
        bcc: addresses(header_msg.bcc()),
        has_remote_content,
        attachments,
        unsubscribe: unsubscribe(&header_msg),
        calendar: calendar_text,
        sender_auth: auth::parse_sender_auth(&header_msg),
    })
}

fn calendar_from_parts(
    parts: &[PartDescriptor],
    fetched_sections: &HashMap<String, Vec<u8>>,
    fallback_label: &str,
) -> Option<String> {
    let inline = parts
        .iter()
        .find(|part| part.mime_type.eq_ignore_ascii_case("text/calendar"));
    let attached = || {
        parts.iter().filter(|part| part.is_attachment).find(|part| {
            part.mime_type.eq_ignore_ascii_case("application/ics")
                || part.filename.as_deref().is_some_and(|name| {
                    decode_filename(name).to_ascii_lowercase().ends_with(".ics")
                })
        })
    };
    let part = inline.or_else(attached)?;
    let raw_section = fetched_sections.get(&part.section)?;
    let decoded = decode_transfer_encoding(raw_section, &part.transfer_encoding).ok()?;
    if part.mime_type.to_ascii_lowercase().starts_with("text/") {
        Some(charsets::decode_text_bytes(
            &decoded,
            part.charset.as_deref(),
            false,
            fallback_label,
        ))
    } else {
        Some(String::from_utf8_lossy(&decoded).into_owned())
    }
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
        sender_auth: auth::parse_sender_auth(message),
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

enum InlineImageState {
    Pending,
    Ready(String),
    Skipped,
}

struct InlineImageCandidate<'a> {
    part: MessagePart<'a>,
    state: InlineImageState,
}

fn find_cid_prefix(bytes: &[u8], start: usize) -> Option<usize> {
    let mut i = start;
    while i + 4 <= bytes.len() {
        if (bytes[i] | 0x20) == b'c'
            && (bytes[i + 1] | 0x20) == b'i'
            && (bytes[i + 2] | 0x20) == b'd'
            && bytes[i + 3] == b':'
        {
            return Some(i);
        }
        i += 1;
    }
    None
}

fn is_cid_delimiter(byte: u8) -> bool {
    matches!(
        byte,
        b'"' | b'\'' | b')' | b'>' | b'<' | b' ' | b'\t' | b'\n' | b'\r' | b'\x0c'
    )
}

fn encode_inline_image_bytes(subtype: &str, decoded: Cow<'_, [u8]>) -> Option<String> {
    let (mime_type, bytes): (Cow<'static, str>, Cow<'_, [u8]>) = match readable_png(&decoded) {
        Some(png) if png.len() <= INLINE_IMAGE_LIMIT => {
            (Cow::Borrowed("image/png"), Cow::Owned(png))
        }
        Some(_) => return None,
        None => {
            let candidate = format!("image/{}", subtype.to_ascii_lowercase());
            if !sanitize::is_safe_raster_mime(&candidate) {
                return None;
            }
            (Cow::Owned(candidate), decoded)
        }
    };
    let raw_bytes = bytes.as_ref();
    let encoded_len = base64::encoded_len(raw_bytes.len(), true)?;
    let mut data_uri =
        String::with_capacity("data:".len() + mime_type.len() + ";base64,".len() + encoded_len);
    data_uri.push_str("data:");
    data_uri.push_str(&mime_type);
    data_uri.push_str(";base64,");
    base64::engine::general_purpose::STANDARD.encode_string(raw_bytes, &mut data_uri);
    Some(data_uri)
}

fn encode_inline_image(part: &MessagePart<'_>) -> Option<String> {
    let content_type = part.content_type()?;
    let subtype = content_type.subtype()?;
    encode_inline_image_bytes(subtype, part.decoded())
}

fn resolve_inline_image<'a>(
    candidate: &'a mut InlineImageCandidate<'_>,
    inline_content_ids: &mut HashSet<String>,
) -> Option<&'a str> {
    if matches!(candidate.state, InlineImageState::Pending) {
        candidate.state = encode_inline_image(&candidate.part)
            .map(InlineImageState::Ready)
            .unwrap_or(InlineImageState::Skipped);
        if matches!(candidate.state, InlineImageState::Ready(_))
            && let Some(content_id) = candidate.part.content_id()
        {
            inline_content_ids.insert(content_id.to_owned());
        }
    }
    match &candidate.state {
        InlineImageState::Ready(data_uri) => Some(data_uri.as_str()),
        InlineImageState::Pending | InlineImageState::Skipped => None,
    }
}

fn embed_inline_images(
    message: &Message,
    html: String,
    inline_content_ids: &mut HashSet<String>,
) -> String {
    let mut candidates: Vec<InlineImageCandidate<'_>> = Vec::new();
    let mut cid_map: HashMap<String, usize> = HashMap::new();

    for part in message.attachments() {
        let Some(content_id) = part.content_id().filter(|id| !id.is_empty()) else {
            continue;
        };
        if part.decoded_len() > INLINE_IMAGE_LIMIT {
            continue;
        }
        let Some(content_type) = part.content_type() else {
            continue;
        };
        if !content_type.ctype().eq_ignore_ascii_case("image") {
            continue;
        }
        let candidate_index = candidates.len();
        let cid_lower = content_id.to_ascii_lowercase();
        let cid_encoded = cid_lower
            .contains('@')
            .then(|| cid_lower.replace('@', "%40"));
        cid_map.entry(cid_lower).or_insert(candidate_index);
        if let Some(encoded) = cid_encoded {
            cid_map.entry(encoded).or_insert(candidate_index);
        }
        candidates.push(InlineImageCandidate {
            part,
            state: InlineImageState::Pending,
        });
    }

    if cid_map.is_empty() {
        return html;
    }

    rewrite_cid_references(html, &cid_map, |candidate_index| {
        resolve_inline_image(&mut candidates[candidate_index], inline_content_ids)
            .map(str::to_owned)
    })
}

struct PartInlineImageCandidate<'a> {
    content_id: &'a str,
    subtype: &'a str,
    raw_section: &'a [u8],
    transfer_encoding: &'a str,
    state: InlineImageState,
}

fn resolve_part_inline_image<'a>(
    candidate: &'a mut PartInlineImageCandidate<'_>,
    inline_content_ids: &mut HashSet<String>,
) -> Option<&'a str> {
    if matches!(candidate.state, InlineImageState::Pending) {
        candidate.state =
            decode_transfer_encoding(candidate.raw_section, candidate.transfer_encoding)
                .ok()
                .filter(|decoded| decoded.len() <= INLINE_IMAGE_LIMIT)
                .and_then(|decoded| {
                    encode_inline_image_bytes(candidate.subtype, Cow::Owned(decoded))
                })
                .map(InlineImageState::Ready)
                .unwrap_or(InlineImageState::Skipped);
        if matches!(candidate.state, InlineImageState::Ready(_)) {
            inline_content_ids.insert(candidate.content_id.to_owned());
        }
    }
    match &candidate.state {
        InlineImageState::Ready(data_uri) => Some(data_uri.as_str()),
        InlineImageState::Pending | InlineImageState::Skipped => None,
    }
}

fn embed_inline_images_from_parts(
    parts: &[PartDescriptor],
    fetched_sections: &HashMap<String, Vec<u8>>,
    html: String,
    inline_content_ids: &mut HashSet<String>,
) -> String {
    let mut candidates: Vec<PartInlineImageCandidate<'_>> = Vec::new();
    let mut cid_map: HashMap<String, usize> = HashMap::new();

    for part in parts.iter().filter(|part| part.is_attachment) {
        let Some(content_id) = part.content_id.as_deref().filter(|id| !id.is_empty()) else {
            continue;
        };
        let Some((ty, subtype)) = part.mime_type.split_once('/') else {
            continue;
        };
        if !ty.eq_ignore_ascii_case("image") || subtype.is_empty() {
            continue;
        }
        let Some(raw_section) = fetched_sections.get(&part.section) else {
            continue;
        };
        let candidate_index = candidates.len();
        let cid_lower = content_id.to_ascii_lowercase();
        let cid_encoded = cid_lower
            .contains('@')
            .then(|| cid_lower.replace('@', "%40"));
        cid_map.entry(cid_lower).or_insert(candidate_index);
        if let Some(encoded) = cid_encoded {
            cid_map.entry(encoded).or_insert(candidate_index);
        }
        candidates.push(PartInlineImageCandidate {
            content_id,
            subtype,
            raw_section: raw_section.as_slice(),
            transfer_encoding: part.transfer_encoding.as_str(),
            state: InlineImageState::Pending,
        });
    }

    if cid_map.is_empty() {
        return html;
    }

    rewrite_cid_references(html, &cid_map, |candidate_index| {
        resolve_part_inline_image(&mut candidates[candidate_index], inline_content_ids)
            .map(str::to_owned)
    })
}

fn rewrite_cid_references(
    html: String,
    cid_map: &HashMap<String, usize>,
    mut resolve: impl FnMut(usize) -> Option<String>,
) -> String {
    let mut cid_lengths: Vec<usize> = cid_map.keys().map(String::len).collect();
    cid_lengths.sort_unstable_by(|a, b| b.cmp(a));
    cid_lengths.dedup();
    let max_cid_len = cid_lengths[0];

    let bytes = html.as_bytes();
    let mut scratch = String::with_capacity(max_cid_len);
    let mut out: Option<String> = None;
    let mut last = 0;
    let mut cursor = 0;

    while let Some(pos) = find_cid_prefix(bytes, cursor) {
        let cid_start = pos + 4;
        let limit = (cid_start + max_cid_len).min(bytes.len());
        let mut token_end = cid_start;
        while token_end < limit && !is_cid_delimiter(bytes[token_end]) {
            token_end += 1;
        }
        while !html.is_char_boundary(token_end) {
            token_end -= 1;
        }
        if token_end == cid_start {
            cursor = cid_start;
            continue;
        }

        scratch.clear();
        scratch.push_str(&html[cid_start..token_end]);
        scratch.make_ascii_lowercase();

        let mut matched = cid_map
            .get(scratch.as_str())
            .copied()
            .map(|idx| (idx, scratch.len()));
        if matched.is_none() {
            for &len in &cid_lengths {
                if len >= scratch.len() || !scratch.is_char_boundary(len) {
                    continue;
                }
                if let Some(&idx) = cid_map.get(&scratch[..len]) {
                    matched = Some((idx, len));
                    break;
                }
            }
        }

        if let Some((candidate_index, matched_len)) = matched
            && let Some(data_uri) = resolve(candidate_index)
        {
            let out = out.get_or_insert_with(|| String::with_capacity(html.len() + data_uri.len()));
            out.push_str(&html[last..pos]);
            out.push_str(&data_uri);
            last = cid_start + matched_len;
            cursor = last;
        } else {
            cursor = cid_start;
        }
    }

    match out {
        Some(mut out) => {
            out.push_str(&html[last..]);
            out
        }
        None => html,
    }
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

fn is_signature_mime_type(ty: &str, subtype: &str) -> bool {
    ty.eq_ignore_ascii_case("application")
        && (subtype.eq_ignore_ascii_case("pgp-signature")
            || subtype.eq_ignore_ascii_case("pkcs7-signature")
            || subtype.eq_ignore_ascii_case("x-pkcs7-signature")
            || subtype.eq_ignore_ascii_case("pgp-encrypted"))
}

fn is_signature_part(part: &MessagePart) -> bool {
    let Some(ct) = part.content_type() else {
        return false;
    };
    ct.subtype()
        .is_some_and(|sub| is_signature_mime_type(ct.ctype(), sub))
}

fn is_user_attachment_descriptor(
    part: &PartDescriptor,
    inline_content_ids: &HashSet<String>,
) -> bool {
    if part
        .content_id
        .as_deref()
        .is_some_and(|content_id| inline_content_ids.contains(content_id))
    {
        return false;
    }
    if let Some((ty, subtype)) = part.mime_type.split_once('/')
        && is_signature_mime_type(ty, subtype)
    {
        return false;
    }
    let is_explicit_attachment = part
        .disposition
        .as_deref()
        .is_some_and(|d| d.eq_ignore_ascii_case("attachment"));
    if is_explicit_attachment {
        return true;
    }
    let is_explicit_inline = part
        .disposition
        .as_deref()
        .is_some_and(|d| d.eq_ignore_ascii_case("inline"));
    let is_image = part
        .mime_type
        .split_once('/')
        .is_some_and(|(ty, _)| ty.eq_ignore_ascii_case("image"));
    let is_text = part
        .mime_type
        .split_once('/')
        .is_some_and(|(ty, _)| ty.eq_ignore_ascii_case("text"));
    if is_explicit_inline && (is_image || is_text) {
        return false;
    }
    if is_image && part.content_id.is_some() {
        return false;
    }
    true
}

fn attachment_filename_from_descriptor(part: &PartDescriptor, index: usize) -> String {
    if let Some(name) = part.filename.as_deref() {
        let decoded = decode_filename(name);
        if !decoded.is_empty() {
            return decoded;
        }
    }
    if part.mime_type.eq_ignore_ascii_case("text/calendar") {
        "invite.ics".to_owned()
    } else if part.mime_type.eq_ignore_ascii_case("message/rfc822") {
        "message.eml".to_owned()
    } else {
        format!("attachment-{}", index + 1)
    }
}

fn attachment_mime_type_from_descriptor(part: &PartDescriptor, filename: &str) -> String {
    let declared = part.mime_type.to_ascii_lowercase();
    if declared == "application/octet-stream" && filename.to_ascii_lowercase().ends_with(".eml") {
        return "message/rfc822".into();
    }
    declared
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
    let list_id = header_text(message, "List-Id")
        .and_then(|value| normalize_list_id(&value))
        .or_else(|| {
            header_text(message, "Mailing-List").and_then(|value| normalize_mailing_list(&value))
        });
    let sender_auth = body
        .sender_auth
        .clone()
        .or_else(|| auth::parse_sender_auth(message));
    SavedMessage {
        subject: message.subject().map(str::to_owned).unwrap_or_default(),
        from: addresses(message.from()),
        to: addresses(message.to()),
        cc: addresses(message.cc()),
        reply_to: addresses(message.reply_to()),
        list_id,
        date: message.date().map(|date| date.to_timestamp() * 1000),
        sender_auth,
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
            reply_to: Vec::new(),
            list_id: None,
            date: None,
            sender_auth: None,
            body: RenderedBody {
                html: None,
                text: String::new(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments,
                unsubscribe: None,
                calendar: None,
                sender_auth: None,
            },
        },
        attachments: decoded_attachments,
    })
}

pub struct OutgoingMessage<'a> {
    pub message_id: &'a str,
    pub from: &'a Address,
    pub reply_to: Option<&'a Address>,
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
    pub content_id: Option<String>,
    pub is_inline: bool,
}

pub struct BuiltMessage {
    pub raw: Vec<u8>,
    pub envelope_from: String,
    pub recipients: Vec<String>,
}

fn normalized_content_id(raw: &str) -> Option<String> {
    let trimmed = raw
        .trim()
        .trim_start_matches('<')
        .trim_end_matches('>')
        .trim();
    if trimmed.is_empty() || trimmed.chars().any(char::is_control) {
        return None;
    }
    Some(trimmed.to_owned())
}

fn build_html_part(html: &str, inline_attachments: Vec<AttachmentContent>) -> Result<HtmlBodyPart> {
    if inline_attachments.is_empty() {
        return Ok(HtmlBodyPart::Single(SinglePart::html(html.to_owned())));
    }
    let mut related = MultiPart::related().singlepart(SinglePart::html(html.to_owned()));
    for attachment in inline_attachments {
        let content_type = ContentType::parse(&attachment.mime_type)
            .unwrap_or_else(|_| ContentType::parse("application/octet-stream").unwrap());
        let cid = attachment
            .content_id
            .as_deref()
            .and_then(normalized_content_id)
            .ok_or_else(|| Error::InvalidInput("missing inline content_id".into()))?;
        related = related
            .singlepart(LettreAttachment::new_inline(cid).body(attachment.bytes, content_type));
    }
    Ok(HtmlBodyPart::Related(related))
}

enum HtmlBodyPart {
    Single(SinglePart),
    Related(MultiPart),
}

fn alternative_body(
    text: &str,
    html: Option<&str>,
    inline_attachments: Vec<AttachmentContent>,
    calendar: Option<&str>,
) -> Result<Option<MultiPart>> {
    let html_part = match html {
        Some(html) => Some(build_html_part(html, inline_attachments)?),
        None => None,
    };
    let Some(calendar) = calendar else {
        return Ok(html_part.map(|part| match part {
            HtmlBodyPart::Single(single) => MultiPart::alternative()
                .singlepart(SinglePart::plain(text.to_owned()))
                .singlepart(single),
            HtmlBodyPart::Related(related) => MultiPart::alternative()
                .singlepart(SinglePart::plain(text.to_owned()))
                .multipart(related),
        }));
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
    if let Some(part) = html_part {
        alternative = match part {
            HtmlBodyPart::Single(single) => alternative.singlepart(single),
            HtmlBodyPart::Related(related) => alternative.multipart(related),
        };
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
    if let Some(reply_to) = outgoing.reply_to {
        builder = builder.reply_to(mailbox(reply_to)?);
    }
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
    let has_html = outgoing.body_html.is_some();
    let mut inline_attachments = Vec::new();
    let mut regular_attachments = Vec::new();
    for attachment in outgoing.attachments {
        if has_html
            && attachment.is_inline
            && attachment
                .content_id
                .as_deref()
                .and_then(normalized_content_id)
                .is_some()
        {
            inline_attachments.push(attachment);
        } else {
            regular_attachments.push(attachment);
        }
    }
    let text = outgoing.body_text.to_owned();
    let alternative = alternative_body(
        &text,
        outgoing.body_html,
        inline_attachments,
        outgoing.calendar,
    )?;
    let message = if regular_attachments.is_empty() {
        match alternative {
            Some(alternative) => builder.multipart(alternative),
            None => builder.header(ContentType::TEXT_PLAIN).body(text),
        }
    } else {
        let body = match alternative {
            Some(alternative) => MultiPart::mixed().multipart(alternative),
            None => MultiPart::mixed().singlepart(SinglePart::plain(text)),
        };
        let parts = regular_attachments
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
    fn embed_inline_images_skips_non_image_and_oversized_attachments() {
        let oversized = vec![b'A'; INLINE_IMAGE_LIMIT + 1];
        let mut raw = Vec::new();
        raw.extend_from_slice(
            b"From: a@example.com\r\n\
              MIME-Version: 1.0\r\n\
              Content-Type: multipart/related; boundary=\"b1\"\r\n\
              \r\n\
              --b1\r\n\
              Content-Type: text/html; charset=utf-8\r\n\
              \r\n\
              <p><img src=\"cid:doc1\"><img src=\"cid:huge\"><img src=\"cid:ok\"></p>\r\n\
              --b1\r\n\
              Content-Type: application/pdf\r\n\
              Content-Disposition: attachment; filename=\"doc.pdf\"\r\n\
              Content-ID: <doc1>\r\n\
              \r\n\
              %PDF-1.4\r\n\
              --b1\r\n\
              Content-Type: image/png\r\n\
              Content-Disposition: attachment; filename=\"huge.png\"\r\n\
              Content-ID: <huge>\r\n\
              \r\n",
        );
        raw.extend_from_slice(&oversized);
        raw.extend_from_slice(
            b"\r\n\
              --b1\r\n\
              Content-Type: image/png\r\n\
              Content-Transfer-Encoding: base64\r\n\
              Content-ID: <ok>\r\n\
              \r\n\
              AAAA\r\n\
              --b1--\r\n",
        );

        let body = render(&raw).unwrap();
        let html = body.html.unwrap();
        assert!(html.contains("cid:doc1"));
        assert!(html.contains("cid:huge"));
        assert!(html.contains("data:image/png;base64,AAAA"));
        assert!(!html.contains("cid:ok"));
        let filenames: Vec<&str> = body
            .attachments
            .iter()
            .map(|a| a.filename.as_str())
            .collect();
        assert_eq!(filenames, vec!["doc.pdf", "huge.png"]);
    }

    #[test]
    fn embed_inline_images_ignores_unreferenced_and_unsafe_inline_images() {
        let raw = concat!(
            "From: a@example.com\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/related; boundary=\"b1\"\r\n",
            "\r\n",
            "--b1\r\n",
            "Content-Type: text/html; charset=utf-8\r\n",
            "\r\n",
            "<p><img src=\"cid:vector\"><img src=\"cid:missing\"></p>\r\n",
            "--b1\r\n",
            "Content-Type: image/svg+xml\r\n",
            "Content-Disposition: attachment; filename=\"vector.svg\"\r\n",
            "Content-ID: <vector>\r\n",
            "\r\n",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>\r\n",
            "--b1\r\n",
            "Content-Type: image/png\r\n",
            "Content-Disposition: attachment; filename=\"unused.png\"\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <unused>\r\n",
            "\r\n",
            "AAAA\r\n",
            "--b1--\r\n"
        );
        let message = charsets::parse(raw.as_bytes()).unwrap();
        let mut inline_cids = HashSet::new();
        let original = "<p><img src=\"cid:vector\"><img src=\"cid:missing\"></p>".to_owned();
        let result = embed_inline_images(&message, original.clone(), &mut inline_cids);
        assert_eq!(result, original);
        assert!(inline_cids.is_empty());

        let body = render(raw.as_bytes()).unwrap();
        let filenames: Vec<&str> = body
            .attachments
            .iter()
            .map(|a| a.filename.as_str())
            .collect();
        assert_eq!(filenames, vec!["vector.svg", "unused.png"]);
    }

    #[test]
    fn embed_inline_images_matches_mixed_case_percent_encoded_and_utf8_boundaries() {
        let raw = concat!(
            "From: a@example.com\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/related; boundary=\"b1\"\r\n",
            "\r\n",
            "--b1\r\n",
            "Content-Type: text/html; charset=utf-8\r\n",
            "\r\n",
            "<p><img src=\"CID:Logo@Example.COM\"><img src=\"cId:LOGO%40example.com\">\
             <img src=\"cid:img1é\"><img src=\"cid:img10\"></p>\r\n",
            "--b1\r\n",
            "Content-Type: image/png\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <logo@example.com>\r\n",
            "\r\n",
            "AAAA\r\n",
            "--b1\r\n",
            "Content-Type: image/png\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <img1>\r\n",
            "\r\n",
            "BBBB\r\n",
            "--b1\r\n",
            "Content-Type: image/png\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <img10>\r\n",
            "\r\n",
            "CCCC\r\n",
            "--b1--\r\n"
        );
        let body = render(raw.as_bytes()).unwrap();
        let html = body.html.unwrap();
        assert_eq!(html.matches("data:image/png;base64,AAAA").count(), 2);
        assert!(html.contains("data:image/png;base64,BBBBé"));
        assert!(html.contains("data:image/png;base64,CCCC"));
        assert!(!html.to_ascii_lowercase().contains("cid:"));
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

    #[test]
    #[ignore = "manual performance benchmark"]
    fn benchmark_embed_inline_images() {
        let mut raw = String::from(
            "From: a@example.com\r\n\
             MIME-Version: 1.0\r\n\
             Content-Type: multipart/related; boundary=\"bench\"\r\n\
             \r\n\
             --bench\r\n\
             Content-Type: text/html; charset=utf-8\r\n\
             \r\n",
        );

        let mut html = String::with_capacity(128 * 1024);
        html.push_str("<html><body>");
        for section in 0..80 {
            let cid_index = section % 20;
            html.push_str(&format!(
                "<section><h2>Section #{section}</h2>\
                 <p>Newsletter paragraph with details about item #{section} and links to resources. \
                 Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt \
                 ut labore et dolore magna aliqua.</p>\
                 <img src=\"CID:inline-{cid_index}@example.com\" alt=\"img-{cid_index}\">\
                 <img src=\"cid:inline-{cid_index}%40example.com\" alt=\"img-enc-{cid_index}\">\
                 <p>Reference text mentioning cid:missing-{section}@example.com for coverage.</p>\
                 </section>"
            ));
        }
        html.push_str("</body></html>");
        raw.push_str(&html);
        raw.push_str("\r\n");

        let image_payload = base64::engine::general_purpose::STANDARD.encode(vec![0x89u8; 4096]);
        for i in 0..20 {
            raw.push_str(&format!(
                "--bench\r\n\
                 Content-Type: image/png\r\n\
                 Content-Transfer-Encoding: base64\r\n\
                 Content-ID: <inline-{i}@example.com>\r\n\
                 \r\n\
                 {image_payload}\r\n"
            ));
        }
        for i in 0..20 {
            raw.push_str(&format!(
                "--bench\r\n\
                 Content-Type: image/png\r\n\
                 Content-Transfer-Encoding: base64\r\n\
                 Content-ID: <unused-{i}@example.com>\r\n\
                 \r\n\
                 {image_payload}\r\n"
            ));
        }
        for i in 0..20 {
            raw.push_str(&format!(
                "--bench\r\n\
                 Content-Type: application/pdf\r\n\
                 Content-Transfer-Encoding: base64\r\n\
                 Content-ID: <doc-{i}@example.com>\r\n\
                 \r\n\
                 JVBERi0xLjQK\r\n"
            ));
        }
        raw.push_str("--bench--\r\n");

        let message = charsets::parse(raw.as_bytes()).expect("parse benchmark message");
        let sanitized = sanitize::sanitize_html(&html);

        // Warm up and verify correctness
        let mut warm_cids = HashSet::new();
        let first = embed_inline_images(&message, sanitized.clone(), &mut warm_cids);
        assert_eq!(warm_cids.len(), 20);
        assert!(first.contains("data:image/png;base64,"));
        assert!(first.contains("cid:missing-0@example.com"));

        let iterations = 100;
        let start = std::time::Instant::now();
        let mut total_len = 0usize;
        for _ in 0..iterations {
            let mut cids = HashSet::new();
            let out = embed_inline_images(
                std::hint::black_box(&message),
                std::hint::black_box(sanitized.clone()),
                &mut cids,
            );
            total_len += std::hint::black_box(out).len();
        }
        let elapsed = start.elapsed();
        let per_iter_us = elapsed.as_secs_f64() * 1_000_000.0 / iterations as f64;
        eprintln!(
            "embed_inline_images benchmark: input={} bytes, output={} bytes, {} iters in {:?} ({:.1} us/iter)",
            sanitized.len(),
            total_len / iterations,
            iterations,
            elapsed,
            per_iter_us
        );
    }

    #[test]
    fn build_message_preserves_rfc822_attachment_headers_and_mime_structure() {
        let original_eml = concat!(
            "Received: from mx.attacker.example (mx.attacker.example [185.220.101.4])\r\n",
            "\tby mail.acme-corp.example with ESMTPS id abc123;\r\n",
            "\tTue, 29 Dec 2026 10:12:00 +0000\r\n",
            "Authentication-Results: mail.acme-corp.example;\r\n",
            "\tdkim=pass header.d=acme-corp.example header.s=s1;\r\n",
            "\tspf=fail smtp.mailfrom=security@acme-corp.example\r\n",
            "DKIM-Signature: v=1; a=rsa-sha256; d=acme-corp.example; s=s1;\r\n",
            "\th=from:to:subject:date:message-id; bh=47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=;\r\n",
            "\tb=ZmFrZWRraW1zaWduYXR1cmU=\r\n",
            "From: Acme Security <security@acme-corp.example>\r\n",
            "To: Alex <alex@acme-corp.example>\r\n",
            "Subject: Security alert: unusual sign-in attempt\r\n",
            "Date: Tue, 29 Dec 2026 10:12:00 +0000\r\n",
            "Message-ID: <alert-123@acme-corp.example>\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/alternative; boundary=\"inner-boundary\"\r\n",
            "\r\n",
            "--inner-boundary\r\n",
            "Content-Type: text/plain; charset=utf-8\r\n",
            "\r\n",
            "Unusual sign-in attempt detected.\r\n",
            "--inner-boundary\r\n",
            "Content-Type: text/html; charset=utf-8\r\n",
            "\r\n",
            "<p>Unusual sign-in attempt detected.</p>\r\n",
            "--inner-boundary--\r\n",
        );

        let from = Address {
            name: Some("Alex".to_owned()),
            email: "alex@acme-corp.example".to_owned(),
        };
        let to = vec![Address {
            name: Some("Security Desk".to_owned()),
            email: "abuse@acme-corp.example".to_owned(),
        }];
        let built = build_message(OutgoingMessage {
            message_id: "<fwd-123@acme-corp.example>",
            from: &from,
            reply_to: None,
            to: &to,
            cc: &[],
            bcc: &[],
            subject: "Fwd: Security alert: unusual sign-in attempt",
            body_text: "Please investigate this suspicious sign-in alert.",
            body_html: None,
            in_reply_to: None,
            references: &[],
            attachments: vec![AttachmentContent {
                filename: "Security alert unusual sign-in attempt.eml".to_owned(),
                mime_type: "message/rfc822".to_owned(),
                bytes: original_eml.as_bytes().to_vec(),
                content_id: None,
                is_inline: false,
            }],
            calendar: None,
            draft: false,
        })
        .expect("build_message should succeed with message/rfc822 attachment");

        let parsed = charsets::parse(&built.raw).expect("parse built message");
        let rfc822_part = parsed
            .attachments()
            .find(|part| part.is_content_type("message", "rfc822"))
            .expect("built message should contain a message/rfc822 attachment part");

        assert_eq!(
            rfc822_part.attachment_name(),
            Some("Security alert unusual sign-in attempt.eml")
        );
        assert_eq!(rfc822_part.decoded().as_ref(), original_eml.as_bytes());
    }
}
