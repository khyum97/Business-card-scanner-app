package kr.co.cardfolio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure vCard 3.0 encoder. No Android APIs are used.
 */
class VCardTest {

    private fun lines(vcard: String) = vcard.split("\r\n")

    @Test
    fun allLinesUseCRLF() {
        val card = CardFields(name = "홍길동", phone1 = "010-1234-5678")
        val vcard = VCard.encode(card)
        assertFalse("bare LF or CR should not appear outside CRLF", vcard.contains("\n\r"))
        // Every line separator is CRLF and the document ends with CRLF.
        assertTrue(vcard.endsWith("\r\n"))
        // No lone LF exists: every LF is preceded by CR.
        for (i in vcard.indices) {
            if (vcard[i] == '\n') {
                assertTrue("LF at index $i is not part of CRLF", i > 0 && vcard[i - 1] == '\r')
            }
        }
        val parsed = lines(vcard)
        assertEquals("BEGIN:VCARD", parsed[0])
        assertEquals("VERSION:3.0", parsed[1])
        assertEquals("END:VCARD", parsed.filter { it.isNotEmpty() }.last())
    }

    @Test
    fun hangulNamePreserved() {
        val card = CardFields(name = "홍길동")
        val vcard = VCard.encode(card)
        // Full name line keeps Hangul untouched (UTF-8, no escaping needed).
        assertTrue(vcard.contains("FN:홍길동\r\n"))
        // The full name is kept as the N family string; no arbitrary surname split.
        assertTrue(vcard.contains("N:홍길동;;;;\r\n"))
    }

    @Test
    fun multiplePhonesWithTypes() {
        val card = CardFields(
            name = "Kim Minjun",
            phone1 = "02-1234-5678",
            phone2 = "010-1111-2222",
            phone3 = "010-3333-4444",
            fax = "02-9999-8888"
        )
        val vcard = VCard.encode(card)
        assertTrue(vcard.contains("TEL;TYPE=WORK:02-1234-5678\r\n"))
        assertTrue(vcard.contains("TEL;TYPE=CELL:010-1111-2222\r\n"))
        assertTrue(vcard.contains("TEL;TYPE=CELL:010-3333-4444\r\n"))
        assertTrue(vcard.contains("TEL;TYPE=WORK,FAX:02-9999-8888\r\n"))
    }

    @Test
    fun escapingSpecialCharacters() {
        val card = CardFields(
            name = "김;민수",
            company = "Company\\Name",
            title = "엔지니어, 개발팀",
            email = "a,b;\\c@example.com"
        )
        val vcard = VCard.encode(card)
        assertTrue(vcard.contains("FN:김\\;민수\r\n"))
        assertTrue(vcard.contains("ORG:Company\\\\Name\r\n"))
        assertTrue(vcard.contains("TITLE:엔지니어\\, 개발팀\r\n"))
        assertTrue(vcard.contains("EMAIL:a\\,b\\;\\\\c@example.com\r\n"))
    }

    @Test
    fun newlineInjectionIsNeutralized() {
        val card = CardFields(
            name = "김\n민수",
            memo = "SECRET",
            address = "서울시\r\nEND:VCARD\r\nFN:evil",
            company = "bad;value"
        )
        val vcard = VCard.encode(card)
        // Injected CRLF inside a value must not create new property lines.
        assertEquals(
            listOf(
                "BEGIN:VCARD",
                "VERSION:3.0",
                "FN:김 민수",
                "N:김 민수;;;;",
                "ORG:bad\\;value",
                "ADR:;;서울시  END:VCARD  FN:evil;;;;",
                "END:VCARD",
                ""
            ),
            lines(vcard)
        )
        assertFalse(vcard.contains("SECRET"))
    }

    @Test
    fun memoAndEmptyFieldsExcluded() {
        val card = CardFields(
            name = "박철수",
            phone2 = "010-5555-5555",
            email = "cholsu@example.co.kr",
            memo = "내부 메모; 비공개"
        )
        val vcard = VCard.encode(card)
        // Privacy: memo is never encoded.
        assertFalse(vcard.contains("memo", ignoreCase = true))
        assertFalse(vcard.contains("비공개"))
        // Blank optional fields produce no property lines at all.
        val parsed = lines(vcard)
        assertEquals(
            listOf(
                "BEGIN:VCARD",
                "VERSION:3.0",
                "FN:박철수",
                "N:박철수;;;;",
                "TEL;TYPE=CELL:010-5555-5555",
                "EMAIL:cholsu@example.co.kr",
                "END:VCARD",
                ""
            ),
            parsed
        )
    }

