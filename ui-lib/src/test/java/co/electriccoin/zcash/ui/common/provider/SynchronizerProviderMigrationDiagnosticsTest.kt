package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.lightwallet.client.model.ResponseException
import cash.z.ecc.android.sdk.WalletCoordinator
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.global.WalletMigrationSyncGate
import co.electriccoin.zcash.ui.common.migration.MigrationSyncedHook
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SynchronizerProviderMigrationDiagnosticsTest {
    @Test
    fun processorFailuresAndResolutionKeepTheCurrentEngineIdentity() = runTest {
        val engine = mockk<Synchronizer>(relaxed = true) {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCING)
        }
        var report: ((Throwable) -> Boolean)? = null
        var resolved: (() -> Unit)? = null
        every { engine.onProcessorErrorHandler = any() } answers { report = firstArg() }
        every { engine.onProcessorErrorResolved = any() } answers { resolved = firstArg() }
        val coordinator = mockk<WalletCoordinator> {
            every { synchronizer } returns MutableStateFlow<Synchronizer?>(engine)
            every { isSeedMismatch } returns MutableStateFlow(false)
            every { resetSynchronizer() } returns Unit
        }
        val provider = SynchronizerProviderImpl(
            coordinator, mockk(), lazyOf(mockk()), WalletMigrationSyncGate(), mockk(),
            WalletWriteAccess(), WalletTransportAccess(), backgroundScope,
        )
        backgroundScope.launch { provider.synchronizer.collect {} }
        runCurrent()

        val notify = checkNotNull(report)
        notify(IOException("Test failure"))
        val first = checkNotNull(provider.currentEngineFailure)
        assertSame(engine, first.engine)
        assertSame(engine, first.failure.origin?.get())

        notify(IOException("Test failure repeated"))
        runCurrent()
        val second = checkNotNull(provider.currentEngineFailure)
        assertSame(engine, second.engine)
        assertSame(engine, second.failure.origin?.get())
        assertNotSame(first.failure, second.failure)
        assertSame(first.episode, second.episode)
        assertFalse(provider.resetSynchronizerForFailure(first))
        assertSame(second, provider.currentEngineFailure)
        verify(exactly = 0) { coordinator.resetSynchronizer() }

        assertSame(second.failure, provider.error.value)
        checkNotNull(resolved)()
        assertNull(provider.currentEngineFailure)
        assertSame(second.failure, provider.error.value)
        runCurrent()
        assertNull(provider.error.value)
        notify(IOException("Independent failure"))
        val independent = checkNotNull(provider.currentEngineFailure)
        assertNotSame(first.episode, independent.episode)
        assertFalse(provider.resetSynchronizerForFailure(first))
        val retryable = mockk<ResponseException> { every { code } returns 503 }
        notify(retryable)
        val firstRetry = checkNotNull(provider.currentEngineFailure)
        assertNotSame(independent.episode, firstRetry.episode)
        notify(IOException("Different classification"))
        notify(retryable)
        val latestRetry = checkNotNull(provider.currentEngineFailure)
        assertNotSame(firstRetry.episode, latestRetry.episode)
        assertFalse(provider.resetSynchronizerForFailure(firstRetry))
        assertTrue(provider.resetSynchronizerForFailure(latestRetry))
        assertNull(provider.currentEngineFailure)
        verify(exactly = 1) { coordinator.resetSynchronizer() }
    }

    @Test
    fun admissionReadsTheCoordinatorBeforeTheDisplayProjectionCatchesUp() = runTest {
        val engine = mockk<Synchronizer>(relaxed = true)
        val replacement = mockk<Synchronizer>()
        val current = MutableStateFlow<Synchronizer?>(engine)
        val coordinator = mockk<WalletCoordinator> {
            every { synchronizer } returns current
            every { isSeedMismatch } returns MutableStateFlow(false)
            every { resetSynchronizer() } returns Unit
        }
        val provider = SynchronizerProviderImpl(
            coordinator, mockk(), lazyOf(mockk()), WalletMigrationSyncGate(), mockk(),
            WalletWriteAccess(), WalletTransportAccess(), backgroundScope,
        )
        assertSame(engine, provider.synchronizer.value)
        assertTrue(provider.isCurrentEngine(engine))

        current.value = null
        assertSame(engine, provider.synchronizer.value)
        assertFalse(provider.isCurrentEngine(engine))

        current.value = engine
        provider.resetSynchronizer()
        verify(exactly = 1) { coordinator.resetSynchronizer() }
        assertFalse(provider.isCurrentEngine(engine))
        current.value = replacement
        assertTrue(provider.isCurrentEngine(replacement))
    }

    @Test
    fun aNewSyncRemainsUnrecordedUntilItsWalletActivityIsStamped() = runTest {
        val status = MutableStateFlow(Synchronizer.Status.SYNCING)
        val tip = MutableStateFlow<BlockHeight?>(BlockHeight.new(100))
        val synchronizer = mockk<Synchronizer>(relaxed = true) {
            every { this@mockk.status } returns status
            every { networkHeight } returns tip
            every { fullyScannedHeight } returns MutableStateFlow(null)
        }
        val current = MutableStateFlow<Synchronizer?>(synchronizer)
        val coordinator = mockk<WalletCoordinator> {
            every { this@mockk.synchronizer } returns current
            every { isSeedMismatch } returns MutableStateFlow(false)
        }
        val runningStamp = CompletableDeferred<Unit>()
        val allowStamp = CompletableDeferred<Unit>()
        val handoff = CompletableDeferred<Unit>()
        val handedOffOwner = CompletableDeferred<() -> Boolean>()
        val finishReconciliation = CompletableDeferred<Unit>()
        val activity = mockk<LastNetworkActivityStorageProvider> {
            coEvery { stamp(any(), any()) } coAnswers {
                runningStamp.complete(Unit)
                allowStamp.await()
                secondArg<() -> Boolean>()()
            }
        }
        val hook = mockk<MigrationSyncedHook> {
            coEvery { onSynced(any()) } coAnswers {
                handedOffOwner.complete(firstArg())
                handoff.complete(Unit)
                finishReconciliation.await()
            }
        }
        val provider = SynchronizerProviderImpl(
            coordinator, mockk(), lazyOf(hook), WalletMigrationSyncGate(), activity,
            WalletWriteAccess(), WalletTransportAccess(), backgroundScope,
        )
        runCurrent()

        status.value = Synchronizer.Status.SYNCED
        runningStamp.await()
        assertFalse(provider.hasRecordedSync(synchronizer))
        allowStamp.complete(Unit)
        handoff.await()
        assertTrue(provider.hasRecordedSync(synchronizer))
        assertTrue(handedOffOwner.await()())

        status.value = Synchronizer.Status.SYNCING
        runCurrent()
        assertFalse(provider.hasRecordedSync(synchronizer))
        status.value = Synchronizer.Status.SYNCED
        runCurrent()
        assertTrue(provider.hasRecordedSync(synchronizer))

        status.value = Synchronizer.Status.SYNCING
        tip.value = BlockHeight.new(101)
        status.value = Synchronizer.Status.SYNCED
        assertFalse(provider.hasRecordedSync(synchronizer))
        runCurrent()
        assertTrue(provider.hasRecordedSync(synchronizer))
        current.value = null
        assertFalse(handedOffOwner.await()())
        finishReconciliation.complete(Unit)
    }

    @Test
    fun retiringTheEndpointDuringStampAdmissionDoesNotRecordOrReconcileItsSync() = runTest {
        val status = MutableStateFlow(Synchronizer.Status.SYNCING)
        val engine = mockk<Synchronizer>(relaxed = true) {
            every { this@mockk.status } returns status
            every { networkHeight } returns MutableStateFlow(BlockHeight.new(100))
            every { fullyScannedHeight } returns MutableStateFlow(null)
        }
        val coordinator = mockk<WalletCoordinator> {
            every { synchronizer } returns MutableStateFlow<Synchronizer?>(engine)
            every { isSeedMismatch } returns MutableStateFlow(false)
            every { resetSynchronizer() } returns Unit
        }
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val activity = mockk<LastNetworkActivityStorageProvider> {
            coEvery { stamp(any(), any()) } coAnswers {
                started.complete(Unit)
                finish.await()
                secondArg<() -> Boolean>()()
            }
        }
        val hook = mockk<MigrationSyncedHook>(relaxed = true)
        val transport = WalletTransportAccess()
        val provider = SynchronizerProviderImpl(
            coordinator, mockk(), lazyOf(hook), WalletMigrationSyncGate(), activity,
            WalletWriteAccess(), transport, backgroundScope,
        )
        runCurrent()
        status.value = Synchronizer.Status.SYNCED
        started.await()
        transport.retire(engine)
        finish.complete(Unit)
        runCurrent()

        assertTrue(provider.isCurrentEngine(engine))
        assertFalse(provider.hasRecordedSync(engine))
        coVerify(exactly = 0) { hook.onSynced(any()) }
    }

    @Test
    fun firstSyncWaitsForSetupAndSameRecordRecommitKeepsItsEngineCurrent() = runTest {
        val status = MutableStateFlow(Synchronizer.Status.SYNCED)
        val engine = mockk<Synchronizer>(relaxed = true) {
            every { this@mockk.status } returns status
            every { networkHeight } returns MutableStateFlow(BlockHeight.new(100))
            every { fullyScannedHeight } returns MutableStateFlow(null)
        }
        val rawEngine = MutableStateFlow<Synchronizer?>(null)
        val coordinator = mockk<WalletCoordinator> {
            every { synchronizer } returns rawEngine
            every { isSeedMismatch } returns MutableStateFlow(false)
        }
        val activity = mockk<LastNetworkActivityStorageProvider> {
            coEvery { stamp(any(), any()) } coAnswers { secondArg<() -> Boolean>()() }
        }
        val hook = mockk<MigrationSyncedHook>(relaxed = true)
        val wallet = WalletWriteAccess()
        wallet.beginReset()
        wallet.finishReset()
        val provider = SynchronizerProviderImpl(
            coordinator, mockk(), lazyOf(hook), WalletMigrationSyncGate(), activity,
            wallet, WalletTransportAccess(), backgroundScope,
        )
        runCurrent()
        val acceptStorage = CompletableDeferred<Unit>()
        val attach = launch {
            wallet.setupPublicationPending.first { it }
            wallet.setupPublicationPending.first { !it }
            rawEngine.value = engine
        }
        val store = launch {
            wallet.replaceWallet {
                acceptStorage.await()
            }
        }
        runCurrent()
        assertFalse(provider.hasRecordedSync(engine))
        coVerify(exactly = 0) { activity.stamp(any(), any()) }
        acceptStorage.complete(Unit)
        store.join()
        attach.join()
        runCurrent()
        assertTrue(provider.hasRecordedSync(engine))

        val generation = wallet.token()
        wallet.replaceWallet(advanceGeneration = false) { }
        assertEquals(generation, wallet.token())
        status.value = Synchronizer.Status.SYNCING
        runCurrent()
        status.value = Synchronizer.Status.SYNCED
        runCurrent()
        assertTrue(provider.hasRecordedSync(engine))
        coVerify(exactly = 2) { activity.stamp(any(), any()) }
        coVerify(exactly = 2) { hook.onSynced(any()) }
    }

    @Test
    fun syncedHookFailureKeepsRawDetailsPrivateAndNextSyncRetries() = runTest {
        val status = MutableStateFlow(Synchronizer.Status.SYNCING)
        val tip = MutableStateFlow<BlockHeight?>(BlockHeight.new(100))
        val synchronizer = mockk<Synchronizer>(relaxed = true) {
            every { this@mockk.status } returns status
            every { networkHeight } returns tip
            every { fullyScannedHeight } returns MutableStateFlow(null)
        }
        val coordinator = mockk<WalletCoordinator> {
            every { this@mockk.synchronizer } returns MutableStateFlow<Synchronizer?>(synchronizer)
            every { isSeedMismatch } returns MutableStateFlow(false)
        }
        val detail = "synthetic wallet database detail"
        val hook = mockk<MigrationSyncedHook> {
            coEvery { onSynced(any()) } throws IllegalStateException(detail)
        }
        ShadowLog.clear()
        val activity = mockk<LastNetworkActivityStorageProvider> {
            coEvery { stamp(any(), any()) } coAnswers { secondArg<() -> Boolean>()() }
        }
        SynchronizerProviderImpl(
            coordinator, mockk(), lazyOf(hook), WalletMigrationSyncGate(), activity,
            WalletWriteAccess(), WalletTransportAccess(), backgroundScope,
        )
        runCurrent()

        status.value = Synchronizer.Status.SYNCED
        runCurrent()
        coVerify(exactly = 1) { hook.onSynced(any()) }
        coVerifyOrder {
            activity.stamp(any(), any())
            hook.onSynced(any())
        }
        val logs = ShadowLog.getLogs()
        assertTrue(logs.any { "Migration sync hook failed (IllegalStateException)" in it.msg })
        assertTrue(logs.none { detail in it.msg || detail in it.throwable?.stackTraceToString().orEmpty() })

        coEvery { hook.onSynced(any()) } returns Unit
        status.value = Synchronizer.Status.SYNCING
        runCurrent()
        status.value = Synchronizer.Status.SYNCED
        runCurrent()
        coVerify(exactly = 2) { hook.onSynced(any()) }
        coVerify(exactly = 2) { activity.stamp(any(), any()) }
    }
}
