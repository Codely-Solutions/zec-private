package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.repository.MigrationLiveReadout
import co.electriccoin.zcash.ui.common.repository.MigrationReadoutObservation
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepositoryImpl
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ObserveMigrationLiveReadoutUseCaseTest {
    private fun readout(
        estimatedTip: Long = 100L,
        migrationState: MigrationState? = null,
    ): MigrationLiveReadout =
        MigrationLiveReadout(
            states = MigrationTransferStates(transfers = emptyList(), tipHeight = estimatedTip),
            estimatedTip = estimatedTip,
            estimatedSecondsPerBlock = 75L,
            migrationState = migrationState,
            hasOverdueTransfers = false,
        )

    @Test
    fun `a non-null cached value is emitted without ever calling the SDK fallback`() =
        runTest {
            val cached = readout(estimatedTip = 111L)
            val repository =
                mockk<MigrationTransferStateRepository> {
                    every { observe(any()) } returns MutableStateFlow(MigrationReadoutObservation(cached))
                }
            // Deliberately NOT stubbed (strict mock) — any call to it fails the test loudly
            // instead of silently degrading, making "the fallback was never invoked" airtight.
            val getOrchardMigrationSdk = mockk<GetOrchardMigrationSdkUseCase>()

            val useCase = ObserveMigrationLiveReadoutUseCase(repository, getOrchardMigrationSdk)

            val result = useCase("account-1").first()

            assertEquals(cached, result)
            coVerify(exactly = 0) { getOrchardMigrationSdk(any()) }
        }

    @Test
    fun `a null cached value falls back to one direct SDK read`() =
        runTest {
            // getMigrationStateUnreconciled() itself is non-null (only MigrationLiveReadout's own
            // field is nullable), so the fixture needs a real MigrationState value here.
            val fallback = readout(estimatedTip = 222L, migrationState = MigrationState.NotStarted)
            val repository =
                mockk<MigrationTransferStateRepository> {
                    every { observe(any()) } returns MutableStateFlow(MigrationReadoutObservation(null))
                }
            val sdk =
                mockk<OrchardMigrationSdk> {
                    coEvery { getMigrationTransferStates() } returns fallback.states
                    coEvery { estimatedChainTip() } returns fallback.estimatedTip
                    coEvery { estimatedSecondsPerBlock() } returns fallback.estimatedSecondsPerBlock
                    coEvery { getMigrationStateUnreconciled() } returns requireNotNull(fallback.migrationState)
                    every { nu7ActivationHeight } returns fallback.nu7ActivationHeight
                }
            val getOrchardMigrationSdk =
                mockk<GetOrchardMigrationSdkUseCase> {
                    coEvery { this@mockk("account-1") } returns sdk
                }

            val useCase = ObserveMigrationLiveReadoutUseCase(repository, getOrchardMigrationSdk)

            val result = useCase("account-1").first()

            assertEquals(fallback, result)
            coVerify(exactly = 0) { getOrchardMigrationSdk() }
            coVerify(exactly = 1) { getOrchardMigrationSdk("account-1") }
        }

    @Test
    fun `an SDK fallback failure emits null instead of propagating`() =
        runTest {
            val repository =
                mockk<MigrationTransferStateRepository> {
                    every { observe(any()) } returns MutableStateFlow(MigrationReadoutObservation(null))
                }
            val sdk =
                mockk<OrchardMigrationSdk> {
                    coEvery { getMigrationTransferStates() } throws IllegalStateException("database is locked")
                }
            val getOrchardMigrationSdk =
                mockk<GetOrchardMigrationSdkUseCase> {
                    coEvery { this@mockk("account-1") } returns sdk
                }

            val useCase = ObserveMigrationLiveReadoutUseCase(repository, getOrchardMigrationSdk)

            val result = useCase("account-1").first()

            assertNull(result, "a fallback SDK read that throws must yield null, mirroring runCatching { }.getOrNull()")
        }

    @Test
    fun `the ticker periodically reads the SDK while there is no published value`() = runTest {
        val repository = MigrationTransferStateRepositoryImpl()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val provider = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { this@mockk("account-1") } returns sdk
        }
        val useCase = ObserveMigrationLiveReadoutUseCase(repository, provider, StandardTestDispatcher(testScheduler))
        val job = backgroundScope.launch { useCase("account-1").collect {} }

        runCurrent()
        coVerify(exactly = 1) { sdk.getMigrationTransferStates() }
        advanceTimeBy(16.seconds)
        runCurrent()
        coVerify(exactly = 2) { sdk.getMigrationTransferStates() }
        job.cancel()
    }

    @Test
    fun `clearing an empty cache revokes an earlier native lookup`() = runTest {
        val owner = "account-1"
        val repository = MigrationTransferStateRepositoryImpl()
        val started = CompletableDeferred<Unit>()
        val oldStates = CompletableDeferred<MigrationTransferStates>()
        val stale = readout(estimatedTip = 111L, migrationState = MigrationState.NotStarted)
        val fresh = readout(estimatedTip = 222L, migrationState = MigrationState.NotStarted)
        val first = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } coAnswers {
                started.complete(Unit)
                withContext(NonCancellable) { oldStates.await() }
            }
        }
        val next = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } returns fresh.states
            coEvery { estimatedChainTip() } returns fresh.estimatedTip
        }
        val provider = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { this@mockk(owner) } returnsMany listOf(first, next)
        }
        val useCase = ObserveMigrationLiveReadoutUseCase(repository, provider, StandardTestDispatcher(testScheduler))
        val received = Channel<MigrationLiveReadout?>(Channel.UNLIMITED)
        val job = backgroundScope.launch { useCase(owner).collect { received.send(it) } }

        started.await()
        repository.clear(owner)
        runCurrent()
        oldStates.complete(requireNotNull(stale.states))
        runCurrent()

        assertEquals(222L, received.tryReceive().getOrThrow()?.states?.tipHeight)
        assertEquals(true, received.tryReceive().isFailure)
        job.cancel()
    }
}
