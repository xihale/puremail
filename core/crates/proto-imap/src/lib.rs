use std::collections::{HashMap, HashSet};
use std::sync::{Arc, LazyLock, Mutex, MutexGuard};
use std::time::Duration;

use async_imap::extensions::idle::IdleResponse;
use async_imap::imap_proto::{
    BodyContentCommon, BodyContentSinglePart, BodyStructure, ContentEncoding, MessageSection,
    NameAttribute, SectionPath,
};
use async_imap::types::{Fetch, Flag};
use futures::TryStreamExt;
use mail_model::{
    Credential, Error, Flags, MailboxRole, ParsedSearchQuery, RemoteMailbox, Result, Security,
    ServerEndpoint,
};
use tokio::io::AsyncWriteExt;
use tokio::net::TcpStream;
use tokio_rustls::client::TlsStream;
use tokio_rustls::rustls::pki_types::ServerName;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(12);
const NETWORK_TIMEOUT: Duration = Duration::from_secs(45);
const NOOP_TIMEOUT: Duration = Duration::from_secs(10);
const SLOW_UPLINK_BYTES_PER_SECOND: u64 = 32 * 1024;
const SUMMARY_HEADER_FIELDS: &str = "DATE FROM TO CC REPLY-TO SUBJECT MESSAGE-ID IN-REPLY-TO REFERENCES \
     CONTENT-TYPE CONTENT-TRANSFER-ENCODING MIME-VERSION \
     AUTHENTICATION-RESULTS ARC-AUTHENTICATION-RESULTS RECEIVED-SPF DKIM-SIGNATURE RETURN-PATH \
     LIST-UNSUBSCRIBE LIST-UNSUBSCRIBE-POST LIST-ID MAILING-LIST PRECEDENCE AUTO-SUBMITTED X-AUTO-RESPONSE-SUPPRESS \
     X-MAILER X-CSA-COMPLAINTS X-CAMPAIGN X-CAMPAIGNID X-MAILIN-CAMPAIGN X-MAILJET-CAMPAIGN \
     X-SIMPLELOGIN-ORIGINAL-FROM X-ANONADDY-ORIGINAL-SENDER";
const PREVIEW_BYTES: u32 = 2048;
const WHOLE_TEXT_PREVIEW_MAX_SIZE: u32 = 16 * 1024;
const MAX_RAW_MESSAGE_BYTES: usize = 32 * 1024 * 1024;
const MAX_BODYSTRUCTURE_DEPTH: usize = 32;
const MAX_MESSAGE_ID_BYTES: usize = 998;
const MAX_SEARCH_QUERY_BYTES: usize = 2048;
const HEADER_FETCH_BATCH_SIZE: usize = 500;

type Session = async_imap::Session<TlsStream<TcpStream>>;

struct HostFallbackSet(LazyLock<Mutex<HashSet<String>>>);

impl HostFallbackSet {
    const fn new() -> Self {
        Self(LazyLock::new(Default::default))
    }

    fn lock(&self) -> MutexGuard<'_, HashSet<String>> {
        self.0
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn contains(&self, host: &str) -> bool {
        self.lock().contains(host)
    }

    fn insert(&self, host: &str) {
        self.lock().insert(host.to_owned());
    }
}

fn is_parse_error(error: &Error) -> bool {
    matches!(
        error,
        Error::Network(message) | Error::Server(message) if message.contains("during parsing")
    )
}

static HOSTS_WITHOUT_PARTIAL_FETCH: HostFallbackSet = HostFallbackSet::new();

static HOSTS_WITHOUT_BODYSTRUCTURE: HostFallbackSet = HostFallbackSet::new();

#[derive(Debug, Clone, Copy, Default)]
pub struct Capabilities {
    pub condstore: bool,
    pub idle: bool,
    pub move_command: bool,
    pub uidplus: bool,
    pub preview: bool,
}

#[derive(Debug, Clone, Copy, Default)]
pub struct MailboxStatus {
    pub messages: u32,
    pub unseen: u32,
    pub uid_next: Option<u32>,
    pub uid_validity: Option<u32>,
    pub highest_modseq: Option<u64>,
    pub supports_pinned_keyword: bool,
}

#[derive(Debug, Clone)]
pub struct FetchedSummary {
    pub uid: u32,
    pub flags: Flags,
    pub internal_date: Option<i64>,
    pub size: u32,
    pub header: Vec<u8>,
    pub text: Vec<u8>,
    pub preview: Option<String>,
    pub has_attachment: Option<bool>,
    pub has_calendar: Option<bool>,
    pub body_parts: Option<Vec<BodyPart>>,
}

#[derive(Debug, Clone, Copy)]
pub struct FlagUpdate {
    pub uid: u32,
    pub flags: Flags,
}

pub use mail_model::BodyPart;

#[derive(Debug, Clone, PartialEq, Eq)]
struct SelectedMailbox {
    name: String,
    uid_validity: Option<u32>,
    supports_pinned_keyword: bool,
}

pub struct ImapConnection {
    session: Session,
    host: String,
    pub capabilities: Capabilities,
    selected: Option<SelectedMailbox>,
    poisoned: bool,
}

impl ImapConnection {
    pub fn is_poisoned(&self) -> bool {
        self.poisoned
    }

    pub fn selected_supports_pinned_keyword(&self) -> bool {
        self.selected
            .as_ref()
            .is_some_and(|selected| selected.supports_pinned_keyword)
    }

    pub fn selected_mailbox(&self) -> Option<&str> {
        self.selected
            .as_ref()
            .map(|selected| selected.name.as_str())
    }

    pub fn selected_uid_validity(&self) -> Option<u32> {
        self.selected
            .as_ref()
            .and_then(|selected| selected.uid_validity)
    }
}

fn should_poison(error: &async_imap::error::Error) -> bool {
    use async_imap::error::Error as ImapError;
    matches!(
        error,
        ImapError::Io(_) | ImapError::ConnectionLost | ImapError::Parse(_)
    )
}

async fn timed<T>(
    future: impl Future<Output = std::result::Result<T, async_imap::error::Error>>,
) -> Result<T> {
    timed_within(NETWORK_TIMEOUT, future).await
}

async fn timed_on<T>(
    poisoned: &mut bool,
    timeout: Duration,
    future: impl Future<Output = std::result::Result<T, async_imap::error::Error>>,
) -> Result<T> {
    if *poisoned {
        return Err(Error::Network("connection poisoned".into()));
    }
    match tokio::time::timeout(timeout, future).await {
        Ok(Ok(value)) => Ok(value),
        Ok(Err(error)) => {
            if should_poison(&error) {
                *poisoned = true;
            }
            Err(map_error(error))
        }
        Err(_) => {
            *poisoned = true;
            Err(Error::Network("timed out".into()))
        }
    }
}

fn validate_message_id(message_id: &str) -> Result<()> {
    if message_id.len() > MAX_MESSAGE_ID_BYTES
        || message_id
            .bytes()
            .any(|b| matches!(b, b'\r' | b'\n' | b'\0' | b'<' | b'>'))
    {
        return Err(Error::InvalidInput("invalid Message-ID".into()));
    }
    Ok(())
}

fn validate_mailbox_name(remote_name: &str) -> Result<()> {
    if remote_name
        .bytes()
        .any(|b| matches!(b, b'\r' | b'\n' | b'\0'))
    {
        return Err(Error::InvalidInput("invalid mailbox name".into()));
    }
    Ok(())
}

fn validate_non_empty_mailbox_name(remote_name: &str) -> Result<()> {
    validate_mailbox_name(remote_name)?;
    if remote_name.trim().is_empty() || remote_name.chars().any(char::is_control) {
        return Err(Error::InvalidInput("invalid mailbox name".into()));
    }
    Ok(())
}

/// Validates a user-provided folder leaf name before composing an IMAP mailbox path.
/// Rejects blank names, control characters, and the server's hierarchy delimiter.
pub fn validate_folder_leaf_name(leaf_name: &str, delimiter: Option<&str>) -> Result<()> {
    let trimmed = leaf_name.trim();
    if trimmed.is_empty() {
        return Err(Error::InvalidInput("folder name cannot be empty".into()));
    }
    if trimmed.chars().any(char::is_control) {
        return Err(Error::InvalidInput(
            "folder name contains control characters".into(),
        ));
    }
    let sep = delimiter.filter(|d| !d.is_empty()).unwrap_or("/");
    if trimmed.contains(sep) {
        return Err(Error::InvalidInput(format!(
            "folder name cannot contain hierarchy delimiter '{sep}'"
        )));
    }
    Ok(())
}

fn is_valid_seq_number(part: &str) -> bool {
    part == "*"
        || (!part.is_empty() && !part.starts_with('0') && part.bytes().all(|b| b.is_ascii_digit()))
}

fn validate_sequence_set(uids: &str) -> Result<()> {
    if uids.is_empty() {
        return Err(Error::InvalidInput("empty sequence set".into()));
    }
    for item in uids.split(',') {
        let valid = match item.split_once(':') {
            Some((start, end)) => is_valid_seq_number(start) && is_valid_seq_number(end),
            None => is_valid_seq_number(item),
        };
        if !valid {
            return Err(Error::InvalidInput("invalid sequence set".into()));
        }
    }
    Ok(())
}

fn validate_flag_token(flag: &str) -> Result<()> {
    let atom = flag.strip_prefix('\\').unwrap_or(flag);
    if atom.is_empty()
        || !atom.bytes().all(|b| {
            (0x21..=0x7e).contains(&b)
                && !matches!(
                    b,
                    b'(' | b')' | b'{' | b' ' | b'%' | b'*' | b'"' | b'\\' | b']'
                )
        })
    {
        return Err(Error::InvalidInput("invalid IMAP flag".into()));
    }
    Ok(())
}

fn validate_section(section: &str) -> Result<Vec<u32>> {
    if section.is_empty() {
        return Err(Error::InvalidInput("empty MIME section".into()));
    }
    let mut parts = Vec::new();
    for segment in section.split('.') {
        if segment.is_empty()
            || segment.starts_with('0')
            || !segment.bytes().all(|b| b.is_ascii_digit())
        {
            return Err(Error::InvalidInput("invalid MIME section".into()));
        }
        let number = segment
            .parse::<u32>()
            .map_err(|_| Error::InvalidInput("invalid MIME section".into()))?;
        if number == 0 {
            return Err(Error::InvalidInput("invalid MIME section".into()));
        }
        parts.push(number);
        if parts.len() > MAX_BODYSTRUCTURE_DEPTH {
            return Err(Error::InvalidInput("MIME section too deep".into()));
        }
    }
    Ok(parts)
}

fn transfer_timeout(bytes: usize) -> Duration {
    NETWORK_TIMEOUT + Duration::from_secs(bytes as u64 / SLOW_UPLINK_BYTES_PER_SECOND)
}

async fn timed_within<T>(
    timeout: Duration,
    future: impl Future<Output = std::result::Result<T, async_imap::error::Error>>,
) -> Result<T> {
    match tokio::time::timeout(timeout, future).await {
        Ok(result) => result.map_err(map_error),
        Err(_) => Err(Error::Network("timed out".into())),
    }
}

fn map_error(error: async_imap::error::Error) -> Error {
    use async_imap::error::Error as ImapError;
    match error {
        ImapError::Io(error) => Error::Network(readable(error.to_string())),
        ImapError::ConnectionLost => Error::Network("connection lost".into()),
        other => Error::Server(readable(other.to_string())),
    }
}

fn readable(message: String) -> String {
    match message.find("during parsing") {
        Some(position) => format!(
            "unreadable server response ({})",
            message[position..].chars().take(400).collect::<String>()
        ),
        None => message.chars().take(300).collect(),
    }
}

fn network(error: std::io::Error) -> Error {
    Error::Network(error.to_string())
}

pub fn xoauth2(username: &str, token: &str) -> String {
    format!("user={username}\x01auth=Bearer {token}\x01\x01")
}

pub fn oauthbearer(username: &str, endpoint: &ServerEndpoint, token: &str) -> String {
    format!(
        "n,a={username},\x01host={}\x01port={}\x01auth=Bearer {token}\x01\x01",
        endpoint.host, endpoint.port
    )
}

struct OAuthBearer {
    payload: Option<String>,
    challenge: Arc<std::sync::Mutex<Option<Vec<u8>>>>,
}

impl async_imap::Authenticator for OAuthBearer {
    type Response = Vec<u8>;

    fn process(&mut self, challenge: &[u8]) -> Vec<u8> {
        match self.payload.take() {
            Some(payload) => payload.into_bytes(),
            None => {
                *self
                    .challenge
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(challenge.to_vec());
                b"\x01".to_vec()
            }
        }
    }
}

fn oauth_configuration_in(challenge: &[u8]) -> Option<String> {
    serde_json::from_slice::<serde_json::Value>(challenge)
        .ok()?
        .get("openid-configuration")?
        .as_str()
        .map(str::to_owned)
}

async fn probe<T>(
    client: async_imap::Client<T>,
    endpoint: &ServerEndpoint,
    username: &str,
) -> Option<String>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    let challenge = Arc::new(std::sync::Mutex::new(None));
    let attempt = client.authenticate(
        "OAUTHBEARER",
        OAuthBearer {
            payload: Some(oauthbearer(username, endpoint, "invalid")),
            challenge: challenge.clone(),
        },
    );
    if let Ok(Ok(mut session)) = tokio::time::timeout(NETWORK_TIMEOUT, attempt).await {
        let _ = tokio::time::timeout(Duration::from_secs(5), session.logout()).await;
    }
    let bytes = challenge
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
        .take()?;
    oauth_configuration_in(&bytes)
}

pub async fn oauth_configuration(
    endpoint: &ServerEndpoint,
    username: &str,
) -> Result<Option<String>> {
    let client = open_client(endpoint).await?;
    Ok(probe(client, endpoint, username).await)
}

struct XOAuth2(Option<String>);

impl async_imap::Authenticator for XOAuth2 {
    type Response = String;

    fn process(&mut self, _: &[u8]) -> String {
        self.0.take().unwrap_or_default()
    }
}

async fn log_in<T>(
    client: async_imap::Client<T>,
    endpoint: &ServerEndpoint,
    username: &str,
    credential: &Credential,
) -> Result<async_imap::Session<T>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    let attempt = async {
        match credential {
            Credential::Password(password) => client.login(username, password).await,
            Credential::AccessToken(token) => {
                client
                    .authenticate("XOAUTH2", XOAuth2(Some(xoauth2(username, token))))
                    .await
            }
            Credential::OAuthBearer(token) => {
                client
                    .authenticate(
                        "OAUTHBEARER",
                        OAuthBearer {
                            payload: Some(oauthbearer(username, endpoint, token)),
                            challenge: Arc::default(),
                        },
                    )
                    .await
            }
        }
    };
    match tokio::time::timeout(NETWORK_TIMEOUT, attempt).await {
        Ok(Ok(session)) => Ok(session),
        Ok(Err((async_imap::error::Error::No(_) | async_imap::error::Error::Bad(_), _))) => {
            Err(Error::Auth)
        }
        Ok(Err((error, _))) => Err(map_error(error)),
        Err(_) => Err(Error::Network("timed out".into())),
    }
}

async fn open_client(
    endpoint: &ServerEndpoint,
) -> Result<async_imap::Client<TlsStream<TcpStream>>> {
    let stream = tokio::time::timeout(CONNECT_TIMEOUT, open_tls_stream(endpoint))
        .await
        .map_err(|_| Error::Network("connect timed out".into()))??;
    let mut client = async_imap::Client::new(stream);
    if endpoint.security == Security::Tls {
        timed_within(CONNECT_TIMEOUT, async {
            client
                .read_response()
                .await
                .map_err(async_imap::error::Error::Io)
        })
        .await?;
    }
    Ok(client)
}

