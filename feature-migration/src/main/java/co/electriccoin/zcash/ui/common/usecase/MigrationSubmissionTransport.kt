package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess

/** Resolves the account SDK only after acquiring the shared wallet transport lease. */
class MigrationSubmissionTransport internal constructor(
    private val transport: WalletTransportAccess,
    private val getCurrentSdk: suspend (String) -> OrchardMigrationSdk?,
) {
    internal suspend fun <T : Any> withCurrentSdk(
        accountKeyId: String,
        block: suspend (OrchardMigrationSdk) -> T?,
    ): T? = transport.withStableEndpoint {
        getCurrentSdk(accountKeyId)?.let { block(it) }
    }

    internal fun permits(synchronizer: Synchronizer): Boolean = !transport.isRetired(synchronizer)
}
