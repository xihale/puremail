package top.xihale.puremail.util

data class ExtractedVerificationCode(
    val code: String,
    val expiryHint: String? = null,
)

object VerificationCodeExtractor {
    private const val MAX_SCAN_CHARS = 4000
    private const val MAX_RAW_HTML_CHARS = 32_000
    private const val MAX_AFTER_KEYWORD_CHARS = 80
    private const val MAX_BEFORE_KEYWORD_CHARS = 50
    private const val MAX_NEXT_LINE_CHARS = 36

    private val HTML_HEAD_STYLE_SCRIPT_COMMENT_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            pattern = """<(?:head|style|script)\b[^>]*>[\s\S]*?</(?:head|style|script)>|<!--[\s\S]*?-->""",
            option = RegexOption.IGNORE_CASE,
        )
    }

    private val HTML_BLOCK_TAG_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            pattern = """<br\s*/?>|</(?:p|div|tr|td|th|li|h[1-6]|section|article|header|footer|table|blockquote)>""",
            option = RegexOption.IGNORE_CASE,
        )
    }

    private val HTML_TAG_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""<[^>]+>""")
    }

    private val HTML_NUMERIC_ENTITY_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""&#(?:x([0-9a-fA-F]{1,6})|(\d{1,7}));""")
    }

    // Keywords that strongly indicate an OTP / verification code context.
    // English keywords use word boundaries to prevent substring matches (e.g. "footpath" matching "otp").
    private val KEYWORD_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            pattern =
                buildString {
                    // Chinese keywords
                    append("""验证码|校验码|动态码|安全码|确认码|授权码|登录码|一次性密码|动态密码|短信码|认证码""")
                    append('|')
                    // English keywords
                    append("""\b(?:""")
                    append("""verification\s+code|verify\s+code|security\s+code|""")
                    append("""login\s+code|log[\s-]in\s+code|sign[\s-]?in\s+code|""")
                    append("""one[\s-]time(?:\s+(?:password|passcode|code))?|""")
                    append("""otp|passcode|2fa(?:\s+code)?|""")
                    append("""auth(?:entication)?\s+code|confirm(?:ation)?\s+code|""")
                    append("""pin\s+code|access\s+code|activation\s+code|guard\s+code""")
                    append(""")\b""")
                },
            option = RegexOption.IGNORE_CASE,
        )
    }

    // Noise patterns masked out before scanning for codes so dates, URLs, hex colors, phones,
    // times, CSS units, and copyright years are never misidentified as verification codes.
    private val NOISE_REGEXES by lazy(LazyThreadSafetyMode.PUBLICATION) {
        listOf(
            // URLs
            Regex("""https?://[^\s<>"'）】\]]+""", RegexOption.IGNORE_CASE),
            Regex("""\bwww\.[^\s<>"'）】\]]+""", RegexOption.IGNORE_CASE),
            // Email addresses
            Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"""),
            // Hex colors (#109BE6, #FFF, #12345678)
            Regex("""#[0-9a-fA-F]{3,8}\b"""),
            // ISO / slashed / dotted dates (2026-12-16, 2026/12/16, 12/16/2026)
            Regex("""\b(?:19|20)\d{2}[-/.]\d{1,2}[-/.]\d{1,2}\b"""),
            Regex("""\b\d{1,2}[-/.]\d{1,2}[-/.](?:19|20)\d{2}\b"""),
            // Chinese dates / years (2026年12月16日, 2026年)
            Regex("""(?:19|20)\d{2}\s*年(?:\s*\d{1,2}\s*月(?:\s*\d{1,2}\s*日)?)?"""),
            // Times (13:35, 13:35:00)
            Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b"""),
            // Phone numbers (+86 138-0013-8000, 400-800-1234, 010-12345678, 11-digit CN mobile)
            Regex("""\+\d{1,3}[\s-]?\d{2,4}[\s-]?\d{3,4}[\s-]?\d{3,4}"""),
            Regex("""\b\d{3,4}[-\s]\d{3,4}[-\s]\d{3,4}\b"""),
            Regex("""\b\d{3,4}-\d{7,8}\b"""),
            Regex("""\b1[3-9]\d{9}\b"""),
            // CSS / size / duration units
            Regex("""\b\d+(?:\.\d+)?\s*(?:px|em|rem|pt|vh|vw|ms|kb|mb|gb|tb|%)\b""", RegexOption.IGNORE_CASE),
            // Currency amounts
            Regex("""[$¥￥€£]\s*\d[\d,]*(?:\.\d+)?"""),
            Regex("""\b\d[\d,]*(?:\.\d+)?\s*(?:元|块|USD|EUR|CNY|RMB|GBP)\b""", RegexOption.IGNORE_CASE),
            // Copyright years
            Regex("""(?:©|\(c\)|copyright)\s*(?:19|20)\d{2}(?:\s*[-–]\s*(?:19|20)\d{2})?""", RegexOption.IGNORE_CASE),
        )
    }

    // Numeric codes:
    // - 4..8 contiguous digits (not part of a longer number/word/hash, not preceded by multi-letter prefix like order-123456)
    // - OR spaced/hyphenated pairs/triples totaling 4..8 digits (e.g. 482 910, 482-910, 12 34 56, 1234-5678)
    private val NUMERIC_CODE_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            """(?<![A-Za-z0-9#])(\d{3}[\s-]\d{3}|\d{4}[\s-]\d{4}|\d{2}[\s-]\d{2}[\s-]\d{2}|\d{4,8})(?![A-Za-z0-9])""",
        )
    }

    // Uppercase alphanumeric codes: 5..8 chars containing at least one uppercase letter and one digit.
    private val ALPHANUMERIC_CODE_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            """(?<![A-Za-z0-9#\-/])([A-Z0-9]{5,8})(?![A-Za-z0-9\-/])""",
        )
    }

    // Strong immediate delimiter between keyword and code (e.g. "验证码：482910", "code is 482910", "验证码【482910】")
    private val STRONG_DELIMITER_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            """^\s*(?:(?:为|是|[:：]|is|as)\s*)*[【\[「"'(\*]*\s*$""",
            RegexOption.IGNORE_CASE,
        )
    }

    private val STANDALONE_WRAPPERS =
        setOf(
            ' ',
            '\t',
            '[',
            ']',
            '【',
            '】',
            '「',
            '」',
            '(',
            ')',
            '（',
            '）',
            '"',
            '\'',
            '`',
            '*',
            '_',
            '-',
            '—',
            ':',
            '：',
            '.',
            '。',
        )

    private val ALPHANUMERIC_STOPLIST =
        setOf(
            "UTF8",
            "HTML5",
            "HTTP2",
            "HTTP3",
            "BASE64",
            "SHA256",
            "SHA512",
            "SHA1",
            "OAUTH2",
            "TLS12",
            "TLS13",
            "IPV4",
            "IPV6",
            "ISO8601",
            "COVID19",
            "WIN10",
            "WIN11",
            "X8664",
            "ARM64",
            "AARCH64",
            "AMD64",
            "ES2020",
            "ES2022",
            "ES2024",
            "PKCS7",
            "PKCS8",
            "X509V3",
        )

    private val EXPIRY_ZH_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""(\d{1,3}\s*(?:分钟|小时|秒钟|秒))""")
    }
    private val EXPIRY_EN_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            """\b(\d{1,3}\s*(?:minutes?|mins?|hours?|hrs?|seconds?|secs?))\b""",
            RegexOption.IGNORE_CASE,
        )
    }

    private val EXPIRY_CONTEXT_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            """(?:有效|过期|失效|内|expir|valid|lasts|within|for)""",
            RegexOption.IGNORE_CASE,
        )
    }

    /**
     * Fast zero-regex pre-filter that rejects ~99% of non-OTP emails without compiling
     * or running any [Regex] on the Main thread. Every keyword in [KEYWORD_REGEX]
     * contains at least one of these tokens.
     */
    private fun mightContainOtpKeyword(raw: String): Boolean =
        raw.contains('码') ||
            raw.contains("code", ignoreCase = true) ||
            raw.contains("otp", ignoreCase = true) ||
            raw.contains("2fa", ignoreCase = true) ||
            raw.contains("one-time", ignoreCase = true) ||
            raw.contains("one time", ignoreCase = true)

    fun extract(
        subject: String? = null,
        text: String? = null,
        html: String? = null,
    ): ExtractedVerificationCode? {
        val cleanSubject = subject?.trim()?.take(MAX_SCAN_CHARS).orEmpty()
        val cleanText = text?.trim()?.take(MAX_SCAN_CHARS).orEmpty()
        val strippedHtml by lazy(LazyThreadSafetyMode.NONE) {
            html?.takeIf { it.isNotBlank() }?.let { stripHtml(it) }.orEmpty()
        }

        // 1. Scan subject first
        if (cleanSubject.isNotEmpty()) {
            val fromSubject = extractFromPlainText(cleanSubject)
            if (fromSubject != null) {
                val expiry =
                    fromSubject.expiryHint
                        ?: extractExpiryHint(cleanText)
                        ?: extractExpiryHint(strippedHtml)
                return fromSubject.copy(expiryHint = expiry)
            }
        }

        // 2. Scan plain text body
        if (cleanText.isNotEmpty()) {
            val fromText = extractFromPlainText(cleanText)
            if (fromText != null) {
                return fromText
            }
            // If subject carried the OTP keyword (e.g. "登录验证码") and body starts with the bare code
            if (cleanSubject.isNotEmpty() && mightContainOtpKeyword(cleanSubject) && KEYWORD_REGEX.containsMatchIn(cleanSubject)) {
                val combined = "$cleanSubject\n$cleanText".take(MAX_SCAN_CHARS)
                val fromCombined = extractFromPlainText(combined)
                if (fromCombined != null) {
                    return fromCombined
                }
            }
        }

        // 3. Fallback to stripped HTML (when text is blank or didn't contain the code)
        if (strippedHtml.isNotEmpty()) {
            val fromHtml = extractFromPlainText(strippedHtml)
            if (fromHtml != null) {
                return fromHtml
            }
            if (cleanSubject.isNotEmpty() && mightContainOtpKeyword(cleanSubject) && KEYWORD_REGEX.containsMatchIn(cleanSubject)) {
                val combined = "$cleanSubject\n$strippedHtml".take(MAX_SCAN_CHARS)
                val fromCombined = extractFromPlainText(combined)
                if (fromCombined != null) {
                    return fromCombined
                }
            }
        }

        return null
    }

    private fun extractFromPlainText(raw: String): ExtractedVerificationCode? {
        if (!mightContainOtpKeyword(raw)) return null
        if (!KEYWORD_REGEX.containsMatchIn(raw)) return null

        val sanitized = maskNoise(raw)
        val lines = sanitized.lines()

        for (i in lines.indices) {
            val line = lines[i]
            val keywordMatches = KEYWORD_REGEX.findAll(line).toList()
            if (keywordMatches.isEmpty()) continue

            for (kw in keywordMatches) {
                // Priority 1: Code after the keyword on the same line
                val afterStart = kw.range.last + 1
                if (afterStart < line.length) {
                    val afterSlice =
                        line.substring(
                            afterStart,
                            minOf(line.length, afterStart + MAX_AFTER_KEYWORD_CHARS),
                        )
                    val code = findCodeInSegment(afterSlice, allowStrongYear = true)
                    if (code != null) {
                        return ExtractedVerificationCode(
                            code = code,
                            expiryHint = extractExpiryHint(raw),
                        )
                    }
                }

                // Priority 2: Code before the keyword on the same line
                // e.g. "482910 is your OpenAI verification code" or "G-482910 is your Google verification code"
                if (kw.range.first > 0) {
                    val beforeStart = maxOf(0, kw.range.first - MAX_BEFORE_KEYWORD_CHARS)
                    val beforeSlice = line.substring(beforeStart, kw.range.first)
                    val code = findLastCodeInSegment(beforeSlice)
                    if (code != null) {
                        return ExtractedVerificationCode(
                            code = code,
                            expiryHint = extractExpiryHint(raw),
                        )
                    }
                }
            }

            // Priority 3: Code on the immediately following non-empty line(s)
            var nonEmptyChecked = 0
            var j = i + 1
            while (j < lines.size && nonEmptyChecked < 2) {
                val nextLine = lines[j].trim()
                j++
                if (nextLine.isEmpty()) continue
                nonEmptyChecked++

                // Stop if the next line itself starts a new unrelated long paragraph
                if (nextLine.length > MAX_NEXT_LINE_CHARS) {
                    // Unless the next line also has a keyword, in which case the outer loop handles it
                    break
                }

                val standalone = extractStandaloneLineCode(nextLine)
                if (standalone != null) {
                    return ExtractedVerificationCode(
                        code = standalone,
                        expiryHint = extractExpiryHint(raw),
                    )
                }
            }
        }

        return null
    }

    private fun findCodeInSegment(
        segment: String,
        allowStrongYear: Boolean,
    ): String? {
        // Check numeric candidates first
        for (match in NUMERIC_CODE_REGEX.findAll(segment)) {
            val rawCandidate = match.groupValues[1]
            if (isPrecededByMultiLetterDash(segment, match.range.first)) continue
            val normalized = normalizeNumericCode(rawCandidate) ?: continue
            val prefix = segment.substring(0, match.range.first)
            val isStrong = allowStrongYear && STRONG_DELIMITER_REGEX.matches(prefix)
            if (isLikelyYear(normalized, isStrongContext = isStrong)) continue
            return normalized
        }

        // Check uppercase alphanumeric candidates
        for (match in ALPHANUMERIC_CODE_REGEX.findAll(segment)) {
            val candidate = match.groupValues[1]
            if (isValidAlphanumericCode(candidate)) {
                return candidate
            }
        }

        return null
    }

    private fun findLastCodeInSegment(segment: String): String? {
        // Prefer the numeric code closest to the keyword
        val numericMatches = NUMERIC_CODE_REGEX.findAll(segment).toList().asReversed()
        for (match in numericMatches) {
            val rawCandidate = match.groupValues[1]
            if (isPrecededByMultiLetterDash(segment, match.range.first)) continue
            val normalized = normalizeNumericCode(rawCandidate) ?: continue
            if (isLikelyYear(normalized, isStrongContext = false)) continue
            return normalized
        }

        val alphaMatches = ALPHANUMERIC_CODE_REGEX.findAll(segment).toList().asReversed()
        for (match in alphaMatches) {
            val candidate = match.groupValues[1]
            if (isValidAlphanumericCode(candidate)) {
                return candidate
            }
        }

        return null
    }

    private fun extractStandaloneLineCode(line: String): String? {
        // Strip common wrappers like [482910], 【482910】, **482910**, G-482910
        val trimmed =
            line
                .trim { it in STANDALONE_WRAPPERS }
                .removePrefix("G-")
                .removePrefix("g-")
                .trim()
        if (trimmed.isEmpty()) return null

        // Exact numeric code on its own line
        val numericMatch = NUMERIC_CODE_REGEX.matchEntire(trimmed)
        if (numericMatch != null) {
            val normalized = normalizeNumericCode(numericMatch.groupValues[1])
            if (normalized != null && !isLikelyYear(normalized, isStrongContext = false)) {
                return normalized
            }
        }

        // Exact uppercase alphanumeric code on its own line
        val alphaMatch = ALPHANUMERIC_CODE_REGEX.matchEntire(trimmed)
        if (alphaMatch != null) {
            val candidate = alphaMatch.groupValues[1]
            if (isValidAlphanumericCode(candidate)) {
                return candidate
            }
        }

        return null
    }

    private fun isPrecededByMultiLetterDash(
        text: String,
        matchStart: Int,
    ): Boolean {
        // Reject things like "order-123456" or "INV-482910", while allowing single-letter "G-482910"
        if (matchStart >= 3 && text[matchStart - 1] == '-') {
            val ch1 = text[matchStart - 2]
            val ch2 = text[matchStart - 3]
            if (ch1.isLetter() && ch2.isLetter()) return true
        }
        return false
    }

    private fun normalizeNumericCode(raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length in 4..8) digits else null
    }

    private fun isValidAlphanumericCode(candidate: String): Boolean {
        if (candidate.length !in 5..8) return false
        if (candidate in ALPHANUMERIC_STOPLIST) return false
        var hasDigit = false
        var hasUpper = false
        for (ch in candidate) {
            when {
                ch.isDigit() -> hasDigit = true
                ch in 'A'..'Z' -> hasUpper = true
                else -> return false
            }
        }
        return hasDigit && hasUpper
    }

    private fun isLikelyYear(
        code: String,
        isStrongContext: Boolean,
    ): Boolean {
        if (code.length != 4) return false
        val value = code.toIntOrNull() ?: return false
        if (value !in 1990..2035) return false
        return !isStrongContext
    }

    private fun maskNoise(text: String): String {
        var result = text
        for (regex in NOISE_REGEXES) {
            result =
                regex.replace(result) { match ->
                    " ".repeat(match.value.length)
                }
        }
        return result
    }

    private fun extractExpiryHint(text: String): String? {
        if (text.isBlank()) return null
        val snippet = text.take(MAX_SCAN_CHARS)
        for (line in snippet.lines()) {
            if (!EXPIRY_CONTEXT_REGEX.containsMatchIn(line)) continue
            EXPIRY_ZH_REGEX.find(line)?.let { match ->
                return match.groupValues[1].replace(Regex("""\s+"""), "")
            }
            EXPIRY_EN_REGEX.find(line)?.let { match ->
                return match.groupValues[1].replace(Regex("""\s+"""), " ").trim()
            }
        }
        return null
    }

    internal fun stripHtml(rawHtml: String): String {
        val bounded =
            if (rawHtml.length > MAX_RAW_HTML_CHARS) {
                rawHtml.substring(0, MAX_RAW_HTML_CHARS)
            } else {
                rawHtml
            }
        var cleaned = HTML_HEAD_STYLE_SCRIPT_COMMENT_REGEX.replace(bounded, " ")
        cleaned = HTML_BLOCK_TAG_REGEX.replace(cleaned, "\n")
        cleaned = HTML_TAG_REGEX.replace(cleaned, " ")
        cleaned = decodeHtmlEntities(cleaned)
        return cleaned
            .replace('\u00A0', ' ')
            .replace(Regex("""[ \t\r\u200B\u200C\u200D\uFEFF]+"""), " ")
            .replace(Regex("""\n[ \t]+"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
            .take(MAX_SCAN_CHARS)
    }

    private fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        val named =
            input
                .replace("&nbsp;", " ", ignoreCase = true)
                .replace("&amp;", "&", ignoreCase = true)
                .replace("&lt;", "<", ignoreCase = true)
                .replace("&gt;", ">", ignoreCase = true)
                .replace("&quot;", "\"", ignoreCase = true)
                .replace("&apos;", "'", ignoreCase = true)
        return HTML_NUMERIC_ENTITY_REGEX.replace(named) { match ->
            val hex = match.groupValues[1]
            val dec = match.groupValues[2]
            val codePoint = if (hex.isNotEmpty()) hex.toIntOrNull(16) else dec.toIntOrNull(10)
            if (codePoint != null && codePoint in 32..0xFFFF) {
                codePoint.toChar().toString()
            } else {
                " "
            }
        }
    }
}
