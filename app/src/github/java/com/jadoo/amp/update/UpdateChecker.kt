package com.jadoo.amp.update

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val tagName: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
    /**
     * Direct download URL for the release's APK asset, when the release has
     * one. Null means Lane B (in-app install) isn't available for this release
     * and the UI falls back to opening the release page in a browser.
     */
    val apkAssetUrl: String? = null,
    val apkAssetName: String? = null,
    val apkAssetSizeBytes: Long = 0L,
    /**
     * versionCode of the release, parsed from a `versionCode: N` line in the
     * release body. String versionName comparison ([isNewer]) is fine for a
     * "there's an update" banner, but too loose for a flow that installs an
     * APK automatically — "1.5.2" vs "1.5.2-hotfix" compares equal there.
     * Null when the release body doesn't declare one.
     */
    val versionCode: Int? = null,
    /**
     * Download URL of the release's own banner (an asset named
     * `update-banner.jpg`, `.png` or `.webp`). The What's New dialog shows it
     * instead of the banner built into the APK, so each release brings its own
     * art. Null when the release has none; the built-in banner is used then.
     */
    val bannerUrl: String? = null,
    val bannerSizeBytes: Long = 0L
)

/**
 * Checks GitHub Releases for a newer version than what's installed. Plain
 * HttpURLConnection + org.json — both built into Android, so this needs no
 * extra networking dependency for a single GET-and-parse.
 */
object UpdateChecker {
    private const val TAG = "UpdateChecker"
    private const val OWNER = "rudrakshchatterjee3-creator"
    private const val REPO = "Jadoo-DSP"

