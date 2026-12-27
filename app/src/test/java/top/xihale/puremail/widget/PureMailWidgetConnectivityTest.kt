package top.xihale.puremail.widget

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertFalse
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
}
