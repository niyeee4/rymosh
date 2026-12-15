package com.rifevk.nie.core

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val version: String,
    val apkUrl: String?,
    val pageUrl: String,
)

/** Reads the latest GitHub release. Network only, silent on failure. */
object UpdateChecker {

    const val REPO = "https://github.com/niyeee4/rymosh"
    const val RELEASES = "$REPO/releases"
    const val ISSUES = "$REPO/issues"
    private const val API = "https://api.github.com/repos/niyeee4/rymosh/releases/latest"

    fun isNewer(latest: String, current: String): Boolean {
        fun parts(v: String): List<Int> = v.trim()
            .removePrefix("v")
            .split('.', '-', '+')
            .map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val a = parts(latest)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun check(currentVersion: String): UpdateInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Rymosh")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = json.optString("tag_name")
            if (tag.isBlank() || !isNewer(tag, currentVersion)) return null
            val page = json.optString("html_url").ifBlank { RELEASES }
            var apk: String? = null
            json.optJSONArray("assets")?.let { assets ->
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name")
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    apk = asset.optString("browser_download_url")
                    if (name.equals("rymosh.apk", ignoreCase = true)) break
                }
            }
            UpdateInfo(tag.removePrefix("v"), apk, page)
        } catch (t: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
