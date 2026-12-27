use std::io;
use std::net::SocketAddr;
use std::pin::Pin;
use std::task::{Context, Poll};
use std::time::Duration;

use lettre::address::Envelope;
use lettre::transport::smtp::authentication::{Credentials, Mechanism};
use lettre::transport::smtp::client::{AsyncSmtpConnection, AsyncTokioStream, TlsParameters};
use lettre::transport::smtp::extension::ClientId;
use lettre::{AsyncSmtpTransport, AsyncTransport, Tokio1Executor};
use mail_model::{Credential, Error, Result, Security, ServerEndpoint};
use rustls::pki_types::ServerName;
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
use tokio::net::TcpStream;
use tokio_rustls::client::TlsStream;

const TIMEOUT: Duration = Duration::from_secs(60);
const SEND_TIMEOUT: Duration = Duration::from_secs(120);

#[derive(Debug)]
struct SmtpTlsStream(TlsStream<TcpStream>);

impl AsyncRead for SmtpTlsStream {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        Pin::new(&mut self.0).poll_read(cx, buf)
    }
}

impl AsyncWrite for SmtpTlsStream {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        Pin::new(&mut self.0).poll_write(cx, buf)
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.0).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.0).poll_shutdown(cx)
    }
}

impl AsyncTokioStream for SmtpTlsStream {
    fn peer_addr(&self) -> io::Result<SocketAddr> {
        self.0.get_ref().0.peer_addr()
    }
}

fn build_tls_parameters(host: &str) -> Result<TlsParameters> {
    let builder = TlsParameters::builder(host.to_owned());
    #[cfg(feature = "test-ca")]
    let builder = match option_env!("OPENMAILBOX_TEST_CA") {
        Some(pem) => {
            use lettre::transport::smtp::client::Certificate;
            let certificate = Certificate::from_pem(pem.as_bytes())
                .map_err(|error| Error::InvalidInput(error.to_string()))?;
            builder.add_root_certificate(certificate)
        }
        None => builder,
    };
    builder
        .build_rustls()
        .map_err(|error| Error::InvalidInput(error.to_string()))
}

fn with_route(error: Error, endpoint: &ServerEndpoint, via: &str) -> Error {
    match error {
        Error::Network(message) => Error::Network(format!(
            "{message} [{}:{} via={via}]",
            endpoint.host, endpoint.port
        )),
        other => other,
    }
}

async fn connect_proxy_tunnel(
    proxy: &mail_model::HttpProxy,
    endpoint: &ServerEndpoint,
) -> Result<Option<(TcpStream, String)>> {
    let mut stream = match TcpStream::connect((proxy.host.as_str(), proxy.port)).await {
        Ok(stream) => stream,
        Err(error) if error.kind() == io::ErrorKind::ConnectionRefused => return Ok(None),
        Err(error) => {
            return Err(Error::Network(format!(
                "{error} [{}:{} via=proxy({}:{})]",
                endpoint.host, endpoint.port, proxy.host, proxy.port
            )));
        }
    };
    let via = format!("proxy({}:{})", proxy.host, proxy.port);
    proto_transport::http_connect_tunnel(&mut stream, &endpoint.host, endpoint.port)
        .await
        .map_err(|error| with_route(error, endpoint, &via))?;
    Ok(Some((stream, via)))
}

async fn connect_proxied_transport(
    stream: TcpStream,
    endpoint: &ServerEndpoint,
    via: &str,
) -> Result<AsyncSmtpConnection> {
    let hello = ClientId::default();
    match endpoint.security {
        Security::Tls => {
            let server_name = ServerName::try_from(endpoint.host.clone())
                .map_err(|error| Error::InvalidInput(error.to_string()))?;
            let tls_stream = proto_transport::tls_connector()
                .connect(server_name, stream)
                .await
                .map_err(|error| with_route(Error::Network(error.to_string()), endpoint, via))?;
            AsyncSmtpConnection::connect_with_transport(Box::new(SmtpTlsStream(tls_stream)), &hello)
                .await
                .map_err(|error| with_route(map_error(error), endpoint, via))
        }
        Security::StartTls => {
            let mut connection =
                AsyncSmtpConnection::connect_with_transport(Box::new(stream), &hello)
                    .await
                    .map_err(|error| with_route(map_error(error), endpoint, via))?;
            if !connection.can_starttls() {
                return Err(with_route(
                    Error::Network("SMTP server does not support STARTTLS".into()),
                    endpoint,
                    via,
                ));
            }
            let tls_parameters = build_tls_parameters(&endpoint.host)?;
            connection
                .starttls(tls_parameters, &hello)
                .await
                .map_err(|error| with_route(map_error(error), endpoint, via))?;
            Ok(connection)
        }
    }
}

