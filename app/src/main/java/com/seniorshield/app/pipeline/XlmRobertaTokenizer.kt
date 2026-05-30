package com.seniorshield.app.pipeline

import android.content.Context
import android.util.JsonReader
import android.util.Log
import java.io.InputStreamReader
import java.text.Normalizer

/**
 * Pure-Kotlin XLM-RoBERTa / SentencePiece **Unigram** tokenizer, loaded from a
 * HuggingFace `tokenizer.json`. No native library, so it runs identically on the
 * x86_64 emulator and arm64 devices (unlike the Rust/JNI tokenizers).
 *
 * It reproduces multilingual-e5-small's tokenization closely:
 *   normalize (NFKC ~ the model's precompiled charsmap, collapse spaces)
 *   -> Metaspace (space -> "▁", add leading "▁")
 *   -> Viterbi best-path Unigram segmentation
 *   -> wrap with <s> ... </s>
 *
 * The one approximation is the normalizer: XLM-R uses a precompiled charsmap we
 * approximate with Unicode NFKC. For Latin/Devanagari scam text this is close
 * enough for semantic matching (validated end-to-end against the sample audio).
 */
class XlmRobertaTokenizer private constructor(
    private val pieceToId: HashMap<String, Int>,
    private val scores: FloatArray,
    private val unkId: Int,
    private val bosId: Int,
    private val eosId: Int,
    private val maxPieceLen: Int,
    private val unkScore: Double,
) {

    data class Encoding(val inputIds: LongArray, val attentionMask: LongArray)

    /** Tokenize [text] into model input ids (with <s>/</s>) and an all-ones mask. */
    fun encode(text: String): Encoding {
        val pieces = viterbi(metaspace(normalize(text)))
        val ids = LongArray(pieces.size + 2)
        ids[0] = bosId.toLong()
        for (i in pieces.indices) ids[i + 1] = pieces[i].toLong()
        ids[ids.size - 1] = eosId.toLong()
        val mask = LongArray(ids.size) { 1L }
        return Encoding(ids, mask)
    }

    private fun normalize(text: String): String {
        var t = Normalizer.normalize(text, Normalizer.Form.NFKC)
        t = MULTISPACE.replace(t, " ")
        return t.trim()
    }

    private fun metaspace(norm: String): String =
        if (norm.isEmpty()) METASPACE.toString()
        else METASPACE + norm.replace(' ', METASPACE)

    /** Standard Unigram Viterbi: maximize the sum of piece log-probs over [s]. */
    private fun viterbi(s: String): IntArray {
        val n = s.length
        if (n == 0) return IntArray(0)
        val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val backStart = IntArray(n + 1) { -1 }
        val backId = IntArray(n + 1) { -1 }
        best[0] = 0.0
        for (end in 1..n) {
            val minStart = if (end - maxPieceLen > 0) end - maxPieceLen else 0
            for (start in minStart until end) {
                if (best[start] == Double.NEGATIVE_INFINITY) continue
                val id = pieceToId[s.substring(start, end)] ?: continue
                val sc = best[start] + scores[id]
                if (sc > best[end]) {
                    best[end] = sc; backStart[end] = start; backId[end] = id
                }
            }
            // Unknown single-char fallback so every position stays reachable.
            val prev = end - 1
            if (best[prev] != Double.NEGATIVE_INFINITY) {
                val sc = best[prev] + unkScore
                if (sc > best[end]) {
                    best[end] = sc; backStart[end] = prev; backId[end] = unkId
                }
            }
        }
        val rev = ArrayList<Int>()
        var pos = n
        while (pos > 0) {
            rev.add(backId[pos])
            pos = backStart[pos]
        }
        rev.reverse()
        return rev.toIntArray()
    }

    companion object {
        private const val TAG = "Pipeline.Tokenizer"
        private const val METASPACE = '▁' // "▁"
        private val MULTISPACE = Regex(" {2,}")

        /** Stream-parse only `model.vocab` / `model.unk_id` from the 17 MB tokenizer.json. */
        fun fromAsset(context: Context, assetPath: String): XlmRobertaTokenizer {
            var unkId = 3
            val pieceToId = HashMap<String, Int>(260_000)
            val scoreList = ArrayList<Float>(260_000)

            context.assets.open(assetPath).use { ins ->
                JsonReader(InputStreamReader(ins, Charsets.UTF_8)).use { reader ->
                    reader.beginObject()
                    while (reader.hasNext()) {
                        if (reader.nextName() == "model") {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "unk_id" -> unkId = reader.nextInt()
                                    "vocab" -> {
                                        reader.beginArray()
                                        var id = 0
                                        while (reader.hasNext()) {
                                            reader.beginArray()
                                            val piece = reader.nextString()
                                            val score = reader.nextDouble().toFloat()
                                            reader.endArray()
                                            pieceToId[piece] = id
                                            scoreList.add(score)
                                            id++
                                        }
                                        reader.endArray()
                                    }
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject()
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endObject()
                }
            }

            val scores = FloatArray(scoreList.size) { scoreList[it] }
            var maxLen = 1
            var minScore = Float.MAX_VALUE
            for ((p, _) in pieceToId) if (p.length > maxLen) maxLen = p.length
            for (sc in scores) if (sc < minScore) minScore = sc
            val maxPieceLen = maxLen.coerceAtMost(32)
            val unkScore = minScore.toDouble() - 10.0
            val bos = pieceToId["<s>"] ?: 0
            val eos = pieceToId["</s>"] ?: 2
            Log.i(TAG, "loaded vocab=${scores.size} maxPieceLen=$maxPieceLen unkId=$unkId")
            return XlmRobertaTokenizer(pieceToId, scores, unkId, bos, eos, maxPieceLen, unkScore)
        }
    }
}
