package kr.co.cardfolio.core

import kr.co.cardfolio.ml.SentencePieceTokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class HybridClassifierTest {

    @Test
    fun tokenizerMatchesHuggingFaceAcrossFixture() {
        val localAppData = System.getenv("LOCALAPPDATA").orEmpty()
        val binFile = File(localAppData, "CardfolioDev/ml-assets/ml/e5_unigram.bin")
        assumeTrue("Local e5_unigram.bin not present", binFile.isFile)

        val tok = binFile.inputStream().use { SentencePieceTokenizer.load(it) }
        val fixture = javaClass.classLoader!!.getResourceAsStream("e5_tokenizer_cases.tsv")
            ?: error("Missing e5_tokenizer_cases.tsv")
        val lines = fixture.bufferedReader(Charsets.UTF_8).readLines().filter { it.isNotBlank() }
        var matched = 0
        val mismatches = mutableListOf<String>()
        for (line in lines) {
            val tab = line.lastIndexOf('\t')
            require(tab >= 0) { "Malformed fixture line: $line" }
            val text = line.substring(0, tab)
            val expected = line.substring(tab + 1).trim().split(' ').filter { it.isNotEmpty() }.map { it.toInt() }
            val actual = tok.encode(text, 64).toList()
            if (actual == expected) {
                matched++
            } else {
                mismatches.add("'$text': expected=$expected actual=$actual")
            }
        }
        assertTrue(
            "Tokenizer mismatches (${mismatches.size}/${lines.size}):\n${mismatches.take(15).joinToString("\n")}",
            mismatches.isEmpty()
        )
        assertEquals(lines.size, matched)
    }

    @Test
    fun hybridMergerFillsBlanksWithoutTouchingCrispStageOneFields() {
        val base = CardFields(
            phone1 = "010-1234-5678",
            fax = "052-000-2223",
            email = "a@example.com",
            website = "https://example.com",
            memo = "전시회 미팅",
            company = "하나로연결된", // weak rule guess (slogan!)
        )
        val segs = listOf(
            HybridMerger.AmbiguousSegment("하나로연결된"),
            HybridMerger.AmbiguousSegment("오렌지랩스"),
            HybridMerger.AmbiguousSegment("브랜드경험셀"),
            HybridMerger.AmbiguousSegment("프로덕트 오너"),
            HybridMerger.AmbiguousSegment("정 다 은"),
            HybridMerger.AmbiguousSegment("Grace Jung"),
            HybridMerger.AmbiguousSegment("Product Owner"),
        )
        val preds = listOf(
            FragmentPrediction("ignore", 0.94f),
            FragmentPrediction("company", 0.93f),
            FragmentPrediction("department", 0.92f),
            FragmentPrediction("title_ko", 0.91f),
            FragmentPrediction("name_ko", 0.95f),
            FragmentPrediction("name_en", 0.90f),
            FragmentPrediction("title_en", 0.89f),
        )
        val merged = HybridMerger.merge(
            base = base,
            segments = segs,
            predictions = preds,
            hasStrongCompany = { CardParser.hasStrongCompanySignal(it) },
            normalizeKoreanName = { it.replace(" ", "") },
        )
        assertEquals("정다은", merged.name)
        assertEquals("Grace Jung", merged.nameEn)
        assertEquals("오렌지랩스", merged.company)
        assertEquals("브랜드경험셀", merged.department)
        assertEquals("프로덕트 오너", merged.title)
        assertEquals("Product Owner", merged.titleEn)
        // Stage-1 crisp fields and memo untouched:
        assertEquals("010-1234-5678", merged.phone1)
        assertEquals("052-000-2223", merged.fax)
        assertEquals("a@example.com", merged.email)
        assertEquals("https://example.com", merged.website)
        assertEquals("전시회 미팅", merged.memo)
    }

    @Test
    fun hybridMergerProtectsCorporateMarkedAndExplicitlyLabeledCompany() {
        val base = CardFields(company = "(주)예시기업")
        val segs = listOf(
            HybridMerger.AmbiguousSegment("(주)예시기업", hasCorporateMarker = true),
            HybridMerger.AmbiguousSegment("이상한문구"),
        )
        val preds = listOf(
            FragmentPrediction("ignore", 0.99f),
            FragmentPrediction("company", 0.80f),
        )
        val merged = HybridMerger.merge(base, segs, preds, hasStrongCompany = { CardParser.hasStrongCompanySignal(it) })
        assertEquals("(주)예시기업", merged.company)

        val labeledBase = CardFields(company = "별빛공방")
        val labeledSegs = listOf(HybridMerger.AmbiguousSegment("별빛공방", isExplicitlyLabeled = true))
        val labeledPreds = listOf(FragmentPrediction("ignore", 0.99f))
        val labeledMerged = HybridMerger.merge(
            labeledBase, labeledSegs, labeledPreds, hasStrongCompany = { CardParser.hasStrongCompanySignal(it) }
        )
        assertEquals("별빛공방", labeledMerged.company)
    }

    @Test
    fun parseHybridFallsBackCleanlyWhenClassifierThrows() {
        val ocr = "이상우\n생산부/부장\n(주)예시기업\nC.P 010-0000-3918"
        val failing = object : FragmentClassifier {
            override fun classifyBatch(texts: List<String>): List<FragmentPrediction> {
                throw RuntimeException("simulated ORT failure")
            }
        }
        assertEquals(CardParser.parse(ocr), CardParser.parseHybrid(ocr, failing))
    }

    @Test
    fun parseHybridImprovesUnseenStartupCard() {
        val ocr = """
            더 나은 내일을 디자인합니다
            브랜드경험셀
            정다은
            프로덕트 오너
            오렌지랩스
            사업자등록번호 123-45-67890
            대표번호 1588-0000
            직통 02-000-1111
        """.trimIndent()
        val fake = object : FragmentClassifier {
            override fun classifyBatch(texts: List<String>): List<FragmentPrediction> = texts.map {
                when (it) {
                    "더 나은 내일을 디자인합니다" -> FragmentPrediction("ignore", 0.95f)
                    "브랜드경험셀" -> FragmentPrediction("department", 0.94f)
                    "정다은" -> FragmentPrediction("name_ko", 0.96f)
                    "프로덕트 오너" -> FragmentPrediction("title_ko", 0.94f)
                    "오렌지랩스" -> FragmentPrediction("company", 0.93f)
                    else -> FragmentPrediction("ignore", 0.50f)
                }
            }
        }
        val res = CardParser.parseHybrid(ocr, fake)
        assertEquals("정다은", res.name)
        assertEquals("오렌지랩스", res.company)
        assertEquals("브랜드경험셀", res.department)
        assertEquals("프로덕트 오너", res.title)
        assertEquals("1588-0000", res.phone1)
        assertEquals("02-000-1111", res.phone2)
    }
}
