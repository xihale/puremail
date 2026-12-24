package top.xihale.puremail.widget

import android.content.Context
import android.content.Intent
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
 * until [SyncWorker] finishes and pushes a fresh snapshot.
 * Must keep a public zero-argument constructor for Glance reflection instantiation.
 */
class RefreshInboxWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        PureMailWidgetUpdater.setSyncingState(context, isSyncing = true)
        runSuspendCatching {
            SyncWorker.enqueueImmediate(context)
        }.onFailure {
            PureMailWidgetUpdater.setSyncingState(context, isSyncing = false)
        }
    }
}

object PureMailWidgetIntents {
    fun openAppIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    fun openComposeIntent(context: Context): Intent =
        Intent(Intent.ACTION_SENDTO, "mailto:".toUri(), context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    fun openThreadIntent(
        context: Context,
        threadId: String,
        mailboxId: String,
    ): Intent =
        Intent(NotificationHelper.ACTION_OPEN_THREAD, null, context, MainActivity::class.java).apply {
            // Distinct data URI prevents PendingIntent collapse across rows in the same widget.
            data = "puremail-widget://thread/${Uri.encode(mailboxId)}/${Uri.encode(threadId)}".toUri()
            putExtra(NotificationHelper.EXTRA_THREAD_ID, threadId)
            putExtra(NotificationHelper.EXTRA_MAILBOX_ID, mailboxId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    fun openAppAction(context: Context): Action = actionStartActivity(openAppIntent(context))

    fun openComposeAction(context: Context): Action = actionStartActivity(openComposeIntent(context))

    fun openThreadAction(
        context: Context,
        threadId: String,
        mailboxId: String,
    ): Action = actionStartActivity(openThreadIntent(context, threadId, mailboxId))
}
