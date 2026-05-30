package com.seniorshield.app.pipeline

import android.util.Log
import com.seniorshield.app.data.ScamPhrase
import org.ahocorasick.trie.Trie

class ScamDetector(private val phrases: List<ScamPhrase>) {

    // Tier 1: phrase-level Aho-Corasick
    private val phraseTrie: Trie = run {
        val builder = Trie.builder().ignoreCase()
        phrases.forEach { p ->
            val trigger = p.trigger.trim().lowercase()
            if (trigger.isNotBlank()) builder.addKeyword(trigger)
        }
        builder.build()
    }

    // Tier 2: keyword-level Aho-Corasick + reverse index
    private val keywordToPhraseIndices: Map<String, List<Int>>
    private val keywordTrie: Trie

    init {
        val map = mutableMapOf<String, MutableList<Int>>()
        phrases.forEachIndexed { idx, p ->
            p.keywords.forEach { kw ->
                val k = kw.trim().lowercase()
                if (k.isNotBlank()) {
                    map.getOrPut(k) { mutableListOf() }.add(idx)
                }
            }
        }
        keywordToPhraseIndices = map
        keywordTrie = Trie.builder().ignoreCase().apply {
            map.keys.forEach { addKeyword(it) }
        }.build()
    }

    data class Verdict(
        val level: String,             // CRITICAL / HIGH / MEDIUM / SAFE
        val type: String,              // SCAM_DETECTED / SUSPICIOUS / NO_SCAM
        val cluster: String?,
        val category: String?,
        val matchedPhrase: String?,
        val confidence: String,
        val keywordsFound: List<String>,
        val totalKeywordHits: Int,
    )

    /**
     * Detect scam in a transliterated Hinglish transcript.
     * MVP: Tiers 1 + 2 only (Tier 3 E5 added in iteration 2).
     */
    fun detect(hinglishTranscript: String): Verdict {
        val verdict = runDetection(hinglishTranscript)
        Log.i(
            TAG,
            "verdict: level=${verdict.level} type=${verdict.type} " +
                "confidence=${verdict.confidence} category=${verdict.category} " +
                "matched=\"${verdict.matchedPhrase}\" " +
                "keywords=${verdict.keywordsFound} hits=${verdict.totalKeywordHits} " +
                "| input=\"$hinglishTranscript\""
        )
        return verdict
    }

    private fun runDetection(hinglishTranscript: String): Verdict {
        val text = hinglishTranscript.lowercase()

        // === Tier 1: literal phrase match ===
        val phraseHits = phraseTrie.parseText(text)
        if (phraseHits.isNotEmpty()) {
            val matchedText = phraseHits.first().keyword
            val matchedPhrase = phrases.firstOrNull {
                it.trigger.lowercase() == matchedText
            } ?: phrases.first()
            return Verdict(
                level = matchedPhrase.severity,
                type = "SCAM_DETECTED",
                cluster = matchedPhrase.cluster,
                category = matchedPhrase.category,
                matchedPhrase = matchedPhrase.trigger,
                confidence = "exact_phrase_match",
                keywordsFound = emptyList(),
                totalKeywordHits = 0,
            )
        }

        // === Tier 2: keyword match with phrase indexing ===
        val keywordEmissions = keywordTrie.parseText(text)
        val matchedKeywords = keywordEmissions.map { it.keyword }.distinct()

        if (matchedKeywords.size >= 2) {
            // Find phrases that share these keywords
            val phraseCounts = mutableMapOf<Int, Int>()
            matchedKeywords.forEach { kw ->
                keywordToPhraseIndices[kw]?.forEach { idx ->
                    phraseCounts[idx] = (phraseCounts[idx] ?: 0) + 1
                }
            }
            val topPhraseIdx = phraseCounts.maxByOrNull { it.value }?.key
            val topPhrase = topPhraseIdx?.let { phrases[it] }

            return Verdict(
                level = topPhrase?.severity ?: "MEDIUM",
                type = "SUSPICIOUS",
                cluster = topPhrase?.cluster,
                category = topPhrase?.category,
                matchedPhrase = topPhrase?.trigger,
                confidence = "keyword_pattern",
                keywordsFound = matchedKeywords,
                totalKeywordHits = keywordEmissions.size,
            )
        }

        // No hits
        return Verdict(
            level = "SAFE",
            type = "NO_SCAM",
            cluster = null,
            category = null,
            matchedPhrase = null,
            confidence = "none",
            keywordsFound = matchedKeywords,
            totalKeywordHits = keywordEmissions.size,
        )
    }

    companion object { private const val TAG = "Pipeline.Detector" }
}