package top.xihale.puremail.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Build
import android.widget.RemoteViews
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import top.xihale.puremail.R
import top.xihale.puremail.theme.OpenMailboxDarkColorScheme
import top.xihale.puremail.theme.OpenMailboxLightColorScheme
import top.xihale.puremail.theme.OpenMailboxPureDarkColorScheme
import top.xihale.puremail.util.runSuspendCatching

/**
 * PureMail Home Screen Inbox Widget built with Jetpack Glance (`SizeMode.Exact`).
 *
 * Follows the Things 3 × Material You tactile paper-on-tray aesthetic:
 * - Elevated paper surface, crisp typography, Inbox Blue unread indicator dot, zero row dividers.
 * - Compact (~2×2): PureMail header, unread count badge, quick Compose (`+`) & Refresh buttons.
 * - Medium / Large (4×2+): Header + unread count + Compose & Refresh + up to 5 recent threads.
 * - Privacy-aware: when `appLockEnabled` is true, renders a calm locked card with zero subjects.
 */
class PureMailInboxWidget : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val activeLocaleTag = PureMailWidgetUpdater.resolveActiveLocale(context).toLanguageTag()
        val appWidgetId =
            runCatching { GlanceAppWidgetManager(context).getAppWidgetId(id) }
                .getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
        val initialPrefs =
            runSuspendCatching {
                getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
            }.getOrNull()
        val initialScopeConfig = initialPrefs?.let(PureMailWidgetUpdater::readScopeConfig) ?: WidgetScopeConfig.Unified
        val initialSnapshot =
            resolveInitialSnapshot(
                readCachedJson = { initialPrefs?.get(PureMailWidgetUpdater.KEY_SNAPSHOT_JSON) },
                loadFreshSnapshot = {
                    PureMailWidgetUpdater.loadWidgetSnapshot(
                        context = context,
                        scopeConfig = initialScopeConfig,
                        appWidgetId = appWidgetId,
                    )
                },
                currentLocaleTag = activeLocaleTag,
                scopeConfig = initialScopeConfig,
                appWidgetId = appWidgetId,
            )

        provideContent {
            val prefs = currentState<Preferences>()
            val rawSnapshot = prefs[PureMailWidgetUpdater.KEY_SNAPSHOT_JSON]
            val snapshot =
                remember(rawSnapshot) {
                    PureMailWidgetUpdater.decodeSnapshot(rawSnapshot)
                } ?: initialSnapshot

            PureMailWidgetTheme(snapshot = snapshot) {
                PureMailInboxWidgetContent(snapshot = snapshot)
            }
        }
    }

    override fun onCompositionError(
        context: Context,
        glanceId: GlanceId,
        appWidgetId: Int,
        throwable: Throwable,
    ) {
        val fallback =
            RemoteViews(context.packageName, android.R.layout.simple_list_item_1).apply {
                setTextViewText(android.R.id.text1, context.getString(R.string.widget_error_fallback))
            }
        AppWidgetManager.getInstance(context).updateAppWidget(appWidgetId, fallback)
    }

    companion object {
        private val Things3WidgetColors =
            ColorProviders(
                light =
                    OpenMailboxLightColorScheme.copy(
                        surface = OpenMailboxLightColorScheme.surfaceContainerLow,
                    ),
                dark =
                    OpenMailboxDarkColorScheme.copy(
                        surface = OpenMailboxDarkColorScheme.surfaceContainerLow,
                    ),
            )

        private val Things3PureDarkWidgetColors =
            ColorProviders(
                light =
                    OpenMailboxLightColorScheme.copy(
                        surface = OpenMailboxLightColorScheme.surfaceContainerLow,
                    ),
                dark =
                    OpenMailboxPureDarkColorScheme.copy(
                        surface = OpenMailboxPureDarkColorScheme.surfaceContainerLow,
                    ),
            )

        internal suspend fun resolveInitialSnapshot(
            readCachedJson: suspend () -> String?,
            loadFreshSnapshot: suspend () -> PureMailWidgetSnapshot,
            currentLocaleTag: String? = null,
            scopeConfig: WidgetScopeConfig? = null,
            appWidgetId: Int? = null,
        ): PureMailWidgetSnapshot {
            val cachedJson = runSuspendCatching { readCachedJson() }.getOrNull()
            val cached = PureMailWidgetUpdater.decodeSnapshot(cachedJson)
            val localeMatches = currentLocaleTag.isNullOrBlank() || cached?.localeTag == currentLocaleTag
            val scopeMatches =
                scopeConfig == null ||
                    appWidgetId == null ||
                    cached?.matchesScopeConfig(scopeConfig, appWidgetId) == true
            if (cached != null && localeMatches && scopeMatches) {
                return cached
            }
            return loadFreshSnapshot()
        }

        internal fun isCompactSize(size: DpSize): Boolean = size.width < 220.dp || size.height < 140.dp

        @StringRes
        internal fun emptyTitleResForScope(isInboxScope: Boolean): Int =
            if (isInboxScope) {
                R.string.widget_empty_title
            } else {
                R.string.widget_empty_folder_title
            }

        @StringRes
        internal fun loadErrorTitleResForScope(isInboxScope: Boolean): Int =
            if (isInboxScope) {
                R.string.widget_load_error_title
            } else {
                R.string.widget_load_error_folder_title
            }

        internal fun maxVisibleThreadsForSize(size: DpSize): Int =
            when {
                isCompactSize(size) -> 0
                size.height < 195.dp -> 2
                size.height < 250.dp -> 3
                size.height < 310.dp -> 4
                else -> PureMailWidgetUpdater.MAX_WIDGET_THREADS
            }

        @Composable
        private fun PureMailWidgetTheme(
            snapshot: PureMailWidgetSnapshot,
            content: @Composable () -> Unit,
        ) {
            val useSystemDynamic = snapshot.useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            if (useSystemDynamic) {
                GlanceTheme(content = content)
            } else {
                val colors = if (snapshot.pureDark) Things3PureDarkWidgetColors else Things3WidgetColors
                GlanceTheme(colors = colors, content = content)
            }
        }
    }
}

