package co.electriccoin.zcash.ui.common.datasource

import co.electriccoin.zcash.ui.common.provider.ADDRESS_BOOK_TEMP_FILE_SUFFIX
import co.electriccoin.zcash.ui.common.provider.AddressBookProviderImpl
import co.electriccoin.zcash.ui.common.provider.AddressBookStorageProvider
import co.electriccoin.zcash.ui.common.provider.DirectorySync
import co.electriccoin.zcash.ui.common.repository.ContactMutationExpired
import co.electriccoin.zcash.ui.common.serialization.ADDRESS_BOOK_ENCRYPTION_KEY_SIZE
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookEncryptorImpl
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookKey
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookSerializer
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.util.SecretBytes
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddressBookRecipientUniquenessTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun storageRejectsDuplicateSwapRecipientsEvenIfFormValidationHasNotFinished() = runTest {
        val (source, key, file) = encryptedBook()
        val btc = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"
        val evm = "0x" + "a".repeat(40)
        val witness = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        val cash = "qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a"
        source.saveContact("Bitcoin", btc, "btc", key)
        source.saveContact("Witness", witness, "btc", key)
        source.saveContact("Cash", "bitcoincash:$cash", "bch", key)
        source.saveContact("Ethereum", evm, "eth", key)
        source.saveContact("Base", evm, "base", key)
        val base = source.observe(key).filterNotNull().first().contacts.single { it.name == "Base" }
        val before = file.readBytes()
        val duplicates = listOf(
            btc to "BTC", ("0x" + "A".repeat(40)) to "eth", witness.uppercase() to "btc", cash.uppercase() to "bch"
        )
        for ((address, network) in duplicates) {
            assertFailsWith<IllegalStateException> { source.saveContact("Duplicate", address, network, key) }
            assertFailsWith<IllegalStateException> { source.updateContact(base, "Changed", address, network, key) }
        }
        assertContentEquals(before, file.readBytes())
    }

    private fun encryptedBook(): Triple<AddressBookDataSourceImpl, AddressBookKey, File> {
        val key = AddressBookKey(
            SecretBytes.copyFrom(ByteArray(ADDRESS_BOOK_ENCRYPTION_KEY_SIZE), InsecureSecretKeyAccess.get())
        )
        val file = File(directory.root, "contacts")
        val legacy = File(directory.root, "legacy")
        val storage = mockk<AddressBookStorageProvider> {
            every { getStorageFile(key) } answers { file.takeIf { it.exists() } }
            every { getStorageTarget(key) } returns file
            every { getLegacyUnencryptedStorageTarget() } returns legacy
        }
        val serializer = AddressBookSerializer()
        val sync = DirectorySync {}
        val provider = AddressBookProviderImpl(AddressBookEncryptorImpl(serializer), serializer, sync)
        val source = AddressBookDataSourceImpl(storage, provider, sync)
        return Triple(source, key, file)
    }

    @Test
    fun equivalentSuiRecipientCannotBeAddedOrUsedToReplaceAnotherContact() = runTest {
        val (source, key, file) = encryptedBook()
        source.saveContact("Original", "0x1", "SUI", key)
        source.saveContact("Original", "0x1", "SUI", key)
        source.saveContact("Other", "0x2", "sui", key)
        val before = file.readBytes()
        val other = source.observe(key).filterNotNull().first().contacts.last()
        val full = "0x${"1".padStart(64, '0')}"

        assertFailsWith<IllegalStateException> { source.saveContact("Duplicate", full, "sui", key) }
        assertFailsWith<IllegalStateException> { source.updateContact(other, "Changed", full, "sui", key) }

        listOf("   ", " Original ", "x".repeat(33)).forEach { name ->
            assertFailsWith<IllegalStateException> { source.saveContact(name, "0x3", "sui", key) }
            assertFailsWith<IllegalStateException> { source.updateContact(other, name, "0x2", "sui", key) }
        }

        var admissionChecks = 0
        assertFailsWith<ContactMutationExpired> {
            source.saveContact("Late addition", "0x3", "sui", key) { admissionChecks++ == 0 }
        }
        admissionChecks = 0
        assertFailsWith<ContactMutationExpired> {
            source.updateContact(other, "Late edit", "0x2", "sui", key) { admissionChecks++ == 0 }
        }
        val temporary = File(directory.root, file.name + ADDRESS_BOOK_TEMP_FILE_SUFFIX)
        admissionChecks = 0
        assertFailsWith<ContactMutationExpired> {
            source.deleteContact(other, key) {
                if (admissionChecks++ == 0) {
                    true
                } else {
                    assertTrue(temporary.exists())
                    false
                }
            }
        }
        assertEquals(2, admissionChecks)
        assertFalse(temporary.exists())
        assertContentEquals(before, file.readBytes())
        val contacts = source.observe(key).filterNotNull().first().contacts
        assertEquals(listOf("Original" to "0x1", "Other" to "0x2"), contacts.map { it.name to it.address })

        source.saveContact("Native", "zcash-address", null, key)
        assertFailsWith<IllegalStateException> { source.saveContact("Alias", "zcash-address", "ZEC", key) }
        assertFailsWith<IllegalStateException> { source.updateContact(other, "Other", "zcash-address", "zec", key) }
        val native = source.observe(key).filterNotNull().first().contacts.last()
        source.updateContact(native, "Renamed", "zcash-address", "ZEC", key)
        assertFailsWith<IllegalStateException> { source.saveContact("Alias", "zcash-address", null, key) }
    }
}
