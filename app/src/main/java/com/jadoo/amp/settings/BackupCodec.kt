package com.jadoo.amp.settings

import org.json.JSONArray
import org.json.JSONObject

/**
 * Serializes a backup into a single JSON document, and back. Used by the
 * Settings dialog's Export/Import buttons so a user can back up or move
 * their tuning across installs and phones as one file.
 *
 * Format 2 holds everything: the active profile ([SessionState], also all
 * an older app reads), every saved Graphic EQ and Parametric EQ preset,
 * every stored setting of every output device ([FullBackup], "allSettings")
 * and the app language. Format 1 files (active profile and Graphic EQ
 * presets only) still import.
 */
object BackupCodec {
    private const val FORMAT_VERSION = 2

    fun encode(
        state: SessionState,
        presets: List<SavedEqPreset>,
        parametricPresets: List<ParametricPreset> = emptyList(),
        allSettings: JSONObject? = null,
        language: String? = null
    ): String {
        val root = JSONObject()
        root.put("formatVersion", FORMAT_VERSION)

        val s = JSONObject()
        s.put("masterEnabled", state.masterEnabled)
        s.put("preGain", state.preGain)
        s.put("postGain", state.postGain)
        s.put("hiResEnabled", state.hiResEnabled)
        s.put("dbfbMode", state.dbfbMode)
        s.put("hdrEnabled", state.hdrEnabled)
        s.put("hdrMode", state.hdrMode)
        s.put("surroundMode", state.surroundMode)
        s.put("bandGains", JSONArray().apply { state.bandGains.forEach { put(it.toDouble()) } })
        s.put("analogBassEnabled", state.analogBassEnabled)
        s.put("analogBassDrive", state.analogBassDrive)
        s.put("analogBassWarmth", state.analogBassWarmth)
        s.put("analogBassDrift", state.analogBassDrift)
        s.put("analogBassPultecBoost", state.analogBassPultecBoost)
        s.put("analogBassPultecCut", state.analogBassPultecCut)
        s.put("analogBassPultecFreqIndex", state.analogBassPultecFreqIndex)
        s.put("tubeWarmthEnabled", state.tubeWarmthEnabled)
        s.put("tubeWarmthIntensity", state.tubeWarmthIntensity)
        s.put("mobileBassEnabled", state.mobileBassEnabled)
        s.put("mobileBassIntensity", state.mobileBassIntensity)
        s.put("harmonicExciterEnabled", state.harmonicExciterEnabled)
        s.put("harmonicExciterIntensity", state.harmonicExciterIntensity)
        s.put("peqEnabled", state.peqEnabled)
        s.put("peqBands", state.peqBands)
        s.put("sbcModeEnabled", state.sbcModeEnabled)
        s.put("sbcStyle", state.sbcStyle)
        s.put("deviceType", state.deviceType)
        s.put("deviceQualityTier", state.deviceQualityTier)
        s.put("loudnessEnabled", state.loudnessEnabled)
        s.put("loudnessAmount", state.loudnessAmount)
        s.put("loudnessReferencePhon", state.loudnessReferencePhon)
        s.put("preciseGainStaging", state.preciseGainStaging)
        s.put("keepFullLoudness", state.keepFullLoudness)
        s.put("selectedPresetName", state.selectedPresetName)
        s.put("autoEqProfileName", state.autoEqProfileName)
        s.put("hearPrintEnabled", state.hearPrintEnabled)
        s.put("hearPrintStrength", state.hearPrintStrength)
        s.put("hearPrintProfile", state.hearPrintProfile)
        s.put("tasteProfile", state.tasteProfile)
        s.put("graphicEqStash", state.graphicEqStash)
        s.put("advancedEq", state.advancedEq)
        s.put("fineBandGains", state.fineBandGains)
        s.put("fineEqStash", state.fineEqStash)
        root.put("sessionState", s)

        val presetsArray = JSONArray()
        presets.forEach { preset ->
            val gains = JSONArray().apply { preset.gains.forEach { put(it.toDouble()) } }
            presetsArray.put(JSONObject().put("name", preset.name).put("gains", gains))
        }
        root.put("eqPresets", presetsArray)
        root.put("parametricPresets", JSONArray(encodeParametricPresets(parametricPresets)))
        allSettings?.let { root.put("allSettings", it) }
        language?.let { root.put("language", it) }

        return root.toString(2)
    }

    data class DecodedBackup(
        val sessionState: SessionState,
        val eqPresets: List<SavedEqPreset>,
        val parametricPresets: List<ParametricPreset> = emptyList(),
        /** Every stored setting (format 2), or null for an older, profile-only backup. */
        val allSettings: JSONObject? = null,
        /** App language tag, or null when the backup followed the system language. */
        val language: String? = null
    )

