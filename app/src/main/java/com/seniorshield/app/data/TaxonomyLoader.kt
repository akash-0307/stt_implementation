package com.seniorshield.app.data

import android.content.Context
import kotlinx.serialization.json.Json

object TaxonomyLoader {

    private val jsonParser = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun load(context: Context): ScamTaxonomy {
        val jsonString = context.assets.open("scam_taxonomy_flat.json")
            .bufferedReader()
            .use { it.readText() }
        return jsonParser.decodeFromString<ScamTaxonomy>(jsonString)
    }
}
