use crate::ParsedHeaders;
use crate::category::{SendingSignals, is_automated_sender};

pub const DEFAULT_BURST_WINDOW_MINUTES: u32 = 20;
pub const MIN_BURST_WINDOW_MINUTES: u32 = 15;
pub const MAX_BURST_WINDOW_MINUTES: u32 = 30;
pub const DEFAULT_BURST_THRESHOLD: u32 = 3;

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct StreamKey(String);

impl StreamKey {
    pub fn as_str(&self) -> &str {
        &self.0
    }

    pub fn into_string(self) -> String {
        self.0
    }

    pub fn derive_from_headers(headers: &ParsedHeaders) -> Option<StreamKey> {
        Self::derive(
            headers.list_id.as_deref(),
            headers.mailing_list.as_deref(),
            headers.effective_sender(),
            headers.subject.as_deref(),
            headers.signals,
        )
    }

    /// Derives a deterministic, vendor-agnostic stream key in strict priority order:
    /// 1. Normalized `List-Id` or `Mailing-List` identifier (`list:<normalized_id>`).
    /// 2. Automated/programmatic effective sender (`sender:<normalized_sender>`), optionally
    ///    refined with a stable generic structural subject token (`sender:<normalized_sender>#<token>`).
    pub fn derive(
        list_id: Option<&str>,
        mailing_list: Option<&str>,
        effective_sender: Option<&str>,
        subject: Option<&str>,
        signals: SendingSignals,
    ) -> Option<StreamKey> {
        if let Some(normalized) = list_id
            .and_then(normalize_list_id)
            .or_else(|| mailing_list.and_then(normalize_mailing_list))
        {
            return Some(StreamKey(format!("list:{normalized}")));
        }

        let sender = effective_sender.and_then(normalize_sender)?;
        if !is_automated_sender(Some(sender.as_str()), signals) {
            return None;
        }

        if let Some(token) = subject.and_then(extract_structural_subject_token) {
            Some(StreamKey(format!("sender:{sender}#{token}")))
        } else {
            Some(StreamKey(format!("sender:{sender}")))
        }
    }
}

/// Normalizes an RFC 2919 `List-Id` header value (e.g. `"Name" <list.example.org>` -> `list.example.org`).
pub fn normalize_list_id(raw: &str) -> Option<String> {
    let candidate = extract_angle_bracketed(raw).unwrap_or(raw);
    let cleaned = normalize_identifier(candidate);
    (!cleaned.is_empty()).then_some(cleaned)
}

/// Normalizes a `Mailing-List` header value (e.g. `list dev@example.org; contact ...` -> `dev@example.org`).
pub fn normalize_mailing_list(raw: &str) -> Option<String> {
    let first_clause = raw.split(';').next().unwrap_or(raw).trim();
    let candidate = if let Some(bracketed) = extract_angle_bracketed(first_clause) {
        bracketed
    } else {
        let lower = first_clause.to_ascii_lowercase();
        if let Some(rest) = lower.strip_prefix("list ") {
            let offset = first_clause.len() - rest.len();
            first_clause[offset..].trim()
        } else if let Some(rest) = lower.strip_prefix("contact ") {
            let offset = first_clause.len() - rest.len();
            first_clause[offset..].trim()
        } else {
            first_clause
        }
    };
    let cleaned = normalize_identifier(candidate);
    (!cleaned.is_empty()).then_some(cleaned)
}

fn extract_angle_bracketed(raw: &str) -> Option<&str> {
    let start = raw.find('<')?;
    let rest = &raw[start + 1..];
    let end = rest.find('>')?;
    let inside = rest[..end].trim();
    (!inside.is_empty()).then_some(inside)
}

fn normalize_identifier(raw: &str) -> String {
    let trimmed = raw
        .trim()
        .trim_matches(|ch| matches!(ch, '<' | '>' | '"' | '\''));
    let mut out = String::with_capacity(trimmed.len());
    let mut prev_space = false;
    for ch in trimmed.chars() {
        if ch.is_whitespace() {
            if !out.is_empty() && !prev_space {
                out.push(' ');
                prev_space = true;
            }
        } else if !ch.is_control() {
            for lower in ch.to_lowercase() {
                out.push(lower);
            }
            prev_space = false;
        }
    }
    out.trim().to_owned()
}

