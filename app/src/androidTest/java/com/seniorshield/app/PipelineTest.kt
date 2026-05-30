package com.seniorshield.app

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seniorshield.app.data.TaxonomyLoader
import com.seniorshield.app.pipeline.HinglishTransliterator
import com.seniorshield.app.pipeline.ScamDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PipelineTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val taxonomy = TaxonomyLoader.load(ctx)
    private val detector = ScamDetector(taxonomy.phrases)

    private fun log(msg: String) = Log.i("PipelineTest", msg)

    /** The detection logic itself: feeding an exact trigger must flag it. */
    @Test
    fun exactTriggerIsDetected() {
        val sample = taxonomy.phrases.first { it.trigger.split(" ").size >= 4 }
        log("Tier1 trigger='${sample.trigger}' severity=${sample.severity}")
        val v = detector.detect(sample.trigger)
        log("Tier1 verdict level=${v.level} type=${v.type} conf=${v.confidence} matched='${v.matchedPhrase}'")
        assertEquals("SCAM_DETECTED", v.type)
        assertEquals(sample.severity, v.level)
    }

    /** Transliterator sanity: loanwords + ICU romanization. */
    @Test
    fun transliterationWorks() {
        val cases = listOf(
            "ओटीपी" to "OTP",
            "बैंक अकाउंट" to "bank account",
            "आधार कार्ड" to "Aadhaar card",
        )
        for ((dev, expectContains) in cases) {
            val out = HinglishTransliterator.toHinglish(dev)
            log("Translit '$dev' -> '$out' (expect contains '$expectContains')")
        }
        assertEquals("OTP", HinglishTransliterator.toHinglish("ओटीपी"))
    }

    /**
     * The real-world question: does a spoken Hindi scam utterance (Devanagari, as Vosk
     * emits it) actually get flagged after going through the real transliterator?
     * This does NOT assert — it reports what the pipeline does end to end so we can see
     * whether ICU romanization aligns with the hand-romanized taxonomy triggers.
     */
    @Test
    fun endToEndOnSpokenUtterances() {
        val utterances = listOf(
            "आपका बैंक अकाउंट ब्लॉक हो जाएगा",
            "ओटीपी शेयर करो वरना अकाउंट बंद हो जाएगा",
            "आपके आधार कार्ड पर केस दर्ज हुआ है",
            "कस्टम्स ने आपका पार्सल पकड़ा है",
            "आप केबीसी लॉटरी जीते हैं प्राइज क्लेम करो",
            "मैं आज मार्केट जा रहा हूँ सब्ज़ी लेने",   // benign control
        )
        var flagged = 0
        for (u in utterances) {
            val hing = HinglishTransliterator.toHinglish(u)
            val v = detector.detect(hing)
            if (v.type != "NO_SCAM") flagged++
            log("E2E dev='$u'")
            log("    hinglish='$hing'")
            log("    verdict level=${v.level} type=${v.type} conf=${v.confidence} kw=${v.keywordsFound} matched='${v.matchedPhrase}'")
        }
        log("E2E summary: $flagged/${utterances.size} utterances flagged as non-SAFE")
        assertTrue("taxonomy loaded", taxonomy.phrases.size > 100)
    }
}
