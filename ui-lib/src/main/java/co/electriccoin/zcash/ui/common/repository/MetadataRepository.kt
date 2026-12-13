package co.electriccoin.zcash.ui.common.repository

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.MetadataDataSource
import co.electriccoin.zcash.ui.common.datasource.MetadataObservation
import co.electriccoin.zcash.ui.common.datasource.MetadataReadUnavailableException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.withPaymentOutcome
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3
import co.electriccoin.zcash.ui.common.model.near.NearSignedQuoteEvidence
import co.electriccoin.zcash.ui.common.model.near.NearSwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.positiveRefund
import co.electriccoin.zcash.ui.common.provider.MetadataKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.common.provider.WalletEnrollmentToken
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import co.electriccoin.zcash.ui.design.util.combineToFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal
import java.time.Instant
import kotlin.time.toJavaInstant

@Suppress("TooManyFunctions")
interface MetadataRepository {
    /**
     * Every account's metadata by its UUID, each read under the account's own key; empty at first,
     * an account missing until its metadata is read. Shared by all collectors, and the accounts are
     * subscribed to again only when their set changes, each keeping its entry while it is read again.
     */
    val metadata: StateFlow<Map<AccountUuid, MetadataV3>>

    /**
     * Returns whether the change was saved. The write finishes in the repository's own scope even
     * when the caller is cancelled, and a false result has already been logged.
     */
    suspend fun setTxBookmark(txId: String, isBookmarked: Boolean, accountUuid: AccountUuid, token: Long): Boolean

    suspend fun readTxNote(txId: String, accountUuid: AccountUuid, token: Long): String?

    /**
     * Returns whether the note was saved; see [setTxBookmark].
     */
    suspend fun createOrUpdateTxNote(txId: String, note: String, accountUuid: AccountUuid, token: Long): Boolean

    /**
     * Returns whether the note was deleted; see [setTxBookmark].
     */
    suspend fun deleteTxNote(txId: String, accountUuid: AccountUuid, token: Long): Boolean

    /**
     * A background write: a failure is only logged.
     */
    fun markTxMemoAsRead(txId: String, accountUuid: AccountUuid, token: Long)

    /**
     * Returns whether the swap was saved; see [setTxBookmark].
     */
    suspend fun markTxAsSwap(
        depositAddress: String,
        provider: String,
        origin: SwapAsset,
        destination: SwapAsset,
        totalFees: Zatoshi,
        totalFeesUsd: BigDecimal,
        amountOutFormatted: BigDecimal,
        mode: SwapMode,
        status: SwapStatus,
        reviewedIdentity: String? = null,
        signedQuoteEvidence: NearSignedQuoteEvidence? = null,
        account: WalletAccount? = null,
        walletWriteToken: Long? = null,
        reservationCreatedAt: Instant? = null,
    ): Boolean

    /** Persists a refresh for the same account and saved entry that owned the request. */
    suspend fun updateSwap(expected: TransactionSwapMetadata, result: SwapQuoteStatus): TransactionSwapMetadata?

    suspend fun markSwapFundingNotSubmitted(
        depositAddress: String,
        createdAt: Instant,
        reviewedIdentity: String,
        account: WalletAccount,
        walletWriteToken: Long,
    ): Boolean

    // fun deleteSwap(depositAddress: String)

    /**
     * A background write: a failure is only logged.
     */
    fun addSwapAssetToHistory(tokenTicker: String, chainTicker: String, account: WalletAccount, walletWriteToken: Long)

    fun observeTransactionMetadata(transaction: Transaction): Flow<TransactionMetadata>

    fun observeSwapMetadata(): Flow<List<TransactionSwapMetadata>?>

    suspend fun getSwapMetadata(
        depositAddress: String,
        account: WalletAccount? = null,
        walletWriteToken: Long? = null,
    ): TransactionSwapMetadata?

    /** Reloads only the original wallet generation, account and saved route that owned a refresh. */
    suspend fun reloadSwapMetadata(expected: TransactionSwapMetadata): TransactionSwapMetadata?

    fun observeLastUsedAssetHistory(): Flow<Set<SimpleSwapAsset>?>

    /** [accountUuid]'s icon colour from [metadata], null while unread or when it has none. */
    fun observeColor(accountUuid: AccountUuid): Flow<Color?>

    /** Stores [color] as [account]'s icon colour and returns whether it was saved; see [setTxBookmark]. */
    suspend fun setAccountColor(
        account: WalletAccount,
        color: Color,
        enrollment: WalletEnrollmentToken? = null,
        permits: () -> Boolean = { true },
    ): Boolean

