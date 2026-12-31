package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationOrigins
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.screen.receive.info.AddressReuseArgs
import co.electriccoin.zcash.ui.screen.receive.ReceiveArgs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateError
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableArgs
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Opening the Request screen forwards [RequestArgs] for the given address type, plus the
 * exchange-rate-unavailable sheet on top only when the selected (non-USD) currency's rate is in a
 * definitive error state (MOB-1124).
 */
class NavigateToRequestZecUseCaseTest {
    @Test
    fun showRetryOnlyIfTheUserIsStillOnTheSameAccount() = runTest {
        val router = RequestFakeNavigationRouter()
        router.origins.bindOrigin { NavigationOrigin("home") { true } }
        var revision = 0L
        var switched = false
        val accounts = mockk<AccountDataSource> {
            every { selectionRevision } answers { revision }
            coEvery { requestNextShieldedAddress() } answers {
                if (switched) revision++
                throw kotlinx.coroutines.CancellationException("Wallet reconnecting")
            }
        }
        val error = mockk<ShowErrorUseCase>(relaxed = true)
        val receive = NavigateToReceiveUseCase(router, accounts, mockk(), error)
        receive()
        io.mockk.verify(exactly = 1) { error(any()) }
        switched = true
        receive.requestShielded()
        io.mockk.verify(exactly = 1) { error(any()) }
        assertEquals(null, router.queued)
    }

    @Test
    fun failedRotationWarnsBeforeOpeningReceiveOrRequestForTheSameAccount() = runTest {
        val router = RequestFakeNavigationRouter()
        val repo = RequestFakeExchangeRateRepository(
            requestDataState(ExchangeRateError.CMC_SERVER_CONNECTION_ERROR, FiatCurrency("EUR"))
        )
        router.origins.bindOrigin { NavigationOrigin("home") { true } }
        var revision = 0L
        val accounts = mockk<AccountDataSource> {
            every { selectionRevision } answers { revision }
            coEvery { requestNextShieldedAddress() } throws FreshShieldedAddressUnavailableException()
        }
        val warning = mockk<ShowErrorUseCase>(relaxed = true)
        val receive = NavigateToReceiveUseCase(router, accounts, NavigateToRequestZecUseCase(router, repo), warning)
        val entry = mockk<NavBackStackEntry> { every { id } returns "home" }
        receive()
        val show = router.queued?.invoke(entry) as NavigationCommand.FromEntry
        assertEquals(NavigationCommand.Forward(listOf(ReceiveArgs, AddressReuseArgs)), show.resolve(entry))
        receive.requestShielded()
        val request = router.queued?.invoke(entry) as NavigationCommand.FromEntry
        val routes =
            listOf(RequestArgs(ReceiveAddressType.Unified.ordinal), ExchangeRateUnavailableArgs, AddressReuseArgs)
        assertEquals(NavigationCommand.Forward(routes), request.resolve(entry))
        revision++
        assertEquals(null, show.resolve(entry))
        assertEquals(null, request.resolve(entry))
        io.mockk.verify(exactly = 0) { warning(any()) }
    }

    @Test
    fun homeActionsRequireTheSameVisitAndAccountThroughDelivery() = runTest {
        val router = RequestFakeNavigationRouter()
        val repo = RequestFakeExchangeRateRepository(
            requestDataState(ExchangeRateError.CMC_SERVER_CONNECTION_ERROR, FiatCurrency("EUR"))
        )
        var revision = 0L
        var resumed = true
        var leaveDuringRotation = false
        val entry = mockk<NavBackStackEntry> { every { id } returns "home" }
        router.origins.bindOrigin { NavigationOrigin(entry.id) { resumed } }
        val accounts = mockk<AccountDataSource> {
            every { selectionRevision } answers { revision }
            coEvery { requestNextShieldedAddress() } answers {
                if (leaveDuringRotation) resumed = false
                "address"
            }
        }
        val receive = NavigateToReceiveUseCase(router, accounts, NavigateToRequestZecUseCase(router, repo), mockk())
        receive()
        val receiveCommand = router.queued?.invoke(entry) as NavigationCommand.FromEntry
        assertEquals(NavigationCommand.Forward(listOf(ReceiveArgs)), receiveCommand.resolve(entry))
        revision += 2
        assertEquals(null, receiveCommand.resolve(entry))

        receive.requestShielded()
        val request = router.queued?.invoke(entry) as NavigationCommand.FromEntry
        val routes = listOf(RequestArgs(ReceiveAddressType.Unified.ordinal), ExchangeRateUnavailableArgs)
        assertEquals(NavigationCommand.Forward(routes), request.resolve(entry))
        resumed = false
        assertEquals(null, request.resolve(entry))

        router.queued = null
        resumed = true
        leaveDuringRotation = true
        receive()
        assertEquals(null, router.queued)
    }

    @Test
    fun forwardsRequestWithErrorSheetWhenNonUsdRateErrored() {
        val router = RequestFakeNavigationRouter()
        val repo =
            RequestFakeExchangeRateRepository(
                requestDataState(
                    error = ExchangeRateError.CMC_SERVER_CONNECTION_ERROR,
                    expectedCurrency = FiatCurrency("EUR")
                )
            )

        NavigateToRequestZecUseCase(router, repo)(addressTypeOrdinal = ReceiveAddressType.Transparent.ordinal)

        assertEquals(
            listOf(RequestArgs(ReceiveAddressType.Transparent.ordinal), ExchangeRateUnavailableArgs),
            router.forwardedRoutes
        )
    }

    @Test
    fun forwardsRequestOnlyWhenNoError() {
        val router = RequestFakeNavigationRouter()
        val repo =
            RequestFakeExchangeRateRepository(requestDataState(error = null, expectedCurrency = FiatCurrency("EUR")))

        NavigateToRequestZecUseCase(router, repo)(addressTypeOrdinal = ReceiveAddressType.Sapling.ordinal)

        assertEquals(listOf<Any>(RequestArgs(ReceiveAddressType.Sapling.ordinal)), router.forwardedRoutes)
    }

    @Test
    fun defaultsToUnifiedAddressType() {
        val router = RequestFakeNavigationRouter()
        val repo =
            RequestFakeExchangeRateRepository(requestDataState(error = null, expectedCurrency = FiatCurrency.USD))

        NavigateToRequestZecUseCase(router, repo)()

        assertEquals(listOf<Any>(RequestArgs(ReceiveAddressType.Unified.ordinal)), router.forwardedRoutes)
    }
}

private fun requestDataState(
    error: ExchangeRateError?,
    expectedCurrency: FiatCurrency,
) = ExchangeRateState.Data(error = error, expectedCurrency = expectedCurrency, onRefresh = {})

private class RequestFakeExchangeRateRepository(
    state: ExchangeRateState
) : ExchangeRateRepository {
    override val state: StateFlow<ExchangeRateState> = MutableStateFlow(state).asStateFlow()

    override fun refreshExchangeRateUsd() = Unit
}

private class RequestFakeNavigationRouter : NavigationRouter {
    override val origins = NavigationOrigins()
    var queued: ((NavBackStackEntry?) -> NavigationCommand?)? = null
    val forwardedRoutes = mutableListOf<Any>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) = Unit

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

    override fun back() = Unit

    override fun backTo(route: KClass<*>) = Unit

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
        queued = block
    }

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}
