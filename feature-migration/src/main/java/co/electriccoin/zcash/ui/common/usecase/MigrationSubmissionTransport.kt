package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess

/** Resolves the account SDK only after the wallet server is stable for this submission. */
class MigrationSubmissionTransport internal constructor(
    private val transport: WalletTransportAccess,
    private val getCurrentSdk: suspend (String) -> OrchardMigrationSdk?,
) {
    internal suspend fun <T : Any> submit(
        accountKeyId: String,
        block: suspend (OrchardMigrationSdk) -> T?,
    ): T? = transport.withStableEndpoint {
        getCurrentSdk(accountKeyId)?.let { block(it) }
    }
}
