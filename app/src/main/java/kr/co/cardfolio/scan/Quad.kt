package kr.co.cardfolio.scan

import kotlin.math.hypot
import kotlin.math.roundToInt

data class Corner(val x: Float, val y: Float)
data class Quad(val points: List<Corner>) {
    operator fun get(index: Int) = points[index]
    // Normalized clockwise corners in screen coordinates, starting at the top left.
    val valid: Boolean get() = points.size == 4 && points.all { it.x in 0f..1f && it.y in 0f..1f } &&
        points.indices.all { i ->
            val a = get(i)
            val b = get((i + 1) % 4)
            val c = get((i + 2) % 4)
            // A small minimum cross product rejects folded, collapsed and near-collinear shapes.
            (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x) > .007f
        }

    fun move(index: Int, x: Float, y: Float): Quad {
        val next = points.toMutableList()
        next[index] = Corner(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        return Quad(next).takeIf { it.valid } ?: this
    }

    fun rotate() = Quad(List(4) { i ->
        val old = get((i + 3) % 4)
        Corner(1f - old.y, old.x)
    })

    fun outputSize(width: Int, height: Int): Pair<Int, Int> {
        require(valid && width > 0 && height > 0)
        fun distance(a: Corner, b: Corner) = hypot((a.x - b.x) * width, (a.y - b.y) * height)
        val w = maxOf(distance(get(0), get(1)), distance(get(3), get(2)))
        val h = maxOf(distance(get(0), get(3)), distance(get(1), get(2)))
        val scale = minOf(1f, 2400f / maxOf(w, h))
        return (w * scale).roundToInt().coerceAtLeast(1) to (h * scale).roundToInt().coerceAtLeast(1)
    }
    companion object {
        val full = Quad(listOf(Corner(0f, 0f), Corner(1f, 0f), Corner(1f, 1f), Corner(0f, 1f)))
    }
}
