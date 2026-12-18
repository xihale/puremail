use std::borrow::Cow;
use std::cell::RefCell;
use std::sync::LazyLock;

use cssparser::{ParseError, Parser, ToCss, Token};
use html5ever::tendril::StrTendril;
use html5ever::tokenizer::{
    BufferQueue, Tag, TagKind, Token as HtmlToken, TokenSink, TokenSinkResult, Tokenizer,
    TokenizerOpts, states,
};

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
        .rm_tags(["meta"])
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
        .attribute_filter(|element, attribute, value| match attribute {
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
            "src" => {
                if has_data_scheme(value)
                    && !(element == "img" && is_safe_raster_data_url(value))
                {
                    None
                } else {
                    Some(Cow::Borrowed(value))
                }
            }
            "href" | "srcset" | "poster" | "action" | "formaction" | "cite" | "data"
            | "longdesc" | "usemap" => {
                if has_data_scheme(value) {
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

struct AsciiPrefix {
    buf: [u8; 32],
    len: usize,
}

impl AsciiPrefix {
    fn from_url(url: &str, max_chars: usize) -> Self {
        let limit = max_chars.min(32);
        let mut buf = [0u8; 32];
        let mut len = 0;
        let mut started = false;
        for ch in url.chars() {
            if !started && (ch.is_ascii_whitespace() || ch.is_control()) {
                continue;
            }
            if ch.is_control() {
                continue;
            }
            started = true;
            if len >= limit {
                break;
            }
            buf[len] = if ch.is_ascii() {
                (ch as u8).to_ascii_lowercase()
            } else {
                b'?'
            };
            len += 1;
        }
        Self { buf, len }
    }

    fn as_str(&self) -> &str {
        std::str::from_utf8(&self.buf[..self.len]).expect("ASCII prefix")
    }
}

fn has_data_scheme(url: &str) -> bool {
    AsciiPrefix::from_url(url, 8).as_str().starts_with("data:")
}

fn is_safe_raster_data_url(url: &str) -> bool {
    let prefix = AsciiPrefix::from_url(url, 32);
    let Some(rest) = prefix.as_str().strip_prefix("data:") else {
        return false;
    };
    const SAFE_RASTER_MIMES: &[&str] = &[
        "image/png",
        "image/jpeg",
        "image/jpg",
        "image/gif",
        "image/webp",
        "image/bmp",
        "image/avif",
    ];
    SAFE_RASTER_MIMES.iter().any(|mime| {
        rest.strip_prefix(mime)
            .is_some_and(|after| after.starts_with(';') || after.starts_with(','))
    })
}

fn is_dangerous_background(value: &str) -> bool {
    let lower: String = value
        .chars()
        .filter(|c| !c.is_control())
        .map(|c| c.to_ascii_lowercase())
        .collect();
    let trimmed = lower.trim();
    if trimmed.starts_with("data:") {
        return !is_safe_raster_data_url(value);
    }
    trimmed.starts_with("//")
        || trimmed.contains("http://")
        || trimmed.contains("https://")
        || trimmed.contains("javascript:")
        || trimmed.contains("vbscript:")
}

fn is_dangerous_css_url(url: &str) -> bool {
    let prefix = AsciiPrefix::from_url(url, 32);
    let normalized = prefix.as_str();

    if normalized.starts_with("http:")
        || normalized.starts_with("https:")
        || normalized.starts_with("//")
        || normalized.starts_with("javascript:")
        || normalized.starts_with("vbscript:")
    {
        return true;
    }

    if normalized.starts_with("data:") {
        return !is_safe_raster_data_url(url);
    }

    false
}

fn is_dangerous_scheme_string(value: &str) -> bool {
    let prefix = AsciiPrefix::from_url(value, 16);
    let normalized = prefix.as_str();
    normalized.starts_with("javascript:") || normalized.starts_with("vbscript:")
}

/// Strips CSS comments (`/* ... */`) using `cssparser` so comment-split obfuscation
/// (e.g., `@/*x*/import`, `pos/*x*/ition`, `exp/*x*/ression(...)`) is normalized before
/// token-level sanitization.
fn strip_comments_via_cssparser(input: &str) -> Cow<'_, str> {
    if !input.contains("/*") {
        return Cow::Borrowed(input);
    }
    let mut parser = Parser::new(input);
    let mut out = String::with_capacity(input.len());
    copy_without_comments(&mut parser, &mut out);
    Cow::Owned(out)
}

fn copy_without_comments(parser: &mut Parser<'_>, out: &mut String) {
    loop {
        let start = parser.position();
        let token = match parser.next_including_whitespace_and_comments() {
            Ok(tok) => tok.clone(),
            Err(_) => break,
        };
        match token {
            Token::Comment(_) => {}
            Token::Function(_)
            | Token::ParenthesisBlock
            | Token::SquareBracketBlock
            | Token::CurlyBracketBlock => {
                out.push_str(parser.slice_from(start));
                let closing = match token {
                    Token::Function(_) | Token::ParenthesisBlock => ')',
                    Token::SquareBracketBlock => ']',
                    Token::CurlyBracketBlock => '}',
                    _ => unreachable!(),
                };
                let _ = parser.parse_nested_block(|nested| {
                    copy_without_comments(nested, out);
                    Ok::<_, ParseError<()>>(())
                });
                out.push(closing);
            }
            _ => {
                out.push_str(parser.slice_from(start));
            }
        }
    }
}

fn skip_statement_tokens(parser: &mut Parser<'_>) {
    while let Ok(tok) = parser.next() {
        match tok {
            Token::Semicolon => break,
            Token::CurlyBracketBlock => {
                let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                break;
            }
            _ => {}
        }
    }
}

/// Sanitizes CSS from `<style>` blocks and inline `style="..."` attributes using `cssparser`.
pub(crate) fn sanitize_css(input: &str) -> String {
    let decommented = strip_comments_via_cssparser(input);
    let mut parser = Parser::new(&decommented);
    let mut out = String::with_capacity(decommented.len());
    sanitize_css_tokens(&mut parser, &mut out);
    // Escape `<` so unescaped CSS sequences (e.g. `\3c /style\3e`) cannot close `<style>` in HTML.
    if out.contains('<') {
        out = out.replace('<', "\\3c ");
    }
    out
}

fn sanitize_css_tokens(parser: &mut Parser<'_>, out: &mut String) {
    while let Ok(tok) = parser.next_including_whitespace_and_comments() {
        let token = tok.clone();

        match token {
            Token::Comment(_) => {}

            // 1. Drop `@import`, `@charset`, and `@namespace` rules.
            Token::AtKeyword(ref kw)
                if kw.eq_ignore_ascii_case("import")
                    || kw.eq_ignore_ascii_case("charset")
                    || kw.eq_ignore_ascii_case("namespace") =>
            {
                skip_statement_tokens(parser);
            }

            // 2. Drop `behavior:` and `-moz-binding:` declarations.
            Token::Ident(ref name)
                if name.eq_ignore_ascii_case("-moz-binding")
                    || name.eq_ignore_ascii_case("behavior") =>
            {
                let saved = parser.state();
                if matches!(parser.next(), Ok(Token::Colon)) {
                    skip_statement_tokens(parser);
                    continue;
                }
                parser.reset(&saved);
                let _ = token.to_css(out);
            }

            // 3. Rewrite `position: fixed` -> `position: static`.
            Token::Ident(ref name) if name.eq_ignore_ascii_case("position") => {
                let saved = parser.state();
                if matches!(parser.next(), Ok(Token::Colon))
                    && matches!(parser.next(), Ok(Token::Ident(val)) if val.eq_ignore_ascii_case("fixed"))
                {
                    out.push_str("position: static");
                    continue;
                }
                parser.reset(&saved);
                let _ = token.to_css(out);
            }

            // 4. Neutralize standalone `javascript:` / `vbscript:` schemes in CSS.
            Token::Ident(ref name)
                if name.eq_ignore_ascii_case("javascript")
                    || name.eq_ignore_ascii_case("vbscript") =>
            {
                let saved = parser.state();
                if matches!(parser.next(), Ok(Token::Colon)) {
                    skip_statement_tokens(parser);
                    continue;
                }
                parser.reset(&saved);
                let _ = token.to_css(out);
            }

            // 5. Neutralize `expression(...)`.
            Token::Function(ref name) if name.eq_ignore_ascii_case("expression") => {
                let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                out.push_str("none");
            }

            // 6. Filter `url("...")` function calls.
            Token::Function(ref name) if name.eq_ignore_ascii_case("url") => {
                let url_res: Result<Option<String>, ParseError<()>> =
                    parser.parse_nested_block(|nested| {
                        let mut found: Option<String> = None;
                        while let Ok(tok) = nested.next() {
                            match tok {
                                Token::QuotedString(s) | Token::UnquotedUrl(s)
                                    if found.is_none() =>
                                {
                                    found = Some(s.as_ref().to_owned());
                                }
                                _ => return Ok(None),
                            }
                        }
                        Ok(found)
                    });
                match url_res {
                    Ok(Some(url)) if !is_dangerous_css_url(&url) => {
                        out.push_str("url(");
                        let _ = Token::QuotedString(url.into()).to_css(out);
                        out.push(')');
                    }
                    _ => out.push_str("none"),
                }
            }

            // 6b. Filter URL-bearing CSS functions (`image-set`, `-webkit-image-set`, `image`, `src`).
            Token::Function(ref name)
                if name.eq_ignore_ascii_case("image-set")
                    || name.eq_ignore_ascii_case("-webkit-image-set")
                    || name.eq_ignore_ascii_case("image")
                    || name.eq_ignore_ascii_case("src") =>
            {
                let mut nested_out = String::new();
                let mut has_dangerous_url = false;
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_url_function_tokens(nested, &mut nested_out, &mut has_dangerous_url);
                    Ok::<_, ParseError<()>>(())
                });
                if has_dangerous_url {
                    out.push_str("none");
                } else {
                    let _ = token.to_css(out);
                    out.push_str(&nested_out);
                    out.push(')');
                }
            }

            // 7. Filter unquoted `url(...)` tokens.
            Token::UnquotedUrl(ref url) => {
                if is_dangerous_css_url(url) {
                    out.push_str("none");
                } else {
                    let _ = token.to_css(out);
                }
            }

            Token::BadUrl(_) => {
                out.push_str("none");
            }

            Token::BadString(_) => {
                out.push_str("\"\"");
            }

            Token::QuotedString(ref s) => {
                if is_dangerous_scheme_string(s) {
                    out.push_str("\"\"");
                } else {
                    let _ = token.to_css(out);
                }
            }

            // Recurse into all other blocks and functions.
            Token::Function(_)
            | Token::ParenthesisBlock
            | Token::SquareBracketBlock
            | Token::CurlyBracketBlock => {
                let _ = token.to_css(out);
                let closing = match token {
                    Token::Function(_) | Token::ParenthesisBlock => ')',
                    Token::SquareBracketBlock => ']',
                    Token::CurlyBracketBlock => '}',
                    _ => unreachable!(),
                };
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_css_tokens(nested, out);
                    Ok::<_, ParseError<()>>(())
                });
                out.push(closing);
            }

            _ => {
                let _ = token.to_css(out);
            }
        }
    }
}

