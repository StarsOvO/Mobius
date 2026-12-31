package me.bmax.apatch.util

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.bmax.apatch.APApplication
import me.bmax.apatch.apApp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TAG = "GitHubMirror"

/**
 * GitHub download acceleration.
 *
 * Downloads (module zips, updateJson files, release assets) go to the real
 * URL first. When that cannot be reached within the budget, the same URL is
 * retried through proxy prefixes — the classic `<prefix><original-url>` form
 * used by gh-proxy style services. The prefix that last succeeded is tried
 * first on the next download, and the user can add their own prefixes
 * because public mirrors come and go faster than app releases.
 *
 * Only public resources are ever fetched through a mirror; the UI warns the
 * user never to enter account credentials on one.
 */
object GitHubMirror {
    private const val PREF_PREFIXES = "github_mirror_prefixes"
    private const val PREF_LAST_GOOD = "github_mirror_last_good"
    private const val PREF_ENABLED = "github_mirror_enabled"

    /** Empty-string prefix means the original, direct URL. */
    const val DIRECT = ""

    /**
     * Built-in candidates, deliberately a short list of file accelerators:
     * full GitHub front-end mirrors are useless for downloads and go stale
     * just as fast.
     */
    val BUILT_IN_PREFIXES = listOf(
        "https://gh-proxy.com/",
        "https://moeyy.cn/gh-proxy/",
        "https://ghproxy.homeboyc.cn/",
        "https://github.akams.cn/",
    )

    /** Only GitHub hosts make sense behind a prefix proxy. */
    fun isGitHubUrl(url: String): Boolean =
        url.contains("github.com") || url.contains("githubusercontent.com")

    fun enabled(): Boolean = APApplication.sharedPreferences.getBoolean(PREF_ENABLED, true)

    fun setEnabled(enabled: Boolean) {
        APApplication.sharedPreferences.edit().putBoolean(PREF_ENABLED, enabled).apply()
    }

    fun userPrefixes(): List<String> = runCatching {
        val raw = APApplication.sharedPreferences.getString(PREF_PREFIXES, null) ?: return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { array.optString(it).trim().takeIf { p -> p.isNotEmpty() } }
    }.getOrDefault(emptyList())

    fun setUserPrefixes(prefixes: List<String>) {
        val cleaned = prefixes.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }
        val array = JSONArray()
        cleaned.forEach { array.put(it) }
        APApplication.sharedPreferences.edit().putString(PREF_PREFIXES, array.toString()).apply()
    }

    fun addCustomPrefix(prefix: String) {
        val cleaned = prefix.trim().trimEnd('/')
        if (cleaned.isEmpty()) return
        val current = userPrefixes().toMutableList()
        if (current.none { it.equals(cleaned, ignoreCase = true) }) current.add(cleaned)
        setUserPrefixes(current)
    }

    fun removeCustomPrefix(prefix: String) {
        setUserPrefixes(userPrefixes().filterNot { it.equals(prefix.trim().trimEnd('/'), ignoreCase = true) })
    }

    /**
     * All prefixes the app knows about: user-defined first, then the built-ins.
     */
    fun knownPrefixes(): List<String> {
        val all = LinkedHashSet<String>()
        all.addAll(userPrefixes())
        all.addAll(BUILT_IN_PREFIXES)
        return all.toList()
    }

    /**
     * Candidate URLs for [url]: direct first (unless acceleration is off),
     * then the proxy prefixes with the last-known-good one leading.
     */
    fun candidates(url: String): List<String> {
        val trimmed = url.trim()
        if (!enabled() || !trimmed.startsWith("https://") ||
            !(trimmed.contains("github.com") || trimmed.contains("githubusercontent.com"))
        ) {
            return listOf(trimmed)
        }
        val result = mutableListOf(trimmed)
        val prefixes = prefixesInOrder()
        result.addAll(prefixes.map { prefix -> prefix + trimmed })
        return result
    }

    private fun prefixesInOrder(): List<String> {
        val all = knownPrefixes()
        val lastGood = APApplication.sharedPreferences.getString(PREF_LAST_GOOD, null)
        return if (lastGood != null && all.contains(lastGood)) {
            listOf(lastGood) + all.filterNot { it == lastGood }
        } else all
    }

    private fun rememberLastGood(url: String) {
        for (prefix in knownPrefixes()) {
            if (url.startsWith(prefix)) {
                APApplication.sharedPreferences.edit().putString(PREF_LAST_GOOD, prefix).apply()
                return
            }
        }
        APApplication.sharedPreferences.edit().remove(PREF_LAST_GOOD).apply()
    }

    /** A client tuned for the fallback dance: short connect, generous read. */
    private fun fallbackClient(): OkHttpClient =
        apApp.okhttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    /**
     * Opens [url], trying direct first and then every mirror prefix.
     * Returns the first successful response — the caller owns closing it —
     * or null when every candidate failed. HTTP errors only fall through on
     * server-side codes; a 404 is a real answer and is returned as-is.
     */
    suspend fun open(url: String): Response? = withContext(Dispatchers.IO) {
        val client = fallbackClient()
        var lastError: Exception? = null
        for (candidate in candidates(url)) {
            try {
                val response = client.newCall(Request.Builder().url(candidate).build()).execute()
                if (response.isSuccessful) {
                    if (candidate != url) Log.i(TAG, "fallback hit for $url via $candidate")
                    rememberLastGood(candidate)
                    return@withContext response
                }
                if (response.code == 404) {
                    rememberLastGood(candidate)
                    return@withContext response
                }
                Log.w(TAG, "GET $candidate -> ${response.code}")
                response.close()
            } catch (e: IOException) {
                Log.w(TAG, "GET $candidate failed", e)
                lastError = e
            }
        }
        lastError?.let { Log.w(TAG, "all candidates failed for $url", it) }
        null
    }

    /** Convenience for small text resources (catalogues, updateJson). */
    suspend fun getText(url: String): String? = withContext(Dispatchers.IO) {
        open(url)?.use { response ->
            if (!response.isSuccessful) return@use null
            response.body.string()
        }
    }

    /**
     * Measures how fast a prefix serves a small GitHub file. Returns the
     * round-trip time in milliseconds, or -1 when the mirror is unusable.
     * Only a HEAD of a fixed sample — no credential ever touches a mirror.
     */
    suspend fun measure(prefix: String, sampleUrl: String): Long = withContext(Dispatchers.IO) {
        val candidate = if (prefix.isEmpty()) sampleUrl else prefix + sampleUrl
        val client = apApp.okhttpClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
        val started = System.currentTimeMillis()
        try {
            client.newCall(Request.Builder().url(candidate).head().build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext -1L
                System.currentTimeMillis() - started
            }
        } catch (e: IOException) {
            Log.w(TAG, "measure $candidate failed", e)
            -1L
        }
    }
}
