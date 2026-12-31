package co.electriccoin.zcash.ui.screen.authentication.view

import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationResult
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.authentication.view.AnimationConstants.WELCOME_ANIM_TEST_TAG

@Preview("App Access Authentication")
@Composable
private fun PreviewAppAccessAuthentication() {
    ZcashTheme {
        BlankSurface {
            AppAccessAuthentication(
                onRetry = {},
                result = AuthenticationResult.None,
            )
        }
    }
}

@Composable
fun AppAccessAuthentication(
    onRetry: () -> Unit,
    result: AuthenticationResult,
    modifier: Modifier = Modifier,
) {
    WelcomeScreenView(
        // A completed first-run animation must never hide a newly required unlock.
        animationState = result != AuthenticationResult.Success,
        onRetry = onRetry,
        showAuthLogo = result.canRetry,
        modifier = modifier.testTag(WELCOME_ANIM_TEST_TAG),
        guidance = unlockGuidance((result as? AuthenticationResult.Error)?.errorCode),
    )
}

internal fun unlockGuidance(code: Int?) = when (code) {
    BiometricPrompt.ERROR_LOCKOUT -> R.string.unlock_wait
    BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> R.string.unlock_device_first
    BiometricPrompt.ERROR_HW_UNAVAILABLE -> R.string.unlock_sensor
    BiometricPrompt.ERROR_TIMEOUT -> R.string.unlock_timeout
    BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED -> R.string.unlock_update
    else -> R.string.authentication_failed_welcome_subtitle
}
