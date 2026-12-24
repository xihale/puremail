package top.xihale.puremail.data.diagnostics

import java.net.URLEncoder

/**
 * Pure Kotlin builders for external support URLs and clipboard environment summaries.
 */
object SupportLinks {
    const val DOCS_URL: String = "https://github.com/xihale/puremail#readme"
    const val ISSUES_BASE_URL: String = "https://github.com/xihale/puremail/issues/new"

    fun buildBugReportUrl(
        versionName: String,
        versionCode: Int,
        androidRelease: String,
        androidSdkInt: Int,
        deviceManufacturer: String,
        deviceModel: String,
    ): String {
        val device =
            listOf(deviceManufacturer.trim(), deviceModel.trim())
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .ifEmpty { "Unknown" }
        val body =
            buildString {
                appendLine("## Describe the bug")
                appendLine("A clear and concise description of what happened.")
                appendLine()
                appendLine("## Steps to reproduce")
                appendLine("1. ")
                appendLine("2. ")
                appendLine()
                appendLine("## Environment")
                appendLine("- PureMail: v$versionName ($versionCode)")
                appendLine("- Android: $androidRelease (API $androidSdkInt)")
                appendLine("- Device: $device")
            }.trimEnd()

        val encodedBody = URLEncoder.encode(body, Charsets.UTF_8.name())
        val encodedLabels = URLEncoder.encode("bug", Charsets.UTF_8.name())
        return "$ISSUES_BASE_URL?labels=$encodedLabels&body=$encodedBody"
    }

    fun buildEnvironmentSummary(
        versionName: String,
        versionCode: Int,
        androidRelease: String,
        androidSdkInt: Int,
        deviceManufacturer: String,
        deviceModel: String,
        accountCount: Int,
        debugLoggingEnabled: Boolean,
    ): String {
        val device =
            listOf(deviceManufacturer.trim(), deviceModel.trim())
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .ifEmpty { "Unknown" }
        return buildString {
            appendLine("PureMail v$versionName ($versionCode)")
            appendLine("Android $androidRelease (API $androidSdkInt)")
            appendLine("Device: $device")
            appendLine("Accounts: $accountCount")
            append("Debug logging: ${if (debugLoggingEnabled) "enabled" else "paused"}")
        }
    }

    fun formatByteSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe == 0L -> "0 KB"
            safe < 1024L -> "1 KB"
            safe < 1024L * 1024L -> "${(safe + 512L) / 1024L} KB"
            else -> String.format(java.util.Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        }
    }
}