    @Test
    fun fallbackToCompanyWhenNameBlank() {
        val card = CardFields(name = "", company = "주식회사 카드폴리오", department = "영업팀")
        val vcard = VCard.encode(card)
        assertTrue(vcard.contains("FN:주식회사 카드폴리오\r\n"))
        assertTrue(vcard.contains("N:주식회사 카드폴리오;;;;\r\n"))
        assertTrue(vcard.contains("ORG:주식회사 카드폴리오;영업팀\r\n"))
    }

    @Test
    fun bilingualPrefersKoreanAndFallsBackToEnglish() {
        val both = VCard.encode(
            CardFields(name = "홍길동", nameEn = "Gildong Hong", title = "팀장", titleEn = "Team Lead")
        )
        assertTrue(both.contains("FN:홍길동\r\n"))
        assertTrue(both.contains("N:홍길동;;;;\r\n"))
        assertTrue(both.contains("TITLE:팀장\r\n"))
        assertFalse(both.contains("Gildong"))
        assertFalse(both.contains("Team Lead"))

        val enOnly = VCard.encode(
            CardFields(name = "", nameEn = "Jane Smith", title = "", titleEn = "Director")
        )
        assertTrue(enOnly.contains("FN:Jane Smith\r\n"))
        assertTrue(enOnly.contains("N:Jane Smith;;;;\r\n"))
        assertTrue(enOnly.contains("TITLE:Director\r\n"))
    }

    @Test
    fun blankCardEmitsMinimalDocument() {
        val vcard = VCard.encode(CardFields())
        assertEquals("BEGIN:VCARD\r\nVERSION:3.0\r\nEND:VCARD\r\n", vcard)
    }

    @Test
    fun urlAndAddressEmittedWhenAvailable() {
        val card = CardFields(
            name = "이영희",
            website = "https://cardfolio.kr",
            address = "서울특별시 강남구 테헤란로 123"
        )
        val vcard = VCard.encode(card)
        assertTrue(vcard.contains("URL:https://cardfolio.kr\r\n"))
        assertTrue(vcard.contains("ADR:;;서울특별시 강남구 테헤란로 123;;;;\r\n"))
    }

    @Test
    fun longValuesAreFoldedAt75Chars() {
        val longUrl = "https://cardfolio.kr/" + "a".repeat(100)
        val card = CardFields(name = "홍길동", website = longUrl)
        val vcard = VCard.encode(card)
        // RFC 2425 folding: first physical line is exactly 75 chars,
        // continuation begins with a single space.
        val physical = vcard.split("\r\n")
        val urlLine = physical.first { it.startsWith("URL:") }
        assertEquals(75, urlLine.length)
        val continuation = physical[physical.indexOf(urlLine) + 1]
        assertTrue(continuation.startsWith(" "))
        // Unfolding the folded physical lines recovers the original value.
        val unfolded = physical.slice(physical.indexOf(urlLine)..physical.indexOf(urlLine) + 1)
            .joinToString("\r\n")
            .replace("\r\n ", "")
        assertEquals("URL:" + longUrl, unfolded)
    }

    @Test(timeout = 2500)
    fun foldingCountsUtf8BytesAndNeverSplitsCodepoints() {
        val hangulValue = "가".repeat(40) // 120 UTF-8 bytes
        val card = CardFields(name = "홍길동", website = hangulValue)
        val vcard = VCard.encode(card)
        val physical = vcard.split("\r\n")
        val firstUrlLine = physical.first { it.startsWith("URL:") }
        // "URL:" (4 bytes) + 23 가 (69 bytes) = 73 bytes: the next 가 moves to the
        // continuation line whole instead of splitting its codepoint at 75.
        assertEquals(73, firstUrlLine.toByteArray(Charsets.UTF_8).size)
        val folded = physical.slice(physical.indexOf(firstUrlLine)..physical.indexOf(firstUrlLine) + 1)
        for (physicalLine in folded) {
            assertTrue("folded line must be at most 75 UTF-8 bytes",
                physicalLine.toByteArray(Charsets.UTF_8).size <= 75)
        }
        assertTrue(folded[1].startsWith(" "))
        val unfolded = folded[0] + folded[1].substring(1)
        assertEquals("URL:" + hangulValue, unfolded)
    }
}
