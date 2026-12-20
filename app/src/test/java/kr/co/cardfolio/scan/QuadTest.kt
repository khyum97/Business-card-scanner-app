package kr.co.cardfolio.scan

import org.junit.Assert.*
import org.junit.Test

class QuadTest {
    private val square = Quad.full
    private val skew = Quad(listOf(
        Corner(.15f, .17f), Corner(.92f, .25f), Corner(.84f, .90f), Corner(.04f, .78f)
    ))

    @Test fun noCrossingOrCollapsedRectangles() {
        assertTrue(square.valid)
        assertTrue(skew.valid)
        assertFalse(Quad(listOf(skew[1], skew[0], skew[2], skew[3])).valid)
        assertFalse(Quad(List(4) { Corner(.5f, .5f) }).valid)
        assertFalse(Quad(List(4) { Corner(Float.NaN, 0f) }).valid)
        assertEquals(skew, skew.move(0, .9f, .91f))
        assertEquals(Corner(0f, 0f), skew.move(0, -1f, -1f)[0])
    }

    @Test fun rotationKeepsTheCorrectStartingCorner() {
        val rotated = skew.rotate()
        assertEquals(1f - skew[3].y, rotated[0].x, .0001f)
        assertEquals(skew[3].x, rotated[0].y, .0001f)
        val back = rotated.rotate().rotate().rotate()
        (0..3).forEach { i ->
            assertEquals(skew[i].x, back[i].x, .0001f)
            assertEquals(skew[i].y, back[i].y, .0001f)
        }
    }

    @Test fun projectionLimitsSizeAndPreservesOrientation() {
        assertEquals(1800 to 1000, square.outputSize(1800, 1000))
        assertEquals(900 to 1800, square.outputSize(900, 1800))
        val (w, h) = skew.outputSize(4500, 3200)
        assertTrue(w in 1600..2400)
        assertTrue(w > h && h > 1000)
    }
}
