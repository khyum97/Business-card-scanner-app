package kr.co.cardfolio

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kr.co.cardfolio.core.CardParser
import kr.co.cardfolio.ml.OnnxCardClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnnxClassifierTest {

    @Test
    fun onnxMatchesGoldenPredictionsAndParsesHybridCard() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val clf = OnnxCardClassifier(ctx)
        assertTrue("Expected bundled e5-small INT8 ONNX model in assets/ml/", clf.isAvailable())
        clf.use {
            val cases = listOf(
                "한가람" to "name_ko",
                "Tae Gyu Han" to "name_en",
                "오렌지랩스" to "company",
                "브랜드경험셀" to "department",
                "프로덕트 오너" to "title_ko",
                "Distinguished Professor" to "title_en",
                "44919 울산광역시 울주군 예시길 50, 251동 214호" to "address",
                "더 나은 내일을 디자인합니다" to "ignore",
                "하나로연결된" to "ignore",
                "예시금융그룹" to "company",
                "주식회사 예시계전" to "company",
                "Markus Sung Keun Park" to "name_en",
                "무거동지점" to "department",
                "Special Bolt, Nut & Fittings" to "ignore",
                "FIRST IN CHANGE" to "ignore",
            )
            val tLoad = System.nanoTime()
            val warm = it.classifyBatch(listOf("한가람"))
            val loadMs = (System.nanoTime() - tLoad) / 1_000_000.0
            assertEquals("name_ko", warm[0].label)

            val tBatch = System.nanoTime()
            val preds = it.classifyBatch(cases.map { c -> c.first })
            val batchMs = (System.nanoTime() - tBatch) / 1_000_000.0
            Log.i("CardfolioML", "load+first=${"%.1f".format(loadMs)}ms batch(${cases.size})=${"%.1f".format(batchMs)}ms")

            cases.zip(preds).forEach { (case, pred) ->
                Log.i("CardfolioML", "'${case.first}' -> ${pred.label} (${"%.3f".format(pred.confidence)})")
                assertEquals("Mismatch for '${case.first}'", case.second, pred.label)
                assertTrue("Low confidence for '${case.first}': ${pred.confidence}", pred.confidence >= 0.70f)
            }

            // Full hybrid card sanity check (startup card without (주) marker)
            val card = """
                더 나은 내일을 디자인합니다
                브랜드경험셀
                정다은
                프로덕트 오너
                오렌지랩스
                사업자등록번호 123-45-67890
                대표번호 1588-0000
                직통 02-000-1111
            """.trimIndent()
            val tCard = System.nanoTime()
            val parsed = CardParser.parseHybrid(card, it)
            val cardMs = (System.nanoTime() - tCard) / 1_000_000.0
            Log.i("CardfolioML", "hybridCard=${"%.1f".format(cardMs)}ms parsed=$parsed")
            assertEquals("정다은", parsed.name)
            assertEquals("오렌지랩스", parsed.company)
            assertEquals("브랜드경험셀", parsed.department)
            assertEquals("프로덕트 오너", parsed.title)
            assertEquals("1588-0000", parsed.phone1)
            assertEquals("02-000-1111", parsed.phone2)
        }
    }
}
