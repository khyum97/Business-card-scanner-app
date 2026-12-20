package kr.co.cardfolio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class HistoryColorTagsTest {

    @Test
    fun careerDiffDefaultsExcludeBlankWipesAndMergesMemosAndSelectedFields() {
        val old = CardFields(
            name = "김민수",
            company = "에이정공",
            department = "설계팀",
            title = "대리",
            phone1 = "010-1234-5678",
            phone2 = "02-555-1234",
            email = "minsu@a.example",
            address = "서울 강남구",
            memo = "2025 킨텍스 상담",
        )
        val incoming = CardFields(
            name = "김민수",
            company = "비테크",
            department = "개발본부",
            title = "과장",
            phone1 = "010-1234-5678",
            phone2 = "", // OCR missed landline -> must defaultApply=false
            email = "minsu@b.example",
            address = "",
            memo = "이직 인사",
        )
        val diffs = CardHistory.computeDiffs(old, incoming)
        val byKey = diffs.associateBy { it.key }
        assertTrue(byKey.getValue("company").defaultApply)
        assertTrue(byKey.getValue("title").defaultApply)
        assertFalse("Blank incoming field must not default-overwrite", byKey.getValue("phone2").defaultApply)
        assertFalse("Blank incoming address must not default-overwrite", byKey.getValue("address").defaultApply)

        val chosen = diffs.filter { it.defaultApply }.map { it.key }.toSet()
        assertTrue("Memo carry-forward must be surfaced explicitly in diffs", "memo" in chosen)
        val merged = CardHistory.applySelected(old, incoming, chosen)
        assertEquals("비테크", merged.company)
        assertEquals("과장", merged.title)
        assertEquals("02-555-1234", merged.phone2)
        assertEquals("서울 강남구", merged.address)
        assertTrue(merged.memo.contains("2025 킨텍스 상담"))
        assertTrue(merged.memo.contains("이직 인사"))

        // Opting out of "memo" must NOT leak old memo into the updated card or Contacts export.
        val withoutMemo = CardHistory.applySelected(old, incoming, chosen - "memo")
        assertEquals("이직 인사", withoutMemo.memo)

        // Two max-size 3,000-char memos merged must fit cleanly inside CardBackup.MAX_MEMO_CHARS.
        val bigOld = old.copy(memo = "가".repeat(3_000))
        val bigIn = incoming.copy(memo = "나".repeat(3_000))
        val bigMerged = CardHistory.applySelected(bigOld, bigIn, setOf("memo"))
        assertTrue(bigMerged.memo.length <= CardBackup.MAX_MEMO_CHARS)
        val bigPayload = BackupPayload(
            exportedAt = 1L,
            appVersion = "1.2.0",
            cards = listOf(Entry(created = 1L, fields = bigMerged)),
            ownCard = null,
            prefs = BackupPrefs(),
        )
        val encoded = CardBackup.encodeManifestBounded(bigPayload, CardBackup.MAX_MANIFEST_BYTES)
        assertEquals(bigMerged.memo, CardBackup.decodeManifest(encoded.toString(Charsets.UTF_8)).cards.single().fields.memo)

        val summary = CardHistory.summaryLine(old, merged)
        assertTrue(summary.contains("에이정공 → 비테크"))
        assertTrue(summary.contains("대리 → 과장"))
    }

    @Test
    fun historyChainWalksSafelyWithoutCycles() {
        val c1 = Entry(id = 1L, created = 100L, fields = CardFields(name = "이영희", company = "A", title = "사원"), archivedAt = 200L)
        val c2 = Entry(id = 2L, created = 200L, fields = CardFields(name = "이영희", company = "A", title = "대리"), prevCardId = 1L, archivedAt = 300L)
        val c3 = Entry(id = 3L, created = 300L, fields = CardFields(name = "이영희", company = "B", title = "과장"), prevCardId = 2L)
        val chain = CardHistory.predecessorsOf(c3, listOf(c1, c2, c3))
        assertEquals(listOf(2L, 1L), chain.map { it.id })
        assertEquals(3L, CardHistory.successorOf(c2, listOf(c1, c2, c3))?.id)

        // Synthetic cycle must terminate cleanly.
        val cycA = Entry(id = 10L, prevCardId = 11L)
        val cycB = Entry(id = 11L, prevCardId = 10L)
        assertEquals(listOf(11L), CardHistory.predecessorsOf(cycA, listOf(cycA, cycB)).map { it.id })
    }

    @Test
    fun cardAccentExtractsColorAndPositionAndIgnoresPlainWhiteCard() {
        val w = 60
        val h = 36
        // White card with navy top band -> NAVY + TOP
        val navyBand = IntArray(w * h) { idx ->
            val y = idx / w
            if (y < 9) 0xFF1E3A8A.toInt() else 0xFFFFFFFF.toInt()
        }
        val navyRes = CardAccent.extractFromPixels(navyBand, w, h)
        assertNotNull(navyRes)
        assertEquals(AccentColor.NAVY, navyRes!!.bucket)
        assertEquals(AccentZone.TOP, navyRes.zone)

        // White card with red left stripe -> RED + LEFT
        val redLeft = IntArray(w * h) { idx ->
            val x = idx % w
            if (x < 10) 0xFFDC2626.toInt() else 0xFFFFFFFF.toInt()
        }
        val redRes = CardAccent.extractFromPixels(redLeft, w, h)
        assertNotNull(redRes)
        assertEquals(AccentColor.RED, redRes!!.bucket)
        assertEquals(AccentZone.LEFT, redRes.zone)

        // Plain white card with sparse gray pixels -> null
        val plain = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        assertNull(CardAccent.extractFromPixels(plain, w, h))
    }

    @Test
    fun customTagPresetsAddMultiRemoveAndCapCorrectly() {
        val added = requireNotNull(ContextTags.addPreset(emptyList(), "코엑스 2026, 전시회, #VIP 바이어, vip 바이어"))
        // Built-in "전시회" excluded from custom presets; duplicates collapsed case-insensitively.
        assertEquals(listOf("코엑스 2026", "VIP 바이어"), added)
        val removed = ContextTags.removePreset(added, "코엑스 2026")
        assertEquals(listOf("VIP 바이어"), removed)

        val multiCard = requireNotNull(ContextTags.add("전시회", "부산, #신규 바이어"))
        assertEquals("전시회, 부산, 신규 바이어", multiCard)

        var full = emptyList<String>()
        for (i in 1..ContextTags.MAX_PRESETS) {
            full = requireNotNull(ContextTags.addPreset(full, "태그$i"))
        }
        assertEquals(ContextTags.MAX_PRESETS, full.size)
        assertNull(ContextTags.addPreset(full, "초과태그"))
        assertNull(
            "Adding 11 distinct tags in one shot must return null instead of silently dropping",
            ContextTags.add("", (1..11).joinToString(",") { "t$it" }),
        )
    }

    @Test
    fun backupRoundTripsCareerHistoryLinksColorsAndCustomTagPresets() {
        val dir = Files.createTempDirectory("cardfolio-v120-test").toFile()
        try {
            val oldCard = Entry(
                id = 10L,
                created = 100L,
                archivedAt = 200L,
                fields = CardFields(name = "홍길동", company = "구회사", title = "대리", phone1 = "010-1234-5678"),
                accentRgb = 0x1E3A8A,
                accentBucket = AccentColor.NAVY.id,
                accentZone = AccentZone.TOP.id,
                tags = "전시회",
            )
            // Created DESC ordering (newer card at index 0, older archived card at index 1)
            val newCard = Entry(
                id = 20L,
                created = 200L,
                prevCardId = 10L,
                fields = CardFields(name = "홍길동", company = "신회사", title = "과장", phone1 = "010-1234-5678"),
                accentRgb = 0xDC2626,
                accentBucket = AccentColor.RED.id,
                accentZone = AccentZone.LEFT.id,
                tags = "코엑스 2026",
            )
            val cards = listOf(newCard, oldCard)
            val prevLinks = CardBackup.buildPrevLinks(cards)
            assertEquals(mapOf(0 to 1), prevLinks)

            val payload = BackupPayload(
                exportedAt = 500L,
                appVersion = "1.2.0",
                cards = cards,
                ownCard = null,
                prefs = BackupPrefs(customTagPresets = listOf("코엑스 2026", "VIP")),
                prevLinks = prevLinks,
            )
            val enc = ByteArrayOutputStream()
            CardBackup.writeEncryptedBackup(
                payload = payload,
                password = "Password1234".toCharArray(),
                tempZipFile = File(dir, "e.zip"),
                output = enc,
                imageProvider = { null },
                iterations = 10_000,
            )
            val decZip = File(dir, "d.zip")
            CardBackup.decryptToZipFile(ByteArrayInputStream(enc.toByteArray()), "Password1234".toCharArray(), decZip)
            val restored = CardBackup.readPayload(decZip)
            assertEquals(listOf("코엑스 2026", "VIP"), restored.prefs.customTagPresets)
            assertEquals(mapOf(0 to 1), restored.prevLinks)
            assertEquals(AccentColor.RED.id, restored.cards[0].accentBucket)
            assertEquals(AccentZone.LEFT.id, restored.cards[0].accentZone)
            assertEquals(200L, restored.cards[1].archivedAt)

            // Archived oldCard must NOT block importing newer active newCard!
            val plan = CardBackup.planMergeRestore(restored, existingCards = emptyList(), includeOwnCard = false, restorePrefs = true)
            assertEquals(2, plan.toImport.size)
            assertEquals(0, plan.skippedDuplicates)
            assertEquals(mapOf(0 to 1), plan.importPrevIndices)

            // Re-restoring when oldCard already exists in DB (id=99) — even if UNARCHIVED — still imports newer successor!
            val existingOld = oldCard.copy(id = 99L, archivedAt = 0L)
            val plan2 = CardBackup.planMergeRestore(restored, existingCards = listOf(existingOld), includeOwnCard = false, restorePrefs = false)
            assertEquals(1, plan2.toImport.size)
            assertEquals("신회사", plan2.toImport.single().fields.company)
            assertEquals(1, plan2.skippedDuplicates)
            assertEquals(mapOf(0 to 99L), plan2.importPrevExistingIds)

            // Restoring DESC [active successor, active root] into an empty DB must import BOTH and preserve link 0 -> 1.
            val activeRoot = oldCard.copy(archivedAt = 0L)
            val bothActivePayload = restored.copy(cards = listOf(newCard, activeRoot), prevLinks = mapOf(0 to 1))
            val bothActivePlan = CardBackup.planMergeRestore(bothActivePayload, existingCards = emptyList(), includeOwnCard = false, restorePrefs = false)
            assertEquals("Both active successor and active root must import", 2, bothActivePlan.toImport.size)
            assertEquals(0, bothActivePlan.skippedDuplicates)
            assertEquals(mapOf(0 to 1), bothActivePlan.importPrevIndices)

            // Reject multi-node history cycles in decodeManifest (0 -> 1 -> 0).
            val cyclicJson = """{"schemaVersion":1,"cards":[{"prevCardIndex":1,"fields":{"name":"A"}},{"prevCardIndex":0,"fields":{"name":"B"}}]}"""
            try {
                CardBackup.decodeManifest(cyclicJson)
                org.junit.Assert.fail("Expected INVALID_CONTENT for multi-node history cycle")
            } catch (e: BackupException) {
                assertEquals(BackupException.Kind.INVALID_CONTENT, e.kind)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
