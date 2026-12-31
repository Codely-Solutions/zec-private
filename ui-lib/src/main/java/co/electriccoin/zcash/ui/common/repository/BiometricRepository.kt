package co.electriccoin.zcash.ui.common.repository

import android.app.KeyguardManager
import android.content.Context
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import co.electriccoin.zcash.spackle.AndroidApiVersion
import co.electriccoin.zcash.ui.BiometricActivity
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import java.util.UUID

interface BiometricRepository {
    val allowedAuthenticators: Int

    fun attachPrompt(requestCode: String): Boolean

    fun onBiometricResult(result: BiometricResult)

    @Throws(BiometricsFailureException::class, BiometricsCancelledException::class)
    suspend fun requestBiometrics(request: BiometricRequest)
}

data class BiometricRequest(
    val message: StringResource,
)

sealed interface BiometricResult {
    val requestCode: String

    data class Success(
        override val requestCode: String
    ) : BiometricResult

    data class Failure(
        override val requestCode: String,
        val errorCode: Int
    ) : BiometricResult

    data class Cancelled(
        override val requestCode: String
    ) : BiometricResult
}

class BiometricsFailureException : Exception()

class BiometricsCancelledException : Exception()

private val PROMPT_LAUNCH_TIMEOUT = 15.seconds

class BiometricRepositoryImpl(
    private val context: Context,
    private val biometricManager: BiometricManager
) : BiometricRepository {
    private class Prompt {
        val code = UUID.randomUUID().toString()
        val attached = CompletableDeferred<Unit>()
        val result = CompletableDeferred<BiometricResult>()
    }

    private val active = AtomicReference<Prompt?>()

    override val allowedAuthenticators: Int
        get() = deviceAuthenticators()

    private suspend fun deny(message: Int): Nothing {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
        throw BiometricsFailureException()
    }

    override fun attachPrompt(requestCode: String): Boolean {
        val prompt = active.get()
        if (prompt == null || prompt.code != requestCode || prompt.result.isCompleted) return false
        prompt.attached.complete(Unit)
        return true
    }

    override fun onBiometricResult(result: BiometricResult) {
        val prompt = active.get() ?: return
        if (prompt.code == result.requestCode && prompt.attached.isCompleted) prompt.result.complete(result)
    }

    override suspend fun requestBiometrics(request: BiometricRequest) {
        val capability = biometricManager.canAuthenticate(allowedAuthenticators)
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (permitsUnsecuredDeviceAccess(capability, keyguard?.isDeviceSecure)) return
        if (capability != BiometricManager.BIOMETRIC_SUCCESS) {
            deny(R.string.authentication_unavailable_remedy)
        }

        currentCoroutineContext().ensureActive()
        val prompt = Prompt()
        if (!active.compareAndSet(null, prompt)) throw BiometricsCancelledException()
        try {
            runCatchingRecoverable {
                context.startActivity(
                    BiometricActivity.createIntent(context, prompt.code, request.message.getString(context))
                )
            }.getOrElse {
                active.compareAndSet(prompt, null)
                deny(R.string.approval_missing)
            }
            // Android may suppress an activity launch without throwing. Never time the user's response.
            if (withTimeoutOrNull(PROMPT_LAUNCH_TIMEOUT) { prompt.attached.await() } == null) {
                active.compareAndSet(prompt, null)
                deny(R.string.approval_missing)
            }
            when (val result = prompt.result.await()) {
                is BiometricResult.Cancelled -> throw BiometricsCancelledException()
                is BiometricResult.Failure -> deny(approvalError(result.errorCode))
                is BiometricResult.Success -> Unit
            }
        } finally {
            active.compareAndSet(prompt, null)
        }
    }
}

/**
 * Devices without a configured screen lock retain the app's credential-free behavior. Only an explicit
 * absence of credentials/hardware and an independent keyguard confirmation permit it. Capability
 * errors, unknown security state and every failure on a secured device require a retry or device repair.
 */
internal fun permitsUnsecuredDeviceAccess(capability: Int, isDeviceSecure: Boolean?): Boolean =
    isDeviceSecure == false &&
        (capability == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ||
            capability == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE)

// Android 9 and 10 require the weak biometric combination to offer device credentials.
internal fun deviceAuthenticators(): Int {
    val biometric = when {
        AndroidApiVersion.isExactlyP || AndroidApiVersion.isExactlyQ -> BiometricManager.Authenticators.BIOMETRIC_WEAK
        AndroidApiVersion.isExactlyO || AndroidApiVersion.isAtLeastR -> BiometricManager.Authenticators.BIOMETRIC_STRONG
        else -> error("Unsupported Android SDK version")
    }
    return biometric or BiometricManager.Authenticators.DEVICE_CREDENTIAL
}

private fun approvalError(code: Int): Int = when (code) {
    BiometricPrompt.ERROR_LOCKOUT -> R.string.approval_wait
    BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> R.string.approval_unlock
    BiometricPrompt.ERROR_TIMEOUT -> R.string.approval_timeout
    else -> R.string.approval_failed
}
