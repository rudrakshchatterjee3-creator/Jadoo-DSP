package com.jadoo.amp.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jadoo.amp.audio.EqBands
import com.jadoo.amp.audio.FineEqBands
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.eqPresetDataStore by preferencesDataStore(name = "eq_preset_preferences")

/**
 * A saved Graphic EQ curve: 15 gains (Standard) or 27 (Advanced, FineEqBands).
 * The screen converts between the two when a preset is loaded in the other mode.
 */
data class SavedEqPreset(
    val name: String,
    val gains: FloatArray
) {
    val isAdvanced: Boolean get() = gains.size == FineEqBands.count

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as SavedEqPreset
        if (name != other.name) return false
        return gains.contentEquals(other.gains)
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + gains.contentHashCode()
        return result
    }
}

class EqPresetPreferences(private val context: Context) {
    private object Keys {
        val savedPresets = stringPreferencesKey("saved_presets")
    }

    val presets: Flow<List<SavedEqPreset>> = context.eqPresetDataStore.data.map { preferences ->
        decodePresets(preferences[Keys.savedPresets].orEmpty())
    }

    suspend fun deletePreset(name: String) {
        context.eqPresetDataStore.edit { preferences ->
            val currentPresets = decodePresets(preferences[Keys.savedPresets].orEmpty())
            val nextPresets = currentPresets.filterNot { it.name.equals(name, ignoreCase = true) }
            preferences[Keys.savedPresets] = encodePresets(nextPresets)
        }
    }

    suspend fun savePreset(name: String, gains: FloatArray) {
        val cleanName = name.trim().ifEmpty { "Custom Preset" }
        context.eqPresetDataStore.edit { preferences ->
            val currentPresets = decodePresets(preferences[Keys.savedPresets].orEmpty())
            val nextPresets = currentPresets
                .filterNot { it.name.equals(cleanName, ignoreCase = true) }
                .plus(
                    SavedEqPreset(
                        name = cleanName,
                        gains = FloatArray(presetBandCount(gains.size)) { index ->
                            gains.getOrNull(index)?.coerceIn(-15f, 15f) ?: 0f
                        }
                    )
                )
            preferences[Keys.savedPresets] = encodePresets(nextPresets)
        }
    }

    private fun encodePresets(presets: List<SavedEqPreset>): String {
        val root = JSONArray()
        presets.forEach { preset ->
            val gains = JSONArray()
            preset.gains.forEach { gain ->
                gains.put(gain.toDouble())
            }
            root.put(
                JSONObject()
                    .put("name", preset.name)
                    .put("gains", gains)
            )
        }
        return root.toString()
    }

    private fun decodePresets(raw: String): List<SavedEqPreset> {
        if (raw.isBlank()) return emptyList()

        return runCatching {
            val root = JSONArray(raw)
            List(root.length()) { presetIndex ->
                val item = root.getJSONObject(presetIndex)
                val gains = item.getJSONArray("gains")
                SavedEqPreset(
                    name = item.getString("name"),
                    gains = FloatArray(presetBandCount(gains.length())) { index ->
                        gains.optDouble(index, 0.0).toFloat().coerceIn(-15f, 15f)
                    }
                )
            }
        }.getOrDefault(emptyList())
    }
}

/** 27 for an Advanced curve, otherwise the 15 Standard bands. */
internal fun presetBandCount(size: Int): Int =
    if (size == FineEqBands.count) FineEqBands.count else EqBands.count
