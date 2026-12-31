package co.electriccoin.zcash.ui.screen.migration.keystonesign

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.screen.migration.component.MigrationFailureBottomSheet
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionView
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Serializable
data class MigrationKeystoneSignArgs(
    val mode: MigrationMode,
)

@Composable
fun MigrationKeystoneSignScreen(args: MigrationKeystoneSignArgs, entryId: String) {
    val vm = koinViewModel<MigrationKeystoneSignVM> { parametersOf(args) }
    LifecycleResumeEffect(vm, entryId) {
        vm.setVisit(entryId)
        onPauseOrDispose { vm.setVisit(null) }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val failureSheet by vm.visibleFailure.collectAsStateWithLifecycle(initialValue = null)
    if (failureSheet == null) {
        BackHandler(state != null) { state?.onBack?.invoke() }
        state?.let { SignKeystoneTransactionView(it) }
    } else {
        MigrationFailureBottomSheet(failureSheet, keystoneSigning = true)
    }
}
