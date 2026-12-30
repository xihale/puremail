package top.xihale.puremail.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldLabelScope
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.ThingsOnTodayYellowContainerDark
import top.xihale.puremail.theme.ThingsOnTodayYellowContainerLight
import top.xihale.puremail.theme.ThingsTodayYellowContainerDark
import top.xihale.puremail.theme.ThingsTodayYellowContainerLight
import top.xihale.puremail.theme.ThingsTodayYellowDark
import top.xihale.puremail.theme.ThingsTodayYellowLight
import top.xihale.puremail.theme.ThingsTodayYellowTextDark
import top.xihale.puremail.theme.ThingsTodayYellowTextLight
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Shared Things 3 × PureMail tactile paper-on-tray design primitives aligned with `DESIGN.md`.
 */
val StationeryFeaturedTileShape: Shape = RoundedCornerShape(24.dp)
val StationeryTileShape: Shape = RoundedCornerShape(20.dp)
val StationeryInputShape: Shape = RoundedCornerShape(16.dp)
val StationeryIconBadgeShape: Shape = RoundedCornerShape(12.dp)
val StationerySheetShape: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
val StationeryMinTouchTarget: Dp = 48.dp

@Composable
private fun isLightSurface(): Boolean = MaterialTheme.colorScheme.surface.luminance() >= 0.5f

@Composable
fun thingsPaperShadowElevation(): Dp = if (isLightSurface()) 1.5.dp else 0.dp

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

/**
 * Reusable Things 3 tactile paper-on-tray card primitive enforcing `surfaceContainerLow`,
 * [thingsPaperBorder], and [thingsPaperShadowElevation] per `DESIGN.md` §4.
 */
@Composable
fun StationeryPaperCard(
    modifier: Modifier = Modifier,
    shape: Shape = StationeryInputShape,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: BorderStroke? = thingsPaperBorder(),
    shadowElevation: Dp = thingsPaperShadowElevation(),
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        border = border,
        shadowElevation = shadowElevation,
        content = content,
    )
}

/**
 * Clickable overload of [StationeryPaperCard] enforcing `surfaceContainerLow`,
 * [thingsPaperBorder], and [thingsPaperShadowElevation] with optional elevation override
 * for active drag states per `DESIGN.md` §4.
 */
@Composable
fun StationeryPaperCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = StationeryInputShape,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: BorderStroke? = thingsPaperBorder(),
    shadowElevation: Dp = thingsPaperShadowElevation(),
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = shape,
        color = containerColor,
        border = border,
        shadowElevation = shadowElevation,
        content = content,
    )
}

@Composable
fun thingsTodayYellowColor(): Color =
    if (isLightSurface()) {
        ThingsTodayYellowLight
    } else {
        ThingsTodayYellowDark
    }

@Composable
fun thingsTodayYellowTextColor(): Color =
    if (isLightSurface()) {
        ThingsTodayYellowTextLight
    } else {
        ThingsTodayYellowTextDark
    }

@Composable
fun thingsTodayYellowContainerColor(): Color =
    if (isLightSurface()) {
        ThingsTodayYellowContainerLight
    } else {
        ThingsTodayYellowContainerDark
    }

@Composable
fun thingsOnTodayYellowContainerColor(): Color =
    if (isLightSurface()) {
        ThingsOnTodayYellowContainerLight
    } else {
        ThingsOnTodayYellowContainerDark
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
fun rememberStationerySheetState(skipPartiallyExpanded: Boolean = true): StationerySheetState {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues =
                if (skipPartiallyExpanded) {
                    setOf(SheetValue.Hidden, SheetValue.Expanded)
                } else {
                    setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded)
                },
        )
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
        onDismissRequest =
            if (animateOnDismissRequest) {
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

/**
 * Shared modal bottom-sheet title enforcing TalkBack `heading()` semantics by default while
 * supporting optional typography overrides and trailing actions without shifting visual layout.
 */
@Composable
fun StationerySheetTitle(
    title: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.headlineSmall,
    color: Color = MaterialTheme.colorScheme.onSurface,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    if (trailing != null) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = style,
                color = color,
                modifier = Modifier.semantics { heading() },
            )
            trailing()
        }
    } else {
        Text(
            text = title,
            style = style,
            color = color,
            modifier = modifier.semantics { heading() },
        )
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

/**
 * Theme-aware container color for nested input surfaces inside an elevated paper card:
 * - Light mode: crisp `#FFFFFF` (`surfaceContainerLowest`).
 * - Dark / Pure Dark mode: `surfaceContainer` (`#2C323D` / `#191B1E`) so nested inputs remain
 *   visibly elevated above `surfaceContainerLow` (`#242932` / `#111214`) cards.
 */
@Composable
fun thingsNestedInputContainerColor(): Color =
    if (isLightSurface()) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }

