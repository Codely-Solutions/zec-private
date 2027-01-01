package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.screen.migration.battery.MigrationBatteryArgs
import co.electriccoin.zcash.ui.screen.migration.customservertor.MigrationCustomServerTorArgs
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyArgs
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GetMigrationPrivacyOrReviewDestinationUseCaseTest {
    private val id = AccountUuid.new(ByteArray(16))
    private val owner = id.toStorageKeyId()
    private val account = mockk<ZodlAccount> { every { sdkAccount } returns Account.new(id) }

    @Test
    fun scheduledPlanAlwaysCarriesWalletTorOrRequiresAChoice() = runTest {
        val mode = MigrationMode.AUTOMATIC
        assertEquals(MigrationBatteryArgs(owner, useTor = true), route(true)(mode, owner))
        assertEquals(MigrationBatteryArgs(owner, true, "id"), route(true)(mode, owner, "id"))
        assertEquals(MigrationPrivacyArgs(mode, owner, "id"), route(false)(mode, owner, "id"))
        assertEquals(MigrationCustomServerTorArgs(mode, owner, "id"), route(true, custom = true)(mode, owner, "id"))
        assertEquals(MigrationPrivacyArgs(mode, owner), route(false)(mode, owner))
        assertEquals(MigrationCustomServerTorArgs(mode, owner), route(true, custom = true)(mode, owner))
        assertFailsWith<IllegalStateException> { route(true)(mode, "different") }
    }

    @Test
    fun immediateRequiresWalletTorOrPromptsForTheTransfer() = runTest {
        val mode = MigrationMode.IMMEDIATE
        assertEquals(MigrationReviewArgs(mode, owner, useTor = true), route(true)(mode, owner))
        assertEquals(MigrationPrivacyArgs(mode, owner), route(false)(mode, owner))
    }

    private fun route(tor: Boolean, custom: Boolean = false) =
        GetMigrationPrivacyOrReviewDestinationUseCase(
            getSelectedWalletAccount = mockk { coEvery { this@mockk.invoke() } returns account },
            isTorEnabledStorageProvider = mockk { coEvery { this@mockk.get() } returns tor },
            automaticServerRepository = mockk { coEvery { isServerCustom() } returns custom },
        )
}
