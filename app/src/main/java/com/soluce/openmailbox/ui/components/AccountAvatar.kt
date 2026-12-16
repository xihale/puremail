package com.soluce.openmailbox.ui.components

import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.soluce.openmailbox.theme.avatarColorFor
import java.security.MessageDigest

/**
 * Circular contact/account avatar with deterministic seed-hashed fallback hue,
 * optional Gravatar image loading (when [showContactPicture] is true), and an optional
 * bottom-end account color indicator dot for Unified Inbox multi-account rows.
 */
@Composable
fun AccountAvatar(
    name: String?,
    email: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    accountDotColor: Color? = null,
    showContactPicture: Boolean = false,
) {
    val initials = remember(name, email) { computeInitials(name, email) }
    val bgColor = remember(email, name) { avatarColorFor(email.ifBlank { name.orEmpty() }) }
    val gravatarUrl = remember(email, showContactPicture) {
        if (showContactPicture && email.contains("@")) gravatarUrlFor(email) else null
    }
    var imageLoaded by remember(gravatarUrl) { mutableStateOf(false) }

    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(bgColor),
            contentAlignment = Alignment.Center,
        ) {
            if (!imageLoaded) {
                Text(
                    text = initials,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = (size.value * 0.38f).sp,
                    ),
                )
            }
            if (gravatarUrl != null) {
                AsyncImage(
                    model = gravatarUrl,
                    contentDescription = name ?: email,
                    contentScale = ContentScale.Crop,
                    onSuccess = { imageLoaded = true },
                    onError = { imageLoaded = false },
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape),
                )
            }
        }

        if (accountDotColor != null) {
            val dotSize = (size.value * 0.25f).coerceIn(8f, 12f).dp
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(accountDotColor)
                    .border(
                        width = 1.5.dp,
                        color = MaterialTheme.colorScheme.surface,
                        shape = CircleShape,
                    ),
            )
        }
    }
}

private val INITIALS_SPLIT_REGEX = Regex("[\\s._-]+")
private val LOWER_HEX_DIGITS = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
)
private val gravatarUrlCache = LruCache<String, String>(256)

private fun computeInitials(name: String?, email: String): String {
    val source = name?.trim()?.takeIf { it.isNotEmpty() }
        ?: email.substringBefore("@").trim()
    if (source.isEmpty()) return "?"
    val parts = source.split(INITIALS_SPLIT_REGEX).filter { it.isNotEmpty() }
    return when {
        parts.size >= 2 -> "${parts.first().first().uppercaseChar()}${parts.last().first().uppercaseChar()}"
        else -> parts.first().take(1).uppercase()
    }
}

private fun gravatarUrlFor(email: String): String {
    val normalized = email.trim().lowercase()
    gravatarUrlCache.get(normalized)?.let { return it }
    val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
    val chars = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        chars[i * 2] = LOWER_HEX_DIGITS[v ushr 4]
        chars[i * 2 + 1] = LOWER_HEX_DIGITS[v and 0x0F]
    }
    val url = "https://www.gravatar.com/avatar/${String(chars)}?d=404&s=96"
    gravatarUrlCache.put(normalized, url)
    return url
}
