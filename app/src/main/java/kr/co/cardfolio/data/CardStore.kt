package kr.co.cardfolio.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kr.co.cardfolio.core.AccentColor
import kr.co.cardfolio.core.AccentInfo
import kr.co.cardfolio.core.AccentZone
import kr.co.cardfolio.core.BackupPayload
import kr.co.cardfolio.core.CardBackup
import kr.co.cardfolio.core.CardFields
import kr.co.cardfolio.core.ContactRef
import kr.co.cardfolio.core.ContextTags
import kr.co.cardfolio.core.Entry
import kr.co.cardfolio.core.MergePlan
import kr.co.cardfolio.core.RestoreResult
import kr.co.cardfolio.core.SaveTarget
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipFile

/** Call on Dispatchers.IO. Only app-private, rectified JPEGs are retained. */
class CardStore(context: Context, name: String = "cards.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, DB_VERSION) {
    private val images = File(context.filesDir, "scans")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE cards (
            id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL, favorite INTEGER NOT NULL,
            name TEXT NOT NULL, company TEXT NOT NULL, department TEXT NOT NULL, title TEXT NOT NULL,
            phone1 TEXT NOT NULL, phone2 TEXT NOT NULL, phone3 TEXT NOT NULL, fax TEXT NOT NULL,
            email TEXT NOT NULL, address TEXT NOT NULL, website TEXT NOT NULL, memo TEXT NOT NULL,
            ocr TEXT NOT NULL, image TEXT, back_image TEXT, raw_id INTEGER, raw_version INTEGER, target TEXT,
            name_en TEXT NOT NULL DEFAULT '', title_en TEXT NOT NULL DEFAULT '',
            tags TEXT NOT NULL DEFAULT '',
            prev_card_id INTEGER, archived_at INTEGER NOT NULL DEFAULT 0,
            accent_rgb INTEGER, accent_bucket TEXT NOT NULL DEFAULT '', accent_zone TEXT NOT NULL DEFAULT ''
            )"""
        )
        db.execSQL("CREATE TABLE preferences (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion in 1 until DB_VERSION && newVersion == DB_VERSION) {
            if (oldVersion < 2) {
                // Additive nullable column: preserves all existing v1 cards without table rebuild.
                db.execSQL("ALTER TABLE cards ADD COLUMN back_image TEXT")
            }
            if (oldVersion < 3) {
                // Additive columns with empty defaults: preserves all existing v1/v2 cards.
                db.execSQL("ALTER TABLE cards ADD COLUMN name_en TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cards ADD COLUMN title_en TEXT NOT NULL DEFAULT ''")
            }
            if (oldVersion < 4) {
                // Additive column with empty default: preserves all existing v1/v2/v3 cards.
                db.execSQL("ALTER TABLE cards ADD COLUMN tags TEXT NOT NULL DEFAULT ''")
            }
            if (oldVersion < 5) {
                // Additive columns for career-change history and logo accent color/zone index.
                db.execSQL("ALTER TABLE cards ADD COLUMN prev_card_id INTEGER")
                db.execSQL("ALTER TABLE cards ADD COLUMN archived_at INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE cards ADD COLUMN accent_rgb INTEGER")
                db.execSQL("ALTER TABLE cards ADD COLUMN accent_bucket TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cards ADD COLUMN accent_zone TEXT NOT NULL DEFAULT ''")
            }
            return
        }
        error("지원하지 않는 명함첩 버전입니다. ($oldVersion → $newVersion)")
    }

    var defaultTarget: SaveTarget
        get() = readableDatabase.rawQuery("SELECT value FROM preferences WHERE key='target'", null).use {
            if (it.moveToFirst()) targetFrom(it.getString(0)) else SaveTarget.Book
        }
        set(value) {
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO preferences(key,value) VALUES ('target',?)",
                arrayOf(targetToString(value))
            )
        }

    var aiAssistEnabled: Boolean
        get() = readableDatabase.rawQuery("SELECT value FROM preferences WHERE key='ai_assist'", null).use {
            if (it.moveToFirst()) it.getString(0) != "0" else true
        }
        set(value) {
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO preferences(key,value) VALUES ('ai_assist',?)",
                arrayOf(if (value) "1" else "0")
            )
        }

    var shareScope: kr.co.cardfolio.core.ShareScope
        get() = readableDatabase.rawQuery("SELECT value FROM preferences WHERE key='share_scope'", null).use {
            kr.co.cardfolio.core.ShareScope.fromId(if (it.moveToFirst()) it.getString(0) else null)
        }
        set(value) {
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO preferences(key,value) VALUES ('share_scope',?)",
                arrayOf(value.id)
            )
        }

    var customTagPresets: List<String>
        get() = readableDatabase.rawQuery("SELECT value FROM preferences WHERE key='tag_presets'", null).use {
            if (it.moveToFirst()) ContextTags.parsePresets(it.getString(0).orEmpty()) else emptyList()
        }
        set(value) {
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO preferences(key,value) VALUES ('tag_presets',?)",
                arrayOf(ContextTags.formatPresets(value))
            )
        }

    fun all(): List<Entry> = readableDatabase.query(
        "cards", null, null, null, null, null, "created DESC, id DESC"
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.entry()) } }

    @Synchronized
    fun save(entry: Entry, photo: Bitmap? = null, backPhoto: Bitmap? = null): Entry {
        val db = writableDatabase
        val id = if (entry.mine) OWN_ID else entry.id
        var oldImage: String? = null
        var oldBackImage: String? = null
        if (id != 0L) {
            db.rawQuery("SELECT image, back_image FROM cards WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) {
                    oldImage = it.getString(0)
                    oldBackImage = it.getString(1)
                }
            }
        }
        val image = photo?.let { "${UUID.randomUUID()}.jpg" } ?: entry.image
        val backImage = backPhoto?.let { "${UUID.randomUUID()}.jpg" } ?: entry.backImage
        val record = entry.copy(id = id, image = image, backImage = backImage)
        fun writeJpeg(bitmap: Bitmap, fileName: String) {
            if (!images.isDirectory && !images.mkdirs()) throw IOException("사진 폴더 생성 실패")
            File(images, fileName).outputStream().buffered().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) throw IOException("사진 저장 실패")
            }
        }
        val saved = try {
            if (photo != null && image != null) writeJpeg(photo, image)
            if (backPhoto != null && backImage != null) writeJpeg(backPhoto, backImage)
            val values = record.values()
            when {
                entry.mine -> {
                    values.put("id", OWN_ID)
                    check(db.replaceOrThrow("cards", null, values) == OWN_ID)
                    record
                }
                id == 0L -> record.copy(id = db.insertOrThrow("cards", null, values))
                else -> {
                    check(id > 0 && db.update("cards", values, "id=?", arrayOf(id.toString())) == 1)
                    record
                }
            }
        } catch (problem: Exception) {
            if (photo != null && image != null) File(images, image).delete()
            if (backPhoto != null && backImage != null) File(images, backImage).delete()
            throw problem
        }
        if (oldImage != null && oldImage != saved.image) File(images, oldImage).delete()
        if (oldBackImage != null && oldBackImage != saved.backImage) File(images, oldBackImage).delete()
        return saved
    }

    fun link(id: Long, ref: ContactRef) {
        require(id > 0)
        val values = ContentValues().apply {
            put("raw_id", ref.id)
            put("raw_version", ref.version)
            put("target", targetToString(ref.target))
        }
        check(writableDatabase.update("cards", values, "id=?", arrayOf(id.toString())) == 1)
    }

    @Synchronized
    fun updateTags(id: Long, tags: String) {
        val clean = ContextTags.format(ContextTags.parse(tags))
        val values = ContentValues().apply { put("tags", clean) }
        check(writableDatabase.update("cards", values, "id=?", arrayOf(id.toString())) == 1)
    }

    @Synchronized
    fun updateFavorite(id: Long, favorite: Boolean) {
        val values = ContentValues().apply { put("favorite", if (favorite) 1 else 0) }
        check(writableDatabase.update("cards", values, "id=?", arrayOf(id.toString())) == 1)
    }

    @Synchronized
    fun updateAccent(id: Long, info: AccentInfo?): Boolean {
        val values = ContentValues().apply {
            if (info == null) {
                putNull("accent_rgb")
                put("accent_bucket", AccentColor.NONE_ID)
                put("accent_zone", "")
            } else {
                put("accent_rgb", info.rgb and 0xFFFFFF)
                put("accent_bucket", info.bucket.id)
                put("accent_zone", info.zone.id)
            }
        }
        return writableDatabase.update("cards", values, "id=?", arrayOf(id.toString())) == 1
    }

    @Synchronized
    fun unarchiveCard(id: Long) {
        val values = ContentValues().apply { put("archived_at", 0L) }
        check(writableDatabase.update("cards", values, "id=?", arrayOf(id.toString())) == 1)
    }

    /**
     * Atomically saves a new card linked to oldEntry via prev_card_id and marks oldEntry archived.
     * Never deletes or modifies oldEntry's JPEGs, OCR, memo, tags, or contact link.
     */
    @Synchronized
    fun saveCareerUpdate(
        oldEntry: Entry,
        newEntry: Entry,
        photo: Bitmap? = null,
        backPhoto: Bitmap? = null,
        archivedAt: Long = System.currentTimeMillis(),
    ): Pair<Entry, Entry> {
        require(oldEntry.id > 0L && !oldEntry.mine && !newEntry.mine)
        val db = writableDatabase
        val image = photo?.let { "${UUID.randomUUID()}.jpg" }
            ?: newEntry.image?.takeUnless { it == oldEntry.image }
        val backImage = backPhoto?.let { "${UUID.randomUUID()}.jpg" }
            ?: newEntry.backImage?.takeUnless { it == oldEntry.backImage }
        val record = newEntry.copy(
            id = 0L,
            mine = false,
            image = image,
            backImage = backImage,
            prevCardId = oldEntry.id,
            archivedAt = 0L,
            contact = null,
        )
        fun writeJpeg(bitmap: Bitmap, fileName: String) {
            if (!images.isDirectory && !images.mkdirs()) throw IOException("사진 폴더 생성 실패")
            File(images, fileName).outputStream().buffered().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) throw IOException("사진 저장 실패")
            }
        }
        var committed = false
        val savedNew: Entry
        try {
            if (photo != null && image != null) writeJpeg(photo, image)
            if (backPhoto != null && backImage != null) writeJpeg(backPhoto, backImage)
            db.beginTransaction()
            try {
                val insertedId = db.insertOrThrow("cards", null, record.values())
                check(insertedId > 0L)
                val archiveValues = ContentValues().apply { put("archived_at", archivedAt) }
                check(db.update("cards", archiveValues, "id=?", arrayOf(oldEntry.id.toString())) == 1)
                savedNew = record.copy(id = insertedId)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            committed = true
        } finally {
            if (!committed) {
                if (photo != null && image != null) File(images, image).delete()
                if (backPhoto != null && backImage != null) File(images, backImage).delete()
            }
        }
        return savedNew to oldEntry.copy(archivedAt = archivedAt)
    }

    @Synchronized
    fun remove(entry: Entry) {
        if (writableDatabase.delete("cards", "id=?", arrayOf(entry.id.toString())) == 1) {
            entry.image?.let { File(images, it).delete() }
            entry.backImage?.let { File(images, it).delete() }
        }
    }

    fun loadPhoto(name: String, maxDimension: Int): Bitmap? {
        require(maxDimension > 0)
        val path = File(images, name)
        if (!path.isFile || path.parentFile != images) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path.path, options)
        val longest = maxOf(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        while (longest / (2 * options.inSampleSize.coerceAtLeast(1)) >= maxDimension) {
            options.inSampleSize = 2 * options.inSampleSize.coerceAtLeast(1)
        }
        return BitmapFactory.decodeFile(path.path, options)
    }

    fun openImageStream(name: String): InputStream? {
        if (!CardBackup.isSafeImageName(name)) return null
        val path = File(images, name)
        if (!path.isFile || path.parentFile != images) return null
        return path.inputStream()
    }

    /**
     * Atomically imports merged backup cards and fresh UUID image copies inside one DB transaction.
     * On any failure, deletes every newly copied JPEG so no orphans or partial records remain.
     */
    @Synchronized
    fun restoreFromBackup(payload: BackupPayload, plan: MergePlan, zipFile: File): RestoreResult {
        val db = writableDatabase
        val createdFiles = mutableListOf<File>()
        val obsoleteOwnFiles = mutableListOf<String>()
        var totalBytes = 0L
        var missingPhotos = 0

        fun copyPhoto(zip: ZipFile, origName: String?): String? {
            if (origName == null) return null
            if (!images.isDirectory && !images.mkdirs()) throw IOException("사진 폴더 생성 실패")
            val freshName = "${UUID.randomUUID()}.jpg"
            val dest = File(images, freshName)
            val copied = CardBackup.copyVerifiedImage(zip, origName, dest, totalBytes)
            if (copied == null) {
                missingPhotos++
                return null
            }
            totalBytes += copied
            createdFiles.add(dest)
            return freshName
        }

        var committed = false
        try {
            val zip = ZipFile(zipFile)
            try {
                db.beginTransaction()
                try {
                    if (plan.importOwnCard) {
                        val own = payload.ownCard
                        if (own != null) {
                            db.rawQuery("SELECT image, back_image FROM cards WHERE id=?", arrayOf(OWN_ID.toString())).use {
                                if (it.moveToFirst()) {
                                    it.getString(0)?.takeIf { s -> s.isNotBlank() }?.let(obsoleteOwnFiles::add)
                                    it.getString(1)?.takeIf { s -> s.isNotBlank() }?.let(obsoleteOwnFiles::add)
                                }
                            }
                            val ownImg = copyPhoto(zip, own.image)
                            val ownBack = copyPhoto(zip, own.backImage)
                            val record = own.copy(
                                id = OWN_ID,
                                mine = true,
                                image = ownImg,
                                backImage = ownBack,
                                contact = null,
                                tags = ContextTags.format(ContextTags.parse(own.tags)),
                            )
                            val values = record.values().apply { put("id", OWN_ID) }
                            check(db.replaceOrThrow("cards", null, values) == OWN_ID)
                        }
                    }

                    val insertedIds = LongArray(plan.toImport.size)
                    for ((idx, entry) in plan.toImport.withIndex()) {
                        val fImg = copyPhoto(zip, entry.image)
                        val bImg = copyPhoto(zip, entry.backImage)
                        val record = entry.copy(
                            id = 0L,
                            mine = false,
                            image = fImg,
                            backImage = bImg,
                            contact = null,
                            prevCardId = null,
                            tags = ContextTags.format(ContextTags.parse(entry.tags)),
                        )
                        val insertedId = db.insertOrThrow("cards", null, record.values())
                        check(insertedId > 0L)
                        insertedIds[idx] = insertedId
                    }
                    // Second pass resolves prev_card_id regardless of DESC ordering in plan.toImport.
                    for ((childPos, parentPos) in plan.importPrevIndices) {
                        val childId = insertedIds.getOrNull(childPos) ?: continue
                        val parentId = insertedIds.getOrNull(parentPos) ?: continue
                        if (childId > 0L && parentId > 0L && childId != parentId) {
                            val linkValues = ContentValues().apply { put("prev_card_id", parentId) }
                            db.update("cards", linkValues, "id=?", arrayOf(childId.toString()))
                        }
                    }
                    for ((childPos, existingParentId) in plan.importPrevExistingIds) {
                        val childId = insertedIds.getOrNull(childPos) ?: continue
                        if (childId > 0L && existingParentId > 0L && childId != existingParentId) {
                            val linkValues = ContentValues().apply { put("prev_card_id", existingParentId) }
                            db.update("cards", linkValues, "id=?", arrayOf(childId.toString()))
                        }
                    }

                    if (plan.applyPrefs) {
                        db.execSQL(
                            "INSERT OR REPLACE INTO preferences(key,value) VALUES ('target',?)",
                            arrayOf(targetToString(payload.prefs.defaultTarget)),
                        )
                        db.execSQL(
                            "INSERT OR REPLACE INTO preferences(key,value) VALUES ('ai_assist',?)",
                            arrayOf(if (payload.prefs.aiAssistEnabled) "1" else "0"),
                        )
                        db.execSQL(
                            "INSERT OR REPLACE INTO preferences(key,value) VALUES ('share_scope',?)",
                            arrayOf(payload.prefs.shareScope.id),
                        )
                        if (payload.prefs.customTagPresets.isNotEmpty()) {
                            val current = db.rawQuery("SELECT value FROM preferences WHERE key='tag_presets'", null).use {
                                if (it.moveToFirst()) ContextTags.parsePresets(it.getString(0).orEmpty()) else emptyList()
                            }
                            val merged = ContextTags.formatPresets(current + payload.prefs.customTagPresets)
                            db.execSQL(
                                "INSERT OR REPLACE INTO preferences(key,value) VALUES ('tag_presets',?)",
                                arrayOf(merged),
                            )
                        }
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                committed = true
            } finally {
                // Never let a post-commit ZIP close error roll back or delete committed photos.
                if (committed) runCatching { zip.close() } else zip.close()
            }
        } catch (problem: Exception) {
            if (!committed) createdFiles.forEach { it.delete() }
            throw problem
        }

        // Delete replaced ownCard JPEGs only after DB transaction commits successfully.
        for (old in obsoleteOwnFiles) {
            if (CardBackup.isSafeImageName(old)) File(images, old).delete()
        }
        return RestoreResult(
            importedCards = plan.toImport.size,
            skippedDuplicates = plan.skippedDuplicates,
            restoredOwnCard = plan.importOwnCard && payload.ownCard != null,
            restoredPrefs = plan.applyPrefs,
            missingPhotos = missingPhotos,
        )
    }

    private fun Entry.values() = ContentValues().apply {
        put("created", created)
        put("favorite", if (favorite) 1 else 0)
        with(fields) {
            put("name", name)
            put("name_en", nameEn)
            put("company", company)
            put("department", department)
            put("title", title)
            put("title_en", titleEn)
            put("phone1", phone1)
            put("phone2", phone2)
            put("phone3", phone3)
            put("fax", fax)
            put("email", email)
            put("address", address)
            put("website", website)
            put("memo", memo)
        }
        put("image", image)
        put("back_image", backImage)
        put("ocr", ocr)
        put("tags", kr.co.cardfolio.core.ContextTags.format(kr.co.cardfolio.core.ContextTags.parse(tags)))
        put("raw_id", contact?.id)
        put("raw_version", contact?.version)
        put("target", contact?.target?.let(::targetToString))
        put("prev_card_id", prevCardId)
        put("archived_at", archivedAt)
        put("accent_rgb", accentRgb?.and(0xFFFFFF))
        put("accent_bucket", accentBucket)
        put("accent_zone", accentZone)
    }

    private fun Cursor.entry(): Entry {
        fun text(key: String) = getString(getColumnIndexOrThrow(key)).orEmpty()
        fun number(key: String) = getLong(getColumnIndexOrThrow(key))
        val prevIdx = getColumnIndexOrThrow("prev_card_id")
        val accentIdx = getColumnIndexOrThrow("accent_rgb")
        val id = number("id")
        return Entry(
            id = id,
            mine = id == OWN_ID,
            created = number("created"),
            favorite = number("favorite") != 0L,
            fields = CardFields(
                name = text("name"), company = text("company"), department = text("department"), title = text("title"),
                phone1 = text("phone1"), phone2 = text("phone2"), phone3 = text("phone3"), fax = text("fax"),
                email = text("email"), address = text("address"), website = text("website"), memo = text("memo"),
                nameEn = text("name_en"), titleEn = text("title_en")
            ),
            image = text("image").ifBlank { null },
            backImage = text("back_image").ifBlank { null },
            ocr = text("ocr"),
            tags = text("tags"),
            contact = if (isNull(getColumnIndexOrThrow("raw_id"))) null else
                ContactRef(number("raw_id"), number("raw_version"), targetFrom(text("target"))),
            prevCardId = if (isNull(prevIdx)) null else getLong(prevIdx),
            archivedAt = number("archived_at"),
            accentRgb = if (isNull(accentIdx)) null else getInt(accentIdx) and 0xFFFFFF,
            accentBucket = text("accent_bucket"),
            accentZone = text("accent_zone"),
        )
    }

    private fun targetToString(target: SaveTarget): String = when (target) {
        SaveTarget.Book -> "book"
        SaveTarget.Phone -> "phone"
        SaveTarget.Editor -> "editor"
        is SaveTarget.Cloud -> JSONObject().put("type", target.type).put("name", target.account).toString()
    }

    private fun targetFrom(key: String): SaveTarget = when (key) {
        "phone" -> SaveTarget.Phone
        "editor" -> SaveTarget.Editor
        "book" -> SaveTarget.Book
        else -> runCatching {
            JSONObject(key).run { SaveTarget.Cloud(getString("type"), getString("name")) }
        }.getOrDefault(SaveTarget.Book)
    }

    private companion object {
        const val DB_VERSION = 5
        // All captured cards have positive SQLite IDs. Only this slot holds the user's profile.
        const val OWN_ID = -2L
    }
}
