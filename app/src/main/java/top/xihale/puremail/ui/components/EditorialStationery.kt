package top.xihale.puremail.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.xihale.puremail.R
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.ThingsTodayYellowDark
import top.xihale.puremail.theme.ThingsTodayYellowLight
import top.xihale.puremail.ui.motion.PureMailMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Shared Things 3 × PureMail tactile paper-on-tray design primitives aligned with `DESIGN.md`.
 */
val StationeryDeckShape: Shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
val StationeryFeaturedTileShape: Shape = RoundedCornerShape(24.dp)
val StationeryTileShape: Shape = RoundedCornerShape(20.dp)
val StationeryInputShape: Shape = RoundedCornerShape(16.dp)
val StationeryIconBadgeShape: Shape = RoundedCornerShape(12.dp)
val StationerySheetShape: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

@Composable
private fun isLightSurface(): Boolean =
    MaterialTheme.colorScheme.surface.luminance() >= 0.5f

@Composable
fun thingsPaperShadowElevation(): Dp =
    if (isLightSurface()) 1.5.dp else 0.dp

/**
 * Things 3 paper-on-tray edge definition:
 * - Light mode: no border (`null`); crisp `#FFFFFF` paper + `1.5.dp` shadow on `#F5F6F8` tray is sufficient.
 * - Dark / Pure Dark mode: whisper-quiet `0.5.dp` border (`alpha = 0.10f`) separating elevated cards from tray.
 */
@Composable
fun thingsPaperBorder(): BorderStroke? =
    if (isLightSurface()) {
        null
    } else {
        BorderStroke(
            width = 0.5.dp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
        )
    }

@Composable
fun thingsTodayYellowColor(): Color =
    if (isLightSurface()) {
        ThingsTodayYellowLight
    } else {
        ThingsTodayYellowDark
    }

/**
 * Things 3 bottom-sheet tray container color:
 * - Light mode: airy `surface` (`#F5F6F8`) tray so paper rows read as elevated `#FFFFFF` cards.
 * - Dark / Pure Dark mode: `surfaceContainerLow` (`#242932` / `#111214`) so the sheet lifts softly above the backdrop
 *   while [thingsSheetItemContainerColor] (`surfaceContainer`) remains brighter/elevated instead of sunken.
 */
@Composable
fun thingsSheetContainerColor(): Color =
    if (isLightSurface()) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

/**
 * Hoisted state holder for [StationeryModalBottomSheet] that guards animated dismissal
 * against duplicate re-entrant hide calls while the hide coroutine is in flight.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Stable
class StationerySheetState internal constructor(
    internal val sheetState: SheetState?,
    private val scope: CoroutineScope,
    private val performHide: suspend () -> Unit,
    private val isSheetVisible: () -> Boolean,
) {
    constructor(
        sheetState: SheetState,
        scope: CoroutineScope,
    ) : this(
        sheetState = sheetState,
        scope = scope,
        performHide = { sheetState.hide() },
        isSheetVisible = { sheetState.isVisible },
    )

    var isDismissing: Boolean by mutableStateOf(false)
        private set

    fun hide(onHidden: () -> Unit) {
        if (isDismissing) return
        isDismissing = true
        scope.launch { performHide() }.invokeOnCompletion {
            if (!isSheetVisible()) {
                onHidden()
            } else {
                isDismissing = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberStationerySheetState(
    skipPartiallyExpanded: Boolean = true,
): StationerySheetState {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded)
    val scope = rememberCoroutineScope()
    return remember(sheetState, scope) {
        StationerySheetState(
            sheetState = sheetState,
            scope = scope,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StationeryModalBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    state: StationerySheetState = rememberStationerySheetState(),
    animateOnDismissRequest: Boolean = true,
    content: @Composable ColumnScope.(dismiss: (() -> Unit) -> Unit) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = if (animateOnDismissRequest) {
            { state.hide(onDismiss) }
        } else {
            onDismiss
        },
        modifier = modifier,
        sheetState = requireNotNull(state.sheetState),
        shape = StationerySheetShape,
        containerColor = thingsSheetContainerColor(),
    ) {
        content(state::hide)
    }
}

@Composable
fun thingsSheetItemContainerColor(): Color =
    if (isLightSurface()) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }

/**
 * Things 3 modal dialog paper surface:
 * - Light mode: crisp `#FFFFFF` (`surfaceContainerLowest`) elevated paper over scrim.
 * - Dark / Pure Dark mode: `surfaceContainerLow` (`#242932` / `#111214`) calm dark paper.
 */
@Composable
fun thingsDialogContainerColor(): Color =
    if (isLightSurface()) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

@Composable
fun editorialHairlineColor(subtle: Boolean = false): Color =
    MaterialTheme.colorScheme.onSurface.copy(alpha = if (subtle) 0.06f else 0.10f)

@Composable
fun editorialHairlineBorder(subtle: Boolean = false): BorderStroke =
    BorderStroke(width = 0.5.dp, color = editorialHairlineColor(subtle = subtle))

