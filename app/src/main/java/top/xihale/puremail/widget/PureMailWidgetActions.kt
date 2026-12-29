package top.xihale.puremail.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.net.toUri
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionStartActivity
import top.xihale.puremail.MainActivity
import top.xihale.puremail.push.NotificationHelper
import top.xihale.puremail.push.SyncWorker
import top.xihale.puremail.util.runSuspendCatching

/**
 * Triggers an immediate background sync via [SyncWorker] and marks the widget as syncing
 * until [SyncWorker] finishes and pushes a fresh snapshot. When offline, skips enqueueing a
 * deferred connected-only worker and refreshes the widget from local cache instead.
 * Must keep a public zero-argument constructor for Glance reflection instantiation.
 */
class RefreshInboxWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        executeRefreshAction(context = context)
    }

    companion object {
        internal fun hasValidatedNetwork(context: Context): Boolean {
            val connectivityManager =
                context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return false
            val activeNetwork = connectivityManager.activeNetwork ?: return false
            val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
            return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        internal suspend fun executeRefreshAction(
            context: Context,
            isOnline: (Context) -> Boolean = ::hasValidatedNetwork,
            setSyncingState: suspend (Context, Boolean) -> Unit = { ctx, syncing ->
                PureMailWidgetUpdater.setSyncingState(ctx, isSyncing = syncing)
            },
            enqueueImmediateSync: (Context) -> Unit = { ctx ->
                SyncWorker.enqueueImmediate(ctx)
            },
            setOfflineNoticeState: suspend (Context) -> Unit = { ctx ->
                PureMailWidgetUpdater.setOfflineNoticeState(ctx)
            },
        ) {
            if (!isOnline(context)) {
                setOfflineNoticeState(context)
                return
            }
            setSyncingState(context, true)
            runSuspendCatching {
                enqueueImmediateSync(context)
            }.onFailure {
                setSyncingState(context, false)
            }
        }
    }
}

object PureMailWidgetIntents {
    const val ACTION_OPEN_WIDGET_SCOPE = "top.xihale.puremail.action.OPEN_WIDGET_SCOPE"
    const val ACTION_OPEN_WIDGET_COMPOSE = "top.xihale.puremail.action.OPEN_WIDGET_COMPOSE"
    const val EXTRA_WIDGET_SCOPE_TYPE = "top.xihale.puremail.extra.WIDGET_SCOPE_TYPE"
    const val EXTRA_WIDGET_ACCOUNT_ID = "top.xihale.puremail.extra.WIDGET_ACCOUNT_ID"
    const val EXTRA_WIDGET_MAILBOX_ID = "top.xihale.puremail.extra.WIDGET_MAILBOX_ID"

    fun openAppIntent(
        context: Context,
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        scopeType: WidgetScopeType = WidgetScopeType.UNIFIED,
        accountId: String? = null,
        mailboxId: String? = null,
    ): Intent =
        Intent(ACTION_OPEN_WIDGET_SCOPE, null, context, MainActivity::class.java).apply {
            val scopeSegment = scopeType.name.lowercase()
            val mailboxSegment = Uri.encode(mailboxId.orEmpty())
            // Distinct data URI per widget instance and scope prevents PendingIntent collapse.
            data = "puremail-widget://open/$appWidgetId/$scopeSegment/$mailboxSegment".toUri()
            putExtra(EXTRA_WIDGET_SCOPE_TYPE, scopeType.name)
            accountId?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_WIDGET_ACCOUNT_ID, it) }
            mailboxId?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_WIDGET_MAILBOX_ID, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    fun openComposeIntent(
        context: Context,
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        accountId: String? = null,
    ): Intent =
        Intent(ACTION_OPEN_WIDGET_COMPOSE, null, context, MainActivity::class.java).apply {
            val accountSegment = Uri.encode(accountId.orEmpty())
            // Distinct data URI per widget instance and account prevents PendingIntent collapse.
            data = "puremail-widget://compose/$appWidgetId/$accountSegment".toUri()
            accountId?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_WIDGET_ACCOUNT_ID, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    fun reconfigureWidgetIntent(
        context: Context,
        appWidgetId: Int,
    ): Intent =
        Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE, null, context, PureMailWidgetConfigActivity::class.java).apply {
            data = "puremail-widget://configure/$appWidgetId".toUri()
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    internal fun buildOpenThreadUriString(
        mailboxId: String,
        threadId: String,
        focusedEmailId: String? = null,
        encode: (String) -> String = Uri::encode,
    ): String {
        val normalizedEmailId = focusedEmailId?.takeIf { it.isNotBlank() }
        return if (normalizedEmailId != null) {
            "puremail-widget://thread/${encode(mailboxId)}/${encode(threadId)}/${encode(normalizedEmailId)}"
        } else {
            "puremail-widget://thread/${encode(mailboxId)}/${encode(threadId)}"
        }
    }

    fun openThreadIntent(
        context: Context,
        threadId: String,
        mailboxId: String,
        focusedEmailId: String? = null,
    ): Intent =
        Intent(NotificationHelper.ACTION_OPEN_THREAD, null, context, MainActivity::class.java).apply {
            val normalizedEmailId = focusedEmailId?.takeIf { it.isNotBlank() }
            // Distinct data URI prevents PendingIntent collapse across rows in the same widget.
            data =
                buildOpenThreadUriString(
                    mailboxId = mailboxId,
                    threadId = threadId,
                    focusedEmailId = normalizedEmailId,
                ).toUri()
            putExtra(NotificationHelper.EXTRA_THREAD_ID, threadId)
            putExtra(NotificationHelper.EXTRA_MAILBOX_ID, mailboxId)
            if (normalizedEmailId != null) {
                putExtra(NotificationHelper.EXTRA_EMAIL_ID, normalizedEmailId)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    fun openAppAction(
        context: Context,
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        scopeType: WidgetScopeType = WidgetScopeType.UNIFIED,
        accountId: String? = null,
        mailboxId: String? = null,
    ): Action =
        actionStartActivity(
            openAppIntent(
                context = context,
                appWidgetId = appWidgetId,
                scopeType = scopeType,
                accountId = accountId,
                mailboxId = mailboxId,
            ),
        )

    fun openComposeAction(
        context: Context,
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        accountId: String? = null,
    ): Action =
        actionStartActivity(
            openComposeIntent(
                context = context,
                appWidgetId = appWidgetId,
                accountId = accountId,
            ),
        )

    fun reconfigureWidgetAction(
        context: Context,
        appWidgetId: Int,
    ): Action = actionStartActivity(reconfigureWidgetIntent(context = context, appWidgetId = appWidgetId))

    fun openThreadAction(
        context: Context,
        threadId: String,
        mailboxId: String,
        focusedEmailId: String? = null,
    ): Action = actionStartActivity(openThreadIntent(context, threadId, mailboxId, focusedEmailId))
}