/**
 * Theme-aware container color for the active pill inside a segmented control track:
 * - Light mode: crisp `#FFFFFF` (`surfaceContainerLowest`).
 * - Dark / Pure Dark mode: `surfaceContainerHighest` (`#333A46` / `#2A2D32`) so the selected
 *   pill stands out clearly above `surfaceContainerHigh` tracks.
 */
@Composable
fun thingsSegmentedActivePillContainerColor(): Color =
    if (isLightSurface()) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }

/**
 * Theme-aware container color for floating overlay surfaces anchored above the screen canvas:
 * - Light mode: crisp `#FFFFFF` (`surfaceContainerLowest`).
 * - Dark / Pure Dark mode: `surfaceContainerHigh` (`#2C323D` / `#212428`).
 */
@Composable
fun thingsFloatingOverlayContainerColor(): Color =
    if (isLightSurface()) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

@Composable
fun editorialHairlineColor(subtle: Boolean = false): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (subtle) 0.06f else 0.10f)

@Composable
fun editorialTitleStyle(): TextStyle =
    MaterialTheme.typography.headlineMedium.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    )

@Composable
fun editorialLargeTitleStyle(): TextStyle =
    MaterialTheme.typography.headlineLarge.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    )

@Composable
fun editorialMicroLabelStyle(): TextStyle =
    MaterialTheme.typography.labelSmall.copy(
        letterSpacing = 2.sp,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Medium,
    )

@Composable
fun stationeryTextFieldColors(
    containerColor: Color = thingsNestedInputContainerColor(),
): TextFieldColors =
    OutlinedTextFieldDefaults.colors(
        focusedContainerColor = containerColor,
        unfocusedContainerColor = containerColor,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        focusedBorderColor = MaterialTheme.colorScheme.primary,
    )

/**
 * Primary pill CTA backed by `MaterialTheme.colorScheme.primary` (Inbox Blue / Dynamic Color)
 * with a minimum `52.dp` height per `DESIGN.md` §2 & §4.
 */
@Composable
fun StationeryPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CircleShape,
    colors: ButtonColors =
        ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        colors = colors,
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
        contentPadding = contentPadding,
        modifier = modifier.heightIn(min = 52.dp),
        content = content,
    )
}

/**
 * Pill-shaped confirm button for [StationeryDialog] enforcing `CircleShape` per `DESIGN.md` §4.
 */
@Composable
fun StationeryDialogConfirmButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors =
            if (isDestructive) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                )
            } else {
                ButtonDefaults.buttonColors()
            },
        modifier = modifier,
        content = content,
    )
}

/**
 * Pill-shaped dismiss button for [StationeryDialog] enforcing `CircleShape` per `DESIGN.md` §4.
 */
@Composable
fun StationeryDialogDismissButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        modifier = modifier,
        content = content,
    )
}

/**
 * Tactile paper modal dialog enforcing `MaterialTheme.shapes.extraLarge` (`28.dp`),
 * [thingsDialogContainerColor], and `headlineSmall` title styling per `DESIGN.md` §4.
 */
@Composable
fun StationeryDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.extraLarge,
    containerColor: Color = thingsDialogContainerColor(),
    properties: DialogProperties = DialogProperties(),
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title =
            title?.let { titleContent ->
                {
                    ProvideTextStyle(value = MaterialTheme.typography.headlineSmall) {
                        titleContent()
                    }
                }
            },
        text = text,
        shape = shape,
        containerColor = containerColor,
        properties = properties,
    )
}

/**
 * Tactile paper modal dialog with standard `headlineSmall` title styling and pill-shaped
 * confirm and optional dismiss action slots per `DESIGN.md` §4.
 */
@Composable
fun StationeryDialog(
    onDismissRequest: () -> Unit,
    title: String,
    onConfirm: () -> Unit,
    confirmContent: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    confirmEnabled: Boolean = true,
    isDestructiveConfirm: Boolean = false,
    onDismiss: (() -> Unit)? = null,
    dismissEnabled: Boolean = true,
    dismissContent: (@Composable RowScope.() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.extraLarge,
    containerColor: Color = thingsDialogContainerColor(),
    properties: DialogProperties = DialogProperties(),
) {
    StationeryDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        icon = icon,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = text,
        confirmButton = {
            StationeryDialogConfirmButton(
                onClick = onConfirm,
                enabled = confirmEnabled,
                isDestructive = isDestructiveConfirm,
                content = confirmContent,
            )
        },
        dismissButton =
            if (onDismiss != null && dismissContent != null) {
                {
                    StationeryDialogDismissButton(
                        onClick = onDismiss,
                        enabled = dismissEnabled,
                        content = dismissContent,
                    )
                }
            } else {
                null
            },
        shape = shape,
        containerColor = containerColor,
        properties = properties,
    )
}

