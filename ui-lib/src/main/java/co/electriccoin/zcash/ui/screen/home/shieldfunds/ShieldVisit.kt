package co.electriccoin.zcash.ui.screen.home.shieldfunds

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.usecase.isShieldFundsMessageEligible
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.compose.koinInject

internal class ShieldVisit(val syncing: Boolean = false, private val current: () -> Boolean) {
    val review = ShieldReview()

    fun permits(): Boolean = !syncing && current()

    fun matches(account: WalletAccount, owner: AccountUuid, amount: Zatoshi): Boolean =
        permits() && account.matchesShieldOffer(owner, amount)
}

internal fun WalletAccount.matchesShieldOffer(owner: AccountUuid, amount: Zatoshi): Boolean =
    sdkAccount.accountUuid == owner && transparentBalance == amount && isShieldFundsMessageEligible(this)

@Composable
internal fun BindShieldVisit(target: MutableStateFlow<ShieldVisit?>) {
    val visit = rememberScreenVisit(LocalLifecycleOwner.current)
    val access = koinInject<AppAccessSession>()
    val grant = access.grant.collectAsStateWithLifecycle().value
    val snapshots = koinInject<WalletSnapshotDataSource>().observe()
    val syncing = snapshots.collectAsStateWithLifecycle().value?.status == Synchronizer.Status.SYNCING
    val current = remember(visit, access, grant, syncing, snapshots) {
        ShieldVisit(syncing) {
            visit?.isCurrent() == true && access.permits(grant) &&
                snapshots.value?.status != Synchronizer.Status.SYNCING
        }
    }
    SideEffect { target.value = current }
    ShieldReviewHost(current.review)
}
