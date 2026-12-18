use std::time::Duration;

use lettre::address::Envelope;
use lettre::transport::smtp::authentication::{Credentials, Mechanism};
use lettre::{AsyncSmtpTransport, AsyncTransport, Tokio1Executor};
use mail_model::{Credential, Error, Result, Security, ServerEndpoint};

#[cfg(all(feature = "test-ca", not(debug_assertions)))]
compile_error!("test-ca cannot be enabled in release builds");

const TIMEOUT: Duration = Duration::from_secs(60);
const SEND_TIMEOUT: Duration = Duration::from_secs(120);

fn transport(
    endpoint: &ServerEndpoint,
    username: &str,
    credential: &Credential,
) -> Result<AsyncSmtpTransport<Tokio1Executor>> {
    let builder = match endpoint.security {
        Security::Tls => AsyncSmtpTransport::<Tokio1Executor>::relay(&endpoint.host),
        Security::StartTls => AsyncSmtpTransport::<Tokio1Executor>::starttls_relay(&endpoint.host),
    }
    .map_err(|error| Error::InvalidInput(error.to_string()))?;
    #[cfg(feature = "test-ca")]
    let builder = match option_env!("OPENMAILBOX_TEST_CA") {
        Some(pem) => {
            use lettre::transport::smtp::client::{Certificate, Tls, TlsParameters};
            let certificate = Certificate::from_pem(pem.as_bytes())
                .map_err(|error| Error::InvalidInput(error.to_string()))?;
            let parameters = TlsParameters::builder(endpoint.host.clone())
                .add_root_certificate(certificate)
                .build_rustls()
                .map_err(|error| Error::InvalidInput(error.to_string()))?;
            builder.tls(match endpoint.security {
                Security::Tls => Tls::Wrapper(parameters),
                Security::StartTls => Tls::Required(parameters),
            })
        }
        None => builder,
    };
    let builder = builder.port(endpoint.port).timeout(Some(TIMEOUT));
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
    let transport = transport(endpoint, username, credential)?;
    let connected = tokio::time::timeout(TIMEOUT, transport.test_connection())
        .await
        .map_err(|_| Error::Network("SMTP connection timed out".into()))?
        .map_err(map_error)?;
    if connected {
        Ok(())
    } else {
        Err(Error::Network("SMTP server unreachable".into()))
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
    let transport = transport(endpoint, username, credential)?;
    tokio::time::timeout(SEND_TIMEOUT, transport.send_raw(&envelope, raw))
        .await
        .map_err(|_| Error::Network("SMTP send timed out".into()))?
        .map_err(map_error)?;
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
}
