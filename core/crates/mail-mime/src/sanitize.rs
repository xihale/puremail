use std::borrow::Cow;
use std::sync::LazyLock;

static SANITIZER: LazyLock<ammonia::Builder<'static>> = LazyLock::new(|| {
    let mut builder = ammonia::Builder::default();
    builder
        .add_tags([
            "style",
            "center",
            "font",
            "span",
            "div",
            "header",
            "footer",
            "section",
            "article",
            "main",
            "aside",
            "nav",
            "address",
            "time",
            "figure",
            "figcaption",
            "mark",
        ])
        .rm_clean_content_tags(["style"])
        .add_clean_content_tags(["title"])
        .add_generic_attributes([
            "style",
            "class",
            "id",
            "align",
            "valign",
            "width",
            "height",
            "bgcolor",
            "color",
            "border",
            "cellpadding",
            "cellspacing",
            "dir",
            "face",
            "size",
            "background",
        ])
        .add_url_schemes(["cid", "data"])
        .url_relative(ammonia::UrlRelative::Deny)
        .link_rel(Some("noopener noreferrer"))
        .attribute_filter(|_element, attribute, value| match attribute {
            "style" => {
                let sanitized = sanitize_css(value);
                if sanitized.trim().is_empty() {
                    None
                } else {
                    Some(Cow::Owned(sanitized))
                }
            }
            "background" => {
                if is_dangerous_background(value) {
                    None
                } else {
                    Some(Cow::Borrowed(value))
                }
            }
            _ => Some(Cow::Borrowed(value)),
        });
    builder
});

pub(crate) fn sanitize_html(raw_html: &str) -> String {
    let cleaned = SANITIZER.clean(raw_html).to_string();
    post_process_html(&cleaned)
}

fn is_dangerous_background(value: &str) -> bool {
    let lower: String = value
        .chars()
        .filter(|c| !c.is_control())
        .map(|c| c.to_ascii_lowercase())
        .collect();
    let trimmed = lower.trim();
    trimmed.starts_with("//")
        || trimmed.contains("http://")
        || trimmed.contains("https://")
        || trimmed.contains("javascript:")
        || trimmed.contains("vbscript:")
}

/// Strips CSS comments (`/* ... */`) while respecting quoted strings.
fn strip_css_comments(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = String::with_capacity(input.len());
    let mut i = 0;
    let mut quote: Option<u8> = None;

    while i < bytes.len() {
        let b = bytes[i];
        if let Some(q) = quote {
            if b == b'\\' && i + 1 < bytes.len() {
                let ch_start = i;
                i += 1;
                let next_len = input[i..].chars().next().map_or(1, char::len_utf8);
                out.push_str(&input[ch_start..i + next_len]);
                i += next_len;
                continue;
            }
            if b == q {
                quote = None;
            }
            let ch_len = input[i..].chars().next().map_or(1, char::len_utf8);
            out.push_str(&input[i..i + ch_len]);
            i += ch_len;
            continue;
        }

        if b == b'"' || b == b'\'' {
            quote = Some(b);
            out.push(b as char);
            i += 1;
            continue;
        }

        if b == b'/' && i + 1 < bytes.len() && bytes[i + 1] == b'*' {
            i += 2;
            while i + 1 < bytes.len() && !(bytes[i] == b'*' && bytes[i + 1] == b'/') {
                i += 1;
            }
            i = (i + 2).min(bytes.len());
            continue;
        }

        let ch_len = input[i..].chars().next().map_or(1, char::len_utf8);
        out.push_str(&input[i..i + ch_len]);
        i += ch_len;
    }

    out
}

fn is_css_ident_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'-' || b == b'_'
}

fn starts_with_ignore_ascii_case(haystack: &[u8], prefix: &[u8]) -> bool {
    haystack.len() >= prefix.len() && haystack[..prefix.len()].eq_ignore_ascii_case(prefix)
}

fn skip_ws(bytes: &[u8], mut i: usize) -> usize {
    while i < bytes.len() && bytes[i].is_ascii_whitespace() {
        i += 1;
    }
    i
}

