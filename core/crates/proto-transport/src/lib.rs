#[cfg(all(feature = "test-ca", not(debug_assertions)))]
compile_error!("test-ca cannot be enabled in release builds");

use std::sync::{Arc, LazyLock};

use mail_model::{Error, Result};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio_rustls::TlsConnector;

static TLS_CONNECTOR: LazyLock<TlsConnector> = LazyLock::new(|| {
    #[allow(unused_mut)]
    let mut roots = rustls::RootCertStore {
        roots: webpki_roots::TLS_SERVER_ROOTS.to_vec(),
    };
    #[cfg(feature = "test-ca")]
    if let Some(pem) = option_env!("OPENMAILBOX_TEST_CA") {
        use rustls::pki_types::{CertificateDer, pem::PemObject};
        for certificate in CertificateDer::pem_slice_iter(pem.as_bytes()).flatten() {
            let _ = roots.add(certificate);
        }
    }
    let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
    let config = rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .expect("aws-lc-rs supports the default protocol versions")
        .with_root_certificates(roots)
        .with_no_client_auth();
    TlsConnector::from(Arc::new(config))
});

pub fn tls_connector() -> &'static TlsConnector {
    &TLS_CONNECTOR
}

pub async fn http_connect_tunnel(stream: &mut TcpStream, host: &str, port: u16) -> Result<()> {
    if host.is_empty() || host.bytes().any(|b| b <= b' ' || b == 0x7f) {
        return Err(Error::InvalidInput("invalid proxy target host".into()));
    }
    let authority_host = if host.contains(':') && !host.starts_with('[') {
        format!("[{host}]")
    } else {
        host.to_owned()
    };
    let request = format!(
        "CONNECT {authority_host}:{port} HTTP/1.1\r\nHost: {authority_host}:{port}\r\nProxy-Connection: Keep-Alive\r\n\r\n"
    );
    stream
        .write_all(request.as_bytes())
        .await
        .map_err(|error| Error::Network(error.to_string()))?;
    // Peek chunks so we never over-read bytes belonging to the tunneled TLS/protocol stream.
    let response = read_until_delimiter(stream, b"\r\n\r\n", 16 * 1024, || {
        Error::Network("proxy CONNECT response too large".into())
    })
    .await?;
    let status_line = String::from_utf8_lossy(&response)
        .lines()
        .next()
        .unwrap_or_default()
        .trim_end()
        .to_owned();
    let status_code = status_line.split_whitespace().nth(1).unwrap_or_default();
    if status_code != "200" {
        return Err(Error::Network(format!(
            "proxy CONNECT failed: {status_line}"
        )));
    }
    Ok(())
}

