package com.jadoo.amp.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.parametricPresetDataStore by preferencesDataStore(name = "parametric_preset_preferences")

/**
 * A saved Parametric EQ bank: [bands] in [com.jadoo.amp.audio.PeqBandCodec]
 * form (the same text the session saves), and the preamp it was saved with.
 */
data class ParametricPreset(
    val name: String,
    val preampDb: Float,
    val bands: String
)

/**
 * Named Parametric EQ presets, kept apart from the graphic-EQ gain presets.
 * Saving a name that already exists replaces that preset.
 */
class ParametricPresetPreferences(private val context: Context) {
    private object Keys {
        val savedPresets = stringPreferencesKey("saved_presets")
    }

    val presets: Flow<List<ParametricPreset>> = context.parametricPresetDataStore.data.map { preferences ->
        decodeParametricPresets(preferences[Keys.savedPresets].orEmpty())
    }

    suspend fun savePreset(name: String, preampDb: Float, bands: String) {
        val cleanName = name.trim().take(MAX_NAME).ifEmpty { DEFAULT_NAME }
        context.parametricPresetDataStore.edit { preferences ->
            val current = decodeParametricPresets(preferences[Keys.savedPresets].orEmpty())
            val next = current
                .filterNot { it.name.equals(cleanName, ignoreCase = true) }
                .plus(ParametricPreset(cleanName, preampDb.coerceIn(-12f, 12f), bands))
            preferences[Keys.savedPresets] = encodeParametricPresets(next)
        }
    }

    suspend fun deletePreset(name: String) {
        context.parametricPresetDataStore.edit { preferences ->
            val current = decodeParametricPresets(preferences[Keys.savedPresets].orEmpty())
            preferences[Keys.savedPresets] =
                encodeParametricPresets(current.filterNot { it.name.equals(name, ignoreCase = true) })
        }
    }

    companion object {
        const val MAX_NAME = 40
        const val DEFAULT_NAME = "Custom preset"
    }
}

internal fun encodeParametricPresets(presets: List<ParametricPreset>): String {
    val root = JSONArray()
    presets.forEach { preset ->
        root.put(
            JSONObject()
                .put("name", preset.name)
                .put("preamp", preset.preampDb.toDouble())
                .put("bands", preset.bands)
        )
    }
    return root.toString()
}

/** Unreadable or missing data decodes to no presets rather than failing the screen. */
internal fun decodeParametricPresets(raw: String): List<ParametricPreset> {
    if (raw.isBlank()) return emptyList()
    return runCatching {
        val root = JSONArray(raw)
        List(root.length()) { index ->
            val item = root.getJSONObject(index)
            ParametricPreset(
                name = item.getString("name"),
                preampDb = item.optDouble("preamp", 0.0).toFloat(),
                bands = item.getString("bands")
            )
        }
    }.getOrDefault(emptyList())
}