async fn connect_proxied_smtp(
    stream: TcpStream,
    endpoint: &ServerEndpoint,
    username: &str,
    credential: &Credential,
    via: &str,
) -> Result<AsyncSmtpConnection> {
    let mut connection = connect_proxied_transport(stream, endpoint, via).await?;
    let (credentials, mechanisms): (Credentials, &[Mechanism]) = match credential {
        Credential::Password(password) => (
            Credentials::new(username.to_owned(), password.to_owned()),
            &[Mechanism::Plain, Mechanism::Login],
        ),
        Credential::AccessToken(token) | Credential::OAuthBearer(token) => (
            Credentials::new(username.to_owned(), token.to_owned()),
            &[Mechanism::Xoauth2],
        ),
    };
    connection
        .auth(mechanisms, &credentials)
        .await
        .map_err(|error| with_route(map_error(error), endpoint, via))?;
    Ok(connection)
}

fn transport_builder(
    endpoint: &ServerEndpoint,
) -> Result<lettre::transport::smtp::AsyncSmtpTransportBuilder> {
    let builder = match endpoint.security {
        Security::Tls => AsyncSmtpTransport::<Tokio1Executor>::relay(&endpoint.host),
        Security::StartTls => AsyncSmtpTransport::<Tokio1Executor>::starttls_relay(&endpoint.host),
    }
    .map_err(|error| Error::InvalidInput(error.to_string()))?;
    #[cfg(feature = "test-ca")]
    let builder = if option_env!("OPENMAILBOX_TEST_CA").is_some() {
        use lettre::transport::smtp::client::Tls;
        let parameters = build_tls_parameters(&endpoint.host)?;
        builder.tls(match endpoint.security {
            Security::Tls => Tls::Wrapper(parameters),
            Security::StartTls => Tls::Required(parameters),
        })
    } else {
        builder
    };
    Ok(builder.port(endpoint.port).timeout(Some(TIMEOUT)))
}

fn transport(
    endpoint: &ServerEndpoint,
    username: &str,
    credential: &Credential,
) -> Result<AsyncSmtpTransport<Tokio1Executor>> {
    let builder = transport_builder(endpoint)?;
    Ok(match credential {
        Credential::Password(password) => {
            builder.credentials(Credentials::new(username.to_owned(), password.to_owned()))
        }
        Credential::AccessToken(token) | Credential::OAuthBearer(token) => builder
            .credentials(Credentials::new(username.to_owned(), token.to_owned()))
            .authentication(vec![Mechanism::Xoauth2]),
    }
    .build())
}

fn map_error(error: lettre::transport::smtp::Error) -> Error {
    if error.is_permanent() {
        let message = error.to_string();
        if error
            .status()
            .is_some_and(|code| code.to_string().starts_with("53"))
        {
            return rejection(message);
        }
        return Error::Server(message);
    }

    Error::Network(error.to_string())
}

fn rejection(message: String) -> Error {
    if message.contains("5.7.139") {
        Error::Server(message)
    } else {
        Error::Auth
    }
}

fn validate_crlf(raw: &[u8]) -> Result<()> {
    let mut i = 0;
    while i < raw.len() {
        match raw[i] {
            b'\r' => {
                if raw.get(i + 1) != Some(&b'\n') {
                    return Err(Error::InvalidInput(
                        "SMTP message contains bare CR without LF".into(),
                    ));
                }
                i += 2;
            }
            b'\n' => {
                return Err(Error::InvalidInput(
                    "SMTP message contains bare LF without CR".into(),
                ));
            }
            _ => i += 1,
        }
    }
    Ok(())
}

