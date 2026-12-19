#[cfg(all(feature = "test-ca", not(debug_assertions)))]
compile_error!("test-ca cannot be enabled in release builds");

use std::time::Duration;

use mail_model::{Error, Result};

pub(crate) const MAX_RESPONSE_BYTES: u64 = 512 * 1024;

pub(crate) fn read_body(
    response: &mut ureq::http::Response<ureq::Body>,
    limit: u64,
) -> Result<String> {
    response
        .body_mut()
        .with_config()
        .limit(limit)
        .read_to_string()
        .map_err(|error| Error::Network(error.to_string()))
}

pub fn ensure_tls_provider() {
    let _ = rustls::crypto::ring::default_provider().install_default();
}

pub(crate) fn agent(url: &str, timeout: Duration) -> ureq::Agent {
    ensure_tls_provider();
    let mut builder = ureq::Agent::config_builder()
        .timeout_global(Some(timeout))
        .http_status_as_error(false)
        .max_redirects(0);
    if let Some(proxy_url) = url::Url::parse(url).ok().and_then(|parsed| {
        let host = parsed.host_str()?;
        let port = parsed.port_or_known_default()?;
        mail_model::http_proxy_url_for(host, port)
    }) && let Ok(proxy) = ureq::Proxy::new(&proxy_url)
    {
        builder = builder.proxy(Some(proxy));
    }
    #[cfg(feature = "test-ca")]
    let builder = {
        let local = url::Url::parse(url).ok().is_some_and(|url| {
            matches!(url.host_str(), Some("localhost" | "127.0.0.1" | "10.0.2.2"))
        });
        match option_env!("OPENMAILBOX_TEST_CA")
            .filter(|_| local)
            .and_then(|pem| ureq::tls::Certificate::from_pem(pem.as_bytes()).ok())
        {
            Some(certificate) => builder.tls_config(
                ureq::tls::TlsConfig::builder()
                    .root_certs(ureq::tls::RootCerts::new_with_certs(&[certificate]))
                    .build(),
            ),
            None => builder,
        }
    };
    #[cfg(not(feature = "test-ca"))]
    let _ = url;
    builder.build().into()
}
