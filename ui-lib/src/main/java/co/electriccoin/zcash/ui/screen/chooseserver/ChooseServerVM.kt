package co.electriccoin.zcash.ui.screen.chooseserver

import android.app.Application
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.component.EndpointTextFieldInnerState
import co.electriccoin.zcash.ui.common.component.EndpointTextFieldState
import co.electriccoin.zcash.ui.common.component.ZashiEndpointTextFieldParser
import co.electriccoin.zcash.ui.common.datasource.resolveIsEndpointCustom
import co.electriccoin.zcash.ui.common.model.FastestServersState
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.usecase.GetAutomaticEndpointUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedEndpointUseCase
import co.electriccoin.zcash.ui.common.usecase.IsServerAutomaticUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveFastestServersUseCase
import co.electriccoin.zcash.ui.common.usecase.PersistEndpointException
import co.electriccoin.zcash.ui.common.usecase.PersistServerSelectionUseCase
import co.electriccoin.zcash.ui.common.usecase.RefreshFastestServersUseCase
import co.electriccoin.zcash.ui.design.component.AlertDialogState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.RadioButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Suppress("TooManyFunctions", "LongParameterList")
class ChooseServerVM(
    application: Application,
    observeFastestServers: ObserveFastestServersUseCase,
    getSelectedEndpoint: GetSelectedEndpointUseCase,
    isServerAutomatic: IsServerAutomaticUseCase,
    private val lightWalletEndpointProvider: LightWalletEndpointProvider,
    private val refreshFastestServersUseCase: RefreshFastestServersUseCase,
    private val persistServerSelection: PersistServerSelectionUseCase,
    private val navigationRouter: NavigationRouter,
    private val getAutomaticEndpoint: GetAutomaticEndpointUseCase
) : AndroidViewModel(application) {
    private val innerState =
        MutableStateFlow(InnerState(availableServers = lightWalletEndpointProvider.getManualEndpoints()))

    private val noBenchmarks = FastestServersState(servers = null, isLoading = false, isAvailable = false)
    private val innerStateSafe = innerState.filter { it.local != null && it.persisted != null }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val benchmarks = innerStateSafe.map { it.requirePersisted().allowBenchmarks }
        .distinctUntilChanged()
        .flatMapLatest { allowed ->
            if (!allowed) {
                flowOf(noBenchmarks)
            } else {
                observeFastestServers()
            }
        }

    val state =
        combine(benchmarks, innerStateSafe) { measured, inner ->
            val local = inner.requireLocal()
            val persisted = inner.requirePersisted()
            val fastestServers = if (persisted.allowBenchmarks) measured else noBenchmarks
            ChooseServerState(
                connectionMode = createConnectionMode(local, persisted, fastestServers, inner.availableServers),
                fastest = createFastest(local, persisted, fastestServers),
                other = createOther(local, persisted, fastestServers),
                saveButton = createSaveButton(local, persisted),
                dialogState = inner.dialogState,
                onBack = ::onBack
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private fun createConnectionMode(
        local: InnerState.Local,
        persisted: InnerState.Persisted,
        fastestServers: FastestServersState,
        servers: List<LightWalletEndpoint>,
    ): ServerConnectionModeState {
        val relay = servers.firstOrNull(WalletRelay::isRelay)
        val useRelay = !local.isAutomatic && relay != null && local.selectedEndpoint == relay
        val manual = !local.isAutomatic && !useRelay
        val fastestServer = fastestServers.servers?.firstOrNull()
        return ServerConnectionModeState(
            automatic =
                RadioButtonState(
                    text = stringRes(R.string.serverSetup_automatic),
                    subtitle =
                        if (local.isAutomatic) {
                            val automaticEndpoint =
                                if (persisted.isAutomatic) {
                                    persisted.endpoint
                                } else {
                                    getAutomaticEndpoint(fastestServer, persisted.endpoint)
                                }
                            stringRes(
                                R.string.choose_server_full_server_name,
                                automaticEndpoint.host,
                                automaticEndpoint.port
                            )
                        } else {
                            null
                        },
                    isChecked = local.isAutomatic,
                    onClick = ::onAutomaticModeClicked,
                    hapticFeedbackType = if (local.isAutomatic) null else HapticFeedbackType.SegmentTick
                ),
            relay = relay?.let { endpoint ->
                RadioButtonState(
                    text = stringRes(R.string.choose_server_relay),
                    subtitle = relayDescription(endpoint),
                    isChecked = useRelay,
                    isEnabled = WalletRelay.available() == endpoint,
                    onClick = { onEndpointClicked(endpoint) },
                )
            },
            manual =
                RadioButtonState(
                    text = stringRes(R.string.serverSetup_manual),
                    subtitle =
                        if (manual && fastestServers.isLoading) {
                            stringRes(R.string.serverSetup_performingTest)
                        } else {
                            null
                        },
                    isChecked = manual,
                    onClick = ::onManualModeClicked,
                    hapticFeedbackType = if (manual) null else HapticFeedbackType.SegmentTick
                ),
            automaticBadge =
                if (fastestServers.isLoading) stringRes(R.string.serverSetup_testing) else null
        )
    }

    private fun createFastest(
        local: InnerState.Local,
        persisted: InnerState.Persisted,
        fastestServers: FastestServersState,
    ): ServerListState.Fastest =
        ServerListState.Fastest(
            title = stringRes(R.string.serverSetup_fastestServers),
            servers =
                fastestServers.servers
                    ?.map { endpoint ->
                        createDefaultServerState(
                            endpoint = endpoint,
                            local = local,
                            persistedEndpoint = persisted.endpoint,
                            isManualSelected = !local.isAutomatic
                        )
                    }.orEmpty(),
            isLoading = fastestServers.isLoading,
            visible = persisted.allowBenchmarks,
            retryButton =
                ButtonState(
                    text = stringRes(R.string.serverSetup_refresh),
                    isEnabled = !local.isSaveInProgress && fastestServers.isAvailable,
                    onClick = ::onRefreshClicked
                )
        )

    private fun createOther(
        local: InnerState.Local,
        persisted: InnerState.Persisted,
        fastestServers: FastestServersState,
    ): ServerListState.Other {
        val persistedEndpoint = persisted.endpoint
        val customEndpointState = createCustomServerState(local = local, persisted = persisted)
        return ServerListState.Other(
            title =
                if (fastestServers.servers.isNullOrEmpty()) {
                    stringRes(R.string.serverSetup_allServers)
                } else {
                    stringRes(R.string.serverSetup_otherServers)
                },
            servers =
                innerState.value.availableServers
                    .filterNot(WalletRelay::isRelay)
                    .filter { !fastestServers.servers.orEmpty().contains(it) }
                    .map<LightWalletEndpoint, ServerState> { endpoint ->
                        createDefaultServerState(
                            endpoint = endpoint,
                            local = local,
                            persistedEndpoint = persistedEndpoint,
                            isManualSelected = !local.isAutomatic
                        )
                    }.toMutableList()
                    .apply {
                        val index = 1.coerceIn(0, size.coerceAtLeast(0))
                        add(index, customEndpointState)
                    }.toList()
        )
    }

    private fun createSaveButton(local: InnerState.Local, persisted: InnerState.Persisted): ButtonState {
        val selection = local.selectionStatus(persisted)
        val label = when {
            local.isSaveInProgress -> R.string.choose_server_saving
            selection == SelectionStatus.SAVED -> R.string.choose_server_saved
            else -> R.string.serverSetup_save
        }
        return ButtonState(
            text = stringRes(label),
            isEnabled = !local.isSaveInProgress && selection == SelectionStatus.CHANGED,
            isLoading = local.isSaveInProgress,
            onClick = { onSaveButtonClicked(local) },
            hapticFeedbackType = HapticFeedbackType.Confirm
        )
    }

    init {
        combine(
            isServerAutomatic.observe(),
            getSelectedEndpoint.observe().filterNotNull()
        ) { isAutomatic, endpoint -> isAutomatic to endpoint }
            .onEach { (isAutomatic, endpoint) ->
                innerState.update { inner ->
                    val servers = lightWalletEndpointProvider.getManualEndpoints()
                    val available = if (WalletRelay.isRelay(endpoint) && endpoint !in servers) {
                        listOf(endpoint) + servers
                    } else {
                        servers
                    }
                    val persisted =
                        InnerState.Persisted(
                            endpoint = endpoint,
                            isAutomatic = isAutomatic,
                            isCustomEndpoint = resolveIsEndpointCustom(endpoint, available),
                        )
                    inner.copy(
                        availableServers = available,
                        persisted = persisted,
                        local = inner.local ?: createInitialLocalState(persisted)
                    )
                }
            }.launchIn(viewModelScope)
    }

    private fun createInitialLocalState(persisted: InnerState.Persisted): InnerState.Local {
        val endpoint = persisted.endpoint
        val isCustom = persisted.isCustomEndpoint
        return InnerState.Local(
            isAutomatic = persisted.isAutomatic,
            selectedEndpoint = endpoint.takeIf { !isCustom },
            isCustomSelected = !persisted.isAutomatic && isCustom,
            isSaveInProgress = false,
            customEndpoint =
                if (isCustom) EndpointTextFieldInnerState.fromEndpoint(endpoint) else EndpointTextFieldInnerState()
        )
    }

    private enum class SelectionStatus { SAVED, CHANGED, INVALID }

    private fun InnerState.Local.selectionStatus(persisted: InnerState.Persisted): SelectionStatus {
        val endpoint = manualEndpoint
        return when {
            isAutomatic -> if (persisted.isAutomatic) SelectionStatus.SAVED else SelectionStatus.CHANGED
            endpoint == null -> SelectionStatus.INVALID
            WalletRelay.isRelay(endpoint) && WalletRelay.available() != endpoint -> SelectionStatus.INVALID
            !persisted.isAutomatic && endpoint == persisted.endpoint -> SelectionStatus.SAVED
            else -> SelectionStatus.CHANGED
        }
    }

    private fun onBack() {
        if (canUpdateSelection()) {
            navigationRouter.back()
        }
    }

    private fun createCustomServerState(local: InnerState.Local, persisted: InnerState.Persisted): ServerState.Custom {
        val isPersistedEndpointCustom = persisted.isCustomEndpoint
        val isEnabled = !local.isSaveInProgress
        val isChecked = !local.isAutomatic && local.isCustomSelected
        val isExpanded = isChecked || (!local.isAutomatic && isPersistedEndpointCustom)
        return ServerState.Custom(
            radioButtonState =
                RadioButtonState(
                    text =
                        if (isPersistedEndpointCustom) {
                            stringRes(ZashiEndpointTextFieldParser.format(persisted.endpoint))
                        } else {
                            stringRes(R.string.serverSetup_custom)
                        },
                    isChecked = isChecked,
                    onClick = ::onCustomEndpointClicked,
                    hapticFeedbackType = if (isChecked) null else HapticFeedbackType.SegmentTick,
                ),
            newServerTextFieldState =
                EndpointTextFieldState(
                    innerState = local.customEndpoint,
                    defaultEndpointError = stringRes(R.string.server_address_format),
                    explicitError = local.customEndpoint.endpoint?.takeIf(WalletRelay::isRelay)?.let {
                        stringRes(R.string.server_address_relay)
                    },
                    isEnabled = isEnabled,
                    onValueChange = ::onCustomEndpointInnerStateChanged,
                ),
            badge = if (isPersistedEndpointCustom) stringRes(R.string.serverSetup_active) else null,
            isExpanded = isExpanded,
            key = "custom",
        )
    }

    private fun createDefaultServerState(
        endpoint: LightWalletEndpoint,
        local: InnerState.Local,
        persistedEndpoint: LightWalletEndpoint,
        isManualSelected: Boolean,
    ): ServerState.Default {
        val defaultEndpoint = lightWalletEndpointProvider.getDefaultEndpoint()
        val isEndpointChecked =
            isManualSelected && !local.isCustomSelected && local.selectedEndpoint == endpoint
        return ServerState.Default(
            key = "default_${endpoint.host}_${endpoint.port}",
            radioButtonState =
                RadioButtonState(
                    text = stringRes(R.string.choose_server_full_server_name, endpoint.host, endpoint.port),
                    isChecked = isEndpointChecked,
                    onClick = { onEndpointClicked(endpoint) },
                    subtitle =
                        when {
                            endpoint == defaultEndpoint -> stringRes(R.string.serverSetup_default)
                            else -> null
                        },
                    hapticFeedbackType = if (isEndpointChecked) null else HapticFeedbackType.SegmentTick,
                ),
            badge = activeServerBadge(endpoint, persistedEndpoint),
        )
    }

    private fun relayDescription(endpoint: LightWalletEndpoint) =
        if (WalletRelay.available() == endpoint) {
            stringRes(R.string.choose_server_relay_detail)
        } else {
            stringRes(R.string.choose_server_relay_unavailable)
        }

    private fun onRefreshClicked() {
        if (!canUpdateSelection() || !innerState.value.requirePersisted().allowBenchmarks) return
        refreshFastestServersUseCase()
    }

    private fun onCustomEndpointInnerStateChanged(new: EndpointTextFieldInnerState) {
        if (!canUpdateSelection()) return
        innerState.update { inner ->
            inner.copy(
                local =
                    inner.requireLocal().copy(
                        customEndpoint = new,
                        isAutomatic = false,
                        isCustomSelected = true,
                        selectedEndpoint = null,
                    )
            )
        }
    }

    private fun onAutomaticModeClicked() {
        if (!canUpdateSelection()) return
        innerState.update { inner ->
            inner.copy(local = inner.requireLocal().copy(isAutomatic = true))
        }
    }

    private fun onManualModeClicked() {
        if (!canUpdateSelection()) return
        innerState.update { inner ->
            val persisted = inner.requirePersisted()
            val local = inner.requireLocal()
            if (!local.isAutomatic && local.selectedEndpoint?.let(WalletRelay::isRelay) != true) return@update inner
            val pickCustom = persisted.isCustomEndpoint
            inner.copy(
                local =
                    local.copy(
                        isAutomatic = false,
                        selectedEndpoint = persisted.endpoint.takeUnless { pickCustom || WalletRelay.isRelay(it) },
                        isCustomSelected = pickCustom
                    )
            )
        }
    }

    private fun onEndpointClicked(endpoint: LightWalletEndpoint) {
        if (!canUpdateSelection()) return
        innerState.update { inner ->
            inner.copy(
                local =
                    inner.requireLocal().copy(
                        isAutomatic = false,
                        selectedEndpoint = endpoint,
                        isCustomSelected = false,
                    )
            )
        }
    }

    private fun onCustomEndpointClicked() {
        if (!canUpdateSelection()) return
        innerState.update { inner ->
            inner.copy(
                local =
                    inner.requireLocal().copy(
                        isAutomatic = false,
                        isCustomSelected = true,
                        selectedEndpoint = null,
                    )
            )
        }
    }

    private fun canUpdateSelection(): Boolean {
        val local = innerState.value.local ?: return false
        return !local.isSaveInProgress
    }

    private fun onSaveButtonClicked(local: InnerState.Local) {
        val current = innerState.value
        val canSave = local == current.local && !local.isSaveInProgress &&
            local.selectionStatus(current.requirePersisted()) == SelectionStatus.CHANGED
        if (!canSave) return
        val saving = current.copy(local = local.copy(isSaveInProgress = true))
        if (!innerState.compareAndSet(current, saving)) return
        viewModelScope.launch {
            try {
                if (local.isAutomatic) {
                    persistServerSelection.persistAutomatic()
                } else {
                    persistServerSelection.persistManual(checkNotNull(local.manualEndpoint))
                }
            } catch (_: PersistEndpointException) {
                showValidationErrorDialog()
            } finally {
                innerState.update { it.copy(local = it.requireLocal().copy(isSaveInProgress = false)) }
            }
        }
    }

    private fun onConfirmDialogButtonClicked() = innerState.update { it.copy(dialogState = null) }

    private fun showValidationErrorDialog() {
        innerState.update {
            it.copy(
                dialogState =
                    ServerDialogState.Validation(
                        AlertDialogState(
                            title = stringRes(R.string.choose_server_validation_dialog_error_title),
                            text = stringRes(R.string.choose_server_validation_dialog_error_text),
                            confirmButtonState =
                                ButtonState(
                                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                                    onClick = ::onConfirmDialogButtonClicked
                                ),
                        ),
                    )
            )
        }
    }
}

internal fun activeServerBadge(endpoint: LightWalletEndpoint, selected: LightWalletEndpoint) =
    when {
        endpoint != selected -> null
        WalletRelay.isRelay(endpoint) && WalletRelay.available() != endpoint -> null
        else -> stringRes(R.string.serverSetup_active)
    }

private data class InnerState(
    val availableServers: List<LightWalletEndpoint>,
    val local: Local? = null,
    val persisted: Persisted? = null,
    val dialogState: ServerDialogState? = null,
) {
    fun requireLocal(): Local = requireNotNull(local) { "Local state has not been initialized" }

    fun requirePersisted(): Persisted = requireNotNull(persisted) { "Persisted state has not been initialized" }

    data class Local(
        val isAutomatic: Boolean,
        val selectedEndpoint: LightWalletEndpoint?,
        val isCustomSelected: Boolean,
        val isSaveInProgress: Boolean,
        val customEndpoint: EndpointTextFieldInnerState,
    ) {
        val manualEndpoint: LightWalletEndpoint?
            get() = if (isCustomSelected) {
                customEndpoint.endpoint?.takeUnless(WalletRelay::isRelay)
            } else {
                selectedEndpoint
            }
    }

    data class Persisted(
        val endpoint: LightWalletEndpoint,
        val isAutomatic: Boolean,
        val isCustomEndpoint: Boolean,
    ) {
        val allowBenchmarks get() = !isCustomEndpoint && !WalletRelay.isRelay(endpoint)
    }
}
