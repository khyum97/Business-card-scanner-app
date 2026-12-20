package kr.co.cardfolio.data

import android.Manifest
import android.accounts.AccountManager
import android.content.ContentProviderOperation as Op
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.*
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Intents.Insert
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.RawContacts.DefaultAccount.DefaultAccountAndState
import kr.co.cardfolio.core.CardFields
import kr.co.cardfolio.core.ContactRef
import kr.co.cardfolio.core.SaveTarget
import kr.co.cardfolio.core.displayName
import kr.co.cardfolio.core.mobileType
import kr.co.cardfolio.core.primaryTitle

data class Destinations(
    val permitted: Boolean = false,
    val phoneAvailable: Boolean = true,
    val accounts: List<SaveTarget.Cloud> = emptyList()
)

class ContactBook(private val context: Context) {
    private val resolver = context.contentResolver

    fun hasAccess() = permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Discover only contact account identifiers. Do not import the user's address book. */
    fun destinations(): Destinations {
        if (!hasAccess()) return Destinations()
        val accounts = mutableSetOf<SaveTarget.Cloud>()
        fun add(type: String?, name: String?) {
            if (type != null && !name.isNullOrBlank() && supported(type)) {
                accounts.add(SaveTarget.Cloud(type, name))
            }
        }
        val syncTypes = runCatching {
            ContentResolver.getSyncAdapterTypes()
                .filter { it.authority == ContactsContract.AUTHORITY && it.supportsUploading() }
                .map { it.accountType }.toSet()
        }.getOrDefault(emptySet())
        runCatching {
            AccountManager.get(context).accounts.filter { it.type in syncTypes }.forEach { add(it.type, it.name) }
        }
        // The Contacts provider can expose sync accounts hidden from AccountManager on OEM devices.
        val sources = listOf(ContactsContract.Settings.CONTENT_URI, ContactsContract.Groups.CONTENT_URI, RawContacts.CONTENT_URI)
        for (uri in sources) runCatching {
            resolver.query(uri, arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME), null, null, null)
                ?.use { cursor ->
                    while (cursor.moveToNext()) add(cursor.getString(0), cursor.getString(1))
                }
        }
        var local = true
        if (Build.VERSION.SDK_INT >= 36) {
            val state = runCatching { RawContacts.DefaultAccount.getDefaultAccountForNewContacts(resolver) }.getOrNull()
            // Android 16 can redirect an unspecified local insert to the device's cloud default.
            local = state != null && state.state != DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_CLOUD &&
                state.state != DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_SIM
            state?.account?.let { add(it.type, it.name) }
        }
        return Destinations(true, local, accounts.sortedWith(compareBy({ it.type }, { it.account })))
    }

    fun insert(card: CardFields, target: SaveTarget): ContactRef {
        val available = destinations()
        check(available.permitted)
        val raw = Op.newInsert(RawContacts.CONTENT_URI)
        when (target) {
            SaveTarget.Phone -> {
                check(available.phoneAvailable)
                val name = if (Build.VERSION.SDK_INT >= 30) RawContacts.getLocalAccountName(context) else null
                val type = if (Build.VERSION.SDK_INT >= 30) RawContacts.getLocalAccountType(context) else null
                raw.withValue(RawContacts.ACCOUNT_NAME, name).withValue(RawContacts.ACCOUNT_TYPE, type)
            }
            is SaveTarget.Cloud -> {
                check(target in available.accounts)
                raw.withValue(RawContacts.ACCOUNT_TYPE, target.type)
                    .withValue(RawContacts.ACCOUNT_NAME, target.account)
            }
            else -> error("직접 저장할 수 없는 위치입니다.")
        }
        val ops = arrayListOf(raw.build())
        for (row in rows(card)) {
            ops.add(Op.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0)
                .withValues(row).build())
        }
        val result = resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        val id = ContentUris.parseId(requireNotNull(result.first().uri))
        return ContactRef(id, version(id), target)
    }

    /**
     * Only update our own raw record after an explicit choice. Other accounts in the
     * aggregate (and other apps' data types) are outside this batch. A stale version
     * fails atomically, leaving changes from another contacts app untouched.
     */
    fun update(card: CardFields, ref: ContactRef): ContactRef {
        check(hasAccess() && ref.version > 0)
        val id = ref.id
        val ops = arrayListOf(
            Op.newAssertQuery(ContentUris.withAppendedId(RawContacts.CONTENT_URI, id))
                .withValue(RawContacts.VERSION, ref.version)
                .withValue(RawContacts.DELETED, 0)
                .withExpectedCount(1).build()
        )
        val types = listOf(
            StructuredName.CONTENT_ITEM_TYPE, Organization.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE,
            Email.CONTENT_ITEM_TYPE, StructuredPostal.CONTENT_ITEM_TYPE, Website.CONTENT_ITEM_TYPE, Note.CONTENT_ITEM_TYPE
        )
        val matches = types.joinToString(",") { "?" }
        ops.add(Op.newDelete(Data.CONTENT_URI)
            .withSelection("${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE} IN ($matches)",
                (listOf(id.toString()) + types).toTypedArray())
            .build())
        for (row in rows(card)) {
            ops.add(Op.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, id).withValues(row).build())
        }
        resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        return ref.copy(version = version(id))
    }

    private fun version(id: Long): Long = runCatching {
        resolver.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI, id),
            arrayOf(RawContacts.VERSION), null, null, null)?.use {
            if (it.moveToFirst()) it.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    fun viewIntent(ref: ContactRef): Intent? {
        if (!hasAccess()) return null
        val uri = RawContacts.getContactLookupUri(resolver, ContentUris.withAppendedId(RawContacts.CONTENT_URI, ref.id))
        return uri?.let { Intent(Intent.ACTION_VIEW, it) }
    }

    companion object {
        val permissions = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

        private fun supported(type: String) = type == "com.google" || type == "com.osp.app.signin" ||
            type == "com.samsung.android.samsungaccount" || type == "com.samsung.account"

        private fun rows(f: CardFields) = buildList {
            fun row(type: String, fill: ContentValues.() -> Unit) {
                add(ContentValues().apply {
                    put(Data.MIMETYPE, type)
                    fill()
                })
            }
            row(StructuredName.CONTENT_ITEM_TYPE) { put(StructuredName.DISPLAY_NAME, f.displayName) }
            if (listOf(f.company, f.department, f.primaryTitle).any(String::isNotBlank)) {
                row(Organization.CONTENT_ITEM_TYPE) {
                    put(Organization.TYPE, Organization.TYPE_WORK)
                    put(Organization.COMPANY, f.company)
                    put(Organization.DEPARTMENT, f.department)
                    put(Organization.TITLE, f.primaryTitle)
                }
            }
            fun phone(value: String, type: Int) {
                if (value.isNotBlank()) row(Phone.CONTENT_ITEM_TYPE) {
                    put(Phone.TYPE, type)
                    put(Phone.NUMBER, value)
                }
            }
            listOf(f.phone1, f.phone2, f.phone3).forEachIndexed { index, value ->
                phone(value, if (mobileType(value, index == 0)) Phone.TYPE_MOBILE else Phone.TYPE_WORK)
            }
            phone(f.fax, Phone.TYPE_FAX_WORK)
            if (f.email.isNotBlank()) row(Email.CONTENT_ITEM_TYPE) {
                put(Email.TYPE, Email.TYPE_WORK)
                put(Email.ADDRESS, f.email)
            }
            if (f.address.isNotBlank()) row(StructuredPostal.CONTENT_ITEM_TYPE) {
                put(StructuredPostal.TYPE, StructuredPostal.TYPE_WORK)
                put(StructuredPostal.FORMATTED_ADDRESS, f.address)
            }
            if (f.website.isNotBlank()) row(Website.CONTENT_ITEM_TYPE) {
                put(Website.TYPE, Website.TYPE_WORK)
                put(Website.URL, f.website)
            }
            if (f.memo.isNotBlank()) row(Note.CONTENT_ITEM_TYPE) { put(Note.NOTE, f.memo) }
        }

        /** System editor handles destination selection without granting contact access. */
        fun editorIntent(card: CardFields): Intent = Intent(Intent.ACTION_INSERT, RawContacts.CONTENT_URI).apply {
            putExtra(Insert.NAME, card.displayName)
            val otherRows = ArrayList(rows(card).filterNot {
                it.getAsString(Data.MIMETYPE) == StructuredName.CONTENT_ITEM_TYPE
            })
            if (card.phone1.isNotBlank()) {
                putExtra(Insert.PHONE, card.phone1)
                putExtra(Insert.PHONE_TYPE, if (mobileType(card.phone1, true)) Phone.TYPE_MOBILE else Phone.TYPE_WORK)
                val index = otherRows.indexOfFirst { it.getAsString(Data.MIMETYPE) == Phone.CONTENT_ITEM_TYPE }
                if (index >= 0) otherRows.removeAt(index)
            }
            putParcelableArrayListExtra(Insert.DATA, otherRows)
            putExtra("finishActivityOnSaveCompleted", true)
        }
    }
}
