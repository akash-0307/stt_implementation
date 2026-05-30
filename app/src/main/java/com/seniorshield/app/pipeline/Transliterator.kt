package com.seniorshield.app.pipeline

import android.icu.text.Transliterator as IcuTransliterator
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.Q)
object HinglishTransliterator {

    private val icuTransliterator: IcuTransliterator =
        IcuTransliterator.getInstance(
            "Devanagari-Latin; NFD; [:Nonspacing_Mark:] Remove; NFC; Lower"
        )

    // English loanword preservation — Hindi script to original English form
    private val loanwordMap: Map<String, String> = mapOf(
        // Banks
        "एचडीएफसी" to "HDFC", "आईसीआईसीआई" to "ICICI", "आइसीआइसीआइ" to "ICICI",
        "एसबीआई" to "SBI", "एक्सिस" to "Axis", "कोटक" to "Kotak",
        "बैंक" to "bank", "आरबीआई" to "RBI",
        // Banking
        "अकाउंट" to "account", "एकाउंट" to "account",
        "ट्रांजैक्शन" to "transaction", "ट्रांजेक्शन" to "transaction",
        "होल्ड" to "hold", "फ्रीज" to "freeze", "ब्रांच" to "branch",
        "मैनेजर" to "manager", "हेड" to "head", "ऑफिस" to "office",
        // PII / credentials
        "आधार" to "Aadhaar", "पैन" to "PAN", "केवाईसी" to "KYC",
        "ओटीपी" to "OTP", "पिन" to "PIN", "सीवीवी" to "CVV",
        "कार्ड" to "card", "नंबर" to "number", "नम्बर" to "number",
        "पासवर्ड" to "password",
        // Process / verification
        "वेरिफिकेशन" to "verification", "वेरीफाई" to "verify",
        "कन्फर्म" to "confirm", "प्रोसेस" to "process",
        "कंप्लीट" to "complete", "कम्पलीट" to "complete",
        "कोड" to "code", "रजिस्टर्ड" to "registered",
        "रजिस्टर" to "register", "अपडेट" to "update",
        "गाइडलाइंस" to "guidelines", "गाइडलाइन्स" to "guidelines",
        "सिक्योरिटी" to "security", "सिस्टम" to "system",
        "डिपार्टमेंट" to "department",
        // Threats
        "ब्लॉक" to "block", "एक्सपायर" to "expire", "एक्सपाइर" to "expire",
        "सस्पेंशन" to "suspension", "सस्पिशियस" to "suspicious",
        "टेम्परेरी" to "temporary", "परमानेंट" to "permanent",
        "टाइम" to "time", "आउट" to "out", "सेशन" to "session",
        "रिन्यू" to "renew", "एक्सेस" to "access",
        // Law enforcement
        "पुलिस" to "police", "अरेस्ट" to "arrest",
        "कस्टम्स" to "customs", "कस्टम" to "customs",
        "पार्सल" to "parcel", "कंसाइनमेंट" to "consignment", "कन्साइनमेंट" to "consignment",
        "इलीगल" to "illegal", "ऑब्जेक्ट्स" to "objects", "ऑब्जेक्ट" to "object",
        "कंट्राबैंड" to "contraband", "एयरपोर्ट" to "airport",
        "स्टेटमेंट" to "statement", "ऑफिशियल" to "official",
        "एड्रेस" to "address", "इन्वॉल्व" to "involved",
        "मैटर" to "matter", "सीरियस" to "serious",
        "लोकल" to "local", "कोरियर" to "courier",
        // Payment
        "पेटीएम" to "Paytm", "फोनपे" to "PhonePe", "जीपे" to "GPay",
        "यूपीआई" to "UPI", "ट्रांसफर" to "transfer",
        // Lottery
        "केबीसी" to "KBC", "एमेजॉन" to "Amazon",
        "लॉटरी" to "lottery", "विनर" to "winner",
        "प्राइस" to "prize", "प्राइज" to "prize",
        "रिवॉर्ड" to "reward", "क्लेम" to "claim",
        "लकी" to "lucky", "लक्की" to "lucky",
        "ड्रॉ" to "draw", "शॉर्टलिस्ट" to "shortlist",
        "स्पेशल" to "special", "जॉइंट" to "joint",
        "ऑफर" to "offer", "फी" to "fee",
        "पे" to "pay", "जनरेट" to "generate", "जेनरेट" to "generate",
        "फंड" to "fund", "लाइन" to "line",
        // Tech
        "एनीडेस्क" to "AnyDesk", "टीमव्यूअर" to "TeamViewer", "रस्टडेस्क" to "RustDesk",
        // OTP-specific
        "सिक्स" to "six", "डिजिट" to "digit", "शेयर" to "share",
        // Common
        "हेलो" to "hello", "हैलो" to "hello",
        "गुड" to "good", "मॉर्निंग" to "morning",
        "सर" to "sir", "मैम" to "ma'am",
        "हाजी" to "haanji", "हांजी" to "haanji",
        "जी" to "ji", "प्लीज" to "please",
        "चेक" to "check", "चैक" to "check",
        "एक" to "ek", "दिल्ली" to "Delhi",
    )

    fun toHinglish(devanagari: String): String {
        if (devanagari.isBlank()) return ""
        val words = devanagari.trim().split(Regex("\\s+"))
        val result = words.joinToString(" ") { word ->
            loanwordMap[word] ?: icuTransliterator.transliterate(word)
        }
        Log.i(TAG, "transliterate: \"$devanagari\" -> \"$result\"")
        return result
    }

    private const val TAG = "Pipeline.Translit"
}