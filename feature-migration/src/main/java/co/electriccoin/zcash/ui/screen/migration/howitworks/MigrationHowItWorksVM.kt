package co.electriccoin.zcash.ui.screen.migration.howitworks

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyArgs
import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

class MigrationHowItWorksVM(
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val getMigrationPrivacyOrReviewDestination: GetMigrationPrivacyOrReviewDestinationUseCase,
    private val args: MigrationHowItWorksArgs,
    private val entryId: String,
    private val writes: MigrationWalletWrites,
) : ViewModel() {
    private val lce = mutableLce<Unit>()

    val state: StateFlow<LceState<MigrationHowItWorksState>> =
        flowOf(
            MigrationHowItWorksState(
                onContinue = ::onContinue,
                onBack = ::onBack,
            )
        ).withLce(lce, errorStateMapper::mapToState)
            .stateIn(this)

    private fun onContinue() {
        if (lce.state.value.loading) return
        val visit = navigationRouter.origins?.captureOrigin(MigrationPrivacyArgs::class) ?: return
        if (visit.entryId != entryId) return
        lce.execute {
            val owner = checkNotNull(writes.captureSelected())
            check(owner.accountKey == args.accountKeyId)
            val permit = checkNotNull(writes.capturePermit(owner))
            if (!visit.isCurrent()) return@execute
            val next = getMigrationPrivacyOrReviewDestination(MigrationMode.AUTOMATIC, owner.accountKey)
            if (visit.isCurrent() && permit()) {
                navigationRouter.navigateFromVisit(entryId, { visit.isCurrent() && permit() }) {
                    NavigationCommand.Forward(listOf(next))
                }
            }
        }
    }

    private fun onBack() = navigationRouter.back()
}
