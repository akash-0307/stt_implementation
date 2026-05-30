package com.seniorshield.app.data

import kotlinx.serialization.Serializable

@Serializable
data class ScamPhrase(
    val id: String,
    val cluster: String,
    val category: String,
    val trigger: String,
    val keywords: List<String> = emptyList(),
    val severity: String,
)

@Serializable
data class TaxonomySummary(
    val total_phrases: Int,
    val total_clusters: Int,
    val total_categories: Int,
)

@Serializable
data class ScamTaxonomy(
    val schema_version: String,
    val description: String = "",
    val summary: TaxonomySummary,
    val phrases: List<ScamPhrase>,
)