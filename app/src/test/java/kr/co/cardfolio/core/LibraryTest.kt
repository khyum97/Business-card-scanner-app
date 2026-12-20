package kr.co.cardfolio.core

import org.junit.Assert.*
import org.junit.Test

class LibraryTest {
    private val kim = CardFields(
        name = "김하늘", company = "초록 연구소", phone1 = "010-9876-4321",
        phone2 = "02 123 4567", email = "KIM@example.org", memo = "봄 박람회"
    )

    @Test fun searchesNamesNotesAndFormattedNumbers() {
        assertTrue(kim.matches("김 하늘"))
        assertTrue(kim.matches("초록연구"))
        assertTrue(kim.matches("박람"))
        assertTrue(kim.matches("98764321"))
        assertTrue(kim.matches("02-123"))
        assertTrue(kim.matches("kim@"))
        assertFalse(kim.matches("000"))
    }

    @Test fun detectsDuplicateAcrossPhoneSlotsAndCountryPrefixes() {
        assertTrue(kim.overlaps(CardFields(phone3 = "+82 10 9876 4321")))
        assertTrue(kim.overlaps(CardFields(email = "kim@example.org ")))
        assertFalse(kim.overlaps(CardFields()))
        assertFalse(kim.overlaps(CardFields(name = "김하늘")))
        assertFalse(kim.overlaps(CardFields(phone1 = "01098764322")))
        assertFalse(CardFields(phone2 = "123").overlaps(CardFields(phone3 = "123")))
    }

    @Test fun cannotDialControlCodesOrUseAnArbitraryProtocol() {
        assertEquals("+821012345678", dialNumber("+82-10-1234-5678"))
        assertNull(dialNumber("**21*010-1234-5678#"))
        assertNull(dialNumber("tel:01012345678"))
        assertNull(dialNumber("123,456;789"))
        assertNull(dialNumber("N/A"))
    }

    @Test fun neverAssumeAnotherAccount() {
        val first = SaveTarget.Cloud("com.google", "a@example.org")
        val second = SaveTarget.Cloud("com.google", "b@example.org")
        assertEquals(first, resolveDefault(first, listOf(first, second)))
        assertEquals(SaveTarget.Book, resolveDefault(first, listOf(second)))
        assertEquals(SaveTarget.Phone, resolveDefault(SaveTarget.Phone, emptyList()))
    }

    @Test fun mergesReplacesAndStripsBackOcr() {
        assertEquals("[뒷면]\nBack line", mergeBackOcr("", "Back line"))
        assertEquals("Front\n\n[뒷면]\nBack 1", mergeBackOcr("Front", "Back 1"))
        assertEquals("Front\n\n[뒷면]\nBack 2", mergeBackOcr("Front\n\n[뒷면]\nBack 1", "Back 2"))
        assertEquals("Front", mergeBackOcr("Front\n\n[뒷면]\nOld", "  "))
        assertEquals("Front", stripBackOcr("Front\n\n[뒷면]\nBack"))
        assertEquals("", stripBackOcr("[뒷면]\nOnly back"))
        assertEquals("Front", stripBackOcr("Front"))
    }

    @Test fun normalizesPhoneNumbersAndResolvesBilingualPrimaryFields() {
        assertEquals("010-1234-5678", formatPhoneNumber("01012345678"))
        assertEquals("010-1234-5678", formatPhoneNumber("010 1234 5678"))
        assertEquals("010-1234-5678", formatPhoneNumber("+82 10 1234 5678"))
        assertEquals("010-0000-2022", formatPhoneNumber("(82-10)0000-2022"))
        assertEquals("02-0000-3016", formatPhoneNumber("(82-2)0000-3016"))
        assertEquals("02-555-1234", formatPhoneNumber("0082-2-555-1234"))
        assertEquals("02-1234-5678", formatPhoneNumber("02.1234.5678"))
        assertEquals("1588-1234", formatPhoneNumber("15881234"))
        assertEquals("02-555-1234 (내선 102)", formatPhoneNumber("02 555 1234 (내선 102)"))
        assertEquals("+1-415-555-0144", formatPhoneNumber("+1 415 555 0144"))
        assertEquals("010-2222-3333", CardFields(phone1 = "010 2222 3333").trimmed().phone1)

        val both = CardFields(name = "홍길동", nameEn = "Gildong Hong", title = "대표이사", titleEn = "CEO")
        assertEquals("홍길동", both.primaryName)
        assertEquals("대표이사", both.primaryTitle)
        assertTrue(both.matches("gildong"))
        assertTrue(both.matches("ceo"))

        val enOnly = CardFields(name = "", nameEn = "Jane Smith", title = "", titleEn = "Director")
        assertEquals("Jane Smith", enOnly.primaryName)
        assertEquals("Jane Smith", enOnly.displayName)
        assertEquals("Director", enOnly.primaryTitle)

        // Back-side auto-fill keeps existing fields/memo, skips duplicate phones, and fills only blanks.
        val front = CardFields(
            name = "홍길동",
            company = "예시회사",
            title = "본부장",
            phone1 = "010-0000-1111",
            memo = "전시회"
        )
        val back = CardFields(
            name = "다른이름",
            nameEn = "Gildong Hong",
            title = "다른직함",
            titleEn = "Head Director",
            phone1 = "+82 10 0000 1111",
            phone2 = "052-000-2222",
            fax = "052-000-2223",
            email = "hd@example.org",
            website = "https://example.org",
            memo = "무시될메모"
        )
        val merged = front.fillBlanksFrom(back)
        assertEquals("홍길동", merged.name)
        assertEquals("Gildong Hong", merged.nameEn)
        assertEquals("본부장", merged.title)
        assertEquals("Head Director", merged.titleEn)
        assertEquals("010-0000-1111", merged.phone1)
        assertEquals("052-000-2222", merged.phone2)
        assertEquals("052-000-2223", merged.fax)
        assertEquals("hd@example.org", merged.email)
        assertEquals("https://example.org", merged.website)
        assertEquals("전시회", merged.memo)
        assertEquals(6, merged.countFilledDifference(front))
        assertEquals("Back line", extractBackOcr("Front\n\n[뒷면]\nBack line"))
        assertEquals("Only back", extractBackOcr("[뒷면]\nOnly back"))
        assertEquals("", extractBackOcr("Front only"))
    }
}
