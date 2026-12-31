package co.electriccoin.zcash.ui.common.viewmodel

import android.annotation.SuppressLint
import android.app.Application
import android.app.KeyguardManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.BooleanPreferenceDefault
import co.electriccoin.zcash.spackle.AndroidApiVersion
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.GetMonotonicTimeProvider
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.repository.permitsUnsecuredDeviceAccess
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private val SHORT_TIMEOUT = 1.minutes.inWholeMilliseconds
private val AUTHENTICATE_TIMEOUT = 15.minutes.inWholeMilliseconds

class AuthenticationViewModel(
    application: Application,
    private val biometricManager: BiometricManager,
    private val getMonotonicTime: GetMonotonicTimeProvider,
    private val getVersionInfo: GetVersionInfoProvider,
    private val standardPreferenceProvider: StandardPreferenceProvider,
    walletViewModel: WalletViewModel,
    internal val appAccessSession: AppAccessSession,
    resetProgressStore: ResetProgressStore,
) : AndroidViewModel(application) {
    private val executor: Executor by lazy { ContextCompat.getMainExecutor(application) }
    private val versionInfo by lazy { getVersionInfo() }
    private var authenticationAttempt = 0L
    private var biometricPrompt: BiometricPrompt? = null

    init {
        appAccessSession.lock()
    }

    // This provides [allowedAuthenticators] on the current user device according to Android Compatibility Definition
    // Document (CDD). See https://source.android.com/docs/compatibility/cdd
    private val allowedAuthenticators: Int =
        when {
            // Android SDK version == 27
            (AndroidApiVersion.isExactlyO) -> {
                Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
            }

            // Android SDK version >= 30
            (AndroidApiVersion.isAtLeastR) -> {
                Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
            }

            // Android SDK version == 28 || 29
            (AndroidApiVersion.isExactlyP || AndroidApiVersion.isExactlyQ) -> {
                Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL
            }

            else -> {
                error("Unsupported Android SDK version")
            }
        }

    /**
     * Welcome animation display state
     */
    internal val showWelcomeAnimation: MutableStateFlow<Boolean> = MutableStateFlow(true)

    internal fun setWelcomeAnimationDisplayed() {
        showWelcomeAnimation.value = false
    }

    /**
     * Authentication failed UI state
     */
    internal val authFailed: MutableStateFlow<Boolean> = MutableStateFlow(false)

    internal fun setAuthFailed() {
        authFailed.value = true
    }

    /**
     * App access authentication logic values
     */
    private val isAppAccessAuthenticationRequired: StateFlow<Boolean?> =
        standardPreferenceProvider.observeFlag(viewModelScope, StandardPreferenceKeys.IS_APP_ACCESS_AUTHENTICATION)

    internal val appAccessAuthentication: MutableStateFlow<AuthenticationUIState> =
        MutableStateFlow(AuthenticationUIState.Initial)

    internal val appAccessAuthenticationResultState: StateFlow<AuthenticationUIState> =
        combine(
            isAppAccessAuthenticationRequired.filterNotNull(),
            appAccessAuthentication,
            walletViewModel.secretState,
            showWelcomeAnimation,
            resetProgressStore.isPending,
        ) { required, state, secretState, animate, resetPending ->
            val requiresWalletAccess = resetPending ||
                secretState == SecretState.INCOMPLETE || secretState == SecretState.UNAVAILABLE ||
                (secretState == SecretState.SETTING_UP && appAccessSession.grant.value == null)
            when {
                (!required || versionInfo.isRunningUnderTestService) -> {
                    AuthenticationUIState.NotRequired
                }

                state == AuthenticationUIState.NotRequired && requiresWalletAccess -> {
                    appAccessAuthentication.value = AuthenticationUIState.Initial
                    AuthenticationUIState.Required
                }

                resetPending && state == AuthenticationUIState.Initial -> AuthenticationUIState.Required

                (state == AuthenticationUIState.Initial) -> {
                    when (secretState) {
                        SecretState.LOADING -> AuthenticationUIState.Initial
                        SecretState.NONE -> AuthenticationUIState.NotRequired.also {
                            appAccessAuthentication.value = it
                        }
                        SecretState.SETTING_UP, SecretState.INCOMPLETE, SecretState.READY, SecretState.UNAVAILABLE ->
                            AuthenticationUIState.Required
                    }
                }

                else -> {
                    state
                }
            }.also { result ->
                if (result == AuthenticationUIState.Successful ||
                    (result == AuthenticationUIState.NotRequired && !animate)
                ) {
                    appAccessSession.unlock()
                } else {
                    appAccessSession.lock()
                }
            }
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            AuthenticationUIState.Initial
        )

    internal val unlockGeneration = MutableStateFlow(0L)

    private fun resetEntireAuthenticationState() {
        authenticationAttempt++
        biometricPrompt?.cancelAuthentication()
        biometricPrompt = null
        resetAppAccessResult()
        authFailed.value = false
        appAccessAuthentication.value = AuthenticationUIState.Initial
        showWelcomeAnimation.value = true
        appAccessSession.lock()
        unlockGeneration.value++
    }

    internal val shortLock =
        standardPreferenceProvider.observeFlag(viewModelScope, StandardPreferenceKeys.SHORT_APP_LOCK)
    internal val lockSaveFailed = MutableStateFlow(false)

    internal fun setShortLock(enabled: Boolean) {
        viewModelScope.launch {
            lockSaveFailed.value = try {
                standardPreferenceProvider().putStringWithRollback(
                    StandardPreferenceKeys.SHORT_APP_LOCK.key,
                    enabled.toString(),
                )
                false
            } catch (_: IOException) {
                true
            }
        }
    }

    private var latestAppBackgroundedElapsedRealtimeMillis: Long? = null

    fun runAuthenticationRequiredCheck() {
        val latestAppBackgroundedElapsedRealtimeMillis = latestAppBackgroundedElapsedRealtimeMillis ?: return
        this.latestAppBackgroundedElapsedRealtimeMillis = null

        val elapsed = getMonotonicTime() - latestAppBackgroundedElapsedRealtimeMillis
        val expired = if (shortLock.value == false) elapsed > AUTHENTICATE_TIMEOUT else elapsed >= SHORT_TIMEOUT
        if (expired &&
            isAppAccessAuthenticationRequired.value != false &&
            !versionInfo.isRunningUnderTestService
        ) {
            resetEntireAuthenticationState()
        }
    }

    fun onEnteredBackground() {
        latestAppBackgroundedElapsedRealtimeMillis = getMonotonicTime()
    }

    internal val appAccessResult = MutableStateFlow<AuthenticationResult>(AuthenticationResult.None)

    internal fun resetAppAccessResult() {
        appAccessResult.value = AuthenticationResult.None
    }

    internal fun beginRetry(generation: Long): Boolean {
        val current = generation == unlockGeneration.value &&
            appAccessAuthenticationResultState.value == AuthenticationUIState.Required
        val retryable = current && appAccessResult.value != AuthenticationResult.Success
        if (!retryable || !authFailed.compareAndSet(true, false)) return false
        resetAppAccessResult()
        return true
    }

    internal fun authenticate(activity: FragmentActivity) {
        val attempt = ++authenticationAttempt
        val prompt =
            BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    /**
                     * Called when an unrecoverable error has been encountered and authentication has stopped.
                     *
                     * After this method is called, no further events will be sent for the current
                     * authentication session.
                     *
                     * @param errorCode An integer ID associated with the error.
                     * @param errorString A human-readable string that describes the error.
                     */
                    override fun onAuthenticationError(
                        errorCode: Int,
                        errorString: CharSequence
                    ) {
                        super.onAuthenticationError(errorCode, errorString)
                        if (attempt != authenticationAttempt) return
                        Twig.warn { "Authentication error: $errorCode" }
                        @SuppressLint("SwitchIntDef")
                        appAccessResult.value = when (errorCode) {
                            BiometricPrompt.ERROR_USER_CANCELED,
                            BiometricPrompt.ERROR_CANCELED -> AuthenticationResult.Canceled

                            BiometricPrompt.ERROR_NO_BIOMETRICS,
                            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL -> {
                                val secure = ContextCompat.getSystemService(activity, KeyguardManager::class.java)
                                    ?.isDeviceSecure
                                val capability = biometricManager.canAuthenticate(allowedAuthenticators)
                                if (permitsUnsecuredDeviceAccess(capability, secure)) {
                                    AuthenticationResult.Success
                                } else {
                                    AuthenticationResult.Error(errorCode)
                                }
                            }

                            else -> AuthenticationResult.Error(errorCode)
                        }
                    }

                    /**
                     * Called when a biometric (e.g. fingerprint, face, etc.) is recognized, indicating that the
                     * user has successfully authenticated.
                     *
                     * <p>After this method is called, no further events will be sent for the current
                     * authentication session.
                     *
                     * @param result An object containing authentication-related data.
                     */
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        super.onAuthenticationSucceeded(result)
                        if (attempt != authenticationAttempt) return
                        Twig.info { "Authentication successful" }
                        appAccessResult.value = AuthenticationResult.Success
                    }

                    /**
                     * Called when a biometric (e.g. fingerprint, face, etc.) is presented but not recognized as
                     * belonging to the user.
                     */
                    override fun onAuthenticationFailed() {
                        super.onAuthenticationFailed()
                        if (attempt != authenticationAttempt) return
                        Twig.error { "Authentication failed" }
                        appAccessResult.value = AuthenticationResult.Failed
                    }
                }
            )

        biometricPrompt = prompt
        val promptInfo =
            BiometricPrompt.PromptInfo
                .Builder()
                .setTitle(
                    getApplication<Application>().applicationContext.run {
                        getString(R.string.authentication_system_ui_title, getString(R.string.app_name))
                    }
                ).setSubtitle(
                    getApplication<Application>().applicationContext.run {
                        getString(R.string.authentication_system_ui_subtitle, getString(R.string.app_name))
                    }
                ).setConfirmationRequired(false)
                .setAllowedAuthenticators(allowedAuthenticators)
                .build()

        if (attempt == authenticationAttempt) prompt.authenticate(promptInfo)
    }
}

private fun StandardPreferenceProvider.observeFlag(
    scope: CoroutineScope,
    default: BooleanPreferenceDefault,
): StateFlow<Boolean?> = flow<Boolean?> {
    emitAll(default.observe(invoke()))
}.stateIn(scope, SharingStarted.Eagerly, null)

sealed class AuthenticationUIState {
    data object Initial : AuthenticationUIState()

    data object Required : AuthenticationUIState()

    data object NotRequired : AuthenticationUIState()

    data object Successful : AuthenticationUIState()
}

sealed class AuthenticationResult {
    data object None : AuthenticationResult()

    data object Success : AuthenticationResult()

    data class Error(
        val errorCode: Int
    ) : AuthenticationResult()

    data object Canceled : AuthenticationResult()

    data object Failed : AuthenticationResult()
}