pub async fn connect(
    endpoint: &ServerEndpoint,
    username: &str,
    credential: &Credential,
) -> Result<ImapConnection> {
    let client = open_client(endpoint).await?;
    let mut session = log_in(client, endpoint, username, credential).await?;
    let capabilities = timed(session.capabilities()).await?;
    let capabilities = Capabilities {
        condstore: capabilities.has_str("CONDSTORE") || capabilities.has_str("QRESYNC"),
        idle: capabilities.has_str("IDLE"),
        move_command: capabilities.has_str("MOVE"),
        uidplus: capabilities.has_str("UIDPLUS"),
        preview: capabilities.has_str("PREVIEW"),
    };
    Ok(ImapConnection {
        session,
        host: endpoint.host.clone(),
        capabilities,
        selected: None,
        poisoned: false,
    })
}

async fn open_tls_stream(endpoint: &ServerEndpoint) -> Result<TlsStream<TcpStream>> {
    let (mut tcp, via) = connect_tcp_stream(&endpoint.host, endpoint.port).await?;
    tcp.set_nodelay(true).map_err(network)?;
    if endpoint.security == Security::StartTls {
        read_line(&mut tcp).await?;
        tcp.write_all(b"a0 STARTTLS\r\n").await.map_err(network)?;
        loop {
            let line = read_line(&mut tcp).await?;
            if let Some(status) = line.strip_prefix("a0 ") {
                if !status.to_ascii_uppercase().starts_with("OK") {
                    return Err(Error::Server(format!("STARTTLS refused: {status}")));
                }
                break;
            }
        }
    }
    let server_name = ServerName::try_from(endpoint.host.clone())
        .map_err(|error| Error::InvalidInput(error.to_string()))?;
    proto_transport::tls_connector()
        .connect(server_name, tcp)
        .await
        .map_err(|error| {
            Error::Network(format!(
                "{error} [{}:{} via={via}]",
                endpoint.host, endpoint.port
            ))
        })
}

async fn connect_tcp_stream(host: &str, port: u16) -> Result<(TcpStream, String)> {
    let Some(proxy) = mail_model::http_proxy_for(host, port) else {
        let stream = TcpStream::connect((host, port)).await.map_err(network)?;
        return Ok((stream, "direct".into()));
    };
    let mut stream = match TcpStream::connect((proxy.host.as_str(), proxy.port)).await {
        Ok(stream) => stream,
        Err(error) if error.kind() == std::io::ErrorKind::ConnectionRefused => {
            let stream = TcpStream::connect((host, port)).await.map_err(network)?;
            return Ok((stream, "direct-fallback".into()));
        }
        Err(error) => return Err(network(error)),
    };
    proto_transport::http_connect_tunnel(&mut stream, host, port).await?;
    Ok((stream, format!("proxy({}:{})", proxy.host, proxy.port)))
}

async fn read_line(tcp: &mut TcpStream) -> Result<String> {
    let line = proto_transport::read_until_delimiter(tcp, b"\r\n", 8192, || {
        Error::Server("response line too long".into())
    })
    .await?;
    Ok(String::from_utf8_lossy(&line).trim_end().to_owned())
}

pub fn uid_set(uids: &[u32]) -> String {
    use std::fmt::Write;
    if uids.is_empty() {
        return String::new();
    }
    let mut sorted = uids.to_vec();
    sorted.sort_unstable();
    sorted.dedup();
    let mut out = String::with_capacity(sorted.len().min(64) * 6);
    let mut index = 0;
    while index < sorted.len() {
        if !out.is_empty() {
            out.push(',');
        }
        let start = sorted[index];
        let mut end = start;
        while index + 1 < sorted.len() && sorted[index + 1] == end + 1 {
            index += 1;
            end = sorted[index];
        }
        if start == end {
            let _ = write!(out, "{start}");
        } else {
            let _ = write!(out, "{start}:{end}");
        }
        index += 1;
    }
    out
}

fn flags_of(fetch: &Fetch) -> Flags {
    flags_from(fetch.flags())
}

fn flags_from<'a>(names: impl Iterator<Item = Flag<'a>>) -> Flags {
    let mut flags = Flags::default();
    for flag in names {
        match flag {
            Flag::Seen => flags.seen = true,
            Flag::Flagged => flags.flagged = true,
            Flag::Answered => flags.answered = true,
            Flag::Draft => flags.draft = true,
            Flag::Deleted => flags.deleted = true,
            Flag::Custom(name) if name.eq_ignore_ascii_case("$Pinned") => flags.pinned = true,
            _ => {}
        }
    }
    flags
}

pub fn permanent_flags_support_pinned<'a>(flags: impl IntoIterator<Item = &'a Flag<'a>>) -> bool {
    flags.into_iter().any(|flag| match flag {
        Flag::MayCreate => true,
        Flag::Custom(name) => name.eq_ignore_ascii_case("$Pinned"),
        _ => false,
    })
}

fn declared_role(attributes: &[NameAttribute]) -> Option<MailboxRole> {
    attributes.iter().find_map(|attribute| match attribute {
        NameAttribute::Sent => Some(MailboxRole::Sent),
        NameAttribute::Drafts => Some(MailboxRole::Drafts),
        NameAttribute::Trash => Some(MailboxRole::Trash),
        NameAttribute::Junk => Some(MailboxRole::Junk),
        NameAttribute::Archive => Some(MailboxRole::Archive),
        NameAttribute::All => Some(MailboxRole::All),
        NameAttribute::Flagged => Some(MailboxRole::Flagged),
        _ => None,
    })
}

fn keep_one_mailbox_per_role(mailboxes: &mut [RemoteMailbox], declared: &[bool]) {
    let mut best: std::collections::HashMap<MailboxRole, usize> = Default::default();
    for (index, mailbox) in mailboxes.iter().enumerate() {
        let Some(role) = mailbox.role else { continue };
        let rank = |position: usize| (!declared[position], mailboxes[position].depth);
        if best
            .get(&role)
            .is_none_or(|&current| rank(index) < rank(current))
        {
            best.insert(role, index);
        }
    }
    for (index, mailbox) in mailboxes.iter_mut().enumerate() {
        if mailbox
            .role
            .is_some_and(|role| best.get(&role) != Some(&index))
        {
            mailbox.role = None;
        }
    }
}

/// Encodes a Unicode mailbox name (or leaf segment) into IMAP modified UTF-7 (RFC 3501 §5.1.3).
pub fn encode_utf7_imap(input: &str) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+,";

    let mut out = String::with_capacity(input.len());
    let mut non_ascii: Vec<u16> = Vec::new();

    let flush_non_ascii = |buf: &mut Vec<u16>, out: &mut String| {
        if buf.is_empty() {
            return;
        }
        out.push('&');
        let mut bit_buf: u32 = 0;
        let mut bit_count: u8 = 0;
        for &unit in buf.iter() {
            for byte in unit.to_be_bytes() {
                bit_buf = (bit_buf << 8) | u32::from(byte);
                bit_count += 8;
                while bit_count >= 6 {
                    bit_count -= 6;
                    let idx = ((bit_buf >> bit_count) & 0x3f) as usize;
                    out.push(TABLE[idx] as char);
                }
            }
        }
        if bit_count > 0 {
            let idx = ((bit_buf << (6 - bit_count)) & 0x3f) as usize;
            out.push(TABLE[idx] as char);
        }
        out.push('-');
        buf.clear();
    };

    for ch in input.chars() {
        let code = ch as u32;
        if (0x20..=0x7e).contains(&code) {
            flush_non_ascii(&mut non_ascii, &mut out);
            if ch == '&' {
                out.push_str("&-");
            } else {
                out.push(ch);
            }
        } else {
            let mut units = [0u16; 2];
            non_ascii.extend_from_slice(ch.encode_utf16(&mut units));
        }
    }
    flush_non_ascii(&mut non_ascii, &mut out);
    out
}

/// Decodes an IMAP modified UTF-7 mailbox name (RFC 3501 §5.1.3) without pulling in `regex`.
fn decode_utf7_imap(input: &str) -> String {
    if !input.contains('&') {
        return input.to_owned();
    }
    let mut out = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(amp) = rest.find('&') {
        out.push_str(&rest[..amp]);
        let after_amp = &rest[amp + 1..];
        let Some(dash) = after_amp.find('-') else {
            out.push('&');
            out.push_str(after_amp);
            return out;
        };
        if dash == 0 {
            out.push('&');
        } else {
            let encoded = &after_amp[..dash];
            if let Some(decoded) = decode_modified_utf7_block(encoded) {
                out.push_str(&decoded);
            } else {
                out.push('&');
                out.push_str(encoded);
                out.push('-');
            }
        }
        rest = &after_amp[dash + 1..];
    }
    out.push_str(rest);
    out
}

fn decode_modified_utf7_block(encoded: &str) -> Option<String> {
    let mut bits: u32 = 0;
    let mut bit_count: u8 = 0;
    let mut bytes = Vec::with_capacity((encoded.len() * 3) / 4);
    for b in encoded.bytes() {
        let val = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b',' => 63,
            _ => return None,
        };
        bits = (bits << 6) | u32::from(val);
        bit_count += 6;
        if bit_count >= 8 {
            bit_count -= 8;
            bytes.push(((bits >> bit_count) & 0xff) as u8);
        }
    }
    // RFC 3501 §5.1.3 allows up to 4 zero padding bits at the end of a block.
    if bit_count >= 6 || (bits & ((1u32 << bit_count) - 1)) != 0 || bytes.len() % 2 != 0 {
        return None;
    }
    let units = bytes
        .as_chunks::<2>()
        .0
        .iter()
        .map(|chunk| u16::from_be_bytes(*chunk));
    Some(
        char::decode_utf16(units)
            .map(|res| res.unwrap_or(char::REPLACEMENT_CHARACTER))
            .collect(),
    )
}

fn role_of(remote_name: &str, attributes: &[NameAttribute]) -> Option<MailboxRole> {
    if let Some(role) = declared_role(attributes) {
        return Some(role);
    }
    if remote_name.eq_ignore_ascii_case("INBOX") {
        return Some(MailboxRole::Inbox);
    }
    let leaf = remote_name.rsplit(['/', '.']).next().unwrap_or(remote_name);
    let decoded = decode_utf7_imap(leaf).to_lowercase();
    match decoded.as_str() {
        "sent"
        | "sent items"
        | "sent messages"
        | "sent mail"
        | "envoyés"
        | "éléments envoyés"
        | "messages envoyés" => Some(MailboxRole::Sent),
        "drafts" | "draft" | "brouillons" => Some(MailboxRole::Drafts),
        "trash"
        | "deleted items"
        | "deleted messages"
        | "bin"
        | "corbeille"
        | "éléments supprimés" => Some(MailboxRole::Trash),
        "junk" | "spam" | "junk e-mail" | "courrier indésirable" | "indésirables" => {
            Some(MailboxRole::Junk)
        }
        "archive" | "archives" | "归档" | "已归档" => Some(MailboxRole::Archive),
        _ => None,
    }
}

impl ImapConnection {
    pub async fn list_mailboxes(&mut self) -> Result<Vec<RemoteMailbox>> {
        let names: Vec<_> = timed_on(&mut self.poisoned, NETWORK_TIMEOUT, async {
            self.session
                .list(Some(""), Some("*"))
                .await?
                .try_collect()
                .await
        })
        .await?;
        if names.is_empty() {
            self.poisoned = true;
            return Err(Error::Network("LIST returned no mailboxes".into()));
        }
        let listed: Vec<_> = names
            .iter()
            .filter(|name| {
                !name.attributes().iter().any(|attribute| {
                    matches!(attribute, NameAttribute::Extension(value) if value.eq_ignore_ascii_case("\\NonExistent"))
                })
            })
            .collect();
        let declared: Vec<bool> = listed
            .iter()
            .map(|name| declared_role(name.attributes()).is_some())
            .collect();
        let mut mailboxes: Vec<RemoteMailbox> = listed
            .into_iter()
            .map(|name| {
                let remote_name = name.name().to_owned();
                let delimiter = name.delimiter().unwrap_or("/");
                let segments: Vec<&str> = remote_name.split(delimiter).collect();
                RemoteMailbox {
                    name: decode_utf7_imap(segments.last().copied().unwrap_or_default()),
                    depth: segments.len().saturating_sub(1) as u32,
                    role: role_of(&remote_name, name.attributes()),
                    selectable: !name
                        .attributes()
                        .iter()
                        .any(|attribute| matches!(attribute, NameAttribute::NoSelect)),
                    remote_name,
                }
            })
            .collect();
        keep_one_mailbox_per_role(&mut mailboxes, &declared);
        Ok(mailboxes)
    }

    pub async fn status(&mut self, remote_name: &str) -> Result<MailboxStatus> {
        let items = if self.capabilities.condstore {
            "(MESSAGES UNSEEN UIDNEXT UIDVALIDITY HIGHESTMODSEQ)"
        } else {
            "(MESSAGES UNSEEN UIDNEXT UIDVALIDITY)"
        };
        let selected = self.selected_mailbox() == Some(remote_name);
        let mailbox = status_complete(
            &mut self.session,
            &mut self.poisoned,
            remote_name,
            items,
            selected,
        )
        .await?;
        if mailbox.uid_validity.is_none() {
            // Some servers (e.g. Tencent Exmail) omit UIDVALIDITY in STATUS for empty/special folders.
            return self.select(remote_name).await;
        }
        Ok(MailboxStatus {
            messages: mailbox.exists,
            unseen: mailbox.unseen.unwrap_or_default(),
            uid_next: mailbox.uid_next,
            uid_validity: mailbox.uid_validity,
            highest_modseq: mailbox.highest_modseq,
            supports_pinned_keyword: false,
        })
    }

    pub async fn select(&mut self, remote_name: &str) -> Result<MailboxStatus> {
        select_on_session(
            &mut self.session,
            &mut self.poisoned,
            &mut self.selected,
            remote_name,
            self.capabilities.condstore,
        )
        .await
    }

    pub async fn ensure_selected(&mut self, remote_name: &str) -> Result<()> {
        ensure_selected_on_session(
            &mut self.session,
            &mut self.poisoned,
            &mut self.selected,
            remote_name,
            self.capabilities.condstore,
        )
        .await
    }

    pub async fn noop(&mut self) -> Result<()> {
        timed_on(&mut self.poisoned, NOOP_TIMEOUT, self.session.noop()).await
    }

    pub async fn internal_date(&mut self, sequence: u32) -> Result<Option<i64>> {
        let fetches: Vec<Fetch> = timed_on(&mut self.poisoned, NETWORK_TIMEOUT, async {
            self.session
                .fetch(sequence.to_string(), "(INTERNALDATE)")
                .await?
                .try_collect()
                .await
        })
        .await?;
        Ok(fetches
            .iter()
            .find_map(|fetch| fetch.internal_date())
            .map(|date| date.timestamp_millis()))
    }

    pub async fn search_message_ids(&mut self, message_ids: &[&str]) -> Result<Vec<u32>> {
        let queries = build_message_id_search_queries(message_ids, MAX_SEARCH_QUERY_BYTES)?;
        let mut all_uids = HashSet::new();
        for query in queries {
            let uids = search_complete(&mut self.session, &mut self.poisoned, query).await?;
            all_uids.extend(uids);
        }
        Ok(all_uids.into_iter().collect())
    }

    pub async fn fetch_message_id_headers(&mut self, uids: &[u32]) -> Result<Vec<(u32, Vec<u8>)>> {
        fetch_message_id_headers_on_session(&mut self.session, &mut self.poisoned, uids).await
    }

    pub async fn search_since(&mut self, since_millis: i64) -> Result<Vec<u32>> {
        let date = chrono::DateTime::from_timestamp_millis(since_millis)
            .unwrap_or_default()
            .format("%d-%b-%Y");
        let uids = search_complete(
            &mut self.session,
            &mut self.poisoned,
            format!("SINCE {date}"),
        )
        .await?;
        Ok(uids.into_iter().collect())
    }

