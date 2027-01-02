package co.electriccoin.zcash.ui.common.usecase

import android.content.Intent
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.ExternalUrl
import io.mockk.slot
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.screen.swap.mismatch.SwapQuoteMismatchArgs
import co.electriccoin.zcash.ui.screen.error.ReportStatus
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportArgs
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportVM
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwapSupportHandoffTest {
    private fun asset(ticker: String) = mockk<SimpleSwapAsset> {
        every { tokenTicker } returns ticker
        every { chainName } returns stringRes("Example")
    }

    @Test
    fun rejectedQuoteSharesOnlyTheMismatchAfterTheFinalPermissionCheck() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val app = shadowOf(context)
        val args = SwapQuoteMismatchArgs(
            "near", SwapMode.EXACT_OUTPUT, "ZEC", "ZEC", "TEST", "test",
            SwapQuoteMismatchType.OUTPUT_AMOUNT, "test-deposit",
        )
        val diagnostics = mockk<GetSupportUseCase>()
        val access = AppAccessSession().apply { unlock() }
        val chains = mockk<BlockchainProvider> {
            every { getBlockchain("test") } returns mockk { every { chainName } returns stringRes("Example") }
        }
        val reports = SendEmailUseCase(context, diagnostics, chains, access, mockk(relaxed = true))
        var checks = 0
        assertFalse(reports.shareMismatch(args) { ++checks == 1 })
        assertNull(app.nextStartedActivity)
        assertTrue(reports.shareMismatch(args) { true })
        val chooser = app.nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val shared = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        val expected = swapQuoteMismatchReportBody(args) { stringRes("Example") }.getString(context)
        assertEquals(expected, shared.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(shared.hasExtra(Intent.EXTRA_EMAIL))
        coVerify(exactly = 0) { diagnostics() }
    }

    @Test
    fun savedReportRequiresTheOriginalVisitAndCommittedSelectionThroughChooserLaunch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val context = RuntimeEnvironment.getApplication()
            val app = shadowOf(context)
            val saved = mockk<TransactionSwapMetadata> {
                every { depositAddress } returns "test-deposit"
                every { origin } returns asset("ZEC")
                every { destination } returns asset("TEST")
            }
            val tracked = TrackedSwap(saved, mockk(), 0L) { true }
            val metadata = mockk<MetadataRepository>()
            val accounts = mockk<AccountDataSource>(relaxed = true)
            val diagnostics = mockk<GetSupportUseCase>()
            var permitted = true
            coEvery { metadata.trackedSwap("test-deposit") } returns null
            coEvery { accounts.confirmSelection(tracked.account) } returns ConfirmedAccountSelection { permitted }
            val router = mockk<NavigationRouter>(relaxed = true)
            val access = AppAccessSession().apply { unlock() }
            val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
            val vm = SwapSupportVM(
                SwapSupportArgs("test-deposit"), metadata, accounts, access, WalletWriteAccess(), router, copy,
                SendEmailUseCase(context, diagnostics, mockk(), access, mockk()),
            )
            val visit = ScreenVisit()
            val state = vm.state("support", visit, ReportStatus.READY)
            assertTrue(state.message.getString(context).contains("NEAR"))
            val report = state.reportIssueButton.onClick
            report()
            runCurrent()
            assertEquals(ReportStatus.FAILED, vm.status.value)
            verify(exactly = 0) { router.custom(any()) }

            coEvery { metadata.trackedSwap("test-deposit") } throws kotlinx.coroutines.CancellationException()
            report()
            runCurrent()
            assertEquals(ReportStatus.FAILED, vm.status.value)
            assertNull(app.nextStartedActivity)

            coEvery { metadata.trackedSwap("test-deposit") } returns tracked
            every { saved.destination } answers {
                permitted = false
                asset("TEST")
            }
            report()
            runCurrent()
            assertNull(app.nextStartedActivity)
            verify(exactly = 0) { router.custom(any()) }

            permitted = true
            every { saved.destination } returns asset("TEST")
            report()
            report()
            runCurrent()
            val chooser = app.nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val shared = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            val text = shared.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val expected = context.getString(
                R.string.transaction_detail_support_email_body, "test-deposit", "ZEC - Example", "TEST - Example",
            )
            assertEquals(expected, text)
            assertFalse(shared.hasExtra(Intent.EXTRA_EMAIL))
            assertNull(app.nextStartedActivity)
            verify(exactly = 1) { router.custom(any()) }
            io.mockk.clearMocks(router, answers = false)
            every { saved.provider } returns "other"
            state.openSupport()
            runCurrent()
            verify(exactly = 0) { router.custom(any()) }
            every { saved.provider } returns "near"
            permitted = false
            state.copyAddress()
            runCurrent()
            verify(exactly = 0) { copy(any()) }
            permitted = true
            state.copyAddress()
            runCurrent()
            verify(exactly = 1) { copy("test-deposit") }
            assertNull(app.nextStartedActivity)
            state.openSupport()
            runCurrent()
            val launch = slot<(NavBackStackEntry?) -> NavigationCommand?>()
            verify(exactly = 1) { router.custom(capture(launch)) }
            val entry = mockk<NavBackStackEntry> { every { id } returns "support" }
            val pending = launch.captured(entry) as NavigationCommand.FromEntry
            val command = pending.resolve(entry) as NavigationCommand.Forward
            assertEquals(ExternalUrl("https://near.com/support"), command.routes.single())
            access.lock()
            assertNull(pending.resolve(entry))
            access.unlock()
            state.copyAddress()
            runCurrent()
            val fresh = vm.state("support", visit, ReportStatus.READY)
            visit.end()
            fresh.copyAddress()
            runCurrent()
            verify(exactly = 1) { copy(any()) }
            report()
            runCurrent()
            coVerify(exactly = 0) { diagnostics() }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
