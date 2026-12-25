package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.MigrationHomeMessage
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.common.repository.MigrationHomeMessageData
import co.electriccoin.zcash.ui.screen.home.migration.MigrationBannerPhase
import co.electriccoin.zcash.ui.screen.home.migration.MigrationMessageState
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A view-only account cannot migrate its funds, so the migration home banner stays empty for it and
 * the source never reads the engine's migration state on its behalf.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
@OptIn(ExperimentalCoroutinesApi::class)
class MigrationHomeMessageSourceViewOnlyTest {
    private val sdkAccount = Account.new(AccountUuid.new(ByteArray(16) { it.toByte() }))

    private val observeMigrationLiveReadout = mockk<ObserveMigrationLiveReadoutUseCase>(relaxed = true)

    @Test
    fun aViewOnlyAccountGetsNoMigrationBanner() =
        runTest {
            val emissions = collectEmissions(source(viewOnly()))

            assertEquals(listOf(null), emissions)
            verify(exactly = 0) { observeMigrationLiveReadout(any()) }
        }

    @Test
    fun aSpendableAccountStillHasItsMigrationStateRead() =
        runTest {
            collectEmissions(source(zodl()))

            verify(exactly = 1) { observeMigrationLiveReadout(any()) }
        }

    @Test
    fun onlyTheEngineCanDeclareCompletion() {
        val home = source(zodl())
        fun banner(data: MigrationHomeMessageData) = home.createMessageState(data) as MigrationMessageState
        val unknown = MigrationHomeMessageData(isRunActive = true)
        assertEquals("Tap to review the details", banner(unknown).progressLabel)
        val partial = unknown.copy(completedCount = 1, totalCount = 2)
        assertEquals("Sent 1 of 2 transfers", banner(partial).progressLabel)
        val sent = partial.copy(completedCount = 2, confirmedCount = 1)
        val pending = banner(sent)
        assertEquals(MigrationBannerPhase.IN_PROGRESS, pending.phase)
        assertEquals("All transfers sent (2) · Waiting for confirmation", pending.progressLabel)
        assertEquals(50f, pending.progressPercent)
        val mined = sent.copy(confirmedCount = 2)
        assertEquals("All transfers confirmed (2)", banner(mined).progressLabel)
        assertEquals(MigrationBannerPhase.COMPLETE, banner(mined.copy(isComplete = true)).phase)
    }

    @Test
    @Config(qualifiers = "es")
    fun pendingTransfersAreLocalized() {
        val sent = MigrationHomeMessageData(isRunActive = true, completedCount = 1, totalCount = 1)
        val banner = source(zodl()).createMessageState(sent) as MigrationMessageState
        assertEquals("Transferencias enviadas (1) · Esperando confirmación", banner.progressLabel)
    }

    private fun TestScope.collectEmissions(source: MigrationHomeMessageSourceImpl): List<MigrationHomeMessage?> {
        val emissions = mutableListOf<MigrationHomeMessage?>()
        backgroundScope.launch { source.observe().toList(emissions) }
        runCurrent()
        return emissions
    }

    private fun source(account: WalletAccount) =
        MigrationHomeMessageSourceImpl(
            context = RuntimeEnvironment.getApplication(),
            accountDataSource =
                mockk<AccountDataSource> {
                    every { selectedAccount } returns MutableStateFlow(account)
                },
            getOrchardMigrationSdk = mockk(relaxed = true),
            observeMigrationLiveReadout = observeMigrationLiveReadout,
            getOrchardBalance = mockk(relaxed = true),
            walletSnapshotDataSource = mockk(relaxed = true),
            hasSeenMigrationCompleteStorageProvider = mockk(relaxed = true),
            isBackgroundExecutionAvailableProvider = mockk(relaxed = true),
            navigationRouter = mockk(relaxed = true),
            migrationUpgradeNoticeStorageProvider = mockk(relaxed = true),
        )

    private fun zodl() =
        ZodlAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            saplingAddress = "s",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
        )

    private fun viewOnly() =
        ViewOnlyAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
            name = stringRes("Savings"),
            customName = "Savings",
            icon = 0,
        )
}
