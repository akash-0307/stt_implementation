package com.seniorshield.app.pipeline

import android.content.Context
import android.util.Log
import com.seniorshield.app.data.ScamPhrase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Tier 3 of the detector: semantic match of a transcript against the scam
 * taxonomy via on-device E5 embeddings. Runs only when Tiers 1-2 (literal
 * keyword/phrase Aho-Corasick) miss — those keywords are abstract concept tags
 * that rarely appear verbatim, so embeddings are what actually catch real speech.
 *
 * The 694 taxonomy vectors are embedded once on first launch and cached to disk;
 * thereafter a match is one query embedding + 694 dot products.
 */
class EmbeddingMatcher(
    private val context: Context,
    private val embedder: E5Embedder,
    private val phrases: List<ScamPhrase>,
    private val threshold: Float = DEFAULT_THRESHOLD,
) {

    @Volatile private var vectors: Array<FloatArray>? = null

    /**
     * Load the pre-computed taxonomy vectors.
     * Tries in order:
     *   1. In-process cache (already loaded this session)
     *   2. Disk cache written by a previous run
     *   3. Bundled asset (assets/e5/taxonomy_vectors.bin) generated offline by
     *      scripts/precompute_taxonomy_vectors.py — this is what ships in the APK.
     * On-device re-embedding is intentionally removed: 694 forward passes on a
     * 2 GB emulator cause OOM.  The offline script ensures the asset is always
     * current.
     */
    suspend fun warmup() = withContext(Dispatchers.IO) {
        if (vectors != null) return@withContext

        // Ensure the ONNX session is ready before any match() call.
        if (!embedder.isReady()) embedder.init()

        // 1. Try filesDir cache (written by a previous session)
        val cacheFile = File(File(context.filesDir, "e5"), "taxonomy_vectors.bin")
        loadBin(cacheFile)?.let {
            vectors = it
            Log.i(TAG, "loaded ${it.size} taxonomy vectors from disk cache")
            return@withContext
        }

        // 2. Load from the bundled asset
        loadBinFromAsset("e5/taxonomy_vectors.bin")?.let {
            vectors = it
            // Copy to disk cache so future loads skip asset decompression
            saveBin(cacheFile, it)
            Log.i(TAG, "loaded ${it.size} taxonomy vectors from bundled asset")
            return@withContext
        }

        Log.w(TAG, "taxonomy_vectors.bin not found in asset or cache — Tier 3 unavailable")
    }

    fun isReady(): Boolean = vectors != null

    /** Best semantic match for [transcript], or null if below [threshold]. */
    suspend fun match(transcript: String): ScamDetector.Verdict? {
        val vecs = vectors ?: return null
        if (transcript.isBlank()) return null
        if (!embedder.isReady()) embedder.init()

        val q = embedder.embed(transcript, isQuery = true)
        var bestIdx = -1
        var best = -1f
        for (i in vecs.indices) {
            val s = dot(q, vecs[i])
            if (s > best) { best = s; bestIdx = i }
        }
        val phrase = phrases.getOrNull(bestIdx)
        Log.i(
            TAG,
            "best cosine=${"%.3f".format(best)} (tau=$threshold) idx=$bestIdx " +
                "category=${phrase?.category} matched=\"${phrase?.trigger}\""
        )
        if (phrase == null || best < threshold) return null
        return ScamDetector.Verdict(
            level = phrase.severity,
            type = "SCAM_DETECTED",
            cluster = phrase.cluster,
            category = phrase.category,
            matchedPhrase = phrase.trigger,
            confidence = "embedding_match",
            keywordsFound = emptyList(),
            totalKeywordHits = 0,
        )
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        val n = minOf(a.size, b.size)
        for (i in 0 until n) s += a[i] * b[i]
        return s
    }

    private fun readBin(din: DataInputStream): Array<FloatArray>? {
        if (din.readInt() != MAGIC) return null
        if (din.readInt() != VERSION) return null
        val count = din.readInt()
        val dim = din.readInt()
        if (count != phrases.size) { Log.w(TAG, "bin phrase count $count != ${phrases.size}"); return null }
        return Array(count) { FloatArray(dim) { din.readFloat() } }
    }

    private fun loadBin(file: File): Array<FloatArray>? {
        if (!file.exists()) return null
        return try { DataInputStream(file.inputStream().buffered()).use { readBin(it) } }
        catch (e: Exception) { Log.w(TAG, "disk cache load failed", e); null }
    }

    private fun loadBinFromAsset(assetPath: String): Array<FloatArray>? {
        return try { context.assets.open(assetPath).use { DataInputStream(it.buffered()).use { din -> readBin(din) } } }
        catch (e: Exception) { Log.w(TAG, "asset load failed: $assetPath", e); null }
    }

    private fun saveBin(file: File, vecs: Array<FloatArray>) {
        try {
            file.parentFile?.mkdirs()
            DataOutputStream(file.outputStream().buffered()).use { dout ->
                dout.writeInt(MAGIC); dout.writeInt(VERSION)
                dout.writeInt(vecs.size); dout.writeInt(if (vecs.isEmpty()) 0 else vecs[0].size)
                for (v in vecs) for (x in v) dout.writeFloat(x)
            }
        } catch (e: Exception) { Log.w(TAG, "disk cache save failed", e) }
    }

    companion object {
        private const val TAG = "Pipeline.Embed"
        private const val DEFAULT_THRESHOLD = 0.82f
        private const val MAGIC = 0x53534531 // "SSE1"
        private const val VERSION = 1 // bump to invalidate cache when model/tokenizer changes
    }
}
