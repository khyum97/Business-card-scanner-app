package kr.co.cardfolio

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import kr.co.cardfolio.core.CardFields
import kr.co.cardfolio.core.Entry
import kr.co.cardfolio.core.SaveTarget
import kr.co.cardfolio.data.CardStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class StoreTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test fun saveReopenUpdateAndDeleteKeepOriginalImageAndOwnCardSeparate() {
        val name = "test-${UUID.randomUUID()}.db"
        val fields = CardFields(name = "조수민", company = "별빛", phone1 = "02-4444-5555", memo = "1\n2")
        val photo = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLUE) }
        var entry: Entry? = null
        try {
            CardStore(app, name).use { db ->
                entry = db.save(Entry(fields = fields, ocr = "원문"), photo)
                db.save(Entry(fields = CardFields(name = "내 명함"), mine = true), null)
                db.save(Entry(fields = CardFields(name = "본인"), mine = true), null)
            }
            val saved = requireNotNull(entry)
            assertTrue(saved.id > 0)
            val image = requireNotNull(saved.image)
            CardStore(app, name).use { db ->
                assertEquals(2, db.all().size)
                assertEquals("본인", db.all().single { it.mine }.fields.name)
                assertEquals(saved, db.all().single { !it.mine })
                assertEquals(640, db.loadPhoto(image, 1000)?.width)
                val changed = db.save(saved.copy(favorite = true, fields = fields.copy(title = "상무")), null)
                assertEquals(image, changed.image)
                assertEquals(saved.created, changed.created)
                assertEquals(changed, db.all().single { !it.mine })
                db.remove(changed)
                assertNull(db.loadPhoto(image, 1000))
                assertTrue(db.all().single().mine)
            }
        } finally {
            app.deleteDatabase(name)
        }
    }

    @Test fun accountPreferencesCanBeReset() {
        val name = "test-${UUID.randomUUID()}.db"
        try {
            CardStore(app, name).use { db ->
                assertEquals(SaveTarget.Book, db.defaultTarget)
                val cloud = SaveTarget.Cloud("com.google", "abc@example.org")
                db.defaultTarget = cloud
                assertEquals(cloud, db.defaultTarget)
                db.defaultTarget = SaveTarget.Phone
                assertEquals(SaveTarget.Phone, db.defaultTarget)
                db.defaultTarget = SaveTarget.Book
                assertEquals(SaveTarget.Book, db.defaultTarget)
            }
        } finally {
            app.deleteDatabase(name)
        }
    }

    @Test fun upgradesV1DatabaseAndManagesBackImageLifecycle() {
        val name = "test-mig-${UUID.randomUUID()}.db"
        val dbFile = app.getDatabasePath(name)
        val front = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.DKGRAY) }
        val back = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.GREEN) }
        val back2 = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.CYAN) }
        try {
            // Create a genuine v1 schema database with an existing card row.
            dbFile.parentFile?.mkdirs()
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { legacy ->
                legacy.execSQL(
                    """CREATE TABLE cards (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL, favorite INTEGER NOT NULL,
                    name TEXT NOT NULL, company TEXT NOT NULL, department TEXT NOT NULL, title TEXT NOT NULL,
                    phone1 TEXT NOT NULL, phone2 TEXT NOT NULL, phone3 TEXT NOT NULL, fax TEXT NOT NULL,
                    email TEXT NOT NULL, address TEXT NOT NULL, website TEXT NOT NULL, memo TEXT NOT NULL,
                    ocr TEXT NOT NULL, image TEXT, raw_id INTEGER, raw_version INTEGER, target TEXT
                    )"""
                )
                legacy.execSQL("CREATE TABLE preferences (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                legacy.execSQL(
                    """INSERT INTO cards (created, favorite, name, company, department, title,
                    phone1, phone2, phone3, fax, email, address, website, memo, ocr, image)
                    VALUES (1000, 1, '기존명함', '기존회사', '', '', '010-1111-2222', '', '', '', '', '', '', '', '기존원문', NULL)"""
                )
                legacy.version = 1
            }

            CardStore(app, name).use { db ->
                val existing = db.all().single()
                assertEquals("기존명함", existing.fields.name)
                assertEquals("", existing.fields.nameEn)
                assertEquals("", existing.fields.titleEn)
                assertEquals("", existing.tags)
                assertTrue(existing.favorite)
                assertNull(existing.backImage)

                val bilingual = existing.copy(
                    fields = existing.fields.copy(nameEn = "Legacy Card", titleEn = "CEO"),
                    tags = "전시회, 코엑스 2026",
                )
                val withBoth = db.save(bilingual, photo = front, backPhoto = back)
                assertEquals("Legacy Card", db.all().single().fields.nameEn)
                assertEquals("CEO", db.all().single().fields.titleEn)
                assertEquals("전시회, 코엑스 2026", db.all().single().tags)
                val fName = requireNotNull(withBoth.image)
                val b1Name = requireNotNull(withBoth.backImage)
                assertEquals(480, db.loadPhoto(fName, 800)?.width)
                assertEquals(480, db.loadPhoto(b1Name, 800)?.width)

                val replaced = db.save(withBoth, backPhoto = back2)
                val b2Name = requireNotNull(replaced.backImage)
                assertEquals(fName, replaced.image)
                assertNotEquals(b1Name, b2Name)
                assertNull(db.loadPhoto(b1Name, 800))
                assertEquals(480, db.loadPhoto(b2Name, 800)?.width)

                val clearedBack = db.save(replaced.copy(backImage = null))
                assertNull(clearedBack.backImage)
                assertNull(db.loadPhoto(b2Name, 800))
                assertEquals(480, db.loadPhoto(fName, 800)?.width)

                val readded = db.save(clearedBack, backPhoto = back)
                val b3Name = requireNotNull(readded.backImage)
                db.remove(readded)
                assertNull(db.loadPhoto(fName, 800))
                assertNull(db.loadPhoto(b3Name, 800))
                assertTrue(db.all().isEmpty())
            }
        } finally {
            app.deleteDatabase(name)
            front.recycle()
            back.recycle()
            back2.recycle()
        }
    }

    @Test fun upgradesV3DatabasePreservingExistingCardsAndPreferences() {
        val name = "test-v3-${UUID.randomUUID()}.db"
        val dbFile = app.getDatabasePath(name)
        try {
            dbFile.parentFile?.mkdirs()
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v3 ->
                v3.execSQL(
                    """CREATE TABLE cards (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL, favorite INTEGER NOT NULL,
                    name TEXT NOT NULL, company TEXT NOT NULL, department TEXT NOT NULL, title TEXT NOT NULL,
                    phone1 TEXT NOT NULL, phone2 TEXT NOT NULL, phone3 TEXT NOT NULL, fax TEXT NOT NULL,
                    email TEXT NOT NULL, address TEXT NOT NULL, website TEXT NOT NULL, memo TEXT NOT NULL,
                    ocr TEXT NOT NULL, image TEXT, back_image TEXT, raw_id INTEGER, raw_version INTEGER, target TEXT,
                    name_en TEXT NOT NULL DEFAULT '', title_en TEXT NOT NULL DEFAULT ''
                    )"""
                )
                v3.execSQL("CREATE TABLE preferences (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                v3.execSQL("INSERT INTO preferences(key, value) VALUES ('share_scope', 'work')")
                v3.execSQL(
                    """INSERT INTO cards (created, favorite, name, company, department, title,
                    phone1, phone2, phone3, fax, email, address, website, memo, ocr, name_en, title_en)
                    VALUES (2000, 0, '삼버전', '예시', '', '팀장', '010-2222-3333', '', '', '', '', '', '', '', '원문', 'Sam', 'Lead')"""
                )
                v3.version = 3
            }

            CardStore(app, name).use { db ->
                val card = db.all().single()
                assertEquals("삼버전", card.fields.name)
                assertEquals("Sam", card.fields.nameEn)
                assertEquals("", card.tags)
                assertNull(card.prevCardId)
                assertEquals(0L, card.archivedAt)
                assertNull(card.accentRgb)
                assertEquals("", card.accentBucket)
                assertEquals(kr.co.cardfolio.core.ShareScope.WORK, db.shareScope)

                val front = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLUE) }
                val withPhoto = db.save(card, photo = front)
                val origImg = requireNotNull(withPhoto.image)
                db.customTagPresets = listOf("부산 전시회", "VIP")
                assertEquals(listOf("부산 전시회", "VIP"), db.customTagPresets)
                val updated = withPhoto.copy(fields = withPhoto.fields.copy(company = "신회사", title = "과장"))
                val (newEntry, archivedOld) = db.saveCareerUpdate(withPhoto, updated, photo = null, archivedAt = 5000L)
                front.recycle()
                assertEquals(withPhoto.id, newEntry.prevCardId)
                assertEquals(5000L, archivedOld.archivedAt)
                assertNull("Career update without new photo must never alias oldCard's JPEG", newEntry.image)
                db.remove(newEntry)
                assertNotNull("Deleting newEntry must keep oldCard's JPEG intact", db.loadPhoto(origImg, 200))
                val (newEntry2, _) = db.saveCareerUpdate(archivedOld, updated, photo = null, archivedAt = 6000L)
                assertTrue(db.updateAccent(newEntry2.id, kr.co.cardfolio.core.AccentInfo(0x1E3A8A, kr.co.cardfolio.core.AccentColor.NAVY, kr.co.cardfolio.core.AccentZone.TOP)))
                val reloadedNew = db.all().single { it.id == newEntry2.id }
                assertEquals(0x1E3A8A, reloadedNew.accentRgb)
                assertEquals("navy", reloadedNew.accentBucket)
                assertEquals("top", reloadedNew.accentZone)
            }
        } finally {
            app.deleteDatabase(name)
        }
    }
}