@Composable
private fun PureMailInboxWidgetContent(snapshot: PureMailWidgetSnapshot) {
    val context = LocalContext.current
    val localizedContext =
        remember(context, snapshot.localeTag) {
            PureMailWidgetUpdater.localizedContextForTag(context, snapshot.localeTag)
        }
    val size = LocalSize.current

    val rootModifier =
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(24.dp)
            .background(GlanceTheme.colors.surface)

    when {
        snapshot.isLocked -> {
            LockedWidgetCard(
                context = localizedContext,
                actionContext = context,
                modifier = rootModifier,
            )
        }

        PureMailInboxWidget.isCompactSize(size) -> {
            CompactInboxWidget(
                context = localizedContext,
                actionContext = context,
                snapshot = snapshot,
                modifier = rootModifier,
            )
        }

        else -> {
            ExpandedInboxWidget(
                context = localizedContext,
                actionContext = context,
                snapshot = snapshot,
                maxRows = PureMailInboxWidget.maxVisibleThreadsForSize(size),
                modifier = rootModifier,
            )
        }
    }
}

@Composable
private fun LockedWidgetCard(
    context: Context,
    actionContext: Context,
    modifier: GlanceModifier,
) {
    Column(
        modifier =
            modifier
                .clickable(PureMailWidgetIntents.openAppAction(actionContext))
                .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier =
                GlanceModifier
                    .size(40.dp)
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_lock),
                contentDescription = context.getString(R.string.widget_locked_title),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                modifier = GlanceModifier.size(20.dp),
            )
        }
        Spacer(modifier = GlanceModifier.height(10.dp))
        Text(
            text = context.getString(R.string.widget_locked_title),
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
        )
        Spacer(modifier = GlanceModifier.height(2.dp))
        Text(
            text = context.getString(R.string.widget_locked_subtitle),
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
        )
    }
}

