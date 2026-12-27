package co.electriccoin.zcash.ui.common.usecase

import android.app.Application
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.ServerValidation
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Persisting the user's server selection (MOB-1144): a manual selection is validated before it is
 * stored (invalid/running validation aborts without persisting); a valid manual selection stores the
 * flag as manual and pins the endpoint; automatic stores the flag as automatic and the chosen
 * fastest endpoint.
 */
class PersistServerSelectionUseCaseTest {
    private val endpoint = LightWalletEndpoint(host = "manual.example.com", port = 443, isSecure = true)
    private val fastest = LightWalletEndpoint(host = "fastest.example.com", port = 443, isSecure = true)

    private val synchronizer = mockk<Synchronizer>()
    private val synchronizerProvider = mockk<SynchronizerProvider>()
    private val walletRepository = mockk<WalletRepository>(relaxed = true)
    private val getAutomaticEndpoint = mockk<GetAutomaticEndpointUseCase>()
    private val useCase =
        PersistServerSelectionUseCase(
            application = mockk<Application>(),
            walletRepository = walletRepository,
            synchronizerProvider = synchronizerProvider,
            getAutomaticEndpoint = getAutomaticEndpoint
        )

    @BeforeTest
    fun setUp() {
        coEvery { synchronizerProvider.getSynchronizer() } returns synchronizer
        every { walletRepository.endpointVersion } returns 3L
        coEvery { walletRepository.updateWalletEndpoint(any(), any(), any()) } returns true
    }

    @Test
    fun diskFailureUsesTheServerErrorPathAndCancellationPropagates() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns ServerValidation.Valid
            coEvery { getAutomaticEndpoint() } returns fastest
            coEvery { walletRepository.updateWalletEndpoint(any(), any(), any()) } throws IOException("disk")
            assertFailsWith<PersistEndpointException> { useCase.persistManual(endpoint) }
            assertFailsWith<PersistEndpointException> { useCase.persistAutomatic() }

            coEvery { walletRepository.updateWalletEndpoint(any(), any(), any()) } throws CancellationException()
            assertFailsWith<CancellationException> { useCase.persistManual(endpoint) }
        }

    @Test
    fun staleValidationReportsRejectedSelectionWithoutRebinding() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } coAnswers {
                every { walletRepository.endpointVersion } returns 4L
                ServerValidation.Valid
            }
            coEvery { walletRepository.updateWalletEndpoint(endpoint, false, 3L) } returns false
            assertFailsWith<PersistEndpointException> { useCase.persistManual(endpoint) }
            coVerify(exactly = 1) { walletRepository.updateWalletEndpoint(endpoint, false, 3L) }
        }

    @Test
    fun manualValidEndpointPersistsManualSelection() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns ServerValidation.Valid

            useCase.persistManual(endpoint)

            coVerify(exactly = 1) { walletRepository.updateWalletEndpoint(endpoint, false, 3L) }
        }

    @Test
    fun manualInvalidEndpointHidesRawReasonAndDoesNotPersist() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns
                ServerValidation.InValid(IllegalArgumentException("bad host"))

            val exception = assertFailsWith<PersistEndpointException> { useCase.persistManual(endpoint) }

            assertEquals(null, exception.message)
            coVerify(exactly = 0) { walletRepository.updateWalletEndpoint(any(), any(), any()) }
        }

    @Test
    fun manualWhileValidationRunningThrowsAndDoesNotPersist() =
        runTest {
            coEvery { synchronizer.validateServerEndpoint(any(), endpoint) } returns ServerValidation.Running

            assertFailsWith<PersistEndpointException> { useCase.persistManual(endpoint) }

            coVerify(exactly = 0) { walletRepository.updateWalletEndpoint(any(), any(), any()) }
        }

    @Test
    fun unavailableEngineAndDiscoveryFailureLeaveTheSelectionUntouched() = runTest {
        coEvery { synchronizerProvider.getSynchronizer() } coAnswers { kotlinx.coroutines.awaitCancellation() }
        assertFailsWith<PersistEndpointException> { useCase.persistManual(endpoint) }
        coEvery { getAutomaticEndpoint() } throws IOException("private host")
        assertFailsWith<PersistEndpointException> { useCase.persistAutomatic() }
        coEvery { synchronizerProvider.getSynchronizer() } throws CancellationException()
        assertFailsWith<CancellationException> { useCase.persistManual(endpoint) }
        coVerify(exactly = 0) { walletRepository.updateWalletEndpoint(any(), any(), any()) }
    }

    @Test
    fun automaticPersistsAutomaticFlagAndChosenEndpoint() =
        runTest {
            coEvery { getAutomaticEndpoint() } returns fastest

            useCase.persistAutomatic()

            coVerify(exactly = 1) { walletRepository.updateWalletEndpoint(fastest, true, 3L) }
        }
}
