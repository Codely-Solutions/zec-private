package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import co.electriccoin.zcash.ui.screen.selectkeystoneaccount.SelectKeystoneAccount
import com.sparrowwallet.hummingbird.UR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ParseKeystoneSignInRequestUseCase(
    private val navigationRouter: NavigationRouter,
    keystoneSDKProvider: KeystoneSDKProvider,
    private val pending: PendingKeystoneAccounts,
) : BaseKeystoneScanner(keystoneSDKProvider) {
    internal suspend fun scanEnrollment(
        result: String,
        entryId: String,
        sessionId: String,
        permits: () -> Boolean,
    ) = scan(result, sessionId, permits) { ur ->
        val accounts = parseOrThrow(ur)
        // Publish only when the originating scanner can actually be replaced.
        check(navigationRouter.deliverFromVisit(entryId, permits) {
            NavigationCommand.Replace(listOf(SelectKeystoneAccount(pending.begin(accounts))))
        }) { "Keystone enrollment visit expired" }
    }

    @Suppress("TooGenericExceptionCaught")
    @Throws(InvalidKeystoneSignInQRException::class)
    private suspend fun parseOrThrow(ur: UR) =
        withContext(Dispatchers.Default) {
            try {
                keystoneSDKProvider.parseZcashAccounts(ur).also { require(it.accounts.isNotEmpty()) }
            } catch (e: Exception) {
                throw InvalidKeystoneSignInQRException(e)
            }
        }
}

class InvalidKeystoneSignInQRException(
    cause: Throwable
) : Exception(cause)
