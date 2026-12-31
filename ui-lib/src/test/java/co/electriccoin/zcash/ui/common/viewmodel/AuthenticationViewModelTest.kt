package co.electriccoin.zcash.ui.common.viewmodel

import android.app.Application
import androidx.biometric.BiometricManager
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.spackle.AndroidApiVersion
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.common.provider.GetMonotonicTimeProvider
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.fixture.VersionInfoFixture
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * Regression coverage for MOB-1447: opening the app before any wallet has been created or
 * restored must never surface the app-access authentication prompt.
 *
 * [WalletViewModel.secretState] starts at [SecretState.LOADING] and settles once the encrypted
 * wallet, onboarding preference and configuration finish loading.
 * [AuthenticationViewModel.appAccessAuthenticationResultState] must defer to
 * [AuthenticationUIState.Initial] while that resolution is pending, instead of racing ahead to
 * [AuthenticationUIState.Required] and triggering a biometric prompt that a moment later turns
 * out to have been unnecessary.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthenticationViewModelTest {
    private val application = mockk<Application>(relaxed = true)
    private val biometricManager = mockk<BiometricManager>()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        mockkObject(AndroidApiVersion)
        every { AndroidApiVersion.isExactlyO } returns false
        every { AndroidApiVersion.isAtLeastR } returns true
        every { AndroidApiVersion.isExactlyP } returns false
        every { AndroidApiVersion.isExactlyQ } returns false
    }

    @AfterTest
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    @Test
    fun loadingSecretStateStaysInitial() =
        runTest {
            val (viewModel, _) = newViewModel(secretState = SecretState.LOADING)

            val states = mutableListOf<AuthenticationUIState>()
            backgroundScope.launch { viewModel.appAccessAuthenticationResultState.collect { states += it } }
            advanceUntilIdle()

            assertEquals(listOf<AuthenticationUIState>(AuthenticationUIState.Initial), states)
        }

    @Test
    fun loadingThenNoneBecomesNotRequired() =
        runTest {
            val (viewModel, secretState) = newViewModel(secretState = SecretState.LOADING)

            backgroundScope.launch { viewModel.appAccessAuthenticationResultState.collect { } }
            advanceUntilIdle()

            secretState.value = SecretState.NONE
            advanceUntilIdle()

            assertEquals(AuthenticationUIState.NotRequired, viewModel.appAccessAuthenticationResultState.value)
        }

    @Test
    fun loadingThenReadyBecomesRequired() =
        runTest {
            val (viewModel, secretState) = newViewModel(secretState = SecretState.LOADING)

            backgroundScope.launch { viewModel.appAccessAuthenticationResultState.collect { } }
            advanceUntilIdle()

            secretState.value = SecretState.READY
            advanceUntilIdle()

            assertEquals(AuthenticationUIState.Required, viewModel.appAccessAuthenticationResultState.value)
        }

    @Test
    fun notRequiredSurvivesLaterWalletCreationInTheSameSession() =
        runTest {
            val (viewModel, secretState) = newViewModel(secretState = SecretState.NONE)

            backgroundScope.launch { viewModel.appAccessAuthenticationResultState.collect { } }
            advanceUntilIdle()
            assertEquals(AuthenticationUIState.NotRequired, viewModel.appAccessAuthenticationResultState.value)

            secretState.value = SecretState.READY
            advanceUntilIdle()

            assertEquals(AuthenticationUIState.NotRequired, viewModel.appAccessAuthenticationResultState.value)
        }

    @Test
    fun disabledAuthenticationPreferenceSkipsPromptEvenWhenReady() =
        runTest {
            val (viewModel, _) =
                newViewModel(secretState = SecretState.READY, isAppAccessAuthenticationPreference = "false")

            backgroundScope.launch { viewModel.appAccessAuthenticationResultState.collect { } }
            advanceUntilIdle()

            assertEquals(AuthenticationUIState.NotRequired, viewModel.appAccessAuthenticationResultState.value)
        }

    @Test
    fun runningUnderTestServiceSkipsPromptEvenWhenReady() =
        runTest {
            val (viewModel, _) =
                newViewModel(secretState = SecretState.READY, isRunningUnderTestService = true)

            backgroundScope.launch { viewModel.appAccessAuthenticationResultState.collect { } }
            advanceUntilIdle()

            assertEquals(AuthenticationUIState.NotRequired, viewModel.appAccessAuthenticationResultState.value)
        }

    @Test
    fun recentBackgroundDoesNotResetAuthenticationState() =
        runTest {
            val (viewModel, _, setMonotonicTimeMillis) = newViewModel(secretState = SecretState.READY)
            viewModel.appAccessAuthentication.value = AuthenticationUIState.Successful
            viewModel.setWelcomeAnimationDisplayed()
            advanceUntilIdle()

            setMonotonicTimeMillis(0L)
            viewModel.onEnteredBackground()

            setMonotonicTimeMillis(5.minutes.inWholeMilliseconds)
            viewModel.runAuthenticationRequiredCheck()

            assertEquals(AuthenticationUIState.Successful, viewModel.appAccessAuthentication.value)
            assertFalse(viewModel.showWelcomeAnimation.value)
        }

    @Test
    fun shortLockSurvivesRecreationAndRevokesAccessOnReturnAtOneMinute() = runTest {
        val preferences = FakePreferenceProvider(null)
        val first = newViewModel(SecretState.READY, preferences = preferences).first
        advanceUntilIdle()
        assertEquals(false, first.shortLock.value)
        preferences.failWrite = true
        first.setShortLock(true)
        advanceUntilIdle()
        assertTrue(first.lockSaveFailed.value)
        assertEquals(false, first.shortLock.value)
        preferences.failWrite = false
        first.setShortLock(true)
        advanceUntilIdle()
        assertFalse(first.lockSaveFailed.value)
        assertEquals(true, first.shortLock.value)
        val (auth, _, now) = newViewModel(SecretState.READY, preferences = preferences)
        auth.appAccessAuthentication.value = AuthenticationUIState.Successful
        auth.setWelcomeAnimationDisplayed()
        advanceUntilIdle()
        val session = auth.appAccessSession
        val grant = assertNotNull(session.grant.value)
        val minute = 1.minutes.inWholeMilliseconds
        auth.onEnteredBackground()
        now(minute - 1)
        auth.runAuthenticationRequiredCheck()
        assertTrue(session.permits(grant))
        auth.onEnteredBackground()
        now(minute + minute - 1)
        auth.runAuthenticationRequiredCheck()
        assertNull(session.grant.value)
        advanceUntilIdle()
        assertEquals(AuthenticationUIState.Required, auth.appAccessAuthenticationResultState.value)
        auth.appAccessAuthentication.value = AuthenticationUIState.Successful
        auth.setShortLock(false)
        advanceUntilIdle()
        assertFalse(session.permits(grant))
        auth.onEnteredBackground()
        now(5.minutes.inWholeMilliseconds)
        auth.runAuthenticationRequiredCheck()
        assertNotNull(session.grant.value)
    }

    @Test
    fun retryConsumesOneCurrentFailureAndNeverReplacesSuccess() = runTest {
        val (auth, _, _) = newViewModel(SecretState.READY)
        advanceUntilIdle()
        val generation = auth.unlockGeneration.value
        auth.appAccessResult.value = AuthenticationResult.Error(androidx.biometric.BiometricPrompt.ERROR_LOCKOUT)
        assertFalse(auth.beginRetry(generation - 1))
        assertTrue(auth.beginRetry(generation))
        assertEquals(AuthenticationResult.None, auth.appAccessResult.value)
        assertFalse(auth.beginRetry(generation))
        // A repeated lockout can arrive before Compose observes the intervening None.
        auth.appAccessResult.value = AuthenticationResult.Error(androidx.biometric.BiometricPrompt.ERROR_LOCKOUT)
        assertTrue(auth.appAccessResult.value.canRetry)
        assertTrue(auth.beginRetry(generation))
        auth.appAccessResult.value = AuthenticationResult.Success
        assertFalse(auth.beginRetry(generation))
        assertEquals(AuthenticationResult.Success, auth.appAccessResult.value)
        assertEquals(AuthenticationUIState.Required, auth.appAccessAuthenticationResultState.value)
    }

    @Test
    fun anotherTimeoutAfterCancellationStartsOneFreshUnlockAttempt() = runTest {
        val (auth, _, now) = newViewModel(SecretState.READY)
        auth.appAccessAuthentication.value = AuthenticationUIState.Successful
        auth.setShortLock(true)
        advanceUntilIdle()
        auth.onEnteredBackground()
        now(1.minutes.inWholeMilliseconds)
        auth.runAuthenticationRequiredCheck()
        advanceUntilIdle()
        val firstPrompt = auth.unlockGeneration.value
        assertEquals(AuthenticationUIState.Required, auth.appAccessAuthenticationResultState.value)
        auth.appAccessResult.value = AuthenticationResult.Canceled
        auth.onEnteredBackground()
        now(2.minutes.inWholeMilliseconds)
        auth.runAuthenticationRequiredCheck()
        auth.runAuthenticationRequiredCheck()
        advanceUntilIdle()
        assertEquals(firstPrompt + 1, auth.unlockGeneration.value)
        assertEquals(AuthenticationResult.None, auth.appAccessResult.value)
        assertEquals(AuthenticationUIState.Required, auth.appAccessAuthenticationResultState.value)
        assertNull(auth.appAccessSession.grant.value)
    }

    @Test
    fun backgroundTimeoutResetsAuthenticationState() =
        runTest {
            val (viewModel, _, setMonotonicTimeMillis) = newViewModel(secretState = SecretState.READY)
            viewModel.appAccessAuthentication.value = AuthenticationUIState.Successful
            viewModel.setWelcomeAnimationDisplayed()
            advanceUntilIdle()
            val session = viewModel.appAccessSession
            val initialGrant = assertNotNull(session.grant.value)

            setMonotonicTimeMillis(0L)
            viewModel.onEnteredBackground()

            setMonotonicTimeMillis(16.minutes.inWholeMilliseconds)
            viewModel.runAuthenticationRequiredCheck()

            assertNull(session.grant.value)
            assertFalse(session.permits(initialGrant))
            assertEquals(AuthenticationUIState.Initial, viewModel.appAccessAuthentication.value)
            assertTrue(viewModel.showWelcomeAnimation.value)

            advanceUntilIdle()
            assertEquals(AuthenticationUIState.Required, viewModel.appAccessAuthenticationResultState.value)
            assertNull(session.grant.value)

            viewModel.appAccessAuthentication.value = AuthenticationUIState.Successful
            advanceUntilIdle()
            assertNotNull(session.grant.value)
            assertFalse(session.permits(initialGrant))
        }

    @Test
    fun relockingDuringStoredSetupRequiresNewAppAccess() = runTest {
        val (viewModel, secretState, setMonotonicTimeMillis) = newViewModel(
            secretState = SecretState.NONE,
            isAppAccessAuthenticationPreference = "true",
        )
        viewModel.setWelcomeAnimationDisplayed()
        advanceUntilIdle()
        val access = viewModel.appAccessSession
        val firstRunGrant = assertNotNull(access.grant.value)

        secretState.value = SecretState.SETTING_UP
        advanceUntilIdle()
        assertTrue(access.permits(firstRunGrant))

        setMonotonicTimeMillis(0)
        viewModel.onEnteredBackground()
        setMonotonicTimeMillis(16.minutes.inWholeMilliseconds)
        viewModel.runAuthenticationRequiredCheck()
        advanceUntilIdle()

        assertEquals(AuthenticationUIState.Required, viewModel.appAccessAuthenticationResultState.value)
        assertNull(access.grant.value)
        viewModel.appAccessAuthentication.value = AuthenticationUIState.Successful
        advanceUntilIdle()
        assertNotNull(access.grant.value)
        assertFalse(access.permits(firstRunGrant))
    }

    @Test
    fun cancellationLeavesAppAccessRevokedUntilSuccessfulRetry() =
        runTest {
            val (viewModel, _) = newViewModel(secretState = SecretState.READY)
            advanceUntilIdle()
            assertEquals(AuthenticationUIState.Required, viewModel.appAccessAuthenticationResultState.value)

            viewModel.appAccessResult.value = AuthenticationResult.Canceled
            assertTrue(viewModel.appAccessResult.value.canRetry)
            advanceUntilIdle()
            assertNull(viewModel.appAccessSession.grant.value)

            viewModel.appAccessAuthentication.value = AuthenticationUIState.Successful
            advanceUntilIdle()
            assertNotNull(viewModel.appAccessSession.grant.value)
        }

    @Test
    fun authenticationCheckWithoutRecordedBackgroundTimeIsNoOp() =
        runTest {
            val (viewModel, _, _) = newViewModel(secretState = SecretState.READY)
            viewModel.appAccessAuthentication.value = AuthenticationUIState.Successful

            viewModel.runAuthenticationRequiredCheck()

            assertEquals(AuthenticationUIState.Successful, viewModel.appAccessAuthentication.value)
        }

    @Test
    fun unavailableWalletRevokesFirstRunGrantAndRequiresConfiguredAppAccess() = runTest {
        val (viewModel, secretState, _) = newViewModel(
            secretState = SecretState.NONE,
            isAppAccessAuthenticationPreference = "true",
        )
        viewModel.setWelcomeAnimationDisplayed()
        advanceUntilIdle()
        assertNotNull(viewModel.appAccessSession.grant.value)

        secretState.value = SecretState.UNAVAILABLE
        advanceUntilIdle()

        assertEquals(AuthenticationUIState.Required, viewModel.appAccessAuthenticationResultState.value)
        assertNull(viewModel.appAccessSession.grant.value)
    }

    @Test
    fun pendingResetRequiresAppAccessBeforeWalletHydrates() = runTest {
        val (viewModel, _, _) = newViewModel(
            secretState = SecretState.LOADING,
            isAppAccessAuthenticationPreference = "true",
            pendingReset = true,
        )
        advanceUntilIdle()

        assertEquals(AuthenticationUIState.Required, viewModel.appAccessAuthenticationResultState.value)
        assertNull(viewModel.appAccessSession.grant.value)
        viewModel.appAccessAuthentication.value = AuthenticationUIState.Successful
        advanceUntilIdle()
        assertNotNull(viewModel.appAccessSession.grant.value)
    }

    private fun newViewModel(
        secretState: SecretState,
        isAppAccessAuthenticationPreference: String? = null,
        isRunningUnderTestService: Boolean = false,
        pendingReset: Boolean = false,
        preferences: PreferenceProvider = FakePreferenceProvider(isAppAccessAuthenticationPreference),
    ): Triple<AuthenticationViewModel, MutableStateFlow<SecretState>, (Long) -> Unit> {
        val secretStateFlow = MutableStateFlow(secretState)
        val walletViewModel = mockk<WalletViewModel>()
        every { walletViewModel.secretState } returns secretStateFlow

        val standardPreferenceProvider = mockk<StandardPreferenceProvider>()
        coEvery { standardPreferenceProvider() } returns preferences

        val getVersionInfo = mockk<GetVersionInfoProvider>()
        every { getVersionInfo() } returns
            VersionInfoFixture.new(isRunningUnderTestService = isRunningUnderTestService)

        var monotonicTimeMillis = 0L
        val getMonotonicTime = mockk<GetMonotonicTimeProvider>()
        every { getMonotonicTime() } answers { monotonicTimeMillis }

        val viewModel =
            AuthenticationViewModel(
                application = application,
                biometricManager = biometricManager,
                getMonotonicTime = getMonotonicTime,
                getVersionInfo = getVersionInfo,
                standardPreferenceProvider = standardPreferenceProvider,
                walletViewModel = walletViewModel,
                appAccessSession = AppAccessSession(),
                resetProgressStore = mockk<ResetProgressStore> {
                    every { isPending } returns MutableStateFlow(pendingReset)
                },
            )

        return Triple(viewModel, secretStateFlow) { monotonicTimeMillis = it }
    }
}

