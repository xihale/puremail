package top.xihale.puremail.feature.accounts

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.ConnectionStageStatus
import top.xihale.puremail.ui.components.DiagnosticStageRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ConnectionDiagnosticsSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(
        resId: Int,
        vararg args: Any,
    ): String = ApplicationProvider.getApplicationContext<Context>().getString(resId, *args)

    @Test
    fun diagnosticStageRow_mergesTitleAndDetail_andExposesPoliteLiveRegion() {
        val verifiedRow =
            DiagnosticStageRowUi(
                status = ConnectionStageStatus.AUTHENTICATED,
                tone = DiagnosticRowTone.VERIFIED,
                host = "imap.example.com",
                port = 993,
                titleText = LocalizedText(R.string.account_diag_imap_verified),
                detailText = LocalizedText(R.string.account_diag_detail_login_ok, listOf("imap.example.com", 993)),
            )
        val failedRow =
            DiagnosticStageRowUi(
                status = ConnectionStageStatus.FAILED,
                tone = DiagnosticRowTone.FAILED,
                host = "smtp.example.com",
                port = 465,
                titleText = LocalizedText(R.string.account_diag_smtp_failed),
                detailText = LocalizedText(R.string.account_diag_detail_login_ok, listOf("smtp.example.com", 465)),
                hintText = LocalizedText(R.string.account_diag_hint_auth),
            )

        composeRule.setContent {
            MaterialTheme {
                Column {
                    DiagnosticStageRow(row = verifiedRow)
                    DiagnosticStageRow(row = failedRow)
                }
            }
        }

        val imapTitle = resString(R.string.account_diag_imap_verified)
        val imapDetail = resString(R.string.account_diag_detail_login_ok, "imap.example.com", 993)
        composeRule
            .onNode(hasText(imapTitle, substring = true) and hasText(imapDetail, substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val smtpTitle = resString(R.string.account_diag_smtp_failed)
        val smtpHint = resString(R.string.account_diag_hint_auth)
        val smtpDetail = resString(R.string.account_diag_detail_failed, "smtp.example.com", 465, smtpHint)
        composeRule
            .onNode(hasText(smtpTitle, substring = true) and hasText(smtpDetail, substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