    /** Returns null if [raw] isn't a recognizable JadOO backup. */
    fun decode(raw: String): DecodedBackup? = runCatching {
        val root = JSONObject(raw)
        val s = root.getJSONObject("sessionState")

        fun bandGainsFrom(json: JSONObject): FloatArray {
            val arr = json.getJSONArray("bandGains")
            return FloatArray(15) { i -> arr.optDouble(i, 0.0).toFloat().coerceIn(-15f, 15f) }
        }

        val sessionState = SessionState(
            masterEnabled = s.optBoolean("masterEnabled", false),
            preGain = s.optDouble("preGain", 0.0).toFloat(),
            postGain = s.optDouble("postGain", 0.0).toFloat(),
            hiResEnabled = s.optBoolean("hiResEnabled", false),
            dbfbMode = s.optString("dbfbMode", "Off"),
            hdrEnabled = s.optBoolean("hdrEnabled", false),
            hdrMode = s.optString("hdrMode", "Restoration"),
            surroundMode = s.optString("surroundMode", "Off"),
            bandGains = bandGainsFrom(s),
            analogBassEnabled = s.optBoolean("analogBassEnabled", false),
            analogBassDrive = s.optDouble("analogBassDrive", 0.4).toFloat(),
            analogBassWarmth = s.optDouble("analogBassWarmth", 0.7).toFloat(),
            analogBassDrift = s.optDouble("analogBassDrift", 0.2).toFloat(),
            analogBassPultecBoost = s.optDouble("analogBassPultecBoost", 0.5).toFloat(),
            analogBassPultecCut = s.optDouble("analogBassPultecCut", 0.3).toFloat(),
            analogBassPultecFreqIndex = s.optInt("analogBassPultecFreqIndex", 2),
            tubeWarmthEnabled = s.optBoolean("tubeWarmthEnabled", false),
            tubeWarmthIntensity = s.optDouble("tubeWarmthIntensity", 0.5).toFloat(),
            mobileBassEnabled = s.optBoolean("mobileBassEnabled", false),
            mobileBassIntensity = s.optDouble("mobileBassIntensity", 0.5).toFloat(),
            harmonicExciterEnabled = s.optBoolean("harmonicExciterEnabled", false),
            harmonicExciterIntensity = s.optDouble("harmonicExciterIntensity", 0.5).toFloat(),
            peqEnabled = s.optBoolean("peqEnabled", false),
            peqBands = s.optString("peqBands", ""),
            sbcModeEnabled = s.optBoolean("sbcModeEnabled", false),
            sbcStyle = s.optString("sbcStyle", "New"),
            deviceType = s.optString("deviceType", "General"),
            deviceQualityTier = s.optDouble("deviceQualityTier", 0.5).toFloat(),
            loudnessEnabled = s.optBoolean("loudnessEnabled", false),
            loudnessAmount = s.optDouble("loudnessAmount", 0.7).toFloat().coerceIn(0f, 1f),
            loudnessReferencePhon = s.optDouble("loudnessReferencePhon", 80.0).toFloat(),
            preciseGainStaging = s.optBoolean("preciseGainStaging", true),
            keepFullLoudness = s.optBoolean("keepFullLoudness", false),
            selectedPresetName = s.optString("selectedPresetName", ""),
            autoEqProfileName = s.optString("autoEqProfileName", ""),
            hearPrintEnabled = s.optBoolean("hearPrintEnabled", false),
            hearPrintStrength = s.optDouble("hearPrintStrength", 0.5).toFloat().coerceIn(0f, 1f),
            hearPrintProfile = s.optString("hearPrintProfile", ""),
            tasteProfile = s.optString("tasteProfile", ""),
            // A backup carries no AutoEQ name, so there is no preamp to clear.
            btAutoEqPreampChecked = true,
            graphicEqStash = s.optString("graphicEqStash", ""),
            advancedEq = s.optBoolean("advancedEq", false),
            fineBandGains = s.optString("fineBandGains", ""),
            fineEqStash = s.optString("fineEqStash", "")
        )

        val presetsArray = root.optJSONArray("eqPresets") ?: JSONArray()
        val eqPresets = List(presetsArray.length()) { i ->
            val item = presetsArray.getJSONObject(i)
            val gains = item.getJSONArray("gains")
            SavedEqPreset(
                name = item.getString("name"),
                gains = FloatArray(presetBandCount(gains.length())) { b -> gains.optDouble(b, 0.0).toFloat().coerceIn(-15f, 15f) }
            )
        }

        DecodedBackup(
            sessionState = sessionState,
            eqPresets = eqPresets,
            parametricPresets = root.optJSONArray("parametricPresets")
                ?.let { decodeParametricPresets(it.toString()) } ?: emptyList(),
            allSettings = root.optJSONObject("allSettings"),
            language = root.optString("language", "").ifBlank { null }
        )
    }.getOrNull()
}
