package co.electriccoin.zcash.ui.screen.exportvk.detail

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.WalletDisclosureAction
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.bindDisclosureAction
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SensitiveReveal
import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.usecase.DeleteSharedQRImagesUseCase
import co.electriccoin.zcash.ui.common.usecase.GetVKUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.common.usecase.VK_QR_FILENAME_PREFIX
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.SegmentedControlItem
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

@Suppress("TooManyFunctions")
internal class VKDetailVM(
    private val args: VKDetailArgs,
    private val getVK: GetVKUseCase,
    private val shareQR: ShareQRUseCase,
    private val deleteSharedQRImages: DeleteSharedQRImagesUseCase,
    private val biometricRepository: BiometricRepository,
    private val navigationRouter: NavigationRouter,
    private val appAccessSession: AppAccessSession,
    private val appState: ApplicationStateProvider,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val key = MutableStateFlow<String?>(null)
    private val unavailable = MutableStateFlow(false)
    val isUnavailable = unavailable.asStateFlow()
    private val shareFilePrefix = "$VK_QR_FILENAME_PREFIX${UUID.randomUUID()}_"

    private val reveal = SensitiveReveal(appAccessSession)

    internal val isRevealed: Boolean
        get() = getVK.isCurrent(args.reviewId, args.type) && reveal.isRevealed

    private val tab = MutableStateFlow(Tab.QR)

    val state =
        combine(key, reveal.changes, tab, navigationRouter.walletScreenActionChanges(sourceEntryId, appAccessSession)) {
            key, permission, tab, _ ->
            val action = navigationRouter.bindDisclosureAction(sourceEntryId, appAccessSession)
            key?.let { createState(it, permission, tab, action) }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    init {
        viewModelScope.launch {
            getVK.watchReview(args.reviewId, args.type).first { current ->
                val loaded = if (current) getVK.key(args.reviewId, args.type) else null
                key.value = loaded
                if (loaded == null) {
                    reveal.hide()
                    getVK.endReview(args.reviewId)
                    unavailable.value = true
                }
                loaded == null
            }
        }
    }

    private fun createState(
        key: String,
        permission: SensitiveReveal.Permission?,
        tab: Tab,
        action: WalletDisclosureAction?,
    ): VKDetailState =
        VKDetailState(
            title = stringRes(args.type.titleRes),
            subtitle = stringRes(args.type.subtitleRes),
            tabs =
                Tab.entries.map { item ->
                    SegmentedControlItem(
                        text = stringRes(item.titleRes),
                        isSelected = item == tab,
                        onClick = { onTabClick(item) }
                    )
                },
            content = createContent(key, permission != null, tab),
            disclaimer = stringRes(disclaimerRes(tab)),
            secondaryButton = createShareButton(permission, action),
            primaryButton = createRevealButton(permission, action),
            onBack = ::onBack
        )

    private fun createContent(
        key: String,
        isRevealed: Boolean,
        tab: Tab
    ): VKContentState =
        when (tab) {
            Tab.QR -> {
                VKContentState.Qr(
                    data = if (isRevealed) key else HIDDEN_KEY_PLACEHOLDER,
                    contentDescription = stringRes(R.string.exportViewingKey_hidden_content_description),
                    hiddenLabel = stringRes(R.string.exportViewingKey_reveal),
                    isRevealed = isRevealed
                )
            }

            Tab.KEY -> {
                VKContentState.Key(
                    data = if (isRevealed) key else HIDDEN_KEY_PLACEHOLDER,
                    contentDescription = stringRes(R.string.exportViewingKey_hidden_content_description),
                    hiddenLabel = stringRes(R.string.exportViewingKey_reveal),
                    isRevealed = isRevealed
                )
            }
        }

    private fun createShareButton(permission: SensitiveReveal.Permission?, action: WalletDisclosureAction?) =
        ButtonState(
            text = stringRes(R.string.exportViewingKey_share),
            icon = R.drawable.ic_share,
            isEnabled = permission != null,
            onClick = { onShareClick(permission, action) }
        )

    private fun createRevealButton(
        permission: SensitiveReveal.Permission?,
        action: WalletDisclosureAction?,
    ): ButtonState {
        val isRevealed = permission != null
        return ButtonState(
            text =
                if (isRevealed) {
                    stringRes(R.string.exportViewingKey_hide)
                } else {
                    stringRes(R.string.exportViewingKey_reveal)
                },
            icon = if (isRevealed) R.drawable.ic_seed_hide else R.drawable.ic_seed_show,
            hapticFeedbackType = if (isRevealed) HapticFeedbackType.Confirm else null,
            onClick = { onRevealClick(permission, action) }
        )
    }

    private fun disclaimerRes(tab: Tab) =
        when (tab) {
            Tab.QR -> {
                when (args.type) {
                    VKType.INCOMING -> R.string.exportViewingKey_disclaimer_qr_incoming
                    VKType.FULL -> R.string.exportViewingKey_disclaimer_qr_full
                }
            }

            Tab.KEY -> {
                when (args.type) {
                    VKType.INCOMING -> R.string.exportViewingKey_disclaimer_key_incoming
                    VKType.FULL -> R.string.exportViewingKey_disclaimer_key_full
                }
            }
        }

    private fun onTabClick(selected: Tab) = tab.update { selected }

    private fun ownsReviewedKey() = key.value != null && getVK.isCurrent(args.reviewId, args.type)

    private fun onRevealClick(permission: SensitiveReveal.Permission?, action: WalletDisclosureAction?) {
        if (action == null || !action.permits() || !ownsReviewedKey()) return
        if (permission != null) {
            if (reveal.permits(permission)) reveal.hide()
            return
        }
        viewModelScope.launch {
            reveal.request(action.grant, { action.permits() && ownsReviewedKey() }) {
                try {
                    biometricRepository.requestBiometrics(
                        BiometricRequest(
                            message =
                                stringRes(
                                    R.string.authentication_system_ui_subtitle,
                                    stringRes(R.string.exportViewingKey_auth_use_case)
                                )
                        )
                    )
                    action.awaitCredentialReturn(appState, ::ownsReviewedKey)
                } catch (_: BiometricsFailureException) {
                    false
                } catch (_: BiometricsCancelledException) {
                    false
                }
            }
        }
    }

    private fun onShareClick(permission: SensitiveReveal.Permission?, action: WalletDisclosureAction?) {
        val canShare = {
            action?.permits() == true && ownsReviewedKey() && reveal.permits(permission)
        }
        viewModelScope.launch {
            val key = key.value ?: return@launch
            if (!canShare()) return@launch
            shareQR(
                qrData = key,
                shareText = stringRes(key),
                sharePickerText = stringRes(R.string.exportViewingKey_share_picker_title),
                filenamePrefix = shareFilePrefix,
                centerIcon = null,
                isAllowed = canShare,
            )
        }
    }

    override fun onCleared() {
        getVK.endReview(args.reviewId)
        deleteSharedQRImages(shareFilePrefix)
        super.onCleared()
    }

    fun onBack() {
        reveal.hide()
        getVK.endReview(args.reviewId)
        navigationRouter.backFrom(sourceEntryId)
    }

    private enum class Tab {
        QR,
        KEY
    }

    private val Tab.titleRes: Int
        get() =
            when (this) {
                Tab.QR -> R.string.exportViewingKey_tab_qr
                Tab.KEY -> R.string.exportViewingKey_tab_key
            }

    private val VKType.titleRes: Int
        get() =
            when (this) {
                VKType.INCOMING -> R.string.exportViewingKey_detail_title_incoming
                VKType.FULL -> R.string.exportViewingKey_detail_title_full
            }

    private val VKType.subtitleRes: Int
        get() =
            when (this) {
                VKType.INCOMING -> R.string.exportViewingKey_detail_subtitle_incoming
                VKType.FULL -> R.string.exportViewingKey_detail_subtitle_full
            }
}

/**
 * Stands in for the key in the state while it is hidden, so the real key never reaches the composition before
 * biometrics pass (MOB-1376 rule, see `ZashiSeedText`); shaped like a key so the blurred picture looks right.
 */
private val HIDDEN_KEY_PLACEHOLDER = "*".repeat(HIDDEN_KEY_PLACEHOLDER_LENGTH)

private const val HIDDEN_KEY_PLACEHOLDER_LENGTH = 300