/// Skips from the opening `(` at `open_paren` to the index immediately after its matching `)`.
fn skip_balanced_parens(bytes: &[u8], open_paren: usize) -> usize {
    let mut i = open_paren + 1;
    let mut depth = 1usize;
    let mut quote: Option<u8> = None;

    while i < bytes.len() && depth > 0 {
        let b = bytes[i];
        if let Some(q) = quote {
            if b == b'\\' && i + 1 < bytes.len() {
                i += 2;
                continue;
            }
            if b == q {
                quote = None;
            }
            i += 1;
            continue;
        }
        match b {
            b'"' | b'\'' => quote = Some(b),
            b'(' => depth += 1,
            b')' => depth -= 1,
            _ => {}
        }
        i += 1;
    }

    i
}

/// Skips a CSS rule or declaration up to and including `;`, or stops before `}`.
fn skip_css_statement(bytes: &[u8], mut i: usize) -> usize {
    let mut quote: Option<u8> = None;
    let mut paren_depth = 0usize;

    while i < bytes.len() {
        let b = bytes[i];
        if let Some(q) = quote {
            if b == b'\\' && i + 1 < bytes.len() {
                i += 2;
                continue;
            }
            if b == q {
                quote = None;
            }
            i += 1;
            continue;
        }
        match b {
            b'"' | b'\'' => quote = Some(b),
            b'(' => paren_depth += 1,
            b')' => paren_depth = paren_depth.saturating_sub(1),
            b';' if paren_depth == 0 => return i + 1,
            b'}' if paren_depth == 0 => return i,
            _ => {}
        }
        i += 1;
    }

    i
}

fn is_dangerous_css_url(inner: &str) -> bool {
    let trimmed = inner.trim();
    let unquoted = if (trimmed.starts_with('"') && trimmed.ends_with('"') && trimmed.len() >= 2)
        || (trimmed.starts_with('\'') && trimmed.ends_with('\'') && trimmed.len() >= 2)
    {
        &trimmed[1..trimmed.len() - 1]
    } else if let Some(rest) = trimmed.strip_prefix('"').or_else(|| trimmed.strip_prefix('\'')) {
        rest
    } else {
        trimmed
    };

    // Strip leading whitespace/control chars so obfuscated schemes like "  \n javascript:" are caught.
    let normalized: String = unquoted
        .chars()
        .skip_while(|c| c.is_ascii_whitespace() || c.is_control())
        .take(16)
        .filter(|c| !c.is_control())
        .map(|c| c.to_ascii_lowercase())
        .collect();

    normalized.starts_with("http:")
        || normalized.starts_with("https:")
        || normalized.starts_with("//")
        || normalized.starts_with("javascript:")
        || normalized.starts_with("vbscript:")
}

