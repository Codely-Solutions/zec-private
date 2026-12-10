package co.electriccoin.zcash.ui.screen.migration.progress

import kotlinx.serialization.Serializable

@Serializable
data object MigrationProgressArgs

@Serializable
data class MigrationAccountProgressArgs(val accountKeyId: String? = null)