    pub async fn search_all(&mut self) -> Result<Vec<u32>> {
        let uids = search_complete(&mut self.session, &mut self.poisoned, "ALL".to_owned()).await?;
        Ok(uids.into_iter().collect())
    }

    pub async fn search_unseen(&mut self) -> Result<Vec<u32>> {
        let uids = search_complete(
            &mut self.session,
            &mut self.poisoned,
            "UNSEEN UNDELETED".to_owned(),
        )
        .await?;
        Ok(uids.into_iter().collect())
    }

    pub async fn search_messages(&mut self, query: &ParsedSearchQuery) -> Result<Vec<u32>> {
        let Some(primary) = build_imap_search_query(query, ImapSearchMode::Full) else {
            return Ok(Vec::new());
        };
        match search_complete(&mut self.session, &mut self.poisoned, primary.clone()).await {
            Ok(uids) => Ok(uids.into_iter().collect()),
            Err(error @ Error::Server(_)) => {
                let Some(fallback) =
                    build_imap_search_query(query, ImapSearchMode::AsciiHeaderFallback)
                else {
                    return Err(error);
                };
                if fallback == primary {
                    return Err(error);
                }
                let uids = search_complete(&mut self.session, &mut self.poisoned, fallback).await?;
                Ok(uids.into_iter().collect())
            }
            Err(error) => Err(error),
        }
    }

    pub async fn fetch_summaries(&mut self, uids: &[u32]) -> Result<Vec<FetchedSummary>> {
        let include_bodystructure = !HOSTS_WITHOUT_BODYSTRUCTURE.contains(&self.host);
        if self.capabilities.preview {
            return match timed_on(
                &mut self.poisoned,
                NETWORK_TIMEOUT,
                fetch_summaries_with_preview(&mut self.session, uids, include_bodystructure),
            )
            .await
            {
                Err(error) if include_bodystructure && is_parse_error(&error) => {
                    HOSTS_WITHOUT_BODYSTRUCTURE.insert(&self.host);
                    Err(error)
                }
                result => result,
            };
        }
        let partial_fetch = !HOSTS_WITHOUT_PARTIAL_FETCH.contains(&self.host);
        let bodystructure = if include_bodystructure {
            " BODYSTRUCTURE"
        } else {
            ""
        };
        let preview = if partial_fetch {
            format!(" BODY.PEEK[TEXT]<0.{PREVIEW_BYTES}>")
        } else {
            String::new()
        };
        let query = format!(
            "(UID FLAGS INTERNALDATE RFC822.SIZE{bodystructure} BODY.PEEK[HEADER.FIELDS ({SUMMARY_HEADER_FIELDS})]{preview})"
        );
        let set = uid_set(uids);
        let fetches: Vec<Fetch> = match timed_on(&mut self.poisoned, NETWORK_TIMEOUT, async {
            self.session
                .uid_fetch(&set, &query)
                .await?
                .try_collect()
                .await
        })
        .await
        {
            Err(error) if partial_fetch && is_parse_error(&error) => {
                HOSTS_WITHOUT_PARTIAL_FETCH.insert(&self.host);
                return Err(error);
            }
            Err(error) if include_bodystructure && is_parse_error(&error) => {
                HOSTS_WITHOUT_BODYSTRUCTURE.insert(&self.host);
                return Err(error);
            }
            result => result?,
        };
        let mut summaries: Vec<FetchedSummary> = fetches
            .iter()
            .filter_map(|fetch| {
                Some(FetchedSummary {
                    uid: fetch.uid?,
                    flags: flags_of(fetch),
                    internal_date: fetch.internal_date().map(|date| date.timestamp_millis()),
                    size: fetch.size.unwrap_or_default(),
                    header: fetch.header().unwrap_or_default().to_vec(),
                    text: fetch.text().unwrap_or_default().to_vec(),
                    preview: None,
                    has_attachment: fetch.bodystructure().map(body_structure_has_attachment),
                    has_calendar: fetch.bodystructure().map(body_structure_has_calendar),
                    body_parts: fetch.bodystructure().and_then(body_structure_parts),
                })
            })
            .collect();
        if !partial_fetch {
            self.fetch_whole_texts(&mut summaries).await?;
        }
        Ok(summaries)
    }

    pub async fn fetch_has_attachments(&mut self, uids: &[u32]) -> Result<Vec<(u32, bool)>> {
        if uids.is_empty() || HOSTS_WITHOUT_BODYSTRUCTURE.contains(&self.host) {
            return Ok(Vec::new());
        }
        let set = uid_set(uids);
        let fetches: Vec<Fetch> = match timed_on(&mut self.poisoned, NETWORK_TIMEOUT, async {
            self.session
                .uid_fetch(&set, "(UID BODYSTRUCTURE)")
                .await?
                .try_collect()
                .await
        })
        .await
        {
            Err(error) if is_parse_error(&error) => {
                HOSTS_WITHOUT_BODYSTRUCTURE.insert(&self.host);
                return Err(error);
            }
            result => result?,
        };
        Ok(fetches
            .iter()
            .filter_map(|fetch| {
                let uid = fetch.uid?;
                let structure = fetch.bodystructure()?;
                Some((uid, body_structure_has_attachment(structure)))
            })
            .collect())
    }

    async fn fetch_whole_texts(&mut self, summaries: &mut [FetchedSummary]) -> Result<()> {
        fetch_whole_texts_with_mode(
            &mut self.session,
            &mut self.poisoned,
            summaries,
            WHOLE_TEXT_PREVIEW_MAX_SIZE as usize,
            false,
        )
        .await
    }

    pub async fn fetch_flags(
        &mut self,
        uids: &str,
        changed_since: Option<u64>,
    ) -> Result<Vec<FlagUpdate>> {
        validate_sequence_set(uids)?;
        let query = match changed_since {
            Some(modseq) => format!("(UID FLAGS) (CHANGEDSINCE {modseq})"),
            None => "(UID FLAGS)".to_owned(),
        };
        let fetches: Vec<Fetch> = timed_on(&mut self.poisoned, NETWORK_TIMEOUT, async {
            self.session
                .uid_fetch(uids, &query)
                .await?
                .try_collect()
                .await
        })
        .await?;
        Ok(fetches
            .iter()
            .filter_map(|fetch| {
                Some(FlagUpdate {
                    uid: fetch.uid?,
                    flags: flags_of(fetch),
                })
            })
            .collect())
    }

    pub async fn fetch_raw(&mut self, uid: u32) -> Result<Vec<u8>> {
        self.fetch_raw_with_timeout(uid, NETWORK_TIMEOUT).await
    }

    pub async fn fetch_raw_with_timeout(&mut self, uid: u32, timeout: Duration) -> Result<Vec<u8>> {
        let partial_fetch = !HOSTS_WITHOUT_PARTIAL_FETCH.contains(&self.host);
        match fetch_raw_with_mode(
            &mut self.session,
            &mut self.poisoned,
            uid,
            MAX_RAW_MESSAGE_BYTES,
            timeout,
            partial_fetch,
        )
        .await
        {
            Err(error) if partial_fetch && is_parse_error(&error) => {
                HOSTS_WITHOUT_PARTIAL_FETCH.insert(&self.host);
                Err(error)
            }
            result => result,
        }
    }

    pub async fn fetch_body_structure(&mut self, uid: u32) -> Result<Option<Vec<BodyPart>>> {
        self.fetch_body_structure_with_timeout(uid, NETWORK_TIMEOUT)
            .await
    }

    pub async fn fetch_body_structure_with_timeout(
        &mut self,
        uid: u32,
        timeout: Duration,
    ) -> Result<Option<Vec<BodyPart>>> {
        if HOSTS_WITHOUT_BODYSTRUCTURE.contains(&self.host) {
            return Ok(None);
        }
        match fetch_body_structure_on_session(&mut self.session, &mut self.poisoned, uid, timeout)
            .await
        {
            Err(error) if is_parse_error(&error) => {
                HOSTS_WITHOUT_BODYSTRUCTURE.insert(&self.host);
                Err(error)
            }
            result => result,
        }
    }

    pub async fn fetch_section(&mut self, uid: u32, section: &str) -> Result<Vec<u8>> {
        self.fetch_section_with_timeout(uid, section, NETWORK_TIMEOUT)
            .await
    }

    pub async fn fetch_section_with_timeout(
        &mut self,
        uid: u32,
        section: &str,
        timeout: Duration,
    ) -> Result<Vec<u8>> {
        let partial_fetch = !HOSTS_WITHOUT_PARTIAL_FETCH.contains(&self.host);
        match fetch_section_with_mode(
            &mut self.session,
            &mut self.poisoned,
            uid,
            section,
            MAX_RAW_MESSAGE_BYTES,
            timeout,
            partial_fetch,
        )
        .await
        {
            Err(error) if partial_fetch && is_parse_error(&error) => {
                HOSTS_WITHOUT_PARTIAL_FETCH.insert(&self.host);
                Err(error)
            }
            result => result,
        }
    }

    pub async fn fetch_sections(
        &mut self,
        uid: u32,
        sections: &[&str],
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        self.fetch_sections_with_timeout(uid, sections, NETWORK_TIMEOUT)
            .await
    }

    pub async fn fetch_sections_with_timeout(
        &mut self,
        uid: u32,
        sections: &[&str],
        timeout: Duration,
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        let partial_fetch = !HOSTS_WITHOUT_PARTIAL_FETCH.contains(&self.host);
        match fetch_sections_with_mode(
            &mut self.session,
            &mut self.poisoned,
            uid,
            sections,
            MAX_RAW_MESSAGE_BYTES,
            timeout,
            partial_fetch,
        )
        .await
        {
            Err(error) if partial_fetch && is_parse_error(&error) => {
                HOSTS_WITHOUT_PARTIAL_FETCH.insert(&self.host);
                Err(error)
            }
            result => result,
        }
    }

    pub async fn store_flags(&mut self, uids: &[u32], add: bool, flags: &[&str]) -> Result<()> {
        for flag in flags {
            validate_flag_token(flag)?;
        }
        if flags.is_empty() || uids.is_empty() {
            return Ok(());
        }
        let command = format!(
            "{}FLAGS.SILENT ({})",
            if add { "+" } else { "-" },
            flags.join(" ")
        );
        let set = uid_set(uids);
        timed_on(&mut self.poisoned, NETWORK_TIMEOUT, async {
            self.session
                .uid_store(&set, &command)
                .await?
                .try_collect::<Vec<_>>()
                .await
        })
        .await?;
        Ok(())
    }

    pub async fn move_messages(&mut self, uids: &[u32], target: &str) -> Result<()> {
        if uids.is_empty() {
            return Ok(());
        }
        let set = uid_set(uids);
        if self.capabilities.move_command {
            return timed_on(
                &mut self.poisoned,
                NETWORK_TIMEOUT,
                self.session.uid_mv(&set, target),
            )
            .await;
        }
        timed_on(
            &mut self.poisoned,
            NETWORK_TIMEOUT,
            self.session.uid_copy(&set, target),
        )
        .await?;
        self.delete_messages(uids).await
    }

    pub async fn delete_messages(&mut self, uids: &[u32]) -> Result<()> {
        delete_messages_on_session(
            &mut self.session,
            &mut self.poisoned,
            &self.capabilities,
            uids,
        )
        .await
    }

    pub async fn hierarchy_delimiter(&mut self) -> Result<String> {
        let names: Vec<_> = timed_on(&mut self.poisoned, NETWORK_TIMEOUT, async {
            self.session
                .list(Some(""), Some(""))
                .await?
                .try_collect()
                .await
        })
        .await?;
        let delimiter = names
            .iter()
            .find_map(|name| name.delimiter().filter(|d| !d.is_empty()))
            .unwrap_or("/");
        Ok(delimiter.to_owned())
    }

    pub async fn purge_mailbox(&mut self) -> Result<()> {
        purge_mailbox_on_session(&mut self.session, &mut self.poisoned).await
    }

    pub async fn create_mailbox(&mut self, remote_name: &str) -> Result<()> {
        validate_non_empty_mailbox_name(remote_name)?;
        timed_on(
            &mut self.poisoned,
            NETWORK_TIMEOUT,
            self.session.create(remote_name),
        )
        .await
    }

    pub async fn rename_mailbox(
        &mut self,
        from_remote_name: &str,
        to_remote_name: &str,
    ) -> Result<()> {
        rename_mailbox_on_session(
            &mut self.session,
            &mut self.poisoned,
            &mut self.selected,
            from_remote_name,
            to_remote_name,
        )
        .await
    }

    pub async fn delete_mailbox(&mut self, remote_name: &str) -> Result<()> {
        delete_mailbox_on_session(
            &mut self.session,
            &mut self.poisoned,
            &mut self.selected,
            remote_name,
            self.capabilities.condstore,
        )
        .await
    }

    pub async fn append(&mut self, remote_name: &str, raw: &[u8]) -> Result<()> {
        validate_mailbox_name(remote_name)?;
        timed_on(
            &mut self.poisoned,
            transfer_timeout(raw.len()),
            append_flagged(&mut self.session, remote_name, "\\Seen", raw),
        )
        .await
    }

    pub async fn append_draft(&mut self, remote_name: &str, raw: &[u8]) -> Result<()> {
        validate_mailbox_name(remote_name)?;
        timed_on(
            &mut self.poisoned,
            transfer_timeout(raw.len()),
            append_flagged(&mut self.session, remote_name, "\\Seen \\Draft", raw),
        )
        .await
    }

    pub async fn wait_for_changes(
        mut self,
        remote_name: &str,
        timeout: Duration,
        refresh: impl Future<Output = ()>,
    ) -> Result<(ImapConnection, bool)> {
        self.ensure_selected(remote_name).await?;
        let ImapConnection {
            session,
            host,
            capabilities,
            selected,
            mut poisoned,
        } = self;
        let mut idle = session.idle();
        timed_on(&mut poisoned, NETWORK_TIMEOUT, idle.init()).await?;
        let response = {
            let (wait, stop) = idle.wait_with_timeout(timeout);
            let mut stop = Some(stop);
            tokio::pin!(wait);
            tokio::pin!(refresh);
            loop {
                tokio::select! {
                    response = &mut wait => break response,
                    () = &mut refresh, if stop.is_some() => stop = None,
                }
            }
        };
        let changed = matches!(response.map_err(map_error)?, IdleResponse::NewData(_));
        let session = timed_on(&mut poisoned, NETWORK_TIMEOUT, idle.done()).await?;
        Ok((
            ImapConnection {
                session,
                host,
                capabilities,
                selected,
                poisoned,
            },
            changed,
        ))
    }

    pub async fn logout(mut self) {
        if self.poisoned {
            return;
        }
        let _ = tokio::time::timeout(Duration::from_secs(5), self.session.logout()).await;
    }
}

fn complete(
    mailbox: async_imap::types::Mailbox,
    context: &str,
) -> Result<async_imap::types::Mailbox> {
    match mailbox.uid_validity {
        Some(_) => Ok(mailbox),
        None => Err(Error::Network(format!("missing UIDVALIDITY in {context}"))),
    }
}

async fn select_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    selected: &mut Option<SelectedMailbox>,
    remote_name: &str,
    condstore: bool,
) -> Result<MailboxStatus>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    // RFC 3501: a failed SELECT leaves the connection in the authenticated (unselected) state.
    *selected = None;
    let mailbox = select_complete(session, poisoned, remote_name, condstore).await?;
    let supports_pinned_keyword = permanent_flags_support_pinned(&mailbox.permanent_flags);
    *selected = Some(SelectedMailbox {
        name: remote_name.to_owned(),
        uid_validity: mailbox.uid_validity,
        supports_pinned_keyword,
    });
    Ok(MailboxStatus {
        messages: mailbox.exists,
        unseen: mailbox.unseen.unwrap_or_default(),
        uid_next: mailbox.uid_next,
        uid_validity: mailbox.uid_validity,
        highest_modseq: mailbox.highest_modseq,
        supports_pinned_keyword,
    })
}

