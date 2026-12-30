package co.electriccoin.zcash.ui.screen.more

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.design.component.listitem.ListItemState
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.ExternalUrl
import co.electriccoin.zcash.ui.screen.about.AboutArgs
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookArgs
import co.electriccoin.zcash.ui.screen.advancedsettings.AdvancedSettingsArgs
import co.electriccoin.zcash.ui.screen.exchangerate.settings.ExchangeRateSettingsArgs
import co.electriccoin.zcash.ui.screen.hotfix.enhancement.EnhancementHotfixArgs
import co.electriccoin.zcash.ui.screen.hotfix.ephemeral.EphemeralHotfixArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import co.electriccoin.zcash.ui.screen.theme.settings.ThemeSettingsArgs
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class MoreVM(
    getVersionInfo: GetVersionInfoProvider,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    internal val installed = getVersionInfo()
    internal var showingHighlights by mutableStateOf(false)
        private set

    val state: StateFlow<MoreState> = MutableStateFlow(createState())

    private fun createState() =
        MoreState(
            version = stringRes(R.string.settings_version, installed.versionName),
            onBack = ::onBack,
            items =
                listOf(
                    ListItemState(
                        title = stringRes(R.string.settings_addressBook),
                        bigIcon = imageRes(R.drawable.ic_settings_address_book),
                        onClick = ::onAddressBookClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.integrations_redeemGift),
                        bigIcon = imageRes(R.drawable.ic_integrations_gift),
                        onClick = { navigationRouter.replace(ScanGiftCardArgs()) },
                    ),
                    ListItemState(
                        title = stringRes(R.string.currencyConversion_title),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_currency_conversion),
                        onClick = ::onCurrencyConversionClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_theme),
                        bigIcon = imageRes(R.drawable.ic_settings_theme),
                        onClick = ::onThemeClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_advanced),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings),
                        onClick = ::onAdvancedSettingsClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_whats_new),
                        bigIcon = imageRes(R.drawable.ic_settings_whats_new),
                        onClick = ::onWhatsNewClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.private_support_title),
                        bigIcon = imageRes(R.drawable.ic_settings_info),
                        onClick = { navigationRouter.forward(co.electriccoin.zcash.ui.screen.donation.DonationArgs()) }
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_about),
                        bigIcon = imageRes(R.drawable.ic_settings_info),
                        onClick = ::onAboutUsClick
                    ),
                ).toImmutableList(),
            onVersionLongClick = ::onVersionLongClick,
            onVersionDoubleClick = ::onVersionDoubleClick
        )

    private fun onCurrencyConversionClick() = navigationRouter.forward(ExchangeRateSettingsArgs)

    private fun onVersionLongClick() = navigationRouter.forward(EphemeralHotfixArgs(address = null))

    private fun onVersionDoubleClick() = navigationRouter.forward(EnhancementHotfixArgs)

    private fun onBack() = navigationRouter.back()


    private fun onAdvancedSettingsClick() = navigationRouter.forward(AdvancedSettingsArgs)

    private fun onThemeClick() = navigationRouter.forward(ThemeSettingsArgs)

    private fun onAboutUsClick() = navigationRouter.forward(AboutArgs)


    private fun onAddressBookClick() = navigationRouter.forward(AddressBookArgs)

    private fun onWhatsNewClick() {
        showingHighlights = true
    }

    internal fun closeHighlights() {
        showingHighlights = false
    }

    internal fun openHistory() {
        if (!showingHighlights) return
        closeHighlights()
        navigationRouter.forward(ExternalUrl("https://github.com/Codely-Solutions/zec-private/releases"))
    }
}