@Composable
private fun CompactInboxWidget(
    context: Context,
    actionContext: Context,
    snapshot: PureMailWidgetSnapshot,
    modifier: GlanceModifier,
) {
    val isLoadError = snapshot.loadStatus == WidgetLoadStatus.LOAD_ERROR
    val isScopeUnavailable = snapshot.loadStatus == WidgetLoadStatus.SCOPE_UNAVAILABLE
    val isSyncing = snapshot.isEffectivelySyncing()
    val showOfflineNotice = snapshot.hasActiveOfflineNotice()
    val headerTitle =
        snapshot.displayTitle
            .trim()
            .ifEmpty { context.getString(R.string.app_name) }
    val primaryTapAction =
        if (isScopeUnavailable && snapshot.appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            PureMailWidgetIntents.reconfigureWidgetAction(actionContext, snapshot.appWidgetId)
        } else {
            PureMailWidgetIntents.openAppAction(
                context = actionContext,
                appWidgetId = snapshot.appWidgetId,
                scopeType = snapshot.scopeType,
                accountId = snapshot.accountId,
                mailboxId = snapshot.mailboxId,
            )
        }
    val composeAction =
        PureMailWidgetIntents.openComposeAction(
            context = actionContext,
            appWidgetId = snapshot.appWidgetId,
            accountId = snapshot.accountId,
        )

    Column(
        modifier =
            modifier
                .clickable(primaryTapAction)
                .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            modifier =
                GlanceModifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_stat_puremail),
                contentDescription = null,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                modifier = GlanceModifier.size(16.dp),
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            Text(
                text = headerTitle,
                style =
                    TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                maxLines = 1,
            )
        }

        Spacer(modifier = GlanceModifier.defaultWeight())

        Column(
            modifier = GlanceModifier.padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            when {
                isScopeUnavailable -> {
                    Text(
                        text = context.getString(R.string.widget_scope_unavailable_title),
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        maxLines = 2,
                    )
                    Spacer(modifier = GlanceModifier.height(2.dp))
                    Text(
                        text = context.getString(R.string.widget_scope_unavailable_subtitle),
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Normal,
                            ),
                        maxLines = 2,
                    )
                }

                isLoadError -> {
                    val loadErrorTitle = context.getString(PureMailInboxWidget.loadErrorTitleResForScope(snapshot.isInboxScope))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                GlanceModifier
                                    .size(26.dp)
                                    .cornerRadius(8.dp)
                                    .background(GlanceTheme.colors.errorContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                provider = ImageProvider(R.drawable.ic_widget_error),
                                contentDescription = loadErrorTitle,
                                colorFilter = ColorFilter.tint(GlanceTheme.colors.error),
                                modifier = GlanceModifier.size(15.dp),
                            )
                        }
                        Spacer(modifier = GlanceModifier.width(8.dp))
                        Text(
                            text = loadErrorTitle,
                            style =
                                TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            maxLines = 2,
                        )
                    }
                }

                !snapshot.hasAccounts -> {
                    Text(
                        text = context.getString(R.string.widget_no_accounts_title),
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        maxLines = 2,
                    )
                }

                else -> {
                    Text(
                        text = snapshot.unreadCount.toString(),
                        style =
                            TextStyle(
                                color =
                                    if (snapshot.unreadCount > 0) {
                                        GlanceTheme.colors.primary
                                    } else {
                                        GlanceTheme.colors.onSurfaceVariant
                                    },
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        maxLines = 1,
                    )
                    Text(
                        text =
                            if (showOfflineNotice) {
                                context.getString(R.string.widget_status_offline_compact)
                            } else if (snapshot.unreadCount > 0) {
                                context.resources.getQuantityString(
                                    R.plurals.widget_unread_count_badge,
                                    snapshot.unreadCount,
                                    snapshot.unreadCount,
                                )
                            } else {
                                context.getString(R.string.widget_unread_zero)
                            },
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(modifier = GlanceModifier.defaultWeight())

        if (!isScopeUnavailable) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.End,
            ) {
                if (isLoadError) {
                    WidgetRetryPillButton(
                        label = context.getString(R.string.widget_action_retry),
                        isLoading = isSyncing,
                        onClick = if (isSyncing) null else actionRunCallback<RefreshInboxWidgetAction>(),
                    )
                    Spacer(modifier = GlanceModifier.width(4.dp))
                } else {
                    WidgetIconActionButton(
                        iconRes = R.drawable.ic_widget_refresh,
                        contentDescription = context.getString(R.string.widget_action_refresh),
                        backgroundColor = GlanceTheme.colors.secondaryContainer,
                        iconTint = GlanceTheme.colors.onSecondaryContainer,
                        onClick = if (isSyncing) null else actionRunCallback<RefreshInboxWidgetAction>(),
                        isLoading = isSyncing,
                    )
                }
                WidgetIconActionButton(
                    iconRes = R.drawable.ic_widget_compose,
                    contentDescription = context.getString(R.string.widget_action_compose),
                    backgroundColor = GlanceTheme.colors.primary,
                    iconTint = GlanceTheme.colors.onPrimary,
                    onClick = composeAction,
                )
            }
        }
    }
}