fn sanitize_url_function_tokens(
    parser: &mut Parser<'_>,
    out: &mut String,
    has_dangerous_url: &mut bool,
) {
    while let Ok(tok) = parser.next_including_whitespace_and_comments() {
        let token = tok.clone();
        match token {
            Token::Comment(_) => {}
            Token::QuotedString(ref s) => {
                if is_dangerous_css_url(s) {
                    *has_dangerous_url = true;
                } else {
                    let _ = token.to_css(out);
                }
            }
            Token::UnquotedUrl(ref url) => {
                if is_dangerous_css_url(url) {
                    *has_dangerous_url = true;
                } else {
                    let _ = token.to_css(out);
                }
            }
            Token::BadUrl(_) | Token::BadString(_) => {
                *has_dangerous_url = true;
            }
            Token::Function(ref name) if name.eq_ignore_ascii_case("url") => {
                let url_res: Result<Option<String>, ParseError<()>> =
                    parser.parse_nested_block(|nested| {
                        let mut found: Option<String> = None;
                        while let Ok(tok) = nested.next() {
                            match tok {
                                Token::QuotedString(s) | Token::UnquotedUrl(s)
                                    if found.is_none() =>
                                {
                                    found = Some(s.as_ref().to_owned());
                                }
                                _ => return Ok(None),
                            }
                        }
                        Ok(found)
                    });
                match url_res {
                    Ok(Some(url)) if !is_dangerous_css_url(&url) => {
                        out.push_str("url(");
                        let _ = Token::QuotedString(url.into()).to_css(out);
                        out.push(')');
                    }
                    _ => *has_dangerous_url = true,
                }
            }
            Token::Function(ref name) if name.eq_ignore_ascii_case("type") => {
                let _ = token.to_css(out);
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_css_tokens(nested, out);
                    Ok::<_, ParseError<()>>(())
                });
                out.push(')');
            }
            Token::Function(_)
            | Token::ParenthesisBlock
            | Token::SquareBracketBlock
            | Token::CurlyBracketBlock => {
                let _ = token.to_css(out);
                let closing = match token {
                    Token::Function(_) | Token::ParenthesisBlock => ')',
                    Token::SquareBracketBlock => ']',
                    Token::CurlyBracketBlock => '}',
                    _ => unreachable!(),
                };
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_url_function_tokens(nested, out, has_dangerous_url);
                    Ok::<_, ParseError<()>>(())
                });
                out.push(closing);
            }
            _ => {
                let _ = token.to_css(out);
            }
        }
    }
}

