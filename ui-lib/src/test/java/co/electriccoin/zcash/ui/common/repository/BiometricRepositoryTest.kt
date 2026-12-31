package co.electriccoin.zcash.ui.common.repository

import androidx.biometric.BiometricPrompt
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.toBiometricResult
import org.robolectric.shadows.ShadowToast
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import android.widget.Toast
import androidx.biometric.BiometricManager
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BiometricRepositoryTest {
    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkAll()
    }

    @Test
    fun unsecuredDevicePolicyRequiresExplicitAbsenceAndIndependentConfirmation() {
        val absent = listOf(
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
        )
        absent.forEach { status ->
            assertTrue(permitsUnsecuredDeviceAccess(status, false))
            assertFalse(permitsUnsecuredDeviceAccess(status, true))
            assertFalse(permitsUnsecuredDeviceAccess(status, null))
        }
        listOf(
            BiometricManager.BIOMETRIC_SUCCESS,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
            BiometricManager.BIOMETRIC_STATUS_UNKNOWN,
            Int.MAX_VALUE
        ).forEach { status ->
            assertFalse(permitsUnsecuredDeviceAccess(status, false))
            assertFalse(permitsUnsecuredDeviceAccess(status, true))
            assertFalse(permitsUnsecuredDeviceAccess(status, null))
        }
    }

    @Test
    fun promptAcceptsOnlyItsFirstResultEvenWhenItArrivesDuringLaunch() = runTest {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val manager = mockk<BiometricManager> {
            every { canAuthenticate(any()) } returns BiometricManager.BIOMETRIC_SUCCESS
        }
        val launches = mutableListOf<String>()
        lateinit var repository: BiometricRepositoryImpl
        val context = object : android.content.ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                val id = checkNotNull(intent.getStringExtra("EXTRA_REQUEST_CODE"))
                launches.add(id)
                assertTrue(repository.attachPrompt(id))
                repository.onBiometricResult(BiometricResult.Success(id))
                repository.onBiometricResult(BiometricResult.Failure(id, BiometricPrompt.ERROR_TIMEOUT))
            }
        }
        repository = BiometricRepositoryImpl(context, manager)
        val request = BiometricRequest(stringRes("Synthetic"))
        repeat(2) { repository.requestBiometrics(request) }
        assertEquals(2, launches.distinct().size)
        assertFalse(repository.attachPrompt(launches.last()))
    }

    @Test
    fun failedApprovalsExplainTheNextStepButCancellationStaysQuiet() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val manager = mockk<BiometricManager> {
            every { canAuthenticate(any()) } returns BiometricManager.BIOMETRIC_SUCCESS
        }
        lateinit var repository: BiometricRepositoryImpl
        var code = BiometricPrompt.ERROR_USER_CANCELED
        val context = object : android.content.ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                val id = checkNotNull(intent.getStringExtra("EXTRA_REQUEST_CODE"))
                assertTrue(repository.attachPrompt(id))
                repository.onBiometricResult(code.toBiometricResult(id))
                repository.onBiometricResult(BiometricResult.Success(id))
            }
        }
        repository = BiometricRepositoryImpl(context, manager)
        val request = BiometricRequest(stringRes("Synthetic"))
        assertFailsWith<BiometricsCancelledException> { repository.requestBiometrics(request) }
        assertEquals(0, ShadowToast.shownToastCount())
        listOf(
            BiometricPrompt.ERROR_LOCKOUT to R.string.approval_wait,
            BiometricPrompt.ERROR_LOCKOUT_PERMANENT to R.string.approval_unlock,
            BiometricPrompt.ERROR_TIMEOUT to R.string.approval_timeout,
            BiometricPrompt.ERROR_HW_UNAVAILABLE to R.string.approval_failed
        ).forEach { (error, message) ->
            code = error
            assertFailsWith<BiometricsFailureException> { repository.requestBiometrics(request) }
            assertEquals(app.getString(message), ShadowToast.getTextOfLatestToast())
        }
        assertEquals(4, ShadowToast.shownToastCount())
    }

    @Test
    fun cancellationAndLaunchFailureRetireOnlyTheOriginalPrompt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val manager = mockk<BiometricManager> {
            every { canAuthenticate(any()) } returns BiometricManager.BIOMETRIC_SUCCESS
        }
        var fail = false
        lateinit var id: String
        val context = object : android.content.ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                id = checkNotNull(intent.getStringExtra("EXTRA_REQUEST_CODE"))
                if (fail) throw android.content.ActivityNotFoundException()
            }
        }
        val repository = BiometricRepositoryImpl(context, manager)
        val request = BiometricRequest(stringRes("Synthetic"))
        val first = async { repository.requestBiometrics(request) }
        runCurrent()
        val old = id
        assertTrue(repository.attachPrompt(old))
        assertFailsWith<BiometricsCancelledException> { repository.requestBiometrics(request) }
        first.cancel()
        first.join()
        assertFalse(repository.attachPrompt(old))
        fail = true
        assertFailsWith<BiometricsFailureException> { repository.requestBiometrics(request) }
        assertFalse(repository.attachPrompt(id))
        fail = false
        // A suppressed launch returns normally but never attaches. An unsolicited result cannot approve it.
        val missing = async {
            assertFailsWith<BiometricsFailureException> { repository.requestBiometrics(request) }
        }
        runCurrent()
        val suppressed = id
        repository.onBiometricResult(BiometricResult.Success(suppressed))
        advanceTimeBy(16_000)
        missing.await()
        assertEquals(2, ShadowToast.shownToastCount())
        assertEquals(app.getString(R.string.approval_missing), ShadowToast.getTextOfLatestToast())
        assertFalse(repository.attachPrompt(suppressed))
        val second = async { repository.requestBiometrics(request) }
        runCurrent()
        assertTrue(repository.attachPrompt(id))
        advanceTimeBy(60_000)
        assertTrue(repository.attachPrompt(id))
        repository.onBiometricResult(BiometricResult.Success(old))
        runCurrent()
        assertTrue(second.isActive)
        repository.onBiometricResult(BiometricResult.Success(id))
        second.await()
        assertFalse(repository.attachPrompt(id))
    }

    @Test
    fun capabilityFailureDeniesProtectedOperationsOnSecuredDevices() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val context = mockk<Context>(relaxed = true)
        val keyguard = mockk<KeyguardManager>()
        every { context.getSystemService(Context.KEYGUARD_SERVICE) } returns keyguard
        every { keyguard.isDeviceSecure } returns true
        mockkStatic(Toast::class)
        val toast = mockk<Toast>(relaxed = true)
        every { Toast.makeText(context, any<Int>(), Toast.LENGTH_LONG) } returns toast
        val manager = mockk<BiometricManager>()
        val repository = BiometricRepositoryImpl(context, manager)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        assertEquals(authenticators, repository.allowedAuthenticators)
        val request = BiometricRequest(message = stringRes("Synthetic authentication"))
        listOf(
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
            BiometricManager.BIOMETRIC_STATUS_UNKNOWN,
            Int.MAX_VALUE
        ).forEach { status ->
            every { manager.canAuthenticate(authenticators) } returns status
            assertFailsWith<BiometricsFailureException> { repository.requestBiometrics(request) }
        }
        every { keyguard.isDeviceSecure } returns false
        val absent = listOf(
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
        )
        absent.forEach { status ->
            every { manager.canAuthenticate(authenticators) } returns status
            repository.requestBiometrics(request)
        }
        verify(exactly = 0) { context.startActivity(any()) }
        verify(exactly = 7) { toast.show() }
    }
}
