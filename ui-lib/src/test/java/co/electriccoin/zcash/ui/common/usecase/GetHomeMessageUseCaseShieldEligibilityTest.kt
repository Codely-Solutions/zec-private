package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.di.coreModule
import co.electriccoin.zcash.di.useCaseModule
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.MessageAvailabilityDataSource
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import co.electriccoin.zcash.ui.common.migration.MigrationHomeMessageSource
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.CrashReportingStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.repository.HomeMessageCacheRepository
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.common.voting.VotingHomeMessageSource
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * The shield-funds home message is offered only to an account that can spend, since shielding spends
 * its transparent funds; a view-only account holding the same transparent balance never gets it.
 */
class GetHomeMessageUseCaseShieldEligibilityTest {
    private val sdkAccount = Account.new(AccountUuid.new(ByteArray(16) { it.toByte() }))

    @Test
    fun aSpendableAccountWithEnoughTransparentFundsIsOfferedShielding() {
        assertTrue(isShieldFundsMessageEligible(zodl(SHIELDABLE)))
    }

    @Test
    fun aSpendableAccountWithTooLittleTransparentFundsIsNotOfferedShielding() {
        assertFalse(isShieldFundsMessageEligible(zodl(DUST)))
    }

    @Test
    fun aViewOnlyAccountIsNeverOfferedShielding() {
        assertFalse(isShieldFundsMessageEligible(viewOnly(SHIELDABLE)))
        assertFalse(isShieldFundsMessageEligible(viewOnly(DUST)))
    }

    @Test
    fun hiddenOfferCannotDisplaceTorSetupOrSuppressAnError() {
        val offer = HomeMessageData.ShieldFunds(SHIELDABLE, sdkAccount.accountUuid)
        val cache = co.electriccoin.zcash.ui.common.repository.HomeMessageCacheRepositoryImpl(mockk())
        cache.lastMessage = offer
        cache.lastShownMessage = offer
        assertEquals(offer, offer.forHomePriority(false, cache))
        assertEquals(offer, cache.lastShownMessage)
        val notice = createHomeMessage(
            runtimeMessage = offer.forHomePriority(true, cache),
            backup = WalletBackupData.Unavailable,
            isTorVisible = true,
            isCurrencyConversionEnabled = false,
            isCoinholderPollingVisible = false,
            isCrashReportingVisible = false,
        )
        val prioritized = prioritizeHomeMessage(notice, cache.lastMessage, cache.lastShownMessage)
        assertEquals(HomeMessageData.EnableTor, prioritized)
        cache.lastShownMessage = HomeMessageData.EnableTor
        assertEquals(HomeMessageData.Disconnected, HomeMessageData.Disconnected.forHomePriority(true, cache))
        assertEquals(HomeMessageData.EnableTor, cache.lastShownMessage)
    }

    @Test
    fun homeMessagesResolveWithTheProductionPrivacyPreference() {
        val dependencies = module {
            single<Context> { mockk() }
            single<WalletBackupMessageUseCase> { mockk() }
            single<CrashReportingStorageProvider> { mockk() }
            single<WalletSnapshotDataSource> { mockk() }
            single<ExchangeRateRepository> { mockk() }
            single<AccountDataSource> { mockk() }
            single<MessageAvailabilityDataSource> { mockk() }
            single<HomeMessageCacheRepository> { mockk() }
            single<IsTorEnabledStorageProvider> { mockk() }
            single<MigrationHomeMessageSource> { mockk() }
            single<VotingHomeMessageSource> { mockk() }
        }
        val graph = koinApplication { modules(coreModule, useCaseModule, dependencies) }
        try {
            assertNotNull(graph.koin.get<GetHomeMessageUseCase>())
        } finally {
            graph.close()
        }
    }

    private fun zodl(transparent: Zatoshi) =
        ZodlAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            saplingAddress = "s",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = transparent,
            isSelected = true,
        )

    private fun viewOnly(transparent: Zatoshi) =
        ViewOnlyAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = transparent,
            isSelected = true,
            name = stringRes("Savings"),
            customName = "Savings",
            icon = 0,
        )
}

private val SHIELDABLE = Zatoshi(200_000L)

private val DUST = Zatoshi(1_000L)