/// Post-processes `ammonia`-cleaned HTML via `html5ever`'s tokenizer to:
/// 1. Sanitize CSS inside `<style>...</style>` blocks with `cssparser`.
/// 2. Strip remote `1x1` / `0x0` or hidden (`display:none` / `visibility:hidden`) tracking pixel `<img>` elements.
fn post_process_html(html: &str) -> String {
    let sink = HtmlPostProcessor::new(html.len());
    let tokenizer = Tokenizer::new(sink, TokenizerOpts::default());
    let buffer = BufferQueue::default();
    buffer.push_back(StrTendril::from(html));
    while !buffer.is_empty() {
        let _ = tokenizer.feed(&buffer);
    }
    tokenizer.end();
    tokenizer.sink.into_output()
}

struct HtmlPostProcessor {
    state: RefCell<PostProcessState>,
}

struct PostProcessState {
    out: String,
    in_style: bool,
    style_open_tag: String,
    style_buf: String,
}

impl HtmlPostProcessor {
    fn new(capacity: usize) -> Self {
        Self {
            state: RefCell::new(PostProcessState {
                out: String::with_capacity(capacity),
                in_style: false,
                style_open_tag: String::new(),
                style_buf: String::new(),
            }),
        }
    }

    fn into_output(self) -> String {
        self.state.into_inner().out
    }
}

