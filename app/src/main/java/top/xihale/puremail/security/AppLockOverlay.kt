package top.xihale.puremail.security

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import top.xihale.puremail.R
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.PureMailSealBadge
import top.xihale.puremail.ui.components.rememberOnResumeState
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.icons.Fingerprint
import top.xihale.puremail.ui.icons.Security

/**
 * Minimalist Material 3 Expressive lock screen overlay rendered over the app
 * while [AppLockManager.isLocked] is true. Checks device authentication support
 * on display and on resume: when credentials are enrolled it auto-prompts
 * [BiometricAuthenticator]; when none are enrolled it renders a guided recovery
 * state so the user can configure a screen lock or turn off App Lock.
 */
@Composable
fun AppLockOverlay(
    activity: FragmentActivity,
    canAuthenticateCheck: () -> Boolean,
    onUnlocked: () -> Unit,
    onDisableAppLock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showDisableConfirmDialog by remember { mutableStateOf(false) }

    val canAuthenticate by rememberOnResumeState(activity, canAuthenticateCheck) {
        canAuthenticateCheck()
    }
    val overlayMode = resolveAppLockOverlayMode(canAuthenticate)

    val triggerPrompt: () -> Unit = {
        errorMessage = null
        BiometricAuthenticator.authenticate(
            activity = activity,
            onSuccess = onUnlocked,
            onError = { msg -> errorMessage = msg },
        )
    }

    // Consume back press so the user cannot dismiss the lock screen
    BackHandler(enabled = true) {
        activity.moveTaskToBack(true)
    }

    LaunchedEffect(overlayMode) {
        errorMessage = null
        if (overlayMode == AppLockOverlayMode.BIOMETRIC_UNLOCK) {
            showDisableConfirmDialog = false
            triggerPrompt()
        }
    }

    if (showDisableConfirmDialog && overlayMode == AppLockOverlayMode.SCREEN_LOCK_RECOVERY) {
        AlertDialog(
            onDismissRequest = { showDisableConfirmDialog = false },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            title = {
                Text(
                    text = stringResource(R.string.security_turn_off_app_lock_dialog_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.security_turn_off_app_lock_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDisableConfirmDialog = false
                        onDisableAppLock()
                    },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.security_turn_off_app_lock_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDisableConfirmDialog = false },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    Surface(
        modifier =
            modifier
                .fillMaxSize()
                .semantics { isTraversalGroup = true }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() }
                        }
                    }
                },
        color = MaterialTheme.colorScheme.surface,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = OpenMailboxSpacing.xxl),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 334.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    modifier = Modifier.size(92.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PureMailSealBadge(
                        badgeSize = 84.dp,
                        logoSize = 62.dp,
                        animate = !LocalReduceMotion.current,
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier =
                            Modifier
                                .size(30.dp)
                                .align(Alignment.BottomEnd),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = stringResource(R.string.security_lock_icon_cd),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

                when (overlayMode) {
                    AppLockOverlayMode.BIOMETRIC_UNLOCK -> {
                        Text(
                            text = stringResource(R.string.security_locked_headline),
                            style =
                                MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.5).sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )

                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))

                        Text(
                            text = stringResource(R.string.security_locked_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )

                        errorMessage?.let { msg ->
                            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                            )
                        }

                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

                        Button(
                            onClick = triggerPrompt,
                            shape = CircleShape,
                            modifier = Modifier.height(52.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                modifier =
                                    Modifier
                                        .padding(end = OpenMailboxSpacing.sm)
                                        .size(20.dp),
                            )
                            Text(text = stringResource(R.string.security_unlock_button))
                        }
                    }

                    AppLockOverlayMode.SCREEN_LOCK_RECOVERY -> {
                        Text(
                            text = stringResource(R.string.security_screen_lock_required_headline),
                            style =
                                MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.5).sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )

                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))

                        Text(
                            text = stringResource(R.string.security_screen_lock_required_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )

                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            Button(
                                onClick = { openDeviceSecuritySettings(activity) },
                                shape = CircleShape,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(52.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier =
                                        Modifier
                                            .padding(end = OpenMailboxSpacing.sm)
                                            .size(20.dp),
                                )
                                Text(text = stringResource(R.string.security_setup_screen_lock_button))
                            }

                            OutlinedButton(
                                onClick = { showDisableConfirmDialog = true },
                                shape = CircleShape,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(52.dp),
                            ) {
                                Text(text = stringResource(R.string.security_turn_off_app_lock_button))
                            }
                        }
                    }
                }
            }
        }
    }
}

internal enum class AppLockOverlayMode {
    BIOMETRIC_UNLOCK,
    SCREEN_LOCK_RECOVERY,
}

internal fun resolveAppLockOverlayMode(canAuthenticate: Boolean): AppLockOverlayMode =
    if (canAuthenticate) {
        AppLockOverlayMode.BIOMETRIC_UNLOCK
    } else {
        AppLockOverlayMode.SCREEN_LOCK_RECOVERY
    }

private fun openDeviceSecuritySettings(context: Context) {
    val launched =
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            true
        }.getOrDefault(false)
    if (!launched) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
