package co.electriccoin.zcash.ui.screen.transactionhistory

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import co.electriccoin.zcash.ui.screen.home.ScanInfo
import co.electriccoin.zcash.ui.screen.home.scanInfo
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.koin.compose.koinInject
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarVM
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
fun ActivityHistoryScreen() {
    val vm = koinViewModel<ActivityHistoryVM>()
    val mainTopAppBarViewModel = koinActivityViewModel<ZashiTopAppBarVM>()
    val mainAppBarState by mainTopAppBarViewModel.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val searchState by vm.search.collectAsStateWithLifecycle()
    val snapshots = koinInject<WalletSnapshotDataSource>()
    val status by remember(snapshots) {
        snapshots.current
            .onStart { emit(null) }
            .map { activitySyncLabel(scanInfo(it)) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = R.string.activity_sync_checking)
    BackHandler { state.onBack() }
    ActivityHistoryView(
        state = state,
        search = searchState,
        mainAppBarState = mainAppBarState,
        syncStatus = status,
    )
}

internal fun activitySyncLabel(info: ScanInfo) = when (info) {
    ScanInfo.WAITING -> R.string.activity_sync_checking
    ScanInfo.OFFLINE -> R.string.activity_sync_offline
    ScanInfo.ERROR -> R.string.activity_sync_failed
    ScanInfo.COMPLETE -> R.string.activity_sync_complete
    ScanInfo.RESTORE, ScanInfo.RESCAN, ScanInfo.SYNC -> R.string.activity_sync_syncing
}

@Serializable
data object ActivityHistoryArgs
