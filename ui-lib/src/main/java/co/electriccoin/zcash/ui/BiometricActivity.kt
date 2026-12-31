package co.electriccoin.zcash.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import co.electriccoin.zcash.ui.common.compose.hideWalletInRecents
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricResult
import org.koin.android.ext.android.inject

class BiometricActivity : FragmentActivity() {
    private val biometricRepository by inject<BiometricRepository>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideWalletInRecents()

        val requestCode = intent.getStringExtra(EXTRA_REQUEST_CODE).orEmpty()
        if (!biometricRepository.attachPrompt(requestCode)) {
            finish()
            return
        }
        val subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()

        val biometricPrompt =
            BiometricPrompt(
                this,
                ContextCompat.getMainExecutor(application),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationError(
                        errorCode: Int,
                        errString: CharSequence
                    ) {
                        super.onAuthenticationError(errorCode, errString)
                        biometricRepository.onBiometricResult(errorCode.toBiometricResult(requestCode))
                        finish()
                    }

                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        super.onAuthenticationSucceeded(result)
                        biometricRepository.onBiometricResult(BiometricResult.Success(requestCode))
                        finish()
                    }
                }
            )

        // AndroidX retains the prompt across configuration changes. Only its callback needs rebinding.
        if (savedInstanceState != null) return

        val promptInfo =
            BiometricPrompt.PromptInfo
                .Builder()
                .setTitle(
                    getString(R.string.authentication_system_ui_title, getString(R.string.app_name))
                ).setSubtitle(subtitle)
                .setAllowedAuthenticators(biometricRepository.allowedAuthenticators)
                .build()

        biometricPrompt.authenticate(promptInfo)
    }

    override fun onDestroy() {
        if (isFinishing) {
            val code = intent.getStringExtra(EXTRA_REQUEST_CODE).orEmpty()
            biometricRepository.onBiometricResult(BiometricResult.Cancelled(code))
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_REQUEST_CODE = "EXTRA_REQUEST_CODE"
        private const val EXTRA_SUBTITLE = "EXTRA_SUBTITLE"

        fun createIntent(
            context: Context,
            requestCode: String,
            subtitle: String
        ) = Intent(context, BiometricActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(EXTRA_REQUEST_CODE, requestCode)
            putExtra(EXTRA_SUBTITLE, subtitle)
        }
    }
}

internal fun Int.toBiometricResult(requestCode: String): BiometricResult =
    when (this) {
        BiometricPrompt.ERROR_CANCELED,
        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
        BiometricPrompt.ERROR_USER_CANCELED -> BiometricResult.Cancelled(requestCode)

        else -> BiometricResult.Failure(requestCode, this)
    }
