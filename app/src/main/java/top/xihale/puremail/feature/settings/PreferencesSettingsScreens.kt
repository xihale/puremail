package top.xihale.puremail.feature.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.AutoAdvanceBehavior
import top.xihale.puremail.data.DefaultReplyAction
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.MailDeliveryMode
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.NotificationTriageAction
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.resolveUse24HourClock
import top.xihale.puremail.push.NotificationHelper
import top.xihale.puremail.push.NotificationPolicy
import top.xihale.puremail.push.canPostPromotedNotifications
import top.xihale.puremail.push.isIgnoringBatteryOptimizations
import top.xihale.puremail.push.isPromotedNotificationsSupported
import top.xihale.puremail.push.openAppNotificationPromotionSettings
import top.xihale.puremail.push.openAppNotificationSettings
import top.xihale.puremail.push.openNotificationChannelSettings
import top.xihale.puremail.push.requestIgnoreBatteryOptimizations
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SectionRadioItem
import top.xihale.puremail.ui.components.SectionSwitchItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.SingleChoicePickerDialog
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryDialogDismissButton
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.SyncIntervalSlider
import top.xihale.puremail.ui.components.displayLabel
import top.xihale.puremail.ui.components.formatStreamScopeValue
import top.xihale.puremail.ui.components.rememberOnResumeState
import top.xihale.puremail.ui.components.resolveInboxListDensityMetrics
import top.xihale.puremail.ui.components.syncIntervalDisplayLabel
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.AlternateEmail
import top.xihale.puremail.ui.icons.Archive
import top.xihale.puremail.ui.icons.Article
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.Bedtime
import top.xihale.puremail.ui.icons.BrightnessAuto
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.Contacts
import top.xihale.puremail.ui.icons.Contrast
import top.xihale.puremail.ui.icons.DarkMode
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.ExpandLess
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.Forum
import top.xihale.puremail.ui.icons.Image
import top.xihale.puremail.ui.icons.Inbox
import top.xihale.puremail.ui.icons.Language
import top.xihale.puremail.ui.icons.LightMode
import top.xihale.puremail.ui.icons.NotificationsActive
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.Palette
import top.xihale.puremail.ui.icons.Quickreply
import top.xihale.puremail.ui.icons.Reply
import top.xihale.puremail.ui.icons.ReplyAll
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.StarOutline
import top.xihale.puremail.ui.icons.SwipeLeft
import top.xihale.puremail.ui.icons.SwipeRight
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.util.AppLanguage
import top.xihale.puremail.util.LocalizedDateFormatters
import top.xihale.puremail.util.PureMailLocaleManager
import top.xihale.puremail.util.isContactsPermissionPermanentlyDenied
import top.xihale.puremail.util.openAppDetailsSettings
import top.xihale.puremail.widget.PureMailWidgetUpdater
import java.time.LocalTime

