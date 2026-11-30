package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsInfo
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
}
