package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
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
    override suspend fun onSuccess(ur: UR) {
        val accounts = parseOrThrow(ur)
        navigationRouter.replace(SelectKeystoneAccount(pending.begin(accounts)))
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
