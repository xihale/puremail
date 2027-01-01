use mail_model::{AuthStatus, AuthVerdict, SenderAuth};
use mail_parser::Message;

pub(crate) fn parse_sender_auth(message: &Message) -> Option<SenderAuth> {
    let mut spf = AuthStatus::None;
    let mut dkim = AuthStatus::None;
    let mut dmarc = AuthStatus::None;
    let mut mailed_by: Option<String> = None;
    let mut signed_by: Option<String> = None;
    let mut tls = false;

    let mut topmost_auth_results: Option<String> = None;
    let mut topmost_arc_auth_results: Option<String> = None;
    let mut topmost_received_spf: Option<String> = None;
    let mut topmost_received: Option<String> = None;
    let mut dkim_signature_headers = Vec::new();
    let mut return_path_headers = Vec::new();

    for header in message.headers().iter() {
        let header_name = header.name();
        let name = header_name.as_str();
        let raw = String::from_utf8_lossy(header.raw_value());
        if name.eq_ignore_ascii_case("Authentication-Results") {
            if topmost_auth_results.is_none() {
                topmost_auth_results = Some(raw.into_owned());
            }
        } else if name.eq_ignore_ascii_case("ARC-Authentication-Results") {
            if topmost_arc_auth_results.is_none() {
                topmost_arc_auth_results = Some(raw.into_owned());
            }
        } else if name.eq_ignore_ascii_case("Received-SPF") {
            if topmost_received_spf.is_none() {
                topmost_received_spf = Some(raw.into_owned());
            }
        } else if name.eq_ignore_ascii_case("DKIM-Signature") {
            dkim_signature_headers.push(raw.into_owned());
        } else if name.eq_ignore_ascii_case("Return-Path") {
            return_path_headers.push(raw.into_owned());
        } else if name.eq_ignore_ascii_case("Received") && topmost_received.is_none() {
            topmost_received = Some(raw.into_owned());
        }
    }

    if let Some(received) = topmost_received.as_deref()
        && received_indicates_tls(received)
    {
        tls = true;
    }

    let mut arc_passed = false;
    if let Some(value) = topmost_auth_results.as_deref() {
        arc_passed = parse_authentication_results(
            value,
            &mut spf,
            &mut dkim,
            &mut dmarc,
            &mut mailed_by,
            &mut signed_by,
            Some(&mut tls),
        ) == AuthStatus::Pass;
    } else if let Some(value) = topmost_received_spf.as_deref() {
        parse_received_spf(value, &mut spf, &mut mailed_by);
    }

    if arc_passed {
        if spf == AuthStatus::None
            && let Some(value) = topmost_received_spf.as_deref()
        {
            parse_received_spf(value, &mut spf, &mut mailed_by);
        }
        if let Some(value) = topmost_arc_auth_results.as_deref() {
            parse_authentication_results(
                value,
                &mut spf,
                &mut dkim,
                &mut dmarc,
                &mut mailed_by,
                &mut signed_by,
                None,
            );
        }
    }

    if signed_by.is_none() && dkim != AuthStatus::Fail {
        for value in &dkim_signature_headers {
            if let Some(domain) = parse_dkim_signature_domain(value) {
                signed_by = Some(domain);
                break;
            }
        }
    }

    if mailed_by.is_none() {
        for value in &return_path_headers {
            if let Some(domain) = extract_domain_from_address(value) {
                mailed_by = Some(domain);
                break;
            }
        }
    }

    if spf == AuthStatus::None
        && dkim == AuthStatus::None
        && dmarc == AuthStatus::None
        && mailed_by.is_none()
        && signed_by.is_none()
        && !tls
    {
        return None;
    }

    let verdict = compute_verdict(spf, dkim, dmarc);
    Some(SenderAuth {
        spf,
        dkim,
        dmarc,
        mailed_by,
        signed_by,
        tls,
        verdict,
    })
}