async fn ensure_selected_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    selected: &mut Option<SelectedMailbox>,
    remote_name: &str,
    condstore: bool,
) -> Result<()>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    if selected.as_ref().map(|item| item.name.as_str()) != Some(remote_name) {
        select_on_session(session, poisoned, selected, remote_name, condstore).await?;
    }
    Ok(())
}

async fn rename_mailbox_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    selected: &mut Option<SelectedMailbox>,
    from_remote_name: &str,
    to_remote_name: &str,
) -> Result<()>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    validate_non_empty_mailbox_name(from_remote_name)?;
    validate_non_empty_mailbox_name(to_remote_name)?;
    timed_on(
        poisoned,
        NETWORK_TIMEOUT,
        session.rename(from_remote_name, to_remote_name),
    )
    .await?;
    if selected.as_ref().map(|item| item.name.as_str()) == Some(from_remote_name) {
        *selected = None;
    }
    Ok(())
}

async fn delete_mailbox_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    selected: &mut Option<SelectedMailbox>,
    remote_name: &str,
    condstore: bool,
) -> Result<()>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    validate_non_empty_mailbox_name(remote_name)?;
    if selected.as_ref().map(|item| item.name.as_str()) == Some(remote_name) {
        let _ = select_on_session(session, poisoned, selected, "INBOX", condstore).await;
    }
    timed_on(poisoned, NETWORK_TIMEOUT, session.delete(remote_name)).await?;
    if selected.as_ref().map(|item| item.name.as_str()) == Some(remote_name) {
        *selected = None;
    }
    Ok(())
}

async fn select_complete<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    remote_name: &str,
    condstore: bool,
) -> Result<async_imap::types::Mailbox>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    let mailbox = if condstore {
        timed_on(
            poisoned,
            NETWORK_TIMEOUT,
            session.select_condstore(remote_name),
        )
        .await?
    } else {
        timed_on(poisoned, NETWORK_TIMEOUT, session.select(remote_name)).await?
    };
    complete(mailbox, &format!("SELECT {remote_name}")).inspect_err(|_| *poisoned = true)
}

async fn status_complete<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    remote_name: &str,
    items: &str,
    selected: bool,
) -> Result<async_imap::types::Mailbox>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    if selected {
        timed_on(poisoned, NOOP_TIMEOUT, session.noop()).await?;
    }
    timed_on(
        poisoned,
        NETWORK_TIMEOUT,
        session.status(remote_name, items),
    )
    .await
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImapSearchMode {
    Full,
    AsciiHeaderFallback,
}

fn format_imap_quoted(value: &str, ascii_only: bool) -> Option<(String, bool)> {
    let cleaned: String = value
        .chars()
        .filter(|ch| {
            if *ch == '\r' || *ch == '\n' || *ch == '\0' {
                return false;
            }
            if ascii_only {
                ch.is_ascii() && !ch.is_ascii_control()
            } else {
                !ch.is_control()
            }
        })
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        return None;
    }
    let has_non_ascii = !trimmed.is_ascii();
    let escaped = trimmed.replace('\\', "\\\\").replace('"', "\\\"");
    Some((format!("\"{escaped}\""), has_non_ascii))
}

pub fn build_imap_search_query(query: &ParsedSearchQuery, mode: ImapSearchMode) -> Option<String> {
    if query.is_empty() {
        return None;
    }
    let ascii_only = mode == ImapSearchMode::AsciiHeaderFallback;
    let mut parts = vec!["UNDELETED".to_owned()];
    let mut needs_utf8 = false;
    let mut has_criterion = false;

    for sender in &query.from {
        if let Some((quoted, non_ascii)) = format_imap_quoted(sender, ascii_only) {
            needs_utf8 |= non_ascii;
            has_criterion = true;
            parts.push(format!("FROM {quoted}"));
        }
    }
    for recipient in &query.to {
        if let Some((quoted, non_ascii)) = format_imap_quoted(recipient, ascii_only) {
            needs_utf8 |= non_ascii;
            has_criterion = true;
            parts.push(format!("TO {quoted}"));
        }
    }
    if let Some(unread) = query.is_unread {
        has_criterion = true;
        parts.push(if unread { "UNSEEN" } else { "SEEN" }.to_owned());
    }
    if query.is_starred {
        has_criterion = true;
        parts.push("FLAGGED".to_owned());
    }
    if let Some(after) = query.after {
        has_criterion = true;
        parts.push(format!("SINCE {}", after.to_imap_date()));
    }
    if let Some(before) = query.before {
        has_criterion = true;
        parts.push(format!("BEFORE {}", before.to_imap_date()));
    }
    for term in &query.terms {
        if let Some((quoted, non_ascii)) = format_imap_quoted(term, ascii_only) {
            needs_utf8 |= non_ascii;
            has_criterion = true;
            match mode {
                ImapSearchMode::Full => parts.push(format!("TEXT {quoted}")),
                ImapSearchMode::AsciiHeaderFallback => {
                    parts.push(format!("OR SUBJECT {quoted} FROM {quoted}"));
                }
            }
        }
    }

    if !has_criterion && !query.has_attachment {
        return None;
    }

    let criteria = parts.join(" ");
    if !ascii_only && needs_utf8 {
        Some(format!("CHARSET UTF-8 {criteria}"))
    } else {
        Some(criteria)
    }
}

fn message_id_search_term(message_id: &str) -> Result<String> {
    validate_message_id(message_id)?;
    let quoted = message_id.replace('\\', "\\\\").replace('"', "\\\"");
    Ok(format!("HEADER Message-ID \"<{quoted}>\""))
}

fn join_or_terms(terms: &[String]) -> String {
    match terms {
        [] => String::new(),
        [only] => only.clone(),
        _ => {
            let total = terms.iter().map(String::len).sum::<usize>() + 4 * (terms.len() - 1);
            let mut query = String::with_capacity(total);
            for (index, term) in terms.iter().enumerate() {
                if index + 1 < terms.len() {
                    query.push_str("OR ");
                    query.push_str(term);
                    query.push(' ');
                } else {
                    query.push_str(term);
                }
            }
            query
        }
    }
}

fn build_message_id_search_queries(
    message_ids: &[&str],
    max_query_bytes: usize,
) -> Result<Vec<String>> {
    let mut seen = HashSet::with_capacity(message_ids.len());
    let mut terms = Vec::with_capacity(message_ids.len());
    for &message_id in message_ids {
        let term = message_id_search_term(message_id)?;
        if seen.insert(message_id) {
            terms.push(term);
        }
    }
    if terms.is_empty() {
        return Ok(Vec::new());
    }
    let mut queries = Vec::new();
    let mut chunk: Vec<String> = Vec::new();
    let mut chunk_len: usize = 0;
    for term in terms {
        let additional = if chunk.is_empty() {
            term.len()
        } else {
            4 + term.len()
        };
        if !chunk.is_empty() && chunk_len + additional > max_query_bytes {
            queries.push(join_or_terms(&chunk));
            chunk.clear();
            chunk_len = 0;
        }
        chunk_len += if chunk.is_empty() {
            term.len()
        } else {
            4 + term.len()
        };
        chunk.push(term);
    }
    if !chunk.is_empty() {
        queries.push(join_or_terms(&chunk));
    }
    Ok(queries)
}

async fn search_complete<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    query: String,
) -> Result<std::collections::HashSet<u32>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    timed_on(poisoned, NETWORK_TIMEOUT, async {
        use async_imap::error::Error as ImapError;
        use async_imap::imap_proto::{MailboxDatum, Response, Status};

        let tag = session.run_command(format!("UID SEARCH {query}")).await?;
        let mut uids = HashSet::new();
        loop {
            let response = session
                .read_response()
                .await?
                .ok_or(ImapError::ConnectionLost)?;
            match response.parsed() {
                Response::MailboxData(MailboxDatum::Search(ids)) => {
                    uids.extend(ids.iter().copied());
                }
                Response::Done {
                    tag: done,
                    status,
                    outcome,
                } if *done == tag => {
                    let information = outcome
                        .information
                        .as_deref()
                        .unwrap_or_default()
                        .to_owned();
                    return match status {
                        Status::Ok => Ok(uids),
                        Status::No => Err(ImapError::No(information)),
                        _ => Err(ImapError::Bad(information)),
                    };
                }
                _ => {}
            }
        }
    })
    .await
}

async fn fetch_message_id_headers_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uids: &[u32],
) -> Result<Vec<(u32, Vec<u8>)>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    if uids.is_empty() {
        return Ok(Vec::new());
    }
    let mut headers = Vec::with_capacity(uids.len());
    for chunk in uids.chunks(HEADER_FETCH_BATCH_SIZE) {
        let set = uid_set(chunk);
        let fetches: Vec<Fetch> = timed_on(poisoned, NETWORK_TIMEOUT, async {
            session
                .uid_fetch(&set, "(UID BODY.PEEK[HEADER.FIELDS (MESSAGE-ID)])")
                .await?
                .try_collect()
                .await
        })
        .await?;
        headers.extend(
            fetches
                .iter()
                .filter_map(|fetch| Some((fetch.uid?, fetch.header()?.to_vec()))),
        );
    }
    Ok(headers)
}

async fn fetch_raw_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uid: u32,
    max_bytes: usize,
    timeout: Duration,
) -> Result<Vec<u8>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    fetch_raw_with_mode(session, poisoned, uid, max_bytes, timeout, true).await
}

async fn fetch_raw_with_mode<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uid: u32,
    max_bytes: usize,
    timeout: Duration,
    use_partial: bool,
) -> Result<Vec<u8>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    let limit = max_bytes.saturating_add(1);
    let query = if use_partial {
        format!("(UID BODY.PEEK[]<0.{limit}>)")
    } else {
        "(UID BODY.PEEK[])".to_owned()
    };
    let fetches: Vec<Fetch> = timed_on(poisoned, timeout, async {
        session
            .uid_fetch(uid.to_string(), &query)
            .await?
            .try_collect()
            .await
    })
    .await?;
    let body = fetches
        .iter()
        .find_map(|fetch| fetch.body().map(<[u8]>::to_vec))
        .ok_or(Error::NotFound)?;
    if body.len() > max_bytes {
        return Err(Error::Server(format!(
            "message exceeds maximum size of {max_bytes} bytes"
        )));
    }
    Ok(body)
}

async fn fetch_body_structure_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uid: u32,
    timeout: Duration,
) -> Result<Option<Vec<BodyPart>>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    let fetches: Vec<Fetch> = timed_on(poisoned, timeout, async {
        session
            .uid_fetch(uid.to_string(), "(UID BODYSTRUCTURE)")
            .await?
            .try_collect()
            .await
    })
    .await?;
    let structure = fetches
        .iter()
        .find(|fetch| fetch.uid.is_none_or(|found| found == uid))
        .and_then(|fetch| fetch.bodystructure());
    Ok(structure.and_then(body_structure_parts))
}

async fn fetch_section_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uid: u32,
    section: &str,
    max_bytes: usize,
    timeout: Duration,
) -> Result<Vec<u8>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    fetch_section_with_mode(session, poisoned, uid, section, max_bytes, timeout, true).await
}

async fn fetch_section_with_mode<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uid: u32,
    section: &str,
    max_bytes: usize,
    timeout: Duration,
    use_partial: bool,
) -> Result<Vec<u8>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    let section_parts = validate_section(section)?;
    let section_path = SectionPath::Part(section_parts, None);
    let limit = max_bytes.saturating_add(1);
    let query = if use_partial {
        format!("(UID BODY.PEEK[{section}]<0.{limit}>)")
    } else {
        format!("(UID BODY.PEEK[{section}])")
    };
    let fetches: Vec<Fetch> = timed_on(poisoned, timeout, async {
        session
            .uid_fetch(uid.to_string(), &query)
            .await?
            .try_collect()
            .await
    })
    .await?;
    let body = fetches
        .iter()
        .filter(|fetch| fetch.uid.is_none_or(|found| found == uid))
        .find_map(|fetch| fetch.section(&section_path).map(<[u8]>::to_vec))
        .ok_or(Error::NotFound)?;
    if body.len() > max_bytes {
        return Err(Error::Server(format!(
            "section exceeds maximum size of {max_bytes} bytes"
        )));
    }
    Ok(body)
}

async fn fetch_sections_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uid: u32,
    sections: &[&str],
    max_bytes: usize,
    timeout: Duration,
) -> Result<HashMap<String, Result<Vec<u8>>>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    fetch_sections_with_mode(session, poisoned, uid, sections, max_bytes, timeout, true).await
}

async fn fetch_sections_with_mode<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    uid: u32,
    sections: &[&str],
    max_bytes: usize,
    timeout: Duration,
    use_partial: bool,
) -> Result<HashMap<String, Result<Vec<u8>>>>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    if sections.is_empty() {
        return Ok(HashMap::new());
    }
    let mut seen = HashSet::with_capacity(sections.len());
    let mut unique_sections = Vec::with_capacity(sections.len());
    for &section in sections {
        let section_path = if section == "HEADER" {
            SectionPath::Full(MessageSection::Header)
        } else {
            let section_parts = validate_section(section)?;
            SectionPath::Part(section_parts, None)
        };
        if seen.insert(section) {
            unique_sections.push((section.to_owned(), section_path));
        }
    }
    let limit = max_bytes.saturating_add(1);
    let mut items = Vec::with_capacity(unique_sections.len() + 1);
    items.push("UID".to_owned());
    for (section, _) in &unique_sections {
        if use_partial {
            items.push(format!("BODY.PEEK[{section}]<0.{limit}>"));
        } else {
            items.push(format!("BODY.PEEK[{section}]"));
        }
    }
    let query = format!("({})", items.join(" "));
    let fetches: Vec<Fetch> = timed_on(poisoned, timeout, async {
        session
            .uid_fetch(uid.to_string(), &query)
            .await?
            .try_collect()
            .await
    })
    .await?;
    let mut results = HashMap::with_capacity(unique_sections.len());
    for fetch in fetches
        .iter()
        .filter(|fetch| fetch.uid.is_none_or(|found| found == uid))
    {
        for (section, section_path) in &unique_sections {
            if results.contains_key(section) {
                continue;
            }
            if let Some(body) = fetch.section(section_path) {
                let outcome = if body.len() > max_bytes {
                    Err(Error::Server(format!(
                        "section exceeds maximum size of {max_bytes} bytes"
                    )))
                } else {
                    Ok(body.to_vec())
                };
                results.insert(section.clone(), outcome);
            }
        }
    }
    Ok(results)
}

#[doc(hidden)]
pub struct StreamImapSession<T>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    session: async_imap::Session<T>,
    poisoned: bool,
}

