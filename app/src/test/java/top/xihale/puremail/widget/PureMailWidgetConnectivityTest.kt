package top.xihale.puremail.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PureMailWidgetConnectivityTest {
    @Test
    fun hasValidatedNetworkReturnsFalseWhenNoActiveNetwork() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(cm).setDefaultNetworkActive(false)
        shadowOf(cm).setActiveNetworkInfo(null)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, null)

        assertFalse(RefreshInboxWidgetAction.hasValidatedNetwork(context))
    }

    @Test
    fun hasValidatedNetworkRequiresBothInternetAndValidatedCapabilities() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork
        assertTrue(activeNetwork != null)

        val unvalidatedCaps = ShadowNetworkCapabilities.newInstance()
        shadowOf(unvalidatedCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(activeNetwork, unvalidatedCaps)
        assertFalse(RefreshInboxWidgetAction.hasValidatedNetwork(context))

        val validatedCaps = ShadowNetworkCapabilities.newInstance()
        shadowOf(validatedCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(validatedCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(cm).setNetworkCapabilities(activeNetwork, validatedCaps)
        assertTrue(RefreshInboxWidgetAction.hasValidatedNetwork(context))
    }

    @Test
    fun openAppAndComposeIntentsUseDistinctDataUrisAndCarryScopeExtras() {
        val context = RuntimeEnvironment.getApplication()

        val unifiedIntent =
            PureMailWidgetIntents.openAppIntent(
                context = context,
                appWidgetId = 101,
                scopeType = WidgetScopeType.UNIFIED,
            )
        val workIntent =
            PureMailWidgetIntents.openAppIntent(
                context = context,
                appWidgetId = 102,
                scopeType = WidgetScopeType.MAILBOX,
                accountId = "acc-work",
                mailboxId = "mb-work-inbox",
            )
        val personalIntent =
            PureMailWidgetIntents.openAppIntent(
                context = context,
                appWidgetId = 103,
                scopeType = WidgetScopeType.MAILBOX,
                accountId = "acc-personal",
                mailboxId = "mb-personal-inbox",
            )

        assertEquals(PureMailWidgetIntents.ACTION_OPEN_WIDGET_SCOPE, unifiedIntent.action)
        assertEquals(PureMailWidgetIntents.ACTION_OPEN_WIDGET_SCOPE, workIntent.action)
        assertNotEquals(unifiedIntent.data, workIntent.data)
        assertNotEquals(workIntent.data, personalIntent.data)
        assertNull(unifiedIntent.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_MAILBOX_ID))
        assertEquals("acc-work", workIntent.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_ACCOUNT_ID))
        assertEquals("mb-work-inbox", workIntent.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_MAILBOX_ID))

        val workCompose =
            PureMailWidgetIntents.openComposeIntent(
                context = context,
                appWidgetId = 102,
                accountId = "acc-work",
            )
        val personalCompose =
            PureMailWidgetIntents.openComposeIntent(
                context = context,
                appWidgetId = 103,
                accountId = "acc-personal",
            )

        assertEquals(PureMailWidgetIntents.ACTION_OPEN_WIDGET_COMPOSE, workCompose.action)
        assertNotEquals(workCompose.data, personalCompose.data)
        assertEquals("acc-work", workCompose.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_ACCOUNT_ID))
        assertEquals("acc-personal", personalCompose.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_ACCOUNT_ID))

        val reconfigure102 = PureMailWidgetIntents.reconfigureWidgetIntent(context = context, appWidgetId = 102)
        val reconfigure103 = PureMailWidgetIntents.reconfigureWidgetIntent(context = context, appWidgetId = 103)
        assertEquals(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE, reconfigure102.action)
        assertEquals(PureMailWidgetConfigActivity::class.java.name, reconfigure102.component?.className)
        assertEquals(102, reconfigure102.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))
        assertNotEquals(reconfigure102.data, reconfigure103.data)
    }
}
