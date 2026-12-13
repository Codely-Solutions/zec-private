package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.exception.InitializeException
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * A rename stores the trimmed name for the account through the account data source, and a blank
 * name is never stored; a rename the SDK refuses fails.
 */
class RenameViewOnlyAccountUseCaseTest {
    private val accountDataSource = mockk<AccountDataSource>(relaxed = true)

    private val useCase = RenameViewOnlyAccountUseCase(accountDataSource)

    private val account = EditAccountFixtures.viewOnly()

    @Test
    fun theTrimmedNameIsStoredForTheAccount() =
        runTest {
            useCase(account, "  Savings ", 0L) { true }

            coVerify(exactly = 1) { accountDataSource.renameAccountIfAuthorized(account, "Savings", eq(0L), any()) }
        }

    @Test
    fun aLongNameIsCappedByCodePointsWithoutSplittingAnEmoji() =
        runTest {
            useCase(account, "Vault " + LOCK.repeat(7), 0L) { true }

            coVerify(exactly = 1) {
                accountDataSource.renameAccountIfAuthorized(account, "Vault " + LOCK.repeat(6), eq(0L), any())
            }
        }

    @Test
    fun aJoinerSequenceCutAtTheLimitLeavesNoDanglingJoiner() =
        runTest {
            useCase(account, "Our homes " + FAMILY, 0L) { true }

            coVerify(exactly = 1) {
                accountDataSource.renameAccountIfAuthorized(account, "Our homes " + MAN, eq(0L), any())
            }
        }

    @Test
    fun aBlankNameIsIgnored() =
        runTest {
            useCase(account, "   ", 0L) { true }

            coVerify(exactly = 0) { accountDataSource.renameAccountIfAuthorized(any(), any(), eq(0L), any()) }
        }

    @Test
    fun aRenameTheSdkRefusesFails() =
        runTest {
            coEvery { accountDataSource.renameAccountIfAuthorized(any(), any(), eq(0L), any()) } throws
                InitializeException.RenameAccountException(RuntimeException("database locked"))

            assertFailsWith<InitializeException.RenameAccountException> { useCase(account, "Savings", 0L) { true } }
        }
}

private const val LOCK = "\uD83D\uDD10"

private const val MAN = "\uD83D\uDC68"

private const val WOMAN = "\uD83D\uDC69"

private const val GIRL = "\uD83D\uDC67"

private const val ZWJ = "\u200D"

private const val FAMILY = MAN + ZWJ + WOMAN + ZWJ + GIRL
