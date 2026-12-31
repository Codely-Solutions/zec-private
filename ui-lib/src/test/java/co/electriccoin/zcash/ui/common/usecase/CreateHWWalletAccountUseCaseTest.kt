package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.exception.InitializeException
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.ledger.LedgerAccountImporter
import co.electriccoin.zcash.ui.common.model.LedgerPairingMissingException
import co.electriccoin.zcash.ui.common.model.ViewOnlyPendingImportMissingException
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyAccountImporter
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import com.keystone.module.ZcashAccount
import com.keystone.module.ZcashAccounts
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The single vendor branch of the shared enrollment flow: a Keystone enrollment resolves its scan and
 * goes through the Keystone import, a Ledger enrollment goes straight to the Ledger one and returns
 * to the root when its pairing went missing, a view-only enrollment hands its birthday to the
 * view-only importer, which goes on to name the account, and returns to the root when its pending
 * key went missing, and none is ready when what it needs is
 * gone.
 */
class CreateHWWalletAccountUseCaseTest {
    private val birthday = BlockHeight.new(2_500_000L)

    @Test
    fun identicalKeystoneRescanDuringImportDoesNotSelectOrNavigateForTheOldScan() = runTest {
        val pending = PendingKeystoneAccounts()
        val account = mockk<ZcashAccount>(relaxed = true)
        val scan = mockk<ZcashAccounts>(relaxed = true) { every { accounts } returns listOf(account) }
        val old = pending.begin(scan)
        val router = mockk<NavigationRouter>(relaxed = true) { every { origins } returns null }
        val sync = mockk<SynchronizerProvider>(relaxed = true)
        val data = mockk<AccountDataSource>(relaxed = true)
        lateinit var replacement: String
        coEvery { data.importKeystoneAccount(any(), any(), any(), any()) } coAnswers {
            replacement = pending.begin(scan)
            mockk<Account>()
        }

        CreateKeystoneAccountUseCase(data, sync, router, pending)(scan, account, birthday, old)

        assertTrue(pending.get(replacement) === scan)
        coVerify(exactly = 0) { data.selectImportedAccount(any<Account>(), any()) }
        verify(exactly = 1) { sync.resetSynchronizer() }
        verify(exactly = 0) { router.replaceAll(*anyVararg()) }
    }