/// Sanitizes CSS from `<style>` blocks and inline `style="..."` attributes.
pub(crate) fn sanitize_css(input: &str) -> String {
    let no_comments = strip_css_comments(input);
    let bytes = no_comments.as_bytes();
    let mut out = String::with_capacity(no_comments.len());
    let mut i = 0;

    while i < bytes.len() {
        let prev_is_ident = i > 0 && is_css_ident_byte(bytes[i - 1]);

        // 1. Neutralize @import rules.
        if bytes[i] == b'@'
            && starts_with_ignore_ascii_case(&bytes[i..], b"@import")
            && !bytes
                .get(i + 7)
                .is_some_and(|b| is_css_ident_byte(*b))
        {
            i = skip_css_statement(bytes, i + 7);
            continue;
        }

        // 2. Rewrite `position: fixed` -> `position: static`.
        if !prev_is_ident
            && starts_with_ignore_ascii_case(&bytes[i..], b"position")
            && !bytes
                .get(i + 8)
                .is_some_and(|b| is_css_ident_byte(*b))
        {
            let after_prop = skip_ws(bytes, i + 8);
            if bytes.get(after_prop) == Some(&b':') {
                let after_colon = skip_ws(bytes, after_prop + 1);
                if starts_with_ignore_ascii_case(&bytes[after_colon..], b"fixed")
                    && !bytes
                        .get(after_colon + 5)
                        .is_some_and(|b| is_css_ident_byte(*b))
                {
                    out.push_str("position: static");
                    i = after_colon + 5;
                    continue;
                }
            }
        }

        // 3. Neutralize `expression(...)`.
        if !prev_is_ident
            && starts_with_ignore_ascii_case(&bytes[i..], b"expression")
            && !bytes
                .get(i + 10)
                .is_some_and(|b| is_css_ident_byte(*b))
        {
            let after_name = skip_ws(bytes, i + 10);
            if bytes.get(after_name) == Some(&b'(') {
                out.push_str("none");
                i = skip_balanced_parens(bytes, after_name);
                continue;
            }
        }

        // 4. Neutralize `-moz-binding` and `behavior:`.
        if !prev_is_ident
            && starts_with_ignore_ascii_case(&bytes[i..], b"-moz-binding")
            && !bytes
                .get(i + 12)
                .is_some_and(|b| is_css_ident_byte(*b))
        {
            i = skip_css_statement(bytes, i + 12);
            continue;
        }
        if !prev_is_ident
            && starts_with_ignore_ascii_case(&bytes[i..], b"behavior")
            && !bytes
                .get(i + 8)
                .is_some_and(|b| is_css_ident_byte(*b))
        {
            let after_prop = skip_ws(bytes, i + 8);
            if bytes.get(after_prop) == Some(&b':') {
                i = skip_css_statement(bytes, after_prop + 1);
                continue;
            }
        }

        // 5. Neutralize dangerous `url(...)` values (http:, https:, //, javascript:, vbscript:).
        if !prev_is_ident
            && starts_with_ignore_ascii_case(&bytes[i..], b"url")
            && !bytes
                .get(i + 3)
                .is_some_and(|b| is_css_ident_byte(*b))
        {
            let after_name = skip_ws(bytes, i + 3);
            if bytes.get(after_name) == Some(&b'(') {
                let end = skip_balanced_parens(bytes, after_name);
                let inner_end = if end > after_name + 1 && bytes[end - 1] == b')' {
                    end - 1
                } else {
                    end
                };
                let inner = &no_comments[after_name + 1..inner_end];
                if is_dangerous_css_url(inner) {
                    out.push_str("none");
                } else {
                    out.push_str(&no_comments[i..end]);
                }
                i = end;
                continue;
            }
        }

        // 6. Neutralize standalone `javascript:` / `vbscript:` schemes anywhere in CSS.
        if !prev_is_ident
            && (starts_with_ignore_ascii_case(&bytes[i..], b"javascript:")
                || starts_with_ignore_ascii_case(&bytes[i..], b"vbscript:"))
        {
            while i < bytes.len()
                && !matches!(bytes[i], b';' | b'}' | b')' | b'"' | b'\'')
            {
                i += 1;
            }
            continue;
        }

        let ch_len = no_comments[i..].chars().next().map_or(1, char::len_utf8);
        out.push_str(&no_comments[i..i + ch_len]);
        i += ch_len;
    }

    out
}

/// Post-processes `ammonia`-cleaned HTML to:
/// 1. Sanitize CSS inside `<style>...</style>` blocks.
/// 2. Strip obvious `1x1` / `0x0` or hidden (`display:none` / `visibility:hidden`) remote tracking pixel `<img>` elements.
fn post_process_html(html: &str) -> String {
    let bytes = html.as_bytes();
    let mut out = String::with_capacity(html.len());
    let mut i = 0;

    while i < bytes.len() {
        if bytes[i] == b'<' {
            // Check for `<style` opening tag.
            if starts_with_ignore_ascii_case(&bytes[i..], b"<style")
                && bytes
                    .get(i + 6)
                    .is_some_and(|b| b.is_ascii_whitespace() || *b == b'>')
                && let Some(open_end) = find_tag_end(bytes, i)
                && let Some((close_start, close_end)) = find_closing_style(bytes, open_end + 1)
            {
                let content_start = open_end + 1;
                let css = &html[content_start..close_start];
                let sanitized_css = sanitize_css(css);
                if !sanitized_css.trim().is_empty() {
                    out.push_str(&html[i..content_start]);
                    out.push_str(&sanitized_css);
                    out.push_str(&html[close_start..close_end]);
                }
                i = close_end;
                continue;
            }

            // Check for `<img` tag.
            if starts_with_ignore_ascii_case(&bytes[i..], b"<img")
                && bytes
                    .get(i + 4)
                    .is_some_and(|b| b.is_ascii_whitespace() || *b == b'>' || *b == b'/')
                && let Some(tag_end) = find_tag_end(bytes, i)
            {
                let tag = &html[i..=tag_end];
                if is_remote_tracking_pixel(tag) {
                    i = tag_end + 1;
                    continue;
                }
                out.push_str(tag);
                i = tag_end + 1;
                continue;
            }
        }

        let ch_len = html[i..].chars().next().map_or(1, char::len_utf8);
        out.push_str(&html[i..i + ch_len]);
        i += ch_len;
    }

    out
}

