@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.home

import co.electriccoin.zcash.ui.screen.home.shieldfunds.BindShieldVisit
import co.electriccoin.zcash.ui.screen.donation.rememberHomeDonationSupport
import co.electriccoin.zcash.ui.screen.donation.DonationShortcut
import co.electriccoin.zcash.ui.screen.donation.HomeDonationInvitation
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.donation.DonationArgs
import org.koin.compose.koinInject
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarVM
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetArgs
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetVM
import co.electriccoin.zcash.ui.screen.transactionhistory.widget.ActivityWidgetVM
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import co.electriccoin.zcash.ui.screen.updates.AndroidAppUpdateNotice
import co.electriccoin.zcash.ui.screen.updates.rememberAppUpdateNotice

@Composable
internal fun AndroidHome() {
    val donationRouter = koinInject<NavigationRouter>()
    val synchronizer = koinInject<SynchronizerProvider>()
    val seedMismatch by synchronizer.isSeedMismatch.collectAsStateWithLifecycle()
    val topAppBarVM = koinActivityViewModel<ZashiTopAppBarVM>()
    val balanceWidgetVM =
        koinViewModel<BalanceWidgetVM> {
            parametersOf(
                BalanceWidgetArgs(
                    isBalanceButtonEnabled = false,
                    isExchangeRateButtonEnabled = true,
                    showDust = false,
                    isBalanceBreakdownEnabled = true,
                )
            )
        }
    val homeVM = koinViewModel<HomeVM>()
    BindShieldVisit(homeVM.shieldVisit)
    val activityWidgetVM = koinViewModel<ActivityWidgetVM>()
    val appBarState by topAppBarVM.state.collectAsStateWithLifecycle()
    val balanceState by balanceWidgetVM.state.collectAsStateWithLifecycle()
    val state by homeVM.state.collectAsStateWithLifecycle()
    homeVM.uiLifecyclePipeline.collectAsStateWithLifecycle()
    val transactionWidgetState by activityWidgetVM.state.collectAsStateWithLifecycle()

    HomeSeedMismatchNotice(
        mismatch = seedMismatch,
        isStillMismatched = { synchronizer.isSeedMismatch.value },
        canDismiss = state != null,
    ) {
        state?.let {
            val blocked = seedMismatch || it.blocksNotices(LocalBalancesAvailable.current)
            val update = rememberAppUpdateNotice(blocked = blocked)
            val support = rememberHomeDonationSupport(
                blocked = blocked || update != null,
                onDonate = { donationRouter.forward(DonationArgs()) },
            )
            HomeView(
                appBarState = appBarState,
                balanceWidgetState = balanceState,
                state = it,
                transactionWidgetState = transactionWidgetState,
                supportAction = { DonationShortcut(support) },
                supportInvitation = if (support.showInvitation) ({ HomeDonationInvitation(support) }) else null,
                updateNotice = update?.let { release -> { AndroidAppUpdateNotice(release) } },
            )
        }
    }
}

@Serializable
@Suppress("MatchingDeclarationName")
object HomeArgs

internal fun HomeState.blocksNotices(balancesVisible: Boolean): Boolean =
    !isSyncComplete || message.forDisplay(balancesVisible) != null