    suspend fun delete()
}

@Suppress("TooManyFunctions")
class MetadataRepositoryImpl(
    private val accountDataSource: AccountDataSource,
    private val metadataDataSource: MetadataDataSource,
    private val metadataKeyStorageProvider: MetadataKeyStorageProvider,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val simpleSwapAssetProvider: SimpleSwapAssetProvider,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) : MetadataRepository {
    private val mutex = Mutex()

    private val keyMutex = Mutex()
    private var observedGeneration: Long? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    override val metadata: StateFlow<Map<AccountUuid, MetadataV3>> =
        accountDataSource.allAccounts
            .filterNotNull()
            .distinctUntilChangedBy { accounts -> accounts.map { it.sdkAccount.accountUuid } }
            .combine(walletWriteAccess.version) { accounts, generation -> accounts to generation }
            .flatMapLatest { (accounts, generation) ->
                val previous = metadata.value.takeIf { observedGeneration == generation }.orEmpty()
                observedGeneration = generation
                accounts
                    .map { account ->
                        val uuid = account.sdkAccount.accountUuid
                        observeMetadata(account, generation, initial = previous[uuid]).map { uuid to it }
                    }.combineToFlow()
                    .map { entries -> entries.mapNotNull { (uuid, content) -> content?.let { uuid to it } }.toMap() }
            }.stateIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(0, 0),
                initialValue = emptyMap()
            )

    /** The selected account's entry in [metadata]. */
    private val selectedMetadata: Flow<MetadataV3?> =
        combine(
            accountDataSource.selectedAccount.map { it?.sdkAccount?.accountUuid }.distinctUntilChanged(),
            metadata
        ) { uuid, all -> uuid?.let { all[it] } }.distinctUntilChanged()

    override suspend fun setTxBookmark(
        txId: String,
        isBookmarked: Boolean,
        accountUuid: AccountUuid,
        token: Long,
    ): Boolean {
        val account = findWritableAccount(accountUuid, token) ?: return false
        return updateMetadataAndAwait(account, token) { key ->
            metadataDataSource.setTxBookmark(txId, isBookmarked, key)
        }
    }

    override suspend fun readTxNote(txId: String, accountUuid: AccountUuid, token: Long): String? {
        requireCurrentNoteSession(token)
        val account = checkNotNull(findAccount(accountUuid)) { "Transaction account is unavailable" }
        val key = runCatchingRecoverable { getMetadataKey(account, token) }.getOrElse { error ->
            requireCurrentNoteSession(token)
            throw error
        }
        requireCurrentNoteSession(token)
        val read = mutex.withLock {
            walletWriteAccess.write(token) { NoteRead(metadataDataSource.readTxNote(txId, key)) }
        }
        requireCurrentNoteSession(token)
        return checkNotNull(read) { "Transaction metadata is unavailable" }.note
    }

    private fun requireCurrentNoteSession(token: Long) {
        if (token != walletWriteAccess.token()) throw TransactionNoteSessionExpiredException()
    }

    override suspend fun createOrUpdateTxNote(
        txId: String,
        note: String,
        accountUuid: AccountUuid,
        token: Long,
    ): Boolean {
        val account = findWritableAccount(accountUuid, token) ?: return false
        return updateMetadataAndAwait(account, token) {
            metadataDataSource.createOrUpdateTxNote(txId = txId, key = it, note = note)
        }
    }

    override suspend fun deleteTxNote(txId: String, accountUuid: AccountUuid, token: Long): Boolean {
        val account = findWritableAccount(accountUuid, token) ?: return false
        return updateMetadataAndAwait(account, token) {
            metadataDataSource.deleteTxNote(txId = txId, key = it)
        }
    }

    override fun markTxMemoAsRead(txId: String, accountUuid: AccountUuid, token: Long) {
        val account = findWritableAccount(accountUuid, token) ?: return
        scope.launch {
            updateMetadataLocked(account, token = token) { metadataDataSource.markTxMemoAsRead(txId, it) }
        }
    }

    private fun findWritableAccount(accountUuid: AccountUuid, token: Long): WalletAccount? =
        if (token == walletWriteAccess.token()) findAccount(accountUuid) else null

    private fun findAccount(accountUuid: AccountUuid): WalletAccount? =
        accountDataSource.allAccounts.value?.firstOrNull { it.sdkAccount.accountUuid == accountUuid }

    private data class NoteRead(val note: String?)

    override suspend fun markTxAsSwap(
        depositAddress: String,
        provider: String,
        origin: SwapAsset,
        destination: SwapAsset,
        totalFees: Zatoshi,
        totalFeesUsd: BigDecimal,
        amountOutFormatted: BigDecimal,
        mode: SwapMode,
        status: SwapStatus,
        reviewedIdentity: String?,
        signedQuoteEvidence: NearSignedQuoteEvidence?,
        account: WalletAccount?,
        walletWriteToken: Long?,
        reservationCreatedAt: Instant?,
    ) = updateMetadataAndAwait(account, walletWriteToken ?: walletWriteAccess.token()) {
        metadataDataSource.markTxAsSwap(
            depositAddress = depositAddress,
            provider = provider,
            totalFees = totalFees,
            totalFeesUsd = totalFeesUsd,
            amountOutFormatted = amountOutFormatted,
            key = it,
            origin =
                simpleSwapAssetProvider
                    .get(tokenTicker = origin.tokenTicker, chainTicker = origin.chainTicker),
            destination =
                simpleSwapAssetProvider
                    .get(tokenTicker = destination.tokenTicker, chainTicker = destination.chainTicker),
            mode = mode,
            status = status,
            reviewedIdentity = reviewedIdentity,
            signedQuoteEvidence = signedQuoteEvidence,
            reservationCreatedAt = reservationCreatedAt,
        )
    }

    override suspend fun updateSwap(
        expected: TransactionSwapMetadata,
        result: SwapQuoteStatus,
    ): TransactionSwapMetadata? {
        val account = expected.ownerAccount
        val token = expected.walletWriteToken
        if (account == null || token == null) return null
        val nearResult = result as? NearSwapQuoteStatus
        val updatedAt = nearResult?.response?.updatedAt?.let { kotlin.time.Instant.parse(it) }
        val key = getMetadataKey(account, token)
        return mutex.withLock {
            walletWriteAccess.write(token) {
                metadataDataSource.updateSwap(
                    depositAddress = expected.depositAddress,
                    amountOutFormatted = result.quotedAmountOut,
                    executedAmountOut = result.executedAmountOut,
                    observedRefundAmount = result.positiveRefund,
                    status = result.status,
                    mode = result.mode,
                    origin = expected.origin,
                    destination = expected.destination,
                    key = key,
                    statusUpdatedAt = updatedAt,
                    expectedCreatedAt = expected.lastUpdated,
                    expectedReviewedIdentity = expected.reviewedIdentity,
                )?.toBusinessObject(simpleSwapAssetProvider)?.copy(ownerAccount = account, walletWriteToken = token)
            }
        }
    }

    override suspend fun markSwapFundingNotSubmitted(
        depositAddress: String,
        createdAt: Instant,
        reviewedIdentity: String,
        account: WalletAccount,
        walletWriteToken: Long,
    ): Boolean = updateMetadataAndAwait(account, walletWriteToken) { key ->
        metadataDataSource.markSwapFundingNotSubmitted(depositAddress, createdAt, reviewedIdentity, key)
    }

    // override fun deleteSwap(depositAddress: String) =
    //     updateMetadata {
    //         metadataDataSource.deleteSwap(depositAddress = depositAddress, key = it)
    //     }

    override fun addSwapAssetToHistory(
        tokenTicker: String,
        chainTicker: String,
        account: WalletAccount,
        walletWriteToken: Long,
    ) {
        scope.launch {
            if (!walletWriteAccess.permits(walletWriteToken)) return@launch
            updateMetadataLocked(account, walletWriteToken) { key ->
                metadataDataSource.addSwapAssetToHistory(
                    tokenTicker = tokenTicker,
                    chainTicker = chainTicker,
                    key = key,
                )
            }
        }
    }

    override fun observeTransactionMetadata(transaction: Transaction): Flow<TransactionMetadata> {
        val txId = transaction.id.txIdString()
        val depositAddress = transaction.recipient

        val accountUuid = transaction.accountUuid
        val generation = walletWriteAccess.token()
        val accountMetadataFlow =
            if (accountUuid == null) selectedMetadata else metadata.map { it[accountUuid] }
        return accountMetadataFlow
            .filterNotNull()
            .map { metadata ->
                val accountMetadata = metadata.accountMetadata
                val swapMetadata =
                    if (depositAddress != null) {
                        accountMetadata.swaps.swapIds.find { it.depositAddress == depositAddress }
                    } else {
                        null
                    }
                TransactionMetadata(
                    isBookmarked = accountMetadata.bookmarked.find { it.txId == txId }?.isBookmarked == true,
                    isRead = accountMetadata.read.any { it == txId },
                    note = accountMetadata.annotations.find { it.txId == txId }?.content,
                    swapMetadata = swapMetadata?.toBusinessObject(simpleSwapAssetProvider)
                        ?.copy(walletWriteToken = generation),
                    bookmarkWriteToken = generation
                )
            }.distinctUntilChanged()
    }

    override fun observeSwapMetadata(): Flow<List<TransactionSwapMetadata>?> =
        combine(accountDataSource.selectedAccount, metadata, walletWriteAccess.version) { account, all, token ->
            account?.takeIf { walletWriteAccess.permits(token) }?.let { owner ->
                all[owner.sdkAccount.accountUuid]?.accountMetadata?.swaps?.swapIds?.map {
                    it.toBusinessObject(simpleSwapAssetProvider).copy(ownerAccount = owner, walletWriteToken = token)
                }
            }
        }.distinctUntilChanged()

    override suspend fun getSwapMetadata(
        depositAddress: String,
        account: WalletAccount?,
        walletWriteToken: Long?,
    ): TransactionSwapMetadata? {
        val token = walletWriteToken ?: walletWriteAccess.token()
        val owner = account ?: accountDataSource.selectedAccount.filterNotNull().first()
        val key = lookupSwapMetadataKey(owner, token) ?: return null
        val content = mutex.withLock { walletWriteAccess.write(token) { metadataDataSource.read(key) } }
        return content?.accountMetadata?.swaps?.swapIds
            ?.firstOrNull { it.depositAddress == depositAddress }
            ?.toBusinessObject(simpleSwapAssetProvider)
            ?.copy(ownerAccount = owner, walletWriteToken = token)
    }

    private suspend fun lookupSwapMetadataKey(owner: WalletAccount, token: Long): MetadataKey? {
        if (!walletWriteAccess.permits(token)) return null
        return runCatchingRecoverable { getMetadataKey(owner, token) }.getOrElse { failure ->
            if (walletWriteAccess.permits(token)) {
                Twig.warn { "Swap metadata key unavailable (${failure.javaClass.simpleName})" }
                throw MetadataReadUnavailableException()
            }
            null
        }
    }

    override suspend fun reloadSwapMetadata(expected: TransactionSwapMetadata): TransactionSwapMetadata? {
        val owner = expected.ownerAccount
        val token = expected.walletWriteToken
        if (owner == null || token == null) return null
        val key = getMetadataKey(owner, token)
        return mutex.withLock {
            walletWriteAccess.write(token) {
                metadataDataSource.read(key)?.accountMetadata?.swaps?.swapIds
                    ?.firstOrNull { it.depositAddress == expected.depositAddress }
                    ?.toBusinessObject(simpleSwapAssetProvider)
                    ?.takeIf(expected::matchesStoredSwap)
                    ?.copy(ownerAccount = owner, walletWriteToken = token)
            }
        }
    }

    override fun observeLastUsedAssetHistory(): Flow<Set<SimpleSwapAsset>?> =
        selectedMetadata
            .map {
                it
                    ?.accountMetadata
                    ?.swaps
                    ?.lastUsedAssetHistory
                    ?.toSimpleAssetSet()
            }.distinctUntilChanged()

    override fun observeColor(accountUuid: AccountUuid): Flow<Color?> =
        metadata.map { it[accountUuid]?.accountMetadata?.appearance?.color }.distinctUntilChanged()

    /** Reopen failed reads for one wallet generation and retain the last published content. */
    private fun observeMetadata(
        account: WalletAccount,
        generation: Long,
        initial: MetadataV3?,
    ): Flow<MetadataV3?> =
        flow {
            emit(initial)
            var lastContent = initial
            emitAll(
                flow observations@{
                    if (!walletWriteAccess.permits(generation)) return@observations
                    val key = getMetadataKey(account, generation)
                    val observations = walletWriteAccess.write(generation) {
                        metadataDataSource.observe(key)
                    } ?: return@observations
                    observations.dropWhile { it == null }.collect { observation ->
                        when (observation) {
                            is MetadataObservation.Unavailable -> {
                                if (lastContent == null) {
                                    lastContent = observation.content
                                    emit(observation.content)
                                }
                                throw MetadataReadUnavailableException()
                            }

                            else -> {
                                lastContent = observation?.content
                                emit(lastContent)
                            }
                        }
                    }
                }.retryWhen { failure, attempt ->
                    if (failure !is Exception || failure is CancellationException) throw failure
                    if (!walletWriteAccess.permits(generation)) return@retryWhen false
                    if (attempt == 0L) Twig.warn { "Metadata read unavailable (${failure.javaClass.simpleName})" }
                    val delayIndex = attempt.coerceAtMost(METADATA_READ_BACKOFF_MS.lastIndex.toLong()).toInt()
                    delay(METADATA_READ_BACKOFF_MS[delayIndex])
                    true
                }.catch { failure ->
                    if (
                        walletWriteAccess.permits(generation) ||
                        failure is CancellationException || failure !is Exception
                    ) {
                        throw failure
                    }
                }
            )
        }

    override suspend fun setAccountColor(
        account: WalletAccount,
        color: Color,
        enrollment: WalletEnrollmentToken?,
        permits: () -> Boolean,
    ): Boolean {
        if (!permits()) return false
        val caller = currentCoroutineContext()
        val canSave = { caller.isActive && permits() }
        val save: suspend (MetadataKey) -> Boolean = { metadataDataSource.setAccountColor(color, it, canSave) }
        return when {
            enrollment == null -> updateMetadataLocked(account, walletWriteAccess.token(), canSave, save)
            walletWriteAccess.permits(enrollment.wallet) ->
                updateMetadataLocked(account, enrollment.wallet, block = save)
            else -> false
        }
    }

    override suspend fun delete() {
        mutex.withLock {
            metadataDataSource.delete()
        }
    }

    private suspend fun updateMetadataAndAwait(
        account: WalletAccount? = null,
        token: Long = walletWriteAccess.token(),
        block: suspend (MetadataKey) -> Boolean
    ): Boolean {
        return scope.async { updateMetadataLocked(account, token, block = block) }.await()
    }

    /**
     * Runs [block] for [account]'s key, the selected account's without one, and returns whether the
     * change was saved, logging a failure at error.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun updateMetadataLocked(
        account: WalletAccount? = null,
        token: Long,
        permits: (() -> Boolean)? = null,
        block: suspend (MetadataKey) -> Boolean,
    ): Boolean =
        try {
            val key = getMetadataKey(account ?: accountDataSource.getSelectedAccount(), token, permits)
            mutex.withLock {
                (walletWriteAccess.write(token) { permits?.invoke() != false && block(key) } ?: false).also { isSaved ->
                    if (!isSaved) Twig.error { "Unable to update Metadata, the change was not saved" }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (permits?.invoke() != false) Twig.error(e) { "Unable to update Metadata" }
            false
        }

    /**
     * [account]'s key from the key storage, read without a lock; or derived from the seed and, for
     * every account but the Zodl one, the account's viewing key, then stored. Derivations run one at
     * a time and check the storage again first, so two readers never derive the same key twice.
     */
    private suspend fun getMetadataKey(
        account: WalletAccount,
        token: Long = walletWriteAccess.token(),
        permits: (() -> Boolean)? = null,
    ): MetadataKey =
        metadataKeyStorageProvider.get(account.sdkAccount.accountUuid) ?: keyMutex.withLock {
            val key = metadataKeyStorageProvider.get(account.sdkAccount.accountUuid)

            if (key != null) {
                key
            } else {
                val persistableWallet = persistableWalletProvider.requirePersistableWallet()
                val zashiAccount = accountDataSource.getZashiAccount()
                val newKey =
                    MetadataKey.derive(
                        seedPhrase = persistableWallet.seedPhrase,
                        network = persistableWallet.network,
                        zashiAccount = zashiAccount,
                        ufvk =
                            when (account) {
                                is KeystoneAccount -> account.sdkAccount.ufvk
                                is LedgerAccount -> account.sdkAccount.ufvk
                                is ViewOnlyAccount -> account.sdkAccount.ufvk
                                is ZodlAccount -> null
                            }
                    )
                val saved = walletWriteAccess.write(token) {
                    val uuid = account.sdkAccount.accountUuid
                    if (permits == null) {
                        metadataKeyStorageProvider.store(uuid, newKey)
                        true
                    } else {
                        metadataKeyStorageProvider.storeIfAllowed(uuid, newKey, permits)
                    }
                }
                check(saved == true) { "Wallet or edit ownership changed before its metadata key could be saved" }
                newKey
            }
        }

    private companion object {
        val METADATA_READ_BACKOFF_MS = longArrayOf(250L, 1_000L, 4_000L, 8_000L)
    }

    private fun Set<String>.toSimpleAssetSet() =
        this
            .map {
                val data = it.split(":")
                simpleSwapAssetProvider.get(tokenTicker = data[0], chainTicker = data[1])
            }.toSet()
}

