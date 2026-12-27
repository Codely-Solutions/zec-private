package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.AccountBalance
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.provider.IsServerSelectionAutomaticProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * Repository-level resolution of Automatic vs Manual server selection (MOB-1144), including the
 * migration rule: a null preference (wallets from before the setting existed) is Manual only when the
 * wallet points at a custom, non-bundled endpoint, and Automatic otherwise.
 *
 * Also covers the app-side half of the server switch hysteresis (MOB-1832): the guards and the arguments
 * handed to the SDK's `evaluateServerSwitch`, which owns the thresholds themselves, plus the resilience of
 * the foreground lane itself.
 *
 * Note: `init()` launches the lane on an internal `Dispatchers.IO` scope, so the tests drive
 * `observeSwitchCandidates` - the lane `init()` launches - on the test scope instead. Wiring `init()` to
 * the real foreground signal is exercised by the `ChooseServerSelectionTest` instrumentation test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutomaticServerRepositoryTest {
    private val default = endpoint("zec.rocks")
    private val known = listOf(default, endpoint("na.zec.rocks"))

    private val flags = MutableStateFlow<Boolean?>(null)
    private val isAutomaticProvider = mockk<IsServerSelectionAutomaticProvider>(relaxed = true) {
        every { observe() } returns flags
    }
    private val persistedWallet = MutableStateFlow<PersistableWallet?>(null)
    private val persistableWalletProvider =
        mockk<PersistableWalletProvider>(relaxed = true) { every { persistableWallet } returns persistedWallet }
    private val lightWalletEndpointProvider =
        mockk<LightWalletEndpointProvider>(relaxed = true) { every { getEndpoints() } returns known }
    private val localBalances = MutableStateFlow<Map<AccountUuid, AccountBalance>?>(null)
    private val synchronizer = mockk<Synchronizer>(relaxed = true) { every { walletBalances } returns localBalances }
    private val synchronizerProvider =
        mockk<SynchronizerProvider>(relaxed = true).also {
            coEvery { it.getSynchronizerOrNull() } returns synchronizer
            every { it.synchronizer } returns MutableStateFlow<Synchronizer?>(synchronizer)
            every { it.isCurrentSynchronizer(synchronizer) } returns true
        }

    /**
     * A relaxed mock hands back a non-null value for `.value`, which the repository would read as
     * "a transaction is in flight", so both proposal repositories are stubbed with explicit empty state.
     */
    private val zashiProposalRepository =
        mockk<ZashiProposalRepository>(relaxed = true) {
            every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(null)
            every { submitState } returns MutableStateFlow<SubmitProposalState?>(null)
        }
    private val keystoneProposalRepository =
        mockk<KeystoneProposalRepository>(relaxed = true) {
            every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(null)
            every { submitState } returns MutableStateFlow<SubmitProposalState?>(null)
        }

    private val ledgerProposalPipeline =
        mockk<LedgerProposalPipeline>(relaxed = true) {
            every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(null)
            every { submitState } returns MutableStateFlow<SubmitProposalState?>(null)
        }

    private val walletRepository = mockk<WalletRepository>(relaxed = true)

    private val timeSource = TestTimeSource()

    private val repository =
        AutomaticServerRepositoryImpl(
            walletRepository = walletRepository,
            zashiProposalRepository = zashiProposalRepository,
            keystoneProposalRepository = keystoneProposalRepository,
            ledgerProposalPipeline = ledgerProposalPipeline,
            applicationStateProvider = mockk(relaxed = true),
            synchronizerProvider = synchronizerProvider,
            persistableWalletProvider = persistableWalletProvider,
            lightWalletEndpointProvider = lightWalletEndpointProvider,
            isServerSelectionAutomaticProvider = isAutomaticProvider,
            evaluationInterval = EvaluationInterval(MINIMUM_EVALUATION_INTERVAL, timeSource)
        )

    @Test
    fun staleAutomaticFlagCannotReplaceRelayOrTriggerCustomServerMigration() =
        runTest {
            val saved = wallet(endpoint("ohttp.zec-private.invalid"))
            persistedWallet.value = saved
            flags.value = true
            coEvery { isAutomaticProvider.get() } returns true
            coEvery { persistableWalletProvider.getPersistableWallet() } returns saved
            assertNull(repository.evaluateServerSwitch())
            coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
            assertEquals(false, repository.isServerAutomatic.first())
            assertEquals(false, repository.isServerAutomatic())
            assertEquals(false, repository.isServerCustom())
        }

    @Test
    fun explicitAutomaticPreferenceIsAutomatic() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            assertEquals(true, repository.isServerAutomatic())
        }

    @Test
    fun explicitManualPreferenceIsManual() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns false
            assertEquals(false, repository.isServerAutomatic())
        }

    @Test
    fun nullPreferenceWithCustomEndpointIsManual() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns null
            coEvery { persistableWalletProvider.getPersistableWallet() } returns
                wallet(endpoint("custom.example.com"))

            assertEquals(false, repository.isServerAutomatic())
        }

    @Test
    fun nullPreferenceWithBundledEndpointIsAutomatic() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns null
            coEvery { persistableWalletProvider.getPersistableWallet() } returns wallet(known.last())

            assertEquals(true, repository.isServerAutomatic())
        }

    @Test
    fun nullPreferenceWithoutWalletIsAutomatic() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns null
            coEvery { persistableWalletProvider.getPersistableWallet() } returns null

            assertEquals(true, repository.isServerAutomatic())
        }

    @Test
    fun automaticIsNeverCustom() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            assertEquals(false, repository.isServerCustom())
        }

    @Test
    fun manualWithBundledEndpointIsNotCustom() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns false
            coEvery { persistableWalletProvider.getPersistableWallet() } returns wallet(known.last())

            assertEquals(false, repository.isServerCustom())
        }

    @Test
    fun manualWithNonBundledEndpointIsCustom() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns false
            coEvery { persistableWalletProvider.getPersistableWallet() } returns
                wallet(endpoint("custom.example.com"))

            assertEquals(true, repository.isServerCustom())
        }

    @Test
    fun manualWithoutWalletIsNotCustom() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns false
            coEvery { persistableWalletProvider.getPersistableWallet() } returns null

            assertEquals(false, repository.isServerCustom())
        }

    @Test
    fun aManualChoiceDuringStartupPreventsProbesAndLeavesTheNextAutomaticCheckAvailable() = runTest {
        stubSwitchDecision(balances = emptyMap())
        var automatic = true
        coEvery { isAutomaticProvider.get() } answers { automatic }
        coEvery { synchronizerProvider.getSynchronizerOrNull() } coAnswers {
            automatic = false
            synchronizer
        }
        val edges = MutableSharedFlow<Unit>()
        repository.observeSwitchCandidates(edges).launchIn(backgroundScope)
        runCurrent()
        edges.emit(Unit)
        runCurrent()
        coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }

        automatic = true
        coEvery { synchronizerProvider.getSynchronizerOrNull() } returns synchronizer
        edges.emit(Unit)
        runCurrent()
        coVerify(exactly = 1) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
    }

    @Test
    fun aRetiredEngineCannotBenchmarkBundledEndpoints() = runTest {
        stubSwitchDecision(balances = emptyMap())
        every { synchronizerProvider.isCurrentSynchronizer(synchronizer) } returns false
        assertNull(repository.evaluateServerSwitch())
        coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
    }

    @Test
    fun manualSelectionSkipsTheSdkBenchmark() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns false

            assertNull(repository.evaluateServerSwitch())
            coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        }

    @Test
    fun inTransactionStateSkipsTheSdkBenchmark() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            every { zashiProposalRepository.submitState } returns MutableStateFlow(SubmitProposalState.Submitting)

            assertNull(repository.evaluateServerSwitch())
            coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        }

    @Test
    fun onlyFinishingTheCurrentPaymentResumesServerEvaluation() = runTest {
        val software = ZashiProposalRepositoryImpl(mockk(), mockk(), mockk())
        val previous = mockk<TransactionProposal>()
        val current = mockk<TransactionProposal>()
        software.transactionProposal.value = current
        software.submitState.value = SubmitProposalState.Result(mockk())
        every { zashiProposalRepository.transactionProposal } returns software.transactionProposal
        every { zashiProposalRepository.submitState } returns software.submitState
        coEvery { isAutomaticProvider.get() } returns true
        coEvery { persistableWalletProvider.getPersistableWallet() } returns wallet(known.first())
        coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns null

        software.clear(previous)
        repository.evaluateServerSwitch()
        coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        software.clear(current)
        repository.evaluateServerSwitch()
        coVerify(exactly = 1) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
    }

    @Test
    fun aPendingLedgerProposalSkipsTheSdkBenchmark() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            every { ledgerProposalPipeline.transactionProposal } returns
                MutableStateFlow<TransactionProposal?>(mockk<TransactionProposal>())

            assertNull(repository.evaluateServerSwitch())
            coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        }

    @Test
    fun aPendingLedgerSubmitStateSkipsTheSdkBenchmark() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            every { ledgerProposalPipeline.submitState } returns MutableStateFlow(SubmitProposalState.Submitting)

            assertNull(repository.evaluateServerSwitch())
            coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        }

    @Test
    fun sdkDecisionToStayIsPassedThrough() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            coEvery { persistableWalletProvider.getPersistableWallet() } returns wallet(known.first())
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns null

            assertNull(repository.evaluateServerSwitch())
        }

    @Test
    fun sdkDecisionToSwitchIsPassedThrough() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            coEvery { persistableWalletProvider.getPersistableWallet() } returns wallet(known.first())
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns known.last()

            assertEquals(known.last(), repository.evaluateServerSwitch())
        }

    @Test
    fun sdkIsCalledWithTheCurrentEndpointAndEveryKnownCandidate() =
        runTest {
            coEvery { isAutomaticProvider.get() } returns true
            coEvery { persistableWalletProvider.getPersistableWallet() } returns wallet(known.first())
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns null

            repository.evaluateServerSwitch()

            coVerify(exactly = 1) {
                synchronizer.evaluateServerSwitch(
                    current = known.first(),
                    candidates = known,
                    fetchThreshold = 5.seconds,
                    blocksToFetch = 1
                )
            }
        }

    /**
     * The wait is bounded, so this only pins that a snapshot which has not arrived yet still holds the
     * switch back - [switchIsAppliedAnywayWhenTheLocalBalanceSnapshotNeverArrives] pins the other end.
     */
    @Test
    fun switchCandidateWaitsForTheLocalBalanceSnapshot() =
        runTest {
            stubSwitchDecision(balances = null)

            assertNull(withTimeoutOrNull(1.seconds) { repository.resolveSwitchCandidate() })
        }

    @Test
    fun switchCandidateIsReleasedByTheLocalBalanceSnapshot() =
        runTest {
            stubSwitchDecision(balances = emptyMap())

            assertEquals(known.last(), repository.resolveSwitchCandidate())
        }

    @Test
    fun switchIsAppliedAnywayWhenTheLocalBalanceSnapshotNeverArrives() =
        runTest {
            stubSwitchDecision(balances = null)

            assertEquals(known.last(), repository.resolveSwitchCandidate())
        }

    @Test
    fun shieldingPreventsBenchmarkAndDeclinesAnOutstandingDecision() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            var shielding = true
            every { zashiProposalRepository.isShielding } answers { shielding }
            assertNull(repository.evaluateServerSwitch())
            coVerify(exactly = 0) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }

            shielding = false
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } coAnswers {
                shielding = true
                known.last()
            }
            val foregroundEdges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()
            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 1) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
            coVerify(exactly = 0) { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) }
            coVerify(exactly = 0) { synchronizer.confirmServerSwitch(any()) }
        }

    @Test
    fun ledgerPreparationDeclinesAnOutstandingSwitch() = checkHardwareShield(ledger = true)

    @Test
    fun keystonePreparationDeclinesAnOutstandingSwitch() = checkHardwareShield(ledger = false)

    private fun checkHardwareShield(ledger: Boolean) = runTest {
        stubSwitchDecision(balances = emptyMap())
        val payments = HardwarePaymentApprovals(backgroundScope, mockk(), slot = MutableStateFlow(null))
        if (ledger) {
            every { ledgerProposalPipeline.hardwarePayments } returns payments
        } else {
            every { keystoneProposalRepository.hardwarePayments } returns payments
        }
        val candidate = kotlinx.coroutines.CompletableDeferred<LightWalletEndpoint>()
        coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } coAnswers { candidate.await() }
        val edges = MutableSharedFlow<Unit>()
        repository.observeSwitchCandidates(edges).launchIn(backgroundScope)
        runCurrent()
        edges.emit(Unit)
        runCurrent()
        coVerify(exactly = 1) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        val preparing = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            payments.shielding.run { awaitCancellation() }
        }
        assertEquals(true, payments.shielding.isBusy)
        candidate.complete(known.last())
        runCurrent()
        coVerify(exactly = 0) { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) }
        coVerify(exactly = 0) { synchronizer.confirmServerSwitch(any()) }
        preparing.cancelAndJoin()
        assertEquals(false, payments.shielding.isBusy)
    }

    @Test
    fun anAppliedSwitchIsConfirmedToTheSdk() =
        runTest {
            stubSwitchDecision(balances = emptyMap())

            val foregroundEdges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()

            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 1) { walletRepository.switchWalletEndpoint(any(), any(), known.last(), any()) }
            coVerify(exactly = 1) { synchronizer.confirmServerSwitch(known.last()) }
        }

    @Test
    fun switchRechecksShieldingAtPreferenceCommit() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            var shielding = false
            every { zashiProposalRepository.isShielding } answers { shielding }
            coEvery { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) } coAnswers {
                shielding = true
                lastArg<() -> Boolean>().invoke()
            }
            val edges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(edges).launchIn(backgroundScope)
            runCurrent()
            edges.emit(Unit)
            runCurrent()
            assertEquals(true, shielding)
            coVerify(exactly = 0) { synchronizer.confirmServerSwitch(any()) }
        }

    @Test
    fun rejectedWriteUsesOriginalGenerationAndPreservesSdkFailureHistory() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            val original = requireNotNull(persistedWallet.value)
            var version = 7L
            every { persistableWalletProvider.writeVersion } answers { version }
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } coAnswers {
                version++
                known.last()
            }
            coEvery { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) } returns false

            val edges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(edges).launchIn(backgroundScope)
            runCurrent()
            edges.emit(Unit)
            runCurrent()

            coVerify(exactly = 1) { walletRepository.switchWalletEndpoint(original, 7L, known.last(), any()) }
            coVerify(exactly = 0) { synchronizer.confirmServerSwitch(any()) }
        }

    @Test
    fun aDeclinedSwitchIsNotConfirmedToTheSdk() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns
                endpoint("no.longer.offered")

            val foregroundEdges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()

            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 0) { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) }
            coVerify(exactly = 0) { synchronizer.confirmServerSwitch(any()) }
        }

    @Test
    fun aCancelledEvaluationAppliesNothing() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            coEvery {
                synchronizer.evaluateServerSwitch(any(), any(), any(), any())
            } coAnswers { awaitCancellation() }

            val foregroundEdges = MutableSharedFlow<Unit>()
            val lane = repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()

            foregroundEdges.emit(Unit)
            runCurrent()
            lane.cancelAndJoin()

            coVerify(exactly = 0) { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) }
            coVerify(exactly = 0) { synchronizer.confirmServerSwitch(any()) }
        }

    @Test
    fun aFailedEvaluationStillCountsAgainstTheEvaluationInterval() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } throws
                IllegalStateException("benchmark failed")

            val foregroundEdges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()

            foregroundEdges.emit(Unit)
            runCurrent()
            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 1) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        }

    @Test
    fun theLaneSurvivesAFailedEvaluationAndKeepsServingTheNextEdge() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } throws
                IllegalStateException("benchmark failed")

            val foregroundEdges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()

            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 0) { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) }

            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns known.last()
            timeSource += MINIMUM_EVALUATION_INTERVAL
            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 1) { walletRepository.switchWalletEndpoint(any(), any(), known.last(), any()) }
        }

    @Test
    fun theLaneSurvivesAFailureToApplyTheSwitch() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            coEvery { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) } throws
                IllegalStateException("prefs failed")

            val foregroundEdges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()

            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 1) { walletRepository.switchWalletEndpoint(any(), any(), known.last(), any()) }
        }

    @Test
    fun aSecondForegroundEdgeInsideTheEvaluationIntervalIsNotEvaluated() =
        runTest {
            stubSwitchDecision(balances = emptyMap())
            coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns null

            val foregroundEdges = MutableSharedFlow<Unit>()
            repository.observeSwitchCandidates(foregroundEdges).launchIn(backgroundScope)
            runCurrent()

            foregroundEdges.emit(Unit)
            runCurrent()
            foregroundEdges.emit(Unit)
            runCurrent()

            coVerify(exactly = 1) { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) }
        }

    private fun stubSwitchDecision(balances: Map<AccountUuid, AccountBalance>?) {
        val wallet = wallet(known.first())
        coEvery { walletRepository.switchWalletEndpoint(any(), any(), any(), any()) } returns true
        coEvery { isAutomaticProvider.get() } returns true
        coEvery { persistableWalletProvider.getPersistableWallet() } returns wallet
        persistedWallet.value = wallet
        localBalances.value = balances
        coEvery { synchronizer.evaluateServerSwitch(any(), any(), any(), any()) } returns known.last()
    }

    private fun wallet(walletEndpoint: LightWalletEndpoint) =
        mockk<PersistableWallet> { every { endpoint } returns walletEndpoint }

    private fun endpoint(host: String) =
        LightWalletEndpoint(
            host = host,
            port = 443,
            isSecure = true
        )
}