#[doc(hidden)]
impl<T> StreamImapSession<T>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    pub async fn login(stream: T, username: &str, password: &str) -> Result<Self> {
        let mut client = async_imap::Client::new(stream);
        let _ = client
            .read_response()
            .await
            .map_err(async_imap::error::Error::Io)
            .map_err(map_error)?;
        let session = client
            .login(username, password)
            .await
            .map_err(|(error, _)| map_error(error))?;
        Ok(Self {
            session,
            poisoned: false,
        })
    }

    pub fn is_poisoned(&self) -> bool {
        self.poisoned
    }

    pub async fn fetch_body_structure(&mut self, uid: u32) -> Result<Option<Vec<BodyPart>>> {
        self.fetch_body_structure_with_timeout(uid, NETWORK_TIMEOUT)
            .await
    }

    pub async fn fetch_body_structure_with_timeout(
        &mut self,
        uid: u32,
        timeout: Duration,
    ) -> Result<Option<Vec<BodyPart>>> {
        fetch_body_structure_on_session(&mut self.session, &mut self.poisoned, uid, timeout).await
    }

    pub async fn fetch_section(&mut self, uid: u32, section: &str) -> Result<Vec<u8>> {
        fetch_section_on_session(
            &mut self.session,
            &mut self.poisoned,
            uid,
            section,
            MAX_RAW_MESSAGE_BYTES,
            NETWORK_TIMEOUT,
        )
        .await
    }

    pub async fn fetch_sections(
        &mut self,
        uid: u32,
        sections: &[&str],
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        self.fetch_sections_with_timeout(uid, sections, NETWORK_TIMEOUT)
            .await
    }

    pub async fn fetch_sections_with_timeout(
        &mut self,
        uid: u32,
        sections: &[&str],
        timeout: Duration,
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        fetch_sections_on_session(
            &mut self.session,
            &mut self.poisoned,
            uid,
            sections,
            MAX_RAW_MESSAGE_BYTES,
            timeout,
        )
        .await
    }

    pub async fn fetch_raw(&mut self, uid: u32) -> Result<Vec<u8>> {
        self.fetch_raw_with_timeout(uid, NETWORK_TIMEOUT).await
    }

    pub async fn fetch_raw_with_timeout(&mut self, uid: u32, timeout: Duration) -> Result<Vec<u8>> {
        fetch_raw_on_session(
            &mut self.session,
            &mut self.poisoned,
            uid,
            MAX_RAW_MESSAGE_BYTES,
            timeout,
        )
        .await
    }
}

#[cfg(test)]
async fn fetch_whole_texts_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    summaries: &mut [FetchedSummary],
    max_bytes: usize,
) -> Result<()>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    fetch_whole_texts_with_mode(session, poisoned, summaries, max_bytes, true).await
}

async fn fetch_whole_texts_with_mode<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    summaries: &mut [FetchedSummary],
    max_bytes: usize,
    use_partial: bool,
) -> Result<()>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    let small: Vec<u32> = summaries
        .iter()
        .filter(|summary| (summary.size as usize) <= max_bytes)
        .map(|summary| summary.uid)
        .collect();
    if small.is_empty() {
        return Ok(());
    }
    let set = uid_set(&small);
    let query = if use_partial {
        format!("(UID BODY.PEEK[TEXT]<0.{max_bytes}>)")
    } else {
        "(UID BODY.PEEK[TEXT])".to_owned()
    };
    let fetches: Vec<Fetch> = timed_on(poisoned, NETWORK_TIMEOUT, async {
        session.uid_fetch(&set, &query).await?.try_collect().await
    })
    .await?;
    let mut texts: std::collections::HashMap<u32, Vec<u8>> = fetches
        .iter()
        .filter_map(|fetch| {
            let uid = fetch.uid?;
            let mut text = fetch.text()?.to_vec();
            text.truncate(max_bytes);
            Some((uid, text))
        })
        .collect();
    for summary in summaries {
        if let Some(text) = texts.remove(&summary.uid) {
            summary.text = text;
        }
    }
    Ok(())
}

async fn delete_messages_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
    capabilities: &Capabilities,
    uids: &[u32],
) -> Result<()>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    if uids.is_empty() {
        return Ok(());
    }
    let set = uid_set(uids);
    timed_on(poisoned, NETWORK_TIMEOUT, async {
        session
            .uid_store(&set, "+FLAGS.SILENT (\\Deleted)")
            .await?
            .try_collect::<Vec<_>>()
            .await
    })
    .await?;
    // Only expunge targeted UIDs when UIDPLUS is supported; never send a blind
    // mailbox-wide EXPUNGE that could permanently wipe unrelated \Deleted messages.
    if capabilities.uidplus {
        timed_on(poisoned, NETWORK_TIMEOUT, async {
            session
                .uid_expunge(&set)
                .await?
                .try_collect::<Vec<_>>()
                .await
        })
        .await?;
    }
    Ok(())
}

async fn purge_mailbox_on_session<T>(
    session: &mut async_imap::Session<T>,
    poisoned: &mut bool,
) -> Result<()>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    timed_on(poisoned, NETWORK_TIMEOUT, async {
        session
            .uid_store("1:*", "+FLAGS.SILENT (\\Deleted)")
            .await?
            .try_collect::<Vec<_>>()
            .await
    })
    .await?;
    timed_on(poisoned, NETWORK_TIMEOUT, async {
        session.expunge().await?.try_collect::<Vec<_>>().await
    })
    .await?;
    Ok(())
}

async fn fetch_summaries_with_preview<T>(
    session: &mut async_imap::Session<T>,
    uids: &[u32],
    include_bodystructure: bool,
) -> std::result::Result<Vec<FetchedSummary>, async_imap::error::Error>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    use async_imap::error::Error as ImapError;
    use async_imap::imap_proto::{Response, Status};

    let bodystructure = if include_bodystructure {
        " BODYSTRUCTURE"
    } else {
        ""
    };
    let tag = session
        .run_command(format!(
            "UID FETCH {} (UID FLAGS INTERNALDATE RFC822.SIZE{bodystructure} BODY.PEEK[HEADER.FIELDS ({SUMMARY_HEADER_FIELDS})] PREVIEW)",
            uid_set(uids)
        ))
        .await?;
    let requested_uids: HashSet<u32> = uids.iter().copied().collect();
    let mut summary_indices: HashMap<u32, usize> = HashMap::with_capacity(uids.len());
    let mut summaries = Vec::with_capacity(uids.len());
    loop {
        let response = session
            .read_response()
            .await?
            .ok_or(ImapError::ConnectionLost)?;
        match response.parsed() {
            Response::Fetch(_, attributes) => {
                add_to_summaries(
                    &mut summaries,
                    &mut summary_indices,
                    &requested_uids,
                    attributes,
                    response.borrow_owner(),
                );
            }
            Response::Done {
                tag: done,
                status,
                outcome,
            } if *done == tag => {
                let information = outcome
                    .information
                    .as_deref()
                    .unwrap_or_default()
                    .to_owned();
                return match status {
                    Status::Ok => Ok(summaries),
                    Status::No => Err(ImapError::No(information)),
                    _ => Err(ImapError::Bad(information)),
                };
            }
            _ => {}
        }
    }
}

