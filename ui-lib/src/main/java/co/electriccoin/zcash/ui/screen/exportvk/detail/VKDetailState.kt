package co.electriccoin.zcash.ui.screen.exportvk.detail

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.SegmentedControlItem
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes

internal data class VKDetailState(
    val title: StringResource,
    val subtitle: StringResource,
    val tabs: List<SegmentedControlItem>,
    val content: VKContentState,
    val secondaryButton: ButtonState,
    val primaryButton: ButtonState,
    val onBack: () -> Unit,
) {
    companion object {
        val preview =
            preview(
                content =
                    VKContentState.Qr(
                        data = PREVIEW_KEY,
                        contentDescription = stringRes(R.string.exportViewingKey_hidden_content_description),
                        hiddenLabel = stringRes(R.string.exportViewingKey_reveal),
                        isRevealed = false
                    )
            )

        val previewRevealedQr =
            preview(
                content =
                    VKContentState.Qr(
                        data = PREVIEW_KEY,
                        contentDescription = stringRes(R.string.exportViewingKey_hidden_content_description),
                        hiddenLabel = stringRes(R.string.exportViewingKey_reveal),
                        isRevealed = true
                    )
            )

        val previewHiddenKey =
            preview(
                content =
                    VKContentState.Key(
                        data = PREVIEW_KEY,
                        contentDescription = stringRes(R.string.exportViewingKey_hidden_content_description),
                        hiddenLabel = stringRes(R.string.exportViewingKey_reveal),
                        isRevealed = false
                    ),
                selectedTab = 1
            )

        val previewRevealedKey =
            preview(
                content =
                    VKContentState.Key(
                        data = PREVIEW_KEY,
                        contentDescription = stringRes(R.string.exportViewingKey_hidden_content_description),
                        hiddenLabel = stringRes(R.string.exportViewingKey_reveal),
                        isRevealed = true
                    ),
                selectedTab = 1
            )

        private fun preview(
            content: VKContentState,
            selectedTab: Int = 0,
        ) = VKDetailState(
            title = stringRes(R.string.exportViewingKey_detail_title_full),
            subtitle = stringRes(R.string.exportViewingKey_detail_subtitle_full, stringRes("Keystone")),
            tabs =
                listOf(
                    SegmentedControlItem(
                        text = stringRes(R.string.exportViewingKey_tab_qr),
                        isSelected = selectedTab == 0,
                        onClick = {}
                    ),
                    SegmentedControlItem(
                        text = stringRes(R.string.exportViewingKey_tab_key),
                        isSelected = selectedTab == 1,
                        onClick = {}
                    ),
                ),
            content = content,
            secondaryButton =
                ButtonState(
                    text = stringRes(R.string.exportViewingKey_share),
                    icon = R.drawable.ic_share,
                    isEnabled = content.isRevealed
                ),
            primaryButton =
                ButtonState(
                    text = stringRes(
                        if (content.isRevealed) R.string.exportViewingKey_hide else R.string.exportViewingKey_reveal
                    ),
                    icon = if (content.isRevealed) R.drawable.ic_seed_hide else R.drawable.ic_seed_show
                ),
            onBack = {}
        )
    }
}

internal sealed interface VKContentState {
    val data: String
    val contentDescription: StringResource
    val hiddenLabel: StringResource
    val isRevealed: Boolean

    data class Qr(
        override val data: String,
        override val contentDescription: StringResource,
        override val hiddenLabel: StringResource,
        override val isRevealed: Boolean
    ) : VKContentState

    data class Key(
        override val data: String,
        override val contentDescription: StringResource,
        override val hiddenLabel: StringResource,
        override val isRevealed: Boolean,
    ) : VKContentState
}

private const val PREVIEW_KEY =
    "uview1qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqq" +
        "qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqq"
