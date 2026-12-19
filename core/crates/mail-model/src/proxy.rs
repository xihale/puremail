use std::sync::{LazyLock, RwLock};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpProxy {
    pub host: String,
    pub port: u16,
    pub exclusion_list: Vec<String>,
}

static SYSTEM_PROXY: LazyLock<RwLock<Option<HttpProxy>>> = LazyLock::new(Default::default);

pub fn set_http_proxy(proxy: Option<HttpProxy>) {
    let normalized = proxy.and_then(|proxy| {
        let host = proxy.host.trim().to_owned();
        if host.is_empty()
            || proxy.port == 0
            || host.bytes().any(|b| b <= b' ' || b == 0x7f)
        {
            return None;
        }
        let exclusion_list = proxy
            .exclusion_list
            .into_iter()
            .map(|entry| entry.trim().to_ascii_lowercase())
            .filter(|entry| !entry.is_empty())
            .collect();
        Some(HttpProxy {
            host,
            port: proxy.port,
            exclusion_list,
        })
    });
    *SYSTEM_PROXY
        .write()
        .unwrap_or_else(|poisoned| poisoned.into_inner()) = normalized;
}

pub fn http_proxy_for(host: &str, _port: u16) -> Option<HttpProxy> {
    let target = host.trim().trim_matches(|c| c == '[' || c == ']').to_ascii_lowercase();
    if target.is_empty() || is_loopback_host(&target) {
        return None;
    }
    let guard = SYSTEM_PROXY
        .read()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    let proxy = guard.as_ref()?;
    if proxy
        .exclusion_list
        .iter()
        .any(|pattern| matches_exclusion(&target, pattern))
    {
        return None;
    }
    Some(proxy.clone())
}

pub fn http_proxy_url_for(host: &str, port: u16) -> Option<String> {
    let proxy = http_proxy_for(host, port)?;
    let authority_host = if proxy.host.contains(':') && !proxy.host.starts_with('[') {
        format!("[{}]", proxy.host)
    } else {
        proxy.host
    };
    Some(format!("http://{authority_host}:{}", proxy.port))
}

fn is_loopback_host(host: &str) -> bool {
    host == "localhost"
        || host == "::1"
        || host == "0.0.0.0"
        || host == "127.0.0.1"
        || host.starts_with("127.")
}

fn matches_exclusion(host: &str, pattern: &str) -> bool {
    if pattern == "*" {
        return true;
    }
    if host == pattern {
        return true;
    }
    if let Some(suffix) = pattern.strip_prefix("*.") {
        return host == suffix || host.ends_with(&format!(".{suffix}"));
    }
    if let Some(suffix) = pattern.strip_prefix('*') {
        return host.ends_with(suffix);
    }
    if let Some(suffix) = pattern.strip_prefix('.') {
        return host == suffix || host.ends_with(pattern);
    }
    if let Some(prefix) = pattern.strip_suffix('*') {
        return host.starts_with(prefix);
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    static TEST_LOCK: LazyLock<std::sync::Mutex<()>> = LazyLock::new(Default::default);

    #[test]
    fn matches_android_proxy_exclusion_patterns() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|p| p.into_inner());
        set_http_proxy(Some(HttpProxy {
            host: "127.0.0.1".into(),
            port: 7890,
            exclusion_list: vec![
                "*zhihu.com".into(),
                "*.local".into(),
                "192.168.*".into(),
                "10.*".into(),
                "imap.example.org".into(),
            ],
        }));

        assert!(http_proxy_for("imap.gmail.com", 993).is_some());
        assert_eq!(
            http_proxy_url_for("imap.gmail.com", 993).as_deref(),
            Some("http://127.0.0.1:7890")
        );
        assert!(http_proxy_for("localhost", 993).is_none());
        assert!(http_proxy_for("127.0.0.1", 993).is_none());
        assert!(http_proxy_for("::1", 993).is_none());
        assert!(http_proxy_for("api.zhihu.com", 443).is_none());
        assert!(http_proxy_for("nas.local", 993).is_none());
        assert!(http_proxy_for("192.168.0.10", 993).is_none());
        assert!(http_proxy_for("10.0.0.5", 993).is_none());
        assert!(http_proxy_for("imap.example.org", 993).is_none());

        set_http_proxy(None);
        assert!(http_proxy_for("imap.gmail.com", 993).is_none());
    }

    #[test]
    fn brackets_ipv6_proxy_url_and_rejects_invalid_proxy_hosts() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|p| p.into_inner());
        set_http_proxy(Some(HttpProxy {
            host: "::1".into(),
            port: 7890,
            exclusion_list: Vec::new(),
        }));
        assert_eq!(
            http_proxy_url_for("imap.gmail.com", 993).as_deref(),
            Some("http://[::1]:7890")
        );

        set_http_proxy(Some(HttpProxy {
            host: "127.0.0.1\r\nEvil: 1".into(),
            port: 7890,
            exclusion_list: Vec::new(),
        }));
        assert!(http_proxy_for("imap.gmail.com", 993).is_none());
        set_http_proxy(None);
    }
}
