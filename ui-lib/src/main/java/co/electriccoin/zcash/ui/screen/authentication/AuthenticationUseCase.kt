package co.electriccoin.zcash.ui.screen.authentication

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.MainActivity
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationResult
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationUIState
import co.electriccoin.zcash.ui.screen.authentication.view.AnimationConstants
import co.electriccoin.zcash.ui.screen.authentication.view.AppAccessAuthentication
import kotlinx.coroutines.delay

@Composable
internal fun MainActivity.WrapAuthentication() {
    val model = authenticationViewModel
    val result = model.appAccessResult.collectAsStateWithLifecycle().value
    val generation = model.unlockGeneration.collectAsStateWithLifecycle().value
    AppAccessAuthentication(
        onRetry = {
            if (model.beginRetry(generation)) model.authenticate(this)
        },
        showAuthLogo = model.authFailed.collectAsStateWithLifecycle().value,
        welcomeAnimVisibility = model.showWelcomeAnimation.collectAsStateWithLifecycle().value,
        failure = result as? AuthenticationResult.Error,
    )

    LaunchedEffect(result, generation) {
        if (model.unlockGeneration.value != generation || model.appAccessResult.value !== result) return@LaunchedEffect
        when (result) {
            AuthenticationResult.None -> Unit
            AuthenticationResult.Success -> {
                model.setWelcomeAnimationDisplayed()
                delay(AnimationConstants.durationOnly())
                if (model.unlockGeneration.value == generation && model.appAccessResult.value === result) {
                    model.resetAppAccessResult()
                    model.appAccessAuthentication.value = AuthenticationUIState.Successful
                }
            }
            AuthenticationResult.Canceled -> {
                model.resetAppAccessResult()
                Toast.makeText(this@WrapAuthentication, R.string.authentication_toast_canceled, Toast.LENGTH_SHORT)
                    .show()
                model.setAuthFailed()
            }
            AuthenticationResult.Failed, is AuthenticationResult.Error -> model.setAuthFailed()
        }
    }

    // The lock screen can stay mounted after cancellation and another background timeout.
    LaunchedEffect(generation) {
        if (model.unlockGeneration.value == generation && model.appAccessResult.value == AuthenticationResult.None &&
            !model.authFailed.value
        ) {
            model.authenticate(this@WrapAuthentication)
        }
    }
}
