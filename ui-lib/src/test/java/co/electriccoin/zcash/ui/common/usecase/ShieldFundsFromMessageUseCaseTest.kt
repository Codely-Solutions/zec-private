package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSourceImpl
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ShieldFundsFromMessageUseCaseTest {
    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun unreadableOptOutOffersTheExplainerWithoutConfirmingAShield() = runTest {
        val account = EditAccountFixtures.zodl()
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val home = ActiveNavigationEntry("home", null)
        observer.update(home)
        val preference = mockk<ShieldFundsInfoProvider> {
            coEvery { get() } throws IOException("unreadable fixture preference")
        }
        val access = mockk<WalletActionAccess> { coEvery { capture(account) } returns { true } }
        val shield = mockk<ShieldFundsUseCase>()
        try {
            ShieldFundsFromMessageUseCase(shield, router, preference, access).action(account, home.id).invoke()

            val offered = assertNotNull(router.pendingNavigation.commands.value[home.id])
            assertEquals(NavigationCommand.Forward(listOf(ShieldFundsInfo)), offered.buildCommand())
            coVerify(exactly = 0) { shield.confirm(any(), any(), any(), any(), any(), any()) }
        } finally {
            observer.close()
        }
    }

    @Test
    fun bannerBodyOffersOnlyTheExplainerWhileOptOutMayStillBeLoading() = runTest {
        val account = EditAccountFixtures.zodl()
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val home = ActiveNavigationEntry("home", null)
        observer.update(home)
        val preference = mockk<ShieldFundsInfoProvider> { coEvery { get() } returns false }
        val access = mockk<WalletActionAccess> { coEvery { capture(account) } returns { true } }
        val shield = mockk<ShieldFundsUseCase>()
        try {
            val useCase = ShieldFundsFromMessageUseCase(shield, router, preference, access)
            useCase.action(account, home.id, explainerOnly = true).invoke()

            val offered = assertNotNull(router.pendingNavigation.commands.value[home.id])
            assertEquals(NavigationCommand.Forward(listOf(ShieldFundsInfo)), offered.buildCommand())
            coVerify(exactly = 0) { preference.get() }
            coVerify(exactly = 0) { shield.confirm(any(), any(), any(), any(), any(), any()) }
        } finally {
            observer.close()
        }
    }

    @Test
    fun shieldExplainerCannotFollowAReplacedHomeVisitOrWalletGrant() = runTest {
        val account = EditAccountFixtures.zodl()
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val home = ActiveNavigationEntry("home", null)
        observer.update(home)
        val started = CompletableDeferred<Unit>()
        val releasePreference = CompletableDeferred<Unit>()
        val preference = mockk<ShieldFundsInfoProvider> {
            coEvery { get() } coAnswers {
                started.complete(Unit)
                releasePreference.await()
                true
            }
        }
        var allowed = true
        val access = mockk<WalletActionAccess> { coEvery { capture(account) } returns { allowed } }
        val useCase = ShieldFundsFromMessageUseCase(mockk(relaxed = true), router, preference, access)
        val click = useCase.action(account, home.id)
        val pending = async { click() }
        started.await()
        observer.update(ActiveNavigationEntry("account-list", null))
        observer.update(home)
        releasePreference.complete(Unit)
        pending.await()
        assertTrue(router.pendingNavigation.commands.value.isEmpty())

        click()
        val offered = assertNotNull(router.pendingNavigation.commands.value[home.id])
        assertEquals(NavigationCommand.Forward(listOf(ShieldFundsInfo)), offered.buildCommand())
        allowed = false
        assertFalse(offered.isStillAllowed())
        observer.close()
    }

    @Test
    fun homeWithoutAnExplainerRechecksTheVisitAfterSelectionAndAtTheSdkBoundary() = runTest {
        val account = EditAccountFixtures.zodl().copy(transparentBalance = Zatoshi(200_000))
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val home = ActiveNavigationEntry("home", null)
        observer.update(home)
        val selectionStarted = CompletableDeferred<Unit>()
        val releaseSelection = CompletableDeferred<Unit>()
        val sdkLookupStarted = CompletableDeferred<Unit>()
        val releaseSdkLookup = CompletableDeferred<Unit>()
        val firstProposalFinished = CompletableDeferred<Unit>()
        val submissionFinished = CompletableDeferred<Unit>()
        val synchronizer = mockk<Synchronizer> {
            coEvery { proposeShielding(any(), any(), any(), any()) } returns mockk()
        }
        val proposalSource = ProposalDataSourceImpl(
            synchronizerProvider = mockk {
                coEvery { getSynchronizer() } coAnswers {
                    sdkLookupStarted.complete(Unit)
                    releaseSdkLookup.await()
                    synchronizer
                }
            },
            lightWalletEndpointProvider = mockk(),
            walletServerSelectionProvider = mockk(),
        )
        val proposals = mockk<ZashiProposalRepository> {
            coEvery { createShieldProposal(any()) } coAnswers {
                try {
                    proposalSource.createShieldProposal(firstArg())
                } finally {
                    firstProposalFinished.complete(Unit)
                }
            }
            coEvery { submit(any<ShieldTransactionProposal>()) } coAnswers {
                submissionFinished.complete(Unit)
                SubmitResult.Success(listOf("fixture"))
            }
        }
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow<List<WalletAccount>?>(listOf(account))
            coEvery { confirmSelection(account) } coAnswers {
                selectionStarted.complete(Unit)
                releaseSelection.await()
                ConfirmedAccountSelection({ true }, { true })
            }
        }
        val shield = ShieldFundsUseCase(
            keystoneProposalRepository = mockk(),
            ledgerProposalPipeline = mockk(),
            ledgerNavigator = mockk(),
            zashiProposalRepository = proposals,
            navigationRouter = router,
            accountDataSource = accounts,
            navigateToError = mockk(),
            messageAvailabilityDataSource = mockk(relaxed = true),
            walletWriteAccess = WalletWriteAccess(),
            appAccessSession = AppAccessSession().apply { unlock() },
        )
        val preference = mockk<ShieldFundsInfoProvider> { coEvery { get() } returns false }
        val access = mockk<WalletActionAccess> { coEvery { capture(account) } returns { true } }
        val click = ShieldFundsFromMessageUseCase(shield, router, preference, access).action(account, home.id)

        click()
        selectionStarted.await()
        observer.update(ActiveNavigationEntry("account-list", null))
        observer.update(home)
        releaseSelection.complete(Unit)
        runCurrent()
        coVerify(exactly = 0) { proposals.createShieldProposal(any()) }

        click()
        sdkLookupStarted.await()
        observer.update(ActiveNavigationEntry("account-list", null))
        observer.update(home)
        releaseSdkLookup.complete(Unit)
        firstProposalFinished.await()
        runCurrent()
        coVerify(exactly = 0) { synchronizer.proposeShielding(any(), any(), any(), any()) }
        coVerify(exactly = 0) { proposals.submit(any<ShieldTransactionProposal>()) }
        assertTrue(router.pendingNavigation.commands.value.isEmpty())

        click()
        submissionFinished.await()
        runCurrent()
        coVerify(exactly = 1) { synchronizer.proposeShielding(account.sdkAccount, any(), any(), any()) }
        coVerify(exactly = 1) { proposals.submit(any<ShieldTransactionProposal>()) }
        observer.close()
    }
}
