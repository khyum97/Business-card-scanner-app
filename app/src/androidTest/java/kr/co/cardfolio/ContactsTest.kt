package kr.co.cardfolio

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.*
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import kr.co.cardfolio.core.CardFields
import kr.co.cardfolio.core.SaveTarget
import kr.co.cardfolio.data.ContactBook
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactsTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS
    )

    @Test fun insertAllFieldsAndGuardAgainstEditingAnExternallyUpdatedRawContact() {
        // Never create contacts on a person's device. Use the dedicated disposable emulator.
        assumeTrue(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val app = ApplicationProvider.getApplicationContext<Context>()
        val resolver = app.contentResolver
        val book = ContactBook(app)
        val fields = CardFields(
            name = "명함첩 테스트", company = "봄 연구소", department = "제작", title = "실장",
            phone1 = "010-0000-0001", phone2 = "02-000-0002", phone3 = "031-000-0003",
            fax = "02-000-0004", email = "card-test@example.org", address = "서울 강남구",
            website = "https://example.org", memo = "회의"
        )
        val link = book.insert(fields, SaveTarget.Phone)
        val rawUri = ContentUris.withAppendedId(RawContacts.CONTENT_URI, link.id)
        fun rows(): Map<String, List<String>> {
            val values = mutableMapOf<String, MutableList<String>>()
            requireNotNull(resolver.query(
                Data.CONTENT_URI, arrayOf(Data.MIMETYPE, Data.DATA1),
                "${Data.RAW_CONTACT_ID}=?", arrayOf(link.id.toString()), null
            )).use { c ->
                while (c.moveToNext()) values.getOrPut(c.getString(0)) { mutableListOf() }.add(c.getString(1).orEmpty())
            }
            return values
        }
        try {
            val actual = rows()
            assertEquals(4, actual[Phone.CONTENT_ITEM_TYPE]?.size)
            assertEquals(fields.email, actual[Email.CONTENT_ITEM_TYPE]?.single())
            assertEquals(fields.memo, actual[Note.CONTENT_ITEM_TYPE]?.single())
            assertEquals(fields.company, actual[Organization.CONTENT_ITEM_TYPE]?.single())
            assertEquals(fields.address, actual[StructuredPostal.CONTENT_ITEM_TYPE]?.single())
            assertEquals(fields.website, actual[Website.CONTENT_ITEM_TYPE]?.single())
            assertNotNull(book.viewIntent(link))
            val updated = book.update(fields.copy(phone2 = "", memo = "수정한 메모"), link)
            assertEquals(link.id, updated.id)
            assertEquals(3, rows()[Phone.CONTENT_ITEM_TYPE]?.size)
            assertEquals("수정한 메모", rows()[Note.CONTENT_ITEM_TYPE]?.single())
            assertThrows(Exception::class.java) { book.update(fields, link) }
            assertEquals("수정한 메모", rows()[Note.CONTENT_ITEM_TYPE]?.single())
        } finally {
            resolver.delete(rawUri, null, null)
        }
    }

    @Test fun fallbackOpensPrefilledSystemEditor() {
        val fields = CardFields(name = "김하나", phone1 = "010-0000-0000", email = "app@example.org")
        val intent = ContactBook.editorIntent(fields)
        assertEquals(android.content.Intent.ACTION_INSERT, intent.action)
        assertEquals(fields.name, intent.getStringExtra(ContactsContract.Intents.Insert.NAME))
        assertEquals(fields.phone1, intent.getStringExtra(ContactsContract.Intents.Insert.PHONE))
    }
}
