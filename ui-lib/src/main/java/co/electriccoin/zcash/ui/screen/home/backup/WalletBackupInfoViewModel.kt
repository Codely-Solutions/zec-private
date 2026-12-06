package co.electriccoin.zcash.ui.screen.home.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.provider.WalletBackupConsentStorageProvider
import co.electriccoin.zcash.ui.common.usecase.RemindWalletBackupLaterUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletBackupData
import co.electriccoin.zcash.ui.common.usecase.WalletBackupMessageUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

class WalletBackupInfoViewModel(
    walletBackupMessageUseCase: WalletBackupMessageUseCase,
    walletBackupConsentStorageProvider: WalletBackupConsentStorageProvider,
    private val navigationRouter: NavigationRouter,
    private val remindWalletBackupLater: RemindWalletBackupLaterUseCase,
    private val sourceEntryId: String,
) : ViewModel() {
    private var consentSequence = 0L
    private val checkedConsent = MutableStateFlow<Long?>(null)

    private val lockoutDuration =
        walletBackupMessageUseCase
            .observe()
            .filterIsInstance<WalletBackupData.Available>()
            .take(1)
            .map { it.lockoutDuration }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = null
            )

    private val savedConsent =
        walletBackupConsentStorageProvider.observe()
            .retryWhen { failure, _ ->
                if (failure !is Exception || failure is CancellationException) return@retryWhen false
                delay(1.seconds)
                true
            }

    val state: StateFlow<WalletBackupInfoState?> =
        combine(
            lockoutDuration.filterNotNull(),
            checkedConsent,
            savedConsent,
            remindWalletBackupLater.actionChanges(sourceEntryId),
        ) { lockout, consent, isConsentSaved, _ ->
            val ownsVisit = remindWalletBackupLater.capture(sourceEntryId)
            val permits = {
                ownsVisit?.invoke() == true && (isConsentSaved || (consent != null && checkedConsent.value == consent))
            }
            WalletBackupInfoState(
                onBack = ::onBack,
                secondaryButton =
                    ButtonState(
                        text = stringRes(R.string.general_remind_me_in, stringRes(lockout.res)),
                        onClick = { onRemindMeLaterClick(permits) },
                        isEnabled = permits()
                    ),
                checkboxState =
                    CheckboxState(
                        isChecked = consent != null,
                        onClick = { if (ownsVisit?.invoke() == true) onConsentClick() },
                        title = stringRes(R.string.smartBanner_help_backup_acknowledge)
                    ).takeIf { !isConsentSaved },
                primaryButton =
                    ButtonState(
                        text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                        onClick = ::onPrimaryClick
                    )
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private fun onConsentClick() {
        checkedConsent.value = if (checkedConsent.value == null) ++consentSequence else null
    }

    private fun onPrimaryClick() {
        if (navigationRouter.isAtEntry(sourceEntryId)) {
            navigationRouter.stageResultFrom(sourceEntryId) {
                NavigationCommand.Replace(listOf(WalletBackupDetail(true)))
            }
        }
    }

    private fun onRemindMeLaterClick(permits: () -> Boolean) {
        if (!permits()) return
        viewModelScope.launch {
            remindWalletBackupLater(persistConsent = true, sourceEntryId = sourceEntryId, permits = permits)
        }
    }

    internal fun onBack() = navigationRouter.backFrom(sourceEntryId)
}