impl PostProcessState {
    fn flush_style(&mut self) {
        if !self.in_style {
            return;
        }
        let sanitized_css = sanitize_css(&self.style_buf);
        if !sanitized_css.trim().is_empty() {
            self.out.push_str(&self.style_open_tag);
            self.out.push_str(&sanitized_css);
            self.out.push_str("</style>");
        }
        self.in_style = false;
        self.style_open_tag.clear();
        self.style_buf.clear();
    }
}

impl TokenSink for HtmlPostProcessor {
    type Handle = ();

    fn process_token(&self, token: HtmlToken, _line_number: u64) -> TokenSinkResult<Self::Handle> {
        let mut state = self.state.borrow_mut();
        match token {
            HtmlToken::TagToken(tag) => match tag.kind {
                TagKind::StartTag => {
                    if &*tag.name == "style" {
                        state.flush_style();
                        state.in_style = true;
                        write_start_tag(&mut state.style_open_tag, &tag);
                        return TokenSinkResult::RawData(states::RawKind::Rawtext);
                    }
                    if (&*tag.name).eq_ignore_ascii_case("meta") {
                        return TokenSinkResult::Continue;
                    }
                    if &*tag.name == "img" && is_remote_tracking_pixel(&tag.attrs) {
                        return TokenSinkResult::Continue;
                    }
                    write_start_tag(&mut state.out, &tag);
                }
                TagKind::EndTag => {
                    if &*tag.name == "style" && state.in_style {
                        state.flush_style();
                    } else {
                        state.out.push_str("</");
                        state.out.push_str(tag.name.as_ref());
                        state.out.push('>');
                    }
                }
            },
            HtmlToken::CharacterTokens(text) => {
                if state.in_style {
                    state.style_buf.push_str(&text);
                } else {
                    write_escaped_text(&mut state.out, &text);
                }
            }
            HtmlToken::DoctypeToken(_)
            | HtmlToken::CommentToken(_)
            | HtmlToken::NullCharacterToken
            | HtmlToken::EOFToken
            | HtmlToken::ParseError(_) => {}
        }
        TokenSinkResult::Continue
    }

    fn end(&self) {
        self.state.borrow_mut().flush_style();
    }
}

fn write_start_tag(out: &mut String, tag: &Tag) {
    out.push('<');
    out.push_str(tag.name.as_ref());
    for attr in &tag.attrs {
        out.push(' ');
        out.push_str(attr.name.local.as_ref());
        out.push_str("=\"");
        write_escaped_attr(out, attr.value.as_ref());
        out.push('"');
    }
    if tag.self_closing {
        out.push_str("/>");
    } else {
        out.push('>');
    }
}