pub async fn read_until_delimiter(
    stream: &mut TcpStream,
    delimiter: &[u8],
    max_len: usize,
    too_large: impl Fn() -> Error,
) -> Result<Vec<u8>> {
    let mut out = Vec::with_capacity(delimiter.len().max(128));
    let mut buf = [0u8; 1024];
    loop {
        let peeked = stream
            .peek(&mut buf)
            .await
            .map_err(|error| Error::Network(error.to_string()))?;
        if peeked == 0 {
            return Err(Error::Network("unexpected EOF".into()));
        }
        let search_start = out.len().saturating_sub(delimiter.len().saturating_sub(1));
        let mut combined_end = None;
        let overlap = out.len() - search_start;
        // Check if delimiter completes within the peeked slice (including across prior boundary).
        let take_max = peeked.min(max_len.saturating_sub(out.len()));
        if take_max == 0 {
            return Err(too_large());
        }
        if overlap > 0 {
            let mut probe = Vec::with_capacity(overlap + take_max);
            probe.extend_from_slice(&out[search_start..]);
            probe.extend_from_slice(&buf[..take_max]);
            if let Some(pos) = probe
                .windows(delimiter.len())
                .position(|window| window == delimiter)
            {
                let consumed = (pos + delimiter.len()).saturating_sub(overlap);
                combined_end = Some(consumed);
            }
        } else if let Some(pos) = buf[..take_max]
            .windows(delimiter.len())
            .position(|window| window == delimiter)
        {
            combined_end = Some(pos + delimiter.len());
        }
        let to_read = combined_end.unwrap_or(take_max);
        let start = out.len();
        out.resize(start + to_read, 0);
        stream
            .read_exact(&mut out[start..start + to_read])
            .await
            .map_err(|error| Error::Network(error.to_string()))?;
        if combined_end.is_some() {
            return Ok(out);
        }
        if out.len() >= max_len {
            return Err(too_large());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::net::TcpListener;

    #[tokio::test]
    async fn http_connect_tunnel_sends_connect_and_preserves_tunneled_bytes() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let req = read_until_delimiter(&mut socket, b"\r\n\r\n", 4096, || {
                Error::Network("request too large".into())
            })
            .await
            .unwrap();
            let req_text = String::from_utf8_lossy(&req);
            assert!(
                req_text.starts_with("CONNECT smtp.example.com:465 HTTP/1.1\r\n"),
                "unexpected CONNECT request: {req_text}"
            );
            assert!(req_text.contains("Host: smtp.example.com:465\r\n"));
            socket
                .write_all(b"HTTP/1.1 200 Connection established\r\n\r\n220 ready\r\n")
                .await
                .unwrap();
        });

        let mut client = TcpStream::connect(addr).await.unwrap();
        http_connect_tunnel(&mut client, "smtp.example.com", 465)
            .await
            .unwrap();
        let greeting = read_until_delimiter(&mut client, b"\r\n", 1024, || {
            Error::Network("greeting too large".into())
        })
        .await
        .unwrap();
        assert_eq!(greeting, b"220 ready\r\n");
        server.await.unwrap();
    }

    #[tokio::test]
    async fn http_connect_tunnel_brackets_ipv6_and_checks_status_and_host() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let req = read_until_delimiter(&mut socket, b"\r\n\r\n", 4096, || {
                Error::Network("request too large".into())
            })
            .await
            .unwrap();
            let req_text = String::from_utf8(req).unwrap();
            assert!(req_text.starts_with("CONNECT [2001:db8::1]:993 HTTP/1.1\r\n"));
            assert!(req_text.contains("Host: [2001:db8::1]:993\r\n"));
            socket
                .write_all(b"HTTP/1.1 200 Connection established\r\n\r\n")
                .await
                .unwrap();
        });

        let mut client = TcpStream::connect(addr).await.unwrap();
        http_connect_tunnel(&mut client, "2001:db8::1", 993)
            .await
            .unwrap();
        server.await.unwrap();

        let err_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let err_addr = err_listener.local_addr().unwrap();
        let err_server = tokio::spawn(async move {
            let (mut socket, _) = err_listener.accept().await.unwrap();
            let _ = read_until_delimiter(&mut socket, b"\r\n\r\n", 4096, || {
                Error::Network("request too large".into())
            })
            .await
            .unwrap();
            socket
                .write_all(b"HTTP/1.1 403 Forbidden\r\n\r\n")
                .await
                .unwrap();
        });

        let mut err_client = TcpStream::connect(err_addr).await.unwrap();
        let err = http_connect_tunnel(&mut err_client, "imap.gmail.com", 993)
            .await
            .unwrap_err();
        assert!(matches!(err, Error::Network(msg) if msg.contains("403")));
        err_server.await.unwrap();

        let invalid_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let invalid_addr = invalid_listener.local_addr().unwrap();
        let mut invalid_client = TcpStream::connect(invalid_addr).await.unwrap();
        assert!(matches!(
            http_connect_tunnel(&mut invalid_client, "imap.gmail.com\r\nX-Injected: 1", 993).await,
            Err(Error::InvalidInput(_))
        ));
    }

    #[tokio::test]
    async fn read_until_delimiter_handles_chunk_boundaries_max_len_and_eof() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            socket.write_all(b"HTTP/1.1 200 OK\r\n\r").await.unwrap();
            tokio::task::yield_now().await;
            socket.write_all(b"\ntrailing").await.unwrap();
        });

        let mut client = TcpStream::connect(addr).await.unwrap();
        let header = read_until_delimiter(&mut client, b"\r\n\r\n", 1024, || {
            Error::Server("too large".into())
        })
        .await
        .unwrap();
        assert_eq!(header, b"HTTP/1.1 200 OK\r\n\r\n");
        let mut rest = Vec::new();
        client.read_to_end(&mut rest).await.unwrap();
        assert_eq!(rest, b"trailing");
        server.await.unwrap();

        let large_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let large_addr = large_listener.local_addr().unwrap();
        let large_server = tokio::spawn(async move {
            let (mut socket, _) = large_listener.accept().await.unwrap();
            socket.write_all(b"0123456789abcdef\r\n").await.unwrap();
        });

        let mut large_client = TcpStream::connect(large_addr).await.unwrap();
        let err = read_until_delimiter(&mut large_client, b"\r\n", 8, || {
            Error::Server("custom too large".into())
        })
        .await
        .unwrap_err();
        assert!(matches!(err, Error::Server(msg) if msg == "custom too large"));
        large_server.await.unwrap();

        let eof_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let eof_addr = eof_listener.local_addr().unwrap();
        let eof_server = tokio::spawn(async move {
            let (mut socket, _) = eof_listener.accept().await.unwrap();
            socket.write_all(b"partial").await.unwrap();
            drop(socket);
        });

        let mut eof_client = TcpStream::connect(eof_addr).await.unwrap();
        let err = read_until_delimiter(&mut eof_client, b"\r\n", 64, || {
            Error::Server("too large".into())
        })
        .await
        .unwrap_err();
        assert!(matches!(err, Error::Network(msg) if msg == "unexpected EOF"));
        eof_server.await.unwrap();
    }
}
