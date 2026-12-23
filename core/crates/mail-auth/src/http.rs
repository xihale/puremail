#[cfg(all(feature = "test-ca", not(debug_assertions)))]
compile_error!("test-ca cannot be enabled in release builds");

use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};
use std::time::Duration;

use mail_model::{Error, Result};

#[derive(Clone, Debug, Eq, Hash, PartialEq)]
struct AgentKey {
    proxy_url: Option<String>,
    timeout: Duration,
    #[cfg(feature = "test-ca")]
    local_test_ca: bool,
}

static AGENTS: LazyLock<Mutex<HashMap<AgentKey, ureq::Agent>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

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
    let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();
}

pub fn agent(url: &str, timeout: Duration) -> ureq::Agent {
    ensure_tls_provider();
    let parsed = url::Url::parse(url).ok();
    let proxy_url = parsed.as_ref().and_then(|parsed| {
        let host = parsed.host_str()?;
        let port = parsed.port_or_known_default()?;
        mail_model::http_proxy_url_for(host, port)
    });
    #[cfg(feature = "test-ca")]
    let local_test_ca = parsed.as_ref().is_some_and(|parsed| {
        matches!(
            parsed.host_str(),
            Some("localhost" | "127.0.0.1" | "10.0.2.2")
        )
    });
    let key = AgentKey {
        proxy_url: proxy_url.clone(),
        timeout,
        #[cfg(feature = "test-ca")]
        local_test_ca,
    };
    let mut cache = AGENTS
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    if let Some(existing) = cache.get(&key) {
        return existing.clone();
    }
    let mut builder = ureq::Agent::config_builder()
        .timeout_global(Some(timeout))
        .http_status_as_error(false)
        .max_redirects(0);
    if let Some(proxy_url) = proxy_url.as_deref()
        && let Ok(proxy) = ureq::Proxy::new(proxy_url)
    {
        builder = builder.proxy(Some(proxy));
    }
    #[cfg(feature = "test-ca")]
    let builder = match option_env!("OPENMAILBOX_TEST_CA")
        .filter(|_| local_test_ca)
        .and_then(|pem| ureq::tls::Certificate::from_pem(pem.as_bytes()).ok())
    {
        Some(certificate) => builder.tls_config(
            ureq::tls::TlsConfig::builder()
                .root_certs(ureq::tls::RootCerts::new_with_certs(&[certificate]))
                .build(),
        ),
        None => builder,
    };
    let built: ureq::Agent = builder.build().into();
    cache.insert(key, built.clone());
    built
}
