package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AddressBookDataSource
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.AddressBookKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

interface AddressBookRepository {
    val contacts: Flow<List<EnhancedABContact>?>

    /**
     * Saves a new contact.
     *
     * @throws GiftCardContactNotAllowedException when [address] is, or may contain, a gift card link or key; nothing
     * is saved then
     */
    suspend fun saveContact(
        name: String,
        address: String,
        chain: String?,
        canWrite: () -> Boolean = { true },
    )

    /**
     * Replaces [contact] with the given values.
     *
     * @throws GiftCardContactNotAllowedException when [address] is, or may contain, a gift card link or key; nothing
     * is saved then
     */
    suspend fun updateContact(
        contact: EnhancedABContact,
        name: String,
        address: String,
        chain: String?,
        canWrite: () -> Boolean = { true },
    )

    suspend fun deleteContact(contact: EnhancedABContact, canWrite: () -> Boolean = { true })

    fun observeContactByAddress(address: String): Flow<EnhancedABContact?>

    suspend fun quarantineUnboundLegacyContacts()

    suspend fun delete()
}

/**
 * A contact's address was, or may have contained, a gift card link or key. Such a link carries the card's spending
 * key, so it is never saved as a contact: from there it would be sent to a swap provider, or leave the device with the
 * address book's backup. The message deliberately names neither the link nor the address.
 */
class GiftCardContactNotAllowedException : IllegalArgumentException("A gift card link cannot be saved as a contact")

internal class ContactMutationExpired : IllegalStateException("The contact action has ended")

private fun requireContactMutation(canWrite: () -> Boolean) {
    if (!canWrite()) throw ContactMutationExpired()
}

/**
 * Throws [GiftCardContactNotAllowedException] when [address] is, or may contain, a gift card link or key.
 */
private fun requireNoGiftCardSecret(address: String) {
    if (GiftCardSecretDetector.mayContainGiftCardSecret(address)) throw GiftCardContactNotAllowedException()
}

data class EnhancedABContact(
    val contact: AddressBookContact,
    val blockchain: SwapBlockchain?
) {
    val name = contact.name
    val address = contact.address
    val lastUpdated = contact.lastUpdated
}

internal sealed interface AddressBookContactRead {
    data object Unknown : AddressBookContactRead
    data class Known(val contact: EnhancedABContact?) : AddressBookContactRead
}

internal fun AddressBookRepository.observeDisplayContact(address: String): Flow<AddressBookContactRead> =
    contacts
        .map { contacts ->
            contacts?.let { AddressBookContactRead.Known(it.find { contact -> contact.address == address }) }
                ?: AddressBookContactRead.Unknown
        }
        .onStart { emit(AddressBookContactRead.Unknown) }
        .distinctUntilChanged()

class AddressBookRepositoryImpl(
    private val addressBookDataSource: AddressBookDataSource,
    private val addressBookKeyStorageProvider: AddressBookKeyStorageProvider,
    private val accountDataSource: AccountDataSource,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val blockchainProvider: BlockchainProvider,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) : AddressBookRepository {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val mutex = Mutex()

    @Suppress("TooGenericExceptionCaught", "MagicNumber")
    @OptIn(ExperimentalCoroutinesApi::class)
    private val addressBook =
        accountDataSource
            .zashiAccount
            .distinctUntilChangedBy { it?.sdkAccount?.accountUuid }
            .combine(walletWriteAccess.version) { account, _ -> account }
            .map { account ->
                val token = walletWriteAccess.token()
                val key = getAddressBookKey(account ?: return@map null, token)
                walletWriteAccess.write(token) { addressBookDataSource.observe(key) }
            }
            .distinctUntilChanged()
            .flatMapLatest { it ?: flowOf(null) }
            .retryWhen { _, attempt ->
                delay(attempt.coerceAtMost(3).seconds)
                true
            }.shareIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(0, 0),
                replay = 1
            )

    override val contacts: Flow<List<EnhancedABContact>?> =
        addressBook
            .map { ab ->
                ab?.contacts?.map { contact ->
                    EnhancedABContact(
                        contact = contact,
                        blockchain = contact.chain?.let { blockchainProvider.getBlockchain(it) }
                    )
                }
            }.distinctUntilChanged()

    override suspend fun saveContact(
        name: String,
        address: String,
        chain: String?,
        canWrite: () -> Boolean,
    ) {
        requireNoGiftCardSecret(address)
        updateAB(canWrite) {
            Twig.info { "Address Book: saving a contact" }
            addressBookDataSource.saveContact(
                name = name,
                address = address,
                chain = chain,
                key = it
            )
        }
    }

    override suspend fun updateContact(
        contact: EnhancedABContact,
        name: String,
        address: String,
        chain: String?,
        canWrite: () -> Boolean,
    ) {
        requireNoGiftCardSecret(address)
        updateAB(canWrite) {
            addressBookDataSource.updateContact(
                contact = contact.contact,
                name = name,
                address = address,
                chain = chain,
                key = it
            )
        }
    }

    override suspend fun deleteContact(contact: EnhancedABContact, canWrite: () -> Boolean) =
        updateAB(canWrite) {
            addressBookDataSource.deleteContact(
                addressBookContact = contact.contact,
                key = it
            )
        }

    override fun observeContactByAddress(address: String): Flow<EnhancedABContact?> =
        contacts
            .filterNotNull()
            .map {
                it.find { contact -> contact.address == address }
            }.distinctUntilChanged()

    override suspend fun delete() {
        mutex.withLock {
            addressBookDataSource.deleteAll()
        }
    }

    override suspend fun quarantineUnboundLegacyContacts() = mutex.withLock {
        addressBookDataSource.quarantineUnboundLegacyContacts()
    }

    private suspend fun updateAB(canWrite: () -> Boolean, block: suspend (AddressBookKey) -> Unit) {
        val token = walletWriteAccess.token()
        requireContactMutation(canWrite)
        val selectedAccount = accountDataSource.getZashiAccount()
        requireContactMutation(canWrite)
        val key = getAddressBookKey(selectedAccount, token, canWrite)
        mutex.withLock {
            checkNotNull(walletWriteAccess.write(token) {
                requireContactMutation(canWrite)
                block(key)
            }) { "Wallet changed before the contact could be saved" }
        }
    }

    private suspend fun getAddressBookKey(
        zashiAccount: ZodlAccount,
        token: Long,
        canWrite: () -> Boolean = { true },
    ): AddressBookKey {
        val key = addressBookKeyStorageProvider.getAddressBookKey()

        return if (key != null) {
            key
        } else {
            val persistableWallet = persistableWalletProvider.requirePersistableWallet()
            val newKey =
                AddressBookKey.derive(
                    seedPhrase = persistableWallet.seedPhrase,
                    network = persistableWallet.network,
                    account = zashiAccount
                )
            checkNotNull(walletWriteAccess.write(token) {
                requireContactMutation(canWrite)
                addressBookKeyStorageProvider.storeAddressBookKey(newKey)
            }) { "Wallet changed before its contact key could be saved" }
            newKey
        }
    }
}