/**
 * Bridges a hoisted [String] value to a [TextFieldState] so state-based Compose text fields keep
 * their existing ViewModel contracts.
 */
@Composable
fun rememberSyncedTextFieldState(
    value: String,
    onValueChange: (String) -> Unit,
): TextFieldState {
    val state = rememberTextFieldState(value)
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (text != currentValue) currentOnValueChange(text)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { currentValue }.collect { target ->
            if (state.text.toString() != target) {
                state.setTextAndPlaceCursorAtEnd(target)
            }
        }
    }
    return state
}

/**
 * Bridges a hoisted [TextFieldValue] (text, selection, composition) to a [TextFieldState].
 */
@Composable
fun rememberSyncedTextFieldState(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
): TextFieldState {
    val state = rememberTextFieldState(value.text, value.selection)
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    LaunchedEffect(state) {
        snapshotFlow {
            TextFieldValue(
                text = state.text.toString(),
                selection = state.selection,
                composition = state.composition,
            )
        }.collect { current ->
            if (current != currentValue) currentOnValueChange(current)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { currentValue }.collect { target ->
            val currentText = state.text.toString()
            if (currentText != target.text || state.selection != target.selection) {
                state.edit {
                    if (currentText != target.text) {
                        replace(0, length, target.text)
                    }
                    selection = target.selection
                }
            }
        }
    }
    return state
}

/**
 * Adapts legacy [KeyboardActions] callbacks to the state-based field [KeyboardActionHandler].
 */
fun KeyboardActions.toKeyboardActionHandler(keyboardOptions: KeyboardOptions): KeyboardActionHandler {
    val action =
        when (keyboardOptions.imeAction) {
            ImeAction.Done -> onDone
            ImeAction.Go -> onGo
            ImeAction.Next -> onNext
            ImeAction.Previous -> onPrevious
            ImeAction.Search -> onSearch
            ImeAction.Send -> onSend
            else -> null
        }
    return KeyboardActionHandler { performDefaultAction ->
        if (action != null) {
            action(
                object : KeyboardActionScope {
                    override fun defaultKeyboardAction(imeAction: ImeAction) = performDefaultAction()
                },
            )
        } else {
            performDefaultAction()
        }
    }
}

/**
 * Tactile `OutlinedTextField` enforcing [StationeryInputShape] (`16.dp`) and
 * [stationeryTextFieldColors] per `DESIGN.md` §4.
 */
@Composable
fun StationeryTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable TextFieldLabelScope.() -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    obfuscationMode: TextObfuscationMode? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape = StationeryInputShape,
    colors: TextFieldColors = stationeryTextFieldColors(),
) {
    val state = rememberSyncedTextFieldState(value, onValueChange)
    val onKeyboardAction =
        remember(keyboardOptions, keyboardActions) {
            keyboardActions.toKeyboardActionHandler(keyboardOptions)
        }
    if (obfuscationMode != null) {
        OutlinedSecureTextField(
            state = state,
            modifier = modifier,
            enabled = enabled,
            textStyle = textStyle,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            supportingText = supportingText,
            isError = isError,
            textObfuscationMode = obfuscationMode,
            keyboardOptions = keyboardOptions,
            onKeyboardAction = onKeyboardAction,
            shape = shape,
            colors = colors,
        )
    } else {
        OutlinedTextField(
            state = state,
            modifier = modifier,
            enabled = enabled,
            readOnly = readOnly,
            textStyle = textStyle,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            supportingText = supportingText,
            isError = isError,
            keyboardOptions = keyboardOptions,
            onKeyboardAction = onKeyboardAction,
            lineLimits =
                if (singleLine) {
                    TextFieldLineLimits.SingleLine
                } else {
                    TextFieldLineLimits.MultiLine(
                        minHeightInLines = minLines,
                        maxHeightInLines = maxLines,
                    )
                },
            shape = shape,
            colors = colors,
        )
    }
}

/**
 * Maps a secret-field visibility flag to the corresponding [TextObfuscationMode].
 */
