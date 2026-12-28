package top.xihale.puremail.feature.settings

import top.xihale.puremail.core.Security

internal const val MIN_SERVER_PORT = 1
internal const val MAX_SERVER_PORT = 65535

/**
 * Parses [portText] as an integer strictly within [MIN_SERVER_PORT]..[MAX_SERVER_PORT],
 * returning `null` when empty, non-numeric, or out of bounds.
 */
fun parseValidServerPort(portText: String): Int? = portText.trim().toIntOrNull()?.takeIf { it in MIN_SERVER_PORT..MAX_SERVER_PORT }

/**
 * Updates the IMAP port when switching between TLS and STARTTLS if the current port matches
 * the standard default (`993` <-> `143`), leaving custom ports untouched.
 */
fun syncDefaultImapPort(
    currentPort: String,
    security: Security,
): String =
    when {
        currentPort.trim() == "993" && security == Security.START_TLS -> "143"
        currentPort.trim() == "143" && security == Security.TLS -> "993"
        else -> currentPort
    }

/**
 * Updates the SMTP port when switching between TLS and STARTTLS if the current port matches
 * the standard default (`465` <-> `587`), leaving custom ports untouched.
 */
fun syncDefaultSmtpPort(
    currentPort: String,
    security: Security,
): String =
    when {
        currentPort.trim() == "465" && security == Security.START_TLS -> "587"
        currentPort.trim() == "587" && security == Security.TLS -> "465"
        else -> currentPort
    }
