package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AddressBookDataSource
import co.electriccoin.zcash.ui.common.model.AddressBook
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.AddressBookKeyStorageProvider
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookKey
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class AddressBookReadRecoveryTest {
    @Test
    fun failedReadClearsOldRecipientsUntilRetrySucceeds() =
        runTest {
            val time = Instant.fromEpochMilliseconds(0)
            val old = AddressBookContact("Old", "u1old", time, null)
            val key = mockk<AddressBookKey>()
            val keys = mockk<AddressBookKeyStorageProvider>()
            coEvery { keys.getAddressBookKey() } returns key
            val accounts = mockk<AccountDataSource>()
            every { accounts.zashiAccount } returns flowOf(mockk<ZodlAccount>(relaxed = true))
            val source = mockk<AddressBookDataSource>()
            var reads = 0
            every { source.observe(key) } returns
                flow {
                    if (reads++ == 0) {
                        emit(AddressBook(time, contacts = listOf(old)))
                        throw IOException("Read interrupted")
                    }
                    emit(AddressBook(time, contacts = emptyList()))
                }
            val repository = AddressBookRepositoryImpl(source, keys, accounts, mockk(), mockk())
            val emissions = repository.contacts.take(3).toList()
            val addresses = emissions.map { it?.map { row -> row.address } }
            assertEquals(listOf(listOf(old.address), null, emptyList()), addresses)
        }
}
