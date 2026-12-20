package kr.co.cardfolio.ml

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import kotlin.math.min

/**
 * Zero-dependency pure-Kotlin SentencePiece Unigram tokenizer matching
 * `intfloat/multilingual-e5-small` (`XLMRobertaTokenizerFast`).
 *
 * Pipeline verified against HuggingFace `AutoTokenizer`:
 *   1. NFKC normalization (`java.text.Normalizer`)
 *   2. WhitespaceSplit
 *   3. Metaspace('▁', prepend_scheme='always') -> prepend '▁' to each word
 *   4. Unigram Viterbi max log-probability segmentation (unk_id = 3, no byte fallback)
 *   5. TemplateProcessing: `<s>` (0) + tokens (truncated to maxLen-2) + `</s>` (2)
 */
class SentencePieceTokenizer private constructor(
    private val unkId: Int,
    private val root: Node,
    private val maxPieceChars: Int,
) {
    private class Node {
        var id: Int = -1
        var score: Float = 0f
        var keys: CharArray? = null
        var children: Array<Node>? = null

        fun find(c: Char): Node? {
            val ks = keys ?: return null
            // Binary search keeps memory tiny across 250k Unigram entries.
            var lo = 0
            var hi = ks.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val mc = ks[mid]
                when {
                    mc < c -> lo = mid + 1
                    mc > c -> hi = mid - 1
                    else -> return children!![mid]
                }
            }
            return null
        }

        fun getOrPut(c: Char): Node {
            val ks = keys
            if (ks == null) {
                val child = Node()
                keys = charArrayOf(c)
                children = arrayOf(child)
                return child
            }
            var lo = 0
            var hi = ks.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val mc = ks[mid]
                when {
                    mc < c -> lo = mid + 1
                    mc > c -> hi = mid - 1
                    else -> return children!![mid]
                }
            }
            val insertAt = lo
            val child = Node()
            val newKeys = CharArray(ks.size + 1)
            val newChildren = Array(ks.size + 1) { Node() }
            ks.copyInto(newKeys, 0, 0, insertAt)
            newKeys[insertAt] = c
            ks.copyInto(newKeys, insertAt + 1, insertAt, ks.size)
            val cs = children!!
            System.arraycopy(cs, 0, newChildren, 0, insertAt)
            newChildren[insertAt] = child
            System.arraycopy(cs, insertAt, newChildren, insertAt + 1, cs.size - insertAt)
            keys = newKeys
            children = newChildren
            return child
        }
    }

    fun encode(text: String, maxLen: Int = DEFAULT_MAX_LEN): IntArray {
        require(maxLen >= 2)
        val out = ArrayList<Int>(min(maxLen, 32))
        out.add(BOS_ID)

        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val limit = maxLen - 2
        val words = splitWhitespace(normalized)
        for (word in words) {
            if (out.size - 1 >= limit) break
            val piece = "$METASPACE$word"
            val subIds = encodeUnigram(piece)
            for (id in subIds) {
                if (out.size - 1 >= limit) break
                out.add(id)
            }
        }
        out.add(EOS_ID)
        return out.toIntArray()
    }

    private fun splitWhitespace(s: String): List<String> {
        val result = ArrayList<String>()
        var i = 0
        val n = s.length
        while (i < n) {
            while (i < n && isTokenizerWhitespace(s[i])) i++
            if (i >= n) break
            val start = i
            while (i < n && !isTokenizerWhitespace(s[i])) i++
            result.add(s.substring(start, i))
        }
        return result
    }

    private fun isTokenizerWhitespace(c: Char): Boolean =
        c.isWhitespace() || c == '\u00A0' || c == '\u200B' || c == '\uFEFF'

    /** Standard SentencePiece Viterbi DP choosing highest cumulative log-prob path. */
    private fun encodeUnigram(word: String): List<Int> {
        val n = word.length
        if (n == 0) return emptyList()
        val bestScore = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val bestId = IntArray(n + 1) { unkId }
        val bestPrev = IntArray(n + 1) { 0 }
        bestScore[0] = 0.0

        val unkPenalty = -20.0
        for (i in 0 until n) {
            val base = bestScore[i]
            if (base == Double.NEGATIVE_INFINITY) continue

            // Always allow a single codepoint fallback to <unk> if no 1-char piece matches.
            val cpLen = Character.charCount(word.codePointAt(i))
            var matchedExactChar = false

            var node: Node? = root
            val endLimit = min(n, i + maxPieceChars)
            for (j in i until endLimit) {
                node = node?.find(word[j]) ?: break
                val id = node.id
                if (id >= 0 && id != BOS_ID && id != PAD_ID && id != EOS_ID && id != unkId) {
                    val next = j + 1
                    val candidate = base + node.score
                    if (next == i + cpLen) matchedExactChar = true
                    if (candidate > bestScore[next]) {
                        bestScore[next] = candidate
                        bestId[next] = id
                        bestPrev[next] = i
                    }
                }
            }
            if (!matchedExactChar) {
                val next = i + cpLen
                val candidate = base + unkPenalty
                if (candidate > bestScore[next]) {
                    bestScore[next] = candidate
                    bestId[next] = unkId
                    bestPrev[next] = i
                }
            }
        }

        // Backtrack and merge consecutive <unk> spans just like SentencePiece.
        val rev = ArrayList<Int>()
        var pos = n
        while (pos > 0) {
            val id = bestId[pos]
            if (id != unkId || rev.isEmpty() || rev.last() != unkId) {
                rev.add(id)
            }
            pos = bestPrev[pos]
        }
        rev.reverse()
        return rev
    }

    companion object {
        const val BOS_ID = 0
        const val PAD_ID = 1
        const val EOS_ID = 2
        const val DEFAULT_MAX_LEN = 64
        private const val METASPACE = '\u2581'
        private val MAGIC = byteArrayOf('E'.code.toByte(), '5'.code.toByte(), 'U'.code.toByte(), 'V'.code.toByte())

        fun load(input: InputStream): SentencePieceTokenizer {
            DataInputStream(BufferedInputStream(input, 64 * 1024)).use { stream ->
                val header = ByteArray(16)
                stream.readFully(header)
                for (i in 0 until 4) {
                    require(header[i] == MAGIC[i]) { "Invalid e5_unigram.bin magic" }
                }
                val meta = ByteBuffer.wrap(header, 4, 12).order(ByteOrder.LITTLE_ENDIAN)
                val version = meta.int
                require(version == 1) { "Unsupported e5_unigram.bin version: $version" }
                val unkId = meta.int
                val count = meta.int
                require(count in 1..500_000) { "Invalid vocab count: $count" }

                val root = Node()
                var maxPieceChars = 1
                val shortBuf = ByteArray(2)
                val scoreBuf = ByteArray(4)
                var textBuf = ByteArray(64)

                for (id in 0 until count) {
                    stream.readFully(shortBuf)
                    val len = (shortBuf[0].toInt() and 0xFF) or ((shortBuf[1].toInt() and 0xFF) shl 8)
                    if (len > textBuf.size) textBuf = ByteArray(len)
                    stream.readFully(textBuf, 0, len)
                    stream.readFully(scoreBuf)
                    val score = ByteBuffer.wrap(scoreBuf).order(ByteOrder.LITTLE_ENDIAN).float
                    // Skip special tokens inside the Unigram trie (they are injected structurally).
                    if (id <= 3 || id == count - 1) continue
                    val piece = String(textBuf, 0, len, Charsets.UTF_8)
                    if (piece.isEmpty()) continue
                    if (piece.length > maxPieceChars) maxPieceChars = piece.length
                    var node = root
                    for (c in piece) {
                        node = node.getOrPut(c)
                    }
                    node.id = id
                    node.score = score
                }
                return SentencePieceTokenizer(unkId, root, maxPieceChars)
            }
        }
    }
}
