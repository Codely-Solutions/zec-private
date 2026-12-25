package co.electriccoin.zcash.ui.screen.signkeystonetransaction

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.BuildConfig
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.screen.scankeystone.BoundKeystoneScanArgs
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.usecase.CancelProposalFlowUseCase
import co.electriccoin.zcash.ui.common.usecase.CreateKeystoneProposalPCZTEncoderUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.SharePCZTUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.addressbook.ADDRESS_MAX_LENGTH
import co.electriccoin.zcash.ui.screen.scankeystone.ScanKeystonePCZTRequest
import com.sparrowwallet.hummingbird.UREncoder
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

class SignKeystoneTransactionVM(
    observeSelectedWalletAccount: ObserveSelectedWalletAccountUseCase,
    observeProposalUseCase: ObserveProposalUseCase,
    private val navigationRouter: NavigationRouter,
    private val createKeystoneProposalPCZTEncoder: CreateKeystoneProposalPCZTEncoderUseCase,
    private val cancelKeystoneProposalFlow: CancelProposalFlowUseCase,
    private val sharePCZT: SharePCZTUseCase,
    private val keystone: KeystoneProposalRepository? = null,
    private val approvalId: String = "",
    private val entryId: String = "",
) : ViewModel() {
    private var encoder: UREncoder? = null
    private var visit: ScreenVisit? = null

    internal fun onVisit(current: ScreenVisit?) {
        visit = current
    }

    private fun approval() = keystone?.hardwarePayments?.find(approvalId)
        ?.takeIf { it.reviewedQuote?.canFund() != false }

    internal val encodingFailed = MutableStateFlow(false)
    internal val refusedSigning = MutableStateFlow(false)

    internal fun isUnavailable() = approvalId.isNotEmpty() && approval() == null

    internal fun closeUnavailable() {
        val opened = visit ?: return
        navigationRouter.navigateFromVisit(entryId, opened::isCurrent) { NavigationCommand.Back }
    }

    private val isBottomSheetVisible = MutableStateFlow(false)

    private val currentQrPart = MutableStateFlow<String?>(null)

    val bottomSheetState =
        isBottomSheetVisible
            .map { isVisible ->
                if (isVisible) {
                    SignKeystoneTransactionBottomSheetState(
                        onBack = ::onCloseBottomSheetClick,
                        positiveButton =
                            ButtonState(
                                text = stringRes(R.string.keystoneTransactionReject_goBack),
                                onClick = ::onCloseBottomSheetClick
                            ),
                        negativeButton =
                            ButtonState(
                                text = stringRes(R.string.keystoneTransactionReject_rejectSig),
                                onClick = ::onRejectBottomSheetClick
                            ),
                    )
                } else {
                    null
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    val state: StateFlow<SignKeystoneTransactionState?> =
        combine(
            observeProposalUseCase(),
            observeSelectedWalletAccount.require(),
            currentQrPart
        ) { proposal, wallet, qrData ->
            if (wallet !is KeystoneAccount || isUnavailable()) return@combine null
            SignKeystoneTransactionState(
                barTitle = stringRes(R.string.keystone_signWith_signTransaction),
                title = stringRes(R.string.keystone_signWith_title),
                subtitle = stringRes(R.string.keystone_signWith_desc),
                accountInfo =
                    ZashiAccountInfoListItemState(
                        icon = wallet.icon,
                        title = wallet.name,
                        subtitle =
                            if (proposal is ShieldTransactionProposal) {
                                stringRes("${wallet.transparentAddress.take(ADDRESS_MAX_LENGTH)}...")
                            } else {
                                stringRes("${wallet.unifiedAddress.take(ADDRESS_MAX_LENGTH)}...")
                            }
                    ),
                badgeText = stringRes(R.string.keystone_signWith_hardware),
                generateNextQrCode = ::nextFrame,
                qrData = qrData,
                positiveButton =
                    ButtonState(
                        text = stringRes(R.string.keystone_signWith_getSignature),
                        isEnabled = qrData != null,
                        onClick = ::onSignTransactionClick
                    ),
                negativeButton =
                    ButtonState(
                        text = stringRes(R.string.keystone_signWith_reject),
                        onClick = ::onBack
                    ),
                secondaryButton =
                    ButtonState(
                        text = stringRes("Share PCZT"),
                        onClick = ::onSharePCZTClick
                    ).takeIf { BuildConfig.DEBUG && approvalId.isEmpty() },
                onBack = ::onBack,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    init {
        viewModelScope.launch {
            try {
                val approved = approval()
                if (approvalId.isNotEmpty() && approved == null) return@launch
                encoder = if (approved == null) createKeystoneProposalPCZTEncoder()
                else keystone?.createPCZTEncoder(approved)
                nextFrame()
            } catch (_: Exception) {
                ensureActive()
                encodingFailed.value = true
            }
        }
    }

    private fun nextFrame() {
        if (encodingFailed.value) return
        if (isUnavailable()) {
            refusedSigning.value = true
            currentQrPart.value = null
            return
        }
        try {
            currentQrPart.value = checkNotNull(encoder).nextPart().also { check(it.isNotBlank()) }
        } catch (_: Exception) {
            encodingFailed.value = true
            currentQrPart.value = null
        }
    }

    private fun onRejectBottomSheetClick() {
        viewModelScope.launch {
            isBottomSheetVisible.update { false }
            delay(350.milliseconds)
            if (approvalId.isEmpty()) {
                cancelKeystoneProposalFlow()
            } else {
                val opened = visit ?: return@launch
                val approved = approval()
                navigationRouter.navigateFromVisit(entryId, opened::isCurrent) {
                    approved?.let { keystone?.clear(it.proposal) }
                    NavigationCommand.Back
                }
            }
        }
    }

    private fun onCloseBottomSheetClick() {
        isBottomSheetVisible.update { false }
    }

    private fun onSharePCZTClick() =
        viewModelScope.launch {
            sharePCZT()
        }

    private fun onBack() {
        isBottomSheetVisible.update { !it }
    }

    private fun onSignTransactionClick() {
        if (currentQrPart.value == null || encodingFailed.value) return
        if (approvalId.isEmpty()) {
            navigationRouter.forward(ScanKeystonePCZTRequest)
        } else {
            val opened = visit ?: return
            val approved = approval()
            if (approved == null) {
                refusedSigning.value = true
            } else {
                navigationRouter.navigateFromVisit(entryId, { opened.isCurrent() && approval() === approved }) {
                    NavigationCommand.Forward(listOf(BoundKeystoneScanArgs(approved.id)))
                }
            }
        }
    }
}