internal class TransactionNoteSessionExpiredException : IllegalStateException()

data class TransactionMetadata(
    val isBookmarked: Boolean,
    val isRead: Boolean,
    val note: String?,
    val swapMetadata: TransactionSwapMetadata?,
    internal val bookmarkWriteToken: Long? = null,
)

data class TransactionSwapMetadata(
    val depositAddress: String,
    val provider: String,
    val totalFees: Zatoshi,
    val totalFeesUsd: BigDecimal,
    val lastUpdated: Instant,
    val origin: SimpleSwapAsset,
    val destination: SimpleSwapAsset,
    val mode: SwapMode,
    val recordedStatus: SwapStatus?,
    val amountOutFormatted: BigDecimal,
    val reviewedIdentity: String? = null,
    internal val ownerAccount: WalletAccount? = null,
    internal val walletWriteToken: Long? = null,
    internal val signedQuoteEvidence: NearSignedQuoteEvidence? = null,
    val quotedAmountOut: BigDecimal? = null,
    val executedAmountOut: BigDecimal? = null,
    internal val statusUpdatedAt: Instant? = null,
    val fundingNotSubmitted: Boolean = false,
    val observedRefundAmount: BigDecimal? = null,
) {
    val status: SwapStatus
        get() = (recordedStatus ?: SwapStatus.SUCCESS).withPaymentOutcome(mode, quotedAmountOut, executedAmountOut)

    internal fun matchesStoredSwap(other: TransactionSwapMetadata): Boolean =
        depositAddress == other.depositAddress && provider == other.provider && lastUpdated == other.lastUpdated &&
            reviewedIdentity == other.reviewedIdentity && (reviewedIdentity == null || mode == other.mode) &&
            origin.tokenTicker == other.origin.tokenTicker && origin.chainTicker == other.origin.chainTicker &&
            destination.tokenTicker == other.destination.tokenTicker &&
            destination.chainTicker == other.destination.chainTicker

    internal val legacySuccessfulOutput: BigDecimal?
        get() {
            if (status != SwapStatus.SUCCESS) return null
            return amountOutFormatted.takeIf {
                quotedAmountOut == null && executedAmountOut == null && it.signum() > 0
            }
        }

    internal fun outgoingStatus(transaction: SendTransaction, liveStatus: SwapStatus? = null): SwapStatus {
        val settlement = liveStatus ?: recordedStatus?.withPaymentOutcome(mode, quotedAmountOut, executedAmountOut)
        return when {
            fundingNotSubmitted && (settlement == null || settlement == SwapStatus.PENDING) -> SwapStatus.PENDING
            transaction is SendTransaction.Failed && (settlement == null || settlement == SwapStatus.PENDING) ->
                SwapStatus.FAILED
            else -> settlement ?: status
        }
    }
}

