package top.xihale.puremail.ui.components

import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.xihale.puremail.theme.avatarColorFor
import top.xihale.puremail.theme.contrastingForegroundFor
import java.security.MessageDigest

/**
 * Defers cold-start Coil ImageLoader + OkHttp initialization and Gravatar SHA-256 hashing
 * until after the first inbox frames have settled, so frame 0 renders crisp monogram
 * avatars with zero main-thread crypto/network overhead.
 */
private object AvatarNetworkGate {
    val isReady = mutableStateOf(false)
    private var scheduled = false

    fun tryClaimSchedule(): Boolean {
        if (isReady.value || scheduled) return false
        scheduled = true
        return true
    }
}

/**
 * Circular contact/account avatar with deterministic seed-hashed fallback hue,
 * optional explicit cloud [avatarUrl], and optional Gravatar image loading
 * (when [showContactPicture] is true).
 */
@Composable
fun AccountAvatar(
    name: String?,
    email: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    accountDotColor: Color? = null,
    showContactPicture: Boolean = false,
    avatarUrl: String? = null,
) {
    val initialsAndBg =
        remember(name, email) {
            val key = "${name.orEmpty()}|$email"
            avatarMonogramCache.get(key) ?: (
                computeInitials(name, email) to avatarColorFor(email.ifBlank { name.orEmpty() })
            ).also { avatarMonogramCache.put(key, it) }
        }
    val initials = initialsAndBg.first
    val bgColor = initialsAndBg.second
    val explicitAvatarUrl = avatarUrl?.takeIf { it.isNotBlank() }
    val networkReady by AvatarNetworkGate.isReady
    if (explicitAvatarUrl == null && showContactPicture && !networkReady) {
        LaunchedEffect(Unit) {
            if (AvatarNetworkGate.tryClaimSchedule()) {
                delay(350L)
                AvatarNetworkGate.isReady.value = true
            }
        }
    }
    val cachedUrl =
        remember(email, showContactPicture, explicitAvatarUrl) {
            if (explicitAvatarUrl == null && showContactPicture && email.contains("@")) {
                gravatarUrlCache.get(email.trim().lowercase())
            } else {
                null
            }
        }
    val needsAsyncHash =
        explicitAvatarUrl == null &&
            showContactPicture &&
            networkReady &&
            cachedUrl == null &&
            email.contains("@")
    val resolvedAvatarUrl =
        if (needsAsyncHash) {
            produceState<String?>(initialValue = null, key1 = email) {
                value = withContext(Dispatchers.Default) { gravatarUrlFor(email) }
            }.value
        } else {
            explicitAvatarUrl ?: if (networkReady) cachedUrl else null
        }
    var imageLoaded by remember(resolvedAvatarUrl) { mutableStateOf(false) }

    Box(modifier = modifier.size(size)) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(bgColor),
            contentAlignment = Alignment.Center,
        ) {
            if (!imageLoaded) {
                Text(
                    text = initials,
                    color = contrastingForegroundFor(bgColor),
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = (size.value * 0.38f).sp,
                        ),
                )
            }
            if (resolvedAvatarUrl != null) {
                AsyncImage(
                    model = resolvedAvatarUrl,
                    contentDescription = name ?: email,
                    contentScale = ContentScale.Crop,
                    onSuccess = { imageLoaded = true },
                    onError = { imageLoaded = false },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private val WHITESPACE_REGEX = Regex("\\s+")
private val LOCAL_PART_SPLIT_REGEX = Regex("[._+-]+")
private val DOMAIN_TLD_REGEX = Regex("^[a-zA-Z]{2,6}$")
private val GENERIC_SUBDOMAINS = setOf("www", "mail", "smtp", "imap", "mx", "m", "email", "noreply", "no-reply")
private val LOWER_HEX_DIGITS =
    charArrayOf(
        '0',
        '1',
        '2',
        '3',
        '4',
        '5',
        '6',
        '7',
        '8',
        '9',
        'a',
        'b',
        'c',
        'd',
        'e',
        'f',
    )
private val gravatarUrlCache = LruCache<String, String>(256)
private val avatarMonogramCache = LruCache<String, Pair<String, Color>>(256)

private fun computeInitials(
    name: String?,
    email: String,
): String {
    val rawName =
        name
            ?.trim()
            ?.trim('"', '\'', '<', '>', '(', ')')
            ?.trim()
            .orEmpty()
    val isFromEmail: Boolean
    val source: String
    if (rawName.isNotEmpty() && !rawName.contains("@")) {
        // Bare domain used as display name (e.g. "cubk.cn", "mail.minimax.io")
        if (!rawName.any { it.isWhitespace() } && rawName.contains(".")) {
            val labels = rawName.split(".").filter { it.isNotBlank() }
            if (labels.size >= 2 && DOMAIN_TLD_REGEX.matches(labels.last())) {
                val primary =
                    labels.dropLast(1).firstOrNull { it.lowercase() !in GENERIC_SUBDOMAINS }
                        ?: labels.first()
                return primary.firstLetterOrDigitUpper() ?: "?"
            }
        }
        isFromEmail = false
        source = rawName
    } else {
        isFromEmail = true
        val emailSource = rawName.ifEmpty { email.trim() }
        source = emailSource.substringBefore("@").trim()
    }

    if (source.isEmpty()) return "?"

    val parts =
        if (isFromEmail) {
            source.split(LOCAL_PART_SPLIT_REGEX)
        } else {
            source.split(WHITESPACE_REGEX)
        }.mapNotNull { it.firstLetterOrDigitUpper() }

    return when {
        parts.size >= 2 -> "${parts.first()}${parts.last()}"
        parts.size == 1 -> parts.first()
        else -> "?"
    }
}

private fun String.firstLetterOrDigitUpper(): String? = firstOrNull { it.isLetterOrDigit() }?.uppercase()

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