fn compute_verdict(spf: AuthStatus, dkim: AuthStatus, dmarc: AuthStatus) -> AuthVerdict {
    if dmarc == AuthStatus::Fail || (spf == AuthStatus::Fail && dkim == AuthStatus::Fail) {
        AuthVerdict::Failed
    } else if dmarc == AuthStatus::Pass
        || (spf == AuthStatus::Pass && dkim != AuthStatus::Fail)
        || (dkim == AuthStatus::Pass && spf != AuthStatus::Fail)
    {
        AuthVerdict::Verified
    } else {
        AuthVerdict::Unverified
    }
}

fn parse_authentication_results(
    raw: &str,
    spf: &mut AuthStatus,
    dkim: &mut AuthStatus,
    dmarc: &mut AuthStatus,
    mailed_by: &mut Option<String>,
    signed_by: &mut Option<String>,
    mut tls: Option<&mut bool>,
) -> AuthStatus {
    let cleaned = strip_comments(raw);
    let mut header_spf = AuthStatus::None;
    let mut header_dkim = AuthStatus::None;
    let mut header_dmarc = AuthStatus::None;
    let mut header_arc = AuthStatus::None;
    let mut header_mailed_by: Option<String> = None;
    let mut header_signed_by: Option<String> = None;

    for clause in cleaned.split(';') {
        let trimmed = clause.trim();
        if trimmed.is_empty() {
            continue;
        }
        let mut tokens = trimmed.split_whitespace();
        let Some(first) = tokens.next() else {
            continue;
        };
        let Some((method_raw, result_raw)) = first.split_once('=') else {
            continue;
        };
        let method = method_raw.trim().to_ascii_lowercase();
        let result_token = result_raw
            .trim()
            .trim_matches(|c: char| matches!(c, '"' | '\'' | ',' | ';'));

        match method.as_str() {
            "spf" => {
                let status = parse_auth_status(result_token);
                if status != AuthStatus::None && header_spf == AuthStatus::None {
                    header_spf = status;
                }
                if header_mailed_by.is_none() {
                    let mut helo_fallback = None;
                    for prop in tokens {
                        if let Some((key, val)) = prop.split_once('=') {
                            let key_lower = key.trim().to_ascii_lowercase();
                            if key_lower == "smtp.mailfrom" {
                                if let Some(domain) = extract_domain_from_address(val) {
                                    header_mailed_by = Some(domain);
                                    break;
                                }
                            } else if key_lower == "smtp.helo" && helo_fallback.is_none() {
                                helo_fallback = normalize_domain(val);
                            }
                        }
                    }
                    if header_mailed_by.is_none() {
                        header_mailed_by = helo_fallback;
                    }
                }
            }
            "dkim" => {
                let status = parse_auth_status(result_token);
                // Prefer Pass if multiple DKIM signatures are evaluated in one header.
                if status == AuthStatus::Pass
                    || (header_dkim == AuthStatus::None && status != AuthStatus::None)
                {
                    header_dkim = status;
                }
                if status == AuthStatus::Pass {
                    let mut i_fallback = None;
                    let mut d_domain = None;
                    for prop in tokens {
                        if let Some((key, val)) = prop.split_once('=') {
                            let key_lower = key.trim().to_ascii_lowercase();
                            if key_lower == "header.d" {
                                d_domain = normalize_domain(val);
                                break;
                            } else if key_lower == "header.i" && i_fallback.is_none() {
                                i_fallback = extract_domain_from_address(val)
                                    .or_else(|| normalize_domain(val.trim_start_matches('@')));
                            }
                        }
                    }
                    if header_signed_by.is_none() {
                        header_signed_by = d_domain.or(i_fallback);
                    }
                }
            }
            "dmarc" => {
                let status = parse_auth_status(result_token);
                if status != AuthStatus::None && header_dmarc == AuthStatus::None {
                    header_dmarc = status;
                }
            }
            "arc" => {
                let status = parse_auth_status(result_token);
                if status == AuthStatus::Fail {
                    header_arc = AuthStatus::Fail;
                } else if status != AuthStatus::None && header_arc == AuthStatus::None {
                    header_arc = status;
                }
            }
            "tls" | "smtp.tls" => {
                if (result_token.eq_ignore_ascii_case("pass")
                    || result_token.eq_ignore_ascii_case("yes")
                    || result_token.eq_ignore_ascii_case("true"))
                    && let Some(tls_flag) = tls.as_deref_mut()
                {
                    *tls_flag = true;
                }
            }
            _ => {
                if method.contains("tls")
                    && result_token.eq_ignore_ascii_case("pass")
                    && let Some(tls_flag) = tls.as_deref_mut()
                {
                    *tls_flag = true;
                }
            }
        }
    }

    if *spf == AuthStatus::None && header_spf != AuthStatus::None {
        *spf = header_spf;
    }
    if *dkim == AuthStatus::None && header_dkim != AuthStatus::None {
        *dkim = header_dkim;
    }
    if *dmarc == AuthStatus::None && header_dmarc != AuthStatus::None {
        *dmarc = header_dmarc;
    }
    if mailed_by.is_none() {
        *mailed_by = header_mailed_by;
    }
    if signed_by.is_none() && *dkim != AuthStatus::Fail {
        *signed_by = header_signed_by;
    }
    header_arc
}

