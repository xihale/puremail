package top.xihale.puremail.util

/**
 * Result of extracting a parcel pickup code from an email notification summary.
 */
data class ExtractedPickupCode(
    val code: String,
    val stationHint: String? = null,
)

/**
 * Fast, pure-JVM extractor for Chinese & English parcel/locker pickup codes
 * (e.g. Cainiao Station, HiveBox / Fengchao, smart lockers).
 */
object PickupCodeExtractor {
    private const val MAX_SCAN_CHARS = 1200

    private val KEYWORD_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            pattern = """取件码|提货码|取货码|自提码|取件编号|取件|代收|驿站|快递柜|丰巢|菜鸟|parcel\s+code|pick[\s-]?up\s+code|locker\s+code""",
            option = RegexOption.IGNORE_CASE,
        )
    }

    // Matches formats like "3-2-1048", "12-3456", "A-1234", "8-123", "1048"
    // Avoids dates (2026-12-20) and times (14:30)
    private val HYPHENATED_PICKUP_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""(?<![A-Za-z0-9\-])((?:[A-Z0-9]{1,3}-){1,2}[A-Z0-9]{2,6})(?![A-Za-z0-9\-])""", RegexOption.IGNORE_CASE)
    }

    private val DATE_LIKE_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""^(?:19|20)\d{2}-\d{1,2}(?:-\d{1,2})?$""")
    }

    private val NUMERIC_PICKUP_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""(?<![A-Za-z0-9#\-:/])(\d{4,8})(?![A-Za-z0-9\-:/])""")
    }

    private val STRONG_AFTER_KEYWORD_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            pattern = """(?:取件码|提货码|取货码|自提码|取件编号|pickup\s+code|pick-up\s+code|parcel\s+code|locker\s+code)\s*(?:为|是|[:：]|is)?\s*[【\[「"'(\*]*\s*([A-Z0-9]{1,3}(?:-[A-Z0-9]{1,6}){1,2}|\d{4,8})""",
            option = RegexOption.IGNORE_CASE,
        )
    }

    private val STATION_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""(菜鸟驿站|丰巢(?:快递柜|智能柜)?|兔喜(?:生活|快递超市)?|妈妈驿站|近邻宝|速递易|熊猫快收|\d+\s*号楼?(?:快递柜|驿站)|[A-Za-z0-9]+(?:号柜|号箱))""")
    }

    private fun mightContainPickupKeyword(raw: String): Boolean =
        raw.contains("取件") ||
            raw.contains("提货") ||
            raw.contains("取货") ||
            raw.contains("自提") ||
            raw.contains("驿站") ||
            raw.contains("快递柜") ||
            raw.contains("丰巢") ||
            raw.contains("菜鸟") ||
            raw.contains("pickup", ignoreCase = true) ||
            raw.contains("pick-up", ignoreCase = true) ||
            raw.contains("locker", ignoreCase = true) ||
            raw.contains("parcel", ignoreCase = true)

    fun extract(
        subject: String? = null,
        text: String? = null,
    ): ExtractedPickupCode? {
        val combined =
            buildString {
                if (!subject.isNullOrBlank()) append(subject.trim()).append('\n')
                if (!text.isNullOrBlank()) append(text.trim())
            }.take(MAX_SCAN_CHARS)

        if (combined.isBlank() || !mightContainPickupKeyword(combined)) return null
        if (!KEYWORD_REGEX.containsMatchIn(combined)) return null

        val code =
            STRONG_AFTER_KEYWORD_REGEX
                .find(combined)
                ?.groupValues
                ?.getOrNull(1)
                ?.takeUnless { DATE_LIKE_REGEX.matches(it) }
                ?: HYPHENATED_PICKUP_REGEX
                    .findAll(combined)
                    .map { it.groupValues[1] }
                    .firstOrNull { candidate ->
                        !DATE_LIKE_REGEX.matches(candidate) && candidate.any(Char::isDigit)
                    }
                ?: NUMERIC_PICKUP_REGEX
                    .findAll(combined)
                    .map { it.groupValues[1] }
                    .firstOrNull { !DATE_LIKE_REGEX.matches(it) }
                ?: return null

        val station =
            STATION_REGEX
                .find(combined)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
        return ExtractedPickupCode(
            code = code.uppercase(),
            stationHint = station,
        )
    }
}
