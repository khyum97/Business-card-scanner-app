package kr.co.cardfolio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kr.co.cardfolio.core.CardParser
import kr.co.cardfolio.scan.CardScanner
import kr.co.cardfolio.scan.Quad
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ScannerTest {
    private val paperWidth = 1560
    private val paperHeight = 880

    private fun card(): Bitmap {
        val paper = Bitmap.createBitmap(paperWidth, paperHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(paper)
        canvas.drawColor(Color.WHITE)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 68f
            color = Color.rgb(10, 68, 63)
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText("주식회사 새봄", 90f, 150f, pen)
        pen.textSize = 92f
        canvas.drawText("김서윤", 90f, 340f, pen)
        pen.typeface = Typeface.DEFAULT
        pen.textSize = 58f
        pen.color = Color.BLACK
        canvas.drawText("M  010-1234-5678", 90f, 480f, pen)
        canvas.drawText("T  02-456-7890     F  02-456-7891", 90f, 580f, pen)
        canvas.drawText("hello@example.org", 90f, 680f, pen)
        canvas.drawText("서울특별시 강남구 테헤란로 123", 90f, 780f, pen)
        return paper
    }

    internal fun photograph(points: FloatArray, background: Int): Bitmap {
        val photo = Bitmap.createBitmap(1930, 1380, Bitmap.Config.ARGB_8888)
        val src = floatArrayOf(0f, 0f, 1560f, 0f, 1560f, 880f, 0f, 880f)
        val transform = Matrix().apply { check(setPolyToPoly(src, 0, points, 0, 4)) }
        Canvas(photo).apply {
            drawColor(background)
            drawBitmap(card(), transform, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return photo
    }

    internal fun writeExample(file: File) {
        file.parentFile?.mkdirs()
        val image = photograph(floatArrayOf(280f, 170f, 1780f, 355f, 1660f, 1130f, 125f, 980f),
            Color.rgb(48, 76, 69))
        file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
        image.recycle()
    }

    @Test fun correctsASkewedKoreanCardThenRecognizesItsPrintedText() = runBlocking {
        val points = floatArrayOf(280f, 170f, 1780f, 355f, 1660f, 1130f, 125f, 980f)
        val image = photograph(points, Color.rgb(66, 59, 45))
        val found = requireNotNull(CardScanner.find(image))
        assertNear(points, found)
        val output = CardScanner.warp(image, found)
        assertTrue(output.width > 1300)
        assertTrue(output.width.toDouble() / output.height in 1.55..2.1)
        val text = CardScanner.recognize(output)
        val fields = CardParser.parse(text)
        assertEquals(text, "김서윤", fields.name)
        assertEquals(text, "01012345678", fields.phone1.filter(Char::isDigit))
        assertEquals(text, "hello@example.org", fields.email)
        assertEquals(text, "024567891", fields.fax.filter(Char::isDigit))
    }

    @Test fun detectsAPaleCardEdgeOnALightTabletop() {
        val points = floatArrayOf(160f, 310f, 1640f, 110f, 1780f, 977f, 288f, 1220f)
        assertNear(points, requireNotNull(CardScanner.find(photograph(points, Color.rgb(227, 223, 218)))))
    }

    @Test fun aBlankImageDoesNotClaimItFoundACard() {
        val blank = Bitmap.createBitmap(760, 420, Bitmap.Config.ARGB_8888)
        blank.eraseColor(Color.LTGRAY)
        assertNull(CardScanner.find(blank))
    }

    @Test fun orientAndRecognizeTurnsSidewaysAndUpsideDownCardsLandscape() = runBlocking {
        for (deg in listOf(90f, 180f, 270f)) {
            val rotated = CardScanner.rotate(card(), deg)
            val (oriented, text) = CardScanner.orientAndRecognize(rotated)
            assertTrue("deg=$deg width=${oriented.width} height=${oriented.height}", oriented.width > oriented.height)
            val fields = CardParser.parse(text)
            assertEquals("deg=$deg text=$text", "김서윤", fields.name)
            assertEquals("deg=$deg text=$text", "01012345678", fields.phone1.filter(Char::isDigit))
            assertEquals("deg=$deg text=$text", "hello@example.org", fields.email)
        }
    }

    @Test fun separatesTwoColumnLayoutWithoutMixingText() = runBlocking {
        val paper = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(paper)
        canvas.drawColor(Color.WHITE)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        // Left column: company + product noise + ISO cert
        pen.color = Color.rgb(18, 60, 88)
        pen.typeface = Typeface.DEFAULT_BOLD
        pen.textSize = 54f
        canvas.drawText("(주)예시기업", 70f, 180f, pen)
        pen.color = Color.rgb(70, 70, 70)
        pen.typeface = Typeface.DEFAULT
        pen.textSize = 36f
        canvas.drawText("Special Bolt & Fittings", 70f, 340f, pen)
        canvas.drawText("ISO 9001 & 14001", 70f, 430f, pen)
        // Right column: name, dept/title, tel, fax, email, 2-line address
        pen.color = Color.BLACK
        pen.typeface = Typeface.DEFAULT_BOLD
        pen.textSize = 72f
        canvas.drawText("이상우", 780f, 180f, pen)
        pen.typeface = Typeface.DEFAULT
        pen.textSize = 40f
        canvas.drawText("생산부 / 부장", 780f, 265f, pen)
        pen.textSize = 38f
        canvas.drawText("T  052-000-2222", 780f, 375f, pen)
        canvas.drawText("F  052-000-2223", 780f, 445f, pen)
        canvas.drawText("E-mail sw@example.co.kr", 780f, 520f, pen)
        canvas.drawText("울산광역시 울주군 예시로 25", 780f, 625f, pen)
        canvas.drawText("예시빌딩 2동 3층", 780f, 690f, pen)

        val scan = CardScanner.orientAndRecognizeWithLayout(paper)
        val parsed = CardParser.parse(scan.text)
        android.util.Log.i("CardfolioOCR", "2col cols=${scan.layout.columnCount} large=${scan.layout.largeTextHints}\n${scan.text}")
        assertTrue("Expected 2 columns, got ${scan.layout.columnCount}: ${scan.text}", scan.layout.columnCount >= 2)
        assertEquals(scan.text, "(주)예시기업", parsed.company)
        assertEquals(scan.text, "이상우", parsed.name)
        assertEquals(scan.text, "생산부", parsed.department)
        assertEquals(scan.text, "부장", parsed.title)
        assertEquals(scan.text, "0520002222", parsed.phone1.filter(Char::isDigit))
        assertEquals(scan.text, "0520002223", parsed.fax.filter(Char::isDigit))
        assertEquals(scan.text, "sw@example.co.kr", parsed.email)
        assertTrue("Address should keep continuation: ${parsed.address}",
            parsed.address.contains("예시로 25") && parsed.address.contains("예시빌딩"))
        if (scan.bitmap !== paper) scan.bitmap.recycle()
        paper.recycle()
    }

    @Test fun readsDarkCardWithWhiteTextViaAutoInvertPass() = runBlocking {
        val paper = Bitmap.createBitmap(1560, 880, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(paper)
        canvas.drawColor(Color.rgb(24, 34, 48))
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(235, 240, 245) }
        pen.typeface = Typeface.DEFAULT_BOLD
        pen.textSize = 62f
        canvas.drawText("주식회사 밤하늘", 95f, 165f, pen)
        pen.textSize = 86f
        canvas.drawText("한지민", 95f, 345f, pen)
        pen.typeface = Typeface.DEFAULT
        pen.textSize = 48f
        canvas.drawText("M 010-2222-3333", 95f, 495f, pen)
        canvas.drawText("jm@example.co.kr", 95f, 595f, pen)
        canvas.drawText("서울특별시 마포구 양화로 45", 95f, 695f, pen)

        val scan = CardScanner.orientAndRecognizeWithLayout(paper)
        val parsed = CardParser.parse(scan.text)
        android.util.Log.i("CardfolioOCR", "darkCard:\n${scan.text}")
        assertEquals(scan.text, "한지민", parsed.name)
        assertEquals(scan.text, "01022223333", parsed.phone1.filter(Char::isDigit))
        assertEquals(scan.text, "jm@example.co.kr", parsed.email)
        if (scan.bitmap !== paper) scan.bitmap.recycle()
        paper.recycle()
    }

    @Test fun readsShadowedLowContrastCardViaClahePass() = runBlocking {
        val paper = Bitmap.createBitmap(1560, 880, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(paper)
        val grad = android.graphics.LinearGradient(
            0f, 0f, 1560f, 880f,
            Color.rgb(245, 245, 242), Color.rgb(88, 92, 96),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, 1560f, 880f, Paint().apply { shader = grad })
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(55, 58, 62) }
        pen.typeface = Typeface.DEFAULT_BOLD
        pen.textSize = 84f
        canvas.drawText("박도윤", 95f, 250f, pen)
        pen.typeface = Typeface.DEFAULT
        pen.textSize = 50f
        canvas.drawText("M 010-7777-8888", 95f, 430f, pen)
        canvas.drawText("T 02-999-0000", 95f, 520f, pen)
        canvas.drawText("dy@example.net", 95f, 610f, pen)

        val scan = CardScanner.orientAndRecognizeWithLayout(paper)
        val parsed = CardParser.parse(scan.text)
        android.util.Log.i("CardfolioOCR", "shadowCard:\n${scan.text}")
        assertEquals(scan.text, "박도윤", parsed.name)
        assertEquals(scan.text, "01077778888", parsed.phone1.filter(Char::isDigit))
        assertEquals(scan.text, "dy@example.net", parsed.email)
        if (scan.bitmap !== paper) scan.bitmap.recycle()
        paper.recycle()
    }

    private fun assertNear(expected: FloatArray, quad: Quad) {
        assertTrue(quad.valid)
        for (i in 0..3) {
            assertEquals(expected[2 * i], quad[i].x * 1930, 24f)
            assertEquals(expected[2 * i + 1], quad[i].y * 1380, 24f)
        }
    }
}