fn find_tag_end(bytes: &[u8], tag_start: usize) -> Option<usize> {
    let mut i = tag_start + 1;
    let mut quote: Option<u8> = None;
    while i < bytes.len() {
        let b = bytes[i];
        if let Some(q) = quote {
            if b == q {
                quote = None;
            }
        } else {
            match b {
                b'"' | b'\'' => quote = Some(b),
                b'>' => return Some(i),
                _ => {}
            }
        }
        i += 1;
    }
    None
}

fn find_closing_style(bytes: &[u8], from: usize) -> Option<(usize, usize)> {
    let mut i = from;
    while i < bytes.len() {
        if bytes[i] == b'<'
            && starts_with_ignore_ascii_case(&bytes[i..], b"</style")
            && bytes
                .get(i + 7)
                .is_some_and(|b| b.is_ascii_whitespace() || *b == b'>')
        {
            let end = find_tag_end(bytes, i)?;
            return Some((i, end + 1));
        }
        i += 1;
    }
    None
}

fn is_remote_tracking_pixel(img_tag: &str) -> bool {
    let mut src: Option<&str> = None;
    let mut attr_width: Option<f32> = None;
    let mut attr_height: Option<f32> = None;
    let mut style: Option<&str> = None;

    for (name, value) in parse_tag_attributes(img_tag) {
        if name.eq_ignore_ascii_case("src") {
            src = Some(value);
        } else if name.eq_ignore_ascii_case("width") {
            attr_width = parse_px_dimension(value);
        } else if name.eq_ignore_ascii_case("height") {
            attr_height = parse_px_dimension(value);
        } else if name.eq_ignore_ascii_case("style") {
            style = Some(value);
        }
    }

    let Some(src) = src else {
        return false;
    };
    let src_lower = src.trim().to_ascii_lowercase();
    let is_remote = src_lower.starts_with("http://")
        || src_lower.starts_with("https://")
        || src_lower.starts_with("//");
    if !is_remote {
        return false;
    }

    let mut style_width: Option<f32> = None;
    let mut style_height: Option<f32> = None;

    if let Some(style) = style {
        for decl in style.split(';') {
            let Some((prop, raw_val)) = decl.split_once(':') else {
                continue;
            };
            let prop = prop.trim();
            let val = strip_important(raw_val).trim();
            if prop.eq_ignore_ascii_case("display") && val.eq_ignore_ascii_case("none") {
                return true;
            }
            if prop.eq_ignore_ascii_case("visibility") && val.eq_ignore_ascii_case("hidden") {
                return true;
            }
            if prop.eq_ignore_ascii_case("width") {
                style_width = parse_px_dimension(val);
            } else if prop.eq_ignore_ascii_case("height") {
                style_height = parse_px_dimension(val);
            }
        }
    }

    let width = style_width.or(attr_width);
    let height = style_height.or(attr_height);

    if width.is_some_and(|w| w == 0.0) || height.is_some_and(|h| h == 0.0) {
        return true;
    }
    if width.is_some_and(|w| w <= 1.0) && height.is_some_and(|h| h <= 1.0) {
        return true;
    }

    false
}

fn strip_important(val: &str) -> &str {
    let trimmed = val.trim_end();
    if trimmed.len() >= 10 && trimmed[trimmed.len() - 10..].eq_ignore_ascii_case("!important") {
        trimmed[..trimmed.len() - 10].trim_end()
    } else {
        trimmed
    }
}

fn parse_px_dimension(raw: &str) -> Option<f32> {
    let cleaned = strip_important(raw).trim();
    let num_str = if cleaned.len() >= 2 && cleaned[cleaned.len() - 2..].eq_ignore_ascii_case("px") {
        cleaned[..cleaned.len() - 2].trim()
    } else {
        cleaned
    };
    if num_str.is_empty() {
        return None;
    }
    let val: f32 = num_str.parse().ok()?;
    (val.is_finite() && val >= 0.0).then_some(val)
}

