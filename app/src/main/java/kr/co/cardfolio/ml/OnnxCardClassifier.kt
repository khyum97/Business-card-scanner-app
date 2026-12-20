package kr.co.cardfolio.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import kr.co.cardfolio.core.FragmentClassifier
import kr.co.cardfolio.core.FragmentPrediction
import kr.co.cardfolio.core.HybridMerger
import org.json.JSONArray
import java.io.File
import java.nio.LongBuffer
import kotlin.math.exp

/**
 * Offline INT8 ONNX classifier backed by `multilingual-e5-small` in app assets.
 * Lazily copies `model.onnx` into `noBackupFilesDir` once (so ORT memory-maps it
 * cleanly without holding 113 MB on Java heap) and falls back cleanly if missing.
 */
class OnnxCardClassifier(context: Context) : FragmentClassifier {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    private var env: OrtEnvironment? = null

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var tokenizer: SentencePieceTokenizer? = null

    @Volatile
    private var labels: List<String> = emptyList()

    @Volatile
    private var availability: Boolean? = null

    fun isAvailable(): Boolean {
        availability?.let { return it }
        synchronized(lock) {
            availability?.let { return it }
            val present = runCatching {
                val files = appContext.assets.list(ASSET_DIR).orEmpty().toSet()
                MODEL_FILE in files && VOCAB_FILE in files && LABELS_FILE in files
            }.getOrDefault(false)
            availability = present
            return present
        }
    }

    private fun ensureLoaded(): Boolean {
        if (session != null && tokenizer != null) return true
        if (!isAvailable()) return false
        synchronized(lock) {
            if (session != null && tokenizer != null) return true
            return try {
                val loadedLabels = appContext.assets.open("$ASSET_DIR/$LABELS_FILE").bufferedReader(Charsets.UTF_8).use {
                    val arr = JSONArray(it.readText())
                    List(arr.length()) { idx -> arr.getString(idx) }
                }
                val loadedTok = appContext.assets.open("$ASSET_DIR/$VOCAB_FILE").use {
                    SentencePieceTokenizer.load(it)
                }
                val modelFile = materializeModelFile()
                val ortEnv = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setIntraOpNumThreads(2)
                }
                val ortSession = ortEnv.createSession(modelFile.absolutePath, opts)
                labels = loadedLabels
                tokenizer = loadedTok
                env = ortEnv
                session = ortSession
                true
            } catch (_: Exception) {
                availability = false
                false
            }
        }
    }

    private fun materializeModelFile(): File {
        val dir = File(appContext.noBackupFilesDir, "ml")
        if (!dir.isDirectory && !dir.mkdirs()) error("Failed to create ML dir")
        val target = File(dir, MODEL_FILE)
        val expectedSize = appContext.assets.openFd("$ASSET_DIR/$MODEL_FILE").use { it.length }
        if (target.isFile && target.length() == expectedSize) return target
        val tmp = File(dir, "$MODEL_FILE.tmp")
        appContext.assets.open("$ASSET_DIR/$MODEL_FILE").use { input ->
            tmp.outputStream().buffered(64 * 1024).use { output ->
                input.copyTo(output)
            }
        }
        if (target.exists()) target.delete()
        check(tmp.renameTo(target)) { "Failed to finalize ONNX model file" }
        return target
    }

    override fun classifyBatch(texts: List<String>): List<FragmentPrediction> {
        if (texts.isEmpty()) return emptyList()
        if (!ensureLoaded()) error("On-device ML model is unavailable")
        val ortEnv = env ?: error("ORT env missing")
        val ortSession = session ?: error("ORT session missing")
        val tok = tokenizer ?: error("Tokenizer missing")
        val classLabels = labels

        val encoded = texts.map { tok.encode(it, SentencePieceTokenizer.DEFAULT_MAX_LEN) }
        val batchSize = encoded.size
        val seqLen = encoded.maxOf { it.size }
        val inputIds = LongArray(batchSize * seqLen) { SentencePieceTokenizer.PAD_ID.toLong() }
        val attentionMask = LongArray(batchSize * seqLen) { 0L }

        for (b in 0 until batchSize) {
            val row = encoded[b]
            val offset = b * seqLen
            for (t in row.indices) {
                inputIds[offset + t] = row[t].toLong()
                attentionMask[offset + t] = 1L
            }
        }

        val shape = longArrayOf(batchSize.toLong(), seqLen.toLong())
        OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(inputIds), shape).use { idsTensor ->
            OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(attentionMask), shape).use { maskTensor ->
                ortSession.run(
                    mapOf("input_ids" to idsTensor, "attention_mask" to maskTensor)
                ).use { result ->
                    @Suppress("UNCHECKED_CAST")
                    val logitsBatch = result[0].value as Array<FloatArray>
                    return List(batchSize) { b ->
                        val logits = logitsBatch[b]
                        val maxLogit = logits.maxOrNull() ?: 0f
                        var sum = 0.0
                        var bestIdx = 0
                        var bestVal = Float.NEGATIVE_INFINITY
                        val exps = DoubleArray(logits.size)
                        for (c in logits.indices) {
                            val e = exp((logits[c] - maxLogit).toDouble())
                            exps[c] = e
                            sum += e
                            if (logits[c] > bestVal) {
                                bestVal = logits[c]
                                bestIdx = c
                            }
                        }
                        val prob = if (sum > 0.0) (exps[bestIdx] / sum).toFloat() else 0f
                        FragmentPrediction(
                            label = classLabels.getOrElse(bestIdx) { HybridMerger.LABEL_IGNORE },
                            confidence = prob,
                        )
                    }
                }
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
            tokenizer = null
            env = null
        }
    }

    private companion object {
        const val ASSET_DIR = "ml"
        const val MODEL_FILE = "model.onnx"
        const val VOCAB_FILE = "e5_unigram.bin"
        const val LABELS_FILE = "labels.json"
    }
}