/**
 * Subtle `0.5.dp` hairline separator. Prefer vertical spacing or tonal container grouping
 * (`SectionCard` / `surfaceContainer`) first; reserve hairlines for dense key-value rows
 * where spacing alone cannot separate items cleanly.
 */
@Composable
fun EditorialHairline(
    modifier: Modifier = Modifier,
    subtle: Boolean = false,
) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.5.dp,
        color = editorialHairlineColor(subtle = subtle),
    )
}

@Composable
fun editorialTitleStyle(): TextStyle = MaterialTheme.typography.headlineMedium.copy(
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-0.5).sp,
)

@Composable
fun editorialLargeTitleStyle(): TextStyle = MaterialTheme.typography.headlineLarge.copy(
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-0.5).sp,
)

@Composable
fun editorialMicroLabelStyle(): TextStyle = MaterialTheme.typography.labelSmall.copy(
    letterSpacing = 2.sp,
    fontFeatureSettings = "tnum",
    fontWeight = FontWeight.Medium,
)

@Composable
fun stationeryTextFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    focusedBorderColor = MaterialTheme.colorScheme.primary,
)

/**
 * Subtle editorial postage-seal badge framing [PureMailLogo] with optional spring entrance.
 * Used on Onboarding, Biometric Lock, and About screens per `DESIGN.md` §5.
 */
@Composable
fun PureMailSealBadge(
    modifier: Modifier = Modifier,
    badgeSize: Dp = 84.dp,
    logoSize: Dp = 64.dp,
    animate: Boolean = true,
) {
    val reduceMotion = LocalReduceMotion.current
    val shouldAnimate = animate && !reduceMotion
    val scale = remember { Animatable(if (shouldAnimate) 0.86f else 1f) }
    val alpha = remember { Animatable(if (shouldAnimate) 0f else 1f) }
    val spatialSpec = PureMailMotion.fastSpatialSpec<Float>()
    val effectsSpec = PureMailMotion.fastEffectsSpec<Float>()

    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) {
            scale.snapTo(1f)
            alpha.snapTo(1f)
        } else {
            coroutineScope {
                launch { scale.animateTo(targetValue = 1f, animationSpec = spatialSpec) }
                launch { alpha.animateTo(targetValue = 1f, animationSpec = effectsSpec) }
            }
        }
    }

    Surface(
        shape = StationeryFeaturedTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier
            .size(badgeSize)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
            },
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            PureMailLogo(size = logoSize, border = null)
        }
    }
}

@DrawableRes
fun EmailProvider.iconRes(): Int = when (this) {
    EmailProvider.GOOGLE -> R.drawable.ic_provider_google
    EmailProvider.QQ_MAIL -> R.drawable.ic_provider_qq
    EmailProvider.NETEASE_163 -> R.drawable.ic_provider_163
    EmailProvider.MICROSOFT -> R.drawable.ic_provider_microsoft
    EmailProvider.FASTMAIL -> R.drawable.ic_provider_fastmail
    EmailProvider.ICLOUD -> R.drawable.ic_provider_icloud
    EmailProvider.CUSTOM -> R.drawable.ic_provider_custom_imap
}

/**
 * Maps an account's IMAP host or email address to its bespoke monochrome provider vector drawable.
 */
@DrawableRes
fun providerIconResForHostOrEmail(host: String?, email: String?): Int {
    val h = host.orEmpty().lowercase()
    val e = email.orEmpty().lowercase()
    return when {
        h.contains("gmail") || h.contains("google") || e.endsWith("@gmail.com") || e.endsWith("@googlemail.com") ->
            R.drawable.ic_provider_google
        h.contains("qq.com") || e.endsWith("@qq.com") || e.endsWith("@foxmail.com") ->
            R.drawable.ic_provider_qq
        h.contains("163.com") || h.contains("126.com") || h.contains("yeah.net") ||
            e.endsWith("@163.com") || e.endsWith("@126.com") || e.endsWith("@yeah.net") ->
            R.drawable.ic_provider_163
        h.contains("outlook") || h.contains("office365") || h.contains("live.com") || h.contains("hotmail") ||
            e.endsWith("@outlook.com") || e.endsWith("@hotmail.com") || e.endsWith("@live.com") ->
            R.drawable.ic_provider_microsoft
        h.contains("fastmail") || e.endsWith("@fastmail.com") || e.endsWith("@fastmail.fm") ->
            R.drawable.ic_provider_fastmail
        h.contains("icloud") || h.contains("me.com") || h.contains("mail.me.com") ||
            e.endsWith("@icloud.com") || e.endsWith("@me.com") || e.endsWith("@mac.com") ->
            R.drawable.ic_provider_icloud
        else -> R.drawable.ic_provider_custom_imap
    }
}

@Composable
fun ProviderEmblemBadge(
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    shape: Shape = StationeryIconBadgeShape,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(iconSize),
        )
    }
}
