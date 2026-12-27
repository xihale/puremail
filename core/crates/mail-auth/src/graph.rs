use std::io::Write;
use std::sync::Arc;
use std::time::Duration;

use base64::engine::general_purpose::STANDARD;
use base64::write::EncoderStringWriter;
use mail_model::{Error, Result};
use serde::Deserialize;

const SEND_MAIL_URL: &str = "https://graph.microsoft.com/v1.0/me/sendMail";
const TIMEOUT: Duration = Duration::from_secs(120);

fn request_body(prefix: Option<&[u8]>, mime: &[u8]) -> String {
    let total_len = prefix.map_or(0, <[u8]>::len).saturating_add(mime.len());
    let capacity = base64::encoded_len(total_len, true).unwrap_or(0);
    let mut encoder =
        EncoderStringWriter::from_consumer(String::with_capacity(capacity), &STANDARD);
    if let Some(prefix) = prefix {
        let _ = encoder.write_all(prefix);
    }
    let _ = encoder.write_all(mime);
    encoder.into_inner()
}

#[derive(Deserialize)]
struct ErrorResponse {
    error: ErrorDetail,
}

#[derive(Deserialize)]
struct ErrorDetail {
    message: String,
}

fn send_result(status: u16, body: &str) -> Result<()> {
    match status {
        200..=299 => Ok(()),
        429 | 500.. => Err(Error::Network(format!(
            "Microsoft Graph unavailable ({status})"
        ))),
        _ => Err(Error::Server(
            serde_json::from_str::<ErrorResponse>(body)
                .map(|response| response.error.message)
                .unwrap_or_else(|_| format!("Microsoft Graph refused the message ({status})")),
        )),
    }
}

pub async fn send_mail(access_token: &str, prefix: Option<Vec<u8>>, mime: Arc<[u8]>) -> Result<()> {
    let authorization = format!("Bearer {access_token}");
    let (status, answer) = tokio::task::spawn_blocking(move || {
        let body = request_body(prefix.as_deref(), &mime);
        drop(prefix);
        drop(mime);
        let agent = crate::http::agent(SEND_MAIL_URL, TIMEOUT);
        let mut response = agent
            .post(SEND_MAIL_URL)
            .header("Authorization", &authorization)
            .content_type("text/plain")
            .send(&body)
            .map_err(|error| Error::Network(error.to_string()))?;
        let status = response.status().as_u16();
        let answer = crate::http::read_body(&mut response, crate::http::MAX_RESPONSE_BYTES)
            .unwrap_or_default();
        Ok::<_, Error>((status, answer))
    })
    .await
    .map_err(|error| Error::Network(error.to_string()))??;
    send_result(status, &answer)
}

#[cfg(test)]
#[path = "../../../tests/mail_auth/graph.rs"]
mod tests;
