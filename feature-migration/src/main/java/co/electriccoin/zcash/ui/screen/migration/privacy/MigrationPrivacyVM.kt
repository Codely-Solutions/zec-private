package co.electriccoin.zcash.ui.screen.migration.privacy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.battery.MigrationBatteryArgs
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationPrivacyVM(
    private val args: MigrationPrivacyArgs,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    private val useTor = MutableStateFlow(true)

    val state: StateFlow<MigrationPrivacyState?> =
        useTor
            .map { tor ->
                MigrationPrivacyState(
                    body =
                        when (args.mode) {
                            MigrationMode.IMMEDIATE -> stringRes(
                                if (tor) DesignR.string.migrationPrivacy_bodyImmediate
                                else DesignR.string.migrationPrivacy_bodyImmediateOff
                            )
                            MigrationMode.AUTOMATIC -> stringRes(DesignR.string.migrationPrivacy_bodyAutomatic)
                        },
                    checkbox = CheckboxState(
                        title = stringRes(DesignR.string.migration_common_enableTorProtectionTitle),
                        subtitle = if (args.mode == MigrationMode.AUTOMATIC) {
                            stringRes(DesignR.string.migration_common_torCheckboxSubtitle)
                        } else {
                            null
                        },
                        isChecked = tor,
                        onClick = { useTor.compareAndSet(tor, !tor) },
                    ),
                    confirmLabel = when {
                        args.mode == MigrationMode.AUTOMATIC -> null
                        tor -> stringRes(DesignR.string.migration_common_continue)
                        else -> stringRes(DesignR.string.migration_common_continueWithoutTor)
                    },
                    onConfirm = { if (tor == useTor.value) onConfirm(tor) },
                    onBack = ::onBack,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null,
            )

    private fun onConfirm(tor: Boolean) {
        navigationRouter.forward(
            when (args.mode) {
                MigrationMode.IMMEDIATE -> MigrationReviewArgs(args.mode, args.accountKeyId, tor)
                MigrationMode.AUTOMATIC -> MigrationBatteryArgs(args.accountKeyId, tor, args.restartId)
            }
        )
    }

    private fun onBack() = navigationRouter.back()
}