fn normalize_sender(raw: &str) -> Option<String> {
    let trimmed = raw
        .trim()
        .trim_matches(|ch| matches!(ch, '<' | '>'))
        .to_ascii_lowercase();
    if trimmed.is_empty() {
        return None;
    }
    let Some((local, domain)) = trimmed.rsplit_once('@') else {
        return (!trimmed.is_empty()).then_some(trimmed);
    };
    let domain = domain.trim();
    if domain.is_empty() {
        return None;
    }
    let base_local = local.split('+').next().unwrap_or(local).trim();
    if base_local.is_empty() {
        Some(domain.to_owned())
    } else {
        Some(format!("{base_local}@{domain}"))
    }
}

fn strip_reply_prefixes(mut subject: &str) -> &str {
    const PREFIXES: &[&str] = &[
        "re:", "re :", "fwd:", "fwd :", "fw:", "fw :", "tr:", "tr :", "aw:", "aw :", "wg:", "wg :",
        "rv:", "rv :", "r:", "r :",
    ];
    loop {
        let trimmed = subject.trim_start();
        let lower = trimmed.to_ascii_lowercase();
        let matched = PREFIXES.iter().find(|prefix| lower.starts_with(**prefix));
        if let Some(prefix) = matched {
            subject = &trimmed[prefix.len()..];
        } else {
            return trimmed;
        }
    }
}

/// Extracts a generic structural subject token (bracketed prefix, delimiter stem, or static
/// template stem with dynamic numbers/hashes/UUIDs stripped). Returns `None` when no stable
/// structural token exists so callers fall back to a sender-only stream key.
pub fn extract_structural_subject_token(subject: &str) -> Option<String> {
    let stripped = strip_reply_prefixes(subject).trim();
    if stripped.is_empty() {
        return None;
    }

    // 1. Leading bracketed prefix, e.g. "[ci-runner] Build #42 failed"
    if let Some(rest) = stripped.strip_prefix('[')
        && let Some((inside, _after)) = rest.split_once(']')
        && let Some(token) = normalize_token_phrase(inside, 1, 5)
    {
        return Some(token);
    }

    // 2. Structural delimiter stem, e.g. "Alert: CPU 98%" or "Deployment - prod-123"
    for delimiter in [": ", " - ", " — ", " – ", " | "] {
        if let Some((stem, detail)) = stripped.split_once(delimiter)
            && !detail.trim().is_empty()
            && let Some(token) = normalize_token_phrase(stem, 1, 4)
        {
            return Some(token);
        }
    }

    // 3. Recurring template stem when dynamic IDs/numbers/hashes are present alongside static words,
    //    e.g. "Build 48291 failed" -> "build-failed", "Deploy a1b2c3d4 succeeded" -> "deploy-succeeded"
    let (static_words, saw_dynamic) = extract_static_words(stripped);
    if saw_dynamic && (2..=5).contains(&static_words.len()) {
        let joined = static_words.join("-");
        if joined.len() >= 4 {
            return Some(joined);
        }
    }

    None
}

fn normalize_token_phrase(phrase: &str, min_words: usize, max_words: usize) -> Option<String> {
    let (words, _) = extract_static_words(phrase);
    if words.len() < min_words {
        return None;
    }
    let joined = words
        .into_iter()
        .take(max_words)
        .collect::<Vec<_>>()
        .join("-");
    (joined.len() >= 2).then_some(joined)
}

fn extract_static_words(text: &str) -> (Vec<String>, bool) {
    let mut words = Vec::new();
    let mut saw_dynamic = false;
    for raw_part in text.split(|ch: char| {
        ch.is_whitespace()
            || matches!(
                ch,
                '(' | ')' | '[' | ']' | '{' | '}' | ',' | ';' | '"' | '\''
            )
    }) {
        let part = raw_part.trim_matches(|ch: char| !ch.is_alphanumeric() && ch != '#');
        if part.is_empty() {
            continue;
        }
        if is_dynamic_token(part) {
            saw_dynamic = true;
            continue;
        }
        for sub in part.split(|ch: char| !ch.is_alphanumeric()) {
            if sub.is_empty() {
                continue;
            }
            if is_dynamic_token(sub) {
                saw_dynamic = true;
                continue;
            }
            if sub.chars().any(char::is_alphabetic) {
                let lowered: String = sub.chars().flat_map(char::to_lowercase).collect();
                words.push(lowered);
            }
        }
    }
    (words, saw_dynamic)
}