fn parse_received_spf(raw: &str, spf: &mut AuthStatus, mailed_by: &mut Option<String>) {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return;
    }
    if *spf == AuthStatus::None
        && let Some(first_word) = trimmed
            .split(|c: char| c.is_whitespace() || c == '(' || c == ';')
            .find(|token| !token.is_empty())
    {
        let status = parse_auth_status(first_word);
        if status != AuthStatus::None {
            *spf = status;
        }
    }
    if mailed_by.is_none() {
        for part in trimmed.split(';') {
            let kv = part.trim();
            if let Some((key, val)) = kv.split_once('=')
                && key.trim().eq_ignore_ascii_case("envelope-from")
                && let Some(domain) = extract_domain_from_address(val)
            {
                *mailed_by = Some(domain);
                return;
            }
        }
        let lower = trimmed.to_ascii_lowercase();
        if let Some(pos) = lower.find("domain of ") {
            let rest = &trimmed[pos + "domain of ".len()..];
            if let Some(token) = rest.split_whitespace().next()
                && let Some(domain) = extract_domain_from_address(token)
            {
                *mailed_by = Some(domain);
            }
        }
    }
}

fn parse_dkim_signature_domain(raw: &str) -> Option<String> {
    for tag in raw.split(';') {
        let Some((key, val)) = tag.split_once('=') else {
            continue;
        };
        if key.trim().eq_ignore_ascii_case("d") {
            return normalize_domain(val);
        }
    }
    None
}

fn parse_auth_status(token: &str) -> AuthStatus {
    match token.trim().to_ascii_lowercase().as_str() {
        "pass" => AuthStatus::Pass,
        "fail" | "hardfail" => AuthStatus::Fail,
        "softfail" => AuthStatus::SoftFail,
        "neutral" => AuthStatus::Neutral,
        "temperror" => AuthStatus::TempError,
        "permerror" => AuthStatus::PermError,
        _ => AuthStatus::None,
    }
}

fn received_indicates_tls(raw: &str) -> bool {
    let lower = raw.to_ascii_lowercase();
    lower.contains("with esmtps")
        || lower.contains("with smtps")
        || lower.contains("with utf8smtps")
        || lower.contains("version=tls")
        || lower.contains("(tls")
}

fn strip_comments(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut depth = 0usize;
    let mut in_quotes = false;
    let mut escaped = false;
    for ch in input.chars() {
        if escaped {
            if depth == 0 {
                out.push(ch);
            }
            escaped = false;
            continue;
        }
        if ch == '\\' {
            escaped = true;
            if depth == 0 {
                out.push(ch);
            }
            continue;
        }
        if depth == 0 && ch == '"' {
            in_quotes = !in_quotes;
            out.push(ch);
            continue;
        }
        if !in_quotes {
            if ch == '(' {
                depth += 1;
                out.push(' ');
                continue;
            }
            if ch == ')' && depth > 0 {
                depth -= 1;
                out.push(' ');
                continue;
            }
        }
        if depth == 0 {
            out.push(ch);
        }
    }
    out
}

