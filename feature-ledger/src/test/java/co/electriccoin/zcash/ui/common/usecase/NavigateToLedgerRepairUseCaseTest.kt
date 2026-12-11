package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepositoryImpl
import co.electriccoin.zcash.ui.screen.connectledger.connect.LedgerConnectArgs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pair Ledger on the sign sheet ends the session and opens the connect flow with the selected
 * account, and its stored index, as the target of pairing again.
 */
class NavigateToLedgerRepairUseCaseTest {
    private val enrollment = LedgerEnrollmentFixture()

    @Test
    fun aRepairFinishingAfterItsSigningVisitIsRevokedDoesNotStageNavigation() = runTest {
        val started = CompletableDeferred<Unit>()
        val account = CompletableDeferred<WalletAccount>()
        val target = LedgerRepairTargetRepositoryImpl()
        val cancel = mockk<CancelLedgerSigningUseCase>(relaxed = true)
        val router = mockk<NavigationRouter>(relaxed = true)
        val repair = NavigateToLedgerRepairUseCase(
            accountDataSource = mockk {
                coEvery { getSelectedAccount() } coAnswers {
                    started.complete(Unit)
                    account.await()
                }
            },
            ledgerRepairTargetRepository = target,
            cancelLedgerSigning = cancel,
            navigationRouter = router,
            walletEnrollment = enrollment.access,
        )
        var current = true
        val pending = launch { repair("sign") { current } }
        started.await()
        current = false
        account.complete(mockk<LedgerAccount>())
        pending.join()

        assertNull(target.get())
        verify(exactly = 0) { cancel(navigateBack = false) }
        verify(exactly = 0) { router.custom(any()) }
    }

    @Test
    fun theSelectedAccountBecomesTheTargetBeforeTheConnectFlowOpens() =
        runTest {
            val accountUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
            val account =
                mockk<LedgerAccount> {
                    every { sdkAccount.accountUuid } returns accountUuid
                    every { zip32AccountIndex } returns Zip32AccountIndex.new(4)
                }
            val repairTarget = LedgerRepairTargetRepositoryImpl()
            val cancelLedgerSigning = mockk<CancelLedgerSigningUseCase> {
                every { invoke(navigateBack = false) } returns true
            }
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)

            NavigateToLedgerRepairUseCase(
                accountDataSource =
                    mockk<AccountDataSource> {
                        coEvery { getSelectedAccount() } returns account
                    },
                ledgerRepairTargetRepository = repairTarget,
                cancelLedgerSigning = cancelLedgerSigning,
                navigationRouter = navigationRouter,
                walletEnrollment = enrollment.access,
            ).invoke()

            assertEquals(accountUuid, repairTarget.get())
            assertEquals(Zip32AccountIndex.new(4), repairTarget.getZip32AccountIndex())
            verifyOrder {
                cancelLedgerSigning.invoke(navigateBack = false)
                navigationRouter.replace(LedgerConnectArgs)
            }
        }

    /**
     * An account whose binding holds no index, or one that is not a Ledger account at all, goes
     * without one, so the scan screen starts from the first account.
     */
    @Test
    fun anAccountWithoutAStoredIndexBecomesTheTargetWithNone() =
        runTest {
            val accountUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
            val unbound =
                mockk<LedgerAccount> {
                    every { sdkAccount.accountUuid } returns accountUuid
                    every { zip32AccountIndex } returns null
                }
            val keystone =
                mockk<KeystoneAccount> {
                    every { sdkAccount.accountUuid } returns accountUuid
                }
            listOf<WalletAccount>(unbound, keystone).forEach { account ->
                val repairTarget = LedgerRepairTargetRepositoryImpl()
                repairTarget.set(AccountUuid.new(ByteArray(16)), Zip32AccountIndex.new(9), enrollment.owner)

                NavigateToLedgerRepairUseCase(
                    accountDataSource =
                        mockk<AccountDataSource> {
                            coEvery { getSelectedAccount() } returns account
                        },
                    ledgerRepairTargetRepository = repairTarget,
                    cancelLedgerSigning = mockk { every { invoke(navigateBack = false) } returns true },
                    navigationRouter = mockk(relaxed = true),
                    walletEnrollment = enrollment.access,
                ).invoke()

                assertEquals(accountUuid, repairTarget.get())
                assertNull(repairTarget.getZip32AccountIndex(), account.javaClass.simpleName)
            }
        }
}
