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
                if (has_data_scheme(value)
                    && !(element == "img" && is_safe_raster_data_url(value)))
                    || (has_cid_scheme(value) && element != "img")
                {
                    None
                } else {
                    Some(Cow::Borrowed(value))
                }
            }
            "href" | "srcset" | "poster" | "action" | "formaction" | "cite" | "data"
            | "longdesc" | "usemap" => {
                if has_data_scheme(value) || has_cid_scheme(value) {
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

const MAX_CSS_DEPTH: usize = 64;

pub(crate) const SAFE_RASTER_MIMES: &[&str] = &[
    "image/png",
    "image/jpeg",
    "image/jpg",
    "image/gif",
    "image/webp",
    "image/bmp",
    "image/avif",
];

pub(crate) fn is_safe_raster_mime(mime: &str) -> bool {
    SAFE_RASTER_MIMES
        .iter()
        .any(|allowed| mime.eq_ignore_ascii_case(allowed))
}

fn has_data_scheme(url: &str) -> bool {
    AsciiPrefix::from_url(url, 8).as_str().starts_with("data:")
}

fn has_cid_scheme(url: &str) -> bool {
    AsciiPrefix::from_url(url, 8).as_str().starts_with("cid:")
}

fn is_allowed_cid_url(url: &str) -> bool {
    let trimmed = url.trim();
    trimmed.len() > 4
        && trimmed.as_bytes()[..4].eq_ignore_ascii_case(b"cid:")
        && !trimmed.chars().any(char::is_control)
}

fn is_safe_raster_data_url(url: &str) -> bool {
    let trimmed = url.trim();
    if trimmed.len() < 5 || !trimmed.as_bytes()[..5].eq_ignore_ascii_case(b"data:") {
        return false;
    }
    let rest = &trimmed[5..];
    SAFE_RASTER_MIMES.iter().any(|mime| {
        rest.len() > mime.len()
            && rest.as_bytes()[..mime.len()].eq_ignore_ascii_case(mime.as_bytes())
            && matches!(rest.as_bytes()[mime.len()], b';' | b',')
    })
}

fn is_allowed_inline_url(url: &str) -> bool {
    is_allowed_cid_url(url) || is_safe_raster_data_url(url)
}

fn is_dangerous_background(value: &str) -> bool {
    !is_allowed_inline_url(value)
}

fn is_dangerous_css_url(url: &str) -> bool {
    !is_allowed_inline_url(url)
}

fn is_allowed_position_value(value: &str) -> bool {
    value.eq_ignore_ascii_case("static")
        || value.eq_ignore_ascii_case("relative")
        || value.eq_ignore_ascii_case("absolute")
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
    copy_without_comments(&mut parser, &mut out, 0);
    Cow::Owned(out)
}

fn copy_without_comments(parser: &mut Parser<'_>, out: &mut String, depth: usize) {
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
                if depth >= MAX_CSS_DEPTH {
                    let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                    continue;
                }
                out.push_str(parser.slice_from(start));
                let closing = match token {
                    Token::Function(_) | Token::ParenthesisBlock => ')',
                    Token::SquareBracketBlock => ']',
                    Token::CurlyBracketBlock => '}',
                    _ => unreachable!(),
                };
                let _ = parser.parse_nested_block(|nested| {
                    copy_without_comments(nested, out, depth + 1);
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
    sanitize_css_tokens(&mut parser, &mut out, 0);
    // Escape `<` so unescaped CSS sequences (e.g. `\3c /style\3e`) cannot close `<style>` in HTML.
    if out.contains('<') {
        out = out.replace('<', "\\3c ");
    }
    out
}

fn sanitize_css_tokens(parser: &mut Parser<'_>, out: &mut String, depth: usize) {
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

            // 3. Allowlist `position` values (`static`/`relative`/`absolute`), rewriting others to `static`.
            Token::Ident(ref name) if name.eq_ignore_ascii_case("position") => {
                let saved = parser.state();
                if matches!(parser.next(), Ok(Token::Colon)) {
                    let mut tokens: Vec<Token<'_>> = Vec::new();
                    let mut is_selector = false;
                    let mut ended_with_semicolon = false;
                    loop {
                        match parser.next() {
                            Ok(Token::Semicolon) => {
                                ended_with_semicolon = true;
                                break;
                            }
                            Ok(Token::CurlyBracketBlock) => {
                                is_selector = true;
                                break;
                            }
                            Ok(tok) => {
                                tokens.push(tok.clone());
                            }
                            Err(_) => break,
                        }
                    }
                    if !is_selector {
                        let is_allowed = match tokens.as_slice() {
                            [Token::Ident(val)] => is_allowed_position_value(val),
                            [Token::Ident(val), Token::Delim('!'), Token::Ident(imp)] => {
                                is_allowed_position_value(val)
                                    && imp.eq_ignore_ascii_case("important")
                            }
                            _ => false,
                        };
                        if !is_allowed {
                            out.push_str("position: static");
                            if ended_with_semicolon {
                                out.push(';');
                            }
                            continue;
                        }
                    }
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
                if depth >= MAX_CSS_DEPTH {
                    let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                    out.push_str("none");
                    continue;
                }
                let mut nested_out = String::new();
                let mut has_dangerous_url = false;
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_url_function_tokens(
                        nested,
                        &mut nested_out,
                        &mut has_dangerous_url,
                        depth + 1,
                    );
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
                if depth >= MAX_CSS_DEPTH {
                    let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                    continue;
                }
                let _ = token.to_css(out);
                let closing = match token {
                    Token::Function(_) | Token::ParenthesisBlock => ')',
                    Token::SquareBracketBlock => ']',
                    Token::CurlyBracketBlock => '}',
                    _ => unreachable!(),
                };
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_css_tokens(nested, out, depth + 1);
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
    depth: usize,
) {
    if depth >= MAX_CSS_DEPTH {
        *has_dangerous_url = true;
        return;
    }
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
            Token::Function(ref name)
                if name.eq_ignore_ascii_case("var")
                    || name.eq_ignore_ascii_case("env")
                    || name.eq_ignore_ascii_case("attr") =>
            {
                let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                *has_dangerous_url = true;
            }
            Token::Function(ref name) if name.eq_ignore_ascii_case("type") => {
                if depth >= MAX_CSS_DEPTH {
                    let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                    *has_dangerous_url = true;
                    continue;
                }
                let _ = token.to_css(out);
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_css_tokens(nested, out, depth + 1);
                    Ok::<_, ParseError<()>>(())
                });
                out.push(')');
            }
            Token::Function(_)
            | Token::ParenthesisBlock
            | Token::SquareBracketBlock
            | Token::CurlyBracketBlock => {
                if depth >= MAX_CSS_DEPTH {
                    let _ = parser.parse_nested_block(|_| Ok::<_, ParseError<()>>(()));
                    *has_dangerous_url = true;
                    continue;
                }
                let _ = token.to_css(out);
                let closing = match token {
                    Token::Function(_) | Token::ParenthesisBlock => ')',
                    Token::SquareBracketBlock => ']',
                    Token::CurlyBracketBlock => '}',
                    _ => unreachable!(),
                };
                let _ = parser.parse_nested_block(|nested| {
                    sanitize_url_function_tokens(nested, out, has_dangerous_url, depth + 1);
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
/// 3. Strip hidden email preheader nodes whose inline style marks them hidden while preserving
///    legitimate layout/image wrappers and `<details>` disclosures.
/// 4. Collapse/strip zero-width preheader spacer floods (`&zwnj;`, `&nbsp;`, `\u{200B}`, `\u{200C}`,
///    `\u{200D}`, `\u{FEFF}`, `\u{034F}`, `\u{00AD}` runs).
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

const MAX_SOFT_HIDDEN_DEPTH: usize = 16;

struct HtmlPostProcessor {
    state: RefCell<PostProcessState>,
}

struct SoftHiddenFrame {
    depth: usize,
    has_visible_content: bool,
    buf: String,
}

struct PostProcessState {
    out: String,
    in_style: bool,
    style_open_tag: String,
    style_buf: String,
    hard_hidden_depth: usize,
    soft_frames: Vec<SoftHiddenFrame>,
    in_pre_depth: usize,
    text_buf: String,
}

impl HtmlPostProcessor {
    fn new(capacity: usize) -> Self {
        Self {
            state: RefCell::new(PostProcessState {
                out: String::with_capacity(capacity),
                in_style: false,
                style_open_tag: String::new(),
                style_buf: String::new(),
                hard_hidden_depth: 0,
                soft_frames: Vec::new(),
                in_pre_depth: 0,
                text_buf: String::new(),
            }),
        }
    }

    fn into_output(self) -> String {
        self.state.into_inner().out
    }
}

impl PostProcessState {
    fn current_out(&mut self) -> &mut String {
        if let Some(frame) = self.soft_frames.last_mut() {
            &mut frame.buf
        } else {
            &mut self.out
        }
    }

    fn mark_soft_visible(&mut self) {
        if let Some(frame) = self.soft_frames.last_mut() {
            frame.has_visible_content = true;
        }
    }

    fn flush_text(&mut self) {
        if self.text_buf.is_empty() {
            return;
        }
        if self.hard_hidden_depth == 0 {
            let collapse_nbsp = self.in_pre_depth == 0;
            let cleaned = strip_zero_width_floods(&self.text_buf, collapse_nbsp);
            let out = if let Some(frame) = self.soft_frames.last_mut() {
                &mut frame.buf
            } else {
                &mut self.out
            };
            write_escaped_text(out, &cleaned);
        }
        self.text_buf.clear();
    }

    fn flush_style(&mut self) {
        if !self.in_style {
            return;
        }
        let sanitized_css = sanitize_css(&self.style_buf);
        if !sanitized_css.trim().is_empty() {
            let out = if let Some(frame) = self.soft_frames.last_mut() {
                &mut frame.buf
            } else {
                &mut self.out
            };
            out.push_str(&self.style_open_tag);
            out.push_str(&sanitized_css);
            out.push_str("</style>");
        }
        self.in_style = false;
        self.style_open_tag.clear();
        self.style_buf.clear();
    }

    fn flush_remaining_soft_frames(&mut self) {
        while let Some(frame) = self.soft_frames.pop() {
            if frame.has_visible_content {
                let parent = if let Some(parent_frame) = self.soft_frames.last_mut() {
                    parent_frame.has_visible_content = true;
                    &mut parent_frame.buf
                } else {
                    &mut self.out
                };
                parent.push_str(&frame.buf);
            }
        }
    }
}

impl TokenSink for HtmlPostProcessor {
    type Handle = ();

    fn process_token(&self, token: HtmlToken, _line_number: u64) -> TokenSinkResult<Self::Handle> {
        let mut state = self.state.borrow_mut();
        match token {
            HtmlToken::TagToken(tag) => match tag.kind {
                TagKind::StartTag => {
                    state.flush_text();

                    let tag_name = tag.name.as_ref();
                    let is_void = tag.self_closing || is_void_element(tag_name);

                    if state.hard_hidden_depth > 0 {
                        if tag_name == "style" {
                            state.hard_hidden_depth += 1;
                            return TokenSinkResult::RawData(states::RawKind::Rawtext);
                        }
                        if !is_void {
                            state.hard_hidden_depth += 1;
                        }
                        return TokenSinkResult::Continue;
                    }

                    if tag_name == "style" {
                        state.flush_style();
                        state.in_style = true;
                        write_start_tag(&mut state.style_open_tag, &tag);
                        return TokenSinkResult::RawData(states::RawKind::Rawtext);
                    }
                    if tag_name.eq_ignore_ascii_case("meta") {
                        return TokenSinkResult::Continue;
                    }
                    if tag_name == "img" && is_remote_tracking_pixel(&tag.attrs) {
                        return TokenSinkResult::Continue;
                    }

                    let parsed_style = tag
                        .attrs
                        .iter()
                        .find(|attr| &*attr.name.local == "style")
                        .map(|attr| parse_inline_style(attr.value.as_ref()));

                    let hidden_kind = parsed_style
                        .as_ref()
                        .map(|style| style.classify_hidden(tag_name))
                        .unwrap_or(HiddenKind::None);

                    match hidden_kind {
                        HiddenKind::Hard => {
                            if !is_void {
                                state.hard_hidden_depth = 1;
                            }
                            return TokenSinkResult::Continue;
                        }
                        HiddenKind::Soft
                            if !is_void && state.soft_frames.len() < MAX_SOFT_HIDDEN_DEPTH =>
                        {
                            let mut buf = String::new();
                            write_start_tag(&mut buf, &tag);
                            state.soft_frames.push(SoftHiddenFrame {
                                depth: 1,
                                has_visible_content: false,
                                buf,
                            });
                            if matches!(tag_name, "pre" | "code") {
                                state.in_pre_depth += 1;
                            }
                            return TokenSinkResult::Continue;
                        }
                        _ => {}
                    }

                    if !state.soft_frames.is_empty() {
                        let reveals_visible =
                            matches!(tag_name, "img" | "table" | "details" | "summary")
                                || parsed_style.is_some_and(|s| s.font_size_visible)
                                || (tag_name == "font"
                                    && tag
                                        .attrs
                                        .iter()
                                        .any(|attr| &*attr.name.local == "size"));
                        if reveals_visible {
                            state.mark_soft_visible();
                        }
                        if !is_void
                            && let Some(frame) = state.soft_frames.last_mut()
                        {
                            frame.depth += 1;
                        }
                    }

                    if !is_void && matches!(tag_name, "pre" | "code") {
                        state.in_pre_depth += 1;
                    }

                    write_start_tag(state.current_out(), &tag);
                }
                TagKind::EndTag => {
                    state.flush_text();

                    let tag_name = tag.name.as_ref();

                    if state.hard_hidden_depth > 0 {
                        if !is_void_element(tag_name) {
                            state.hard_hidden_depth -= 1;
                        }
                        return TokenSinkResult::Continue;
                    }

                    if tag_name == "style" && state.in_style {
                        state.flush_style();
                        return TokenSinkResult::Continue;
                    }

                    if matches!(tag_name, "pre" | "code") {
                        state.in_pre_depth = state.in_pre_depth.saturating_sub(1);
                    }

                    if let Some(frame) = state.soft_frames.last_mut() {
                        frame.buf.push_str("</");
                        frame.buf.push_str(tag_name);
                        frame.buf.push('>');
                        if !is_void_element(tag_name) {
                            frame.depth = frame.depth.saturating_sub(1);
                        }
                        if frame.depth == 0 {
                            let finished = state.soft_frames.pop().expect("soft frame present");
                            if finished.has_visible_content {
                                let parent = if let Some(parent_frame) = state.soft_frames.last_mut()
                                {
                                    parent_frame.has_visible_content = true;
                                    &mut parent_frame.buf
                                } else {
                                    &mut state.out
                                };
                                parent.push_str(&finished.buf);
                            }
                        }
                    } else {
                        state.out.push_str("</");
                        state.out.push_str(tag_name);
                        state.out.push('>');
                    }
                }
            },
            HtmlToken::CharacterTokens(text) => {
                if state.hard_hidden_depth > 0 {
                    return TokenSinkResult::Continue;
                }
                if state.in_style {
                    state.style_buf.push_str(&text);
                } else {
                    state.text_buf.push_str(&text);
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
        let mut state = self.state.borrow_mut();
        state.flush_text();
        state.flush_style();
        state.flush_remaining_soft_frames();
    }
}

fn is_void_element(tag_name: &str) -> bool {
    matches!(
        tag_name,
        "area"
            | "base"
            | "br"
            | "col"
            | "embed"
            | "hr"
            | "img"
            | "input"
            | "link"
            | "meta"
            | "param"
            | "source"
            | "track"
            | "wbr"
    )
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum HiddenKind {
    None,
    Hard,
    Soft,
}

#[derive(Clone, Copy, Debug, Default)]
struct ParsedInlineStyle {
    display_none: bool,
    mso_hide_all: bool,
    opacity_zero: bool,
    visibility_hidden: bool,
    overflow_hidden: bool,
    max_height_zero: bool,
    max_height_tiny: bool,
    height_zero: bool,
    height_tiny: bool,
    max_width_zero: bool,
    max_width_tiny: bool,
    width_zero: bool,
    width_tiny: bool,
    font_size_zero: bool,
    font_size_tiny: bool,
    font_size_visible: bool,
    line_height_tiny: bool,
}

impl ParsedInlineStyle {
    fn has_tiny_dimension(&self) -> bool {
        self.max_height_tiny
            || self.height_tiny
            || self.max_width_tiny
            || self.width_tiny
            || self.font_size_tiny
            || self.line_height_tiny
    }

    fn classify_hidden(&self, tag_name: &str) -> HiddenKind {
        if matches!(tag_name, "details" | "summary") {
            return HiddenKind::None;
        }
        if self.display_none || self.mso_hide_all || self.opacity_zero {
            return HiddenKind::Hard;
        }
        if self.visibility_hidden && (self.has_tiny_dimension() || self.overflow_hidden) {
            return HiddenKind::Hard;
        }
        if self.max_height_zero
            && (self.overflow_hidden
                || self.max_width_zero
                || self.height_zero
                || self.font_size_tiny
                || self.line_height_tiny)
        {
            return HiddenKind::Hard;
        }
        if self.height_zero && self.overflow_hidden {
            return HiddenKind::Hard;
        }
        // Keep table cells/wrappers intact on standalone `font-size:0`/`max-height:0` so
        // `ORIGINAL` mode layout gutters and image wrappers are never shifted.
        if !matches!(
            tag_name,
            "table" | "thead" | "tbody" | "tfoot" | "tr" | "td" | "th"
        ) && (self.font_size_zero || self.max_height_zero)
        {
            return HiddenKind::Soft;
        }
        HiddenKind::None
    }
}

fn classify_length_token(tok: &Token<'_>, allow_unitless_tiny: bool) -> (bool, bool) {
    match tok {
        Token::Number { value, .. } if value.is_finite() && *value >= 0.0 => {
            (*value == 0.0, *value == 0.0 || (allow_unitless_tiny && *value <= 1.0))
        }
        Token::Dimension { value, unit, .. } if value.is_finite() && *value >= 0.0 => {
            let is_zero = *value == 0.0;
            let is_tiny = is_zero
                || ((unit.eq_ignore_ascii_case("px") || unit.eq_ignore_ascii_case("pt"))
                    && *value <= 1.0);
            (is_zero, is_tiny)
        }
        Token::Percentage { unit_value, .. } if unit_value.is_finite() && *unit_value >= 0.0 => {
            (*unit_value == 0.0, *unit_value == 0.0)
        }
        _ => (false, false),
    }
}

fn parse_inline_style(style: &str) -> ParsedInlineStyle {
    let mut parsed = ParsedInlineStyle::default();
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
        let val = match parser.next() {
            Ok(Token::Semicolon) => continue,
            Ok(tok) => tok.clone(),
            Err(_) => break,
        };

        if prop.eq_ignore_ascii_case("display") {
            parsed.display_none =
                matches!(&val, Token::Ident(v) if v.eq_ignore_ascii_case("none"));
        } else if prop.eq_ignore_ascii_case("mso-hide") {
            parsed.mso_hide_all = matches!(&val, Token::Ident(v) if v.eq_ignore_ascii_case("all"));
        } else if prop.eq_ignore_ascii_case("opacity") {
            parsed.opacity_zero = match &val {
                Token::Number { value, .. } if value.is_finite() => *value <= 0.0,
                Token::Percentage { unit_value, .. } if unit_value.is_finite() => {
                    *unit_value <= 0.0
                }
                _ => false,
            };
        } else if prop.eq_ignore_ascii_case("visibility") {
            parsed.visibility_hidden = matches!(
                &val,
                Token::Ident(v)
                    if v.eq_ignore_ascii_case("hidden") || v.eq_ignore_ascii_case("collapse")
            );
        } else if prop.eq_ignore_ascii_case("overflow")
            || prop.eq_ignore_ascii_case("overflow-x")
            || prop.eq_ignore_ascii_case("overflow-y")
        {
            let is_hidden = matches!(
                &val,
                Token::Ident(v)
                    if v.eq_ignore_ascii_case("hidden") || v.eq_ignore_ascii_case("clip")
            );
            if is_hidden {
                parsed.overflow_hidden = true;
            } else if prop.eq_ignore_ascii_case("overflow") {
                parsed.overflow_hidden = false;
            }
        } else if prop.eq_ignore_ascii_case("max-height") {
            let (zero, tiny) = classify_length_token(&val, true);
            parsed.max_height_zero = zero;
            parsed.max_height_tiny = tiny;
        } else if prop.eq_ignore_ascii_case("height") {
            let (zero, tiny) = classify_length_token(&val, true);
            parsed.height_zero = zero;
            parsed.height_tiny = tiny;
        } else if prop.eq_ignore_ascii_case("max-width") {
            let (zero, tiny) = classify_length_token(&val, true);
            parsed.max_width_zero = zero;
            parsed.max_width_tiny = tiny;
        } else if prop.eq_ignore_ascii_case("width") {
            let (zero, tiny) = classify_length_token(&val, true);
            parsed.width_zero = zero;
            parsed.width_tiny = tiny;
        } else if prop.eq_ignore_ascii_case("line-height") {
            let (_, tiny) = classify_length_token(&val, false);
            parsed.line_height_tiny = tiny;
        } else if prop.eq_ignore_ascii_case("font-size") {
            match &val {
                Token::Number { value, .. } if value.is_finite() && *value >= 0.0 => {
                    parsed.font_size_zero = *value == 0.0;
                    parsed.font_size_tiny = *value <= 1.0;
                    parsed.font_size_visible = *value > 1.0;
                }
                Token::Dimension { value, unit, .. } if value.is_finite() && *value >= 0.0 => {
                    let is_px_or_pt =
                        unit.eq_ignore_ascii_case("px") || unit.eq_ignore_ascii_case("pt");
                    parsed.font_size_zero = *value == 0.0;
                    parsed.font_size_tiny = *value == 0.0 || (is_px_or_pt && *value <= 1.0);
                    parsed.font_size_visible = !parsed.font_size_tiny && *value > 0.0;
                }
                Token::Percentage { unit_value, .. } if unit_value.is_finite() && *unit_value >= 0.0 => {
                    parsed.font_size_zero = *unit_value == 0.0;
                    parsed.font_size_tiny = *unit_value == 0.0;
                    parsed.font_size_visible = *unit_value > 0.0;
                }
                Token::Ident(v) => {
                    parsed.font_size_zero = false;
                    parsed.font_size_tiny = false;
                    parsed.font_size_visible = !v.eq_ignore_ascii_case("inherit");
                }
                _ => {
                    parsed.font_size_zero = false;
                    parsed.font_size_tiny = false;
                    parsed.font_size_visible = false;
                }
            }
        }

        skip_statement_tokens(&mut parser);
    }
    parsed
}

fn is_zero_width_spacer(ch: char) -> bool {
    matches!(
        ch,
        '\u{200B}' // ZERO WIDTH SPACE
            | '\u{200C}' // ZERO WIDTH NON-JOINER (&zwnj;)
            | '\u{200D}' // ZERO WIDTH JOINER (&zwj;)
            | '\u{FEFF}' // ZERO WIDTH NO-BREAK SPACE / BOM
            | '\u{034F}' // COMBINING GRAPHEME JOINER (&#847;)
            | '\u{00AD}' // SOFT HYPHEN (&shy;)
    )
}

fn is_flood_whitespace(ch: char) -> bool {
    matches!(
        ch,
        '\u{00A0}' // NO-BREAK SPACE (&nbsp;)
            | ' '
            | '\t'
            | '\n'
            | '\r'
            | '\u{2000}'..='\u{200A}' // EN/EM/FIGURE/THIN/HAIR spaces
    )
}

fn strip_zero_width_floods(text: &str, collapse_nbsp_flood: bool) -> Cow<'_, str> {
    if !text
        .chars()
        .any(|ch| is_zero_width_spacer(ch) || (collapse_nbsp_flood && ch == '\u{00A0}'))
    {
        return Cow::Borrowed(text);
    }

    let mut out = String::with_capacity(text.len());
    let mut modified = false;
    let mut last_copied = 0usize;

    let mut iter = text.char_indices().peekable();
    while let Some(&(idx, ch)) = iter.peek() {
        if is_zero_width_spacer(ch) || is_flood_whitespace(ch) {
            let run_start = idx;
            let mut run_end = idx;
            let mut zw_count = 0usize;
            let mut nbsp_count = 0usize;
            let mut has_ws = false;

            while let Some(&(c_idx, c)) = iter.peek() {
                if is_zero_width_spacer(c) {
                    zw_count += 1;
                    run_end = c_idx + c.len_utf8();
                    iter.next();
                } else if is_flood_whitespace(c) {
                    if c == '\u{00A0}' {
                        nbsp_count += 1;
                    }
                    has_ws = true;
                    run_end = c_idx + c.len_utf8();
                    iter.next();
                } else {
                    break;
                }
            }

            let is_zw_flood = zw_count >= 3 || (zw_count >= 2 && nbsp_count >= 2);
            let is_nbsp_flood = collapse_nbsp_flood && nbsp_count >= 12;

            if is_zw_flood || is_nbsp_flood {
                out.push_str(&text[last_copied..run_start]);
                if run_start > 0 && run_end < text.len() && has_ws {
                    out.push(' ');
                }
                last_copied = run_end;
                modified = true;
            }
        } else {
            iter.next();
        }
    }

    if !modified {
        return Cow::Borrowed(text);
    }
    if last_copied < text.len() {
        out.push_str(&text[last_copied..]);
    }
    Cow::Owned(out)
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

    #[test]
    fn deeply_nested_css_does_not_overflow_stack() {
        let depth = 500;
        let nested_parens = format!(
            "/* comment */ a {{ width: calc({}1px{}); color: red; }}",
            "(".repeat(depth),
            ")".repeat(depth),
        );
        let css = sanitize_css(&nested_parens);
        assert!(css.contains("color: red"), "expected sibling declaration preserved in: {css}");

        let nested_braces = format!(
            "/* c */ {}a {{ color: blue; }}{}",
            "@media all {".repeat(depth),
            "}".repeat(depth),
        );
        let _ = sanitize_css(&nested_braces);

        let nested_brackets = format!(
            "/* c */ a{} {{ color: green; }}",
            "[x=".repeat(depth) + &"]".repeat(depth),
        );
        let _ = sanitize_css(&nested_brackets);

        let nested_image_set = format!(
            "a {{ background-image: image-set({}\"data:image/png;base64,AAAA\"{} 1x); }}",
            "(".repeat(depth),
            ")".repeat(depth),
        );
        let img_css = sanitize_css(&nested_image_set);
        assert!(
            img_css.contains("none"),
            "deeply nested image-set should be neutralized: {img_css}"
        );
    }

    #[test]
    fn css_urls_and_background_enforce_strict_allowlist() {
        let css = sanitize_css(
            r#".a { background: url("\\host\share\a.png"); }
               .b { background: url("file:///etc/passwd"); }
               .c { background: url("content://com.example/secret"); }
               .d { background: url("ftp://evil.example/a.png"); }
               .e { background: url("http:host/a.png"); }
               .f { background: url("https:\host/a.png"); }
               .g { background: url("/relative/path.png"); }
               .h { background: url("relative.png"); }
               .ok1 { background: url("cid:logo@example.com"); }
               .ok2 { background: url("data:image/png;base64,AAAA"); }"#,
        );
        for blocked in [
            "host",
            "file:",
            "content:",
            "ftp:",
            "http:",
            "https:",
            "relative",
        ] {
            assert!(!css.contains(blocked), "blocked URL `{blocked}` leaked in CSS: {css}");
        }
        assert!(css.contains("cid:logo@example.com"), "cid URL dropped in CSS: {css}");
        assert!(
            css.contains("data:image/png;base64,AAAA"),
            "safe raster data URL dropped in CSS: {css}"
        );

        let body = render_html(
            r#"<table background="\\host\share\a.png">
                 <tr background="file:///etc/passwd">
                   <td background="content://com.example/x">1</td>
                   <td background="ftp://evil.example/x.png">2</td>
                   <td background="http:host/x.png">3</td>
                   <td background="https:\host/x.png">4</td>
                   <td background="/relative/bg.png">5</td>
                   <td background="cid:bg@example.com">6</td>
                   <td background="data:image/png;base64,BBBB">7</td>
                 </tr>
               </table>"#,
        );
        let html = body.html.unwrap();
        for blocked in [
            "host",
            "file:",
            "content:",
            "ftp:",
            "http:",
            "https:",
            "relative",
        ] {
            assert!(!html.contains(blocked), "blocked background `{blocked}` leaked in HTML: {html}");
        }
        assert!(html.contains("cid:bg@example.com"), "cid background dropped in HTML: {html}");
        assert!(
            html.contains("data:image/png;base64,BBBB"),
            "safe raster data background dropped in HTML: {html}"
        );
    }

    #[test]
    fn css_var_env_attr_in_url_functions_and_position_allowlist() {
        let css = sanitize_css(
            r#".a { --u: "https://evil.example/x.png"; background-image: image-set(var(--u) 1x); }
               .b { background-image: -webkit-image-set(env(--u) 1x); }
               .c { background-image: image(attr(data-bg)); }
               .d { background-image: src(var(--u)); }
               .e { background-image: url(var(--u)); }
               .p1 { position: var(--p); color: #111; }
               .p2 { position: sticky !important; color: #222; }
               .p3 { position: relative; }
               .p4 { position: absolute !important; }
               .p5 { position: static; }
               .position:hover { color: #333; }"#,
        );
        assert!(!css.contains("image-set("), "image-set(var(...)) leaked: {css}");
        assert!(!css.contains("-webkit-image-set("), "-webkit-image-set(env(...)) leaked: {css}");
        assert!(!css.contains("image("), "image(attr(...)) leaked: {css}");
        assert!(!css.contains("src("), "src(var(...)) leaked: {css}");
        assert!(!css.contains("url(var"), "url(var(...)) leaked: {css}");
        assert!(!css.contains("var(--p)"), "position: var(--p) leaked: {css}");
        assert!(!css.contains("sticky"), "position: sticky leaked: {css}");
        assert!(css.contains("position: static"), "rewritten position: static missing: {css}");
        assert!(css.contains("position: relative"), "position: relative dropped: {css}");
        assert!(css.contains("position: absolute !important"), "position: absolute dropped: {css}");
        assert!(css.contains("color: #111"), "sibling after position: var() dropped: {css}");
        assert!(css.contains("color: #222"), "sibling after position: sticky dropped: {css}");
        assert!(css.contains(".position:hover"), "selector .position:hover corrupted: {css}");
    }

    #[test]
    fn cid_is_restricted_to_img_src_and_background_and_svg_cid_is_not_embedded() {
        let body = render_html(
            r#"<a href="cid:logo@example.com">Link</a>
               <img src="cid:logo@example.com" width="10" height="10">
               <table background="cid:bg@example.com"><tr><td>Cell</td></tr></table>"#,
        );
        let html = body.html.unwrap();
        assert!(
            !html.contains("href=\"cid:"),
            "cid: should be stripped from <a href>: {html}"
        );
        assert!(
            html.contains("src=\"cid:logo@example.com\""),
            "cid: should remain allowed on <img src>: {html}"
        );
        assert!(
            html.contains("background=\"cid:bg@example.com\""),
            "cid: should remain allowed on background: {html}"
        );

        let svg_raw = concat!(
            "From: a@example.com\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/related; boundary=\"b1\"\r\n",
            "\r\n",
            "--b1\r\n",
            "Content-Type: text/html; charset=utf-8\r\n",
            "\r\n",
            "<p><img src=\"cid:evil@example.com\"></p>\r\n",
            "--b1\r\n",
            "Content-Type: image/svg+xml\r\n",
            "Content-Transfer-Encoding: base64\r\n",
            "Content-ID: <evil@example.com>\r\n",
            "\r\n",
            "PHN2ZyBvbmxvYWQ9YWxlcnQoMSk+PC9zdmc+\r\n",
            "--b1--\r\n"
        );
        let svg_body = render(svg_raw.as_bytes()).unwrap();
        let svg_html = svg_body.html.unwrap();
        assert!(
            !svg_html.contains("data:image/svg+xml"),
            "image/svg+xml cid part must not be expanded to data URI: {svg_html}"
        );
    }

    #[test]
    fn hidden_preheader_nodes_are_stripped() {
        let body = render_html(
            r#"<div style="display: none !important; max-height: 0px; overflow: hidden;">
                 Preheader A <br><span>nested <b>text</b></span><img src="https://track.example/p.gif" width="1" height="1">
               </div>
               <span style="mso-hide: all; font-size: 1px;">Preheader B</span>
               <div style="opacity: 0;">Preheader C</div>
               <div style="max-height: 0; overflow: hidden;">Preheader D</div>
               <div style="max-height: 0;">Preheader E</div>
               <span style="font-size: 0px; line-height: 0;">Preheader F</span>
               <div style="visibility: hidden; font-size: 1px; line-height: 1px;">Preheader G</div>
               <div style="visibility: hidden; max-height: 0px; max-width: 0px;">Preheader H</div>
               <p>Actual visible email body</p>"#,
        );
        let html = body.html.unwrap();
        for leaked in [
            "Preheader A",
            "nested",
            "Preheader B",
            "Preheader C",
            "Preheader D",
            "Preheader E",
            "Preheader F",
            "Preheader G",
            "Preheader H",
        ] {
            assert!(!html.contains(leaked), "hidden preheader `{leaked}` leaked in: {html}");
        }
        assert!(html.contains("<p>Actual visible email body</p>"), "visible body missing: {html}");
        assert!(!body.has_remote_content);
    }

    #[test]
    fn visible_content_layout_wrappers_and_details_are_preserved() {
        let body = render_html(
            r#"<div class="mj-column-per-100" style="font-size:0px;text-align:left;direction:ltr;display:inline-block;vertical-align:top;width:100%;">
                 <span style="display:none">Hidden inside wrapper</span>
                 <table>
                   <tr>
                     <td width="20" style="font-size:0;line-height:0;">&nbsp;</td>
                     <td style="font-size:0;line-height:0;"><img src="https://cdn.example/hero.png" width="600" height="200" alt="Hero"></td>
                     <td style="font-size:14px;">MJML Cell Text</td>
                   </tr>
                 </table>
               </div>
               <div style="font-size:0;">
                 <div style="display:inline-block;font-size:16px;">Inline Column</div>
               </div>
               <div style="visibility:hidden;height:40px;">Sized Placeholder</div>
               <div style="opacity:0.5;">Half Opacity</div>
               <div style="display:none;display:block;">Restored Block</div>
               <details><summary>More details</summary><p>Disclosure body</p></details>"#,
        );
        let html = body.html.unwrap();
        assert!(
            !html.contains("Hidden inside wrapper"),
            "hard-hidden child inside soft wrapper should be stripped: {html}"
        );
        assert!(html.contains("https://cdn.example/hero.png"), "hero image dropped: {html}");
        assert!(html.contains("MJML Cell Text"), "MJML cell text dropped: {html}");
        assert!(html.contains("width=\"20\""), "table gutter cell dropped: {html}");
        assert!(html.contains("Inline Column"), "inline-block column dropped: {html}");
        assert!(html.contains("Sized Placeholder"), "non-zero visibility:hidden dropped: {html}");
        assert!(html.contains("Half Opacity"), "opacity:0.5 dropped: {html}");
        assert!(html.contains("Restored Block"), "display:none overridden by display:block dropped: {html}");
        assert!(html.contains("<details>"), "details tag dropped: {html}");
        assert!(html.contains("<summary>More details</summary>"), "summary tag dropped: {html}");
        assert!(html.contains("<p>Disclosure body</p>"), "details body dropped: {html}");
        assert!(body.has_remote_content);
    }

    #[test]
    fn zero_width_preheader_spacer_floods_are_stripped_without_corrupting_text() {
        let zwnj_nbsp = "&zwnj;&nbsp;".repeat(40);
        let litmus_hack = "&#847; &zwnj; &nbsp; &#8199; &#65279; &shy; ".repeat(20);
        let unicode_flood = "\u{200B}\u{200C}\u{200D}\u{FEFF}\u{034F}\u{00AD}".repeat(10);
        let nbsp_flood = "&nbsp;".repeat(20);
        let raw_html = format!(
            r#"<div>{zwnj_nbsp}</div>
               <p>Summary{litmus_hack}</p>
               <p>Hello{zwnj_nbsp}World</p>
               <p>Zero{unicode_flood}Gap</p>
               <p>Before{nbsp_flood}After</p>
               <p>Emoji: 👨‍👩‍👧‍👦 Persian: می&#x200C;خواهم Soft: super&shy;long Unit: 10&nbsp;px</p>
               <pre>code{nbsp_flood}indent</pre>"#
        );
        let body = render_html(&raw_html);
        let html = body.html.unwrap();

        assert!(html.contains("<div></div>"), "zwnj/nbsp div flood not stripped: {html}");
        assert!(html.contains("<p>Summary</p>"), "litmus trailing flood not stripped: {html}");
        assert!(
            html.contains("<p>Hello World</p>"),
            "in-between zwnj/nbsp flood should collapse to single space: {html}"
        );
        assert!(
            html.contains("<p>ZeroGap</p>"),
            "pure zero-width flood should be stripped: {html}"
        );
        assert!(
            html.contains("<p>Before After</p>"),
            "pure nbsp flood between words should collapse to single space: {html}"
        );
        assert!(html.contains("👨‍👩‍👧‍👦"), "emoji ZWJ sequence corrupted: {html}");
        assert!(html.contains("می\u{200C}خواهم"), "Persian ZWNJ corrupted: {html}");
        assert!(html.contains("super\u{00AD}long"), "single soft hyphen corrupted: {html}");
        assert!(html.contains("10\u{00A0}px"), "normal nbsp corrupted: {html}");
        assert!(
            html.contains(&format!("<pre>code{}indent</pre>", "\u{00A0}".repeat(20))),
            "nbsp inside <pre> should be preserved: {html}"
        );
    }
}
