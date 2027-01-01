package co.electriccoin.zcash.ui.screen.exportvk.detail

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.usecase.DeleteSharedQRImagesUseCase
import co.electriccoin.zcash.ui.common.usecase.AccountViewingKey
import co.electriccoin.zcash.ui.common.usecase.GetVKUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareViewingKeyText
import co.electriccoin.zcash.ui.common.usecase.VK_QR_FILENAME_PREFIX
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.SegmentedControlItem
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Suppress("TooManyFunctions")
internal class VKDetailVM(
    private val args: VKDetailArgs,
    private val getVK: GetVKUseCase,
    private val access: AppAccessSession,
    private val shareQR: ShareQRUseCase,
    private val shareText: ShareViewingKeyText,
    private val deleteSharedQRImages: DeleteSharedQRImagesUseCase,
    private val biometricRepository: BiometricRepository,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    private val qrPrefix = VK_QR_FILENAME_PREFIX + java.util.UUID.randomUUID() + "_"

    private class Selection(key: AccountViewingKey?) {
        val material = key?.material
        val accountName = key?.accountName
    }

    private val key = MutableStateFlow<Selection?>(null)

    private class Approval(val valid: () -> Boolean)

    private val reveal = MutableStateFlow<Approval?>(null)
    private var prompt: Any? = null
    private var authenticating = false

    private class Page(val tab: Tab)

    private val tab = MutableStateFlow(Page(Tab.QR))

    val state =
        combine(key, reveal, tab) { key, grant, tab ->
            key?.let { createState(it, grant?.takeIf { it === reveal.value && it.valid() }, tab) }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    init {
        viewModelScope.launch {
            var initial = true
            getVK.observe(args.type).collect { loaded ->
                hide()
                if (initial && loaded == null) navigationRouter.back()
                if (!initial || loaded != null) key.value = Selection(loaded)
                initial = false
            }
        }
        viewModelScope.launch {
            merge(access.grantChanges(), getVK.selectionChecks).collect {
                if (reveal.value?.valid() == false) hide()
            }
        }
    }

    private fun createState(
        selection: Selection,
        grant: Approval?,
        page: Page
    ): VKDetailState =
        VKDetailState(
            title = stringRes(args.type.titleRes),
            subtitle = selection.accountName?.let { stringRes(args.type.subtitleRes, it) }
                ?: stringRes(R.string.exportViewingKey_unavailable),
            tabs =
                Tab.entries.map { item ->
                    SegmentedControlItem(
                        text = stringRes(item.titleRes),
                        isSelected = item == page.tab,
                        onClick = { onTabClick(item) }
                    )
                },
            content = createContent(selection.material.orEmpty(), grant != null, page.tab),
            disclaimer = stringRes(disclaimerRes(page.tab)),
            secondaryButton = createShareButton(grant, page),
            primaryButton = createRevealButton(grant, selection),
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

    private fun createShareButton(grant: Approval?, page: Page) =
        ButtonState(
            text = stringRes(R.string.exportViewingKey_share),
            icon = R.drawable.ic_share,
            isEnabled = grant != null,
            onClick = { if (grant != null) onShareClick(grant, page) }
        )

    private fun createRevealButton(grant: Approval?, selection: Selection): ButtonState {
        val isRevealed = grant != null
        return ButtonState(
            text =
                if (isRevealed) {
                    stringRes(R.string.exportViewingKey_hide)
                } else {
                    stringRes(R.string.exportViewingKey_reveal)
                },
            icon = if (isRevealed) R.drawable.ic_seed_hide else R.drawable.ic_seed_show,
            hapticFeedbackType = if (isRevealed) HapticFeedbackType.Confirm else null,
            isEnabled = selection.material != null,
            onClick = {
                if (grant != null) {
                    if (reveal.value === grant) hide()
                } else {
                    onRevealClick(selection)
                }
            }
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

    private fun onTabClick(selected: Tab) = tab.update { if (it.tab == selected) it else Page(selected) }

    private suspend fun confirmOwner(): Approval? {
        val unlocked = access.capture()
        val expected = key.value?.material
        if (unlocked == null || expected == null) return null
        return getVK.confirm(args.type, expected)?.let { owner ->
            Approval { unlocked() && owner.canOperate() && key.value?.material == expected }
        }
    }

    private fun onRevealClick(selection: Selection) =
        viewModelScope.launch {
            if (key.value !== selection || reveal.value != null || prompt != null) return@launch
            val request = Any()
            prompt = request
            try {
                val approval = confirmOwner() ?: return@launch
                if (prompt !== request || !approval.valid()) return@launch
                authenticating = true
                biometricRepository.requestBiometrics(
                    BiometricRequest(
                        message =
                            stringRes(
                                R.string.authentication_system_ui_subtitle,
                                stringRes(R.string.exportViewingKey_auth_use_case)
                            )
                    )
                )
                if (prompt === request && approval.valid()) reveal.value = approval
            } catch (_: BiometricsFailureException) {
                if (prompt === request) hide()
            } catch (_: BiometricsCancelledException) {
                if (prompt === request) hide()
            } finally {
                if (prompt === request) {
                    authenticating = false
                    prompt = null
                }
            }
        }

    // BiometricActivity pauses this screen while the original prompt is still pending.
    fun onPause() {
        if (!authenticating) prompt = null
        reveal.value = null
    }

    fun hide() {
        authenticating = false
        prompt = null
        reveal.value = null
    }

    private fun onShareClick(grant: Approval, page: Page) =
        viewModelScope.launch {
            val key = key.value?.material ?: return@launch
            val allowed = { tab.value === page && reveal.value === grant && grant.valid() }
            if (!allowed()) return@launch
            if (page.tab == Tab.KEY) {
                shareText(key, allowed)
                return@launch
            }
            shareQR(
                qrData = key,
                shareText = null,
                sharePickerText = stringRes(R.string.exportViewingKey_share_picker_title),
                filenamePrefix = qrPrefix,
                centerIcon = null,
                isAllowed = allowed,
            )
        }

    override fun onCleared() {
        hide()
        deleteSharedQRImages(qrPrefix)
        super.onCleared()
    }

    private fun onBack() {
        hide()
        navigationRouter.back()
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
