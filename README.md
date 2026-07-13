# SeniorShield

An Android app that detects phone scams targeting Hindi-speaking seniors in real time. All processing runs fully on-device — no internet connection required.

## How it works

Spoken Hindi is transcribed via on-device Vosk STT, transliterated from Devanagari to romanized Hinglish, then matched against a scam taxonomy through a three-tier detection pipeline:

```
Microphone
  → VoskSpeechRecognizer    (Devanagari transcript)
  → HinglishTransliterator  (romanized Hinglish)
  → ScamDetector            (Tier 1 → Tier 2 → Tier 3)
  → Verdict (CRITICAL / HIGH / MEDIUM / SAFE)
```

### Detection tiers

| Tier | Method | Confidence tag |
|------|--------|---------------|
| 1 | Exact phrase match via Aho-Corasick | `exact_phrase_match` |
| 2 | Keyword co-occurrence (≥ 2 keywords from the same taxonomy entry) | `keyword_pattern` |
| 3 | Semantic similarity via on-device E5 embeddings (ONNX) | `embedding_match` |

Tier 3 is the fallback that catches natural speech variations not covered by literal keyword lists.

## Requirements

- Android 10 (API 29) or higher
- ~150 MB storage (Vosk Hindi model ~50 MB + E5 ONNX model)
- Microphone permission

## Build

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

## Project structure

```
app/src/main/
├── java/com/seniorshield/app/
│   ├── MainActivity.kt               # Single-activity Compose UI
│   ├── audio/
│   │   └── VoskSpeechRecognizer.kt   # Vosk STT wrapper
│   ├── pipeline/
│   │   ├── Transliterator.kt         # Devanagari → Hinglish
│   │   ├── ScamDetector.kt           # Tier 1 + Tier 2 matching
│   │   ├── EmbeddingMatcher.kt       # Tier 3 semantic matching
│   │   ├── E5Embedder.kt             # ONNX E5 model runner
│   │   └── XlmRobertaTokenizer.kt    # Tokenizer for E5
│   └── data/
│       ├── ScamTaxonomy.kt           # Data classes
│       └── TaxonomyLoader.kt         # Loads scam_taxonomy_flat.json
└── assets/
    ├── vosk-model-hi-0.22/           # Offline Hindi STT model (~50 MB)
    ├── scam_taxonomy_flat.json       # 694 phrases, 6 clusters, 20 categories
    └── e5/
        └── taxonomy_vectors.bin      # Pre-computed taxonomy embeddings
```

## Scam taxonomy

`assets/scam_taxonomy_flat.json` is the phrase database — edit it to add, remove, or modify scam patterns. The file contains 694 phrases across 6 clusters and 20 categories, each with:

- `trigger` — the canonical Hinglish phrase
- `keywords` — individual terms used for Tier 2 matching
- `severity` — `CRITICAL`, `HIGH`, or `MEDIUM`
- `cluster` / `category` — taxonomy classification

After editing the taxonomy, re-run the offline embedding precomputation script to keep Tier 3 in sync:

```bash
python scripts/precompute_taxonomy_vectors.py
```

## Key dependencies

| Library | Purpose |
|---------|---------|
| `org.vosk:vosk-android` | Offline Hindi speech-to-text |
| `com.microsoft.onnxruntime:onnxruntime-android` | On-device E5 embedding inference |
| `org.ahocorasick:ahocorasick` | Fast multi-pattern string matching |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | Taxonomy JSON parsing |
| `net.java.dev.jna:jna` | JNA native dispatch for Vosk |
| Jetpack Compose + Material 3 | UI |
