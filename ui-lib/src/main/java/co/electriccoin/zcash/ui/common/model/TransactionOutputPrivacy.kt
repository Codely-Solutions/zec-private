package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.model.TransactionPool

internal val TransactionPool.isShieldedPool: Boolean
    get() = when (this) {
        TransactionPool.ORCHARD, TransactionPool.SAPLING, TransactionPool.IRONWOOD -> true
        TransactionPool.TRANSPARENT, TransactionPool.TPQ -> false
    }