fun secretObfuscationMode(visible: Boolean): TextObfuscationMode =
    if (visible) {
        TextObfuscationMode.Visible
    } else {
        TextObfuscationMode.Hidden
    }

/**
 * Standard [KeyboardOptions] for password, passphrase, and token fields: forces
 * [KeyboardType.Password] and disables keyboard autocorrect.
 */
fun secretKeyboardOptions(imeAction: ImeAction = ImeAction.Unspecified): KeyboardOptions =
    KeyboardOptions(
        keyboardType = KeyboardType.Password,
        autoCorrectEnabled = false,
        imeAction = imeAction,
    )

/**
 * Shared accessible visibility toggle button for password, passphrase, and bearer token fields.
 */
@Composable
fun SecretVisibilityToggleButton(
    visible: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconSize: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
    showContentDescription: String = stringResource(R.string.account_show_password_cd),
    hideContentDescription: String = stringResource(R.string.account_hide_password_cd),
) {
    StationeryIconButton(
        onClick = onToggle,
        imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
        contentDescription = if (visible) hideContentDescription else showContentDescription,
        modifier = modifier,
        enabled = enabled,
        iconSize = iconSize,
        tint = tint,
    )
}

/**
 * Password, passphrase, or token variant of [StationeryTextField] managing its own
 * [rememberSaveable] visibility state, disabling keyboard autocorrect, enforcing single-line
 * input, and propagating [enabled] to the trailing [SecretVisibilityToggleButton].
 */
@Composable
fun StationeryPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable TextFieldLabelScope.() -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    imeAction: ImeAction = ImeAction.Unspecified,
    keyboardOptions: KeyboardOptions = secretKeyboardOptions(imeAction),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: Shape = StationeryInputShape,
    colors: TextFieldColors = stationeryTextFieldColors(),
    showContentDescription: String = stringResource(R.string.account_show_password_cd),
    hideContentDescription: String = stringResource(R.string.account_hide_password_cd),
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    StationeryPasswordField(
        value = value,
        onValueChange = onValueChange,
        visible = visible,
        onToggleVisibility = { visible = !visible },
        modifier = modifier,
        enabled = enabled,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        supportingText = supportingText,
        isError = isError,
        imeAction = imeAction,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = shape,
        colors = colors,
        showContentDescription = showContentDescription,
        hideContentDescription = hideContentDescription,
    )
}

/**
 * Password, passphrase, or token variant of [StationeryTextField] with hoisted [visible] state.
 * Pass `onToggleVisibility = null` for linked fields (such as a confirm-passphrase input) to omit
 * the trailing visibility toggle button while still following [visible].
 */
@Composable
fun StationeryPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    visible: Boolean,
    onToggleVisibility: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable TextFieldLabelScope.() -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    imeAction: ImeAction = ImeAction.Unspecified,
    keyboardOptions: KeyboardOptions = secretKeyboardOptions(imeAction),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: Shape = StationeryInputShape,
    colors: TextFieldColors = stationeryTextFieldColors(),
    showContentDescription: String = stringResource(R.string.account_show_password_cd),
    hideContentDescription: String = stringResource(R.string.account_hide_password_cd),
) {
    StationeryTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon =
            onToggleVisibility?.let { toggle ->
                {
                    SecretVisibilityToggleButton(
                        visible = visible,
                        onToggle = toggle,
                        enabled = enabled,
                        showContentDescription = showContentDescription,
                        hideContentDescription = hideContentDescription,
                    )
                }
            },
        supportingText = supportingText,
        isError = isError,
        obfuscationMode = secretObfuscationMode(visible),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = true,
        shape = shape,
        colors = colors,
    )
}

/**
 * Reusable `CircleShape` pill button guaranteeing at least [StationeryMinTouchTarget] (`48.dp`)
 * width and height per `DESIGN.md` §4 & §8.
 */
@Composable
fun StationeryPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val disabledContainerColor =
        if (containerColor.alpha == 0f) {
            Color.Transparent
        } else {
            containerColor.copy(alpha = 0.38f)
        }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = containerColor,
                contentColor = contentColor,
                disabledContainerColor = disabledContainerColor,
                disabledContentColor = contentColor.copy(alpha = 0.38f),
            ),
        border = border,
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
        contentPadding = contentPadding,
        modifier =
            modifier.sizeIn(
                minWidth = StationeryMinTouchTarget,
                minHeight = StationeryMinTouchTarget,
            ),
        content = content,
    )
}

/**
 * Accessible icon button guaranteeing at least a `48.dp × 48.dp` touch target and requiring
 * a non-null screen reader [contentDescription] per `DESIGN.md` §8.
 */
