package co.electriccoin.zcash.ui.common.usecase

import android.app.Application
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.ServerValidation
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletServerSelection
import co.electriccoin.zcash.ui.common.provider.WalletServerSelectionProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.design.R as DesignR

/**
 * Persisting the user's server selection (MOB-1144): a manual selection is validated before it is
 * stored (invalid/running validation aborts without persisting); a valid manual selection stores the
 * flag as manual and pins the endpoint; automatic stores the flag as automatic and the chosen
 * fastest endpoint.
 */
class PersistServerSelectionUseCaseTest {
    private val endpoint = LightWalletEndpoint(host = "manual.example.com", port = 443, isSecure = true)
    private val fastest = LightWalletEndpoint(host = "fastest.example.com", port = 443, isSecure = true)
    private val retired = LightWalletEndpoint(host = "RETIRED.example.", port = 443, isSecure = true)

    private val synchronizer = mockk<Synchronizer>()
    private val coordinatorEngine = MutableStateFlow<Synchronizer?>(synchronizer)
    private val synchronizerProvider = mockk<SynchronizerProvider>()
    private val storage = mockk<WalletServerSelectionProvider> {
        every { writeVersion } returns 12L
        coEvery { getServerSelection() } returns WalletServerSelection(fastest, true)
        coEvery { storeServerSelection(any(), 12L, null, any(), any()) } coAnswers {
            arg<() -> Boolean>(3).invoke().also { committed ->
                if (committed) arg<() -> Unit>(4).invoke()
            }
        }
    }
    private val getAutomaticEndpoint = mockk<GetAutomaticEndpointUseCase>()
    private val transport = WalletTransportAccess()
    private val useCase =
        PersistServerSelectionUseCase(
            application = mockk<Application> {
                every { getString(DesignR.string.choose_server_retired) } returns "This server has been retired."
            },
            walletServerSelectionProvider = storage,
            synchronizerProvider = synchronizerProvider,
            getAutomaticEndpoint = getAutomaticEndpoint,
            walletTransport = transport,
            lightWalletEndpointProvider = mockk<LightWalletEndpointProvider> {
                every { getDecommissionedHosts() } returns setOf("retired.example")
                every { getDefaultEndpoint() } returns fastest
            },
        )

    @BeforeTest
    fun setUp() {
        coEvery { synchronizerProvider.getSynchronizer() } returns synchronizer
        every { synchronizerProvider.synchronizer } returns MutableStateFlow(synchronizer)
        every { synchronizerProvider.coordinatorEngine } answers { coordinatorEngine.value }
        every { synchronizerProvider.isCurrentEngine(synchronizer) } returns true
    }

    @Test
    fun manualValidationReturnsBusyWithNoCurrentEngine() = runTest {
        every { synchronizerProvider.synchronizer } returns MutableStateFlow(null)
        assertFailsWith<ServerSelectionWalletBusyException> { useCase.persistManual(endpoint) }
        coVerify(exactly = 0) { synchronizerProvider.getSynchronizer() }
        coVerify(exactly = 0) { storage.storeServerSelection(any(), any(), any(), any(), any()) }
    }

    @Test
    fun manualValidEndpointPersistsManualSelection() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns ServerValidation.Valid

            useCase.persistManual(endpoint)

