package co.electriccoin.zcash.ui.screen.swap.lock

import kotlinx.serialization.Serializable

/** Retain the serialized destination so restored entries can be dismissed safely. */
@Serializable
data object EphemeralLockArgs
