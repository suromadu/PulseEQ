package com.pulseeq.player

import android.content.Context

data class EqState(
    val enabled: Boolean = true,
    val presetName: String = "Flat",
    val bandLevelsPercent: IntArray = intArrayOf(50, 50, 50, 50, 50),
    val bassBoost: Int = 0,     // 0..100
    val virtualizer: Int = 0,   // 0..100
    val loudness: Int = 0,      // 0..100 (mapped to 0..10 dB)
    val shuffle: Boolean = false,
    val repeatMode: Int = 0     // 0 = Off, 1 = All, 2 = One
)

object EqPreferences {
    private const val PREF_NAME = "pulseeq_prefs"
    private const val KEY_ENABLED = "eq_enabled"
    private const val KEY_PRESET = "eq_preset"
    private const val KEY_BANDS = "eq_bands"
    private const val KEY_BASS = "eq_bass"
    private const val KEY_VIRT = "eq_virt"
    private const val KEY_LOUDNESS = "eq_loudness"
    private const val KEY_SHUFFLE = "shuffle"
    private const val KEY_REPEAT = "repeat_mode"

    val PRESETS: List<Pair<String, IntArray>> = listOf(
        "Flat" to intArrayOf(50, 50, 50, 50, 50),
        "Bass Boost" to intArrayOf(82, 68, 50, 48, 52),
        "Pop" to intArrayOf(44, 60, 68, 58, 46),
        "Rock" to intArrayOf(72, 56, 44, 62, 74),
        "Jazz" to intArrayOf(62, 54, 48, 60, 68),
        "Klasik" to intArrayOf(66, 56, 46, 58, 66),
        "Vokal" to intArrayOf(40, 48, 74, 68, 50),
        "Dangdut" to intArrayOf(78, 66, 54, 62, 64)
    )

    fun load(context: Context): EqState {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val rawBands = sp.getString(KEY_BANDS, "50,50,50,50,50") ?: "50,50,50,50,50"
        val parsed = rawBands.split(",").mapNotNull { it.trim().toIntOrNull()?.coerceIn(0, 100) }
        val bands = if (parsed.isNotEmpty()) parsed.toIntArray() else intArrayOf(50, 50, 50, 50, 50)
        return EqState(
            enabled = sp.getBoolean(KEY_ENABLED, true),
            presetName = sp.getString(KEY_PRESET, "Flat") ?: "Flat",
            bandLevelsPercent = bands,
            bassBoost = sp.getInt(KEY_BASS, 0).coerceIn(0, 100),
            virtualizer = sp.getInt(KEY_VIRT, 0).coerceIn(0, 100),
            loudness = sp.getInt(KEY_LOUDNESS, 0).coerceIn(0, 100),
            shuffle = sp.getBoolean(KEY_SHUFFLE, false),
            repeatMode = sp.getInt(KEY_REPEAT, 0).coerceIn(0, 2)
        )
    }

    fun save(context: Context, state: EqState) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putBoolean(KEY_ENABLED, state.enabled)
            .putString(KEY_PRESET, state.presetName)
            .putString(KEY_BANDS, state.bandLevelsPercent.joinToString(","))
            .putInt(KEY_BASS, state.bassBoost.coerceIn(0, 100))
            .putInt(KEY_VIRT, state.virtualizer.coerceIn(0, 100))
            .putInt(KEY_LOUDNESS, state.loudness.coerceIn(0, 100))
            .putBoolean(KEY_SHUFFLE, state.shuffle)
            .putInt(KEY_REPEAT, state.repeatMode.coerceIn(0, 2))
            .apply()
    }
}