            coVerify(exactly = 1) {
                storage.storeServerSelection(WalletServerSelection(endpoint, false), 12L, null, any(), any())
            }
        }

    @Test
    fun manualInvalidEndpointThrowsWithReasonAndDoesNotPersist() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns
                ServerValidation.InValid(IllegalArgumentException("bad host"))

            val exception = assertFailsWith<PersistEndpointException> { useCase.persistManual(endpoint) }

            assertEquals("bad host", exception.message)
            coVerify(exactly = 0) { storage.storeServerSelection(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aRetiredHostCannotBeSavedManuallyOrPickedByAutomaticFallback() = runTest {
        val exception = assertFailsWith<PersistEndpointException> { useCase.persistManual(retired) }
        assertEquals("This server has been retired.", exception.message)
        coVerify(exactly = 0) { synchronizer.validateServerEndpoint(any(), retired) }
        coVerify(exactly = 0) { storage.storeServerSelection(any(), any(), any(), any(), any()) }

        coEvery { getAutomaticEndpoint() } returns retired
        useCase.persistAutomatic()
        coVerify(exactly = 1) {
            storage.storeServerSelection(WalletServerSelection(fastest, true), 12L, null, any(), any())
        }
    }

    @Test
    fun choosingTheProjectedDefaultDoesNotRetireTheExistingEngine() = runTest {
        coEvery { storage.getServerSelection() } returns WalletServerSelection(retired, false)
        coEvery { getAutomaticEndpoint() } returns fastest

        useCase.persistAutomatic()

        coVerify(exactly = 1) {
            storage.storeServerSelection(WalletServerSelection(fastest, true), 12L, null, any(), any())
        }
        assertFalse(transport.isRetired(synchronizer))
    }

    @Test
    fun manualWhileValidationRunningThrowsAndDoesNotPersist() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns ServerValidation.Running

            assertFailsWith<PersistEndpointException> { useCase.persistManual(endpoint) }

            coVerify(exactly = 0) { storage.storeServerSelection(any(), any(), any(), any(), any()) }
        }

    @Test
    fun automaticPersistsAutomaticFlagAndChosenEndpoint() =
        runTest {
            coEvery { getAutomaticEndpoint() } returns fastest

            useCase.persistAutomatic()

            coVerify(exactly = 1) {
                storage.storeServerSelection(WalletServerSelection(fastest, true), 12L, null, any(), any())
            }
        }
    @Test
    fun refusedWalletWriteIsASaveFailure() = runTest {
        coEvery { getAutomaticEndpoint() } returns fastest
        coEvery { storage.storeServerSelection(any(), 12L, null, any(), any()) } returns false

        assertFailsWith<IOException> { useCase.persistAutomatic() }
    }

    @Test
    fun serverChangeWaitsForAnAdmittedWalletOperationAndRetiresTheOldSyncAfterCommit() = runTest {
        coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns ServerValidation.Valid
        val reached = CompletableDeferred<Unit>()
        val drain = CompletableDeferred<Unit>()
        val pending = launch {
            transport.whileOperating {
                reached.complete(Unit)
                drain.await()
            }
        }
        reached.await()
        assertFailsWith<ServerSelectionWalletBusyException> { useCase.persistManual(endpoint) }
        assertFalse(transport.isRetired(synchronizer))
        coVerify(exactly = 0) { storage.storeServerSelection(any(), any(), any(), any(), any()) }

        drain.complete(Unit)
        pending.join()
        useCase.persistManual(endpoint)

        assertTrue(transport.isRetired(synchronizer))
        coVerify(exactly = 1) {
            storage.storeServerSelection(WalletServerSelection(endpoint, false), 12L, null, any(), any())
        }
    }

    @Test
    fun savingOnlyTheSelectionModeKeepsTheCurrentSynchronizer() = runTest {
        coEvery { synchronizer.validateServerEndpoint(any(), fastest) } returns ServerValidation.Valid

        useCase.persistManual(fastest)

        coVerify(exactly = 1) {
            storage.storeServerSelection(WalletServerSelection(fastest, false), 12L, null, any(), any())
        }
        assertFalse(transport.isRetired(synchronizer))
    }

    @Test
    fun endpointCommitRetiresTheCoordinatorEngineEvenBeforeTheDecoratedFlowUpdates() = runTest {
        val replacement = mockk<Synchronizer>()
        coEvery { getAutomaticEndpoint() } returns endpoint
        coEvery { storage.storeServerSelection(any(), 12L, null, any(), any()) } coAnswers {
            coordinatorEngine.value = replacement
            assertTrue(arg<() -> Boolean>(3).invoke())
            arg<() -> Unit>(4).invoke()
            true
        }

        useCase.persistAutomatic()

        assertTrue(transport.isRetired(replacement))
        assertFalse(transport.isRetired(synchronizer))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun anOlderDecoratedEngineCannotStandInForTheRetiredCoordinatorEngine() = runTest {
        val decorated = MutableStateFlow<Synchronizer?>(synchronizer)
        every { synchronizerProvider.synchronizer } returns decorated
        every { synchronizerProvider.isCurrentEngine(any()) } answers {
            firstArg<Synchronizer>() === coordinatorEngine.value
        }
        val retired = mockk<Synchronizer>()
        coordinatorEngine.value = retired
        coEvery { getAutomaticEndpoint() } returns endpoint
        useCase.persistAutomatic()

        val waiting = async { transport.current(synchronizerProvider) }
        runCurrent()
        assertFalse(waiting.isCompleted)
        assertTrue(transport.isRetired(retired))

        val replacement = mockk<Synchronizer>()
        coordinatorEngine.value = replacement
        decorated.value = replacement
        assertEquals(replacement, waiting.await())
    }

    @Test
    fun nativeServerValidationKeepsTheCurrentTransportUntilItReturns() = runTest {
        val validating = CompletableDeferred<Unit>()
        val validation = CompletableDeferred<ServerValidation>()
        coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } coAnswers {
            validating.complete(Unit)
            validation.await()
        }

        val save = launch { useCase.persistManual(endpoint) }
        validating.await()
        assertNull(transport.ifIdleSwitch { true })
        validation.complete(ServerValidation.Valid)
        save.join()

        assertTrue(transport.isRetired(synchronizer))
    }

    @Test
    fun consecutiveEndpointChangesWaitForThePreviousReplacement() = runTest {
        val active = MutableStateFlow<Synchronizer?>(synchronizer)
        every { synchronizerProvider.synchronizer } returns active
        every { synchronizerProvider.coordinatorEngine } answers { active.value }
        coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns ServerValidation.Valid
        coEvery { getAutomaticEndpoint() } returns fastest
        useCase.persistManual(endpoint)
        coEvery { storage.getServerSelection() } returns WalletServerSelection(endpoint, false)

        assertFailsWith<ServerSelectionWalletBusyException> { useCase.persistAutomatic() }
        active.value = null
        assertFailsWith<ServerSelectionWalletBusyException> { useCase.persistAutomatic() }
        coVerify(exactly = 0) {
            storage.storeServerSelection(WalletServerSelection(fastest, true), 12L, null, any(), any())
        }

        val replacement = mockk<Synchronizer>()
        active.value = replacement
        useCase.persistAutomatic()
        assertTrue(transport.isRetired(replacement))
    }
}