@Composable
fun StationeryIconButton(
    onClick: () -> Unit,
    imageVector: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconSize: Dp = 20.dp,
    tint: Color = LocalContentColor.current,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(contentColor = tint),
        modifier =
            modifier.sizeIn(
                minWidth = StationeryMinTouchTarget,
                minHeight = StationeryMinTouchTarget,
            ),
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Circular tonal icon button guaranteeing at least a `48.dp × 48.dp` touch target and requiring
 * a non-null screen reader [contentDescription] per `DESIGN.md` §4 & §8.
 */
@Composable
fun StationeryCompactTonalIconButton(
    onClick: () -> Unit,
    imageVector: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconSize: Dp = 20.dp,
) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors =
            IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = containerColor,
                contentColor = contentColor,
            ),
        modifier =
            modifier.sizeIn(
                minWidth = StationeryMinTouchTarget,
                minHeight = StationeryMinTouchTarget,
            ),
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Compact pill/chip wrapper enforcing [StationeryMinTouchTarget] (`48.dp × 48.dp`) interactive
 * bounds around a visually compact [Surface] whenever [onClick] is non-null per `DESIGN.md` §8.
 *
 * When [onClick] is null (for example, non-clickable badges in selection mode), renders only the
 * lightweight [Surface] without expanding layout bounds.
 */
@Composable
fun StationeryCompactChipHitTarget(
    shape: Shape,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (onClick != null) {
        Box(
            modifier =
                modifier
                    .sizeIn(
                        minWidth = StationeryMinTouchTarget,
                        minHeight = StationeryMinTouchTarget,
                    ).clip(shape)
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = shape,
                color = containerColor,
                contentColor = contentColor,
                content = content,
            )
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
            content = content,
        )
    }
}

/**
 * Accessible full-row checkbox toggle guaranteeing at least [StationeryMinTouchTarget] (`48.dp`)
 * height and exposing [Role.Checkbox] semantics across the entire row so tapping either the
 * checkbox or its label toggles state per `DESIGN.md` §8.
 */
@Composable
fun StationeryCheckboxRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SemanticToggleRow(
        checked = checked,
        onCheckedChange = onCheckedChange,
        role = Role.Checkbox,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().clip(StationeryIconBadgeShape),
        contentPadding = PaddingValues(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color =
                if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Shared accessible segmented radio control modeled on Things 3 pill tracks.
 *
 * Wraps options in [Modifier.selectableGroup] and enforces [StationeryMinTouchTarget] (`48.dp`)
 * and [Modifier.selectable] with [Role.RadioButton] on every segment so TalkBack announces
 * each option as a radio button with selected state.
 */
@Composable
fun <T> StationerySegmentedRadioGroup(
    options: List<T>,
    selected: T,
    optionLabel: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    equalWidth: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    selectedContentColor: Color = MaterialTheme.colorScheme.primary,
    unselectedContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    labelStyle: TextStyle = MaterialTheme.typography.labelLarge,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = if (equalWidth) modifier.fillMaxWidth() else modifier,
    ) {
        Row(
            modifier =
                (if (equalWidth) Modifier.fillMaxWidth() else Modifier)
                    .padding(4.dp)
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { option ->
                val isSelected = selected == option
                val segmentModifier =
                    (if (equalWidth) Modifier.weight(1f) else Modifier.widthIn(min = StationeryMinTouchTarget))
                        .heightIn(min = StationeryMinTouchTarget)
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        )
                Surface(
                    shape = CircleShape,
                    color =
                        if (isSelected) {
                            thingsSegmentedActivePillContainerColor()
                        } else {
                            Color.Transparent
                        },
                    shadowElevation = if (isSelected) thingsPaperShadowElevation() else 0.dp,
                    modifier = segmentModifier,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = optionLabel(option),
                            style =
                                labelStyle.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            color = if (isSelected) selectedContentColor else unselectedContentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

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
        modifier =
            modifier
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
fun EmailProvider.iconRes(): Int =
    when (this) {
        EmailProvider.GOOGLE -> R.drawable.ic_provider_google
        EmailProvider.QQ_MAIL -> R.drawable.ic_provider_qq
        EmailProvider.NETEASE_163 -> R.drawable.ic_provider_163
        EmailProvider.MICROSOFT -> R.drawable.ic_provider_microsoft
        EmailProvider.FASTMAIL -> R.drawable.ic_provider_fastmail
        EmailProvider.ICLOUD -> R.drawable.ic_provider_icloud
        EmailProvider.CUSTOM -> R.drawable.ic_provider_custom_imap
    }
