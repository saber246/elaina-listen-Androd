package com.elainalisten.data

import android.content.Context

internal const val defaultRecommendationLimit = 10
internal val recommendationLimits = 1..20

internal class RecommendationPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("recommendations", Context.MODE_PRIVATE)

    var batchLimit: Int
        get() = preferences.getInt("batch_limit", defaultRecommendationLimit).coerceIn(recommendationLimits)
        set(value) {
            preferences.edit().putInt("batch_limit", value.coerceIn(recommendationLimits)).apply()
        }
}