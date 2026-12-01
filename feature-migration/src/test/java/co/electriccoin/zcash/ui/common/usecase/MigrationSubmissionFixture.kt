package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess

internal fun fixtureSubmissionTransport(
    lookup: suspend (String) -> OrchardMigrationSdk?,
) = MigrationSubmissionTransport(WalletTransportAccess(), lookup)
