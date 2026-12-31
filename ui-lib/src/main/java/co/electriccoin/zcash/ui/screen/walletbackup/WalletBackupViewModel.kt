package co.electriccoin.zcash.ui.screen.walletbackup

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.provider.WalletBackupFlagStorageProvider
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.usecase.CopyRecoveryToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.GetPersistableWalletUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletBackupDecisionUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletBackupData
import co.electriccoin.zcash.ui.common.usecase.WalletBackupMessageUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.SeedTextState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch

class WalletBackupViewModel(
    walletBackupMessageUseCase: WalletBackupMessageUseCase,
    getPersistableWallet: GetPersistableWalletUseCase,
    private val args: WalletBackup,
    private val walletAccess: WalletWriteAccess,
    backupFlag: WalletBackupFlagStorageProvider,
    private val navigationRouter: NavigationRouter,
    private val saveDecision: WalletBackupDecisionUseCase,
    private val biometricRepository: BiometricRepository,
    private val copyRecoveryToClipboard: CopyRecoveryToClipboardUseCase
) : ViewModel() {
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

    internal val backupGrant = saveDecision.grant
    internal val confirmed = if (args.isOpenedFromSeedBackupInfo) {
        backupFlag.observe().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    } else {
        MutableStateFlow<Boolean?>(false)
    }
    private val generation = walletAccess.token()
    private val reveal = BackupReveal(backupGrant) { walletAccess.permits(generation) }

    init {
        viewModelScope.launch {
            walletAccess.admissionChanges.collect {
                if (!walletAccess.permits(generation)) dismiss()
            }
        }
    }

    internal val state =
        combine(
            reveal.display,
            backupGrant,
            getPersistableWallet.observe(),
            lockoutDuration
        ) { display, grant, wallet, lockoutDuration ->
            val owner = display.owner
            val isRevealed = reveal.permits(grant, owner)
            val isRemindMeLaterButtonVisible = isRevealed && args.isOpenedFromSeedBackupInfo
            Snapshot(grant, owner, WalletBackupState(
                secondaryButton =
                    ButtonState(
                        text =
                            if (lockoutDuration != null) {
                                stringRes(R.string.general_remind_me_in, stringRes(lockoutDuration.res))
                            } else {
                                stringRes(R.string.recoveryPhraseDisplay_button_remindMeLater)
                            },
                    ).takeIf { isRemindMeLaterButtonVisible },
                primaryButton =
                    ButtonState(
                        text =
                            when {
                                isRevealed && args.isOpenedFromSeedBackupInfo -> {
                                    stringRes(R.string.seed_recovery_saved_button)
                                }

                                isRevealed -> {
                                    stringRes(R.string.recoveryPhraseDisplay_hide)
                                }

                                else -> {
                                    stringRes(R.string.recoveryPhraseDisplay_reveal)
                                }
                            },
                        onClick =
                            when {
                                wallet == null || isRemindMeLaterButtonVisible -> ({ })
                                isRevealed -> ({ if (reveal.permits(grant, owner)) reveal.hide() })
                                else -> ({ onRevealClick(grant, display) })
                            },
                        isEnabled = wallet != null,
                        isLoading = wallet == null,
                        icon =
                            when {
                                isRevealed && args.isOpenedFromSeedBackupInfo -> null
                                isRevealed -> R.drawable.ic_seed_hide
                                else -> R.drawable.ic_seed_show
                            },
                        hapticFeedbackType = if (isRevealed) HapticFeedbackType.Confirm else null
                    ),
                info =
                    IconButtonState(
                        onClick = ::onInfoClick,
                        icon = R.drawable.ic_help
                    ),
                seed =
                    SeedTextState(
                        seed = wallet?.let { recoveryText(it.seedPhrase.split, isRevealed) }.orEmpty(),
                        isRevealed = isRevealed,
                    ),
                birthday =
                    SeedSecretState(
                        title = stringRes(R.string.recoveryPhraseDisplay_birthdayTitle),
                        text =
                            stringRes(
                                wallet?.takeIf { isRevealed }
                                    ?.birthday
                                    ?.value
                                    ?.toString()
                                    .orEmpty()
                            ),
                        isRevealed = isRevealed,
                        tooltip =
                            SeedSecretStateTooltip(
                                title = stringRes(R.string.recoveryPhraseDisplay_birthdayTitle),
                                message = stringRes(R.string.seed_recovery_bday_tooltip_message)
                            ),
                        onClick = null,
                    ),
                copyPhrase = wallet?.takeIf { isRevealed }?.let { wallet ->
                    ButtonState(text = stringRes(R.string.recovery_copy_phrase), onClick = {
                        copyRecoveryIfRevealed(
                            isRevealed = reveal.permits(grant, owner),
                            value = { wallet.seedPhrase.split.joinToString(" ") },
                            copy = copyRecoveryToClipboard::invoke
                        )
                    })
                },
                copyBirthday = wallet?.takeIf { isRevealed }?.let { wallet ->
                    wallet.birthday?.let { birthday ->
                        ButtonState(text = stringRes(R.string.recovery_copy_birthday), onClick = {
                            copyRecoveryIfRevealed(
                                isRevealed = reveal.permits(grant, owner),
                                value = { birthday.value.toString() },
                                copy = copyRecoveryToClipboard::invoke
                            )
                        })
                    }
                },
                onBack = ::onBack
            ))
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal class Snapshot(
        val grant: AppAccessSession.Grant?,
        val approval: BackupReveal.Approval?,
        val content: WalletBackupState,
    )

    internal fun decide(
        entryId: String,
        visit: ScreenVisit?,
        snapshot: Snapshot,
        decision: WalletBackupDecisionUseCase.Decision,
    ) = viewModelScope.launch {
        saveDecision(entryId, visit, snapshot.grant, decision) {
            reveal.permits(snapshot.grant, snapshot.approval) && args.isOpenedFromSeedBackupInfo
        }
    }

    internal fun closeConfirmed(entryId: String, visit: ScreenVisit?, grant: AppAccessSession.Grant?) {
        val current = {
            confirmed.value == true && visit?.isCurrent() == true && grant != null &&
                backupGrant.value === grant && walletAccess.permits(generation)
        }
        navigationRouter.navigateFromVisit(entryId, current) { NavigationCommand.BackToRoot }
    }

    internal fun pause() = reveal.hide()

    internal fun dismiss() = reveal.dismiss()

    internal fun visible(snapshot: Snapshot) = reveal.permits(snapshot.grant, snapshot.approval)

    private fun onRevealClick(grant: AppAccessSession.Grant?, display: BackupReveal.Display) =
        viewModelScope.launch {
            if (grant == null || backupGrant.value !== grant || reveal.display.value !== display) return@launch
            val request = reveal.begin() ?: return@launch
            try {
                biometricRepository.requestBiometrics(
                    BiometricRequest(
                        message =
                            stringRes(
                                R.string.authentication_system_ui_subtitle,
                                stringRes(R.string.authentication_use_case_seed_recovery)
                            )
                    )
                )
                reveal.complete(request, grant)
            } catch (_: BiometricsFailureException) {
                // do nothing
            } catch (_: BiometricsCancelledException) {
                // do nothing
            } finally {
                reveal.finish(request)
            }
        }

    private fun onInfoClick() {
        dismiss()
        navigationRouter.forward(SeedInfo)
    }

    private fun onBack() {
        dismiss()
        navigationRouter.back()
    }
}

internal fun copyRecoveryIfRevealed(isRevealed: Boolean, value: () -> String, copy: (String) -> Unit) {
    if (isRevealed) {
        copy(value())
    }
}

internal class BackupReveal(
    private val access: StateFlow<AppAccessSession.Grant?>,
    private val current: () -> Boolean = { true },
) {
    class Approval(val grant: AppAccessSession.Grant)

    private var pending: Any? = null

    // Give every hidden screen a new identity, even when a pause interrupted an already hidden screen.
    class Display(val owner: Approval? = null)

    private val authorized = MutableStateFlow(Display())
    val display = authorized.asStateFlow()

    fun permits(grant: AppAccessSession.Grant?, approval: Approval? = display.value.owner) =
        approval != null && access.value === grant && approval.grant === grant &&
            display.value.owner === approval && current()

    fun begin(): Any? = if (pending != null) null else Any().also { pending = it }

    fun complete(request: Any, grant: AppAccessSession.Grant) {
        if (pending === request && access.value === grant && current()) authorized.value = Display(Approval(grant))
        finish(request)
    }

    fun finish(request: Any) {
        if (pending === request) pending = null
    }

    // Opening the biometric activity pauses the backup screen without ending the pending request.
    fun hide() {
        authorized.value = Display()
    }

    fun dismiss() {
        pending = null
        hide()
    }
}

internal fun recoveryText(words: List<String>, revealed: Boolean): String =
    words.joinToString(" ") { if (revealed) it else "*" }
