package top.xihale.puremail.feature.accounts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.feature.onboarding.OnboardingScreen
import top.xihale.puremail.theme.PureMailTheme

@Composable
private fun PreviewAddAccountShell(
    themePreference: ThemePreference,
    pureDark: Boolean,
    stepNumber: Int,
    content: @Composable () -> Unit,
) {
    PureMailTheme(
        themePreference = themePreference,
        pureDark = pureDark,
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets(0),
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
            ) {
                EditorialStepHeader(
                    stepNumber = stepNumber,
                    backProgress = 0f,
                    onBack = {},
                )
                content()
            }
        }
    }
}

private fun sampleState(
    provider: EmailProvider = EmailProvider.GOOGLE,
    email: String = "",
    showManual: Boolean = true,
) = AddAccountUiState(
    provider = provider,
    email = email,
    showManualServerFields = showManual,
    imapHost = provider.defaultImapHost,
    imapPort = provider.defaultImapPort.toString(),
    imapSecurity = provider.defaultImapSecurity,
    smtpHost = provider.defaultSmtpHost,
    smtpPort = provider.defaultSmtpPort.toString(),
    smtpSecurity = provider.defaultSmtpSecurity,
)

@Preview(name = "Onboarding · Light", showSystemUi = true, locale = "zh")
@Composable
fun OnboardingLightPreview() {
    PureMailTheme(themePreference = ThemePreference.LIGHT) {
        OnboardingScreen(onSelectProvider = {})
    }
}

@Preview(name = "Onboarding · Pure Dark", showSystemUi = true, locale = "zh")
@Composable
fun OnboardingPureDarkPreview() {
    PureMailTheme(themePreference = ThemePreference.DARK, pureDark = true) {
        OnboardingScreen(onSelectProvider = {})
    }
}

@Preview(name = "Add Account Step 1 · Light", showSystemUi = true, locale = "zh")
@Composable
fun AddAccountStep1LightPreview() {
    PreviewAddAccountShell(
        themePreference = ThemePreference.LIGHT,
        pureDark = false,
        stepNumber = 1,
    ) {
        EditorialBentoProviderStep(onChooseProvider = {})
    }
}

@Preview(name = "Add Account Step 1 · Pure Dark", showSystemUi = true, locale = "zh")
@Composable
fun AddAccountStep1PureDarkPreview() {
    PreviewAddAccountShell(
        themePreference = ThemePreference.DARK,
        pureDark = true,
        stepNumber = 1,
    ) {
        EditorialBentoProviderStep(onChooseProvider = {})
    }
}

@Preview(name = "Add Account Step 2 · Light", showSystemUi = true, locale = "zh")
@Composable
fun AddAccountStep2LightPreview() {
    PreviewAddAccountShell(
        themePreference = ThemePreference.LIGHT,
        pureDark = false,
        stepNumber = 2,
    ) {
        EditorialCredentialsStep(
            state = sampleState(provider = EmailProvider.GOOGLE, email = "name@gmail.com"),
            passwordVisible = false,
            onTogglePasswordVisible = {},
            smtpPasswordVisible = false,
            onToggleSmtpPasswordVisible = {},
            advancedExpanded = false,
            onToggleAdvanced = {},
            onOpenGuide = {},
            onChangeProvider = {},
            callbacks = AddAccountFormCallbacks(),
        )
    }
}

@Preview(name = "Add Account Step 2 · Pure Dark", showSystemUi = true, locale = "zh")
@Composable
fun AddAccountStep2PureDarkPreview() {
    PreviewAddAccountShell(
        themePreference = ThemePreference.DARK,
        pureDark = true,
        stepNumber = 2,
    ) {
        EditorialCredentialsStep(
            state = sampleState(provider = EmailProvider.QQ_MAIL, email = "123456@qq.com"),
            passwordVisible = false,
            onTogglePasswordVisible = {},
            smtpPasswordVisible = false,
            onToggleSmtpPasswordVisible = {},
            advancedExpanded = false,
            onToggleAdvanced = {},
            onOpenGuide = {},
            onChangeProvider = {},
            callbacks = AddAccountFormCallbacks(),
        )
    }
}

@Preview(name = "Add Account Step 2 Advanced · Pure Dark", showSystemUi = true, locale = "zh")
@Composable
fun AddAccountStep2AdvancedPureDarkPreview() {
    PreviewAddAccountShell(
        themePreference = ThemePreference.DARK,
        pureDark = true,
        stepNumber = 2,
    ) {
        EditorialCredentialsStep(
            state = sampleState(provider = EmailProvider.GOOGLE, email = "name@gmail.com"),
            passwordVisible = false,
            onTogglePasswordVisible = {},
            smtpPasswordVisible = false,
            onToggleSmtpPasswordVisible = {},
            advancedExpanded = true,
            onToggleAdvanced = {},
            onOpenGuide = {},
            onChangeProvider = {},
            callbacks = AddAccountFormCallbacks(),
        )
    }
}