fn is_dynamic_token(token: &str) -> bool {
    let trimmed = token.trim_start_matches('#');
    if trimmed.is_empty() {
        return false;
    }
    // Pure numeric or version-like (e.g. "1234", "#602", "v1.2.3", "2026-04-12")
    let stripped_v = trimmed
        .strip_prefix('v')
        .or_else(|| trimmed.strip_prefix('V'))
        .unwrap_or(trimmed);
    if !stripped_v.is_empty()
        && stripped_v
            .chars()
            .all(|ch| ch.is_ascii_digit() || matches!(ch, '.' | '-' | '_' | ':'))
        && stripped_v.chars().any(|ch| ch.is_ascii_digit())
    {
        return true;
    }
    // UUID (e.g. 550e8400-e29b-41d4-a716-446655440000)
    if is_uuid(trimmed) {
        return true;
    }
    // Hex hash (0x... or >= 7 hex chars containing at least one digit)
    let hex_body = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
        .unwrap_or(trimmed);
    if hex_body.len() >= 7
        && hex_body.chars().all(|ch| ch.is_ascii_hexdigit())
        && hex_body.chars().any(|ch| ch.is_ascii_digit())
    {
        return true;
    }
    // Mixed alphanumeric ID with >= 3 digits (e.g. "job1234", "pr4567")
    let digit_count = trimmed.chars().filter(char::is_ascii_digit).count();
    digit_count >= 3 && digit_count < trimmed.chars().count()
}

fn is_uuid(value: &str) -> bool {
    let parts: Vec<&str> = value.split('-').collect();
    parts.len() == 5
        && parts[0].len() == 8
        && parts[1].len() == 4
        && parts[2].len() == 4
        && parts[3].len() == 4
        && parts[4].len() == 12
        && parts
            .iter()
            .all(|part| part.chars().all(|ch| ch.is_ascii_hexdigit()))
}

/// Derives a calm, vendor-agnostic display label for a canonical `StreamKey` without
/// defining any alternative stream key format.
pub fn stream_display_label(
    stream_key: &str,
    list_id: Option<&str>,
    sender_name: Option<&str>,
    sender_email: Option<&str>,
) -> String {
    if let Some(list_key) = stream_key.strip_prefix("list:") {
        if let Some(raw) = list_id
            && let Some(start) = raw.find('<')
        {
            let before = raw[..start].trim().trim_matches('"').trim();
            if !before.is_empty() {
                return before.to_owned();
            }
        }
        let head = list_key
            .split(['@', '.'])
            .find(|segment| !segment.is_empty() && *segment != "lists" && *segment != "mail")
            .unwrap_or(list_key);
        return humanize_label_token(head);
    }

    let token = stream_key
        .strip_prefix("sender:")
        .and_then(|rest| rest.split_once('#').map(|(_, tok)| tok))
        .filter(|tok| !tok.is_empty());

    let clean_sender_name = sender_name
        .map(str::trim)
        .filter(|name| !name.is_empty() && !name.contains('@'));

    match (clean_sender_name, token) {
        (Some(name), Some(tok)) => {
            if name
                .to_ascii_lowercase()
                .contains(&tok.to_ascii_lowercase())
            {
                name.to_owned()
            } else {
                format!("{name} · {}", humanize_label_token(tok))
            }
        }
        (Some(name), None) => name.to_owned(),
        (None, Some(tok)) => humanize_label_token(tok),
        (None, None) => {
            let sender_part = stream_key
                .strip_prefix("sender:")
                .unwrap_or(sender_email.unwrap_or(stream_key));
            let domain = sender_part.rsplit_once('@').map_or(sender_part, |(_, d)| d);
            let labels: Vec<&str> = domain.split('.').filter(|s| !s.is_empty()).collect();
            let root = if labels.len() >= 2 {
                labels[labels.len() - 2]
            } else {
                domain
            };
            humanize_label_token(root)
        }
    }
}

fn humanize_label_token(token: &str) -> String {
    let words: Vec<String> = token
        .split(|c: char| !c.is_alphanumeric())
        .filter(|part| !part.is_empty())
        .map(|part| {
            let mut chars = part.chars();
            match chars.next() {
                Some(first) => first.to_uppercase().collect::<String>() + chars.as_str(),
                None => String::new(),
            }
        })
        .collect();
    if words.is_empty() {
        token.to_owned()
    } else {
        words.join(" ")
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_model/stream.rs"]
mod tests;
