package com.seniorshield.app.audio

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class VoskSpeechRecognizer(private val context: Context) {

    private var model: Model? = null
    private var speechService: SpeechService? = null

    init { LibVosk.setLogLevel(LogLevel.WARNINGS) }

    suspend fun initialize() = withContext(Dispatchers.IO) {
        if (model != null) return@withContext
        suspendCancellableCoroutine { cont ->
            StorageService.unpack(
                context,
                "vosk-model-hi-0.22",
                "model",
                { unpackedModel ->
                    model = unpackedModel
                    Log.i(TAG, "Vosk model loaded")
                    if (cont.isActive) cont.resume(Unit)
                },
                { error ->
                    Log.e(TAG, "Vosk model load failed: $error")
                    if (cont.isActive) cont.resume(Unit)
                }
            )
        }
    }

    fun isReady(): Boolean = model != null

    fun startListening(onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (String) -> Unit) {
        val activeModel = model ?: run {
            onError("Vosk model not initialized")
            return
        }

        try {
            val recognizer = Recognizer(activeModel, 16000.0f)
            speechService = SpeechService(recognizer, 16000.0f)
            speechService?.startListening(object : RecognitionListener {
                override fun onPartialResult(hypothesis: String) {
                    extractText(hypothesis, "partial")?.let {
                        Log.d(TAG, "ASR partial: $it")
                        onPartial(it)
                    }
                }
                override fun onResult(hypothesis: String) {
                    extractText(hypothesis, "text")?.let {
                        Log.i(TAG, "ASR final: $it")
                        onFinal(it)
                    }
                }
                override fun onFinalResult(hypothesis: String) {
                    extractText(hypothesis, "text")?.let {
                        Log.i(TAG, "ASR final: $it")
                        onFinal(it)
                    }
                }
                override fun onError(exception: Exception) {
                    onError(exception.message ?: "Unknown Vosk error")
                }
                override fun onTimeout() { /* allow continuous */ }
            })
        } catch (e: Exception) {
            onError("Failed to start listening: ${e.message}")
        }
    }

    /**
     * Offline-recognize a WAV file (16 kHz mono PCM) using the same model as the live path.
     * Returns the concatenated Devanagari transcript. Runs on IO; safe to call from a coroutine.
     */
    suspend fun recognizeFile(file: java.io.File): String = withContext(Dispatchers.IO) {
        val activeModel = model ?: run {
            Log.e(TAG, "recognizeFile called before model loaded")
            return@withContext ""
        }
        val recognizer = Recognizer(activeModel, 16000.0f)
        val transcript = StringBuilder()
        try {
            file.inputStream().buffered().use { input ->
                skipToWavData(input)
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    if (recognizer.acceptWaveForm(buffer, n)) {
                        extractText(recognizer.result, "text")?.let { transcript.append(it).append(' ') }
                    }
                }
            }
            extractText(recognizer.finalResult, "text")?.let { transcript.append(it) }
        } catch (e: Exception) {
            Log.e(TAG, "recognizeFile failed for ${file.absolutePath}", e)
        } finally {
            recognizer.close()
        }
        transcript.toString().trim()
    }

    /**
     * Advance [input] past the WAV header to the start of PCM samples by locating the
     * "data" sub-chunk. Falls back to the standard 44-byte header if not found.
     */
    private fun skipToWavData(input: java.io.BufferedInputStream) {
        val header = ByteArray(256)
        input.mark(header.size)
        val read = input.read(header)
        var dataOffset = -1
        var i = 12 // skip "RIFF"<size>"WAVE"
        while (i + 8 <= read) {
            // chunk id (4 bytes) + little-endian chunk size (4 bytes)
            val size = (header[i + 4].toInt() and 0xFF) or
                ((header[i + 5].toInt() and 0xFF) shl 8) or
                ((header[i + 6].toInt() and 0xFF) shl 16) or
                ((header[i + 7].toInt() and 0xFF) shl 24)
            if (header[i] == 'd'.code.toByte() && header[i + 1] == 'a'.code.toByte() &&
                header[i + 2] == 't'.code.toByte() && header[i + 3] == 'a'.code.toByte()
            ) {
                dataOffset = i + 8
                break
            }
            i += 8 + size
        }
        input.reset()
        input.skip((if (dataOffset >= 0) dataOffset else 44).toLong())
    }

    /** Close only the model, freeing native memory. Call [initialize] to reload. */
    fun releaseModel() {
        model?.close(); model = null
    }

    fun stopListening() {
        speechService?.stop()
        speechService?.shutdown()
        speechService = null
    }

    fun release() {
        stopListening()
        model?.close()
        model = null
    }

    private fun extractText(hypothesisJson: String, key: String): String? {
        return try {
            val text = JSONObject(hypothesisJson).optString(key, "")
            text.trim().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "Error extracting text from hypothesis", e)
            null
        }
    }

    companion object { private const val TAG = "VoskRecognizer" }
}