    @Test
    fun expiredScanReturnsHomeWithoutImporting() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true) { every { origins } returns null }
        val create = mockk<CreateKeystoneAccountUseCase>(relaxed = true)
        useCase(expired = true, navigationRouter = router, createKeystoneAccount = create)(
            HWWalletEnrollment.Keystone(SCAN),
            birthday,
        )
        verify(exactly = 1) { router.backToRoot() }
        coVerify(exactly = 0) { create(any(), any(), any(), any()) }
    }

    @Test
    fun aKeystoneEnrollmentImportsThroughTheKeystoneUseCase() =
        runTest {
            val account = mockk<ZcashAccount>()
            val accounts = mockk<ZcashAccounts> { every { this@mockk.accounts } returns listOf(account) }
            val createKeystoneAccount = mockk<CreateKeystoneAccountUseCase>(relaxed = true)
            val ledgerAccountImporter = mockk<LedgerAccountImporter>(relaxed = true)
            val useCase =
                useCase(
                    scanned = accounts,
                    createKeystoneAccount = createKeystoneAccount,
                    ledgerAccountImporter = ledgerAccountImporter,
                )

            useCase(HWWalletEnrollment.Keystone(SCAN), birthday)

            coVerify(exactly = 1) { createKeystoneAccount.invoke(accounts, account, birthday, SCAN) }
            coVerify(exactly = 0) { ledgerAccountImporter.importAccount(any(), any()) }
        }

    @Test
    fun aLedgerEnrollmentImportsThroughTheLedgerUseCase() =
        runTest {
            val createKeystoneAccount = mockk<CreateKeystoneAccountUseCase>(relaxed = true)
            val ledgerAccountImporter = mockk<LedgerAccountImporter>(relaxed = true)
            val useCase =
                useCase(
                    createKeystoneAccount = createKeystoneAccount,
                    ledgerAccountImporter = ledgerAccountImporter,
                )

            useCase(HWWalletEnrollment.Ledger("pair"), birthday)

            coVerify(exactly = 1) { ledgerAccountImporter.importAccount("pair", birthday) }
            coVerify(exactly = 0) { createKeystoneAccount.invoke(any(), any(), any(), any()) }
        }

    @Test
    fun aLedgerPairingLostBeforeTheImportReturnsToTheRootInsteadOfFailing() =
        runTest {
            val ledgerAccountImporter =
                mockk<LedgerAccountImporter>(relaxed = true) {
                    coEvery { importAccount(any(), any()) } throws LedgerPairingMissingException()
                }
            val navigationRouter = mockk<NavigationRouter>(relaxed = true) { every { origins } returns null }
            val useCase = useCase(ledgerAccountImporter = ledgerAccountImporter, navigationRouter = navigationRouter)

            useCase(HWWalletEnrollment.Ledger("pair"), birthday)

            verify(exactly = 1) { navigationRouter.backToRoot() }
        }

    @Test
    fun aSuccessfulLedgerImportStaysOnTheFlow() =
        runTest {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true) { every { origins } returns null }

            useCase(navigationRouter = navigationRouter)(HWWalletEnrollment.Ledger("pair"), birthday)

            verify(exactly = 0) { navigationRouter.backToRoot() }
        }

    @Test
    fun aViewOnlyEnrollmentHandsItsBirthdayToTheViewOnlyImporter() =
        runTest {
            val createKeystoneAccount = mockk<CreateKeystoneAccountUseCase>(relaxed = true)
            val ledgerAccountImporter = mockk<LedgerAccountImporter>(relaxed = true)
            val viewOnlyAccountImporter = mockk<ViewOnlyAccountImporter>(relaxed = true)
            val navigationRouter = mockk<NavigationRouter>(relaxed = true) { every { origins } returns null }
            val useCase =
                useCase(
                    createKeystoneAccount = createKeystoneAccount,
                    ledgerAccountImporter = ledgerAccountImporter,
                    viewOnlyAccountImporter = viewOnlyAccountImporter,
                    navigationRouter = navigationRouter,
                )

            useCase(HWWalletEnrollment.ViewOnly("test"), birthday)

            verify(exactly = 1) { viewOnlyAccountImporter.continueWithBirthday("test", birthday) }
            coVerify(exactly = 0) { ledgerAccountImporter.importAccount(any(), any()) }
            coVerify(exactly = 0) { createKeystoneAccount.invoke(any(), any(), any(), any()) }
            verify(exactly = 0) { navigationRouter.backToRoot() }
        }

    @Test
    fun aViewOnlyKeyLostBeforeTheImportReturnsToTheRootInsteadOfFailing() =
        runTest {
            val viewOnlyAccountImporter =
                mockk<ViewOnlyAccountImporter>(relaxed = true) {
                    every { continueWithBirthday(any(), any()) } throws ViewOnlyPendingImportMissingException()
                }
            val navigationRouter = mockk<NavigationRouter>(relaxed = true) { every { origins } returns null }
            val useCase =
                useCase(viewOnlyAccountImporter = viewOnlyAccountImporter, navigationRouter = navigationRouter)

            useCase(HWWalletEnrollment.ViewOnly("test"), birthday = null)

            verify(exactly = 1) { navigationRouter.backToRoot() }
        }

    @Test
    fun aKeystoneScanWithNoAccountsFailsInsteadOfImportingNothing() =
        runTest {
            val accounts = mockk<ZcashAccounts> { every { this@mockk.accounts } returns emptyList() }
            val useCase = useCase(scanned = accounts)

            assertFailsWith<InitializeException.NoAccountLoaded> {
                useCase(HWWalletEnrollment.Keystone(SCAN), birthday = null)
            }
        }

    @Test
    fun readinessFollowsWhatEachVendorNeeds() {
        val withAccounts = mockk<ZcashAccounts> { every { accounts } returns listOf(mockk()) }
        val withoutAccounts = mockk<ZcashAccounts> { every { accounts } returns emptyList() }

        assertTrue(useCase(scanned = withAccounts).isReady(HWWalletEnrollment.Keystone(SCAN)))
        assertFalse(useCase(scanned = withoutAccounts).isReady(HWWalletEnrollment.Keystone(SCAN)))
        assertFalse(
            useCase(expired = true).isReady(HWWalletEnrollment.Keystone(SCAN))
        )

        assertTrue(useCase(hasPendingPairing = true).isReady(HWWalletEnrollment.Ledger("pair")))
        assertFalse(useCase(hasPendingPairing = false).isReady(HWWalletEnrollment.Ledger("pair")))

        assertTrue(useCase(hasPendingViewOnlyImport = true).isReady(HWWalletEnrollment.ViewOnly("test")))
        assertFalse(useCase(hasPendingViewOnlyImport = false).isReady(HWWalletEnrollment.ViewOnly("test")))
    }

    private fun useCase(
        scanned: ZcashAccounts = mockk { every { accounts } returns listOf(mockk()) },
        expired: Boolean = false,
        hasPendingPairing: Boolean = true,
        hasPendingViewOnlyImport: Boolean = true,
        createKeystoneAccount: CreateKeystoneAccountUseCase = mockk(relaxed = true),
        ledgerAccountImporter: LedgerAccountImporter = mockk(relaxed = true),
        viewOnlyAccountImporter: ViewOnlyAccountImporter = mockk(relaxed = true),
        navigationRouter: NavigationRouter = mockk(relaxed = true),
    ) = CreateHWWalletAccountUseCase(
        pending = mockk(relaxed = true) {
            every { this@mockk.get(SCAN) } returns if (expired) null else scanned
        },
        createKeystoneAccount = createKeystoneAccount,
        ledgerAccountImporter =
            ledgerAccountImporter.also {
                every { it.hasPendingPairing("pair") } returns hasPendingPairing
            },
        viewOnlyAccountImporter =
            viewOnlyAccountImporter.also {
                every { it.hasPendingImport("test") } returns hasPendingViewOnlyImport
            },
        navigationRouter = navigationRouter,
    )
}

private const val SCAN = "scan"