    /** Returns the latest GitHub release, or null on any failure (offline, rate-limited, etc). */
    suspend fun fetchLatestRelease(): ReleaseInfo? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://api.github.com/repos/$OWNER/$REPO/releases/latest")
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.connectTimeout = 8000
            connection.readTimeout = 8000

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "GitHub releases check failed: HTTP ${connection.responseCode}")
                return@withContext null
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val releaseBody = json.optString("body", "")
            val apkAsset = findApkAsset(json)
            val bannerAsset = findBannerAsset(json)
            ReleaseInfo(
                tagName = json.getString("tag_name"),
                name = json.optString("name", json.getString("tag_name")),
                body = releaseBody,
                htmlUrl = json.optString("html_url", ""),
                apkAssetUrl = apkAsset?.optString("browser_download_url")?.takeIf { it.isNotBlank() },
                apkAssetName = apkAsset?.optString("name")?.takeIf { it.isNotBlank() },
                apkAssetSizeBytes = apkAsset?.optLong("size", 0L) ?: 0L,
                versionCode = parseVersionCode(releaseBody),
                bannerUrl = bannerAsset?.optString("browser_download_url")?.takeIf { it.isNotBlank() },
                bannerSizeBytes = bannerAsset?.optLong("size", 0L) ?: 0L
            )
        } catch (e: Exception) {
            Log.w(TAG, "GitHub releases check failed: ${e.message}")
            null
        }
    }

    /**
     * Picks the release's APK asset. GitHub releases routinely carry mapping
     * files, checksums and source archives alongside the build, so this
     * matches on the .apk extension rather than taking assets[0].
     */
    private fun findApkAsset(release: JSONObject): JSONObject? {
        val assets = release.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) return asset
        }
        return null
    }

    /** The release's banner asset, if it has one with an accepted name. */
    private fun findBannerAsset(release: JSONObject): JSONObject? {
        val assets = release.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (isBannerAssetName(asset.optString("name", ""))) return asset
        }
        return null
    }

    /**
     * True for `update-banner.jpg`, `.jpeg`, `.png` or `.webp`, in any letter
     * case. A fixed name keeps a stray screenshot attached to a release from
     * turning up in the dialog.
     */
    fun isBannerAssetName(name: String): Boolean {
        val lower = name.trim().lowercase()
        return lower.substringBeforeLast('.') == "update-banner" &&
            lower.substringAfterLast('.', "") in setOf("jpg", "jpeg", "png", "webp")
    }

    /**
     * Reads a `versionCode: N` line out of the release body — the only place
     * GitHub's release API can carry it, since versionCode lives in the APK's
     * manifest and isn't exposed as release metadata.
     */
    fun parseVersionCode(body: String): Int? {
        val match = Regex("""versionCode\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE).find(body)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    /** True if [remoteTag] (e.g. "v1.2" or "1.2") is a strictly newer version than [installedVersionName] (e.g. "1.0"). */
    fun isNewer(remoteTag: String, installedVersionName: String): Boolean {
        val remote = parseVersion(remoteTag) ?: return false
        val installed = parseVersion(installedVersionName) ?: return false
        for (i in 0 until maxOf(remote.size, installed.size)) {
            val r = remote.getOrElse(i) { 0 }
            val v = installed.getOrElse(i) { 0 }
            if (r != v) return r > v
        }
        return false
    }

    /**
     * "v1.6.1" -> [1, 6, 1]; "v1.6.0-r2" -> [1, 6, 0, 2].
     *
     * The revision suffix used to be discarded entirely — each dot-segment
     * was truncated at its first non-digit, so "1.6.0-r1" and "1.6.0" both
     * parsed to [1, 6, 0] and compared EQUAL. A hotfix tagged that way was
     * therefore never offered to anyone running the release it fixed, which
     * is the one thing a hotfix has to do. Appending the revision as a
     * trailing component makes "-r1" sort after the plain release, while an
     * absent suffix pads to 0 in [isNewer] and keeps every existing
     * comparison identical.
     *
     * Note this cannot rescue builds already in the field: the update check
     * runs against the INSTALLED app's copy of this parser, so anything
     * shipped before this fix still compares the old way.
     */
    private fun parseVersion(raw: String): List<Int>? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val revision = Regex("-r(\\d+)$", RegexOption.IGNORE_CASE)
            .find(cleaned)?.groupValues?.get(1)?.toIntOrNull()
        val core = cleaned.substringBefore("-")
        val parts = core.split(".").map { it.takeWhile { c -> c.isDigit() } }
        if (parts.isEmpty() || parts.any { it.isEmpty() }) return null
        val numbers = parts.map { it.toInt() }
        return if (revision != null) numbers + revision else numbers
    }

    /**
     * Splits a release body into clean display lines for the in-app dialog:
     * stops at the second markdown header (e.g. an "## Installing" section,
     * which isn't changelog content), drops code fences, strips bullet
     * markers and bold/code asterisks/backticks. GitHub's release page
     * still renders the original markdown — this is only for the
     * plain-text in-app view.
     */
    fun changelogLines(body: String): List<String> {
        val result = mutableListOf<String>()
        var seenFirstHeader = false
        for (rawLine in body.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("#")) {
                if (seenFirstHeader) break
                seenFirstHeader = true
                continue
            }
            if (trimmed.startsWith("```")) continue
            // "**" stays in: the dialog renders it as bold (see boldSpans).
            val cleaned = (if (trimmed.startsWith("**")) trimmed else trimmed.removePrefix("-").removePrefix("*"))
                .trim().replace("`", "")
            if (cleaned.isNotEmpty()) result.add(cleaned)
        }
        return result
    }

    /**
     * Splits a changelog line on `**` markers into (text, bold) runs, so the
     * dialog can show a feature's name in bold. An unpaired `**` is dropped
     * and the rest stays plain.
     */
    fun boldSpans(line: String): List<Pair<String, Boolean>> {
        val parts = line.split("**")
        if (parts.size % 2 == 0) return listOf(line.replace("**", "") to false)
        return parts.mapIndexedNotNull { i, part -> if (part.isEmpty()) null else part to (i % 2 == 1) }
    }
}
