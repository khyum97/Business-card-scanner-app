package kr.co.cardfolio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrLayoutTest {

    @Test
    fun separatesTwoColumnCardSoLeftAndRightNeverMix() {
        val boxes = listOf(
            // Left column: company + product + ISO cert
            OcrBox(40, 100, 420, 150, "(주)예시기업", confidence = 0.96f),
            OcrBox(40, 210, 480, 255, "Special Bolt, Nut & Fittings", confidence = 0.94f),
            OcrBox(40, 300, 410, 340, "ISO 9001 & 14001", confidence = 0.95f),
            // Right column: name, dept/title, tel, fax, email, 2-line address
            OcrBox(680, 90, 900, 165, "이상우", confidence = 0.98f),
            OcrBox(680, 195, 960, 240, "생산부 / 부장", confidence = 0.96f),
            OcrBox(680, 290, 725, 330, "T", confidence = 0.91f),
            OcrBox(745, 290, 1080, 330, "052-000-2222", confidence = 0.97f),
            OcrBox(680, 355, 725, 395, "F", confidence = 0.90f),
            OcrBox(745, 355, 1080, 395, "052-000-2223", confidence = 0.97f),
            OcrBox(680, 420, 1180, 460, "E-mail : sw@example.co.kr", confidence = 0.95f),
            OcrBox(680, 495, 1220, 535, "울산광역시 울주군 예시로 25", confidence = 0.96f),
            OcrBox(680, 550, 1020, 590, "예시빌딩 2동 3층", confidence = 0.94f),
        )
        val result = OcrLayout.analyze(boxes, pageWidth = 1400, pageHeight = 780)
        val lines = result.text.lines()
        assertEquals(2, result.columnCount)
        assertEquals("(주)예시기업", lines[0])
        assertEquals("Special Bolt, Nut & Fittings", lines[1])
        assertEquals("ISO 9001 & 14001", lines[2])
        assertEquals("이상우", lines[3])
        assertEquals("생산부 / 부장", lines[4])
        assertEquals("T 052-000-2222", lines[5])
        assertEquals("F 052-000-2223", lines[6])
        assertEquals("E-mail : sw@example.co.kr", lines[7])
        assertEquals("울산광역시 울주군 예시로 25", lines[8])
        assertEquals("예시빌딩 2동 3층", lines[9])

        val parsed = CardParser.parse(result.text)
        assertEquals("(주)예시기업", parsed.company)
        assertEquals("이상우", parsed.name)
        assertEquals("생산부", parsed.department)
        assertEquals("부장", parsed.title)
        assertEquals("052-000-2222", parsed.phone1)
        assertEquals("052-000-2223", parsed.fax)
        assertEquals("sw@example.co.kr", parsed.email)
        assertTrue("Address continuation must remain intact: ${parsed.address}",
            parsed.address.contains("울산광역시 울주군 예시로 25") && parsed.address.contains("예시빌딩"))
    }

    @Test
    fun keepsTopBannerAboveTwoBottomColumns() {
        val boxes = listOf(
            // Full-width top header
            OcrBox(80, 40, 1180, 110, "주식회사 미래테크", confidence = 0.97f),
            // Bottom left column
            OcrBox(80, 260, 320, 325, "김민수", confidence = 0.98f),
            OcrBox(80, 355, 420, 395, "개발본부장", confidence = 0.95f),
            // Bottom right column
            OcrBox(720, 265, 1180, 305, "M 010-1234-5678", confidence = 0.97f),
            OcrBox(720, 330, 1180, 370, "T 02-555-1234", confidence = 0.96f),
            OcrBox(720, 395, 1210, 435, "hello@example.co.kr", confidence = 0.96f),
        )
        val result = OcrLayout.analyze(boxes, pageWidth = 1400, pageHeight = 780)
        assertEquals(
            listOf(
                "주식회사 미래테크",
                "김민수",
                "개발본부장",
                "M 010-1234-5678",
                "T 02-555-1234",
                "hello@example.co.kr",
            ),
            result.text.lines(),
        )
    }

    @Test
    fun bindsStandaloneLabelAcrossWideColumnGap() {
        val boxes = listOf(
            OcrBox(100, 100, 180, 140, "FAX", confidence = 0.92f),
            OcrBox(340, 100, 680, 140, "052-000-2223", confidence = 0.97f),
            OcrBox(100, 180, 185, 220, "C.P", confidence = 0.93f),
            OcrBox(340, 180, 680, 220, "010-0000-3918", confidence = 0.98f),
        )
        val result = OcrLayout.analyze(boxes, pageWidth = 1000, pageHeight = 400)
        assertEquals(listOf("FAX 052-000-2223", "C.P 010-0000-3918"), result.text.lines())
        val parsed = CardParser.parse(result.text)
        assertEquals("052-000-2223", parsed.fax)
        assertEquals("010-0000-3918", parsed.phone1)
    }

    @Test
    fun dropsLowConfidenceDecorativeNoiseWhileKeepingRealContactInfo() {
        val boxes = listOf(
            OcrBox(40, 40, 150, 90, "|||///", confidence = 0.90f),
            OcrBox(40, 120, 180, 165, "뷁뷀", confidence = 0.18f),
            OcrBox(40, 200, 120, 240, "aB", confidence = 0.30f),
            OcrBox(250, 120, 500, 180, "박서근", confidence = 0.96f),
            // Contact info survives even if confidence happens to be low
            OcrBox(250, 220, 720, 265, "mpark@example.ac.kr", confidence = 0.22f),
            OcrBox(250, 290, 660, 335, "010-9876-5432", confidence = 0.20f),
        )
        val result = OcrLayout.analyze(boxes, pageWidth = 1000, pageHeight = 500)
        assertEquals(3, result.droppedNoiseCount)
        assertFalse(result.text.contains("|||///"))
        assertFalse(result.text.contains("뷁뷀"))
        assertTrue(result.text.contains("박서근"))
        assertTrue(result.text.contains("mpark@example.ac.kr"))
        assertTrue(result.text.contains("010-9876-5432"))
    }

    @Test
    fun identifiesLargeTextHintsForNameAndCompany() {
        val boxes = listOf(
            OcrBox(80, 80, 420, 175, "김서윤", confidence = 0.99f),
            OcrBox(80, 210, 420, 255, "개발팀장", confidence = 0.95f),
            OcrBox(80, 280, 480, 325, "T 010-1234-5678", confidence = 0.96f),
            OcrBox(80, 350, 540, 395, "hello@example.org", confidence = 0.97f),
            OcrBox(80, 420, 680, 465, "서울특별시 강남구 테헤란로 123", confidence = 0.95f),
        )
        val result = OcrLayout.analyze(boxes, pageWidth = 1000, pageHeight = 600)
        assertEquals(listOf("김서윤"), result.largeTextHints)
    }

    @Test
    fun emailSpacedBeforeTldIsNotTruncated() {
        val parsed = CardParser.parse("주식회사 밤하늘\n한지민\nM 010-2222-3333\njm@example.co. kr")
        assertEquals("jm@example.co.kr", parsed.email)
        assertEquals("010-2222-3333", parsed.phone1)
    }

    @Test
    fun capturesAndNormalizesFaxAndPhoneWithInnerOcrSpaces() {
        // Exact user scenario: normal 11-digit fax split by OCR spaces
        val p1 = CardParser.parse("팩스: 052-00 00- 99 00")
        assertEquals("052-0000-9900", p1.fax)

        // Exact user scenario: 1-digit-short fax (3-4-3) kept in fax without inventing digits
        val p2 = CardParser.parse("팩스: 052-00 00- 99 0")
        assertEquals("052-0000-990", p2.fax)

        // 2-digits-short fax under explicit label still preserved instead of dropped
        val p3 = CardParser.parse("FAX: 052-00 00- 99")
        assertEquals("052-0000-99", p3.fax)

        // Mobile & landline with stray spaces inside groups
        val p4 = CardParser.parse("M: 010 - 12 34 - 56 78\nT: 02 - 5 55 - 12 34")
        assertEquals("010-1234-5678", p4.phone1)
        assertEquals("02-555-1234", p4.phone2)

        // Two adjacent numbers on one line must not swallow each other (even with single space before F:)
        val p5 = CardParser.parse("T: 052-00 00- 99 00 F: 052-111-2222")
        assertEquals("052-0000-9900", p5.phone1)
        assertEquals("052-111-2222", p5.fax)

        // Two spaced numbers on one line
        val p5b = CardParser.parse("T: 052-00 00- 99 00  F: 052-11 11- 22 22")
        assertEquals("052-0000-9900", p5b.phone1)
        assertEquals("052-1111-2222", p5b.fax)

        // BRN / dates / address must remain excluded
        val p6 = CardParser.parse("사업자등록번호 123-45-67890\n2026-12-20")
        assertEquals("", p6.phone1)
        assertEquals("", p6.fax)
    }

    @Test
    fun formatPhoneNumberPreservesTruncated343WithoutShiftingHyphen() {
        assertEquals("052-0000-990", formatPhoneNumber("052-0000-990"))
        assertEquals("052-0000-9900", formatPhoneNumber("052-00 00- 99 00"))
        assertEquals("052-000-0990", formatPhoneNumber("052-000-0990"))
    }
}
