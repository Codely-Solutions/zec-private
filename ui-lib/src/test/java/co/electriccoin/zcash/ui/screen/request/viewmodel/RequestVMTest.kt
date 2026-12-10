package co.electriccoin.zcash.ui.screen.request.viewmodel

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures.PICKED
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321BuildUriUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.request.model.OnAmount
import co.electriccoin.zcash.ui.screen.request.model.RequestState
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.math.BigDecimal
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The memo stage of a ZEC request shows the account's icon: a view-only account's in its colour, a
 * hardware wallet's own drawable, and the ZEC icon for the Zodl account even once it has a colour.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RequestVMTest {
    private val allMetadata = MutableStateFlow<Map<AccountUuid, MetadataV3>>(emptyMap())

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun aViewOnlyAccountsMemoStageShowsItsColoredIcon() =
        runTest {
            allMetadata.value = mapOf(EditAccountFixtures.viewOnlyUuid to AccountIconFixtures.metadata(Color(PICKED)))

            assertEquals(AccountIconFixtures.viewOnlyIcon(Color(PICKED)), memoIcon(EditAccountFixtures.viewOnly()))
        }

    @Test
    fun aViewOnlyAccountWithoutAColorShowsTheDefaultCircle() =
        runTest {
            assertEquals(AccountIconFixtures.viewOnlyIcon(), memoIcon(EditAccountFixtures.viewOnly()))
        }

    @Test
    fun hardwareWalletsShowTheirOwnDrawable() =
        runTest {
            allMetadata.value = mapOf(EditAccountFixtures.hardwareUuid to AccountIconFixtures.metadata(Color(PICKED)))

            val hardwareWallets =
                listOf(EditAccountFixtures.keystone(isSelected = true), EditAccountFixtures.ledger(isSelected = true))

            hardwareWallets.forEach { account ->
                assertEquals(imageRes(account.icon), memoIcon(account))
            }
        }

    @Test
    fun theZodlAccountKeepsTheZecIconEvenWithAColor() =
        runTest {
            allMetadata.value = mapOf(EditAccountFixtures.zodlUuid to AccountIconFixtures.metadata(Color(PICKED)))

            assertEquals(imageRes(R.drawable.ic_zec_round_full), memoIcon(EditAccountFixtures.zodl()))
        }

    @Test
    fun aFinalizedQrKeepsItsOriginalAddressAcrossRotationAndRetiresOnOwnerChange() = runTest {
        val original = EditAccountFixtures.zodl().copy(unifiedAddress = "original-address")
        val rotated = original.copy(unifiedAddress = "rotated-address")
        val accounts = MutableStateFlow<WalletAccount?>(original)
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), any(), any()) } coAnswers {
                assertEquals("zcash:original-address", firstArg())
                assertTrue(arg<() -> Boolean>(5)())
                true
            }
        }
        val vm = startedRequest(original, share, accounts = accounts, encode = { "zcash:$it" })
        assertIs<RequestState.Memo>(vm.state.value).onDone()
        val old = assertIs<RequestState.QrCode>(vm.state.value)
        accounts.value = rotated
        val ready = assertIs<RequestState.QrCode>(vm.state.value)
        assertEquals(original.unifiedAddress, ready.walletAddress.address)
        ready.onQrCodeShare(mockk(), 1, ready.request.qrCodeState.requestUri)
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }

        accounts.value = EditAccountFixtures.keystone(isSelected = true)
        assertIs<RequestState.Amount>(vm.state.value)
        old.onQrCodeShare(mockk(), 1, old.request.qrCodeState.requestUri)
        accounts.value = original
        assertIs<RequestState.Amount>(vm.state.value)
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun aRequestWaitingForAnAddressCanReturnToThePreviousScreen() = runTest {
        val account = EditAccountFixtures.zodl()
        val accounts = MutableStateFlow<WalletAccount?>(account)
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = startedRequest(account, accounts = accounts, router = router)
        accounts.value = null

        assertIs<RequestState.Loading>(vm.state.value).onBack()

        verify(exactly = 1) { router.back() }
    }

    @Test
    fun aQueuedLoadingBackCannotLeaveWhenTheSameVisitHasAdvanced() = runTest {
        val account = EditAccountFixtures.zodl()
        val accounts = MutableStateFlow<WalletAccount?>(account)
        val origin = ActiveNavigationEntry("request", null)
        val navigationEntry = mockk<NavBackStackEntry> { every { id } returns origin.id }
        val command = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter> {
            every { activeEntry } returns MutableStateFlow<ActiveNavigationEntry?>(origin)
            every { custom(capture(command)) } returns Unit
        }
        val vm = startedRequest(account, accounts = accounts, router = router, sourceEntryId = origin.id)
        assertIs<RequestState.Memo>(vm.state.value).onBack()
        accounts.value = null
        val loading = assertIs<RequestState.Loading>(vm.state.value)
        loading.onBack()
        testScheduler.runCurrent()
        val pending = assertIs<NavigationCommand.ForEntry>(command.captured(navigationEntry))
        assertTrue(pending.isStillAllowed())
        assertEquals(NavigationCommand.Back, pending.buildCommand())

        accounts.value = account
        assertIs<RequestState.Amount>(vm.state.value).onAmount(OnAmount.Number(2))
        assertIs<RequestState.Amount>(vm.state.value).onDone()
        assertIs<RequestState.Memo>(vm.state.value)
        assertFalse(pending.isStillAllowed())
        assertNull(command.captured(navigationEntry))
        loading.onBack()
        testScheduler.runCurrent()
        verify(exactly = 1) { router.custom(any()) }
    }

    @Test
    fun loadingBackCannotCloseADifferentLoadingStateInTheSameStep() = runTest {
        val account = EditAccountFixtures.zodl()
        val accounts = MutableStateFlow<WalletAccount?>(account)
        val origin = ActiveNavigationEntry("request", null)
        val entry = mockk<NavBackStackEntry> { every { id } returns origin.id }
        val command = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter> {
            every { activeEntry } returns MutableStateFlow<ActiveNavigationEntry?>(origin)
            every { custom(capture(command)) } returns Unit
        }
        val vm = startedRequest(account, accounts = accounts, router = router, sourceEntryId = origin.id)
        assertIs<RequestState.Memo>(vm.state.value).onBack()

        accounts.value = null
        val first = assertIs<RequestState.Loading>(vm.state.value)
        first.onBack()
        testScheduler.runCurrent()
        val pending = assertIs<NavigationCommand.ForEntry>(command.captured(entry))
        assertTrue(pending.isStillAllowed())

        accounts.value = account
        assertIs<RequestState.Amount>(vm.state.value)
        accounts.value = null
        val current = assertIs<RequestState.Loading>(vm.state.value)
        assertFalse(pending.isStillAllowed())
        assertNull(command.captured(entry))
        first.onBack()
        testScheduler.runCurrent()
        verify(exactly = 1) { router.custom(any()) }

        current.onBack()
        testScheduler.runCurrent()
        val latest = assertIs<NavigationCommand.ForEntry>(command.captured(entry))
        assertTrue(latest.isStillAllowed())
        assertEquals(NavigationCommand.Back, latest.buildCommand())
        latest.acknowledge(true)
        verify(exactly = 2) { router.custom(any()) }
    }

    @Test
    fun requestRateRefreshBelongsToTheCurrentVisitAndRate() = runTest {
        val origin = ActiveNavigationEntry("request", null)
        val entries = MutableStateFlow<ActiveNavigationEntry?>(origin)
        val router = mockk<NavigationRouter> { every { activeEntry } returns entries }
        var refreshes = 0
        val rate = ExchangeRateState.Data(isLoading = false, onRefresh = { refreshes++ })
        val rates = MutableStateFlow<ExchangeRateState>(rate)
        val vm = startedRequest(EditAccountFixtures.zodl(), router = router, sourceEntryId = origin.id, rates = rates)
        assertIs<RequestState.Memo>(vm.state.value).onBack()
        val stale = assertIs<ExchangeRateState.Data>(assertIs<RequestState.Amount>(vm.state.value).exchangeRateState)
        stale.onRefresh()
        assertEquals(1, refreshes)

        entries.value = origin.copy(foregroundActivation = 1)
        stale.onRefresh()
        val renewed = assertIs<ExchangeRateState.Data>(assertIs<RequestState.Amount>(vm.state.value).exchangeRateState)
        renewed.onRefresh()
        assertEquals(2, refreshes)

        rates.value = rate.copy(isLoading = true)
        renewed.onRefresh()
        assertEquals(2, refreshes)
    }

    @Test
    fun requestSharesOnlyTheDisplayedUriAndRefusesARevokedGrant() = runTest {
        val access = AppAccessSession().apply { unlock() }
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), any(), any()) } coAnswers {
                val permitted = arg<() -> Boolean>(5)
                assertEquals("zcash:fixture", firstArg())
                assertTrue(permitted())
                access.lock()
                access.unlock()
                assertFalse(permitted())
                false
            }
        }
        val vm = startedRequest(EditAccountFixtures.zodl(), share, access)
        assertIs<RequestState.Memo>(vm.state.value).onDone()
        val ready = assertIs<RequestState.QrCode>(vm.state.value)
        ready.onQrCodeShare(mockk(), 1, "zcash:other")
        ready.onQrCodeShare(mockk(), 1, ready.request.qrCodeState.requestUri)
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun aNewForegroundVisitCannotLaunchThePreviousRequestShare() = runTest {
        val original = ActiveNavigationEntry("request", null)
        val activeEntry = MutableStateFlow<ActiveNavigationEntry?>(original)
        val router = mockk<NavigationRouter> { every { this@mockk.activeEntry } returns activeEntry }
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), any(), any()) } coAnswers {
                val permitted = arg<() -> Boolean>(5)
                assertTrue(permitted())
                activeEntry.value = original.copy(hostResumed = false)
                assertFalse(permitted())
                activeEntry.value = original.copy(foregroundActivation = 1)
                assertFalse(permitted())
                false
            }
        }
        val vm = startedRequest(EditAccountFixtures.zodl(), share, router = router, sourceEntryId = original.id)
        assertIs<RequestState.Memo>(vm.state.value).onDone()
        val ready = assertIs<RequestState.QrCode>(vm.state.value)
        ready.onQrCodeShare(mockk(), 1, ready.request.qrCodeState.requestUri)

        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun retainedRequestQrCannotStartSharingAfterReturningToTheSameEntry() = runTest {
        val origin = ActiveNavigationEntry("request", null)
        val entries = MutableStateFlow<ActiveNavigationEntry?>(origin)
        val router = mockk<NavigationRouter> { every { activeEntry } returns entries }
        val share = mockk<ShareQRUseCase>(relaxed = true)
        val vm = startedRequest(EditAccountFixtures.zodl(), share, router = router, sourceEntryId = origin.id)
        assertIs<RequestState.Memo>(vm.state.value).onDone()
        val old = assertIs<RequestState.QrCode>(vm.state.value)
        entries.value = ActiveNavigationEntry("contact", null, routeActivation = 1, foregroundActivation = 1)
        entries.value = origin.copy(routeActivation = 2, foregroundActivation = 2)
        testScheduler.runCurrent()
        old.onQrCodeShare(mockk(), 1, old.request.qrCodeState.requestUri)
        coVerify(exactly = 0) { share(any(), any(), any(), any(), any(), any()) }

        val latest = assertIs<RequestState.QrCode>(vm.state.value)
        latest.onQrCodeShare(mockk(), 1, latest.request.qrCodeState.requestUri)
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun retainedRequestActionsCannotEditAdvanceOrCloseAReopenedScreen() = runTest {
        val origin = ActiveNavigationEntry("request", null, foregroundActivation = 1)
        val entries = MutableStateFlow<ActiveNavigationEntry?>(origin)
        val router = mockk<NavigationRouter>(relaxed = true) { every { activeEntry } returns entries }
        val access = AppAccessSession().apply { unlock() }
        val vm = startedRequest(EditAccountFixtures.zodl(), access = access, router = router, sourceEntryId = origin.id)
        val firstMemo = assertIs<RequestState.Memo>(vm.state.value)
        firstMemo.onBack()
        testScheduler.runCurrent()
        val priorAmount = assertIs<RequestState.Amount>(vm.state.value)
        val original = priorAmount.request.amountState

        entries.value = ActiveNavigationEntry("other", null, routeActivation = 1, foregroundActivation = 1)
        entries.value = origin.copy(routeActivation = 2, foregroundActivation = 2)
        testScheduler.runCurrent()
        priorAmount.onAmount(OnAmount.Number(9))
        priorAmount.onDone()
        priorAmount.onBack()
        assertEquals(original, assertIs<RequestState.Amount>(vm.state.value).request.amountState)
        verify(exactly = 0) { router.custom(any()) }

        assertIs<RequestState.Amount>(vm.state.value).onDone()
        testScheduler.runCurrent()
        val memo = assertIs<RequestState.Memo>(vm.state.value)
        access.lock()
        access.unlock()
        testScheduler.runCurrent()
        memo.onDone()
        memo.onBack()
        assertIs<RequestState.Memo>(vm.state.value).onDone()
        val priorQr = assertIs<RequestState.QrCode>(vm.state.value)
        entries.value = origin.copy(routeActivation = 3, foregroundActivation = 3)
        testScheduler.runCurrent()
        priorQr.onClose()
        verify(exactly = 0) { router.custom(any()) }
        assertIs<RequestState.QrCode>(vm.state.value).onClose()
        testScheduler.runCurrent()
        verify(exactly = 1) { router.custom(any()) }
    }

    /** The icon of [account]'s memo stage, reached from the amount stage of a shielded request. */
    private fun TestScope.memoIcon(account: WalletAccount): ImageResource =
        assertIs<RequestState.Memo>(startedRequest(account).state.value).icon

    private fun TestScope.startedRequest(
        account: WalletAccount,
        share: ShareQRUseCase = mockk(relaxed = true),
        access: AppAccessSession = AppAccessSession().apply { unlock() },
        accounts: Flow<WalletAccount?> = flowOf(account),
        encode: (String) -> String = { "zcash:fixture" },
        router: NavigationRouter = mockk(relaxed = true),
        sourceEntryId: String? = null,
        rates: MutableStateFlow<ExchangeRateState> = MutableStateFlow(ExchangeRateState.OptedOut),
    ): RequestVM {
        val vm =
            RequestVM(
                addressTypeOrdinal = ReceiveAddressType.Unified.ordinal,
                application = mockk<Application> { every { getString(any()) } returns "0" },
                exchangeRateRepository =
                    mockk<ExchangeRateRepository> {
                        every { state } returns rates
                    },
                getZcashCurrency = mockk(relaxed = true),
                zip321BuildUriUseCase = mockk<Zip321BuildUriUseCase> {
                    every { this@mockk(any<String>(), any<BigDecimal>(), any<String>()) } answers { encode(firstArg()) }
                },
                observeSelectedWalletAccount =
                    mockk<ObserveSelectedWalletAccountUseCase> {
                        every { this@mockk() } returns accounts
                    },
                navigationRouter = router,
                shareQR = share,
                observeAccountIcon = AccountIconFixtures.useCase(allMetadata),
                appAccessSession = access,
                walletWriteAccess = WalletWriteAccess(),
                sourceEntryId = sourceEntryId,
            )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }

        assertIs<RequestState.Amount>(vm.state.value).onAmount(OnAmount.Number(1))
        assertIs<RequestState.Amount>(vm.state.value).onDone()

        return vm
    }
}
