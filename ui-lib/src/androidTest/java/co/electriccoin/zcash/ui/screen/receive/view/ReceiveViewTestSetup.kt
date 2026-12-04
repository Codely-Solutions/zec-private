package co.electriccoin.zcash.ui.screen.receive.view

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import cash.z.ecc.android.sdk.fixture.WalletAddressFixture
import co.electriccoin.zcash.receive.ReceiveAddresses
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.ZashiMainTopAppBarStateFixture
import co.electriccoin.zcash.ui.screen.receive.ReceiveState
import co.electriccoin.zcash.ui.screen.receive.ReceiveView
import java.util.concurrent.atomic.AtomicInteger

class ReceiveViewTestSetup(
    private val composeTestRule: ComposeContentTestRule,
) {
    private val onSettingsCount = AtomicInteger(0)

    fun getOnSettingsCount(): Int {
        composeTestRule.waitForIdle()
        return onSettingsCount.get()
    }

    init {
        composeTestRule.setContent {
            ZcashTheme {
                ZcashTheme {
                    ReceiveView(
                        state = ReceiveState.Ready(
                            addresses = ReceiveAddresses(
                                WalletAddressFixture.UNIFIED_ADDRESS_STRING,
                                transparent = null,
                            ),
                            icon = imageRes(R.drawable.ic_zec_round_full),
                            shieldedTitle = stringRes("Zodl"),
                            transparentTitle = stringRes("Transparent"),
                            isSoftwareAccount = true,
                            onAction = { _, _ -> },
                            onBack = {},
                        ),
                        appBarState =
                            ZashiMainTopAppBarStateFixture.new(
                                settingsButton =
                                    IconButtonState(
                                        icon = co.electriccoin.zcash.ui.design.R.drawable.ic_app_bar_settings,
                                        contentDescription =
                                            stringRes(R.string.scan_openSettings),
                                    ) {
                                        onSettingsCount.incrementAndGet()
                                    }
                            )
                    )
                }
            }
        }
    }
}
