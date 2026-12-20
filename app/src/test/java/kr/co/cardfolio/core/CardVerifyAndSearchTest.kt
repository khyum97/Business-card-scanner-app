package kr.co.cardfolio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardVerifyAndSearchTest {

    @Test
    fun verifySuppressesLookalikeAndHighlightsRealDigitDisagreement() {
        // 0 vs O lookalike is normalized for phone numbers -> NO noisy warning! (Including "Tel" vs "TEL")
        val lookalike = ScanProof(
            boxes = listOf(OcrBox(100, 300, 620, 355, "Tel: 010-2222-3333", confidence = 0.90f)),
            passTexts = listOf("Tel: 010-2222-3333", "TEL: O10-2222-3333"),
            width = 1200,
            height = 700,
            isBack = false,
        )
        val lookalikeSnip = CardVerify.findSnippet("전화번호 1", "010-2222-3333", lookalike, null, isPhone = true)
        assertNotNull(lookalikeSnip)
        assertFalse("0 vs O and Tel vs TEL must not raise phone warning", lookalikeSnip!!.hasDisagreement)

        // Real digit mismatch (3 vs 8) -> MUST warn and highlight only the differing digit!
        val realDiff = ScanProof(
            boxes = listOf(
                OcrBox(100, 300, 620, 355, "M: 010-2222-3333", confidence = 0.90f),
                OcrBox(100, 380, 640, 430, "jm@example.co.kr", confidence = 0.92f),
            ),
            passTexts = listOf(
                "M: 010-2222-3333\njm@example.co.kr",
                "M: 010-2222-3338\njm@example.co. kr",
            ),
            width = 1200,
            height = 700,
            isBack = false,
        )
        val phoneSnip = CardVerify.findSnippet("전화번호 1", "010-2222-3333", realDiff, null, isPhone = true)
        assertNotNull(phoneSnip)
        assertTrue(phoneSnip!!.hasDisagreement)
        assertEquals("M: 010-2222-3338", phoneSnip.altLine)
        assertEquals(setOf(15), phoneSnip.diffIndices) // only '3' vs '8'
        assertEquals(setOf(15), phoneSnip.altDiffIndices)
        assertTrue(phoneSnip.cropBox.left in 0 until 100)
        assertTrue(phoneSnip.cropBox.right in 621..1200)

        val emailSnip = CardVerify.findSnippet("이메일", "jm@example.co.kr", realDiff, null, isPhone = false)
        assertNotNull(emailSnip)
        assertEquals("jm@example.co.kr", emailSnip!!.primaryLine)
        assertNull(emailSnip.altLine)
    }

    @Test
    fun verifyPrefersBackProofWhenNumberOnlyExistsOnBackSide() {
        val front = ScanProof(
            boxes = listOf(OcrBox(50, 50, 400, 100, "T: 02-111-2222")),
            passTexts = listOf("T: 02-111-2222"),
            width = 1000,
            height = 600,
            isBack = false,
        )
        val back = ScanProof(
            boxes = listOf(OcrBox(80, 200, 520, 250, "FAX: 052-00 00- 99 0")),
            passTexts = listOf("FAX: 052-00 00- 99 0"),
            width = 1000,
            height = 600,
            isBack = true,
        )
        val snip = CardVerify.findSnippet("팩스", "052-0000-990", front, back, isPhone = true)
        assertNotNull(snip)
        assertTrue(snip!!.isBack)
        assertEquals("FAX: 052-00 00- 99 0", snip.primaryLine)
    }

    @Test
    fun choseongAndBackOcrMultiTokenSearchWorkTogether() {
        val entry = Entry(
            id = 1L,
            fields = CardFields(
                name = "김민수",
                company = "(주)한빛정공",
                phone1 = "010-1234-5678",
                memo = "킨텍스 부스 상담",
            ),
            ocr = "김민수\n(주)한빛정공\nM 010-1234-5678\n\n[뒷면]\n정밀 판금 · 레이저 절단 전문\n특수 볼트 가공",
        )
        // Name choseong + back product keyword
        val m1 = entry.searchMatch("ㄱㅁㅅ 판금")
        assertTrue(m1.matched)
        assertEquals(MatchSource.BACK_OCR, m1.source)
        assertEquals("정밀 판금 · 레이저 절단 전문", m1.matchedLine)

        // Company choseong + phone tail digits
        val m2 = entry.searchMatch("ㅎㅂㅈㄱ 5678")
        assertTrue(m2.matched)
        assertEquals(MatchSource.FIELD, m2.source)
        assertNull(m2.matchedLine)

        // Memo search surfaces memo line
        val m3 = entry.searchMatch("킨텍스")
        assertTrue(m3.matched)
        assertEquals(MatchSource.MEMO, m3.source)
        assertEquals("킨텍스 부스 상담", m3.matchedLine)

        // Non-matching AND token rejects entry
        assertFalse(entry.searchMatch("ㄱㅁㅅ 바이오").matched)

        // Empty query always matches with no snippet
        val empty = entry.searchMatch("   ")
        assertTrue(empty.matched)
        assertNull(empty.matchedLine)

        // Mixed choseong + syllable query ("김ㅁㅅ")
        assertTrue(entry.searchMatch("김ㅁㅅ").matched)
        assertFalse(entry.searchMatch("박ㅁㅅ").matched)

        // +82 / domestic 0 cross-search equivalence
        assertTrue(entry.searchMatch("+821012345678").matched)
        assertTrue(entry.searchMatch("+82 10 1234 5678").matched)
    }

    @Test
    fun verifyPrefersExactBackMatchOverFuzzyFrontMatch() {
        val front = ScanProof(
            boxes = listOf(OcrBox(80, 100, 500, 145, "T: 052-000-2222")),
            passTexts = listOf("T: 052-000-2222"),
            width = 1000,
            height = 600,
            isBack = false,
        )
        val back = ScanProof(
            boxes = listOf(OcrBox(80, 150, 500, 195, "F: 052-000-2223")),
            passTexts = listOf("F: 052-000-2223"),
            width = 1000,
            height = 600,
            isBack = true,
        )
        val snip = CardVerify.findSnippet("팩스", "052-000-2223", front, back, isPhone = true)
        assertNotNull(snip)
        assertTrue("Exact back match must beat fuzzy front match", snip!!.isBack)
        assertEquals("F: 052-000-2223", snip.primaryLine)

        // Substring phone on front must NOT hide exact token match on back
        val frontLong = ScanProof(
            boxes = listOf(OcrBox(80, 100, 500, 145, "T: 02-1234-56789")),
            passTexts = listOf("T: 02-1234-56789"),
            width = 1000,
            height = 600,
            isBack = false,
        )
        val backShort = ScanProof(
            boxes = listOf(OcrBox(80, 150, 500, 195, "T: 02-1234-5678")),
            passTexts = listOf("T: 02-1234-5678"),
            width = 1000,
            height = 600,
            isBack = true,
        )
        val pSnip = CardVerify.findSnippet("전화번호 1", "02-1234-5678", frontLong, backShort, isPhone = true)
        assertNotNull(pSnip)
        assertTrue("Exact phone token on back must beat substring on front", pSnip!!.isBack)
        assertEquals("T: 02-1234-5678", pSnip.primaryLine)

        // Substring email ("ann@example.com" inside "joann@example.com") must NOT hide exact token on back
        val frontEmail = ScanProof(
            boxes = listOf(OcrBox(80, 200, 500, 245, "joann@example.com")),
            passTexts = listOf("joann@example.com"),
            width = 1000,
            height = 600,
            isBack = false,
        )
        val backEmail = ScanProof(
            boxes = listOf(OcrBox(80, 200, 500, 245, "ann@example.com")),
            passTexts = listOf("ann@example.com"),
            width = 1000,
            height = 600,
            isBack = true,
        )
        val eSnip = CardVerify.findSnippet("이메일", "ann@example.com", frontEmail, backEmail, isPhone = false)
        assertNotNull(eSnip)
        assertTrue("Exact email token on back must beat substring on front", eSnip!!.isBack)
        assertEquals("ann@example.com", eSnip.primaryLine)
    }

    @Test
    fun verifyDoesNotMistakeFaxLineForPhoneAltWhenPerPassBoxesMatch() {
        val p1 = listOf(
            OcrBox(80, 100, 500, 145, "T: 052-000-2222"),
            OcrBox(80, 180, 500, 225, "F: 052-000-2223"),
        )
        val p2 = listOf(
            OcrBox(80, 100, 500, 145, "T: 052-000-2222"),
            OcrBox(80, 180, 500, 225, "F: 052-000-2223"),
        )
        val proof = ScanProof(
            boxes = p1,
            passTexts = listOf("T: 052-000-2222\nF: 052-000-2223", "T: 052-000-2222\nF: 052-000-2223"),
            width = 1000,
            height = 600,
            isBack = false,
            passBoxes = listOf(p1, p2),
        )
        val snip = CardVerify.findSnippet("전화번호 1", "052-000-2222", proof, null, isPhone = true)
        assertNotNull(snip)
        assertFalse("Identical tel/fax across passes must not warn", snip!!.hasDisagreement)
        assertNull(snip.altLine)
    }

    @Test
    fun verifyWarnsOnMissingTrailingDigitAndAlignsSingleInsertion() {
        // Missing trailing digit: primary shorter than alt
        val pShort = listOf(OcrBox(80, 100, 500, 145, "010-1234-567"))
        val pFull = listOf(OcrBox(80, 100, 500, 145, "010-1234-5678"))
        val proof = ScanProof(
            boxes = pShort,
            passTexts = listOf("010-1234-567", "010-1234-5678"),
            width = 1000,
            height = 600,
            passBoxes = listOf(pShort, pFull),
        )
        val snip = CardVerify.findSnippet("전화번호 1", "010-1234-567", proof, null, isPhone = true)
        assertNotNull(snip)
        assertTrue("Missing trailing digit MUST warn", snip!!.hasDisagreement)
        assertEquals(setOf(12), snip.altDiffIndices) // only '8' highlighted

        // Middle single-digit insertion highlights ONLY '4', not tail '5678'
        val (d1, d2) = CardVerify.alignedDiffIndices("010-123-5678", "010-1234-5678", isPhone = true)
        assertTrue(d1.isEmpty())
        assertEquals(setOf(7), d2) // index 7 is '4'
    }

    @Test
    fun duplicateClassificationDistinguishesColleaguesByExtensionOrName() {
        val kim = CardFields(name = "김철수", company = "(주)한빛정공", phone1 = "052-111-2222 (내선 101)", email = "kim@example.com")
        val leeSameMainDiffExt = CardFields(name = "이영희", company = "주식회사 한빛정공", phone1 = "052-111-2222 (내선 102)", email = "lee@example.com")
        val leeSameMainNoExt = CardFields(name = "이영희", company = "한빛정공", phone1 = "052-111-2222", email = "lee2@example.com")
        val kimSameExt = CardFields(name = "김철수", company = "한빛정공", phone1 = "052-111-2222 (내선 101)")
        val kimMobileDup = CardFields(name = "박민지", phone1 = "010-9999-8888")
        val kimMobileDup2 = CardFields(name = "박민지", phone1 = "010-9999-8888")
        val diffCompanySameMain = CardFields(name = "최지훈", company = "다른회사", phone1 = "052-111-2222 (내선 109)")

        assertEquals(DuplicateKind.COLLEAGUE, kim.matchDuplicate(leeSameMainDiffExt))
        assertEquals(DuplicateKind.COLLEAGUE, kim.matchDuplicate(leeSameMainNoExt))
        assertEquals(DuplicateKind.EXACT_PERSON, kim.matchDuplicate(kimSameExt))
        assertEquals(DuplicateKind.EXACT_PERSON, kimMobileDup.matchDuplicate(kimMobileDup2))
        assertEquals(DuplicateKind.NONE, kim.matchDuplicate(diffCompanySameMain))

        // Blank names on different companies sharing a landline must NOT become EXACT_PERSON
        val blankA = CardFields(company = "에이사", phone1 = "052-111-2222")
        val blankB = CardFields(company = "비사", phone1 = "052-111-2222")
        assertEquals(DuplicateKind.NONE, blankA.matchDuplicate(blankB))

        // Same name + same company with different extensions -> COLLEAGUE (distinguished by ext)
        val kimExt103 = CardFields(name = "김철수", company = "한빛정공", phone1 = "052-111-2222 (내선 103)")
        assertEquals(DuplicateKind.COLLEAGUE, kim.matchDuplicate(kimExt103))
    }

    @Test
    fun shareScopeFiltersVCardFieldsAndReportsExcludedLabels() {
        val mine = CardFields(
            name = "홍길동",
            company = "예시회사",
            department = "영업팀",
            title = "팀장",
            phone1 = "010-1111-2222",
            phone2 = "02-333-4444",
            phone3 = "+44 7700 900123",
            fax = "010-9999-0000",
            email = "hong@example.co.kr",
            address = "서울특별시 강남구 테헤란로 1",
            website = "https://example.co.kr",
            memo = "개인 메모",
        )
        val work = mine.forShare(ShareScope.WORK)
        val workVcard = VCard.encode(work)
        assertFalse("WORK must exclude mobile", workVcard.contains("010-1111-2222"))
        assertFalse("WORK must exclude unknown foreign mobile", workVcard.contains("7700"))
        assertFalse("WORK must exclude fax/010-in-fax", workVcard.contains("010-9999-0000"))
        assertFalse("WORK must exclude address", workVcard.contains("테헤란로"))
        assertFalse("WORK must exclude website", workVcard.contains("https://example.co.kr"))
        assertFalse("WORK must exclude memo", workVcard.contains("개인 메모"))
        assertTrue(workVcard.contains("02-333-4444"))
        assertTrue(workVcard.contains("hong@example.co.kr"))
        assertTrue("휴대폰" in mine.excludedLabels(ShareScope.WORK))
        assertTrue("추가 번호" in mine.excludedLabels(ShareScope.WORK))
        assertTrue("팩스" in mine.excludedLabels(ShareScope.WORK))
        assertTrue("웹사이트" in mine.excludedLabels(ShareScope.WORK))
        assertTrue("주소" in mine.excludedLabels(ShareScope.WORK))

        val client = mine.forShare(ShareScope.CLIENT)
        val clientVcard = VCard.encode(client)
        assertTrue(clientVcard.contains("010-1111-2222"))
        assertFalse(clientVcard.contains("테헤란로"))

        val basic = mine.forShare(ShareScope.BASIC)
        val basicVcard = VCard.encode(basic)
        assertTrue(basicVcard.contains("010-1111-2222"))
        assertFalse(basicVcard.contains("02-333-4444"))
        assertFalse(basicVcard.contains("hong@example.co.kr"))
        assertFalse(basicVcard.contains("영업팀"))
        assertTrue("BASIC must report excluded mobile/non-mobile independently",
            "추가 번호" in mine.excludedLabels(ShareScope.BASIC))
        val basicNoMobile = mine.copy(phone1 = "02-333-4444", phone2 = "010-1111-2222", phone3 = "02-555-6666")
        val basicEx = basicNoMobile.excludedLabels(ShareScope.BASIC)
        assertTrue("휴대폰" in basicEx)
        assertTrue("추가 번호" in basicEx)
    }

    @Test
    fun shareScopeTrackerNeverWidensOnConsecutiveFailedWrites() {
        val tracker = ShareScopeTracker(ShareScope.WORK)
        val t1 = tracker.select(ShareScope.ALL)
        val t2 = tracker.select(ShareScope.WORK)
        assertFalse(tracker.onWriteResult(t1, ShareScope.ALL, saved = false))
        assertTrue(tracker.onWriteResult(t2, ShareScope.WORK, saved = false))
        assertEquals(ShareScope.WORK, tracker.persisted)
        assertEquals(ShareScope.WORK, tracker.current)

        // First succeeds, second fails -> reverts to persisted CLIENT, not older WORK
        val t3 = tracker.select(ShareScope.CLIENT)
        val t4 = tracker.select(ShareScope.BASIC)
        assertFalse(tracker.onWriteResult(t3, ShareScope.CLIENT, saved = true))
        assertTrue(tracker.onWriteResult(t4, ShareScope.BASIC, saved = false))
        assertEquals(ShareScope.CLIENT, tracker.persisted)
        assertEquals(ShareScope.CLIENT, tracker.current)
    }
}