pub async fn verify(
    endpoint: &ServerEndpoint,
    username: &str,
    credential: &Credential,
) -> Result<()> {
    let mut via = "direct".to_owned();
    if let Some(proxy) = mail_model::http_proxy_for(&endpoint.host, endpoint.port) {
        let outcome = tokio::time::timeout(TIMEOUT, async {
            let Some((stream, proxy_via)) = connect_proxy_tunnel(&proxy, endpoint).await? else {
                return Ok(None);
            };
            let mut connection =
                connect_proxied_smtp(stream, endpoint, username, credential, &proxy_via).await?;
            let connected = connection.test_connected().await;
            let _ = connection.quit().await;
            Ok(Some((connected, proxy_via)))
        })
        .await
        .map_err(|_| {
            with_route(
                Error::Network("SMTP connection timed out".into()),
                endpoint,
                &format!("proxy({}:{})", proxy.host, proxy.port),
            )
        })??;
        if let Some((connected, proxy_via)) = outcome {
            return if connected {
                Ok(())
            } else {
                Err(with_route(
                    Error::Network("SMTP server unreachable".into()),
                    endpoint,
                    &proxy_via,
                ))
            };
        }
        via = "direct-fallback".to_owned();
    }

    let transport = transport(endpoint, username, credential)?;
    let connected = tokio::time::timeout(TIMEOUT, transport.test_connection())
        .await
        .map_err(|_| {
            with_route(
                Error::Network("SMTP connection timed out".into()),
                endpoint,
                &via,
            )
        })?
        .map_err(|error| with_route(map_error(error), endpoint, &via))?;
    if connected {
        Ok(())
    } else {
        Err(with_route(
            Error::Network("SMTP server unreachable".into()),
            endpoint,
            &via,
        ))
    }
}

pub async fn probe(endpoint: &ServerEndpoint) -> Result<()> {
    let mut via = "direct".to_owned();
    if let Some(proxy) = mail_model::http_proxy_for(&endpoint.host, endpoint.port) {
        let outcome = tokio::time::timeout(TIMEOUT, async {
            let Some((stream, proxy_via)) = connect_proxy_tunnel(&proxy, endpoint).await? else {
                return Ok(None);
            };
            let mut connection = connect_proxied_transport(stream, endpoint, &proxy_via).await?;
            let connected = connection.test_connected().await;
            let _ = connection.quit().await;
            Ok(Some((connected, proxy_via)))
        })
        .await
        .map_err(|_| {
            with_route(
                Error::Network("SMTP connection timed out".into()),
                endpoint,
                &format!("proxy({}:{})", proxy.host, proxy.port),
            )
        })??;
        if let Some((connected, proxy_via)) = outcome {
            return if connected {
                Ok(())
            } else {
                Err(with_route(
                    Error::Network("SMTP server unreachable".into()),
                    endpoint,
                    &proxy_via,
                ))
            };
        }
        via = "direct-fallback".to_owned();
    }

    let transport: AsyncSmtpTransport<Tokio1Executor> = transport_builder(endpoint)?.build();
    let connected = tokio::time::timeout(TIMEOUT, transport.test_connection())
        .await
        .map_err(|_| {
            with_route(
                Error::Network("SMTP connection timed out".into()),
                endpoint,
                &via,
            )
        })?
        .map_err(|error| with_route(map_error(error), endpoint, &via))?;
    if connected {
        Ok(())
    } else {
        Err(with_route(
            Error::Network("SMTP server unreachable".into()),
            endpoint,
            &via,
        ))
    }
}

