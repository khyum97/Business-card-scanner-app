package kr.co.cardfolio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class BackupAndTagsTest {

    private val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46)

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("cardfolio-backup-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun encryptedBackupRoundTripsCardsOwnCardPhotosTagsAndPrefsWithoutContactRef() = withTempDir { dir ->
        val card1 = Entry(
            id = 42L,
            created = 1700000000000L,
            favorite = true,
            fields = CardFields(
                name = "김민수",
                nameEn = "Minsu Kim",
                company = "(주)한빛정공",
                department = "영업팀",
                title = "팀장",
                titleEn = "Team Lead",
                phone1 = "010-1234-5678",
                phone2 = "02-555-1234 ext. 101",
                fax = "02-555-1235",
                email = "ms.kim@hanbit.example",
                address = "서울특별시 강남구 테헤란로 123\n예시빌딩 5층",
                website = "https://hanbit.example",
                memo = "전시회 상담 \"중요\"\n후속 견적\\송부",
            ),
            image = "front_1.jpg",
            backImage = "back_1.jpg",
            ocr = "김민수\n한빛정공\n\n[뒷면]\n정밀 판금",
            tags = "전시회, 코엑스 2026",
            contact = ContactRef(999L, 7L, SaveTarget.Cloud("com.google", "user@example.com")),
        )
        val own = Entry(
            id = -2L,
            mine = true,
            created = 1699999999000L,
            fields = CardFields(name = "홍길동", company = "명함첩", phone1 = "010-9999-0000"),
            image = "own_front.jpg",
        )
        val payload = BackupPayload(
            exportedAt = 1700001111000L,
            appVersion = "1.1.0",
            cards = listOf(card1),
            ownCard = own,
            prefs = BackupPrefs(
                defaultTarget = SaveTarget.Cloud("com.google", "user@example.com"),
                aiAssistEnabled = false,
                shareScope = ShareScope.CLIENT,
            ),
        )
        val images = mapOf(
            "front_1.jpg" to fakeJpeg,
            "back_1.jpg" to (fakeJpeg + byteArrayOf(1, 2, 3)),
            "own_front.jpg" to (fakeJpeg + byteArrayOf(9, 8)),
        )
        val encrypted = ByteArrayOutputStream()
        CardBackup.writeEncryptedBackup(
            payload = payload,
            password = "StrongPassword!1".toCharArray(),
            tempZipFile = File(dir, "enc.zip"),
            output = encrypted,
            imageProvider = { name -> images[name]?.let(::ByteArrayInputStream) },
            iterations = 10_000,
        )
        val bytes = encrypted.toByteArray()
        assertTrue(bytes.size > CardBackup.HEADER_BYTES)

        val outZip = File(dir, "dec.zip")
        CardBackup.decryptToZipFile(ByteArrayInputStream(bytes), "StrongPassword!1".toCharArray(), outZip)
        assertTrue(outZip.isFile)
        val restored = CardBackup.readPayload(outZip)
        assertEquals("1.1.0", restored.appVersion)
        assertEquals(1700001111000L, restored.exportedAt)
        assertEquals(SaveTarget.Cloud("com.google", "user@example.com"), restored.prefs.defaultTarget)
        assertFalse(restored.prefs.aiAssistEnabled)
        assertEquals(ShareScope.CLIENT, restored.prefs.shareScope)

        val r1 = restored.cards.single()
        assertEquals(0L, r1.id)
        assertNull("Device-local contact link must never be exported or restored", r1.contact)
        assertEquals(card1.fields, r1.fields)
        assertEquals(card1.tags, r1.tags)
        assertEquals(card1.ocr, r1.ocr)
        assertTrue(r1.favorite)
        assertEquals("front_1.jpg", r1.image)
        assertEquals("back_1.jpg", r1.backImage)
        assertNotNull(restored.ownCard)
        assertTrue(restored.ownCard!!.mine)
        assertEquals(3, CardBackup.countReferencedPhotos(restored, outZip))

        ZipFile(outZip).use { zf ->
            val copied = File(dir, "copied.jpg")
            val n = CardBackup.copyVerifiedImage(zf, "front_1.jpg", copied, 0L)
            assertEquals(fakeJpeg.size.toLong(), n)
            assertTrue(copied.readBytes().contentEquals(fakeJpeg))
        }
    }

    @Test
    fun wrongPasswordHeaderTamperAndCipherTamperFailClosedAndDeleteTempZip() = withTempDir { dir ->
        val payload = BackupPayload(
            exportedAt = 1L,
            appVersion = "1.1.0",
            cards = listOf(Entry(fields = CardFields(name = "테스트", phone1 = "010-1111-2222"))),
            ownCard = null,
            prefs = BackupPrefs(),
        )
        val out = ByteArrayOutputStream()
        CardBackup.writeEncryptedBackup(
            payload, "correct-pass".toCharArray(), File(dir, "e.zip"), out, { null }, iterations = 10_000,
        )
        val valid = out.toByteArray()

        fun assertRejected(data: ByteArray, pw: String, expected: BackupException.Kind) {
            val dec = File(dir, "bad-${System.nanoTime()}.zip")
            try {
                CardBackup.decryptToZipFile(ByteArrayInputStream(data), pw.toCharArray(), dec)
                fail("Expected BackupException($expected)")
            } catch (e: BackupException) {
                assertEquals(expected, e.kind)
                assertFalse("Temp plaintext ZIP must be deleted on failure", dec.exists())
            }
        }

        // Wrong password
        assertRejected(valid, "wrong-pass!!", BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED)
        // Tampered header (AAD protects iteration byte)
        val badHeader = valid.copyOf().also { it[13] = (it[13].toInt() xor 1).toByte() }
        assertRejected(badHeader, "correct-pass", BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED)
        // Tampered ciphertext byte
        val badCipher = valid.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
        assertRejected(badCipher, "correct-pass", BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED)
        // Bad magic
        val badMagic = "NOTCFBK0123456789".toByteArray()
        assertRejected(badMagic, "correct-pass", BackupException.Kind.UNSUPPORTED_FORMAT)
        // Short password rejected on export
        try {
            CardBackup.writeEncryptedBackup(payload, "1234567".toCharArray(), File(dir, "s.zip"), ByteArrayOutputStream(), { null }, iterations = 10_000)
            fail("Expected PASSWORD_TOO_SHORT")
        } catch (e: BackupException) {
            assertEquals(BackupException.Kind.PASSWORD_TOO_SHORT, e.kind)
        }
    }

    @Test
    fun readPayloadRejectsTraversalAndUnexpectedEntries() = withTempDir { dir ->
        val badZip = File(dir, "traversal.zip")
        ZipOutputStream(badZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(CardBackup.encodeManifest(BackupPayload(exportedAt = 1L, appVersion = "1.1.0", cards = emptyList(), ownCard = null, prefs = BackupPrefs())).toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("images/../evil.jpg"))
            zos.write(fakeJpeg)
            zos.closeEntry()
        }
        try {
            CardBackup.readPayload(badZip)
            fail("Expected INVALID_CONTENT for path traversal entry")
        } catch (e: BackupException) {
            assertEquals(BackupException.Kind.INVALID_CONTENT, e.kind)
        }
        assertFalse(CardBackup.isSafeImageName("../a.jpg"))
        assertFalse(CardBackup.isSafeImageName("sub/a.jpg"))
        assertFalse(CardBackup.isSafeImageName("a.png"))
        assertTrue(CardBackup.isSafeImageName("abc-123_DEF.jpg"))
    }

    @Test
    fun copyVerifiedImageRejectsNonJpegBytes() = withTempDir { dir ->
        val zfPath = File(dir, "nonjpg.zip")
        ZipOutputStream(zfPath.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("images/fake.jpg"))
            zos.write("NOT_A_JPEG".toByteArray())
            zos.closeEntry()
        }
        ZipFile(zfPath).use { zf ->
            val target = File(dir, "out.jpg")
            assertNull(CardBackup.copyVerifiedImage(zf, "fake.jpg", target, 0L))
            assertFalse(target.exists())
        }
    }

    @Test
    fun mergeRestoreSkipsExactDuplicatesButKeepsColleaguesAndHandlesOwnCard() {
        val existingKim = Entry(
            id = 1L,
            created = 100L,
            fields = CardFields(name = "김민수", company = "한빛", phone1 = "010-1234-5678", phone2 = "02-555-1234 ext. 101"),
            tags = "전시회",
        )
        val samePersonInBackup = Entry(
            created = 200L,
            fields = CardFields(name = "김민수", phone1 = "+82 10 1234 5678"),
            contact = ContactRef(7L, 1L, SaveTarget.Phone),
        )
        val colleagueInBackup = Entry(
            created = 201L,
            fields = CardFields(name = "박서연", company = "한빛", phone1 = "02-555-1234 ext. 202"),
        )
        val dupInsideBackup = Entry(
            created = 202L,
            fields = CardFields(name = "박서연", company = "한빛", phone1 = "02-555-1234 ext. 202"),
        )
        val payload = BackupPayload(
            exportedAt = 300L,
            appVersion = "1.1.0",
            cards = listOf(samePersonInBackup, colleagueInBackup, dupInsideBackup),
            ownCard = Entry(mine = true, fields = CardFields(name = "내 명함")),
            prefs = BackupPrefs(),
        )
        val plan = CardBackup.planMergeRestore(
            payload = payload,
            existingCards = listOf(existingKim),
            includeOwnCard = false,
            restorePrefs = true,
        )
        assertEquals(2, plan.skippedDuplicates)
        assertEquals(1, plan.toImport.size)
        assertEquals("박서연", plan.toImport.single().fields.name)
        assertNull(plan.toImport.single().contact)
        assertFalse("Unchecked own-card opt-out must be respected even when no local own card exists", plan.importOwnCard)
        assertTrue(plan.applyPrefs)

        val overwritePlan = CardBackup.planMergeRestore(
            payload = payload,
            existingCards = emptyList(),
            includeOwnCard = true,
            restorePrefs = false,
        )
        assertTrue(overwritePlan.importOwnCard)
        assertEquals(2, overwritePlan.toImport.size)
        assertEquals(1, overwritePlan.skippedDuplicates)
    }

    @Test
    fun mergeRestoreKeepsDistinctPeopleSharingCompanyEmailAndHandlesMultiChunkRoundTrip() = withTempDir { dir ->
        // Blank-name card with shared email + distinct mobile must NOT swallow a named colleague!
        val namelessMailbox = Entry(created = 9L, fields = CardFields(company = "한빛", email = "sales@hanbit.example", phone1 = "010-1111-1111"))
        val colA = Entry(created = 10L, fields = CardFields(name = "김철수", company = "한빛", email = "sales@hanbit.example", phone1 = "010-2222-2222"))
        val colB = Entry(created = 11L, fields = CardFields(name = "박영희", company = "한빛", email = "sales@hanbit.example", phone1 = "010-3333-3333"))
        val payload = BackupPayload(
            exportedAt = 123L,
            appVersion = "1.1.0",
            cards = listOf(namelessMailbox, colA, colB),
            ownCard = Entry(mine = true, fields = CardFields(name = "내 명함")),
            prefs = BackupPrefs(),
        )
        val plan = CardBackup.planMergeRestore(payload, existingCards = emptyList(), includeOwnCard = false, restorePrefs = false)
        assertEquals("Distinct people sharing email (incl. blank-name card) must all import", 3, plan.toImport.size)
        assertEquals(0, plan.skippedDuplicates)
        assertFalse("includeOwnCard=false must opt out even on empty DB", plan.importOwnCard)

        // Two nameless colleagues with same company switchboard, no mobiles, and distinct personal emails must both import!
        val switchA = Entry(created = 20L, fields = CardFields(company = "한빛", phone1 = "02-555-1234", email = "a@hanbit.example"))
        val switchB = Entry(created = 21L, fields = CardFields(company = "한빛", phone1 = "02-555-1234", email = "b@hanbit.example"))
        val switchPlan = CardBackup.planMergeRestore(
            payload.copy(cards = listOf(switchA, switchB)),
            existingCards = emptyList(),
            includeOwnCard = false,
            restorePrefs = false,
        )
        assertEquals("Nameless colleagues with distinct emails on same switchboard must both import", 2, switchPlan.toImport.size)
        assertEquals(0, switchPlan.skippedDuplicates)

        // Bounded UTF-8 manifest serializer rejects exceeding maxBytes immediately during write.
        try {
            CardBackup.encodeManifestBounded(payload, maxBytes = 64)
            fail("Expected TOO_LARGE from bounded UTF-8 serializer")
        } catch (e: BackupException) {
            assertEquals(BackupException.Kind.TOO_LARGE, e.kind)
        }

        // Exact UTF-8 supplementary Unicode round-trip: emoji, CJK Ext-B (U+20000), and lone surrogate escape.
        val cjkExtB = "\uD840\uDC00"
        val emoji = "\uD83D\uDE00"
        val unicodeCard = Entry(
            created = 55L,
            fields = CardFields(name = "김$cjkExtB", memo = "미팅 $emoji 완료"),
            ocr = "원문 $cjkExtB $emoji",
            tags = "전시회$emoji",
        )
        val unicodePayload = payload.copy(cards = listOf(unicodeCard))
        val encodedBytes = CardBackup.encodeManifestBounded(unicodePayload, CardBackup.MAX_MANIFEST_BYTES)
        val rawUtf8 = encodedBytes.toString(Charsets.UTF_8)
        assertTrue("Expected valid 4-byte UTF-8 emoji", rawUtf8.contains(emoji))
        assertTrue("Expected valid 4-byte UTF-8 CJK Ext-B", rawUtf8.contains(cjkExtB))
        val decodedUnicode = CardBackup.decodeManifest(rawUtf8).cards.single()
        assertEquals(unicodeCard.fields, decodedUnicode.fields)
        assertEquals(unicodeCard.ocr, decodedUnicode.ocr)
        assertEquals(unicodeCard.tags, decodedUnicode.tags)

        val lonePayload = payload.copy(cards = listOf(Entry(created = 56L, fields = CardFields(memo = "x\uD800y"))))
        val loneBytes = CardBackup.encodeManifestBounded(lonePayload, CardBackup.MAX_MANIFEST_BYTES)
        assertTrue("Lone surrogate must be JSON-escaped", loneBytes.toString(Charsets.UTF_8).contains("\\ud800"))
        assertEquals("x\uD800y", CardBackup.decodeManifest(loneBytes.toString(Charsets.UTF_8)).cards.single().fields.memo)

        // Multi-chunk streaming AEAD using incompressible random JPEG bytes so frameCount >= 3 is guaranteed!
        val randomBytes = ByteArray(4_096).also { java.util.Random(42L).nextBytes(it) }
        val bigJpeg = fakeJpeg + randomBytes
        val bigPayload = payload.copy(cards = listOf(colA.copy(image = "big.jpg")))
        val encOut = ByteArrayOutputStream()
        CardBackup.writeEncryptedBackup(
            payload = bigPayload,
            password = "ChunkPassword1".toCharArray(),
            tempZipFile = File(dir, "m.zip"),
            output = encOut,
            imageProvider = { if (it == "big.jpg") ByteArrayInputStream(bigJpeg) else null },
            iterations = 10_000,
            chunkSize = 1024,
        )
        val encBytes = encOut.toByteArray()
        // Explicitly walk chunk frame headers to prove > 1 authenticated chunk was emitted.
        var offset = CardBackup.HEADER_BYTES
        var frames = 0
        var lastFlag = -1
        while (offset < encBytes.size) {
            val flag = encBytes[offset].toInt() and 0xFF
            val plainLen = java.nio.ByteBuffer.wrap(encBytes, offset + 1, 4).int
            offset += CardBackup.CHUNK_FRAME_HEADER_BYTES + plainLen + CardBackup.GCM_TAG_BYTES
            frames++
            lastFlag = flag
            if (flag == 1) break
            assertEquals("Only final chunk may have flag=1", 0, flag)
        }
        assertTrue("Expected at least 3 encrypted chunks, got $frames", frames >= 3)
        assertEquals(1, lastFlag)
        assertEquals(encBytes.size, offset)

        val decZip = File(dir, "m-dec.zip")
        CardBackup.decryptToZipFile(ByteArrayInputStream(encBytes), "ChunkPassword1".toCharArray(), decZip)
        val restored = CardBackup.readPayload(decZip)
        assertEquals("김철수", restored.cards.single().fields.name)
        ZipFile(decZip).use { zf ->
            val copied = File(dir, "big-out.jpg")
            CardBackup.copyVerifiedImage(zf, "big.jpg", copied, 0L)
            assertTrue(copied.readBytes().contentEquals(bigJpeg))
        }

        // Appending 1 trailing byte after isFinal=1 chunk must fail closed and delete tempZip.
        val trailingFile = File(dir, "trailing.zip")
        try {
            CardBackup.decryptToZipFile(ByteArrayInputStream(encBytes + byteArrayOf(0)), "ChunkPassword1".toCharArray(), trailingFile)
            fail("Expected BAD_PASSWORD_OR_CORRUPTED for trailing byte")
        } catch (e: BackupException) {
            assertEquals(BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED, e.kind)
            assertFalse(trailingFile.exists())
        }
        // Truncating final chunk must fail closed and delete tempZip.
        val truncatedFile = File(dir, "trunc.zip")
        try {
            CardBackup.decryptToZipFile(ByteArrayInputStream(encBytes.copyOf(encBytes.size - 20)), "ChunkPassword1".toCharArray(), truncatedFile)
            fail("Expected failure for truncated backup")
        } catch (_: BackupException) {
            assertFalse(truncatedFile.exists())
        }
    }

    @Test
    fun manifestRejectsDuplicateKeysFloatSchemaAndOversizedFields() {
        val dupKey = """{"schemaVersion":1,"schemaVersion":1,"cards":[]}"""
        val floatSchema = """{"schemaVersion":1.5,"cards":[]}"""
        val hugeName = """{"schemaVersion":1,"cards":[{"fields":{"name":"${"a".repeat(CardBackup.MAX_SHORT_FIELD_CHARS + 1)}"}}]}"""
        val hugeArray = """{"schemaVersion":1,"cards":[${"0,".repeat(25_001)}0]}"""
        for (bad in listOf(dupKey, floatSchema, hugeName, hugeArray)) {
            try {
                CardBackup.decodeManifest(bad)
                fail("Expected INVALID_CONTENT for: ${bad.take(60)}")
            } catch (e: BackupException) {
                assertEquals(BackupException.Kind.INVALID_CONTENT, e.kind)
            }
        }
        // Export must reject oversized fields instead of silently truncating them.
        val oversizedPayload = BackupPayload(
            exportedAt = 1L,
            appVersion = "1.1.0",
            cards = listOf(Entry(fields = CardFields(memo = "x".repeat(CardBackup.MAX_MEMO_CHARS + 1)))),
            ownCard = null,
            prefs = BackupPrefs(),
        )
        try {
            CardBackup.encodeManifest(oversizedPayload)
            fail("Expected TOO_LARGE instead of silent truncation on export")
        } catch (e: BackupException) {
            assertEquals(BackupException.Kind.TOO_LARGE, e.kind)
        }
    }

    @Test
    fun copyVerifiedImagePropagatesDestinationWriteFailure() = withTempDir { dir ->
        val zfPath = File(dir, "ok.zip")
        ZipOutputStream(zfPath.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("images/real.jpg"))
            zos.write(fakeJpeg)
            zos.closeEntry()
        }
        val dirAsFile = File(dir, "occupied-dir").apply { mkdirs() }
        ZipFile(zfPath).use { zf ->
            try {
                CardBackup.copyVerifiedImage(zf, "real.jpg", dirAsFile, 0L)
                fail("Expected IOException when destination is a directory")
            } catch (_: java.io.IOException) {
                // Expected: destination write failures must propagate so DB transactions roll back.
            }
        }
    }

    @Test
    fun contextTagsNormalizeCapSearchWithChoseongAndExcludeFromVCard() {
        assertEquals(listOf("전시회", "코엑스 2026"), ContextTags.parse(" #전시회, 전시회 ; 코엑스   2026\n"))
        var raw = ""
        for (tag in listOf("전시회", "미팅", "소개", "거래처", "협력사", "컨퍼런스", "지인", "VIP", "부산", "바이어")) {
            raw = requireNotNull(ContextTags.add(raw, tag))
        }
        assertEquals(ContextTags.MAX_TAGS, ContextTags.parse(raw).size)
        assertNull("Adding an 11th tag must return null", ContextTags.add(raw, "추가태그"))
        assertNull("Toggling a new 11th tag must return null", ContextTags.toggle(raw, "추가태그"))
        val removed = requireNotNull(ContextTags.toggle(raw, "미팅"))
        assertFalse(ContextTags.has(removed, "미팅"))
        assertEquals(ContextTags.MAX_TAGS - 1, ContextTags.parse(removed).size)

        val e1 = Entry(id = 1L, fields = CardFields(name = "이영희", company = "가나"), tags = "전시회, 코엑스 2026")
        val e2 = Entry(id = 2L, fields = CardFields(name = "최민재", company = "다라"), tags = "코엑스 2026, 소개")
        assertEquals(listOf("코엑스 2026"), ContextTags.recentCustom(listOf(e1, e2)))
        assertEquals("코엑스 2026" to 2, ContextTags.usedByFrequency(listOf(e1, e2)).first())

        val hit = e1.searchMatch("ㅈㅅㅎ")
        assertTrue(hit.matched)
        assertEquals(MatchSource.TAG, hit.source)
        assertEquals("전시회", hit.matchedLine)

        val mixedHit = e1.searchMatch("코엑ㅅ")
        assertTrue(mixedHit.matched)
        assertEquals(MatchSource.TAG, mixedHit.source)

        // Privacy guarantee: tags live on Entry only, never inside VCard output.
        val vcard = VCard.encode(e1.fields)
        assertFalse(vcard.contains("전시회"))
        assertFalse(vcard.contains("코엑스"))
    }
}