/**
 * Appearance settings: Theme mode (System / Light / Dark), Dynamic Color (Android 12+),
 * Pure Dark OLED mode, and Time Format.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AppearanceSettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val haptics = rememberPureMailHaptics(enabled = settings.hapticsEnabled)
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val supportsPerAppLanguage = PureMailLocaleManager.isSupported()
    var currentLanguage by remember(context) {
        mutableStateOf(PureMailLocaleManager.getCurrentLanguage(context))
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_appearance_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_appearance_section_theme))
            val themes =
                listOf(
                    Triple(ThemePreference.SYSTEM, stringResource(R.string.settings_theme_follow_system), Icons.Rounded.BrightnessAuto),
                    Triple(ThemePreference.LIGHT, stringResource(R.string.settings_theme_light), Icons.Rounded.LightMode),
                    Triple(ThemePreference.DARK, stringResource(R.string.settings_theme_dark), Icons.Rounded.DarkMode),
                )
            SectionCard(
                itemCount = themes.size,
                modifier = Modifier.selectableGroup(),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (pref, label, icon) = themes[index]
                SectionRadioItem(
                    title = label,
                    icon = icon,
                    selected = settings.themePreference == pref,
                    onClick = { viewModel.setThemePreference(pref) },
                )
            }

            SectionHeader(stringResource(R.string.settings_appearance_section_colors))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_appearance_dynamic_color_title),
                            subtitle =
                                if (supportsDynamicColor) {
                                    stringResource(R.string.settings_appearance_dynamic_color_subtitle)
                                } else {
                                    stringResource(R.string.settings_appearance_dynamic_color_unsupported)
                                },
                            icon = Icons.Rounded.Palette,
                            checked = settings.dynamicColor && supportsDynamicColor,
                            onCheckedChange = viewModel::setDynamicColor,
                            enabled = supportsDynamicColor,
                        )
                    }

                    else -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_appearance_pure_dark_title),
                            subtitle = stringResource(R.string.settings_appearance_pure_dark_subtitle),
                            icon = Icons.Rounded.Contrast,
                            checked = settings.pureDark,
                            onCheckedChange = viewModel::setPureDark,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_appearance_section_inbox_list))
            InboxListPreviewCard(
                density = settings.inboxDensity,
                previewLines = settings.previewLines,
                conversationView = settings.conversationView,
                contactPictures = settings.contactPictures,
                timeFormat = settings.timeFormat,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = OpenMailboxSpacing.lg,
                                        vertical = OpenMailboxSpacing.md,
                                    ),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(R.string.settings_appearance_list_density_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            FlowRow(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 32.dp)
                                        .selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                            ) {
                                INBOX_DENSITY_CHIP_ORDER.forEach { option ->
                                    val selected = settings.inboxDensity == option
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            if (!selected) {
                                                haptics.segmentTick()
                                                viewModel.setInboxDensity(option)
                                            }
                                        },
                                        leadingIcon =
                                            if (selected) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                        label = { Text(option.displayLabel()) },
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        val clampedPreviewLines = SettingsRepository.clampPreviewLines(settings.previewLines)
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = OpenMailboxSpacing.lg,
                                        vertical = OpenMailboxSpacing.md,
                                    ),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Article,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(R.string.settings_appearance_preview_lines_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            FlowRow(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 32.dp)
                                        .selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                            ) {
                                PREVIEW_LINE_OPTIONS.forEach { lines ->
                                    val selected = clampedPreviewLines == lines
                                    val accessibilityLabel = previewLinesLabel(lines)
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            if (!selected) {
                                                haptics.segmentTick()
                                                viewModel.setPreviewLines(lines)
                                            }
                                        },
                                        leadingIcon =
                                            if (selected) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                        label = {
                                            Text(
                                                if (lines == 0) {
                                                    stringResource(R.string.settings_appearance_preview_lines_off)
                                                } else {
                                                    lines.toString()
                                                },
                                            )
                                        },
                                        modifier =
                                            Modifier.semantics {
                                                contentDescription = accessibilityLabel
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_categories_title),
                            subtitle = stringResource(R.string.settings_reading_categories_subtitle),
                            icon = Icons.Rounded.Inbox,
                            checked = settings.categoriesEnabled,
                            onCheckedChange = viewModel::setCategoriesEnabled,
                        )
                    }

                    1 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_conversation_view_title),
                            subtitle = stringResource(R.string.settings_reading_conversation_view_subtitle),
                            icon = Icons.Rounded.Forum,
                            checked = settings.conversationView,
                            onCheckedChange = viewModel::setConversationView,
                        )
                    }

                    else -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_contact_pictures_title),
                            subtitle = stringResource(R.string.settings_reading_contact_pictures_subtitle),
                            icon = Icons.Rounded.Person,
                            checked = settings.contactPictures,
                            onCheckedChange = viewModel::setContactPictures,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_appearance_section_time_format))
            val formats =
                listOf(
                    TimeFormatPreference.SYSTEM to stringResource(R.string.settings_time_format_system),
                    TimeFormatPreference.H12 to stringResource(R.string.settings_time_format_12h),
                    TimeFormatPreference.H24 to stringResource(R.string.settings_time_format_24h),
                )
            SectionCard(
                itemCount = formats.size,
                modifier = Modifier.selectableGroup(),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (fmt, label) = formats[index]
                SectionRadioItem(
                    title = label,
                    selected = settings.timeFormat == fmt,
                    onClick = { viewModel.setTimeFormat(fmt) },
                )
            }

            if (supportsPerAppLanguage) {
                SectionHeader(stringResource(R.string.settings_appearance_section_language))
                val languages =
                    listOf(
                        Triple(
                            AppLanguage.SYSTEM,
                            stringResource(R.string.settings_language_system),
                            stringResource(R.string.settings_language_system_subtitle),
                        ),
                        Triple(
                            AppLanguage.ENGLISH,
                            stringResource(R.string.settings_language_english),
                            null,
                        ),
                        Triple(
                            AppLanguage.CHINESE,
                            stringResource(R.string.settings_language_chinese),
                            null,
                        ),
                    )
                SectionCard(
                    itemCount = languages.size,
                    modifier = Modifier.selectableGroup(),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val (lang, label, subtitle) = languages[index]
                    SectionRadioItem(
                        title = label,
                        subtitle = subtitle,
                        icon = if (lang == AppLanguage.SYSTEM) Icons.Rounded.Language else null,
                        selected = currentLanguage == lang,
                        onClick = {
                            if (lang != currentLanguage) {
                                haptics.segmentTick()
                                currentLanguage = lang
                                PureMailLocaleManager.setLanguage(context, lang)
                                val appContext = context.applicationContext
                                val updateScope =
                                    (appContext as? PureMailApp)?.container?.applicationScope ?: coroutineScope
                                updateScope.launch(Dispatchers.IO) {
                                    PureMailWidgetUpdater.requestUpdate(appContext)
                                }
                            }
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

private val INBOX_DENSITY_CHIP_ORDER =
    listOf(
        InboxDensity.COMPACT,
        InboxDensity.DEFAULT,
        InboxDensity.COMFORTABLE,
    )

private val PREVIEW_LINE_OPTIONS = listOf(0, 1, 2, 3)

@Composable
private fun InboxDensity.displayLabel(): String =
    when (this) {
        InboxDensity.COMFORTABLE -> stringResource(R.string.settings_appearance_density_comfortable)
        InboxDensity.DEFAULT -> stringResource(R.string.settings_appearance_density_default)
        InboxDensity.COMPACT -> stringResource(R.string.settings_appearance_density_compact)
    }

@Composable
private fun previewLinesLabel(lines: Int): String {
    val clamped = SettingsRepository.clampPreviewLines(lines)
    return if (clamped == 0) {
        stringResource(R.string.settings_appearance_preview_lines_off)
    } else {
        pluralStringResource(R.plurals.settings_appearance_preview_lines_count, clamped, clamped)
    }
}

@Composable
internal fun InboxListPreviewCard(
    density: InboxDensity,
    previewLines: Int,
    conversationView: Boolean = true,
    contactPictures: Boolean = true,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    modifier: Modifier = Modifier,
) {
    val metrics = resolveInboxListDensityMetrics(density = density, previewLines = previewLines)
    val is24HourSystem = LocalIs24HourClock.current
    val locale = LocalLocale.current.platformLocale
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    val timestamp1 =
        remember(use24h, locale) {
            LocalizedDateFormatters.formatTime(
                temporal = LocalTime.of(10, 42),
                use24h = use24h,
                locale = locale,
            )
        }
    val timestamp2 =
        remember(use24h, locale) {
            LocalizedDateFormatters.formatTime(
                temporal = LocalTime.of(9, 15),
                use24h = use24h,
                locale = locale,
            )
        }

    SectionCard(
        itemCount = 2,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) { index ->
        when (index) {
            0 -> {
                InboxPreviewSampleRow(
                    initials = "AL",
                    sender = stringResource(R.string.settings_appearance_preview_sender_1),
                    subject = stringResource(R.string.settings_appearance_preview_subject_1),
                    snippet = stringResource(R.string.settings_appearance_preview_snippet_1),
                    timestamp = timestamp1,
                    isUnread = true,
                    isStarred = false,
                    messageCount = if (conversationView) 3 else 1,
                    showContactPicture = contactPictures,
                    attachmentLabel = stringResource(R.string.settings_appearance_preview_attachment_1),
                    showAttachmentChip = metrics.showAttachmentChips,
                    avatarSize = metrics.avatarSize,
                    verticalPadding = metrics.verticalPadding,
                    previewLines = metrics.previewLines,
                )
            }

            else -> {
                InboxPreviewSampleRow(
                    initials = "MK",
                    sender = stringResource(R.string.settings_appearance_preview_sender_2),
                    subject = stringResource(R.string.settings_appearance_preview_subject_2),
                    snippet = stringResource(R.string.settings_appearance_preview_snippet_2),
                    timestamp = timestamp2,
                    isUnread = false,
                    isStarred = true,
                    messageCount = 1,
                    showContactPicture = contactPictures,
                    attachmentLabel = null,
                    showAttachmentChip = false,
                    avatarSize = metrics.avatarSize,
                    verticalPadding = metrics.verticalPadding,
                    previewLines = metrics.previewLines,
                )
            }
        }
    }
}

@Composable
private fun InboxPreviewSampleRow(
    initials: String,
    sender: String,
    subject: String,
    snippet: String,
    timestamp: String,
    isUnread: Boolean,
    isStarred: Boolean,
    messageCount: Int,
    showContactPicture: Boolean,
    attachmentLabel: String?,
    showAttachmentChip: Boolean,
    avatarSize: androidx.compose.ui.unit.Dp,
    verticalPadding: androidx.compose.ui.unit.Dp,
    previewLines: Int,
) {
    val hasAttachment = attachmentLabel != null
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = verticalPadding),
        verticalAlignment = Alignment.Top,
    ) {
        if (showContactPicture) {
            Box(
                modifier =
                    Modifier
                        .size(avatarSize)
                        .clip(CircleShape)
                        .background(
                            if (isUnread) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = initials,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color =
                        if (isUnread) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                if (isUnread) {
                    Box(
                        modifier =
                            Modifier
                                .size(8.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                }
                Text(
                    text = sender,
                    style =
                        if (isUnread) {
                            MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        } else {
                            MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        },
                    color =
                        if (isUnread) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f)
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (messageCount > 1) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = messageCount.toString(),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                if (hasAttachment && !showAttachmentChip) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = timestamp,
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                    color =
                        if (isUnread) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.80f)
                        },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = subject,
                        style =
                            if (isUnread) {
                                MaterialTheme.typography.titleSmall.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            } else {
                                MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Normal,
                                )
                            },
                        color =
                            if (isUnread) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (previewLines > 0) {
                        Text(
                            text = snippet,
                            style =
                                MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 17.sp,
                                ),
                            color =
                                if (isUnread) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
                                },
                            maxLines = previewLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (attachmentLabel != null && showAttachmentChip) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AttachFile,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = attachmentLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Icon(
                    imageVector = if (isStarred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = null,
                    tint =
                        if (isStarred) {
                            thingsTodayYellowColor()
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Reading & Swipes settings: remote image privacy, trusted senders, left/right swipe actions,
 * auto-advance behavior, and delete/archive confirmations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingSettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    var pickingSwipeLeft by remember { mutableStateOf(false) }
    var pickingSwipeRight by remember { mutableStateOf(false) }
    var pickingAutoAdvance by remember { mutableStateOf(false) }
    var managingTrustedImageSenders by remember { mutableStateOf(false) }

    if (pickingSwipeLeft) {
        SwipeActionPickerDialog(
            title = stringResource(R.string.settings_reading_swipe_left_dialog),
            selected = settings.swipeLeft,
            onSelect = { action ->
                viewModel.setSwipeLeft(action)
                pickingSwipeLeft = false
            },
            onDismiss = { pickingSwipeLeft = false },
        )
    }

    if (pickingSwipeRight) {
        SwipeActionPickerDialog(
            title = stringResource(R.string.settings_reading_swipe_right_dialog),
            selected = settings.swipeRight,
            onSelect = { action ->
                viewModel.setSwipeRight(action)
                pickingSwipeRight = false
            },
            onDismiss = { pickingSwipeRight = false },
        )
    }

    if (pickingAutoAdvance) {
        AutoAdvancePickerDialog(
            selected = settings.autoAdvance,
            onSelect = { behavior ->
                viewModel.setAutoAdvance(behavior)
                pickingAutoAdvance = false
            },
            onDismiss = { pickingAutoAdvance = false },
        )
    }

    if (managingTrustedImageSenders) {
        TrustedImageSendersSheet(
            trustedSenders = settings.allowedRemoteImageSenders,
            onRemoveSender = viewModel::removeAllowedRemoteImageSender,
            onClearAll = {
                viewModel.clearAllowedRemoteImageSenders()
                managingTrustedImageSenders = false
            },
            onDismiss = { managingTrustedImageSenders = false },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }

    SettingsFeedbackHost(
        state = state,
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_reading_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_reading_section_typography))
            ReadingTextSizeCard(
                scalePercent = settings.readingTextScalePercent,
                hapticsEnabled = settings.hapticsEnabled,
                onScaleChange = viewModel::setReadingTextScalePercent,
            )

            SectionHeader(stringResource(R.string.settings_reading_section_privacy))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_remote_images_title),
                            subtitle = stringResource(R.string.settings_reading_remote_images_subtitle),
                            icon = Icons.Rounded.Image,
                            checked = settings.loadRemoteImages,
                            onCheckedChange = viewModel::setLoadRemoteImages,
                        )
                    }

                    else -> {
                        val trustedCount = settings.allowedRemoteImageSenders.size
                        SectionItem(
                            title = stringResource(R.string.settings_reading_trusted_image_senders_title),
                            subtitle =
                                if (trustedCount == 0) {
                                    stringResource(R.string.settings_reading_trusted_image_senders_empty)
                                } else {
                                    pluralStringResource(
                                        R.plurals.settings_reading_trusted_image_senders_count,
                                        trustedCount,
                                        trustedCount,
                                    )
                                },
                            icon = Icons.Rounded.AlternateEmail,
                            onClick = { managingTrustedImageSenders = true },
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_reading_section_swipe))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_reading_swipe_left),
                            subtitle = settings.swipeLeft.displayLabel(),
                            icon = Icons.Rounded.SwipeLeft,
                            onClick = { pickingSwipeLeft = true },
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_reading_swipe_right),
                            subtitle = settings.swipeRight.displayLabel(),
                            icon = Icons.Rounded.SwipeRight,
                            onClick = { pickingSwipeRight = true },
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_reading_section_navigation))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = stringResource(R.string.settings_reading_auto_advance),
                    subtitle = settings.autoAdvance.displayLabel(),
                    icon = Icons.AutoMirrored.Rounded.ArrowForward,
                    onClick = { pickingAutoAdvance = true },
                )
            }

            SectionHeader(stringResource(R.string.settings_reading_section_confirmations))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_confirm_delete_title),
                            subtitle = stringResource(R.string.settings_reading_confirm_delete_subtitle),
                            icon = Icons.Outlined.DeleteOutline,
                            checked = settings.confirmBeforeDeleting,
                            onCheckedChange = viewModel::setConfirmBeforeDeleting,
                        )
                    }

                    else -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_confirm_archive_title),
                            subtitle = stringResource(R.string.settings_reading_confirm_archive_subtitle),
                            icon = Icons.Outlined.Archive,
                            checked = settings.confirmBeforeArchiving,
                            onCheckedChange = viewModel::setConfirmBeforeArchiving,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ReadingTextSizeCard(
    scalePercent: Int,
    hapticsEnabled: Boolean,
    onScaleChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val presets = SettingsRepository.READING_TEXT_SCALE_PRESETS
    val clampedPercent = SettingsRepository.clampReadingTextScalePercent(scalePercent)
    val multiplier = SettingsRepository.readingTextScaleMultiplier(clampedPercent)
    val nearestPresetIndex =
        remember(clampedPercent) {
            presets.indices.minByOrNull { kotlin.math.abs(presets[it] - clampedPercent) } ?: 1
        }
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
    val sliderState =
        rememberSliderState(
            value = nearestPresetIndex.toFloat(),
            steps = presets.size - 2,
            trackRange = 0f..presets.lastIndex.toFloat(),
        )
    LaunchedEffect(nearestPresetIndex) {
        val target = nearestPresetIndex.toFloat()
        if (sliderState.value != target) {
            sliderState.value = target
        }
    }
    val sliderCd = stringResource(R.string.settings_reading_text_size_slider_cd, clampedPercent)
    val scheme = MaterialTheme.colorScheme

    SectionCard(
        itemCount = 1,
        modifier = modifier,
        containerColor = scheme.surfaceContainerLow,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.settings_reading_text_size_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    Text(
                        text = stringResource(R.string.settings_reading_text_size_percent, clampedPercent),
                        style =
                            MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                        color = scheme.primary,
                    )
                    TextButton(
                        onClick = {
                            if (clampedPercent != SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT) {
                                haptics.segmentTick()
                                onScaleChange(SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT)
                            }
                        },
                        enabled = clampedPercent != SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_reading_text_size_reset),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                Text(
                    text = "A",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                Slider(
                    state = sliderState,
                    onValueChange = { raw ->
                        val nextIndex =
                            kotlin.math
                                .round(raw)
                                .toInt()
                                .coerceIn(0, presets.lastIndex)
                        val nextPercent = presets[nextIndex]
                        if (nextPercent != clampedPercent) {
                            haptics.segmentTick()
                            onScaleChange(nextPercent)
                        }
                    },
                    colors =
                        SliderDefaults.colors(
                            thumbColor = scheme.primary,
                            activeTrackColor = scheme.primary,
                            activeTickColor = scheme.onPrimary.copy(alpha = 0.65f),
                            inactiveTrackColor = scheme.surfaceContainerHighest,
                            inactiveTickColor = scheme.onSurfaceVariant.copy(alpha = 0.55f),
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { contentDescription = sliderCd },
                )
                Text(
                    text = "A",
                    style =
                        MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                presets.forEach { preset ->
                    val isSelected = clampedPercent == preset
                    Surface(
                        shape = CircleShape,
                        color = if (isSelected) scheme.primary else scheme.surfaceContainer,
                        contentColor = if (isSelected) scheme.onPrimary else scheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (!isSelected) {
                                            haptics.segmentTick()
                                            onScaleChange(preset)
                                        }
                                    },
                                ),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_reading_text_size_percent, preset),
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = scheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_reading_text_size_preview_subject),
                        style =
                            MaterialTheme.typography.titleMedium.copy(
                                fontSize = (16f * multiplier).sp,
                                lineHeight = (22f * multiplier).sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        color = scheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.settings_reading_text_size_preview_meta),
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                fontSize = (13f * multiplier).sp,
                                lineHeight = (18f * multiplier).sp,
                            ),
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.settings_reading_text_size_preview_body),
                        style =
                            MaterialTheme.typography.bodyMedium.copy(
                                fontSize = (15.5f * multiplier).sp,
                                lineHeight = (24f * multiplier).sp,
                            ),
                        color = scheme.onSurface,
                    )
                }
            }
        }
    }
}

/**
 * Compose & Sending settings: default reply action, undo send delay, device contacts in compose,
 * templates shortcut, and send confirmation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposeSettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTemplates: () -> Unit = {},
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    val templates by mailRepository.templates.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var hasContactsPermission by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionCheckVersion by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasContactsPermission =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
        permissionCheckVersion++
    }
    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            viewModel.setContactsPermissionRequested(true)
            hasContactsPermission = granted
            permissionCheckVersion++
        }
    val isContactsPermanentlyDenied =
        remember(
            context,
            hasContactsPermission,
            settings.contactsPermissionRequested,
            permissionCheckVersion,
        ) {
            isContactsPermissionPermanentlyDenied(
                context = context,
                hasPermission = hasContactsPermission,
                permissionRequested = settings.contactsPermissionRequested,
            )
        }
    var pickingDefaultReplyAction by remember { mutableStateOf(false) }
    var pickingUndoSendDelay by remember { mutableStateOf(false) }

    if (pickingDefaultReplyAction) {
        DefaultReplyActionPickerDialog(
            selected = settings.defaultReplyAction,
            onSelect = { action ->
                viewModel.setDefaultReplyAction(action)
                pickingDefaultReplyAction = false
            },
            onDismiss = { pickingDefaultReplyAction = false },
        )
    }

    if (pickingUndoSendDelay) {
        UndoSendDelayPickerDialog(
            selectedSeconds = settings.undoSendDelaySeconds,
            onSelect = { seconds ->
                viewModel.setUndoSendDelaySeconds(seconds)
                pickingUndoSendDelay = false
            },
            onDismiss = { pickingUndoSendDelay = false },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }

    SettingsFeedbackHost(
        state = state,
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_compose_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_reading_section_sending))
            SectionCard(
                itemCount = 4,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_reading_default_reply_action),
                            subtitle = settings.defaultReplyAction.displayLabel(),
                            icon =
                                if (settings.defaultReplyAction == DefaultReplyAction.REPLY_ALL) {
                                    Icons.AutoMirrored.Outlined.ReplyAll
                                } else {
                                    Icons.AutoMirrored.Outlined.Reply
                                },
                            onClick = { pickingDefaultReplyAction = true },
                        )
                    }

                    1 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_reading_undo_send),
                            subtitle = undoSendDelayLabel(settings.undoSendDelaySeconds),
                            icon = Icons.Rounded.Schedule,
                            onClick = { pickingUndoSendDelay = true },
                        )
                    }

                    2 -> {
                        val contactsToggleChecked = settings.deviceContactsSuggestionsEnabled && hasContactsPermission
                        val contactsSubtitle =
                            when {
                                !settings.deviceContactsSuggestionsEnabled -> {
                                    stringResource(R.string.settings_reading_device_contacts_subtitle_disabled)
                                }

                                hasContactsPermission -> {
                                    stringResource(R.string.settings_reading_device_contacts_subtitle_enabled)
                                }

                                isContactsPermanentlyDenied -> {
                                    stringResource(R.string.settings_reading_device_contacts_subtitle_open_settings)
                                }

                                else -> {
                                    stringResource(R.string.settings_reading_device_contacts_subtitle_permission_needed)
                                }
                            }
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_device_contacts_title),
                            subtitle = contactsSubtitle,
                            icon = Icons.Outlined.Contacts,
                            checked = contactsToggleChecked,
                            onCheckedChange = { enabled ->
                                viewModel.setDeviceContactsSuggestionsEnabled(enabled)
                                if (enabled && !hasContactsPermission) {
                                    val permanentlyDenied =
                                        isContactsPermissionPermanentlyDenied(
                                            context = context,
                                            hasPermission = hasContactsPermission,
                                            permissionRequested = settings.contactsPermissionRequested,
                                        )
                                    if (permanentlyDenied) {
                                        openAppDetailsSettings(context)
                                    } else {
                                        contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                    }
                                }
                            },
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_templates_title),
                            subtitle = stringResource(R.string.settings_templates_subtitle),
                            icon = Icons.Rounded.Description,
                            badgeText = if (templates.isNotEmpty()) templates.size.toString() else null,
                            onClick = onOpenTemplates,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_reading_section_confirmations))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                val sendConfirmSubtitle =
                    if (settings.undoSendDelaySeconds > 0) {
                        val undoDelayLabel =
                            pluralStringResource(
                                R.plurals.settings_undo_send_seconds,
                                settings.undoSendDelaySeconds,
                                settings.undoSendDelaySeconds,
                            )
                        stringResource(
                            R.string.settings_reading_confirm_send_subtitle_with_undo,
                            undoDelayLabel,
                        )
                    } else {
                        stringResource(R.string.settings_reading_confirm_send_subtitle)
                    }
                SectionSwitchItem(
                    title = stringResource(R.string.settings_reading_confirm_send_title),
                    subtitle = sendConfirmSubtitle,
                    icon = Icons.AutoMirrored.Rounded.Send,
                    checked = settings.confirmBeforeSending,
                    onCheckedChange = viewModel::setConfirmBeforeSending,
                )
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrustedImageSendersSheet(
    trustedSenders: Set<String>,
    onRemoveSender: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sortedSenders = remember(trustedSenders) { trustedSenders.sorted() }
    var confirmingClearAll by remember { mutableStateOf(false) }

    StationeryModalBottomSheet(onDismiss = onDismiss) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.settings_reading_trusted_image_senders_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (sortedSenders.isNotEmpty()) {
                    TextButton(onClick = { confirmingClearAll = true }, shape = CircleShape) {
                        Text(stringResource(R.string.settings_reading_trusted_image_senders_clear_all))
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_reading_trusted_image_senders_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
            if (sortedSenders.isEmpty()) {
                Surface(
                    shape = StationeryInputShape,
                    color = thingsSheetItemContainerColor(),
                    border = thingsPaperBorder(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.settings_reading_trusted_image_senders_empty_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(OpenMailboxSpacing.md),
                    )
                }
            } else {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    sortedSenders.forEach { sender ->
                        Surface(
                            shape = StationeryInputShape,
                            color = thingsSheetItemContainerColor(),
                            border = thingsPaperBorder(),
                            shadowElevation = thingsPaperShadowElevation(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = OpenMailboxSpacing.md, end = OpenMailboxSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                            ) {
                                Text(
                                    text = sender,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { onRemoveSender(sender) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_reading_trusted_image_senders_remove_cd,
                                                sender,
                                            ),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmingClearAll) {
        ConfirmDialog(
            title = stringResource(R.string.settings_reading_trusted_image_senders_clear_dialog_title),
            message = stringResource(R.string.settings_reading_trusted_image_senders_clear_dialog_message),
            confirmLabel = stringResource(R.string.settings_reading_trusted_image_senders_clear_all),
            isDestructive = true,
            icon = Icons.Rounded.DeleteOutline,
            onConfirm = {
                confirmingClearAll = false
                onClearAll()
            },
            onDismiss = { confirmingClearAll = false },
        )
    }
}

@Composable
private fun SwipeActionPickerDialog(
    title: String,
    selected: SwipeAction,
    onSelect: (SwipeAction) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = title,
        options = SwipeAction.entries,
        selected = selected,
        optionLabel = { action -> action.displayLabel() },
        onSelect = onSelect,
        onDismiss = onDismiss,
    )
}

@Composable
private fun SwipeAction.displayLabel(): String =
    when (this) {
        SwipeAction.ARCHIVE -> stringResource(R.string.settings_swipe_archive)
        SwipeAction.DELETE -> stringResource(R.string.settings_swipe_delete)
        SwipeAction.REPORT_SPAM -> stringResource(R.string.settings_swipe_report_spam)
        SwipeAction.MARK_READ -> stringResource(R.string.settings_swipe_mark_read)
        SwipeAction.FLAG -> stringResource(R.string.settings_swipe_flag)
        SwipeAction.PIN -> stringResource(R.string.settings_swipe_pin)
        SwipeAction.REMIND -> stringResource(R.string.settings_swipe_remind)
        SwipeAction.MUTE -> stringResource(R.string.settings_swipe_mute)
        SwipeAction.NONE -> stringResource(R.string.settings_swipe_none)
    }

@Composable
private fun AutoAdvancePickerDialog(
    selected: AutoAdvanceBehavior,
    onSelect: (AutoAdvanceBehavior) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = stringResource(R.string.settings_reading_auto_advance_dialog),
        options = AutoAdvanceBehavior.entries,
        selected = selected,
        optionLabel = { behavior -> behavior.displayLabel() },
        onSelect = onSelect,
        onDismiss = onDismiss,
    )
}

@Composable
private fun AutoAdvanceBehavior.displayLabel(): String =
    when (this) {
        AutoAdvanceBehavior.NEWER -> stringResource(R.string.settings_auto_advance_newer)
        AutoAdvanceBehavior.OLDER -> stringResource(R.string.settings_auto_advance_older)
        AutoAdvanceBehavior.BACK_TO_LIST -> stringResource(R.string.settings_auto_advance_back_to_list)
    }

@Composable
private fun DefaultReplyActionPickerDialog(
    selected: DefaultReplyAction,
    onSelect: (DefaultReplyAction) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = stringResource(R.string.settings_reading_default_reply_action_dialog),
        options = DefaultReplyAction.entries,
        selected = selected,
        optionLabel = { action -> action.displayLabel() },
        onSelect = onSelect,
        onDismiss = onDismiss,
    )
}

@Composable
private fun DefaultReplyAction.displayLabel(): String =
    when (this) {
        DefaultReplyAction.REPLY -> stringResource(R.string.settings_default_reply_action_reply)
        DefaultReplyAction.REPLY_ALL -> stringResource(R.string.settings_default_reply_action_reply_all)
    }

private val UNDO_SEND_DELAY_OPTIONS = listOf(0, 5, 10, 20, 30)

@Composable
private fun UndoSendDelayPickerDialog(
    selectedSeconds: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = stringResource(R.string.settings_reading_undo_send_dialog),
        options = UNDO_SEND_DELAY_OPTIONS,
        selected = selectedSeconds,
        optionLabel = { seconds -> undoSendDelayLabel(seconds) },
        onSelect = onSelect,
        onDismiss = onDismiss,
    )
}

@Composable
private fun undoSendDelayLabel(seconds: Int): String =
    if (seconds <= 0) {
        stringResource(R.string.settings_undo_send_off)
    } else {
        pluralStringResource(R.plurals.settings_undo_send_seconds, seconds, seconds)
    }

/**
 * Notifications settings: Delivery, Categories & accounts, Schedule & timing, and Alerts & rules.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NotificationsSettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenPushRelay: () -> Unit = {},
    onOpenSetupGuide: () -> Unit = {},
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    var pickingQuietStart by remember { mutableStateOf(false) }
    var pickingQuietEnd by remember { mutableStateOf(false) }
    var pickingDigestTime by remember { mutableStateOf(false) }
    var pickingBurstWindow by remember { mutableStateOf(false) }
    var pickingTriageAction by remember { mutableStateOf(false) }
    var pickingChannelAccountForCategory by remember { mutableStateOf<Category?>(null) }
    var editingStreamRule by remember { mutableStateOf<StreamRule?>(null) }
    var pendingDeleteStreamRule by remember { mutableStateOf<StreamRule?>(null) }
    var advancedDeliveryExpanded by rememberSaveable { mutableStateOf(false) }

    val batteryIgnored by rememberOnResumeState(context) {
        isIgnoringBatteryOptimizations(context)
    }
    val relayActive = settings.pushRelayEnabled && settings.unifiedPushEndpoint.isNotBlank()
    val selectedDeliveryMode = settings.selectedMailDeliveryMode
    val showIntervalSlider =
        settings.notificationsEnabled &&
            !relayActive &&
            selectedDeliveryMode == MailDeliveryMode.PERIODIC
    var sliderMinutes by remember(settings.backgroundSyncIntervalMinutes) {
        mutableIntStateOf(settings.backgroundSyncIntervalMinutes)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshStreamRules()
    }

    editingStreamRule?.let { rule ->
        DeliveryModePickerDialog(
            rule = rule,
            onSelectMode = { mode ->
                viewModel.updateStreamRuleMode(rule, mode)
                editingStreamRule = null
            },
            onDismiss = { editingStreamRule = null },
        )
    }

    pendingDeleteStreamRule?.let { rule ->
        val scopeLabel = rule.scopeKind.displayLabel()
        val formattedScopeValue = formatStreamScopeValue(rule.scopeKind, rule.scopeValue)
        ConfirmDialog(
            title = stringResource(R.string.settings_notifications_cadence_delete_dialog_title),
            message =
                stringResource(
                    R.string.settings_notifications_cadence_delete_dialog_message,
                    "$scopeLabel · $formattedScopeValue",
                ),
            confirmLabel = stringResource(R.string.settings_notifications_cadence_reset),
            isDestructive = true,
            icon = Icons.Outlined.DeleteOutline,
            onConfirm = {
                pendingDeleteStreamRule = null
                viewModel.deleteStreamRule(rule.id)
            },
            onDismiss = { pendingDeleteStreamRule = null },
        )
    }

    if (pickingQuietStart) {
        HourPickerDialog(
            title = stringResource(R.string.settings_notifications_quiet_start_dialog),
            selectedHour = settings.quietHoursStartHour,
            onSelect = { hour ->
                viewModel.setQuietHoursStartHour(hour)
                pickingQuietStart = false
            },
            onDismiss = { pickingQuietStart = false },
        )
    }

    if (pickingQuietEnd) {
        HourPickerDialog(
            title = stringResource(R.string.settings_notifications_quiet_end_dialog),
            selectedHour = settings.quietHoursEndHour,
            onSelect = { hour ->
                viewModel.setQuietHoursEndHour(hour)
                pickingQuietEnd = false
            },
            onDismiss = { pickingQuietEnd = false },
        )
    }

    if (pickingDigestTime) {
        DigestTimePickerDialog(
            initialHour = settings.notificationDigestHour,
            initialMinute = settings.notificationDigestMinute,
            is24Hour = resolveUse24HourClock(settings.timeFormat, LocalIs24HourClock.current),
            onConfirm = { hour, minute ->
                viewModel.setNotificationDigestTime(hour, minute)
                pickingDigestTime = false
            },
            onDismiss = { pickingDigestTime = false },
        )
    }

    if (pickingBurstWindow) {
        BurstWindowPickerDialog(
            selectedMinutes = settings.notificationBurstWindowMinutes,
            onSelect = { minutes ->
                viewModel.setNotificationBurstWindowMinutes(minutes)
                pickingBurstWindow = false
            },
            onDismiss = { pickingBurstWindow = false },
        )
    }

    if (pickingTriageAction) {
        NotificationTriageActionPickerDialog(
            selectedAction = settings.notificationPrimaryAction,
            onSelect = { action ->
                viewModel.setNotificationPrimaryAction(action)
                pickingTriageAction = false
            },
            onDismiss = { pickingTriageAction = false },
        )
    }

    pickingChannelAccountForCategory?.let { category ->
        val connectedAccounts = state.accounts.filter { it.id.isNotBlank() }
        if (connectedAccounts.size >= 2) {
            CategoryChannelAccountPickerDialog(
                category = category,
                accounts = connectedAccounts,
                onSelectAccount = { account ->
                    pickingChannelAccountForCategory = null
                    openAccountNotificationChannel(context, account, category)
                },
                onDismiss = { pickingChannelAccountForCategory = null },
            )
        } else {
            pickingChannelAccountForCategory = null
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }

    SettingsFeedbackHost(
        state = state,
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_notifications_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            NotificationPermissionBanner()

            // Section 1: Delivery
            SectionHeader(stringResource(R.string.settings_notifications_section_delivery))
            val deliveryItems =
                buildList<@Composable () -> Unit> {
                    add {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_enable_title),
                            subtitle = stringResource(R.string.settings_notifications_enable_subtitle),
                            icon = Icons.Rounded.NotificationsActive,
                            checked = settings.notificationsEnabled,
                            onCheckedChange = viewModel::setNotificationsEnabled,
                        )
                    }
                    add {
                        MailDeliveryModeSelector(
                            selectedMode = selectedDeliveryMode,
                            enabled = settings.notificationsEnabled,
                            relayActive = relayActive,
                            relayUrl = settings.pushRelayUrl,
                            batteryIgnored = batteryIgnored,
                            intervalMinutes = sliderMinutes,
                            onSelectMode = { mode ->
                                viewModel.setMailDeliveryMode(mode)
                                if (mode != MailDeliveryMode.MANUAL && !batteryIgnored) {
                                    requestIgnoreBatteryOptimizations(context)
                                }
                            },
                            onOpenPushRelay = onOpenPushRelay,
                        )
                    }
                    if (showIntervalSlider) {
                        add {
                            SyncIntervalSlider(
                                selectedMinutes = sliderMinutes,
                                onMinutesChange = { sliderMinutes = it },
                                onMinutesChangeFinished = {
                                    viewModel.setBackgroundSyncIntervalMinutes(sliderMinutes)
                                },
                                modifier =
                                    Modifier.padding(
                                        horizontal = OpenMailboxSpacing.lg,
                                        vertical = OpenMailboxSpacing.md,
                                    ),
                            )
                        }
                    }
                    add {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_advanced_delivery_title),
                            subtitle = stringResource(R.string.settings_notifications_advanced_delivery_subtitle),
                            onClick = { advancedDeliveryExpanded = !advancedDeliveryExpanded },
                            trailing = {
                                Icon(
                                    imageVector = if (advancedDeliveryExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                        )
                    }
                    if (advancedDeliveryExpanded) {
                        add {
                            SectionItem(
                                title = stringResource(R.string.settings_notifications_relay_title),
                                subtitle =
                                    if (settings.pushRelayEnabled && settings.pushRelayUrl.isNotBlank()) {
                                        stringResource(R.string.settings_notifications_relay_subtitle_on, settings.pushRelayUrl)
                                    } else {
                                        stringResource(R.string.settings_notifications_relay_subtitle_off)
                                    },
                                icon = Icons.Rounded.CloudSync,
                                onClick = onOpenPushRelay,
                            )
                        }
                        add {
                            SectionItem(
                                title = stringResource(R.string.settings_notifications_setup_guide_title),
                                subtitle = stringResource(R.string.settings_notifications_setup_guide_subtitle),
                                icon = Icons.Rounded.Tune,
                                onClick = onOpenSetupGuide,
                            )
                        }
                    }
                }
            SectionCard(
                itemCount = deliveryItems.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                deliveryItems[index]()
            }

            // Section 2: Categories & accounts
            SectionHeader(stringResource(R.string.settings_notifications_section_categories_accounts))
            SectionCard(
                itemCount = Category.entries.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val category = Category.entries[index]
                val enabled = category in settings.notificationCategories
                val isSilent = category in settings.silentNotificationCategories
                val statusLabel =
                    when {
                        !enabled -> stringResource(R.string.settings_notifications_category_off)
                        isSilent -> stringResource(R.string.settings_notifications_category_silent)
                        else -> stringResource(R.string.settings_notifications_category_sound)
                    }
                val rowSubtitle =
                    if (enabled) {
                        stringResource(R.string.settings_notifications_category_subtitle_format, statusLabel)
                    } else {
                        statusLabel
                    }
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(enabled = settings.notificationsEnabled) {
                                when (val action = resolveCategoryChannelTapAction(state.accounts)) {
                                    is CategoryChannelTapAction.OpenAccountChannel -> {
                                        openAccountNotificationChannel(context, action.account, category)
                                    }

                                    CategoryChannelTapAction.PickAccount -> {
                                        pickingChannelAccountForCategory = category
                                    }

                                    CategoryChannelTapAction.OpenAppSettings -> {
                                        openAppNotificationSettings(context)
                                    }
                                }
                            }.padding(
                                start = OpenMailboxSpacing.sm,
                                end = OpenMailboxSpacing.lg,
                                top = OpenMailboxSpacing.sm,
                                bottom = OpenMailboxSpacing.sm,
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    IconButton(
                        onClick = { viewModel.toggleNotificationCategorySound(category) },
                        enabled = settings.notificationsEnabled && enabled,
                    ) {
                        Icon(
                            imageVector =
                                if (!enabled || isSilent) {
                                    Icons.Rounded.NotificationsOff
                                } else {
                                    Icons.Rounded.NotificationsActive
                                },
                            contentDescription =
                                if (isSilent) {
                                    stringResource(R.string.settings_notifications_category_silent)
                                } else {
                                    stringResource(R.string.settings_notifications_category_sound)
                                },
                            tint =
                                if (settings.notificationsEnabled && enabled && !isSilent) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                    val categoryLabel = category.displayLabel()
                    val categoryToggleDescription =
                        stringResource(R.string.settings_notifications_category_toggle_cd, categoryLabel)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = categoryLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color =
                                if (settings.notificationsEnabled && enabled) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                        Text(
                            text = rowSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { viewModel.toggleNotificationCategory(category) },
                        enabled = settings.notificationsEnabled,
                        modifier = Modifier.semantics { contentDescription = categoryToggleDescription },
                    )
                }
            }

            if (state.accounts.isNotEmpty()) {
                Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
                SectionCard(
                    itemCount = state.accounts.size,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val account = state.accounts[index]
                    val isSilenced = account.id in settings.silencedAccountIds
                    PerAccountNotificationCard(
                        account = account,
                        isSilenced = isSilenced,
                        notificationsEnabled = settings.notificationsEnabled,
                        onToggleMuted = { enabled ->
                            viewModel.setAccountSilenced(account.id, silenced = !enabled)
                        },
                        onOpenAccountChannels = {
                            openAccountNotificationChannel(context, account, Category.PRIMARY)
                        },
                    )
                }
            }

            // Section 3: Schedule & timing
            SectionHeader(stringResource(R.string.settings_notifications_section_schedule))
            val formattedDigestTime =
                NotificationPolicy.formatTime(
                    settings.notificationDigestHour,
                    settings.notificationDigestMinute,
                )
            val scheduleItems =
                buildList<@Composable () -> Unit> {
                    add {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_quiet_title),
                            subtitle =
                                if (settings.notificationQuietHoursEnabled) {
                                    "${NotificationPolicy.formatHour(
                                        settings.quietHoursStartHour,
                                    )} – ${NotificationPolicy.formatHour(settings.quietHoursEndHour)}"
                                } else {
                                    stringResource(R.string.settings_notifications_quiet_subtitle_off)
                                },
                            icon = Icons.Rounded.Bedtime,
                            checked = settings.notificationQuietHoursEnabled,
                            onCheckedChange = viewModel::setNotificationQuietHoursEnabled,
                            enabled = settings.notificationsEnabled,
                        )
                    }
                    if (settings.notificationQuietHoursEnabled) {
                        add {
                            SectionItem(
                                title = stringResource(R.string.settings_notifications_quiet_start),
                                subtitle = NotificationPolicy.formatHour(settings.quietHoursStartHour),
                                icon = Icons.Rounded.Schedule,
                                enabled = settings.notificationsEnabled,
                                onClick = { pickingQuietStart = true },
                            )
                        }
                        add {
                            SectionItem(
                                title = stringResource(R.string.settings_notifications_quiet_end),
                                subtitle = NotificationPolicy.formatHour(settings.quietHoursEndHour),
                                icon = Icons.Rounded.Schedule,
                                enabled = settings.notificationsEnabled,
                                onClick = { pickingQuietEnd = true },
                            )
                        }
                    }
                    add {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_digest_title),
                            subtitle =
                                if (settings.notificationDigestEnabled) {
                                    stringResource(R.string.settings_notifications_digest_subtitle_on, formattedDigestTime)
                                } else {
                                    stringResource(R.string.settings_notifications_digest_subtitle_off)
                                },
                            icon = Icons.Rounded.Schedule,
                            checked = settings.notificationDigestEnabled,
                            onCheckedChange = viewModel::setNotificationDigestEnabled,
                            enabled = settings.notificationsEnabled,
                        )
                    }
                    if (settings.notificationDigestEnabled) {
                        add {
                            SectionItem(
                                title = stringResource(R.string.settings_notifications_digest_time_title),
                                subtitle = formattedDigestTime,
                                icon = Icons.Rounded.Schedule,
                                enabled = settings.notificationsEnabled,
                                onClick = { pickingDigestTime = true },
                            )
                        }
                    }
                    add {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_burst_window_title),
                            subtitle =
                                pluralStringResource(
                                    R.plurals.settings_notifications_burst_window_minutes,
                                    settings.notificationBurstWindowMinutes,
                                    settings.notificationBurstWindowMinutes,
                                ),
                            icon = Icons.Rounded.Tune,
                            enabled = settings.notificationsEnabled,
                            onClick = { pickingBurstWindow = true },
                        )
                    }
                }
            SectionCard(
                itemCount = scheduleItems.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                scheduleItems[index]()
            }

            // Section 4: Alerts & rules
            val liveUpdatesSupported = isPromotedNotificationsSupported()
            val canPromoteLiveUpdates by rememberOnResumeState(context, settings.liveUpdatesEnabled) {
                canPostPromotedNotifications(context)
            }
            val showTriageAction = settings.notificationShowQuickActions
            val alertsItems =
                buildList<@Composable () -> Unit> {
                    add {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_hide_content_title),
                            subtitle = stringResource(R.string.settings_notifications_hide_content_subtitle),
                            icon = Icons.Rounded.Lock,
                            checked = settings.notificationPrivacyHideContent,
                            onCheckedChange = viewModel::setNotificationPrivacyHideContent,
                            enabled = settings.notificationsEnabled,
                        )
                    }
                    add {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_group_title),
                            subtitle = stringResource(R.string.settings_notifications_group_subtitle),
                            icon = Icons.Rounded.Forum,
                            checked = settings.notificationGroupByAccount,
                            onCheckedChange = viewModel::setNotificationGroupByAccount,
                            enabled = settings.notificationsEnabled,
                        )
                    }
                    add {
                        val quickActionsSubtitle =
                            when (settings.notificationPrimaryAction) {
                                NotificationTriageAction.DELETE -> {
                                    stringResource(R.string.settings_notifications_quick_actions_subtitle_delete)
                                }

                                NotificationTriageAction.ARCHIVE -> {
                                    stringResource(R.string.settings_notifications_quick_actions_subtitle)
                                }
                            }
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_quick_actions_title),
                            subtitle = quickActionsSubtitle,
                            icon = Icons.Rounded.Quickreply,
                            checked = settings.notificationShowQuickActions,
                            onCheckedChange = viewModel::setNotificationShowQuickActions,
                            enabled = settings.notificationsEnabled,
                        )
                    }
                    if (showTriageAction) {
                        add {
                            SectionItem(
                                title = stringResource(R.string.settings_notifications_triage_action_title),
                                subtitle = settings.notificationPrimaryAction.displayLabel(),
                                icon =
                                    when (settings.notificationPrimaryAction) {
                                        NotificationTriageAction.DELETE -> Icons.Rounded.DeleteOutline
                                        NotificationTriageAction.ARCHIVE -> Icons.Outlined.Archive
                                    },
                                enabled = settings.notificationsEnabled,
                                onClick = { pickingTriageAction = true },
                            )
                        }
                    }
                    if (liveUpdatesSupported) {
                        add {
                            SectionSwitchItem(
                                title = stringResource(R.string.settings_notifications_live_updates_title),
                                subtitle =
                                    when {
                                        settings.appLockEnabled -> {
                                            stringResource(R.string.settings_notifications_live_updates_subtitle_app_lock)
                                        }

                                        settings.notificationPrivacyHideContent -> {
                                            stringResource(R.string.settings_notifications_live_updates_subtitle_privacy)
                                        }

                                        settings.liveUpdatesEnabled && !canPromoteLiveUpdates -> {
                                            stringResource(R.string.settings_notifications_live_updates_subtitle_permission)
                                        }

                                        else -> {
                                            stringResource(R.string.settings_notifications_live_updates_subtitle)
                                        }
                                    },
                                icon = Icons.Rounded.NotificationsActive,
                                checked = settings.liveUpdatesEnabled,
                                onCheckedChange = { checked ->
                                    viewModel.setLiveUpdatesEnabled(checked)
                                    if (checked && !canPromoteLiveUpdates) {
                                        openAppNotificationPromotionSettings(context)
                                    }
                                },
                                enabled = settings.notificationsEnabled,
                            )
                        }
                    }
                }
            SectionHeader(stringResource(R.string.settings_notifications_section_alerts_rules))
            SectionCard(
                itemCount = alertsItems.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                alertsItems[index]()
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
            val cadenceRules = remember(state.streamRules) { state.streamRules.filter { it.deliveryMode != DeliveryMode.BLOCK } }
            if (cadenceRules.isEmpty()) {
                SectionCard(
                    itemCount = 1,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    SectionItem(
                        title = stringResource(R.string.settings_notifications_cadence_empty_title),
                        subtitle = stringResource(R.string.settings_notifications_cadence_empty_subtitle),
                        icon = Icons.Rounded.Tune,
                    )
                }
            } else {
                val accountsById = remember(state.accounts) { state.accounts.associateBy { it.id } }
                SectionCard(
                    itemCount = cadenceRules.size,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val rule = cadenceRules[index]
                    val accountLabel =
                        rule.accountId?.let { id ->
                            accountsById[id]?.let { it.displayName.ifBlank { it.email } }
                        } ?: stringResource(R.string.settings_notifications_cadence_all_accounts)
                    val scopeLabel = rule.scopeKind.displayLabel()
                    val formattedScopeValue = formatStreamScopeValue(rule.scopeKind, rule.scopeValue)
                    val modeLabel = rule.deliveryMode.displayLabel()
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { editingStreamRule = rule }
                                .padding(
                                    start = OpenMailboxSpacing.lg,
                                    end = OpenMailboxSpacing.sm,
                                    top = OpenMailboxSpacing.md,
                                    bottom = OpenMailboxSpacing.md,
                                ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "$scopeLabel · $formattedScopeValue",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$modeLabel · $accountLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { pendingDeleteStreamRule = rule }) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = stringResource(R.string.settings_notifications_cadence_reset),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@Composable
private fun MailDeliveryModeSelector(
    selectedMode: MailDeliveryMode,
    enabled: Boolean,
    relayActive: Boolean,
    relayUrl: String,
    batteryIgnored: Boolean,
    intervalMinutes: Int,
    onSelectMode: (MailDeliveryMode) -> Unit,
    onOpenPushRelay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeMode = if (relayActive) MailDeliveryMode.INSTANT else selectedMode
    val pillEnabled = enabled && !relayActive
    val intervalLabel = syncIntervalDisplayLabel(intervalMinutes)
    val caption =
        when (activeMode) {
            MailDeliveryMode.INSTANT -> {
                if (!batteryIgnored && enabled && !relayActive) {
                    stringResource(R.string.settings_notifications_delivery_caption_instant_battery)
                } else {
                    stringResource(R.string.settings_notifications_delivery_caption_instant)
                }
            }

            MailDeliveryMode.PERIODIC -> {
                if (!batteryIgnored && enabled) {
                    stringResource(R.string.settings_notifications_delivery_caption_periodic_battery, intervalLabel)
                } else {
                    stringResource(R.string.settings_notifications_delivery_caption_periodic, intervalLabel)
                }
            }

            MailDeliveryMode.MANUAL -> {
                stringResource(R.string.settings_notifications_delivery_caption_manual)
            }
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.settings_notifications_mail_delivery_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color =
                if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(4.dp)
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MailDeliveryMode.entries.forEach { mode ->
                    val isSelected = mode == activeMode
                    val label =
                        when (mode) {
                            MailDeliveryMode.INSTANT -> stringResource(R.string.settings_notifications_delivery_mode_instant)
                            MailDeliveryMode.PERIODIC -> stringResource(R.string.settings_notifications_delivery_mode_periodic)
                            MailDeliveryMode.MANUAL -> stringResource(R.string.settings_notifications_delivery_mode_manual)
                        }
                    val containerColor =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            Color.Transparent
                        }
                    val contentColor =
                        when {
                            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 40.dp)
                                .clip(CircleShape)
                                .background(containerColor)
                                .selectable(
                                    selected = isSelected,
                                    enabled = pillEnabled,
                                    role = Role.RadioButton,
                                    onClick = { onSelectMode(mode) },
                                ).padding(horizontal = OpenMailboxSpacing.sm, vertical = OpenMailboxSpacing.xs),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (relayActive) {
            Surface(
                onClick = onOpenPushRelay,
                shape = StationeryIconBadgeShape,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudSync,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_notifications_delivery_relay_status),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (relayUrl.isNotBlank()) {
                            Text(
                                text = relayUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_notifications_delivery_relay_manage),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun PerAccountNotificationCard(
    account: Account,
    isSilenced: Boolean,
    notificationsEnabled: Boolean,
    onToggleMuted: (enabled: Boolean) -> Unit,
    onOpenAccountChannels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accountTitle = account.displayName.ifBlank { account.email }
    val statusSuffix =
        if (isSilenced) {
            stringResource(R.string.settings_notifications_account_muted)
        } else {
            stringResource(R.string.settings_notifications_account_active)
        }
    val headerSubtitle =
        if (account.email.isNotBlank() && account.email != accountTitle) {
            "${account.email} · $statusSuffix"
        } else {
            statusSuffix
        }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable(enabled = notificationsEnabled, onClick = onOpenAccountChannels)
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    ) {
        Box(
            modifier =
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(accountColorFromArgb(account.color)),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = accountTitle,
                style = MaterialTheme.typography.titleMedium,
                color =
                    if (notificationsEnabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = headerSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onOpenAccountChannels,
            enabled = notificationsEnabled,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = stringResource(R.string.settings_notifications_account_channels_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        val accountToggleDescription =
            stringResource(R.string.settings_notifications_account_toggle_cd, accountTitle)
        Switch(
            checked = !isSilenced,
            onCheckedChange = onToggleMuted,
            enabled = notificationsEnabled,
            modifier = Modifier.semantics { contentDescription = accountToggleDescription },
        )
    }
}

internal sealed interface CategoryChannelTapAction {
    data class OpenAccountChannel(
        val account: Account,
    ) : CategoryChannelTapAction

    data object PickAccount : CategoryChannelTapAction

    data object OpenAppSettings : CategoryChannelTapAction
}

internal fun resolveCategoryChannelTapAction(accounts: List<Account>): CategoryChannelTapAction {
    val connectedAccounts = accounts.filter { it.id.isNotBlank() }
    return when (connectedAccounts.size) {
        0 -> CategoryChannelTapAction.OpenAppSettings
        1 -> CategoryChannelTapAction.OpenAccountChannel(connectedAccounts.single())
        else -> CategoryChannelTapAction.PickAccount
    }
}

@Composable
private fun CategoryChannelAccountPickerDialog(
    category: Category,
    accounts: List<Account>,
    onSelectAccount: (Account) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = stringResource(R.string.settings_notifications_category_pick_account_title),
        subtitle =
            stringResource(
                R.string.settings_notifications_category_pick_account_subtitle,
                category.displayLabel(),
            ),
        options = accounts,
        selected = null,
        optionLabel = { account -> account.displayName.ifBlank { account.email } },
        optionSubtitle = { account ->
            val primaryLabel = account.displayName.ifBlank { account.email }
            account.email.takeIf { it.isNotBlank() && it != primaryLabel }
        },
        onSelect = onSelectAccount,
        onDismiss = onDismiss,
        dismissLabel = stringResource(R.string.settings_cancel),
    )
}

internal fun openAccountNotificationChannel(
    context: Context,
    account: Account,
    category: Category,
) {
    NotificationHelper(context).ensureAccountChannels(account)
    openNotificationChannelSettings(
        context = context,
        channelId = NotificationHelper.channelIdForAccountCategory(account.id, category),
    )
}

@Composable
private fun StreamScopeKind.displayLabel(): String =
    when (this) {
        StreamScopeKind.STREAM -> stringResource(R.string.cadence_scope_stream)
        StreamScopeKind.SENDER -> stringResource(R.string.cadence_scope_sender)
        StreamScopeKind.DOMAIN -> stringResource(R.string.cadence_scope_domain)
        StreamScopeKind.CATEGORY -> stringResource(R.string.cadence_scope_category)
    }

@Composable
private fun DeliveryMode.displayLabel(): String =
    when (this) {
        DeliveryMode.INSTANT -> stringResource(R.string.cadence_mode_instant_title)
        DeliveryMode.BURST_COALESCED -> stringResource(R.string.cadence_mode_burst_title)
        DeliveryMode.SCHEDULED_DIGEST -> stringResource(R.string.cadence_mode_digest_title)
        DeliveryMode.SILENT_IN_INBOX -> stringResource(R.string.cadence_mode_silent_title)
        DeliveryMode.BLOCK -> stringResource(R.string.cadence_mode_block_title)
    }

@Composable
private fun DeliveryModePickerDialog(
    rule: StreamRule,
    onSelectMode: (DeliveryMode) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = stringResource(R.string.settings_notifications_cadence_edit_title),
        subtitle = formatStreamScopeValue(rule.scopeKind, rule.scopeValue),
        options = DeliveryMode.entries.filter { it != DeliveryMode.BLOCK },
        selected = rule.deliveryMode,
        optionLabel = { mode -> mode.displayLabel() },
        onSelect = onSelectMode,
        onDismiss = onDismiss,
    )
}

@Composable
private fun HourPickerDialog(
    title: String,
    selectedHour: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = title,
        options = (0..23).toList(),
        selected = selectedHour,
        optionLabel = { hour -> NotificationPolicy.formatHour(hour) },
        onSelect = onSelect,
        onDismiss = onDismiss,
        optionTextStyle = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
        maxListHeight = 320.dp,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DigestTimePickerDialog(
    initialHour: Int,
    initialMinute: Int,
    is24Hour: Boolean,
    onConfirm: (hour: Int, minute: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val timePickerState =
        rememberTimePickerState(
            initialHour = initialHour.coerceIn(0, 23),
            initialMinute = initialMinute.coerceIn(0, 59),
            is24Hour = is24Hour,
        )
    StationeryDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.settings_notifications_digest_time_dialog),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            TimePicker(state = timePickerState)
        },
        dismissButton = {
            StationeryDialogDismissButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
        confirmButton = {
            StationeryDialogDismissButton(
                onClick = { onConfirm(timePickerState.hour, timePickerState.minute) },
            ) {
                Text(stringResource(R.string.settings_save))
            }
        },
    )
}

private val BURST_WINDOW_MINUTE_OPTIONS = listOf(5, 10, 15, 30, 60, 120)

@Composable
private fun BurstWindowPickerDialog(
    selectedMinutes: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val options =
        remember(selectedMinutes) {
            (BURST_WINDOW_MINUTE_OPTIONS + selectedMinutes.coerceIn(1, 120)).distinct().sorted()
        }
    SingleChoicePickerDialog(
        title = stringResource(R.string.settings_notifications_burst_window_dialog),
        options = options,
        selected = selectedMinutes,
        optionLabel = { minutes ->
            pluralStringResource(
                R.plurals.settings_notifications_burst_window_minutes,
                minutes,
                minutes,
            )
        },
        onSelect = onSelect,
        onDismiss = onDismiss,
        optionTextStyle = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
    )
}

@Composable
private fun NotificationTriageAction.displayLabel(): String =
    when (this) {
        NotificationTriageAction.ARCHIVE -> stringResource(R.string.action_archive)
        NotificationTriageAction.DELETE -> stringResource(R.string.action_delete)
    }

@Composable
private fun NotificationTriageAction.displaySubtitle(): String =
    when (this) {
        NotificationTriageAction.ARCHIVE -> stringResource(R.string.settings_notifications_triage_action_archive_subtitle)
        NotificationTriageAction.DELETE -> stringResource(R.string.settings_notifications_triage_action_delete_subtitle)
    }

@Composable
private fun NotificationTriageActionPickerDialog(
    selectedAction: NotificationTriageAction,
    onSelect: (NotificationTriageAction) -> Unit,
    onDismiss: () -> Unit,
) {
    SingleChoicePickerDialog(
        title = stringResource(R.string.settings_notifications_triage_action_dialog),
        options = NotificationTriageAction.entries,
        selected = selectedAction,
        optionLabel = { action -> action.displayLabel() },
        optionSubtitle = { action -> action.displaySubtitle() },
        onSelect = onSelect,
        onDismiss = onDismiss,
        dismissLabel = stringResource(R.string.settings_cancel),
    )
}
