package com.seniorshield.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.seniorshield.app.audio.VoskSpeechRecognizer
import com.seniorshield.app.data.ScamPhrase
import com.seniorshield.app.data.TaxonomyLoader
import com.seniorshield.app.pipeline.E5Embedder
import com.seniorshield.app.pipeline.EmbeddingMatcher
import com.seniorshield.app.pipeline.HinglishTransliterator
import com.seniorshield.app.pipeline.ScamDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var vosk: VoskSpeechRecognizer

    // Compose-observable so the UI recomposes when the detector finishes building,
    // and reachable from the debug file-processing receiver.
    private val detectorState = mutableStateOf<ScamDetector?>(null)

    // Tier 3 semantic matcher — available for the live path once warmup completes.
    // On 2 GB devices the warmup may be skipped (OOM); the PROCESS_FILE path uses
    // lazy one-shot E5 loading instead (see processAudioFile).
    private val matcherState = mutableStateOf<EmbeddingMatcher?>(null)

    // Shared across processAudioFile calls so EmbeddingMatcher can be constructed there.
    @Volatile private var taxonomyPhrases: List<ScamPhrase> = emptyList()

    // Debug-only: process an audio file through the same pipeline as the live mic.
    //   adb shell am broadcast -a com.seniorshield.PROCESS_FILE --es path <file>
    // `path` may be absolute, or a bare filename resolved against the app's
    // external files dir (getExternalFilesDir).
    private val processFileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val arg = intent.getStringExtra("path")
            if (arg.isNullOrBlank()) {
                Log.w(FILE_TAG, "PROCESS_FILE received with no 'path' extra")
                return
            }
            val file = if (arg.startsWith("/")) java.io.File(arg)
                       else java.io.File(getExternalFilesDir(null), arg)
            lifecycleScope.launch(Dispatchers.Default) { processAudioFile(file) }
        }
    }

    private val requestAudioPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* result handled in UI */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        vosk = VoskSpeechRecognizer(this)
        // Ensure the external files dir exists so files can be pushed there.
        getExternalFilesDir(null)

        // Start loading Vosk model in background
        lifecycleScope.launch { vosk.initialize() }

        // Build the Tiers 1-2 detector off the main thread. The Tier 3 matcher
        // loads its vectors from the bundled asset (no on-device embedding warmup).
        lifecycleScope.launch(Dispatchers.Default) {
            val taxonomy = TaxonomyLoader.load(this@MainActivity)
            taxonomyPhrases = taxonomy.phrases
            detectorState.value = ScamDetector(taxonomy.phrases)

            // Load the pre-computed taxonomy vectors (1 MB from asset) — fast, no OOM risk.
            val matcher = EmbeddingMatcher(this@MainActivity, E5Embedder(this@MainActivity), taxonomy.phrases)
            runCatching { matcher.warmup() }
                .onSuccess { matcherState.value = matcher; Log.i(FILE_TAG, "Tier 3 matcher ready") }
                .onFailure { Log.w(FILE_TAG, "Tier 3 vector load failed; live path uses Tiers 1-2 only", it) }
        }

        ContextCompat.registerReceiver(
            this,
            processFileReceiver,
            IntentFilter("com.seniorshield.PROCESS_FILE"),
            ContextCompat.RECEIVER_EXPORTED,
        )

        setContent {
            MaterialTheme {
                SeniorShieldScreen(
                    vosk = vosk,
                    detector = detectorState.value,
                    embeddingMatcher = matcherState.value,
                    onRequestPermission = { requestAudioPermission.launch(Manifest.permission.RECORD_AUDIO) },
                    hasPermission = ::hasAudioPermission,
                )
            }
        }
    }

    /** Offline-recognize [file], then run Tiers 1-3 through the full pipeline. */
    private suspend fun processAudioFile(file: java.io.File) {
        val det = detectorState.value ?: run { Log.w(FILE_TAG, "detector not ready"); return }
        if (!file.exists()) { Log.w(FILE_TAG, "file not found: ${file.absolutePath}"); return }

        Log.i(FILE_TAG, "processing file: ${file.absolutePath} (${file.length()} bytes)")
        val devanagari = vosk.recognizeFile(file)
        Log.i(FILE_TAG, "ASR file result: \"$devanagari\"")
        val hinglish = HinglishTransliterator.toHinglish(devanagari)

        // Use already-warmed live matcher if available; otherwise lazy-load E5 for this file.
        val matcher: EmbeddingMatcher? = matcherState.value ?: run {
            val phrases = taxonomyPhrases
            if (phrases.isEmpty()) return@run null
            // Release Vosk model (~200 MB) to make room for E5 (~200 MB), run match, restore Vosk.
            Log.i(FILE_TAG, "live matcher not ready — lazy E5 for this file")
            vosk.releaseModel()
            val emb = E5Embedder(this)
            try {
                emb.init()
                EmbeddingMatcher(this, emb, phrases).also { it.warmup() }
            } catch (e: Exception) {
                Log.e(FILE_TAG, "lazy E5 init failed", e)
                emb.close()
                null
            }.also {
                emb.close()
                vosk.initialize()   // reload Vosk for subsequent use
            }
        }

        val verdict = classify(det, matcher, hinglish)
        Log.i(
            FILE_TAG,
            "final verdict: level=${verdict.level} type=${verdict.type} " +
                "confidence=${verdict.confidence} category=${verdict.category} " +
                "matched=\"${verdict.matchedPhrase}\""
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(processFileReceiver) }
        vosk.release()
    }

    companion object { const val FILE_TAG = "Pipeline.File" }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Full pipeline classification: cheap literal Tiers 1-2 first, then fall back to
 * the Tier 3 semantic matcher when they return SAFE and it is ready.
 */
