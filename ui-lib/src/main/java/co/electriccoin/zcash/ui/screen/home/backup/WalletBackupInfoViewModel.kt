package co.electriccoin.zcash.ui.screen.home.backup

import co.electriccoin.zcash.ui.common.usecase.WalletBackupDecisionUseCase.Decision.CONSENT_AND_POSTPONE
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupConsentStorageProvider
import co.electriccoin.zcash.ui.common.usecase.WalletBackupDecisionUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletBackupData
import co.electriccoin.zcash.ui.common.usecase.WalletBackupMessageUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch

class WalletBackupInfoViewModel(
    walletBackupMessageUseCase: WalletBackupMessageUseCase,
    walletBackupConsentStorageProvider: WalletBackupConsentStorageProvider,
    private val navigationRouter: NavigationRouter,
    private val saveDecision: WalletBackupDecisionUseCase,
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

    val state: StateFlow<WalletBackupInfoState?> =
        combine(
            lockoutDuration.filterNotNull(),
            checkedConsent,
            walletBackupConsentStorageProvider.observe().take(1)
        ) { lockout, consentToken, isConsentSaved ->
            WalletBackupInfoState(
                onBack = ::onBack,
                consentToken = consentToken,
                secondaryButton =
                    ButtonState(
                        text = stringRes(R.string.general_remind_me_in, stringRes(lockout.res)),
                        isEnabled = consentToken != null || isConsentSaved
                    ),
                checkboxState =
                    CheckboxState(
                        isChecked = consentToken != null,
                        onClick = ::onConsentClick,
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

    private fun onPrimaryClick() = navigationRouter.replace(WalletBackupDetail(true))

    internal val backupGrant = saveDecision.grant

    internal fun postponeBackup(
        entryId: String,
        visit: ScreenVisit?,
        grant: AppAccessSession.Grant?,
        requiresConsent: Boolean,
        consentToken: Long?,
    ) = viewModelScope.launch {
        saveDecision(entryId, visit, grant, CONSENT_AND_POSTPONE) {
            !requiresConsent || (consentToken != null && checkedConsent.value == consentToken)
        }
    }

    private fun onBack() = navigationRouter.back()
}