fn extract_domain_from_address(raw: &str) -> Option<String> {
    let trimmed = raw
        .trim()
        .trim_matches(|c: char| matches!(c, '<' | '>' | '"' | '\'' | ',' | ';' | '(' | ')'));
    if trimmed.is_empty() {
        return None;
    }
    if let Some((_, domain)) = trimmed.rsplit_once('@') {
        normalize_domain(domain)
    } else {
        normalize_domain(trimmed)
    }
}

fn normalize_domain(raw: &str) -> Option<String> {
    let cleaned = raw
        .trim()
        .trim_matches(|c: char| matches!(c, '<' | '>' | '"' | '\'' | ',' | ';' | '.' | '@'))
        .to_ascii_lowercase();
    if cleaned.is_empty()
        || !cleaned.contains('.')
        || cleaned.chars().any(|c| c.is_whitespace() || c.is_control())
    {
        return None;
    }
    Some(cleaned)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::charsets;

    fn parse(raw: &str) -> Option<SenderAuth> {
        let message = charsets::parse(raw.as_bytes()).expect("message parses");
        parse_sender_auth(&message)
    }

    #[test]
    fn parses_passing_authentication_results_and_tls() {
        let raw = concat!(
            "Authentication-Results: mx.google.com;\r\n",
            "       dkim=pass header.i=@acme.com header.s=2026 header.b=abc123;\r\n",
            "       spf=pass (google.com: domain of bounce@mailer.acme.com designates 1.2.3.4 as permitted sender) smtp.mailfrom=bounce@mailer.acme.com;\r\n",
            "       dmarc=pass (p=REJECT sp=REJECT dis=NONE) header.from=acme.com\r\n",
            "Received: from mail.acme.com (mail.acme.com [1.2.3.4]) by mx.google.com with ESMTPS id xyz (version=TLS1_3);\r\n",
            "From: Billing <billing@acme.com>\r\n",
            "Subject: Invoice\r\n\r\n",
            "Hello\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::Pass);
        assert_eq!(auth.dkim, AuthStatus::Pass);
        assert_eq!(auth.dmarc, AuthStatus::Pass);
        assert_eq!(auth.mailed_by.as_deref(), Some("mailer.acme.com"));
        assert_eq!(auth.signed_by.as_deref(), Some("acme.com"));
        assert!(auth.tls);
        assert_eq!(auth.verdict, AuthVerdict::Verified);
    }

    #[test]
    fn parses_failing_dmarc_and_spf_as_failed_verdict() {
        let raw = concat!(
            "Authentication-Results: mx.puremail.app;\r\n",
            "       spf=fail smtp.mailfrom=spoof@external-mail.net;\r\n",
            "       dkim=none;\r\n",
            "       dmarc=fail (p=NONE) header.from=acme-corp.com\r\n",
            "From: Billing Support <billing@acme-corp.com>\r\n",
            "Subject: Urgent\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::Fail);
        assert_eq!(auth.dkim, AuthStatus::None);
        assert_eq!(auth.dmarc, AuthStatus::Fail);
        assert_eq!(auth.mailed_by.as_deref(), Some("external-mail.net"));
        assert_eq!(auth.signed_by, None);
        assert_eq!(auth.verdict, AuthVerdict::Failed);
    }

    #[test]
    fn parses_spf_and_dkim_both_fail_without_dmarc_as_failed() {
        let raw = concat!(
            "Authentication-Results: mx.example.net; spf=fail smtp.helo=bad.example; dkim=fail header.d=forged.com\r\n",
            "DKIM-Signature: v=1; a=rsa-sha256; d=forged.com; s=sel; b=abc\r\n",
            "From: sender@legit.com\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::Fail);
        assert_eq!(auth.dkim, AuthStatus::Fail);
        assert_eq!(auth.dmarc, AuthStatus::None);
        assert_eq!(auth.mailed_by.as_deref(), Some("bad.example"));
        assert_eq!(auth.signed_by, None);
        assert_eq!(auth.verdict, AuthVerdict::Failed);
    }

    #[test]
    fn falls_back_to_arc_received_spf_dkim_signature_and_return_path() {
        let raw = concat!(
            "ARC-Authentication-Results: i=1; mx.example.org; dkim=pass header.d=lists.example.org\r\n",
            "Received-SPF: pass (mx.example.org: domain of bounce@lists.example.org designates 2.3.4.5)\r\n",
            "Return-Path: <bounce@lists.example.org>\r\n",
            "From: news@example.org\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::Pass);
        assert_eq!(auth.dkim, AuthStatus::None);
        assert_eq!(auth.mailed_by.as_deref(), Some("lists.example.org"));
        assert_eq!(auth.signed_by, None);
        assert_eq!(auth.verdict, AuthVerdict::Verified);
    }

    #[test]
    fn ignores_forged_arc_and_lower_received_tls_headers() {
        let case1 = concat!(
            "Received: from attacker.example ([198.51.100.1]) by mx.receiver.example with SMTP id abc\r\n",
            "Authentication-Results: mx.receiver.example; spf=fail smtp.mailfrom=spoof@attacker.example; dkim=fail\r\n",
            "ARC-Authentication-Results: i=1; forged.example; dmarc=pass header.from=trusted.example\r\n",
            "Received: from mail.trusted.example by forged.example with ESMTPS (TLS1.3)\r\n",
            "From: security@trusted.example\r\n\r\nInert test body.\r\n"
        );
        let auth1 = crate::parse_summary(case1.as_bytes(), b"")
            .sender_auth
            .expect("auth parsed");
        assert_eq!(auth1.spf, AuthStatus::Fail);
        assert_eq!(auth1.dkim, AuthStatus::Fail);
        assert_eq!(auth1.dmarc, AuthStatus::None);
        assert!(!auth1.tls);
        assert_eq!(auth1.verdict, AuthVerdict::Failed);

        let case2 = concat!(
            "Received: from attacker.example ([198.51.100.1]) by mx.receiver.example with SMTP id def\r\n",
            "Authentication-Results: mx.receiver.example; spf=fail smtp.mailfrom=spoof@attacker.example\r\n",
            "ARC-Authentication-Results: i=1; forged.example; dmarc=pass; dkim=pass header.d=trusted.example\r\n",
            "From: security@trusted.example\r\n\r\nInert test body.\r\n"
        );
        let auth2 = crate::parse_summary(case2.as_bytes(), b"")
            .sender_auth
            .expect("auth parsed");
        assert_eq!(auth2.spf, AuthStatus::Fail);
        assert_eq!(auth2.dkim, AuthStatus::None);
        assert_eq!(auth2.dmarc, AuthStatus::None);
        assert_eq!(auth2.signed_by, None);
        assert!(!auth2.tls);
        assert_eq!(auth2.verdict, AuthVerdict::Unverified);
    }

    #[test]
    fn ignores_secondary_authentication_results_headers() {
        let raw = concat!(
            "Authentication-Results: mx.receiver.example; spf=fail smtp.mailfrom=spoof@attacker.example\r\n",
            "Authentication-Results: forged.example; dkim=pass header.d=trusted.example; dmarc=pass; tls=pass\r\n",
            "From: security@trusted.example\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::Fail);
        assert_eq!(auth.dkim, AuthStatus::None);
        assert_eq!(auth.dmarc, AuthStatus::None);
        assert_eq!(auth.signed_by, None);
        assert!(!auth.tls);
        assert_eq!(auth.verdict, AuthVerdict::Unverified);
    }

    #[test]
    fn received_spf_fail_is_not_shadowed_by_arc_or_lower_received_spf() {
        let raw = concat!(
            "Received-SPF: fail (mx.receiver.example: domain of spoof@attacker.example does not designate 198.51.100.1)\r\n",
            "Received-SPF: pass (forged.example: domain of security@trusted.example designates 203.0.113.1)\r\n",
            "ARC-Authentication-Results: i=1; forged.example; spf=pass; dkim=pass header.d=trusted.example; dmarc=pass\r\n",
            "From: security@trusted.example\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::Fail);
        assert_eq!(auth.dkim, AuthStatus::None);
        assert_eq!(auth.dmarc, AuthStatus::None);
        assert_eq!(auth.mailed_by.as_deref(), Some("attacker.example"));
        assert_eq!(auth.signed_by, None);
        assert_eq!(auth.verdict, AuthVerdict::Unverified);
    }

    #[test]
    fn trusts_arc_only_when_topmost_authentication_results_has_arc_pass() {
        let raw = concat!(
            "Received: from list.example.org by mx.receiver.example with SMTP id 123\r\n",
            "Authentication-Results: mx.receiver.example; spf=fail smtp.mailfrom=bounce@list.example.org; arc=pass (i=1)\r\n",
            "ARC-Authentication-Results: i=1; list.example.org; spf=pass; dkim=pass header.d=sender.example; dmarc=pass; tls=pass\r\n",
            "From: user@sender.example\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        // Explicit fail from topmost Authentication-Results is never overridden by ARC.
        assert_eq!(auth.spf, AuthStatus::Fail);
        // Missing DKIM/DMARC fields may backfill when topmost Authentication-Results has arc=pass.
        assert_eq!(auth.dkim, AuthStatus::Pass);
        assert_eq!(auth.dmarc, AuthStatus::Pass);
        assert_eq!(auth.signed_by.as_deref(), Some("sender.example"));
        // ARC never elevates transport TLS for the receiving hop.
        assert!(!auth.tls);
        assert_eq!(auth.verdict, AuthVerdict::Verified);
    }

    #[test]
    fn arc_pass_does_not_outrank_received_spf_fail_or_override_both_failed() {
        let raw = concat!(
            "Authentication-Results: mx.receiver.example; dkim=fail; arc=pass (i=1)\r\n",
            "Received-SPF: fail (mx.receiver.example: domain of spoof@attacker.example does not designate 198.51.100.1)\r\n",
            "ARC-Authentication-Results: i=1; relay.example; spf=pass; dkim=pass header.d=trusted.example; dmarc=pass\r\n",
            "From: security@trusted.example\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::Fail);
        assert_eq!(auth.dkim, AuthStatus::Fail);
        assert_eq!(auth.dmarc, AuthStatus::Pass);
        assert_eq!(auth.signed_by, None);
        assert_eq!(auth.verdict, AuthVerdict::Failed);
    }

    #[test]
    fn compute_verdict_never_verifies_when_spf_and_dkim_both_fail() {
        assert_eq!(
            compute_verdict(AuthStatus::Fail, AuthStatus::Fail, AuthStatus::Pass),
            AuthVerdict::Failed
        );
    }

    #[test]
    fn extracts_dkim_signature_and_return_path_when_no_auth_results() {
        let raw = concat!(
            "DKIM-Signature: v=1; a=rsa-sha256; d=sender.example; s=default; b=xyz\r\n",
            "Return-Path: <user@mail.sender.example>\r\n",
            "From: user@sender.example\r\n\r\n",
            "Body\r\n"
        );
        let auth = parse(raw).expect("auth parsed");
        assert_eq!(auth.spf, AuthStatus::None);
        assert_eq!(auth.dkim, AuthStatus::None);
        assert_eq!(auth.dmarc, AuthStatus::None);
        assert_eq!(auth.mailed_by.as_deref(), Some("mail.sender.example"));
        assert_eq!(auth.signed_by.as_deref(), Some("sender.example"));
        assert_eq!(auth.verdict, AuthVerdict::Unverified);
    }

    #[test]
    fn returns_none_when_no_auth_headers_present() {
        let raw = concat!(
            "From: local@internal.lan\r\n",
            "To: user@internal.lan\r\n",
            "Subject: Internal notice\r\n\r\n",
            "Body\r\n"
        );
        assert_eq!(parse(raw), None);
    }
}
