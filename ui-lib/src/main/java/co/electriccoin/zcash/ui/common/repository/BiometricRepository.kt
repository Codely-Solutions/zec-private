package co.electriccoin.zcash.ui.common.repository

import android.app.KeyguardManager
import android.content.Context
import android.widget.Toast
import androidx.biometric.BiometricManager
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
        override val requestCode: String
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
        get() =
            when {
                // Android SDK version == 27
                (AndroidApiVersion.isExactlyO) -> {
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                }

                // Android SDK version >= 30
                (AndroidApiVersion.isAtLeastR) -> {
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                }

                // Android SDK version == 28 || 29
                (AndroidApiVersion.isExactlyP || AndroidApiVersion.isExactlyQ) -> {
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                }

                else -> {
                    error("Unsupported Android SDK version")
                }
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
            withContext(Dispatchers.Main) {
                Toast.makeText(context, R.string.authentication_unavailable_remedy, Toast.LENGTH_LONG).show()
            }
            throw BiometricsFailureException()
        }

        currentCoroutineContext().ensureActive()
        val prompt = Prompt()
        if (!active.compareAndSet(null, prompt)) throw BiometricsCancelledException()
        try {
            runCatchingRecoverable {
                context.startActivity(
                    BiometricActivity.createIntent(context, prompt.code, request.message.getString(context))
                )
            }.getOrElse { throw BiometricsFailureException() }
            // Android may suppress an activity launch without throwing. Never time the user's response.
            withTimeoutOrNull(PROMPT_LAUNCH_TIMEOUT) { prompt.attached.await() } ?: throw BiometricsFailureException()
            when (prompt.result.await()) {
                is BiometricResult.Cancelled -> throw BiometricsCancelledException()
                is BiometricResult.Failure -> throw BiometricsFailureException()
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