pub async fn send(
    endpoint: &ServerEndpoint,
    username: &str,
    credential: &Credential,
    envelope_from: &str,
    recipients: &[String],
    raw: &[u8],
) -> Result<()> {
    validate_crlf(raw)?;
    let parse = |address: &str| {
        address
            .parse()
            .map_err(|_| Error::InvalidInput(format!("invalid address: {address}")))
    };
    let recipients = recipients
        .iter()
        .map(|address| parse(address))
        .collect::<Result<Vec<_>>>()?;
    let envelope = Envelope::new(Some(parse(envelope_from)?), recipients)
        .map_err(|error| Error::InvalidInput(error.to_string()))?;

    let mut via = "direct".to_owned();
    if let Some(proxy) = mail_model::http_proxy_for(&endpoint.host, endpoint.port) {
        let outcome = tokio::time::timeout(SEND_TIMEOUT, async {
            let Some((stream, proxy_via)) = connect_proxy_tunnel(&proxy, endpoint).await? else {
                return Ok(None);
            };
            let mut connection =
                connect_proxied_smtp(stream, endpoint, username, credential, &proxy_via).await?;
            connection
                .send(&envelope, raw)
                .await
                .map_err(|error| with_route(map_error(error), endpoint, &proxy_via))?;
            let _ = connection.quit().await;
            Ok(Some(()))
        })
        .await
        .map_err(|_| {
            with_route(
                Error::Network("SMTP send timed out".into()),
                endpoint,
                &format!("proxy({}:{})", proxy.host, proxy.port),
            )
        })??;
        if outcome.is_some() {
            return Ok(());
        }
        via = "direct-fallback".to_owned();
    }

    let transport = transport(endpoint, username, credential)?;
    tokio::time::timeout(SEND_TIMEOUT, transport.send_raw(&envelope, raw))
        .await
        .map_err(|_| with_route(Error::Network("SMTP send timed out".into()), endpoint, &via))?
        .map_err(|error| with_route(map_error(error), endpoint, &via))?;
    Ok(())
}

#[cfg(test)]
#[path = "../../../tests/proto_smtp/lib.rs"]
mod tests;

#[cfg(test)]
mod security_tests {
    use super::*;

    #[test]
    fn validate_crlf_accepts_rfc5321_crlf_lines() {
        assert!(validate_crlf(b"").is_ok());
        assert!(validate_crlf(b"From: a@example.com\r\nSubject: Hi\r\n\r\nBody\r\n").is_ok());
    }

    #[test]
    fn validate_crlf_rejects_bare_cr_and_bare_lf() {
        assert!(matches!(
            validate_crlf(b"Subject: Hi\n\nBody\n"),
            Err(Error::InvalidInput(_))
        ));
        assert!(matches!(
            validate_crlf(b"Subject: Hi\rBody\r\n"),
            Err(Error::InvalidInput(_))
        ));
        assert!(matches!(
            validate_crlf(b"Body\r"),
            Err(Error::InvalidInput(_))
        ));
        assert!(matches!(
            validate_crlf(b"Body\r\n.\nMAIL FROM:<evil@example.com>\r\n"),
            Err(Error::InvalidInput(_))
        ));
        assert!(matches!(
            validate_crlf(b"Body\r\r\n"),
            Err(Error::InvalidInput(_))
        ));
    }

    #[tokio::test]
    async fn send_rejects_bare_lf_before_network_io() {
        let endpoint = ServerEndpoint {
            host: "127.0.0.1".into(),
            port: 1,
            security: Security::Tls,
        };
        let err = send(
            &endpoint,
            "user@example.com",
            &Credential::Password("secret".into()),
            "user@example.com",
            &["to@example.com".into()],
            b"Subject: Hi\r\n\r\nBody\n.\r\n",
        )
        .await
        .unwrap_err();
        assert!(matches!(err, Error::InvalidInput(_)));
    }

    #[tokio::test]
    async fn connect_proxy_tunnel_reports_route_on_rejection() {
        use tokio::io::AsyncWriteExt;

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let _ = proto_transport::read_until_delimiter(&mut socket, b"\r\n\r\n", 4096, || {
                Error::Network("proxy CONNECT request too large".into())
            })
            .await
            .unwrap();
            socket
                .write_all(b"HTTP/1.1 403 Forbidden\r\n\r\n")
                .await
                .unwrap();
        });

        let proxy = mail_model::HttpProxy {
            host: addr.ip().to_string(),
            port: addr.port(),
            exclusion_list: Vec::new(),
        };
        let endpoint = ServerEndpoint {
            host: "smtp.example.com".into(),
            port: 465,
            security: Security::Tls,
        };
        let err = connect_proxy_tunnel(&proxy, &endpoint).await.unwrap_err();
        let message = err.to_string();
        assert!(
            message.contains(&format!(
                "[smtp.example.com:465 via=proxy({}:{})]",
                proxy.host, proxy.port
            )),
            "unexpected error message: {message}"
        );
        server.await.unwrap();
    }
}
