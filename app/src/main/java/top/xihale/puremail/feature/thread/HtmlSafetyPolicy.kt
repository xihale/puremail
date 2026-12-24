package top.xihale.puremail.feature.thread

import java.net.URI
import java.util.Locale

/**
 * Pure Kotlin security policy for HTML email rendering:
 * - Content Security Policy header generation
 * - WebView subresource request firewall
 * - External link scheme validation & phishing/punycode detection
 */
object HtmlSafetyPolicy {
    private const val CSP_BLOCKED =
        "default-src 'none'; script-src 'none'; object-src 'none'; frame-src 'none'; " +
            "form-action 'none'; base-uri 'none'; style-src 'unsafe-inline'; " +
            "img-src data: cid:; font-src 'none'; media-src 'none'; connect-src 'none';"

    private const val CSP_ALLOW_REMOTE_IMAGES =
        "default-src 'none'; script-src 'none'; object-src 'none'; frame-src 'none'; " +
            "form-action 'none'; base-uri 'none'; style-src 'unsafe-inline'; " +
            "img-src data: cid: https:; font-src 'none'; media-src 'none'; connect-src 'none';"

    private val BLOCKED_SUBRESOURCE_EXTENSIONS =
        setOf(
            ".js",
            ".mjs",
            ".css",
            ".woff",
            ".woff2",
            ".ttf",
            ".otf",
            ".mp4",
            ".webm",
            ".mp3",
            ".wasm",
        )

    private val ALLOWED_EXTERNAL_SCHEMES = setOf("http", "https", "mailto")

    private val BARE_DOMAIN_REGEX =
        Regex(
            pattern = "^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,}(?::\\d{1,5})?(?:/.*)?$",
            option = RegexOption.IGNORE_CASE,
        )

    /**
     * Builds the strict CSP meta header value for the sandboxed email WebView.
     */
    fun buildCspHeader(allowRemoteImages: Boolean): String = if (allowRemoteImages) CSP_ALLOW_REMOTE_IMAGES else CSP_BLOCKED

    /**
     * Firewall decision for WebView subresource requests (`shouldInterceptRequest`).
     *
     * - Always allows `about:blank`, `data:`, and `cid:`.
     * - When [allowRemoteImages] is `false`, denies all network and non-inline schemes.
     * - When [allowRemoteImages] is `true`, allows only `https://` URLs whose path does
     *   not end with a blocked non-image subresource extension.
     */
    fun shouldAllowSubresourceRequest(
        url: String?,
        allowRemoteImages: Boolean,
    ): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()

        if (trimmed.equals("about:blank", ignoreCase = true)) return true
        if (trimmed.startsWith("data:", ignoreCase = true)) return true
        if (trimmed.startsWith("cid:", ignoreCase = true)) return true

        if (!allowRemoteImages) return false

        if (!trimmed.startsWith("https://", ignoreCase = true)) return false

        val withoutFragment = trimmed.substringBefore('#')
        val withoutQuery = withoutFragment.substringBefore('?')
        val afterScheme = withoutQuery.substring("https://".length)
        val authority = afterScheme.substringBefore('/')
        if (authority.isBlank()) return false

        val path = if ('/' in afterScheme) afterScheme.substringAfter('/') else ""
        val lowerPath = path.lowercase(Locale.ROOT)
        if (BLOCKED_SUBRESOURCE_EXTENSIONS.any { lowerPath.endsWith(it) }) {
            return false
        }

        return true
    }

    /**
     * Validates that a clicked link uses an allowed external scheme (`http`, `https`, `mailto`).
     */
    fun isAllowedExternalScheme(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val scheme = url.trim().substringBefore(':', missingDelimiterValue = "").lowercase(Locale.ROOT)
        return scheme in ALLOWED_EXTERNAL_SCHEMES
    }

    /**
     * Detects potentially deceptive links:
     * 1. Punycode (`xn--`) host in [href] (IDN homograph attack vector).
     * 2. URL-like [displayText] whose host does not match the [href] host.
     */
    fun isSuspiciousLink(
        displayText: String?,
        href: String,
    ): Boolean {
        val hrefHost = extractHost(href) ?: return false
        if (hasPunycodeLabel(hrefHost)) return true

        val displayHost = extractDisplayUrlHost(displayText) ?: return false
        if (hasPunycodeLabel(displayHost)) return true

        return normalizeHostForComparison(displayHost) != normalizeHostForComparison(hrefHost)
    }

    private fun hasPunycodeLabel(host: String): Boolean =
        host
            .lowercase(Locale.ROOT)
            .split('.')
            .any { label -> label.startsWith("xn--") }

    private fun normalizeHostForComparison(host: String): String {
        val lower = host.lowercase(Locale.ROOT).trimEnd('.')
        return if (lower.startsWith("www.")) lower.removePrefix("www.") else lower
    }

    private fun extractDisplayUrlHost(displayText: String?): String? {
        if (displayText.isNullOrBlank()) return null
        val trimmed = displayText.trim()
        if (trimmed.any { it.isWhitespace() }) return null

        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return extractHost(trimmed)
        }

        if ('@' in trimmed.substringBefore('/')) return null

        if (BARE_DOMAIN_REGEX.matches(trimmed)) {
            return extractHost("https://$trimmed")
        }

        return null
    }

    private fun extractHost(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { URI(trimmed).host }.getOrNull()
        if (!parsed.isNullOrBlank()) return parsed

        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx <= 0) return null
        val authority =
            trimmed
                .substring(schemeIdx + 3)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('@')
        val host = authority.substringBefore(':')
        return host.takeIf { it.isNotBlank() }
    }
}