@Composable
private fun ExpandedInboxWidget(
    context: Context,
    actionContext: Context,
    snapshot: PureMailWidgetSnapshot,
    maxRows: Int,
    modifier: GlanceModifier,
) {
    val isLoadError = snapshot.loadStatus == WidgetLoadStatus.LOAD_ERROR
    val isScopeUnavailable = snapshot.loadStatus == WidgetLoadStatus.SCOPE_UNAVAILABLE
    val isSyncing = snapshot.isEffectivelySyncing()
    val showOfflineNotice = snapshot.hasActiveOfflineNotice()
    val headerTitle =
        snapshot.displayTitle
            .trim()
            .ifEmpty { context.getString(R.string.widget_config_all_inboxes_title) }
    val showAccountSubtitle =
        !isScopeUnavailable &&
            snapshot.accountSubtitle.isNotBlank() &&
            !headerTitle.equals(snapshot.accountSubtitle, ignoreCase = true)
    val openScopeAction =
        if (isScopeUnavailable && snapshot.appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            PureMailWidgetIntents.reconfigureWidgetAction(actionContext, snapshot.appWidgetId)
        } else {
            PureMailWidgetIntents.openAppAction(
                context = actionContext,
                appWidgetId = snapshot.appWidgetId,
                scopeType = snapshot.scopeType,
                accountId = snapshot.accountId,
                mailboxId = snapshot.mailboxId,
            )
        }
    val composeAction =
        PureMailWidgetIntents.openComposeAction(
            context = actionContext,
            appWidgetId = snapshot.appWidgetId,
            accountId = snapshot.accountId,
        )

    Column(
        modifier = modifier.padding(start = 14.dp, end = 7.dp, top = 6.dp, bottom = 12.dp),
    ) {
        // Header row: PureMail mark + Scoped title + optional account subtitle + unread pill + Refresh + Compose (+)
        Row(
            modifier =
                GlanceModifier
                    .fillMaxWidth()
                    .clickable(openScopeAction),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_stat_puremail),
                contentDescription = null,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                modifier = GlanceModifier.size(18.dp),
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            Column(modifier = GlanceModifier.defaultWeight()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = headerTitle,
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurface,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        maxLines = 1,
                    )
                    if (!isLoadError && !isScopeUnavailable && snapshot.hasAccounts && snapshot.unreadCount > 0) {
                        Spacer(modifier = GlanceModifier.width(6.dp))
                        Box(
                            modifier =
                                GlanceModifier
                                    .cornerRadius(10.dp)
                                    .background(GlanceTheme.colors.primaryContainer)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = snapshot.unreadCount.toString(),
                                style =
                                    TextStyle(
                                        color = GlanceTheme.colors.onPrimaryContainer,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (showAccountSubtitle) {
                    Text(
                        text = snapshot.accountSubtitle,
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Normal,
                            ),
                        maxLines = 1,
                    )
                }
            }
            if (!isScopeUnavailable) {
                WidgetIconActionButton(
                    iconRes = R.drawable.ic_widget_refresh,
                    contentDescription = context.getString(R.string.widget_action_refresh),
                    backgroundColor = GlanceTheme.colors.secondaryContainer,
                    iconTint = GlanceTheme.colors.onSecondaryContainer,
                    onClick = if (isSyncing) null else actionRunCallback<RefreshInboxWidgetAction>(),
                    isLoading = isSyncing,
                )
                WidgetIconActionButton(
                    iconRes = R.drawable.ic_widget_compose,
                    contentDescription = context.getString(R.string.widget_action_compose),
                    backgroundColor = GlanceTheme.colors.primary,
                    iconTint = GlanceTheme.colors.onPrimary,
                    onClick = composeAction,
                )
            }
        }

        if (showOfflineNotice) {
            Spacer(modifier = GlanceModifier.height(4.dp))
            OfflineStatusStrip(
                label = context.getString(R.string.widget_status_offline),
                modifier =
                    GlanceModifier
                        .fillMaxWidth()
                        .padding(end = 7.dp),
            )
        }

        Spacer(modifier = GlanceModifier.height(4.dp))

        when {
            isScopeUnavailable -> {
                EmptyStateBlock(
                    title = context.getString(R.string.widget_scope_unavailable_title),
                    subtitle = context.getString(R.string.widget_scope_unavailable_subtitle),
                    modifier =
                        GlanceModifier
                            .fillMaxWidth()
                            .defaultWeight()
                            .padding(end = 7.dp)
                            .clickable(openScopeAction),
                )
            }

            isLoadError -> {
                ErrorStateBlock(
                    title = context.getString(PureMailInboxWidget.loadErrorTitleResForScope(snapshot.isInboxScope)),
                    subtitle = context.getString(R.string.widget_load_error_subtitle),
                    retryLabel = context.getString(R.string.widget_action_retry),
                    isLoading = isSyncing,
                    onRetry = if (isSyncing) null else actionRunCallback<RefreshInboxWidgetAction>(),
                    modifier =
                        GlanceModifier
                            .fillMaxWidth()
                            .defaultWeight()
                            .padding(end = 7.dp)
                            .clickable(openScopeAction),
                )
            }

            !snapshot.hasAccounts -> {
                EmptyStateBlock(
                    title = context.getString(R.string.widget_no_accounts_title),
                    subtitle = context.getString(R.string.widget_no_accounts_subtitle),
                    modifier =
                        GlanceModifier
                            .fillMaxWidth()
                            .defaultWeight()
                            .padding(end = 7.dp)
                            .clickable(openScopeAction),
                )
            }

            snapshot.threads.isEmpty() -> {
                EmptyStateBlock(
                    title = context.getString(PureMailInboxWidget.emptyTitleResForScope(snapshot.isInboxScope)),
                    subtitle = context.getString(R.string.widget_empty_subtitle),
                    modifier =
                        GlanceModifier
                            .fillMaxWidth()
                            .defaultWeight()
                            .padding(end = 7.dp)
                            .clickable(openScopeAction),
                )
            }

            else -> {
                val visibleThreads = snapshot.threads.take(maxRows)
                Column(
                    modifier =
                        GlanceModifier
                            .fillMaxWidth()
                            .defaultWeight()
                            .padding(end = 7.dp),
                ) {
                    visibleThreads.forEachIndexed { index, thread ->
                        WidgetThreadRow(
                            context = actionContext,
                            item = thread,
                        )
                        if (index < visibleThreads.lastIndex) {
                            Spacer(modifier = GlanceModifier.height(4.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetThreadRow(
    context: Context,
    item: WidgetThreadItem,
) {
    Row(
        modifier =
            GlanceModifier
                .fillMaxWidth()
                .cornerRadius(12.dp)
                .clickable(
                    PureMailWidgetIntents.openThreadAction(
                        context = context,
                        threadId = item.threadId,
                        mailboxId = item.mailboxId,
                        focusedEmailId = item.focusedEmailId,
                    ),
                ).padding(horizontal = 4.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item.isUnread) {
            Box(
                modifier =
                    GlanceModifier
                        .size(7.dp)
                        .cornerRadius(4.dp)
                        .background(GlanceTheme.colors.primary),
            ) {}
        } else {
            Spacer(modifier = GlanceModifier.width(7.dp))
        }
        Spacer(modifier = GlanceModifier.width(8.dp))
        Column(modifier = GlanceModifier.defaultWeight()) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.sender,
                    style =
                        TextStyle(
                            color =
                                if (item.isUnread) {
                                    GlanceTheme.colors.onSurface
                                } else {
                                    GlanceTheme.colors.onSurfaceVariant
                                },
                            fontSize = 13.sp,
                            fontWeight = if (item.isUnread) FontWeight.Bold else FontWeight.Medium,
                        ),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight(),
                )
                if (item.timestampLabel.isNotEmpty()) {
                    Spacer(modifier = GlanceModifier.width(8.dp))
                    Text(
                        text = item.timestampLabel,
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Normal,
                            ),
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = item.subject,
                style =
                    TextStyle(
                        color =
                            if (item.isUnread) {
                                GlanceTheme.colors.onSurface
                            } else {
                                GlanceTheme.colors.onSurfaceVariant
                            },
                        fontSize = 12.sp,
                        fontWeight = if (item.isUnread) FontWeight.Medium else FontWeight.Normal,
                    ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun OfflineStatusStrip(
    label: String,
    modifier: GlanceModifier,
) {
    Row(
        modifier =
            modifier
                .cornerRadius(12.dp)
                .background(GlanceTheme.colors.secondaryContainer)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_widget_cloud_off),
            contentDescription = null,
            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
            modifier = GlanceModifier.size(15.dp),
        )
        Spacer(modifier = GlanceModifier.width(6.dp))
        Text(
            text = label,
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
            maxLines = 1,
        )
    }
}

@Composable
private fun ErrorStateBlock(
    title: String,
    subtitle: String,
    retryLabel: String,
    isLoading: Boolean,
    onRetry: androidx.glance.action.Action?,
    modifier: GlanceModifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier =
                GlanceModifier
                    .size(40.dp)
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.errorContainer),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_error),
                contentDescription = title,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.error),
                modifier = GlanceModifier.size(22.dp),
            )
        }
        Spacer(modifier = GlanceModifier.height(8.dp))
        Text(
            text = title,
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
        )
        Spacer(modifier = GlanceModifier.height(2.dp))
        Text(
            text = subtitle,
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 2,
        )
        Spacer(modifier = GlanceModifier.height(6.dp))
        WidgetRetryPillButton(
            label = retryLabel,
            isLoading = isLoading,
            onClick = onRetry,
        )
    }
}

@Composable
private fun WidgetRetryPillButton(
    label: String,
    isLoading: Boolean,
    onClick: androidx.glance.action.Action?,
) {
    val touchTargetModifier =
        if (onClick != null) {
            GlanceModifier.height(48.dp).clickable(onClick)
        } else {
            GlanceModifier.height(48.dp)
        }
    Box(
        modifier = touchTargetModifier,
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                GlanceModifier
                    .height(34.dp)
                    .cornerRadius(17.dp)
                    .background(GlanceTheme.colors.primary)
                    .padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = GlanceModifier.size(16.dp),
                    color = GlanceTheme.colors.onPrimary,
                )
            } else {
                Text(
                    text = label,
                    style =
                        TextStyle(
                            color = GlanceTheme.colors.onPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun EmptyStateBlock(
    title: String,
    subtitle: String,
    modifier: GlanceModifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
        )
        Spacer(modifier = GlanceModifier.height(2.dp))
        Text(
            text = subtitle,
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
        )
    }
}

@Composable
private fun WidgetIconActionButton(
    iconRes: Int,
    contentDescription: String,
    backgroundColor: androidx.glance.unit.ColorProvider,
    iconTint: androidx.glance.unit.ColorProvider,
    onClick: androidx.glance.action.Action?,
    isLoading: Boolean = false,
) {
    val touchTargetModifier =
        if (onClick != null) {
            GlanceModifier.size(48.dp).clickable(onClick)
        } else {
            GlanceModifier.size(48.dp)
        }
    Box(
        modifier = touchTargetModifier,
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                GlanceModifier
                    .size(34.dp)
                    .cornerRadius(17.dp)
                    .background(backgroundColor),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = GlanceModifier.size(18.dp),
                    color = iconTint,
                )
            } else {
                Image(
                    provider = ImageProvider(iconRes),
                    contentDescription = contentDescription,
                    colorFilter = ColorFilter.tint(iconTint),
                    modifier = GlanceModifier.size(18.dp),
                )
            }
        }
    }
}
