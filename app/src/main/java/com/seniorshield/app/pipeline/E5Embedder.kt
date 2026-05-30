package com.seniorshield.app.pipeline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.LongBuffer

/**
 * On-device sentence embeddings using multilingual-e5-small (int8 ONNX) via
 * ONNX Runtime. Produces a 384-dim L2-normalized vector, so cosine similarity is
 * a plain dot product.
 *
 * E5 requires task prefixes: "query: " for the thing you're searching with
 * (the transcript) and "passage: " for the corpus (the taxonomy phrases).
 */
class E5Embedder(private val context: Context) {

    private var session: OrtSession? = null
    private var tokenizer: XlmRobertaTokenizer? = null

    /** Stage the bundled model out of assets and open an inference session. */
    suspend fun init() = withContext(Dispatchers.IO) {
        if (session != null) return@withContext
        val modelFile = stageAsset("e5/model_quantized.onnx", "model_quantized.onnx")
        val tok = XlmRobertaTokenizer.fromAsset(context, "e5/tokenizer.json")
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        }
        session = env.createSession(modelFile.absolutePath, opts)
        tokenizer = tok
        Log.i(TAG, "E5 ONNX session ready (${modelFile.length()} bytes)")
    }

    fun isReady(): Boolean = session != null && tokenizer != null

    /** Embed [text] into a 384-dim unit vector. [isQuery] picks the E5 prefix. */
    suspend fun embed(text: String, isQuery: Boolean): FloatArray = withContext(Dispatchers.Default) {
        val sess = session ?: error("E5Embedder not initialized")
        val tok = tokenizer ?: error("E5Embedder not initialized")
        val env = OrtEnvironment.getEnvironment()

        val prefixed = (if (isQuery) "query: " else "passage: ") + text.lowercase()
        val enc = tok.encode(prefixed)
        val shape = longArrayOf(1, enc.inputIds.size.toLong())

        val ids = OnnxTensor.createTensor(env, LongBuffer.wrap(enc.inputIds), shape)
        val mask = OnnxTensor.createTensor(env, LongBuffer.wrap(enc.attentionMask), shape)
        val types = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(enc.inputIds.size)), shape)
        val inputs = mapOf(
            "input_ids" to ids,
            "attention_mask" to mask,
            "token_type_ids" to types,
        )
        try {
            sess.run(inputs).use { result ->
                val value = (result.get(0) as OnnxValue).value
                @Suppress("UNCHECKED_CAST")
                val hidden = value as Array<Array<FloatArray>> // [1][seq][384]
                meanPoolL2(hidden[0], enc.attentionMask)
            }
        } finally {
            ids.close(); mask.close(); types.close()
        }
    }

    /** Mean-pool token vectors over the attention mask, then L2-normalize. */
    private fun meanPoolL2(tokens: Array<FloatArray>, mask: LongArray): FloatArray {
        val dim = if (tokens.isNotEmpty()) tokens[0].size else 384
        val sum = FloatArray(dim)
        var count = 0f
        for (i in tokens.indices) {
            if (i < mask.size && mask[i] == 0L) continue
            val t = tokens[i]
            for (d in 0 until dim) sum[d] += t[d]
            count += 1f
        }
        if (count == 0f) count = 1f
        var norm = 0.0
        for (d in 0 until dim) {
            sum[d] /= count
            norm += sum[d].toDouble() * sum[d]
        }
        val inv = if (norm > 0.0) (1.0 / Math.sqrt(norm)).toFloat() else 0f
        for (d in 0 until dim) sum[d] *= inv
        return sum
    }

    private fun stageAsset(assetPath: String, outName: String): File {
        val dir = File(context.filesDir, "e5").apply { mkdirs() }
        val out = File(dir, outName)
        if (out.exists() && out.length() > 0) return out
        context.assets.open(assetPath).use { input ->
            out.outputStream().use { output -> input.copyTo(output, 1 shl 16) }
        }
        return out
    }

    /** Release the ONNX session and tokenizer, freeing ~200 MB. Re-init before next use. */
    fun close() {
        session?.close(); session = null; tokenizer = null
    }

    companion object { private const val TAG = "Pipeline.Embed" }
}