fn parse_tag_attributes(tag: &str) -> Vec<(&str, &str)> {
    let bytes = tag.as_bytes();
    let mut attrs = Vec::new();
    let mut i = 0;

    // Skip `<tagname`.
    while i < bytes.len() && !bytes[i].is_ascii_whitespace() && bytes[i] != b'>' {
        i += 1;
    }

    while i < bytes.len() {
        while i < bytes.len() && (bytes[i].is_ascii_whitespace() || bytes[i] == b'/') {
            i += 1;
        }
        if i >= bytes.len() || bytes[i] == b'>' {
            break;
        }
        let name_start = i;
        while i < bytes.len()
            && !bytes[i].is_ascii_whitespace()
            && bytes[i] != b'='
            && bytes[i] != b'>'
            && bytes[i] != b'/'
        {
            i += 1;
        }
        let name = &tag[name_start..i];
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i < bytes.len() && bytes[i] == b'=' {
            i += 1;
            while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            if i < bytes.len() && (bytes[i] == b'"' || bytes[i] == b'\'') {
                let q = bytes[i];
                i += 1;
                let val_start = i;
                while i < bytes.len() && bytes[i] != q {
                    i += 1;
                }
                let val = &tag[val_start..i];
                if i < bytes.len() {
                    i += 1;
                }
                attrs.push((name, val));
            } else {
                let val_start = i;
                while i < bytes.len() && !bytes[i].is_ascii_whitespace() && bytes[i] != b'>' {
                    i += 1;
                }
                let val = &tag[val_start..i];
                attrs.push((name, val));
            }
        }
    }

    attrs
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::render;

    fn render_html(html: &str) -> crate::RenderedBody {
        let raw = format!(
            "From: a@example.com\r\nContent-Type: text/html; charset=utf-8\r\n\r\n{html}"
        );
        render(raw.as_bytes()).unwrap()
    }

    #[test]
    fn css_import_is_neutralized() {
        let body = render_html(
            r#"<style>@import url("https://evil.example/a.css"); @IMPORT 'https://evil.example/b.css' screen; p { color: green; }</style><p>Hello</p>"#,
        );
        let html = body.html.unwrap();
        assert!(!html.to_ascii_lowercase().contains("@import"));
        assert!(!html.contains("evil.example"));
        assert!(html.contains("color: green"));
        assert!(!body.has_remote_content);
    }

    #[test]
    fn css_position_fixed_is_rewritten_to_static() {
        let body = render_html(
            r#"<style>.overlay { position: fixed; top: 0; }</style><div style="POSITION : FIXED !important; z-index: 999">Spoof</div>"#,
        );
        let html = body.html.unwrap();
        assert!(!html.to_ascii_lowercase().contains("fixed"));
        assert!(html.contains("position: static"));
        assert!(html.contains("top: 0"));
        assert!(html.contains("z-index: 999"));
    }

    #[test]
    fn css_remote_url_and_expression_are_neutralized() {
        let body = render_html(
            r#"<style>
                body { background: url(https://track.example/bg.png); }
                .a { background-image: url("http://track.example/a.png"); }
                .b { background-image: url('//track.example/b.png'); }
                .c { width: expression(alert(1)); -moz-binding: url(x.xml); behavior: url(x.htc); }
                .d { background-image: url("javascript:alert(1)"); }
                .safe { background-image: url("data:image/png;base64,AAAA"); color: #222; }
            </style><div style="background: url('https://track.example/inline.png'); color: blue">Hi</div>"#,
        );
        let html = body.html.unwrap();
        assert!(!html.contains("track.example"));
        assert!(!html.to_ascii_lowercase().contains("expression("));
        assert!(!html.to_ascii_lowercase().contains("-moz-binding"));
        assert!(!html.to_ascii_lowercase().contains("behavior"));
        assert!(!html.to_ascii_lowercase().contains("javascript:"));
        assert!(html.contains("data:image/png;base64,AAAA"));
        assert!(html.contains("color: #222"));
        assert!(html.contains("color: blue"));
        assert!(!body.has_remote_content);
    }

    #[test]
    fn css_comment_obfuscation_cannot_bypass_sanitizer() {
        let css = sanitize_css(
            r#"@/*x*/import url("https://evil.example/x.css"); a { pos/*x*/ition: fixed; width: exp/*x*/ression(1); }"#,
        );
        assert!(!css.to_ascii_lowercase().contains("@import"));
        assert!(!css.to_ascii_lowercase().contains("fixed"));
        assert!(!css.to_ascii_lowercase().contains("expression"));
        assert!(css.contains("position: static"));
    }

    #[test]
    fn dangerous_background_attribute_is_stripped() {
        let body = render_html(
            r#"<table background="https://track.example/bg.png"><tr><td background="javascript:alert(1)">Cell</td></tr></table><div background="vbscript:msgbox(1)">Ok</div>"#,
        );
        let html = body.html.unwrap();
        assert!(!html.contains("track.example"));
        assert!(!html.to_ascii_lowercase().contains("javascript:"));
        assert!(!html.to_ascii_lowercase().contains("vbscript:"));
        assert!(html.contains("Cell"));
        assert!(html.contains("Ok"));
        assert!(!body.has_remote_content);
    }

    #[test]
    fn tracking_pixel_images_are_stripped_and_remote_flag_stays_accurate() {
        let body = render_html(
            r#"<p>Newsletter</p>
               <img src="https://track.example/p1.gif" width="1" height="1">
               <img src="http://track.example/p2.gif" width="0" height="0">
               <img src="https://track.example/p3.gif" style="width: 1px; height: 1px">
               <img src="https://track.example/p4.gif" style="display: none">
               <img src="https://track.example/p5.gif" style="visibility: hidden !important">"#,
        );
        let html = body.html.unwrap();
        assert!(!html.contains("track.example"));
        assert!(!html.contains("<img"));
        assert!(html.contains("Newsletter"));
        assert!(!body.has_remote_content);
    }

    #[test]
    fn legitimate_html_and_images_are_preserved() {
        let body = render_html(
            r#"<style>.card { padding: 12px; color: #333; }</style>
               <div class="card" style="font-size: 14px; color: #111">
                 <p>Hello <strong>world</strong></p>
                 <img src="https://cdn.example/photo.jpg" width="600" height="400" alt="Photo">
                 <img src="https://cdn.example/divider.png" width="1" height="120">
                 <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" width="1" height="1">
               </div>"#,
        );
        let html = body.html.unwrap();
        assert!(html.contains("padding: 12px; color: #333;"));
        assert!(html.contains("font-size: 14px; color: #111"));
        assert!(html.contains("<strong>world</strong>"));
        assert!(html.contains("https://cdn.example/photo.jpg"));
        assert!(html.contains("https://cdn.example/divider.png"));
        assert!(html.contains("data:image/gif;base64,"));
        assert!(body.has_remote_content);
    }

    #[test]
    fn html5_semantic_layout_tags_are_preserved() {
        let body = render_html(
            r#"<header><nav>Top</nav></header>
               <main><article><section><figure><figcaption>Cap</figcaption></figure><mark>Hi</mark><time>2026</time></section></article><aside>Side</aside></main>
               <footer><address>123 Mail St</address></footer>"#,
        );
        let html = body.html.unwrap();
        for tag in [
            "<header>",
            "<nav>",
            "<main>",
            "<article>",
            "<section>",
            "<figure>",
            "<figcaption>",
            "<mark>",
            "<time>",
            "<aside>",
            "<footer>",
            "<address>",
        ] {
            assert!(html.contains(tag), "missing expected HTML5 tag {tag} in: {html}");
        }
    }

    #[test]
    fn cid_inline_images_match_case_insensitively_and_with_percent_encoded_at() {
        let raw = concat!(
            "From: a@example.com\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/related; boundary=\"b1\"\r\n",
            "\r\n",
            "--b1\r\n",
            "Content-Type: text/html; charset=utf-8\r\n",
            "\r\n",
            "<p><img src=\"CID:Logo@Example.COM\"><img src=\"cid:logo%40example.com\"></p>\r\n",
            "--b1\r\n",
            "Content-Type: image/gif\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <logo@example.com>\r\n",
            "\r\n",
            "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7\r\n",
            "--b1--\r\n"
        );
        let body = render(raw.as_bytes()).unwrap();
        let html = body.html.unwrap();
        assert!(!html.to_ascii_lowercase().contains("cid:"));
        assert_eq!(html.matches("data:image/").count(), 2);
        assert!(body.attachments.is_empty());
    }
}
