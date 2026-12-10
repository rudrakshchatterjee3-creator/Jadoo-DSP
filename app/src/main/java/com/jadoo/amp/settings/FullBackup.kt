package com.jadoo.amp.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every stored setting, for a backup that restores the whole app: each output
 * device's profile, per-app and custom profiles, device names, the per-app
 * list and the appearance. Stores are copied key by key with their types, so
 * a setting added later is backed up without touching this file.
 *
 * Restoring writes the backup's keys over the current ones and keeps keys the
 * backup doesn't have (a device first used after the backup keeps its tuning).
 */
object FullBackup {
    private const val SESSION = "session_state"
    private const val THEME = "theme_preferences"

    private fun stores(context: Context): Map<String, DataStore<Preferences>> = mapOf(
        SESSION to context.sessionDataStore,
        THEME to context.themeDataStore
    )

    /** {"session_state": {...}, "theme_preferences": {...}} */
    suspend fun snapshot(context: Context): JSONObject {
        val root = JSONObject()
        stores(context).forEach { (name, store) -> root.put(name, dump(store.data.first())) }
        return root
    }

    /** Writes every store found in [json] back. Unknown stores and malformed entries are skipped. */
    suspend fun restore(context: Context, json: JSONObject) {
        stores(context).forEach { (name, store) ->
            val entries = json.optJSONObject(name) ?: return@forEach
            store.edit { load(it, entries) }
        }
    }

    internal fun dump(prefs: Preferences): JSONObject {
        val out = JSONObject()
        prefs.asMap().forEach { (key, value) ->
            val entry = when (value) {
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                is Double -> JSONObject().put("t", "d").put("v", value)
                is String -> JSONObject().put("t", "s").put("v", value)
                is Set<*> -> JSONObject().put("t", "ss")
                    .put("v", JSONArray().apply { value.forEach { put(it.toString()) } })
                else -> null
            }
            if (entry != null) out.put(key.name, entry)
        }
        return out
    }

    internal fun load(prefs: MutablePreferences, entries: JSONObject) {
        entries.keys().forEach { name ->
            val entry = entries.optJSONObject(name) ?: return@forEach
            runCatching {
                when (entry.getString("t")) {
                    "b" -> prefs[booleanPreferencesKey(name)] = entry.getBoolean("v")
                    "i" -> prefs[intPreferencesKey(name)] = entry.getInt("v")
                    "l" -> prefs[longPreferencesKey(name)] = entry.getLong("v")
                    "f" -> prefs[floatPreferencesKey(name)] = entry.getDouble("v").toFloat()
                    "d" -> prefs[doublePreferencesKey(name)] = entry.getDouble("v")
                    "s" -> prefs[stringPreferencesKey(name)] = entry.getString("v")
                    "ss" -> {
                        val arr = entry.getJSONArray("v")
                        prefs[stringSetPreferencesKey(name)] = List(arr.length()) { arr.getString(it) }.toSet()
                    }
                }
            }
        }
    }
}
