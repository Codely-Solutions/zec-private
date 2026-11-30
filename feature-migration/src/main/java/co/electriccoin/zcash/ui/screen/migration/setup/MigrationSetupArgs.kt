package co.electriccoin.zcash.ui.screen.migration.setup

import kotlinx.serialization.Serializable

@Serializable
data class MigrationSetupArgs(val retiredPlanOwner: String? = null)