suspend fun classify(
    detector: ScamDetector,
    matcher: EmbeddingMatcher?,
    hinglish: String,
): ScamDetector.Verdict {
    val base = detector.detect(hinglish)
    if (base.level != "SAFE") return base
    val tier3 = matcher?.takeIf { it.isReady() }?.match(hinglish)
    return tier3 ?: base
}

@Composable
fun SeniorShieldScreen(
    vosk: VoskSpeechRecognizer,
    detector: ScamDetector?,
    embeddingMatcher: EmbeddingMatcher?,
    onRequestPermission: () -> Unit,
    hasPermission: () -> Boolean,
) {
    val scope = rememberCoroutineScope()
    var isListening by remember { mutableStateOf(false) }
    var voskReady by remember { mutableStateOf(false) }
    var devanagariTranscript by remember { mutableStateOf("") }
    var hinglishTranscript by remember { mutableStateOf("") }
    var verdict by remember { mutableStateOf<ScamDetector.Verdict?>(null) }
    var status by remember { mutableStateOf("Loading model and rules...") }

    // Poll for Vosk readiness
    LaunchedEffect(Unit) {
        while (!vosk.isReady()) {
            kotlinx.coroutines.delay(500)
        }
        voskReady = true
    }

    // Surface combined readiness in the status line
    val ready = voskReady && detector != null
    LaunchedEffect(ready) {
        if (ready) status = "Ready. Tap the mic to start."
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF5F5F5))
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "SeniorShield",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 32.dp, bottom = 8.dp)
        )
        Text(
            "Scam Detection MVP",
            fontSize = 14.sp,
            color = Color.Gray,
            modifier = Modifier.padding(bottom = 24.dp)
        )

        Text(status, fontSize = 14.sp, modifier = Modifier.padding(bottom = 24.dp))

        Button(
            enabled = ready,
            onClick = {
                val activeDetector = detector ?: return@Button
                if (!hasPermission()) {
                    onRequestPermission()
                    return@Button
                }
                if (isListening) {
                    vosk.stopListening()
                    isListening = false
                    status = "Analyzing..."

                    // Final pass on stop: Tiers 1-2 then Tier 3 semantic fallback.
                    if (hinglishTranscript.isNotBlank()) {
                        scope.launch {
                            verdict = classify(activeDetector, embeddingMatcher, hinglishTranscript)
                            status = "Tap mic to listen again."
                        }
                    } else {
                        status = "Tap mic to listen again."
                    }
                } else {
                    devanagariTranscript = ""
                    hinglishTranscript = ""
                    verdict = null
                    isListening = true
                    status = "Listening... speak now."

                    vosk.startListening(
                        onPartial = { /* could show interim */ },
                        onFinal = { text ->
                            devanagariTranscript = "$devanagariTranscript $text".trim()
                            hinglishTranscript = HinglishTransliterator.toHinglish(devanagariTranscript)
                            // Run detection continuously on the growing transcript
                            verdict = activeDetector.detect(hinglishTranscript)
                        },
                        onError = { err ->
                            status = "Error: $err"
                            isListening = false
                        }
                    )
                }
            },
            modifier = Modifier
                .size(180.dp)
                .padding(8.dp),
            shape = RoundedCornerShape(90.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isListening) Color(0xFFD32F2F) else Color(0xFF1976D2)
            )
        ) {
            Text(
                if (isListening) "STOP" else "TAP\nTO SPEAK",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        if (hinglishTranscript.isNotBlank()) {
            TranscriptCard("Hinglish Transcript", hinglishTranscript)
            Spacer(modifier = Modifier.height(8.dp))
            TranscriptCard("Devanagari (debug)", devanagariTranscript)
        }

        verdict?.let { VerdictCard(it) }
    }
}

@Composable
fun TranscriptCard(title: String, content: String) {
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.height(4.dp))
            Text(content, fontSize = 14.sp)
        }
    }
}

@Composable
fun VerdictCard(verdict: ScamDetector.Verdict) {
    val (bg, label) = when (verdict.level) {
        "CRITICAL" -> Color(0xFFD32F2F) to "🚨 CRITICAL"
        "HIGH" -> Color(0xFFFF9800) to "⚠️ HIGH RISK"
        "MEDIUM" -> Color(0xFFFFC107) to "⚠️ CAUTION"
        else -> Color(0xFF388E3C) to "✓ SAFE"
    }

    Spacer(Modifier.height(16.dp))
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = bg)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Spacer(Modifier.height(8.dp))
            verdict.cluster?.let {
                Text("Cluster: $it", color = Color.White, fontSize = 14.sp)
            }
            verdict.category?.let {
                Text("Category: $it", color = Color.White, fontSize = 14.sp)
            }
            verdict.matchedPhrase?.let {
                Spacer(Modifier.height(4.dp))
                Text("Closest match:", color = Color.White, fontSize = 12.sp)
                Text("\"$it\"", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            if (verdict.keywordsFound.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Keywords detected: ${verdict.keywordsFound.joinToString(", ")}",
                    color = Color.White,
                    fontSize = 11.sp
                )
            }
            Text(
                "Confidence: ${verdict.confidence}",
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}