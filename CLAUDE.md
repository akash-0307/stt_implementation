    r# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

**SeniorShield** is an Android app (package `com.seniorshield.app`) that detects phone scams targeting Hindi-speaking seniors in real time. It transcribes spoken Hindi via on-device Vosk STT, transliterates Devanagari to Hinglish (romanized Hindi), then runs the transcript through a keyword/phrase matching pipeline against a scam taxonomy.

- **minSdk 29** (Android 10) — required by `android.icu.text.Transliterator` (`@RequiresApi(Q)`)
- **compileSdk / targetSdk 34**, Java 17, Kotlin

## Build Commands

Build and install via Gradle wrapper (from repo root):

```powershell
# Debug build
.\gradlew assembleDebug

# Install on connected device / emulator
.\gradlew installDebug

# Run unit tests
.\gradlew test

# Run instrumented tests
.\gradlew connectedAndroidTest

# Clean
.\gradlew clean
```

## Architecture

The detection pipeline runs in one direction:

```
Microphone
  → VoskSpeechRecognizer   (audio/VoskSpeechRecognizer.kt)
  → HinglishTransliterator (pipeline/Transliterator.kt)
  → ScamDetector           (pipeline/ScamDetector.kt)
  → Verdict displayed in   (MainActivity.kt — SeniorShieldScreen composable)
```

### Key components

**`VoskSpeechRecognizer`** — wraps the Vosk Android SDK. Model (`vosk-model-hi-0.22`) is unpacked from assets into internal storage on first launch via `StorageService.unpack`. Model load is async; UI polls `isReady()` until ready. Assets must not be compressed — see `noCompress` in `app/build.gradle.kts`.

**`HinglishTransliterator`** — converts Devanagari ASR output to romanized Hinglish. Uses Android ICU `Transliterator` with ID `"Devanagari-Latin; NFD; [:Nonspacing_Mark:] Remove; NFC; Lower"`, with a hand-crafted loanword map applied word-by-word before ICU. This is because Vosk produces Devanagari but the scam taxonomy phrases are written in Hinglish.

**`ScamDetector`** — two-tier Aho-Corasick matching over the transliterated transcript:
- **Tier 1**: exact phrase match against `ScamPhrase.trigger` fields → `confidence = "exact_phrase_match"`
- **Tier 2**: keyword co-occurrence (≥2 keywords from the taxonomy hit) → `confidence = "keyword_pattern"`
- Returns a `Verdict` with `level` (CRITICAL / HIGH / MEDIUM / SAFE), `cluster`, `category`, and `matchedPhrase`.

**`TaxonomyLoader` / `ScamTaxonomy`** — loads `assets/scam_taxonomy_flat.json` at startup. The JSON has 694 phrases across 6 clusters and 20 categories. `ScamPhrase` is a `@Serializable` data class.

**`MainActivity`** — single-activity Compose UI. Owns `VoskSpeechRecognizer` and `ScamDetector` lifecycles. Audio permission is requested via `ActivityResultContracts.RequestPermission`.

## Important Asset Notes

- `assets/vosk-model-hi-0.22/` — the offline Hindi Vosk model (~50 MB). Must not be compressed by the APK packager (configured in `androidResources.noCompress`).
- `assets/scam_taxonomy_flat.json` — the scam phrase database. Edit this file to add/remove/modify scam phrases.

## Dependencies of Note

- `org.vosk:vosk-android` — offline Hindi STT via Kaldi/Vosk
- `net.java.dev.jna:jna` (AAR) — JNA native dispatch required by Vosk; `pickFirsts` in packaging handles duplicate `.so` conflicts
- `org.ahocorasick:ahocorasick` — Aho-Corasick string matching for `ScamDetector`
- `org.jetbrains.kotlinx:kotlinx-serialization-json` — JSON parsing for taxonomy
- `com.google.firebase:firebase-ai` — present in deps but not yet wired into the detection pipeline (planned for Tier 3 embedding-based matching)