fn add_to_summaries(
    summaries: &mut Vec<FetchedSummary>,
    summary_indices: &mut HashMap<u32, usize>,
    requested_uids: &HashSet<u32>,
    attributes: &[async_imap::imap_proto::AttributeValue<'_>],
    raw: &[u8],
) {
    use async_imap::imap_proto::{AttributeValue, MessageSection, SectionPath};

    let Some(uid) = attributes.iter().find_map(|attribute| match attribute {
        AttributeValue::Uid(uid) => Some(*uid),
        _ => None,
    }) else {
        return;
    };
    if !requested_uids.contains(&uid) {
        return;
    }
    let index = *summary_indices.entry(uid).or_insert_with(|| {
        let index = summaries.len();
        summaries.push(FetchedSummary {
            uid,
            flags: Flags::default(),
            internal_date: None,
            size: 0,
            header: Vec::new(),
            text: Vec::new(),
            preview: None,
            has_attachment: None,
            has_calendar: None,
            body_parts: None,
        });
        index
    });
    let summary = &mut summaries[index];
    if let Some(preview) = preview_in(raw) {
        summary.preview = Some(preview);
    }
    for attribute in attributes {
        match attribute {
            AttributeValue::Flags(names) => {
                summary.flags = flags_from(names.iter().map(|name| Flag::from(name.as_ref())));
            }
            AttributeValue::InternalDate(date) => {
                summary.internal_date =
                    chrono::DateTime::parse_from_str(date, "%d-%b-%Y %H:%M:%S %z")
                        .ok()
                        .map(|date| date.timestamp_millis());
            }
            AttributeValue::Rfc822Size(size) => summary.size = *size,
            AttributeValue::BodyStructure(structure) => {
                summary.has_attachment = Some(body_structure_has_attachment(structure));
                summary.has_calendar = Some(body_structure_has_calendar(structure));
                summary.body_parts = body_structure_parts(structure);
            }
            AttributeValue::BodySection {
                section: Some(SectionPath::Full(MessageSection::Header)),
                data: Some(data),
                ..
            }
            | AttributeValue::Rfc822Header(Some(data)) => summary.header = data.to_vec(),
            _ => {}
        }
    }
}

pub fn body_structure_has_attachment(structure: &BodyStructure<'_>) -> bool {
    has_real_attachment(structure, false, 0)
}

pub fn body_structure_has_calendar(structure: &BodyStructure<'_>) -> bool {
    has_calendar_part(structure, 0)
}

fn has_calendar_part(structure: &BodyStructure<'_>, depth: usize) -> bool {
    if depth > MAX_BODYSTRUCTURE_DEPTH {
        return false;
    }
    match structure {
        BodyStructure::Multipart { bodies, .. } => bodies
            .iter()
            .any(|child| has_calendar_part(child, depth + 1)),
        BodyStructure::Text { common, .. } => is_calendar_part(common, true),
        BodyStructure::Basic { common, .. } => is_calendar_part(common, false),
        BodyStructure::Message { common, body, .. } => {
            is_calendar_part(common, false) || has_calendar_part(body, depth + 1)
        }
    }
}

pub fn body_structure_parts(structure: &BodyStructure<'_>) -> Option<Vec<BodyPart>> {
    let mut parts = Vec::new();
    let mut root = BodyWalkContainer::message();
    walk_body_structure(structure, None, &mut root, 0, &mut parts)?;
    if parts.is_empty() {
        return None;
    }
    Some(parts)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum WalkMimeType {
    MultipartMixed,
    MultipartAlternative,
    MultipartRelated,
    MultipartDigest,
    TextPlain,
    TextHtml,
    TextOther,
    Inline,
    Message,
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum WalkDisposition {
    None,
    Inline,
    Attachment,
    Other,
}

impl WalkDisposition {
    fn from_str(value: Option<&str>) -> Self {
        match value {
            None => WalkDisposition::None,
            Some(v) if v.eq_ignore_ascii_case("inline") => WalkDisposition::Inline,
            Some(v) if v.eq_ignore_ascii_case("attachment") => WalkDisposition::Attachment,
            Some(_) => WalkDisposition::Other,
        }
    }
}

fn is_ics_filename(value: &str) -> bool {
    let trimmed = value.trim();
    trimmed.len() >= 4 && trimmed[trimmed.len() - 4..].eq_ignore_ascii_case(".ics")
}

fn is_calendar_part(common: &BodyContentCommon<'_>, is_text: bool) -> bool {
    let ty = common.ty.ty.as_ref();
    let subtype = common.ty.subtype.as_ref();

    if (is_text || ty.eq_ignore_ascii_case("text")) && subtype.eq_ignore_ascii_case("calendar") {
        return true;
    }
    if ty.eq_ignore_ascii_case("application") && subtype.eq_ignore_ascii_case("ics") {
        return true;
    }
    if let Some(disposition) = common.disposition.as_ref()
        && let Some(params) = disposition.params.as_ref()
        && params.iter().any(|(k, v)| {
            (k.eq_ignore_ascii_case("filename") || k.eq_ignore_ascii_case("filename*"))
                && is_ics_filename(v.as_ref())
        })
    {
        return true;
    }
    if let Some(params) = common.ty.params.as_ref()
        && params.iter().any(|(k, v)| {
            (k.eq_ignore_ascii_case("name")
                || k.eq_ignore_ascii_case("name*")
                || k.eq_ignore_ascii_case("filename")
                || k.eq_ignore_ascii_case("filename*"))
                && is_ics_filename(v.as_ref())
        })
    {
        return true;
    }
    false
}

#[derive(Debug, Clone, Copy)]
struct BodyWalkContainer {
    mime_type: WalkMimeType,
    in_alternative: bool,
    parts: u32,
    need_html_body: bool,
    need_text_body: bool,
}

impl BodyWalkContainer {
    fn message() -> Self {
        Self {
            mime_type: WalkMimeType::Message,
            in_alternative: false,
            parts: 0,
            need_html_body: true,
            need_text_body: true,
        }
    }

    fn multipart(&self, mime_type: WalkMimeType) -> Self {
        Self {
            mime_type,
            in_alternative: self.in_alternative || mime_type == WalkMimeType::MultipartAlternative,
            parts: 0,
            need_html_body: self.need_html_body,
            need_text_body: self.need_text_body,
        }
    }

    fn is_first(&self) -> bool {
        self.parts == 1
    }

    // Mirrors mail-parser's RFC 8621 attachment classification (`parser/classify.rs`)
    // so attachment indices match `mail_mime::render` and `mail_mime::attachment`.
    fn classify_leaf_is_attachment(
        &mut self,
        ty: &str,
        subtype: &str,
        disposition: WalkDisposition,
        has_filename: bool,
    ) -> bool {
        let (is_inline_type, is_text_body, mime_type) = if ty.eq_ignore_ascii_case("text") {
            if subtype.eq_ignore_ascii_case("plain") {
                (true, true, WalkMimeType::TextPlain)
            } else if subtype.eq_ignore_ascii_case("html") {
                (true, true, WalkMimeType::TextHtml)
            } else {
                (false, false, WalkMimeType::TextOther)
            }
        } else if ty.eq_ignore_ascii_case("image")
            || ty.eq_ignore_ascii_case("audio")
            || ty.eq_ignore_ascii_case("video")
        {
            (true, false, WalkMimeType::Inline)
        } else if ty.eq_ignore_ascii_case("message")
            && (subtype.eq_ignore_ascii_case("rfc822") || subtype.eq_ignore_ascii_case("global"))
        {
            return true;
        } else {
            (false, false, WalkMimeType::Other)
        };

        let has_part_name = is_text_body && has_filename;
        let is_media = mime_type == WalkMimeType::Inline;
        let is_inline = is_inline_type
            && disposition != WalkDisposition::Attachment
            && (self.is_first()
                || self.mime_type != WalkMimeType::MultipartRelated
                    && (is_media || !has_part_name));
        if !is_inline {
            return true;
        }
        if self.mime_type == WalkMimeType::MultipartAlternative {
            return !matches!(mime_type, WalkMimeType::TextPlain | WalkMimeType::TextHtml);
        }
        if self.in_alternative {
            match mime_type {
                WalkMimeType::TextPlain => self.need_html_body = false,
                WalkMimeType::TextHtml => self.need_text_body = false,
                _ => (),
            }
        }
        is_media && !(self.need_text_body && self.need_html_body)
    }
}

fn content_encoding_name(encoding: &ContentEncoding<'_>) -> String {
    match encoding {
        ContentEncoding::SevenBit => "7bit".to_owned(),
        ContentEncoding::EightBit => "8bit".to_owned(),
        ContentEncoding::Binary => "binary".to_owned(),
        ContentEncoding::Base64 => "base64".to_owned(),
        ContentEncoding::QuotedPrintable => "quoted-printable".to_owned(),
        ContentEncoding::Other(other) => other.trim().to_ascii_lowercase(),
    }
}

fn part_charset(common: &BodyContentCommon<'_>) -> Option<String> {
    common.ty.params.as_ref()?.iter().find_map(|(k, v)| {
        if !k.eq_ignore_ascii_case("charset") {
            return None;
        }
        let trimmed = v.trim();
        (!trimmed.is_empty()).then(|| trimmed.to_owned())
    })
}

fn part_filename(common: &BodyContentCommon<'_>) -> Option<String> {
    let find_param =
        |params: &Option<Vec<(std::borrow::Cow<'_, str>, std::borrow::Cow<'_, str>)>>,
         key: &str|
         -> Option<String> {
            let params = params.as_ref()?;
            if let Some((_, v)) = params
                .iter()
                .find(|(k, v)| k.eq_ignore_ascii_case(key) && !v.is_empty())
                .or_else(|| {
                    let star = format!("{key}*");
                    params
                        .iter()
                        .find(|(k, v)| k.eq_ignore_ascii_case(&star) && !v.is_empty())
                })
            {
                return Some(v.as_ref().to_owned());
            }
            // RFC 2231 parameter value continuations: key*0, key*0*, key*1, ...
            let prefix = format!("{key}*");
            let mut segments: Vec<(u32, &str)> = params
                .iter()
                .filter_map(|(k, v)| {
                    if k.len() <= prefix.len() || !k[..prefix.len()].eq_ignore_ascii_case(&prefix) {
                        return None;
                    }
                    let rest = k[prefix.len()..]
                        .strip_suffix('*')
                        .unwrap_or(&k[prefix.len()..]);
                    let idx = rest.parse::<u32>().ok()?;
                    Some((idx, v.as_ref()))
                })
                .collect();
            if segments.is_empty() {
                return None;
            }
            segments.sort_by_key(|(idx, _)| *idx);
            let joined: String = segments.into_iter().map(|(_, v)| v).collect();
            (!joined.is_empty()).then_some(joined)
        };
    common
        .disposition
        .as_ref()
        .and_then(|d| find_param(&d.params, "filename"))
        .or_else(|| find_param(&common.ty.params, "name"))
}

fn cleaned_content_id(id: Option<&str>) -> Option<String> {
    let trimmed = id?
        .trim()
        .trim_start_matches('<')
        .trim_end_matches('>')
        .trim();
    (!trimmed.is_empty()).then(|| trimmed.to_owned())
}

fn walk_body_structure(
    structure: &BodyStructure<'_>,
    section_prefix: Option<&str>,
    container: &mut BodyWalkContainer,
    depth: usize,
    out: &mut Vec<BodyPart>,
) -> Option<()> {
    if depth > MAX_BODYSTRUCTURE_DEPTH {
        return None;
    }
    container.parts = container.parts.saturating_add(1);
    match structure {
        BodyStructure::Multipart { common, bodies, .. } => {
            if bodies.is_empty() {
                return None;
            }
            let subtype = common.ty.subtype.as_ref();
            let mp_type = if subtype.eq_ignore_ascii_case("mixed") {
                WalkMimeType::MultipartMixed
            } else if subtype.eq_ignore_ascii_case("alternative") {
                WalkMimeType::MultipartAlternative
            } else if subtype.eq_ignore_ascii_case("related") {
                WalkMimeType::MultipartRelated
            } else if subtype.eq_ignore_ascii_case("digest") {
                WalkMimeType::MultipartDigest
            } else {
                WalkMimeType::Other
            };
            let mut child_container = container.multipart(mp_type);
            for (idx, child) in bodies.iter().enumerate() {
                let child_num = idx + 1;
                let child_section = match section_prefix {
                    Some(prefix) => format!("{prefix}.{child_num}"),
                    None => child_num.to_string(),
                };
                walk_body_structure(
                    child,
                    Some(&child_section),
                    &mut child_container,
                    depth + 1,
                    out,
                )?;
            }
            Some(())
        }
        BodyStructure::Text { common, other, .. } | BodyStructure::Basic { common, other, .. } => {
            let section = section_prefix.unwrap_or("1").to_owned();
            let ty = common.ty.ty.as_ref();
            let subtype = common.ty.subtype.as_ref();
            let disposition_str = common
                .disposition
                .as_ref()
                .map(|d| d.ty.as_ref().to_ascii_lowercase());
            let filename = part_filename(common);
            let is_attachment = container.classify_leaf_is_attachment(
                ty,
                subtype,
                WalkDisposition::from_str(disposition_str.as_deref()),
                filename.is_some(),
            );
            out.push(BodyPart {
                section,
                transfer_encoding: content_encoding_name(&other.transfer_encoding),
                mime_type: format!(
                    "{}/{}",
                    ty.to_ascii_lowercase(),
                    subtype.to_ascii_lowercase()
                ),
                charset: part_charset(common),
                disposition: disposition_str,
                filename,
                content_id: cleaned_content_id(other.id.as_deref()),
                octets: other.octets,
                is_attachment,
            });
            Some(())
        }
        BodyStructure::Message { common, other, .. } => {
            // RFC 3501: BODY.PEEK[<section>] fetches the complete encapsulated RFC822 message,
            // matching mail-parser which treats message/rfc822 as a single root attachment part.
            let section = section_prefix.unwrap_or("1").to_owned();
            let ty = common.ty.ty.as_ref();
            let subtype = common.ty.subtype.as_ref();
            let disposition_str = common
                .disposition
                .as_ref()
                .map(|d| d.ty.as_ref().to_ascii_lowercase());
            let filename = part_filename(common);
            out.push(BodyPart {
                section,
                transfer_encoding: content_encoding_name(&other.transfer_encoding),
                mime_type: format!(
                    "{}/{}",
                    ty.to_ascii_lowercase(),
                    subtype.to_ascii_lowercase()
                ),
                charset: part_charset(common),
                disposition: disposition_str,
                filename,
                content_id: cleaned_content_id(other.id.as_deref()),
                octets: other.octets,
                is_attachment: true,
            });
            Some(())
        }
    }
}

fn has_real_attachment(structure: &BodyStructure<'_>, in_related: bool, depth: usize) -> bool {
    if depth > MAX_BODYSTRUCTURE_DEPTH {
        return false;
    }
    match structure {
        BodyStructure::Multipart { common, bodies, .. } => {
            let sub_in_related = in_related || common.ty.subtype.eq_ignore_ascii_case("related");
            bodies
                .iter()
                .any(|child| has_real_attachment(child, sub_in_related, depth + 1))
        }
        BodyStructure::Text { common, other, .. } => {
            is_real_attachment_part(common, other, in_related, true)
        }
        BodyStructure::Basic { common, other, .. } => {
            is_real_attachment_part(common, other, in_related, false)
        }
        BodyStructure::Message {
            common,
            other,
            body,
            ..
        } => {
            let is_inline = common
                .disposition
                .as_ref()
                .is_some_and(|d| d.ty.eq_ignore_ascii_case("inline"));
            if is_inline {
                has_real_attachment(body, in_related, depth + 1)
            } else {
                is_real_attachment_part(common, other, in_related, false)
            }
        }
    }
}

fn is_real_attachment_part(
    common: &BodyContentCommon<'_>,
    other: &BodyContentSinglePart<'_>,
    in_related: bool,
    is_text: bool,
) -> bool {
    let ty = common.ty.ty.as_ref();
    let subtype = common.ty.subtype.as_ref();

    if ty.eq_ignore_ascii_case("application")
        && (subtype.eq_ignore_ascii_case("pgp-signature")
            || subtype.eq_ignore_ascii_case("pkcs7-signature")
            || subtype.eq_ignore_ascii_case("x-pkcs7-signature")
            || subtype.eq_ignore_ascii_case("pgp-encrypted"))
    {
        return false;
    }

    let disposition = common.disposition.as_ref().map(|d| d.ty.as_ref());
    if let Some(disp) = disposition {
        if disp.eq_ignore_ascii_case("attachment") {
            return true;
        }
        if disp.eq_ignore_ascii_case("inline") {
            // Inline images and inline text/calendar parts are rendered inline,
            // whereas inline PDFs/documents (e.g. from Apple Mail) are real attachments.
            if is_text || ty.eq_ignore_ascii_case("text") || ty.eq_ignore_ascii_case("image") {
                return false;
            }
            let has_cid = other.id.as_deref().is_some_and(|id| !id.trim().is_empty());
            if in_related && has_cid {
                return false;
            }
            return true;
        }
    }

    if is_text || ty.eq_ignore_ascii_case("text") {
        if subtype.eq_ignore_ascii_case("plain")
            || subtype.eq_ignore_ascii_case("html")
            || subtype.eq_ignore_ascii_case("enriched")
            || subtype.eq_ignore_ascii_case("calendar")
        {
            return false;
        }
        // Other text/* subtypes (e.g. text/csv, text/x-patch) with a name parameter.
        return common.ty.params.as_ref().is_some_and(|params| {
            params
                .iter()
                .any(|(k, v)| k.eq_ignore_ascii_case("name") && !v.trim().is_empty())
        });
    }

    if ty.eq_ignore_ascii_case("image") {
        let has_cid = other.id.as_deref().is_some_and(|id| !id.trim().is_empty());
        return !in_related && !has_cid;
    }

    if ty.eq_ignore_ascii_case("message") {
        return subtype.eq_ignore_ascii_case("rfc822");
    }

    true
}

fn exceeds_paren_depth(raw: &[u8], max_depth: usize) -> bool {
    let mut depth = 0usize;
    let mut seen_open = false;
    let mut at = 0usize;
    while let Some(&byte) = raw.get(at) {
        match byte {
            b'"' => {
                at += 1;
                while let Some(&q) = raw.get(at) {
                    if q == b'\\' {
                        at = at.saturating_add(2);
                    } else if q == b'"' {
                        at += 1;
                        break;
                    } else {
                        at += 1;
                    }
                }
            }
            b'{' => {
                if let Some(rel_close) = raw[at..].iter().position(|&b| b == b'}') {
                    let close = at + rel_close;
                    if let Ok(len_str) = std::str::from_utf8(&raw[at + 1..close])
                        && let Ok(length) = len_str.trim_end_matches('+').parse::<usize>()
                    {
                        let Some(next) = close.checked_add(3).and_then(|s| s.checked_add(length))
                        else {
                            return true;
                        };
                        if next > raw.len() {
                            return true;
                        }
                        at = next;
                        continue;
                    }
                }
                at += 1;
            }
            b'(' => {
                seen_open = true;
                depth += 1;
                if depth > max_depth {
                    return true;
                }
                at += 1;
            }
            b')' => {
                depth = depth.saturating_sub(1);
                at += 1;
                if seen_open && depth == 0 {
                    return false;
                }
            }
            _ => at += 1,
        }
    }
    false
}

fn preview_in(raw: &[u8]) -> Option<String> {
    if exceeds_paren_depth(raw, MAX_BODYSTRUCTURE_DEPTH) {
        return None;
    }
    let mut at = raw
        .windows(7)
        .position(|window| window.eq_ignore_ascii_case(b"FETCH ("))?
        + 7;
    loop {
        while raw.get(at) == Some(&b' ') {
            at += 1;
        }
        if raw.get(at).is_none_or(|byte| *byte == b')') {
            return None;
        }
        let name_start = at;
        let mut in_section = false;
        while let Some(&byte) = raw.get(at) {
            match byte {
                b'[' => in_section = true,
                b']' => in_section = false,
                b' ' | b')' if !in_section => break,
                _ => {}
            }
            at += 1;
        }
        let name = &raw[name_start..at];
        while raw.get(at) == Some(&b' ') {
            at += 1;
        }
        let (value, end) = item_value(raw, at)?;
        if name.eq_ignore_ascii_case(b"PREVIEW") {
            return value.map(|value| String::from_utf8_lossy(&value).into_owned());
        }
        at = end;
    }
}

fn item_value(raw: &[u8], at: usize) -> Option<(Option<Vec<u8>>, usize)> {
    match raw.get(at)? {
        b'"' => {
            let mut value = Vec::new();
            let mut at = at + 1;
            loop {
                match *raw.get(at)? {
                    b'\\' => {
                        value.push(*raw.get(at + 1)?);
                        at += 2;
                    }
                    b'"' => return Some((Some(value), at + 1)),
                    byte => {
                        value.push(byte);
                        at += 1;
                    }
                }
            }
        }
        b'{' => {
            let close = at + raw[at..].iter().position(|byte| *byte == b'}')?;
            let length: usize = std::str::from_utf8(&raw[at + 1..close])
                .ok()?
                .trim_end_matches('+')
                .parse()
                .ok()?;
            let start = close.checked_add(3)?;
            let end = start.checked_add(length)?;
            let value = raw.get(start..end)?;
            Some((Some(value.to_vec()), end))
        }
        b'(' => {
            let mut depth = 0usize;
            let mut at = at;
            loop {
                match *raw.get(at)? {
                    b'(' => {
                        depth += 1;
                        if depth > MAX_BODYSTRUCTURE_DEPTH {
                            return None;
                        }
                        at += 1;
                    }
                    b')' => {
                        depth -= 1;
                        at += 1;
                        if depth == 0 {
                            return Some((None, at));
                        }
                    }
                    b'"' | b'{' => at = item_value(raw, at)?.1,
                    _ => at += 1,
                }
            }
        }
        _ => {
            let end = at
                + raw[at..]
                    .iter()
                    .position(|byte| *byte == b' ' || *byte == b')')
                    .unwrap_or(raw.len() - at);
            let atom = &raw[at..end];
            Some((
                (!atom.eq_ignore_ascii_case(b"NIL")).then(|| atom.to_vec()),
                end,
            ))
        }
    }
}

async fn append_flagged<T>(
    session: &mut async_imap::Session<T>,
    remote_name: &str,
    flags: &str,
    raw: &[u8],
) -> std::result::Result<(), async_imap::error::Error>
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + std::fmt::Debug + Send,
{
    use async_imap::error::Error as ImapError;
    use async_imap::imap_proto::{Response, Status};

    if remote_name
        .bytes()
        .any(|b| matches!(b, b'\r' | b'\n' | b'\0'))
    {
        return Err(ImapError::Bad("invalid mailbox name".into()));
    }
    let mailbox = format!(
        "\"{}\"",
        remote_name.replace('\\', "\\\\").replace('"', "\\\"")
    );
    let tag = session
        .run_command(format!("APPEND {mailbox} ({flags}) {{{}}}", raw.len()))
        .await?;
    let mut literal_sent = false;
    loop {
        let response = session
            .read_response()
            .await?
            .ok_or(ImapError::ConnectionLost)?;
        match response.parsed() {
            Response::Continue { .. } if !literal_sent => {
                let stream = session.get_mut();
                stream.write_all(raw).await?;
                stream.write_all(b"\r\n").await?;
                stream.flush().await?;
                literal_sent = true;
            }
            Response::Done {
                tag: done,
                status,
                outcome,
            } if *done == tag => {
                let information = outcome
                    .information
                    .as_deref()
                    .unwrap_or_default()
                    .to_owned();
                return match status {
                    Status::Ok => Ok(()),
                    Status::No => Err(ImapError::No(information)),
                    _ => Err(ImapError::Bad(information)),
                };
            }
            _ => {}
        }
    }
}

#[cfg(test)]
#[path = "../../../tests/proto_imap/lib.rs"]
mod tests;

#[cfg(test)]
mod regression_tests {
    use super::*;
    use tokio::io::{AsyncBufReadExt, BufReader};

    async fn run_mock_delete(uidplus: bool) -> Vec<String> {
        let (client_stream, server_stream) = tokio::io::duplex(4096);
        let server = tokio::spawn(async move {
            let (read_half, mut write_half) = tokio::io::split(server_stream);
            let mut reader = BufReader::new(read_half);
            write_half.write_all(b"* OK ready\r\n").await.unwrap();
            let mut commands = Vec::new();
            let mut line = String::new();
            loop {
                line.clear();
                let n = reader.read_line(&mut line).await.unwrap();
                if n == 0 {
                    break;
                }
                let trimmed = line.trim().to_owned();
                let tag = trimmed.split_whitespace().next().unwrap_or("A0").to_owned();
                commands.push(trimmed);
                write_half
                    .write_all(format!("{tag} OK done\r\n").as_bytes())
                    .await
                    .unwrap();
            }
            commands
        });

        let client = async_imap::Client::new(client_stream);
        let mut session = client.login("user", "pass").await.unwrap();
        let caps = Capabilities {
            uidplus,
            ..Capabilities::default()
        };
        let mut poisoned = false;
        delete_messages_on_session(&mut session, &mut poisoned, &caps, &[10, 20])
            .await
            .unwrap();
        drop(session);
        server.await.unwrap()
    }

    #[tokio::test]
    async fn delete_messages_without_uidplus_never_sends_blind_expunge() {
        let commands = run_mock_delete(false).await;
        assert!(
            commands
                .iter()
                .any(|cmd| cmd.contains("UID STORE 10,20 +FLAGS.SILENT (\\Deleted)")),
            "expected UID STORE \\Deleted in {commands:?}"
        );
        assert!(
            !commands
                .iter()
                .any(|cmd| cmd.to_ascii_uppercase().contains("EXPUNGE")),
            "blind EXPUNGE must not be sent without UIDPLUS: {commands:?}"
        );
    }

    #[tokio::test]
    async fn delete_messages_with_uidplus_sends_uid_expunge() {
        let commands = run_mock_delete(true).await;
        assert!(
            commands.iter().any(|cmd| cmd.contains("UID EXPUNGE 10,20")),
            "expected UID EXPUNGE in {commands:?}"
        );
    }

    #[tokio::test]
    async fn purge_mailbox_flags_all_and_expunges() {
        let (client_stream, server_stream) = tokio::io::duplex(4096);
        let server = tokio::spawn(async move {
            use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
            let mut reader = BufReader::new(server_stream);
            reader
                .get_mut()
                .write_all(b"* OK mock ready\r\n")
                .await
                .unwrap();
            let mut commands = Vec::new();
            let mut line = String::new();
            while reader.read_line(&mut line).await.unwrap() > 0 {
                let trimmed = line.trim_end().to_string();
                let tag = trimmed.split_whitespace().next().unwrap_or("A").to_string();
                commands.push(trimmed);
                reader
                    .get_mut()
                    .write_all(format!("{tag} OK done\r\n").as_bytes())
                    .await
                    .unwrap();
                line.clear();
            }
            commands
        });

        let client = async_imap::Client::new(client_stream);
        let mut session = client.login("user", "pass").await.unwrap();
        let mut poisoned = false;
        purge_mailbox_on_session(&mut session, &mut poisoned)
            .await
            .unwrap();
        drop(session);
        let commands = server.await.unwrap();

        let store_idx = commands
            .iter()
            .position(|cmd| cmd.contains("UID STORE 1:* +FLAGS.SILENT (\\Deleted)"))
            .unwrap_or_else(|| panic!("expected UID STORE 1:* in {commands:?}"));
        let expunge_idx = commands
            .iter()
            .position(|cmd| cmd.ends_with(" EXPUNGE"))
            .unwrap_or_else(|| panic!("expected EXPUNGE in {commands:?}"));
        assert!(
            store_idx < expunge_idx,
            "expected UID STORE before EXPUNGE in {commands:?}"
        );
    }

    #[test]
    fn add_to_summaries_merges_and_filters_using_hash_lookups() {
        use async_imap::imap_proto::AttributeValue;

        let requested: HashSet<u32> = [1, 2].into_iter().collect();
        let mut indices = HashMap::new();
        let mut summaries = Vec::new();

        add_to_summaries(
            &mut summaries,
            &mut indices,
            &requested,
            &[AttributeValue::Uid(99), AttributeValue::Rfc822Size(500)],
            b"",
        );
        assert!(summaries.is_empty());

        add_to_summaries(
            &mut summaries,
            &mut indices,
            &requested,
            &[AttributeValue::Uid(2), AttributeValue::Rfc822Size(123)],
            b"",
        );
        add_to_summaries(
            &mut summaries,
            &mut indices,
            &requested,
            &[AttributeValue::Uid(2), AttributeValue::Rfc822Size(456)],
            b"",
        );
        add_to_summaries(
            &mut summaries,
            &mut indices,
            &requested,
            &[AttributeValue::Uid(1), AttributeValue::Rfc822Size(789)],
            b"",
        );

        assert_eq!(summaries.len(), 2);
        assert_eq!(summaries[0].uid, 2);
        assert_eq!(summaries[0].size, 456);
        assert_eq!(summaries[1].uid, 1);
        assert_eq!(summaries[1].size, 789);
    }

    #[tokio::test]
    async fn fetch_raw_uses_partial_fetch_and_rejects_oversize_message() {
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
                if trimmed.contains("UID FETCH 42") {
                    // Return 11 bytes (> max_bytes = 10)
                    write_half
                        .write_all(
                            format!(
                                "* 1 FETCH (UID 42 BODY[]<0> {{11}}\r\n0123456789X)\r\n{tag} OK done\r\n"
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
        let err = fetch_raw_on_session(&mut session, &mut poisoned, 42, 10, NETWORK_TIMEOUT)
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
                .any(|c| c.contains("UID FETCH 42 (UID BODY.PEEK[]<0.11>)")),
            "expected partial fetch command, got {commands:?}"
        );
    }

    #[tokio::test]
    async fn fetch_whole_texts_bounds_lying_rfc822_size() {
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
                if trimmed.contains("UID FETCH") {
                    // Malicious server ignores <0.10> and sends 25 bytes despite RFC822.SIZE 5
                    write_half
                        .write_all(
                            format!(
                                "* 1 FETCH (UID 7 BODY[TEXT] {{25}}\r\nabcdefghijklmnopqrstuvwxy)\r\n{tag} OK done\r\n"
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
        let mut summaries = vec![FetchedSummary {
            uid: 7,
            flags: Flags::default(),
            internal_date: None,
            size: 5, // lying hint
            header: Vec::new(),
            text: Vec::new(),
            preview: None,
            has_attachment: None,
            has_calendar: None,
            body_parts: None,
        }];
        fetch_whole_texts_on_session(&mut session, &mut poisoned, &mut summaries, 10)
            .await
            .unwrap();
        assert_eq!(summaries[0].text, b"abcdefghij");
        drop(session);
        let commands = server.await.unwrap();
        assert!(
            commands.iter().any(|c| c.contains("BODY.PEEK[TEXT]<0.10>")),
            "expected bounded partial text fetch, got {commands:?}"
        );
    }

    #[tokio::test]
    async fn timed_on_poisons_on_timeout_and_blocks_reuse() {
        let mut poisoned = false;
        let res: Result<()> = timed_on(&mut poisoned, Duration::from_millis(10), async {
            tokio::time::sleep(Duration::from_secs(5)).await;
            Ok(())
        })
        .await;
        assert!(matches!(res, Err(Error::Network(ref m)) if m == "timed out"));
        assert!(poisoned);

        let mut executed = false;
        let res2: Result<()> = timed_on(&mut poisoned, Duration::from_secs(1), async {
            executed = true;
            Ok(())
        })
        .await;
        assert!(matches!(res2, Err(Error::Network(ref m)) if m == "connection poisoned"));
        assert!(
            !executed,
            "poisoned connection must not execute further commands"
        );
    }

    #[test]
    fn imap_input_validators_reject_injection() {
        assert!(validate_message_id("abc@example.com").is_ok());
        assert!(validate_message_id("abc\r\nA2 LOGOUT").is_err());
        assert!(validate_message_id("abc\ndef").is_err());
        assert!(validate_message_id("abc\0def").is_err());
        assert!(validate_message_id("<abc@example.com>").is_err());
        assert!(validate_message_id(&"a".repeat(999)).is_err());

        assert!(validate_mailbox_name("INBOX/Sub").is_ok());
        assert!(validate_mailbox_name("INBOX\r\nLOGOUT").is_err());
        assert!(validate_mailbox_name("INBOX\n").is_err());
        assert!(validate_mailbox_name("INBOX\0").is_err());

        assert!(validate_sequence_set("1:*").is_ok());
        assert!(validate_sequence_set("1,3:5,42").is_ok());
        assert!(validate_sequence_set("").is_err());
        assert!(validate_sequence_set("1 2").is_err());
        assert!(validate_sequence_set("1) (BODY[]").is_err());
        assert!(validate_sequence_set("0:5").is_err());

        assert!(validate_flag_token("\\Seen").is_ok());
        assert!(validate_flag_token("$Forwarded").is_ok());
        assert!(validate_flag_token("").is_err());
        assert!(validate_flag_token("\\").is_err());
        assert!(validate_flag_token("\\Seen) (BODY").is_err());
        assert!(validate_flag_token("\\Seen\r\n").is_err());
    }

    #[test]
    fn bodystructure_paren_depth_guard_blocks_deep_nesting() {
        let deep = format!(
            "* 1 FETCH (UID 1 BODYSTRUCTURE {} PREVIEW \"hi\")\r\n",
            "(".repeat(MAX_BODYSTRUCTURE_DEPTH + 5) + &")".repeat(MAX_BODYSTRUCTURE_DEPTH + 5)
        );
        assert!(exceeds_paren_depth(
            deep.as_bytes(),
            MAX_BODYSTRUCTURE_DEPTH
        ));
        assert_eq!(preview_in(deep.as_bytes()), None);

        // Parentheses inside quoted strings must not trigger false positive.
        let quoted = format!(
            "* 1 FETCH (UID 1 PREVIEW \"{}\")\r\n",
            "(".repeat(MAX_BODYSTRUCTURE_DEPTH + 10)
        );
        assert!(!exceeds_paren_depth(
            quoted.as_bytes(),
            MAX_BODYSTRUCTURE_DEPTH
        ));
        assert!(preview_in(quoted.as_bytes()).is_some());

        // Trailing truncated bytes from a subsequent FETCH in the same read buffer
        // must not cause exceeds_paren_depth to reject the complete leading FETCH.
        let buffered = concat!(
            "* 1 FETCH (UID 1 PREVIEW {5}\r\nhello)\r\n",
            "* 2 FETCH (UID 2 BODY[HEADER.FIELDS (SUBJECT)] {300}\r\nSubject: truncated"
        );
        assert!(!exceeds_paren_depth(
            buffered.as_bytes(),
            MAX_BODYSTRUCTURE_DEPTH
        ));
        assert_eq!(preview_in(buffered.as_bytes()).as_deref(), Some("hello"));
    }

    #[tokio::test]
    async fn read_line_reads_crlf_and_enforces_max_length() {
        use tokio::io::AsyncWriteExt;
        use tokio::net::TcpListener;

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            socket
                .write_all(b"* OK Gimap ready\r\na0 OK Begin TLS\r\n")
                .await
                .unwrap();
        });

        let mut client = TcpStream::connect(addr).await.unwrap();
        assert_eq!(read_line(&mut client).await.unwrap(), "* OK Gimap ready");
        assert_eq!(read_line(&mut client).await.unwrap(), "a0 OK Begin TLS");
        server.await.unwrap();

        let long_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let long_addr = long_listener.local_addr().unwrap();
        let long_server = tokio::spawn(async move {
            let (mut socket, _) = long_listener.accept().await.unwrap();
            let oversized = vec![b'A'; 9000];
            let _ = socket.write_all(&oversized).await;
        });

        let mut long_client = TcpStream::connect(long_addr).await.unwrap();
        let err = read_line(&mut long_client).await.unwrap_err();
        assert!(matches!(err, Error::Server(msg) if msg == "response line too long"));
        long_server.await.unwrap();
    }

    #[test]
    fn summary_header_fields_requests_list_id_and_mailing_list() {
        let fields: Vec<&str> = SUMMARY_HEADER_FIELDS.split_whitespace().collect();
        assert!(fields.contains(&"LIST-ID"));
        assert!(fields.contains(&"MAILING-LIST"));
    }

    #[test]
    fn builds_imap_search_query_for_structured_and_text_filters() {
        let parsed = ParsedSearchQuery::parse(
            "invoice from:billing@stripe.com is:unread is:starred after:2026-01-10 before:2026-06-01",
        );
        let full = build_imap_search_query(&parsed, ImapSearchMode::Full).unwrap();
        assert_eq!(
            full,
            "UNDELETED FROM \"billing@stripe.com\" UNSEEN FLAGGED SINCE 10-Jan-2026 BEFORE 01-Jun-2026 TEXT \"invoice\""
        );
        let fallback =
            build_imap_search_query(&parsed, ImapSearchMode::AsciiHeaderFallback).unwrap();
        assert_eq!(
            fallback,
            "UNDELETED FROM \"billing@stripe.com\" UNSEEN FLAGGED SINCE 10-Jan-2026 BEFORE 01-Jun-2026 OR SUBJECT \"invoice\" FROM \"invoice\""
        );
    }

    #[test]
    fn imap_search_query_handles_utf8_and_fallback_guardrails() {
        let cjk = ParsedSearchQuery::parse("发票");
        let full = build_imap_search_query(&cjk, ImapSearchMode::Full).unwrap();
        assert_eq!(full, "CHARSET UTF-8 UNDELETED TEXT \"发票\"");
        // Purely non-ASCII query has no ASCII criteria left in fallback mode -> None (never dumps all mail).
        assert_eq!(
            build_imap_search_query(&cjk, ImapSearchMode::AsciiHeaderFallback),
            None
        );

        let mixed = ParsedSearchQuery::parse("发票 from:alice@example.com");
        let fallback =
            build_imap_search_query(&mixed, ImapSearchMode::AsciiHeaderFallback).unwrap();
        assert_eq!(fallback, "UNDELETED FROM \"alice@example.com\"");
    }

    #[test]
    fn imap_search_query_strips_crlf_injection() {
        let parsed = ParsedSearchQuery::parse("hello\r\nLOGOUT");
        let full = build_imap_search_query(&parsed, ImapSearchMode::Full).unwrap();
        assert!(!full.contains('\r') && !full.contains('\n'));
    }

    #[test]
    fn decodes_rfc3501_modified_utf7_mailbox_names() {
        assert_eq!(decode_utf7_imap("INBOX"), "INBOX");
        assert_eq!(decode_utf7_imap("R&D"), "R&D");
        assert_eq!(decode_utf7_imap("R&-D"), "R&D");
        assert_eq!(decode_utf7_imap("Envoy&AOk-s"), "Envoyés");
        assert_eq!(
            decode_utf7_imap("&AMk-l&AOk-ments envoy&AOk-s"),
            "Éléments envoyés"
        );
        assert_eq!(decode_utf7_imap("&UXZO1mWHTvZZOQ-"), "其他文件夹");
        assert_eq!(decode_utf7_imap("&XfJT0ZABkK5O9g-"), "已发送邮件");
        assert_eq!(decode_utf7_imap("A&B-C"), "A&B-C");
        assert_eq!(decode_utf7_imap("foo&bar"), "foo&bar");
    }

    #[test]
    fn encodes_and_round_trips_rfc3501_modified_utf7_mailbox_names() {
        for sample in [
            "Receipts",
            "R&D",
            "Envoyés",
            "Éléments envoyés",
            "其他文件夹",
            "已发送邮件",
            "Work & Projects (2026)",
        ] {
            let encoded = encode_utf7_imap(sample);
            assert!(encoded.is_ascii(), "encoded should be ASCII: {encoded}");
            assert_eq!(decode_utf7_imap(&encoded), sample);
        }
        assert_eq!(encode_utf7_imap("R&D"), "R&-D");
        assert_eq!(encode_utf7_imap("Envoyés"), "Envoy&AOk-s");
        assert_eq!(encode_utf7_imap("其他文件夹"), "&UXZO1mWHTvZZOQ-");
    }

    #[test]
    fn validates_folder_leaf_names_against_blank_control_and_delimiter() {
        assert!(validate_folder_leaf_name("Receipts", Some("/")).is_ok());
        assert!(validate_folder_leaf_name("Q4 Projects", Some("/")).is_ok());
        assert!(validate_folder_leaf_name("Work.2026", Some("/")).is_ok());
        assert!(validate_folder_leaf_name("", Some("/")).is_err());
        assert!(validate_folder_leaf_name("   ", Some("/")).is_err());
        assert!(validate_folder_leaf_name("Bad\nName", Some("/")).is_err());
        assert!(validate_folder_leaf_name("Bad\tName", Some("/")).is_err());
        assert!(validate_folder_leaf_name("Work/Q4", Some("/")).is_err());
        assert!(validate_folder_leaf_name("Work.Q4", Some(".")).is_err());
        assert!(validate_folder_leaf_name("Work/Q4", None).is_err());
        assert!(validate_non_empty_mailbox_name("").is_err());
        assert!(validate_non_empty_mailbox_name("   ").is_err());
        assert!(validate_non_empty_mailbox_name("Work\x07").is_err());
        assert!(validate_non_empty_mailbox_name("Work/Q4").is_ok());
    }

    #[test]
    fn parses_pinned_custom_keyword_case_insensitively() {
        let flags = flags_from(
            [
                Flag::Seen,
                Flag::Custom(std::borrow::Cow::Borrowed("$Pinned")),
            ]
            .into_iter(),
        );
        assert!(flags.seen);
        assert!(flags.pinned);
        assert!(!flags.flagged);

        let lower = flags_from([Flag::Custom(std::borrow::Cow::Borrowed("$pinned"))].into_iter());
        assert!(lower.pinned);

        let unrelated =
            flags_from([Flag::Custom(std::borrow::Cow::Borrowed("$Forwarded"))].into_iter());
        assert!(!unrelated.pinned);
    }

    #[test]
    fn detects_permanent_flags_support_for_pinned_keyword() {
        assert!(permanent_flags_support_pinned(&[
            Flag::Seen,
            Flag::Flagged,
            Flag::MayCreate,
        ]));
        assert!(permanent_flags_support_pinned(&[
            Flag::Seen,
            Flag::Custom(std::borrow::Cow::Borrowed("$Pinned")),
        ]));
        assert!(!permanent_flags_support_pinned(&[
            Flag::Seen,
            Flag::Flagged,
            Flag::Answered,
        ]));
        assert!(!permanent_flags_support_pinned(&[]));
    }

    #[test]
    fn host_fallback_set_tracks_raw_host_entries() {
        let set = HostFallbackSet::new();
        assert!(!set.contains("imap.example.com"));

        set.insert("imap.example.com");
        assert!(set.contains("imap.example.com"));
        assert!(!set.contains("IMAP.EXAMPLE.COM"));
        assert!(!set.contains("imap.other.com"));
    }

    #[test]
    fn host_fallback_set_recovers_from_poisoned_mutex() {
        let set = HostFallbackSet::new();
        set.insert("before.example.com");

        let panic_result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let _guard = set.0.lock().unwrap();
            panic!("intentional mutex poison");
        }));
        assert!(panic_result.is_err());
        assert!(set.0.is_poisoned());

        assert!(set.contains("before.example.com"));
        set.insert("after.example.com");
        assert!(set.contains("after.example.com"));
        assert!(!set.contains("missing.example.com"));
    }

    #[test]
    fn is_parse_error_matches_only_network_and_server_parse_messages() {
        assert!(is_parse_error(&Error::Network(
            "unreadable server response (during parsing BODYSTRUCTURE)".into()
        )));
        assert!(is_parse_error(&Error::Server(
            "failed during parsing fetch response".into()
        )));

        assert!(!is_parse_error(&Error::Network("timed out".into())));
        assert!(!is_parse_error(&Error::Server("NO invalid command".into())));
        assert!(!is_parse_error(&Error::Storage(
            "during parsing local cache".into()
        )));
        assert!(!is_parse_error(&Error::InvalidInput(
            "during parsing query".into()
        )));
        assert!(!is_parse_error(&Error::Auth));
        assert!(!is_parse_error(&Error::NotFound));
        assert!(!is_parse_error(&Error::Cancelled));
        assert!(!is_parse_error(&Error::AccountExists));
    }

    async fn spawn_selection_mock_server(
        server_stream: tokio::io::DuplexStream,
    ) -> tokio::task::JoinHandle<Vec<String>> {
        tokio::spawn(async move {
            use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
            let mut reader = BufReader::new(server_stream);
            reader
                .get_mut()
                .write_all(b"* OK mock ready\r\n")
                .await
                .unwrap();
            let mut commands = Vec::new();
            let mut line = String::new();
            while reader.read_line(&mut line).await.unwrap() > 0 {
                let trimmed = line.trim_end().to_string();
                let tag = trimmed.split_whitespace().next().unwrap_or("A").to_string();
                let upper = trimmed.to_ascii_uppercase();
                commands.push(trimmed.clone());
                if upper.contains(" SELECT ") {
                    if trimmed.contains("Missing") {
                        reader
                            .get_mut()
                            .write_all(
                                format!("{tag} NO [NONEXISTENT] no such mailbox\r\n").as_bytes(),
                            )
                            .await
                            .unwrap();
                    } else {
                        let (uid_validity, perm_flags) = if trimmed.contains("INBOX") {
                            (101, "\\Seen \\Flagged $Pinned")
                        } else if trimmed.contains("Archive") {
                            (202, "\\Seen \\Flagged")
                        } else if trimmed.contains("Work") {
                            (303, "\\Seen")
                        } else if trimmed.contains("Projects") {
                            (404, "\\Seen \\*")
                        } else {
                            (505, "\\Seen")
                        };
                        let response = format!(
                            "* 3 EXISTS\r\n\
                             * OK [UIDVALIDITY {uid_validity}] UIDs valid\r\n\
                             * OK [PERMANENTFLAGS ({perm_flags})] Permanent flags\r\n\
                             {tag} OK [READ-WRITE] SELECT completed\r\n"
                        );
                        reader
                            .get_mut()
                            .write_all(response.as_bytes())
                            .await
                            .unwrap();
                    }
                } else {
                    reader
                        .get_mut()
                        .write_all(format!("{tag} OK done\r\n").as_bytes())
                        .await
                        .unwrap();
                }
                line.clear();
            }
            commands
        })
    }

    #[tokio::test]
    async fn ensure_selected_caches_uidvalidity_and_skips_redundant_select() {
        let (client_stream, server_stream) = tokio::io::duplex(8192);
        let server = spawn_selection_mock_server(server_stream).await;

        let client = async_imap::Client::new(client_stream);
        let mut session = client.login("user", "pass").await.unwrap();
        let mut poisoned = false;
        let mut selected = None;
        let caps = Capabilities {
            uidplus: true,
            ..Capabilities::default()
        };

        // Repeated operations on the same mailbox must only SELECT once.
        for uid in [10u32, 11, 12] {
            ensure_selected_on_session(&mut session, &mut poisoned, &mut selected, "INBOX", false)
                .await
                .unwrap();
            assert_eq!(
                selected,
                Some(SelectedMailbox {
                    name: "INBOX".into(),
                    uid_validity: Some(101),
                    supports_pinned_keyword: true,
                })
            );
            delete_messages_on_session(&mut session, &mut poisoned, &caps, &[uid])
                .await
                .unwrap();
        }

        // Switching to a different mailbox must issue a new SELECT and update cached state.
        ensure_selected_on_session(&mut session, &mut poisoned, &mut selected, "Archive", false)
            .await
            .unwrap();
        ensure_selected_on_session(&mut session, &mut poisoned, &mut selected, "Archive", false)
            .await
            .unwrap();
        assert_eq!(
            selected,
            Some(SelectedMailbox {
                name: "Archive".into(),
                uid_validity: Some(202),
                supports_pinned_keyword: false,
            })
        );

        drop(session);
        let commands = server.await.unwrap();
        let inbox_selects = commands
            .iter()
            .filter(|cmd| cmd.to_ascii_uppercase().contains(" SELECT ") && cmd.contains("INBOX"))
            .count();
        let archive_selects = commands
            .iter()
            .filter(|cmd| cmd.to_ascii_uppercase().contains(" SELECT ") && cmd.contains("Archive"))
            .count();
        assert_eq!(
            inbox_selects, 1,
            "repeated operations on INBOX must not issue redundant SELECTs: {commands:?}"
        );
        assert_eq!(
            archive_selects, 1,
            "switching to Archive must issue exactly one SELECT: {commands:?}"
        );
    }

    #[tokio::test]
    async fn rename_delete_and_failed_select_clear_cached_selection() {
        let (client_stream, server_stream) = tokio::io::duplex(8192);
        let server = spawn_selection_mock_server(server_stream).await;

        let client = async_imap::Client::new(client_stream);
        let mut session = client.login("user", "pass").await.unwrap();
        let mut poisoned = false;
        let mut selected = None;

        ensure_selected_on_session(&mut session, &mut poisoned, &mut selected, "Work", false)
            .await
            .unwrap();
        assert_eq!(
            selected.as_ref().and_then(|item| item.uid_validity),
            Some(303)
        );

        // Renaming an unrelated mailbox keeps cached selection intact.
        rename_mailbox_on_session(
            &mut session,
            &mut poisoned,
            &mut selected,
            "Other",
            "Other2",
        )
        .await
        .unwrap();
        assert_eq!(
            selected.as_ref().map(|item| item.name.as_str()),
            Some("Work")
        );

        // Renaming the selected mailbox clears cached selection.
        rename_mailbox_on_session(
            &mut session,
            &mut poisoned,
            &mut selected,
            "Work",
            "Projects",
        )
        .await
        .unwrap();
        assert_eq!(selected, None);

        // Re-selecting after rename populates fresh UIDVALIDITY.
        ensure_selected_on_session(
            &mut session,
            &mut poisoned,
            &mut selected,
            "Projects",
            false,
        )
        .await
        .unwrap();
        assert_eq!(
            selected,
            Some(SelectedMailbox {
                name: "Projects".into(),
                uid_validity: Some(404),
                supports_pinned_keyword: true,
            })
        );

        // Deleting the selected mailbox switches to INBOX and updates cached state.
        delete_mailbox_on_session(
            &mut session,
            &mut poisoned,
            &mut selected,
            "Projects",
            false,
        )
        .await
        .unwrap();
        assert_eq!(
            selected,
            Some(SelectedMailbox {
                name: "INBOX".into(),
                uid_validity: Some(101),
                supports_pinned_keyword: true,
            })
        );

        // Failed SELECT must clear cached selection rather than leaving stale INBOX state.
        let err = select_on_session(&mut session, &mut poisoned, &mut selected, "Missing", false)
            .await
            .unwrap_err();
        assert!(matches!(err, Error::Server(_)), "unexpected error: {err:?}");
        assert_eq!(selected, None);

        // Subsequent ensure_selected for INBOX must issue a new SELECT after failure.
        ensure_selected_on_session(&mut session, &mut poisoned, &mut selected, "INBOX", false)
            .await
            .unwrap();
        assert_eq!(
            selected.as_ref().and_then(|item| item.uid_validity),
            Some(101)
        );

        drop(session);
        let commands = server.await.unwrap();
        let inbox_selects = commands
            .iter()
            .filter(|cmd| cmd.to_ascii_uppercase().contains(" SELECT ") && cmd.contains("INBOX"))
            .count();
        assert_eq!(
            inbox_selects, 2,
            "expected one INBOX SELECT during delete and one after failed SELECT: {commands:?}"
        );
    }

    #[tokio::test]
    async fn standard_and_preview_summary_fetches_extract_body_parts() {
        use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

        let bodystructure = concat!(
            "((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 12 1 NIL NIL NIL NIL)",
            "(\"APPLICATION\" \"PDF\" (\"NAME\" \"report.pdf\") NIL NIL \"BASE64\" 4096 NIL ",
            "(\"ATTACHMENT\" (\"FILENAME\" \"report.pdf\")) NIL NIL) ",
            "\"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL)"
        );

        // 1. PREVIEW summary fetch populates body_parts alongside has_attachment/has_calendar.
        let (client_stream, server_stream) = tokio::io::duplex(64 * 1024);
        let bs_preview = bodystructure.to_owned();
        let preview_server = tokio::spawn(async move {
            let (read_half, mut write_half) = tokio::io::split(server_stream);
            let mut reader = BufReader::new(read_half);
            write_half.write_all(b"* OK ready\r\n").await.unwrap();
            let mut line = String::new();
            while reader.read_line(&mut line).await.unwrap() > 0 {
                let trimmed = line.trim().to_owned();
                let tag = trimmed.split_whitespace().next().unwrap_or("A0").to_owned();
                if trimmed.contains("UID FETCH") {
                    let header = b"Subject: Quarterly Report\r\n\r\n";
                    let response = format!(
                        "* 1 FETCH (UID 42 FLAGS (\\Seen) RFC822.SIZE 262144 BODYSTRUCTURE {bs_preview} \
                         BODY[HEADER.FIELDS (MESSAGE-ID IN-REPLY-TO REFERENCES SUBJECT FROM TO CC REPLY-TO DATE CONTENT-TYPE LIST-ID LIST-UNSUBSCRIBE LIST-UNSUBSCRIBE-POST X-MAILER AUTHENTICATION-RESULTS ARC-AUTHENTICATION-RESULTS RECEIVED PRECEDENCE AUTO-SUBMITTED X-AUTORESPONSE-SUPPRESS X-ORIG-SENDER RETURN-PATH SENDER X-SENDER)] {{{}}}\r\n{} PREVIEW \"Attached report\")\r\n{tag} OK done\r\n",
                        header.len(),
                        std::str::from_utf8(header).unwrap(),
                    );
                    write_half.write_all(response.as_bytes()).await.unwrap();
                } else {
                    write_half
                        .write_all(format!("{tag} OK done\r\n").as_bytes())
                        .await
                        .unwrap();
                }
                line.clear();
            }
        });

        let client = async_imap::Client::new(client_stream);
        let mut session = client.login("user", "pass").await.unwrap();
        let preview_summaries = fetch_summaries_with_preview(&mut session, &[42], true)
            .await
            .unwrap();
        drop(session);
        preview_server.await.unwrap();

        assert_eq!(preview_summaries.len(), 1);
        let preview_summary = &preview_summaries[0];
        assert_eq!(preview_summary.uid, 42);
        assert_eq!(preview_summary.has_attachment, Some(true));
        let preview_parts = preview_summary
            .body_parts
            .as_ref()
            .expect("PREVIEW summary fetch must populate body_parts");
        assert_eq!(preview_parts.len(), 2);
        assert_eq!(preview_parts[0].section, "1");
        assert_eq!(preview_parts[0].mime_type, "text/plain");
        assert!(!preview_parts[0].is_attachment);
        assert_eq!(preview_parts[1].section, "2");
        assert_eq!(preview_parts[1].mime_type, "application/pdf");
        assert_eq!(preview_parts[1].filename.as_deref(), Some("report.pdf"));
        assert!(preview_parts[1].is_attachment);

        // 2. Standard UID FETCH response also populates body_parts via fetch.bodystructure().
        let (client_stream2, server_stream2) = tokio::io::duplex(64 * 1024);
        let bs_standard = bodystructure.to_owned();
        let std_server = tokio::spawn(async move {
            let (read_half, mut write_half) = tokio::io::split(server_stream2);
            let mut reader = BufReader::new(read_half);
            write_half.write_all(b"* OK ready\r\n").await.unwrap();
            let mut line = String::new();
            while reader.read_line(&mut line).await.unwrap() > 0 {
                let trimmed = line.trim().to_owned();
                let tag = trimmed.split_whitespace().next().unwrap_or("A0").to_owned();
                if trimmed.contains("UID FETCH") {
                    let response = format!(
                        "* 1 FETCH (UID 43 FLAGS () RFC822.SIZE 262144 BODYSTRUCTURE {bs_standard})\r\n{tag} OK done\r\n"
                    );
                    write_half.write_all(response.as_bytes()).await.unwrap();
                } else {
                    write_half
                        .write_all(format!("{tag} OK done\r\n").as_bytes())
                        .await
                        .unwrap();
                }
                line.clear();
            }
        });

        let client2 = async_imap::Client::new(client_stream2);
        let mut session2 = client2.login("user", "pass").await.unwrap();
        let fetches: Vec<Fetch> = session2
            .uid_fetch("43", "(UID FLAGS RFC822.SIZE BODYSTRUCTURE)")
            .await
            .unwrap()
            .try_collect()
            .await
            .unwrap();
        drop(session2);
        std_server.await.unwrap();

        assert_eq!(fetches.len(), 1);
        let std_parts = fetches[0]
            .bodystructure()
            .and_then(body_structure_parts)
            .expect("standard summary fetch must extract body_parts");
        assert_eq!(std_parts, *preview_parts);
    }
}
