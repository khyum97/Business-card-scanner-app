package kr.co.cardfolio.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CardParserTest {

    @Test
    fun parse_emptyAndWhitespace_returnsEmptyFields() {
        assertEquals(CardFields(), CardParser.parse(""))
        assertEquals(CardFields(), CardParser.parse("   \r\n\t  \n  "))
        assertEquals(CardFields(), CardParser.parse("••• | --- | ///"))
    }

    @Test
    fun parse_standardKoreanCardWithSpacedNameAndMobilesFirst() {
        val ocr = """
            (주)카드폴리오
            개발본부 플랫폼개발팀
            홍 길 동  팀장
            T. 02-555-1234 | F. 02-555-1235
            M. 010-9876-5432
            E. hong@cardfolio.co.kr
            W. www.cardfolio.co.kr
            (06236) 서울특별시 강남구 테헤란로 152
            강남파이낸스센터 18층 1802호
        """.trimIndent()

        val result = CardParser.parse(ocr)

        assertEquals(
            CardFields(
                name = "홍길동",
                company = "(주)카드폴리오",
                department = "개발본부 플랫폼개발팀",
                title = "팀장",
                phone1 = "010-9876-5432",
                phone2 = "02-555-1234",
                phone3 = "",
                fax = "02-555-1235",
                email = "hong@cardfolio.co.kr",
                address = "(06236) 서울특별시 강남구 테헤란로 152 강남파이낸스센터 18층 1802호",
                website = "www.cardfolio.co.kr",
                memo = "",
            ),
            result,
        )
    }

    @Test
    fun parse_koreanCompoundSurnameSpacedAndEnglishAlias() {
        val ocr = """
            ㈜넥스트웨이브
            남 궁 현 우 (Hyunwoo Namgung)
            CTO / 공동창업자
            Mobile: +82-10-2345-6789
            Tel: +82 (0)2-6000-1111
            Fax: +82 2 6000 1112
            hw.namgung@nextwave.io
            https://nextwave.io/about
            서울 강남구 역삼로 180 5층
        """.trimIndent()

        val result = CardParser.parse(ocr)

        assertEquals("남궁현우", result.name)
        assertEquals("Hyunwoo Namgung", result.nameEn)
        assertEquals("㈜넥스트웨이브", result.company)
        assertEquals("공동창업자", result.title)
        assertEquals("CTO", result.titleEn)
        assertEquals("010-2345-6789", result.phone1)
        assertEquals("02-6000-1111", result.phone2)
        assertEquals("02-6000-1112", result.fax)
        assertEquals("hw.namgung@nextwave.io", result.email)
        assertEquals("https://nextwave.io/about", result.website)
        assertEquals("서울 강남구 역삼로 180 5층", result.address)
        assertEquals("", result.memo)
    }

    @Test
    fun parse_roleBeforeAndAfterKoreanName() {
        val roleBefore = CardParser.parse(
            """
            주식회사 한빛테크
            대표이사 김 철 수
            M. 010.1111.2222
            """.trimIndent(),
        )
        assertEquals("김철수", roleBefore.name)
        assertEquals("대표이사", roleBefore.title)
        assertEquals("주식회사 한빛테크", roleBefore.company)
        assertEquals("010-1111-2222", roleBefore.phone1)

        val roleAfterSlash = CardParser.parse(
            """
            박 민 수 / 수석연구원
            AI연구실
            한국전자기술원
            """.trimIndent(),
        )
        assertEquals("박민수", roleAfterSlash.name)
        assertEquals("수석연구원", roleAfterSlash.title)
        assertEquals("AI연구실", roleAfterSlash.department)
        assertEquals("한국전자기술원", roleAfterSlash.company)
    }

    @Test
    fun parse_combinedDepartmentAndTitleSuffix() {
        val ocr = """
            (주)코리아솔루션
            최지훈
            영업1팀장
            M. 010-3333-4444
            T. 031-700-8000
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("최지훈", result.name)
        assertEquals("(주)코리아솔루션", result.company)
        assertEquals("영업1팀", result.department)
        assertEquals("팀장", result.title)
        assertEquals("010-3333-4444", result.phone1)
        assertEquals("031-700-8000", result.phone2)
    }

    @Test
    fun parse_headOfficeRoleDoesNotSplitBuLeaderIncorrectly() {
        val ocr = """
            한결건설
            개발본부장 이순신
            부팀장 강감찬
        """.trimIndent()

        // Ensure first role/name pair parses cleanly without corrupting department to "부팀"
        val r1 = CardParser.parse(
            """
            한결건설
            개발본부장 이순신
            """.trimIndent(),
        )
        assertEquals("한결건설", r1.company)
        assertEquals("개발본부", r1.department)
        assertEquals("본부장", r1.title)
        assertEquals("이순신", r1.name)

        val r2 = CardParser.parse(
            """
            한결건설
            강감찬 부팀장
            """.trimIndent(),
        )
        assertEquals("강감찬", r2.name)
        assertEquals("부팀장", r2.title)
        assertEquals("", r2.department)
    }

    @Test
    fun parse_companyWithoutCorpMarkerAndAddressFalsePositiveGuard() {
        val seoulSemi = CardParser.parse(
            """
            서울반도체
            김영희 과장
            영업부
            경기도 안산시 단원구 산단로 163번길 97-11
            """.trimIndent(),
        )
        assertEquals("서울반도체", seoulSemi.company)
        assertEquals("김영희", seoulSemi.name)
        assertEquals("과장", seoulSemi.title)
        assertEquals("영업부", seoulSemi.department)
        assertEquals("경기도 안산시 단원구 산단로 163번길 97-11", seoulSemi.address)

        val busanBank = CardParser.parse(
            """
            부산은행
            박지성 대리
            디지털금융팀
            부산광역시 남구 문현금융로 30
            """.trimIndent(),
        )
        assertEquals("부산은행", busanBank.company)
        assertEquals("박지성", busanBank.name)
        assertEquals("대리", busanBank.title)
        assertEquals("디지털금융팀", busanBank.department)
        assertEquals("부산광역시 남구 문현금융로 30", busanBank.address)
    }

    @Test
    fun parse_koreanAndEnglishLabels() {
        val korean = CardParser.parse(
            """
            회사명: (주)서준테크
            성명: 박서준
            부서: 기술개발팀
            직책: 책임연구원
            휴대폰: 010-2222-3333
            전화: 02-333-4444
            팩스: 02-333-4445
            이메일: sj@seojun.co.kr
            주소: 서울시 송파구 올림픽로 300
            롯데월드타워 20층
            홈페이지: cardfolio.co.kr
            """.trimIndent(),
        )
        assertEquals(
            CardFields(
                name = "박서준",
                company = "(주)서준테크",
                department = "기술개발팀",
                title = "책임연구원",
                phone1 = "010-2222-3333",
                phone2 = "02-333-4444",
                fax = "02-333-4445",
                email = "sj@seojun.co.kr",
                address = "서울시 송파구 올림픽로 300 롯데월드타워 20층",
                website = "cardfolio.co.kr",
                memo = "",
            ),
            korean,
        )

        val english = CardParser.parse(
            """
            Company: Cardfolio Ltd.
            Name: Jane Marie Smith
            Dept.: Platform Engineering
            Title: Senior Software Engineer
            Mobile: 010-9999-8888
            Tel: 02-123-4567
            Fax: 02-123-4568
            Email: jane.smith@cardfolio.kr
            Address: 152, Teheran-ro, Gangnam-gu, Seoul
            06236, Korea
            Web: https://cardfolio.kr
            """.trimIndent(),
        )
        assertEquals("", english.name)
        assertEquals("Jane Marie Smith", english.nameEn)
        assertEquals("Cardfolio Ltd.", english.company)
        assertEquals("Platform Engineering", english.department)
        assertEquals("", english.title)
        assertEquals("Senior Software Engineer", english.titleEn)
        assertEquals("010-9999-8888", english.phone1)
        assertEquals("02-123-4567", english.phone2)
        assertEquals("02-123-4568", english.fax)
        assertEquals("jane.smith@cardfolio.kr", english.email)
        assertEquals("152, Teheran-ro, Gangnam-gu, Seoul 06236, Korea", english.address)
        assertEquals("https://cardfolio.kr", english.website)
        assertEquals("", english.memo)
    }

    @Test
    fun parse_multipleNumbersOnOneLineAndTelFaxPatterns() {
        val singleTf = CardParser.parse(
            """
            (주)가나다산업
            김민수 부장
            T/F. 02-555-1234
            M. 010-4444-5555
            """.trimIndent(),
        )
        assertEquals("010-4444-5555", singleTf.phone1)
        assertEquals("02-555-1234", singleTf.phone2)
        assertEquals("02-555-1234", singleTf.fax)

        val splitTf = CardParser.parse(
            """
            (주)가나다산업
            이영희 차장
            Tel/Fax: 02-777-8888 / 02-777-8889
            """.trimIndent(),
        )
        assertEquals("02-777-8888", splitTf.phone1)
        assertEquals("02-777-8889", splitTf.fax)

        val manyNumbers = CardParser.parse(
            """
            T. 02-111-2222  D. 02-111-3333  F. 02-111-9999
            M. 010-5555-6666 / 010-7777-8888
            031-222-3333
            """.trimIndent(),
        )
        assertEquals("010-5555-6666", manyNumbers.phone1)
        assertEquals("010-7777-8888", manyNumbers.phone2)
        assertEquals("02-111-2222", manyNumbers.phone3)
        assertEquals("02-111-9999", manyNumbers.fax)

        val trailingLabels = CardParser.parse(
            """
            02-888-1000 (T)  02-888-1001 (F)
            010-8888-9999 (M)
            """.trimIndent(),
        )
        assertEquals("010-8888-9999", trailingLabels.phone1)
        assertEquals("02-888-1000", trailingLabels.phone2)
        assertEquals("02-888-1001", trailingLabels.fax)
    }

    @Test
    fun parse_deduplicatesEquivalentNumbersAndPrefersExtension() {
        val ocr = """
            (주)중복테스트
            정민호 팀장
            M. +82-10-1234-5678
            HP. 010.1234.5678
            010 1234 5678
            T. 02-555-1234
            직통: 02-555-1234 (내선 102)
            F. +82 (0)2-555-1235
            Fax: 02.555.1235
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("010-1234-5678", result.phone1)
        assertEquals("02-555-1234 (내선 102)", result.phone2)
        assertEquals("", result.phone3)
        assertEquals("02-555-1235", result.fax)
    }

    @Test
    fun parse_preservesNonKoreanInternationalNumbersAndExtensionsAndRange() {
        val ocr = """
            Global Tech Inc.
            David K. Lee, VP of Engineering
            +1-415-555-0199
            T. 02-555-1234~5
            D. 070-1234-5678 ext. 42
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("", result.name)
        assertEquals("David K. Lee", result.nameEn)
        assertEquals("", result.title)
        assertEquals("VP of Engineering", result.titleEn)
        assertEquals("Global Tech Inc.", result.company)
        assertEquals("+1-415-555-0199", result.phone1)
        assertEquals("02-555-1234", result.phone2)
        assertEquals("070-1234-5678 ext. 42", result.phone3)
    }

    @Test
    fun parse_phoneFalsePositivesAndRepresentativeNumbers() {
        val ocr = """
            (주)한결건설
            영업부
            정우성 과장
            대표번호 1588-1234
            M. 010-6543-2109
            사업자등록번호: 123-45-67890
            법인등록번호: 110111-1234567
            발행일 2026-12-19
            계좌: 신한은행 110-123-456789 예금주 (주)한결건설
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("(주)한결건설", result.company)
        assertEquals("정우성", result.name)
        assertEquals("과장", result.title)
        assertEquals("영업부", result.department)
        assertEquals("010-6543-2109", result.phone1)
        assertEquals("1588-1234", result.phone2)
        assertEquals("", result.phone3)
        assertEquals("", result.fax)
        assertEquals("", result.memo)
    }

    @Test
    fun parse_ocrQuirksFullwidthAndDigitConfusionAndSpacedEmail() {
        val ocr = """
            주식회사   미래로보틱스
            김  지  훈  선임연구원
            Ｍ．Ｏ１０－１２３４－５６７８
            Ｔ．０２－６６６－７７７７
            Ｆ．０２－６６６－７７７８
            Ｅ．ｊｉｈｏｏｎ ＠ ｍｉｒａｅ－ｒｏｂｏ．ｃｏ．ｋｒ
            Ｗ．ｈｔｔｐｓ：／／ｗｗｗ．ｍｉｒａｅ－ｒｏｂｏ．ｃｏ．ｋｒ／
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("주식회사 미래로보틱스", result.company)
        assertEquals("김지훈", result.name)
        assertEquals("선임연구원", result.title)
        assertEquals("010-1234-5678", result.phone1)
        assertEquals("02-666-7777", result.phone2)
        assertEquals("02-666-7778", result.fax)
        assertEquals("jihoon@mirae-robo.co.kr", result.email)
        assertEquals("https://www.mirae-robo.co.kr/", result.website)
    }

    @Test
    fun parse_emailDomainAndCoLtdDoNotLeakIntoWebsite() {
        val ocr = """
            Hanbit Tech Co., Ltd.
            Sarah J. Park
            Product Manager
            sarah@hanbit-tech.co.kr
            T. 02-345-6789
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("Hanbit Tech Co., Ltd.", result.company)
        assertEquals("", result.name)
        assertEquals("Sarah J. Park", result.nameEn)
        assertEquals("", result.title)
        assertEquals("Product Manager", result.titleEn)
        assertEquals("sarah@hanbit-tech.co.kr", result.email)
        assertEquals("", result.website)
    }

    @Test
    fun parse_englishAliasDoesNotLeakIntoCompanyAndTwoCharNameWithRole() {
        val withAlias = CardParser.parse(
            """
            김철수
            Chulsoo Kim
            팀장
            M. 010-1212-3434
            """.trimIndent(),
        )
        assertEquals("김철수", withAlias.name)
        assertEquals("Chulsoo Kim", withAlias.nameEn)
        assertEquals("팀장", withAlias.title)
        assertEquals("", withAlias.company)

        val twoCharName = CardParser.parse(
            """
            (주)솔루션코리아
            이 산  이사
            M. 010-2323-4545
            """.trimIndent(),
        )
        assertEquals("(주)솔루션코리아", twoCharName.company)
        assertEquals("이산", twoCharName.name)
        assertEquals("이사", twoCharName.title)
    }

    @Test
    fun parse_sloganAndNoiseAreNotPickedAsNameOrCompanyOrMemo() {
        val ocr = """
            고객과 함께하는 최고의 파트너
            Innovation for a Better Tomorrow
            (주)신뢰솔루션
            배민
            박하늘 책임연구원
            연구개발센터
            ISO 9001 인증기업
            무단복제 금지
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("(주)신뢰솔루션", result.company)
        assertEquals("박하늘", result.name)
        assertEquals("책임연구원", result.title)
        assertEquals("연구개발센터", result.department)
        assertEquals("", result.memo)
    }

    @Test
    fun parse_twoCharBrandIsNotMistakenForPersonName() {
        val ocr = """
            배민
            상품기획팀
            김수지 매니저
            M. 010-8181-9292
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("배민", result.company)
        assertEquals("김수지", result.name)
        assertEquals("매니저", result.title)
        assertEquals("상품기획팀", result.department)
    }

    @Test
    fun parse_addressContinuationStopsAtSecondaryBranchAndStripsTrailingPhone() {
        val ocr = """
            (주)에이비씨물류
            오지훈 과장
            본사: 서울시 강남구 테헤란로 152
            강남파이낸스센터 10층 | T. 02-555-1000
            (역삼동)
            지사: 부산시 해운대구 센텀중앙로 78
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("(주)에이비씨물류", result.company)
        assertEquals("오지훈", result.name)
        assertEquals("과장", result.title)
        assertEquals("서울시 강남구 테헤란로 152 강남파이낸스센터 10층 (역삼동)", result.address)
        assertEquals("02-555-1000", result.phone1)
    }

    @Test
    fun parse_inlineCompanyTitleNameAndPipeSeparatedCard() {
        val inline = CardParser.parse(
            """
            (주)미래테크 대표이사 김철수
            M. 010-1010-2020
            """.trimIndent(),
        )
        assertEquals("(주)미래테크", inline.company)
        assertEquals("대표이사", inline.title)
        assertEquals("김철수", inline.name)
        assertEquals("010-1010-2020", inline.phone1)

        val piped = CardParser.parse(
            """
            ㈜온누리바이오 | 품질관리팀 | 한지민 책임
            T. 042-888-1234 | F. 042-888-1235 | M. 010-3030-4040
            E. jm.han@onnuribio.kr | W. www.onnuribio.kr
            """.trimIndent(),
        )
        assertEquals("㈜온누리바이오", piped.company)
        assertEquals("품질관리팀", piped.department)
        assertEquals("한지민", piped.name)
        assertEquals("책임", piped.title)
        assertEquals("010-3030-4040", piped.phone1)
        assertEquals("042-888-1234", piped.phone2)
        assertEquals("042-888-1235", piped.fax)
        assertEquals("jm.han@onnuribio.kr", piped.email)
        assertEquals("www.onnuribio.kr", piped.website)
    }

    @Test
    fun parse_koreanPostalCodeOnSeparateLineAndAffiliationLabel() {
        val ocr = """
            소속: 개발팀
            윤서연 선임
            우) 13494
            경기도 성남시 분당구 판교역로 235
            에이치스퀘어 N동 7층
        """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("개발팀", result.department)
        assertEquals("윤서연", result.name)
        assertEquals("선임", result.title)
        assertEquals("우) 13494 경기도 성남시 분당구 판교역로 235 에이치스퀘어 N동 7층", result.address)
    }

    @Test
    fun parse_englishLastFirstFormatAndHeadOfficeLabel() {
        val ocr = """
            ACME Corporation
            KIM, MIN SU
            Director of Sales
            Head Office: 500 Market St, Suite 400
            San Francisco, CA 94105
            M. +1 415 555 0144
            """.trimIndent()

        val result = CardParser.parse(ocr)
        assertEquals("ACME Corporation", result.company)
        assertEquals("", result.name)
        assertEquals("KIM, MIN SU", result.nameEn)
        assertEquals("", result.title)
        assertEquals("Director of Sales", result.titleEn)
        assertEquals("500 Market St, Suite 400 San Francisco, CA 94105", result.address)
        assertEquals("+1-415-555-0144", result.phone1)
    }

    @Test
    fun parse_lowercaseInitialEmailAndTightLabelsAndOcrLowerL() {
        val result = CardParser.parse(
            """
            (주)테스트랩스
            홍길동 / 플랫폼개발팀 / 책임연구원
            M.0l0-1234-5678 / T.02-555-1234 / F.02-555-1235
            e.kim@testlabs.co.kr
            W.testlabs.co.kr
            """.trimIndent(),
        )
        assertEquals("(주)테스트랩스", result.company)
        assertEquals("홍길동", result.name)
        assertEquals("플랫폼개발팀", result.department)
        assertEquals("책임연구원", result.title)
        assertEquals("010-1234-5678", result.phone1)
        assertEquals("02-555-1234", result.phone2)
        assertEquals("02-555-1235", result.fax)
        assertEquals("e.kim@testlabs.co.kr", result.email)
        assertEquals("testlabs.co.kr", result.website)
        assertEquals("", result.memo)
    }

    @Test
    fun parse_nameDeptTitleOnSingleLineAndCapsAtThreePhones() {
        val result = CardParser.parse(
            """
            김철수 플랫폼개발팀 수석연구원
            T. 02-111-1111
            T. 031-222-2222
            T. 051-333-3333
            M. 010-9999-0000
            """.trimIndent(),
        )
        assertEquals("김철수", result.name)
        assertEquals("플랫폼개발팀", result.department)
        assertEquals("수석연구원", result.title)
        assertEquals("010-9999-0000", result.phone1)
        assertEquals("02-111-1111", result.phone2)
        assertEquals("031-222-2222", result.phone3)
        assertEquals("", result.fax)
    }

    @Test
    fun parse_stickyMobileLabelDoesNotPromoteLandlineAheadOfRealMobile() {
        val result = CardParser.parse(
            """
            (주)한빛
            김민수 과장
            M. 010-1111-2222 / 02-555-1234
            010-9999-8888
            """.trimIndent(),
        )
        assertEquals("010-1111-2222", result.phone1)
        assertEquals("010-9999-8888", result.phone2)
        assertEquals("02-555-1234", result.phone3)
    }

    @Test
    fun parse_adjacentIntlAndDomesticNumbersAreBothExtracted() {
        val result = CardParser.parse(
            """
            (주)글로벌텍
            박지민 팀장
            +82-10-1234-5678 02-555-1234
            """.trimIndent(),
        )
        assertEquals("010-1234-5678", result.phone1)
        assertEquals("02-555-1234", result.phone2)
    }

    @Test
    fun parse_multiwordInlineCompanyMultipleEmailsAndLongLabelNoise() {
        val noise = "m".repeat(500) + " " + "t ".repeat(500)
        val result = CardParser.parse(
            """
            주식회사 한빛 테크 대표이사 김철수
            hong@hanbit.co.kr | backup@hanbit.co.kr
            06236 | 서울시 강남구 테헤란로 152
            $noise
            """.trimIndent(),
        )
        assertEquals("주식회사 한빛 테크", result.company)
        assertEquals("대표이사", result.title)
        assertEquals("김철수", result.name)
        assertEquals("hong@hanbit.co.kr", result.email)
        assertEquals("06236 서울시 강남구 테헤란로 152", result.address)
    }

    @Test
    fun parse_unlabeledMultiModifierEnglishTitles() {
        val r1 = CardParser.parse(
            """
            Acme Inc.
            Alice Kim
            Senior Product Manager
            """.trimIndent(),
        )
        assertEquals("Acme Inc.", r1.company)
        assertEquals("", r1.name)
        assertEquals("Alice Kim", r1.nameEn)
        assertEquals("", r1.title)
        assertEquals("Senior Product Manager", r1.titleEn)

        val r2 = CardParser.parse(
            """
            Beta Corp.
            David Park
            Head of Engineering
            """.trimIndent(),
        )
        assertEquals("Beta Corp.", r2.company)
        assertEquals("", r2.name)
        assertEquals("David Park", r2.nameEn)
        assertEquals("", r2.title)
        assertEquals("Head of Engineering", r2.titleEn)
    }

    @Test
    fun parse_koreanNameAndCompanyTakePriorityOverEnglish() {
        val labeledEnWithKo = CardParser.parse(
            """
            Name: John Kim
            김철수
            M. 010-1111-2222
            """.trimIndent(),
        )
        assertEquals("김철수", labeledEnWithKo.name)
        assertEquals("John Kim", labeledEnWithKo.nameEn)

        val enFirstAlias = CardParser.parse(
            """
            Hyunwoo Namgung (남궁현우)
            CTO
            """.trimIndent(),
        )
        assertEquals("남궁현우", enFirstAlias.name)
        assertEquals("Hyunwoo Namgung", enFirstAlias.nameEn)
        assertEquals("", enFirstAlias.title)
        assertEquals("CTO", enFirstAlias.titleEn)

        val commaKo = CardParser.parse(
            """
            Chulsoo Kim, CEO
            김철수, 대표이사
            """.trimIndent(),
        )
        assertEquals("김철수", commaKo.name)
        assertEquals("Chulsoo Kim", commaKo.nameEn)
        assertEquals("대표이사", commaKo.title)
        assertEquals("CEO", commaKo.titleEn)

        val deptAndKo = CardParser.parse(
            """
            플랫폼개발팀 김철수
            Chulsoo Kim
            """.trimIndent(),
        )
        assertEquals("김철수", deptAndKo.name)
        assertEquals("Chulsoo Kim", deptAndKo.nameEn)
        assertEquals("플랫폼개발팀", deptAndKo.department)

        val koBrandFirst = CardParser.parse(
            """
            Saebom
            새봄
            김철수
            """.trimIndent(),
        )
        assertEquals("새봄", koBrandFirst.company)
        assertEquals("김철수", koBrandFirst.name)
    }

    @Test
    fun suggestions_collectsKoreanFirstNamesExtraContactsAndBranches() {
        val ocr = """
            (주)새봄테크
            남 궁 현 우 (Hyunwoo Namgung)
            개발본부장
            M. 010-1111-2222
            T. 02-111-2222 | 02-111-3333 | 031-111-4444 | F. 02-111-9999
            hw@saebom.kr | sub@saebom.kr
            www.saebom.kr | blog.naver.com/saebom
            본사: 서울시 강남구 테헤란로 123
            지사: 부산시 해운대구 센텀중앙로 78
        """.trimIndent()

        val sug = CardParser.suggestions(ocr)
        assertEquals("남궁현우", sug.names.first())
        org.junit.Assert.assertTrue(sug.names.contains("Hyunwoo Namgung"))
        org.junit.Assert.assertTrue(sug.phones.contains("031-111-4444"))
        org.junit.Assert.assertTrue(sug.phones.contains("02-111-9999"))
        org.junit.Assert.assertTrue(sug.emails.contains("hw@saebom.kr"))
        org.junit.Assert.assertTrue(sug.emails.contains("sub@saebom.kr"))
        org.junit.Assert.assertTrue(sug.websites.contains("www.saebom.kr"))
        org.junit.Assert.assertTrue(sug.addresses.any { it.contains("테헤란로") })
        org.junit.Assert.assertTrue(sug.addresses.any { it.contains("센텀중앙로") })
        org.junit.Assert.assertTrue(sug.companies.first().contains("새봄"))

        val merged = CardParser.suggestions("김철수\n\n[뒷면]\nChulsoo Kim\nbranch@saebom.kr")
        org.junit.Assert.assertFalse(merged.all.contains("[뒷면]"))
        org.junit.Assert.assertTrue(merged.emails.contains("branch@saebom.kr"))
        assertEquals("김철수", merged.names.first())
        assertEquals("Chulsoo Kim", merged.namesEn.first())
    }

    @Test
    fun parse_cpFaxEmailLabelsAndPipeSeparatedLabelsAndBilingualTitle() {
        val r = CardParser.parse(
            """
            (주)가온테크
            김민준
            대표이사 (CEO)
            C.P. 01012345678
            T. 02-555-1234 | FAX | 02-555-1235
            E-mail:mj.kim@gaontech.co.kr
            """.trimIndent(),
        )
        assertEquals("김민준", r.name)
        assertEquals("대표이사", r.title)
        assertEquals("CEO", r.titleEn)
        assertEquals("010-1234-5678", r.phone1)
        assertEquals("02-555-1234", r.phone2)
        assertEquals("02-555-1235", r.fax)
        assertEquals("mj.kim@gaontech.co.kr", r.email)

        val r2 = CardParser.parse(
            """
            CP 010 9876 5432
            Fax:
            E-mail.lee@example.co.kr
            """.trimIndent(),
        )
        assertEquals("010-9876-5432", r2.phone1)
        assertEquals("lee@example.co.kr", r2.email)
        assertEquals("", r2.company)
    }

    @Test
    fun parse_realWorldOcrQuirksAllEightCases() {
        // 1. ISO boilerplate in left column must not delete address in right column, and 우44966 carries over.
        val isoCard = CardParser.parse(
            """
            홍길동
            생산부/부장
            (주)예시기업
            C.P 010-0000-1111
            - Special Bolt | 우44966
            - ISO 9001 & 14001 | 울산시 울주군 삼동면 예시로 25
            - Heat Treatment | Tel : 052-000-2222
            - KEPIC MN | Fax : 052-000-2223
            - Quality | E-mail : test@example.co.kr
            """.trimIndent(),
        )
        assertEquals("010-0000-1111", isoCard.phone1)
        assertEquals("052-000-2222", isoCard.phone2)
        assertEquals("052-000-2223", isoCard.fax)
        assertEquals("test@example.co.kr", isoCard.email)
        assertEquals("우44966 울산시 울주군 삼동면 예시로 25", isoCard.address)

        // 2 & 3. Middle-dot H·P label and comma typo in email domain.
        val hpComma = CardParser.parse(
            """
            주식회사 예시계전
            H·P:010-0000-3333
            TEL : (052) 000-4444
            FAX : (052) 000-4445
            E-mail : sample@daum,net
            """.trimIndent(),
        )
        assertEquals("010-0000-3333", hpComma.phone1)
        assertEquals("052-000-4444", hpComma.phone2)
        assertEquals("052-000-4445", hpComma.fax)
        assertEquals("sample@daum.net", hpComma.email)

        // 4. Stuck single-letter T/C/c labels and 5-digit merged +82 chunk.
        val stuckTC = CardParser.parse(
            """
            T052-000-5555 C010-0000-6666
            http:/www.example.ac.kr
            """.trimIndent(),
        )
        assertEquals("010-0000-6666", stuckTC.phone1)
        assertEquals("052-000-5555", stuckTC.phone2)
        assertEquals("http://www.example.ac.kr", stuckTC.website)

        val stuckIntl = CardParser.parse(
            """
            T+82 52000 7777 C+82 10 0000 8888
            http://www.example.ac. kr
            """.trimIndent(),
        )
        assertEquals("010-0000-8888", stuckIntl.phone1)
        assertEquals("052-000-7777", stuckIntl.phone2)
        assertEquals("http://www.example.ac.kr", stuckIntl.website)

        // 5. Parenthesized (82-xx) country code without '+'.
        val parenKr = CardParser.parse(
            """
            Tel. (82-2)0000-1111
            Mobile. (82-10)0000-2222
            H. www.example.co. kr
            """.trimIndent(),
        )
        assertEquals("010-0000-2222", parenKr.phone1)
        assertEquals("02-0000-1111", parenKr.phone2)
        assertEquals("www.example.co.kr", parenKr.website)

        // 6 & 8. Bare numeric extension "(300)" and corporate group excluded from department.
        val groupExt = CardParser.parse(
            """
            김예시
            기업금융팀장
            예시은행
            T: 052-000-3333 (300) F: 052-000-3334
            M: 010-0000-4444
            user@example.com | 예시금융그룹
            """.trimIndent(),
        )
        assertEquals("010-0000-4444", groupExt.phone1)
        assertEquals("052-000-3333 (내선 300)", groupExt.phone2)
        assertEquals("052-000-3334", groupExt.fax)
        assertEquals("기업금융팀", groupExt.department)
    }
}
