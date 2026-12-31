package co.electriccoin.zcash.ui.screen.migration.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.queueFromVisit
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.migration.MigrationGateInfo
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.requireSpendable
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.provider.MigrationUpgradeNoticeStorageProvider
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationGateInfoUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.model.migration.migrationFiatAmount
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.ExternalUrl
import co.electriccoin.zcash.ui.screen.migration.howitworks.MigrationHowItWorksArgs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import co.electriccoin.zcash.ui.screen.migration.MigrationErrorSheet
import co.electriccoin.zcash.ui.common.model.LceContent
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.time.Duration.Companion.seconds
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationSetupVM(
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val getOrchardBalance: GetOrchardBalanceUseCase,
    private val exchangeRateRepository: ExchangeRateRepository,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val getMigrationPrivacyOrReviewDestination: GetMigrationPrivacyOrReviewDestinationUseCase,
    private val getMigrationGateInfo: GetMigrationGateInfoUseCase,
    private val migrationUpgradeNotice: MigrationUpgradeNoticeStorageProvider,
    private val writes: MigrationWalletWrites,
    private val entryId: String,
) : ViewModel() {
    private val accountLce = mutableLce<Pair<MigrationWriteOwner, Zatoshi>>()
    private val routeLce = mutableLce<Unit>()
    private val selectedMode = MutableStateFlow(MigrationMode.AUTOMATIC)

    /** Null until the SDK has answered. The screen is loading then, so the scheduled option never flashes enabled. */
    private val gate = MutableStateFlow<MigrationSetupGate?>(null)

    private fun loadAccount() {
        accountLce.execute {
            getSelectedWalletAccount().requireSpendable()
            val owner = checkNotNull(writes.captureSelected())
            checkNotNull(writes.currentAccount(owner)).requireSpendable()
            val balance = getOrchardBalance()
            checkNotNull(writes.currentAccount(owner))
            acknowledgeNotice(owner)
            checkNotNull(writes.currentAccount(owner))
            owner to balance
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun acknowledgeNotice(owner: MigrationWriteOwner) {
        try {
            writes.updateForOwner(owner) {
                migrationUpgradeNotice.clear(owner.accountKey)
                true
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A notice can be shown again. Its storage failure must not block migration.
        }
    }

    init {
        loadAccount()
        viewModelScope.launch { refreshGateWhileSyncing() }
    }

    private val errors = MigrationErrorSheet(writes, accountLce, ::onBack)
    private val expired = LceContent.Error(IllegalStateException("Wallet changed"), ::loadAccount, ::onBack)

    val state: StateFlow<LceState<MigrationSetupState>> =
        combine(
            combine(accountLce.state, routeLce.state, ::Pair),
            selectedMode,
            getSelectedWalletAccount.observe(),
            exchangeRateRepository.state,
            gate,
        ) { (lce, route), mode, selected, rate, currentGate ->
            val loaded = lce.success
            val stale = loaded != null && (selected == null || writes.currentAccount(loaded.first) == null)
            val error = if (stale && !lce.loading) expired else lce.error ?: route.error
            val setup = if (!stale && loaded != null && currentGate != null) {
                val effective = effectiveMigrationMode(mode, currentGate)
                createState(loaded.first, loaded.second, effective, selected is KeystoneAccount, rate, currentGate)
            } else {
                null
            }
            LceState(
                setup,
                isLoading = lce.loading || currentGate == null || route.loading,
                error = errors.render(error, errorStateMapper::mapToState),
            )
        }.stateIn(this)

    /** Asks again while the wallet has no chain tip, so the screen follows the first sync instead of staying stale. */
    private suspend fun refreshGateWhileSyncing() {
        do {
            val info = getMigrationGateInfo()
            gate.value = info.toSetupGate()
            if (info.isWalletTipUnknown) delay(GATE_RETRY_DELAY)
        } while (info.isWalletTipUnknown)
    }

    private fun createState(
        owner: MigrationWriteOwner,
        balance: Zatoshi,
        mode: MigrationMode,
        isKeystone: Boolean,
        exchangeRateState: ExchangeRateState,
        currentGate: MigrationSetupGate,
    ) = MigrationSetupState(
        orchardBalance = stringRes(balance),
        fiatBalance = migrationFiatAmount(balance, exchangeRateState),
        isKeystone = isKeystone,
        mode = mode,
        onModeChange = { selectedMode.value = it },
        onFindOutMore = ::onFindOutMore,
        onConfirm = { onConfirm(owner, mode) },
        onBack = ::onBack,
        gate = currentGate,
    )

    private fun onFindOutMore() =
        navigationRouter.forward(
            ExternalUrl(
                "https://github.com/Codely-Solutions/zec-private/blob/main/" +
                    "docs/WALLET-GUIDE.md#ironwood-migration"
            )
        )

    private fun onConfirm(owner: MigrationWriteOwner, mode: MigrationMode) {
        if (routeLce.state.value.loading) return
        routeLce.execute {
            val visit = navigationRouter.origins?.captureVisit(entryId) ?: return@execute
            val active = {
                visit.isCurrent() && writes.currentAccount(owner) != null &&
                    gate.value?.let { effectiveMigrationMode(selectedMode.value, it) } == mode
            }
            val permit = writes.capturePermit(owner) ?: return@execute
            if (!active()) return@execute
            val destination = when (mode) {
                MigrationMode.IMMEDIATE -> getMigrationPrivacyOrReviewDestination(mode, owner.accountKey)
                MigrationMode.AUTOMATIC -> MigrationHowItWorksArgs(owner.accountKey)
            }
            if (active() && permit()) {
                navigationRouter.navigateFromVisit(entryId, { active() && permit() }) {
                    NavigationCommand.Forward(listOf(destination))
                }
            }
        }
    }

    private var exit: kotlinx.coroutines.Job? = null

    private fun onBack() {
        if (exit?.isActive == true) return
        val visit = navigationRouter.origins?.captureVisit(entryId) ?: return
        exit = navigationRouter.queueFromVisit(viewModelScope, entryId, visit.isCurrent) { NavigationCommand.Back }
    }

    private companion object {
        val GATE_RETRY_DELAY = 3.seconds
    }
}

/**
 * The option the screen acts on: the single-transaction one while the scheduled lane is paused for
 * NU7, otherwise what the user picked.
 */
internal fun effectiveMigrationMode(
    selected: MigrationMode,
    gate: MigrationSetupGate,
): MigrationMode =
    when (gate) {
        is MigrationSetupGate.ScheduledPaused -> MigrationMode.IMMEDIATE
        MigrationSetupGate.Open -> selected
    }

/**
 * Maps what the SDK's NU7 gate allows to the setup screen's gate. Only the date is shown: the estimate can be
 * weeks away, so a time of day would claim precision it does not have.
 */
internal fun MigrationGateInfo.toSetupGate(): MigrationSetupGate {
    val date =
        estimatedActivation?.let {
            stringRes(
                DateTimeFormatter
                    .ofLocalizedDate(FormatStyle.MEDIUM)
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.ofEpochSecond(it.epochSeconds))
            )
        }
    return when {
        isWalletTipUnknown -> {
            MigrationSetupGate.ScheduledPaused(stringRes(DesignR.string.migrationTipUnavailable_title))
        }

        !isScheduledLaneAvailable -> {
            MigrationSetupGate.ScheduledPaused(
                if (date == null) {
                    stringRes(DesignR.string.migrationSetup_automaticPausedSubtitleNoDate)
                } else {
                    stringRes(DesignR.string.migrationSetup_automaticPausedSubtitle, date)
                }
            )
        }

        else -> {
            MigrationSetupGate.Open
        }
    }
}
