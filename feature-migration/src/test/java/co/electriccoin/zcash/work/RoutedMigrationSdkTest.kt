package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.CloseableSynchronizer
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.Synchronizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import io.mockk.every
import kotlin.time.Duration.Companion.seconds
import java.time.Instant
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.usecase.RoutedMigrationSdk
import cash.z.ecc.android.sdk.TransferAttemptOutcome
import co.electriccoin.zcash.ui.common.usecase.executeScheduled
import kotlin.test.assertIs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

class RoutedMigrationSdkTest {
    @Test
    fun changedRouteAfterQuietGapStopsBeforeSdkSubmission() = runTest {
        val delegate = mockk<OrchardMigrationSdk>()
        val wallet = mockk<PersistableWalletProvider>()
        val endpoint = LightWalletEndpoint("previous.invalid", 443, true)
        val sdk = RoutedMigrationSdk(delegate, wallet, endpoint, 42L)
        coEvery { wallet.onMigrationRoute<Any>(endpoint, 42L, any()) } throws IllegalStateException()
        assertFailsWith<IllegalStateException> {
            sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), useEstimatedTip = true)
        }
        coVerify(exactly = 0) { delegate.executeNextPendingTransfer(any(), any()) }
    }

    private fun provider(engine: Synchronizer?) = mockk<SynchronizerProvider> {
        every { synchronizer } returns MutableStateFlow(engine)
        every { matchesSynchronizerSnapshot(engine) } returns true
    }

    @Test
    fun routeValidationCannotAuthorizeAStaleIdleOrMissingObserver() = runTest {
        val delegate = mockk<OrchardMigrationSdk>()
        val wallet = mockk<PersistableWalletProvider>()
        val endpoint = LightWalletEndpoint("previous.invalid", 443, true)
        val sdk = RoutedMigrationSdk(delegate, wallet, endpoint, 42L)
        val old = mockk<Synchronizer> { every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED) }
        val replacement = mockk<Synchronizer> { every { status } returns MutableStateFlow(Synchronizer.Status.SYNCING) }
        val observed = MutableStateFlow<Synchronizer?>(old)
        var actual: Synchronizer? = old
        val source = mockk<SynchronizerProvider> {
            every { synchronizer } returns observed
            every { matchesSynchronizerSnapshot(old) } answers { old === actual }
            every { matchesSynchronizerSnapshot(null) } answers { actual == null }
            every { matchesSynchronizerSnapshot(replacement) } answers { replacement === actual }
        }
        coEvery { wallet.onMigrationRoute<TransferAttemptOutcome>(endpoint, 42L, any()) } coAnswers {
            actual = replacement
            arg<suspend () -> TransferAttemptOutcome>(2).invoke()
        }
        val options = NetworkPrivacyOptions(useTor = true)
        for (snapshot in listOf(old, null, replacement)) {
            observed.value = snapshot
            val result = sdk.executeScheduled(options) { source.permitsMigrationCrossing({ null }, 60.seconds) }
            assertIs<TransferAttemptOutcome.NothingDue>(result)
        }
        coVerify(exactly = 0) { delegate.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun retryChecksTheGapAfterRouteValidation() = runTest {
        val delegate = mockk<OrchardMigrationSdk>()
        val wallet = mockk<PersistableWalletProvider>()
        val endpoint = LightWalletEndpoint("previous.invalid", 443, true)
        val sdk = RoutedMigrationSdk(delegate, wallet, endpoint, 42L)
        val status = MutableStateFlow(Synchronizer.Status.SYNCED)
        val engine = mockk<Synchronizer> { every { this@mockk.status } returns status }
        val permits = { provider(engine).permitsMigrationCrossing({ null }, 60.seconds) }
        var routes = 0
        coEvery { wallet.onMigrationRoute<TransferAttemptOutcome>(endpoint, 42L, any()) } coAnswers {
            if (++routes == 2) status.value = Synchronizer.Status.SYNCING
            arg<suspend () -> TransferAttemptOutcome>(2).invoke()
        }
        val options = NetworkPrivacyOptions(useTor = true)
        coEvery { delegate.executeNextPendingTransfer(options, true) } returns TransferAttemptOutcome.AwaitingProof(1L)
        assertIs<TransferAttemptOutcome.AwaitingProof>(sdk.executeScheduled(options, permits))
        assertIs<TransferAttemptOutcome.NothingDue>(sdk.executeScheduled(options, permits))
        coVerify(exactly = 1) { delegate.executeNextPendingTransfer(options, true) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun delayedCompletionHookCannotShortenTheGapAfterAnObservedSync() = runTest {
        val state = MutableStateFlow(Synchronizer.Status.SYNCING)
        val engine = mockk<CloseableSynchronizer> { every { status } returns state }
        val activity = mockk<LastNetworkActivityStorageProvider>()
        var last: Instant? = null
        coEvery { activity.stampNow() } coAnswers { last = Instant.ofEpochSecond(testScheduler.currentTime / 1000) }
        assertFalse(engine.observeMigrationIdle(activity))
        launch {
            delay(1000)
            state.value = Synchronizer.Status.SYNCED
        }
        assertTrue(engine.observeMigrationIdle(activity))
        assertFalse(provider(engine).permitsMigrationCrossing({ last }, 60.seconds, 62))
        assertTrue(provider(engine).permitsMigrationCrossing({ last }, 60.seconds, 63))
    }

    @Test
    fun crossingRequiresTheFullGapAndRefusesAnUnreadableLiveStatus() {
        val engine = mockk<Synchronizer> { every { status } returns flowOf(Synchronizer.Status.SYNCED) }
        val last = Instant.ofEpochSecond(100L)
        assertFalse(provider(engine).permitsMigrationCrossing({ last }, 60.seconds, 160))
        every { engine.status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
        assertFalse(provider(engine).permitsMigrationCrossing({ last }, 60.seconds, 159))
        assertTrue(provider(engine).permitsMigrationCrossing({ last }, 60.seconds, 160))
        assertFalse(provider(null).permitsMigrationCrossing({ last }, 60.seconds, 159))
        assertTrue(provider(null).permitsMigrationCrossing({ last }, 60.seconds, 160))
    }
}