internal fun SwapMetadataV3.toBusinessObject(
    simpleSwapAssetProvider: SimpleSwapAssetProvider
): TransactionSwapMetadata {
    val origin = simpleSwapAssetProvider.get(tokenTicker = fromAsset.token, chainTicker = fromAsset.chain)
    return TransactionSwapMetadata(
        depositAddress = depositAddress,
        lastUpdated = lastUpdated,
        origin = origin,
        destination =
            toAsset.let {
                simpleSwapAssetProvider.get(tokenTicker = it.token, chainTicker = it.chain)
            },
        mode =
            if (origin is ZecSimpleSwapAsset) {
                when (exactInput) {
                    true -> SwapMode.EXACT_INPUT
                    false -> SwapMode.EXACT_OUTPUT
                    null -> SwapMode.EXACT_INPUT
                }
            } else {
                SwapMode.FLEX_INPUT
            },
        recordedStatus = status,
        amountOutFormatted = executedAmountOut ?: quotedAmountOut ?: amountOutFormatted ?: BigDecimal.ZERO,
        quotedAmountOut = quotedAmountOut,
        executedAmountOut = executedAmountOut,
        statusUpdatedAt = statusUpdatedAt?.toJavaInstant(),
        fundingNotSubmitted = fundingNotSubmitted,
        observedRefundAmount = observedRefundAmount,
        provider = provider,
        totalFees = totalFees,
        totalFeesUsd = totalFeesUsd,
        signedQuoteEvidence = signedQuoteEvidence,
        reviewedIdentity = reviewedIdentity,
    )
}
