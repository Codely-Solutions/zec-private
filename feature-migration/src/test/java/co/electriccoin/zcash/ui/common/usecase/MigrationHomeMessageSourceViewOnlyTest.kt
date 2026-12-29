package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.PercentDecimal
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.WalletSnapshot
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.WalletBalance
import co.electriccoin.zcash.ui.common.provider.HasSeenMigrationCompleteStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationUpgradeNoticeStorageProvider
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.flow.flowOf
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.migration.MigrationAttentionKind
import co.electriccoin.zcash.ui.screen.migration.complete.MigrationCompleteArgs
import co.electriccoin.zcash.ui.screen.migration.invalid.MigrationTransferInvalidArgs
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

    private val snapshots = MutableStateFlow<WalletSnapshot?>(null)
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val accounts = MutableStateFlow<List<WalletAccount>?>(null)

    private val sdk = mockk<GetOrchardMigrationSdkUseCase>()
    private val seen = mockk<HasSeenMigrationCompleteStorageProvider> { every { observe(any()) } returns flowOf(false) }
    private val notice = mockk<MigrationUpgradeNoticeStorageProvider> {
        every { observePending(any()) } returns flowOf(false)
    }

    @Test
    fun bannerUsesTheDisplayedAccountsOrchardFundsAndNoticeKeys() = runTest {
        val key = sdkAccount.accountUuid.toStorageKeyId()
        val balance = WalletBalance(Zatoshi(0L), Zatoshi(0L), Zatoshi(0L))
        val funds = balance.copy(available = Zatoshi(100_000_000L))
        val initial = zodl().copy(orchardBalance = funds, ironwoodBalance = balance)
        val rows = MutableStateFlow<WalletAccount>(initial)
        coEvery { sdk.fromHydratedAccounts(key) } returns null
        every { observeMigrationLiveReadout(key) } returns flowOf(null)
        val values = collectEmissions(source(initial, rows))
        assertEquals(MigrationHomeMessageData(isRunActive = false, accountKey = key), values.last())
        rows.value = initial.copy(orchardBalance = balance, ironwoodBalance = funds)
        runCurrent()
        assertEquals(null, values.last())
        verify { seen.observe(key) }
        verify { notice.observePending(key) }
        coVerify(exactly = 0) { sdk() }
    }

    @Test
    fun residueWaitsForScannedHeightEvenAfterSynced() = runTest {
        val key = sdkAccount.accountUuid.toStorageKeyId()
        val funds = WalletBalance(Zatoshi(500_000L), Zatoshi(0L), Zatoshi(0L))
        coEvery { sdk.fromHydratedAccounts(key) } returns null
        every { observeMigrationLiveReadout(key) } returns flowOf(null)
        val synced = WalletSnapshot(
            isChainTipFresh = true,
            status = Synchronizer.Status.SYNCED,
            progress = PercentDecimal(1f),
            synchronizerError = null,
            isSpendable = true,
            restoringState = WalletRestoringState.SYNCING,
        )
        snapshots.value = synced
        val account = zodl().copy(orchardBalance = funds)
        accounts.value = listOf(account)
        val source = source(account)
        val values = collectEmissions(source)
        assertEquals(null, values.last())
        snapshots.value = synced.copy(blocksRemaining = 1L)
        runCurrent()
        assertEquals(null, values.last())
        snapshots.value = synced.copy(blocksRemaining = 0L)
        runCurrent()
        val data = values.last() as MigrationHomeMessageData
        assertEquals(true, data.isResidueOnly)
        val banner = source.createMessageState(data) as MigrationMessageState
        requireNotNull(banner.onClick).invoke()
        verify(exactly = 1) { router.forward(MigrationCompleteArgs(true, key)) }
        snapshots.value = synced.copy(blocksRemaining = 2L)
        banner.onButtonClick()
        verify(exactly = 1) { router.forward(MigrationCompleteArgs(true, key)) }
        runCurrent()
        assertEquals(null, values.last())
    }

    @Test
    fun staleRecoveryBannerCannotOpenAnotherAccount() {
        val account = zodl()
        accounts.value = listOf(account)
        val data = MigrationHomeMessageData(
            isRunActive = true,
            accountKey = sdkAccount.accountUuid.toStorageKeyId(),
            attentionKind = MigrationAttentionKind.PLAN_UPDATE,
        )
        val message = source(account).createMessageState(data) as MigrationMessageState
        message.onButtonClick()
        accounts.value = listOf(mockk<WalletAccount> {
            every { isSelected } returns true
            every { isSpendable } returns true
            every { this@mockk.sdkAccount } returns Account.new(AccountUuid.new(ByteArray(16)))
        })
        message.onClick?.invoke()
        message.onButtonClick()
        verify(exactly = 1) { router.forward(MigrationTransferInvalidArgs) }
    }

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

    private fun source(account: WalletAccount, rows: MutableStateFlow<WalletAccount> = MutableStateFlow(account)) =
        MigrationHomeMessageSourceImpl(
            context = RuntimeEnvironment.getApplication(),
            accountDataSource =
                mockk<AccountDataSource> {
                    every { selectedAccount } returns rows
                    every { allAccounts } returns accounts
                },
            getOrchardMigrationSdk = sdk,
            observeMigrationLiveReadout = observeMigrationLiveReadout,
            walletSnapshotDataSource = mockk { every { observe() } returns snapshots },
            hasSeenMigrationCompleteStorageProvider = seen,
            isBackgroundExecutionAvailableProvider = mockk(relaxed = true),
            navigationRouter = router,
            migrationUpgradeNoticeStorageProvider = notice,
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
