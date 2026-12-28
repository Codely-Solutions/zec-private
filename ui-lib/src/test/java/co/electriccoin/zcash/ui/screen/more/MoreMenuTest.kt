package co.electriccoin.zcash.ui.screen.more

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.VersionInfoFixture
import co.electriccoin.zcash.ui.screen.about.AboutArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals

class MoreMenuTest {
    @Test
    fun settingsKeepAllActionsAndOpenTheGiftScannerWithoutAnIntermediateMenu() {
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = MoreVM(mockk { every { this@mockk() } returns VersionInfoFixture.new() }, router)
        val items = vm.state.value.items
        val expected = listOf(
            R.string.settings_addressBook, R.string.integrations_redeemGift, R.string.currencyConversion_title,
            R.string.settings_theme, R.string.settings_advanced, R.string.settings_whats_new,
            R.string.private_support_title, R.string.settings_about,
        )
        assertEquals(expected.map { stringRes(it) }.toSet(), items.map { it.title }.toSet())
        items.single { it.title == stringRes(R.string.integrations_redeemGift) }.onClick?.invoke()
        verify(exactly = 1) { router.replace(ScanGiftCardArgs()) }
        items.single { it.title == stringRes(R.string.settings_about) }.onClick?.invoke()
        verify(exactly = 1) { router.forward(AboutArgs) }
    }
}