fn write_escaped_text(out: &mut String, text: &str) {
    let bytes = text.as_bytes();
    let mut last = 0;
    for (i, &b) in bytes.iter().enumerate() {
        let escaped = match b {
            b'&' => "&amp;",
            b'<' => "&lt;",
            b'>' => "&gt;",
            _ => continue,
        };
        if last < i {
            out.push_str(&text[last..i]);
        }
        out.push_str(escaped);
        last = i + 1;
    }
    if last < bytes.len() {
        out.push_str(&text[last..]);
    }
}

fn write_escaped_attr(out: &mut String, value: &str) {
    let bytes = value.as_bytes();
    let mut last = 0;
    for (i, &b) in bytes.iter().enumerate() {
        let escaped = match b {
            b'&' => "&amp;",
            b'"' => "&quot;",
            b'<' => "&lt;",
            b'>' => "&gt;",
            _ => continue,
        };
        if last < i {
            out.push_str(&value[last..i]);
        }
        out.push_str(escaped);
        last = i + 1;
    }
    if last < bytes.len() {
        out.push_str(&value[last..]);
    }
}

fn is_remote_tracking_pixel(attrs: &[html5ever::Attribute]) -> bool {
    let mut src: Option<&str> = None;
    let mut attr_width: Option<f32> = None;
    let mut attr_height: Option<f32> = None;
    let mut style: Option<&str> = None;

    for attr in attrs {
        match attr.name.local.as_ref() {
            "src" => src = Some(attr.value.as_ref()),
            "width" => attr_width = parse_css_px_length(attr.value.as_ref()),
            "height" => attr_height = parse_css_px_length(attr.value.as_ref()),
            "style" => style = Some(attr.value.as_ref()),
            _ => {}
        }
    }

    let Some(src) = src else {
        return false;
    };
    let src_prefix = AsciiPrefix::from_url(src, 8);
    let src_lower = src_prefix.as_str();
    let is_remote = src_lower.starts_with("http://")
        || src_lower.starts_with("https://")
        || src_lower.starts_with("//");
    if !is_remote {
        return false;
    }

    let mut style_width: Option<f32> = None;
    let mut style_height: Option<f32> = None;

    if let Some(style) = style
        && inspect_img_style(style, &mut style_width, &mut style_height)
    {
        return true;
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

fn parse_css_px_length(raw: &str) -> Option<f32> {
    let mut parser = Parser::new(raw);
    let val = match parser.next().ok()? {
        Token::Number { value, .. } => *value,
        Token::Dimension { value, unit, .. } if unit.eq_ignore_ascii_case("px") => *value,
        _ => return None,
    };
    (val.is_finite() && val >= 0.0).then_some(val)
}

fn inspect_img_style(style: &str, width: &mut Option<f32>, height: &mut Option<f32>) -> bool {
    let mut parser = Parser::new(style);
    loop {
        let prop = match parser.next() {
            Ok(Token::Ident(name)) => name.as_ref().to_owned(),
            Ok(Token::Semicolon) => continue,
            Ok(_) => {
                skip_statement_tokens(&mut parser);
                continue;
            }
            Err(_) => break,
        };
        if !matches!(parser.next(), Ok(Token::Colon)) {
            skip_statement_tokens(&mut parser);
            continue;
        }
        match parser.next() {
            Ok(Token::Ident(val))
                if (prop.eq_ignore_ascii_case("display") && val.eq_ignore_ascii_case("none"))
                    || (prop.eq_ignore_ascii_case("visibility")
                        && val.eq_ignore_ascii_case("hidden")) =>
            {
                return true;
            }
            Ok(Token::Number { value, .. }) if value.is_finite() && *value >= 0.0 => {
                if prop.eq_ignore_ascii_case("width") {
                    *width = Some(*value);
                } else if prop.eq_ignore_ascii_case("height") {
                    *height = Some(*value);
                }
            }
            Ok(Token::Dimension { value, unit, .. })
                if unit.eq_ignore_ascii_case("px") && value.is_finite() && *value >= 0.0 =>
            {
                if prop.eq_ignore_ascii_case("width") {
                    *width = Some(*value);
                } else if prop.eq_ignore_ascii_case("height") {
                    *height = Some(*value);
                }
            }
            _ => {}
        }
        skip_statement_tokens(&mut parser);
    }
    false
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
    fn css_escape_obfuscation_cannot_bypass_sanitizer() {
        let css = sanitize_css(
            r#"@\69 mport url("https://evil.example/e.css");
               @\63 harset "utf-8";
               @\6e amespace svg url("https://evil.example/ns");
               a {
                   width: e\78 pression(alert(1));
                   background: \75 rl(https://evil.com/x.png);
                   background-image: \75 rl("https://evil.com/y.png");
                   pos\69 tion: f\69 xed;
                   b\65 havior: url(x.htc);
                   color: #444;
               }"#,
        );
        let lower = css.to_ascii_lowercase();
        assert!(!lower.contains("import"), "leaked @import in: {css}");
        assert!(!lower.contains("charset"), "leaked @charset in: {css}");
        assert!(!lower.contains("namespace"), "leaked @namespace in: {css}");
        assert!(!lower.contains("expression"), "leaked expression in: {css}");
        assert!(!lower.contains("evil.com"), "leaked evil.com in: {css}");
        assert!(!lower.contains("evil.example"), "leaked evil.example in: {css}");
        assert!(!lower.contains("fixed"), "leaked fixed in: {css}");
        assert!(!lower.contains("behavior"), "leaked behavior in: {css}");
        assert!(css.contains("position: static"), "missing position: static in: {css}");
        assert!(css.contains("color: #444"), "missing color: #444 in: {css}");
    }

    #[test]
    fn css_dangerous_data_urls_are_neutralized() {
        let css = sanitize_css(
            r#".a { background: url("data:text/html,<script>alert(1)</script>"); }
               .b { background: url("data:image/svg+xml,<svg onload=alert(1)>"); }
               .c { background: url("data:image/webp;base64,BBBB"); }"#,
        );
        assert!(!css.contains("text/html"));
        assert!(!css.contains("svg+xml"));
        assert!(css.contains("data:image/webp;base64,BBBB"));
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

    #[test]
    fn css_escape_cannot_break_out_of_style_tag() {
        let body = render_html(
            r#"<style>p { content: "\3c /style\3e <script>alert(1)</script>"; }</style><p>Safe</p>"#,
        );
        let html = body.html.unwrap();
        let lower = html.to_ascii_lowercase();
        assert_eq!(lower.matches("</style>").count(), 1, "unexpected </style> in: {html}");
        assert!(!lower.contains("<script"), "script tag leaked in: {html}");
        assert!(html.contains("<p>Safe</p>"));
    }

    #[test]
    fn meta_refresh_tags_are_stripped() {
        let body = render_html(
            r#"<meta http-equiv="refresh" content="0;url=https://evil.example"><p>Hello</p>"#,
        );
        let html = body.html.unwrap();
        assert!(!html.to_ascii_lowercase().contains("<meta"));
        assert!(!html.contains("evil.example"));
        assert!(html.contains("<p>Hello</p>"));
    }

    #[test]
    fn css_image_set_and_url_functions_are_blocked() {
        let body = render_html(
            r#"<style>
                .a { background-image: image-set("https://track.example/a.png" 1x, "https://track.example/b.png" 2x); }
                .b { background-image: -webkit-image-set(url("https://track.example/c.png") 1x); }
                .c { background-image: image("https://track.example/d.png"); }
                .d { background-image: image-set("data:image/svg+xml,<svg onload=alert(1)>" 1x); }
                .safe { background-image: image-set("data:image/png;base64,AAAA" type("image/png") 1x); color: #111; }
            </style><p>Body</p>"#,
        );
        let html = body.html.unwrap();
        assert!(!html.contains("track.example"), "remote URL leaked in: {html}");
        assert!(!html.contains("svg+xml"), "svg data URI leaked in: {html}");
        assert!(html.contains("data:image/png;base64,AAAA"), "safe image-set dropped in: {html}");
        assert!(html.contains("color: #111"));
        assert!(!body.has_remote_content);
    }

    #[test]
    fn html_data_uris_are_restricted_to_safe_raster_images() {
        let body = render_html(
            r#"<a href="data:text/html,<script>alert(1)</script>">Click</a>
               <img src="data:image/svg+xml,<svg onload=alert(1)>">
               <table background="data:image/svg+xml,<svg/>"><tr><td>T</td></tr></table>
               <img src="data:image/png;base64,AAAA" width="10" height="10">"#,
        );
        let html = body.html.unwrap();
        assert!(!html.contains("data:text/html"), "data:text/html leaked in: {html}");
        assert!(!html.contains("svg+xml"), "data:image/svg+xml leaked in: {html}");
        assert!(html.contains("data:image/png;base64,AAAA"));
    }
}