/**
 * A hand-written [PreferenceProvider] stand-in, not a MockK proxy: [PreferenceProvider]'s methods
 * take the [PreferenceKey] value class, and MockK's reflection-based call recorder throws on that
 * combination for suspend members. Only the short timeout changes during these tests.
 */
private class FakePreferenceProvider(
    private val stringValue: String?
) : PreferenceProvider {
    var failWrite = false
    private val timeout = MutableStateFlow<String?>(null)

    override suspend fun hasKey(key: PreferenceKey) = false

    override suspend fun putString(
        key: PreferenceKey,
        value: String?
    ) {
        if (failWrite) throw java.io.IOException("full")
        if (key == StandardPreferenceKeys.SHORT_APP_LOCK.key) timeout.value = value
    }

    override suspend fun putStringSet(
        key: PreferenceKey,
        value: Set<String>?
    ) = Unit

    override suspend fun putLong(
        key: PreferenceKey,
        value: Long?
    ) = Unit

    override suspend fun getLong(key: PreferenceKey): Long? = null

    override suspend fun getString(key: PreferenceKey): String? =
        if (key == StandardPreferenceKeys.SHORT_APP_LOCK.key) timeout.value else stringValue

    override suspend fun getStringSet(key: PreferenceKey): Set<String>? = null

    override fun observe(key: PreferenceKey): Flow<String?> =
        if (key == StandardPreferenceKeys.SHORT_APP_LOCK.key) timeout else flowOf(null)

    override suspend fun remove(key: PreferenceKey) = Unit

    override suspend fun clearPreferences(): Boolean = true
}
