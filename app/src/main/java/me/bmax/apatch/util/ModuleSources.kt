package me.bmax.apatch.util

import android.util.Log
import me.bmax.apatch.APApplication
import me.bmax.apatch.apApp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val TAG = "ModuleSources"

/**
 * One row of a static (JSON) module repository. Two shapes are understood:
 *
 * - The aggregated list used by ShizuSU-Modules and friends: an array of
 *   objects with `moduleId` / `moduleName` / `latestRelease.downloadUrl`.
 * - The classic Magisk-style catalogue: an array (or `modules` member) of
 *   objects with `name` / `version` / `versionCode` / `zipUrl`.
 */
data class StaticModule(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Long,
    val author: String,
    val description: String,
    val downloadUrl: String,
    val stars: Int,
    val zygisk: Boolean,
    val metamodule: Boolean,
) {
    val canInstall: Boolean get() = downloadUrl.isNotBlank()
}

/** A selectable module catalogue. */
data class RepoSource(
    val id: String,
    val name: String,
    /** https URL, or `local:<file>` for an imported JSON document. */
    val url: String,
    val builtIn: Boolean = false,
    val local: Boolean = false,
)

/**
 * The catalogue picker for the online module list: the official paginated
 * repository always exists, plus a built-in third-party list and any number
 * of user-added sources (remote URL or an imported local JSON file).
 */
object ModuleSources {
    const val OFFICIAL_ID = "official"
    const val BUILTIN_SOURCE_ID = "shizusu"
    const val BUILTIN_SOURCE_NAME = "ShizuSU Modules"
    const val BUILTIN_URL = "https://qianyumeng0228.github.io/ShizuSU-Modules/modules.json"

    private const val PREF_CUSTOM_SOURCES = "module_custom_sources"
    private const val PREF_ACTIVE_SOURCE = "module_active_source"
    private const val LOCAL_DIR = "module_sources"

    /** The official repository cannot be removed, disabled or renamed. */
    fun official(): RepoSource =
        RepoSource(id = OFFICIAL_ID, name = "repo.apatch.dev", url = ModuleRepo.BASE_URL)

    fun builtin(): RepoSource =
        RepoSource(id = BUILTIN_SOURCE_ID, name = BUILTIN_SOURCE_NAME, url = BUILTIN_URL, builtIn = true)

    fun customSources(): List<RepoSource> = runCatching {
        val raw = APApplication.sharedPreferences.getString(PREF_CUSTOM_SOURCES, null) ?: return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.toSource() }
    }.onFailure { Log.w(TAG, "failed to read custom sources", it) }.getOrDefault(emptyList())

    /** Every source in pick order: official, the built-in list, user ones. */
    fun sources(): List<RepoSource> = listOf(official(), builtin()) + customSources()

    fun sourceById(id: String): RepoSource? = sources().firstOrNull { it.id == id }

    fun activeSource(): RepoSource =
        sourceById(APApplication.sharedPreferences.getString(PREF_ACTIVE_SOURCE, OFFICIAL_ID) ?: OFFICIAL_ID)
            ?: official()

    fun setActiveSource(id: String) {
        if (sourceById(id) != null) {
            APApplication.sharedPreferences.edit().putString(PREF_ACTIVE_SOURCE, id).apply()
        }
    }

    fun addCustomSource(name: String, url: String): RepoSource? {
        val cleanName = name.trim().ifBlank { url.trim().substringBeforeLast('/') }
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("https://") && !cleanUrl.startsWith("http://")) return null
        val source = RepoSource(
            id = "custom-" + System.currentTimeMillis().toString(36),
            name = cleanName,
            url = cleanUrl,
        )
        val array = JSONArray()
        (customSources() + source).forEach { array.put(it.toJson()) }
        APApplication.sharedPreferences.edit().putString(PREF_CUSTOM_SOURCES, array.toString()).apply()
        return source
    }

    /**
     * Imports a local JSON document as a source. The content is copied into
     * app storage so the source keeps working without the original file.
     */
    fun importLocalSource(name: String, content: String): RepoSource? {
        if (parseStaticModules(content).isEmpty()) return null
        val dir = File(apApp.filesDir, LOCAL_DIR).apply { mkdirs() }
        val source = RepoSource(
            id = "local-" + System.currentTimeMillis().toString(36),
            name = name.trim().ifBlank { "local repo" },
            url = "",
            local = true,
        )
        File(dir, source.id + ".json").writeText(content)
        val array = JSONArray()
        (customSources() + source).forEach { array.put(it.toJson()) }
        APApplication.sharedPreferences.edit().putString(PREF_CUSTOM_SOURCES, array.toString()).apply()
        return source
    }

    fun removeCustomSource(id: String) {
        setUserSources(customSources().filterNot { it.id == id })
        if (activeSource().id == id) setActiveSource(OFFICIAL_ID)
    }

    private fun setUserSources(sources: List<RepoSource>) {
        val array = JSONArray()
        sources.forEach { array.put(it.toJson()) }
        APApplication.sharedPreferences.edit().putString(PREF_CUSTOM_SOURCES, array.toString()).apply()
    }

    private fun RepoSource.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("url", url)
        put("local", local)
    }

    private fun JSONObject.toSource(): RepoSource? {
        val id = optString("id").takeIf { it.isNotBlank() } ?: return null
        val url = optString("url")
        val local = optBoolean("local", false)
        if (!local && url.isBlank()) return null
        return RepoSource(id = id, name = optString("name").ifBlank { id }, url = url, local = local)
    }

    /** Loads and parses the catalogue of [source]; null when unreachable. */
    suspend fun load(source: RepoSource): List<StaticModule>? {
        val body = if (source.local) {
            runCatching {
                File(File(apApp.filesDir, LOCAL_DIR), source.id + ".json").readText()
            }.onFailure { Log.w(TAG, "failed to read local source", it) }.getOrNull()
        } else {
            GitHubMirror.getText(source.url)
        } ?: return null
        val modules = parseStaticModules(body)
        if (modules.isEmpty()) Log.w(TAG, "source ${source.id} parsed to an empty catalogue")
        return modules
    }

    fun parseStaticModules(body: String): List<StaticModule> = runCatching {
        // The document may be a bare array (ShizuSU-Modules) or an object
        // wrapping the array under `modules` / `data` (Magisk-style repos).
        // JSONObject() THROWS on an array body, so the shape must be decided
        // on the first non-whitespace character before any parsing.
        val trimmed = body.trimStart()
        val root: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            else -> {
                val obj = JSONObject(trimmed)
                obj.optJSONArray("modules")
                    ?: obj.optJSONArray("data")
                    ?: obj.optJSONArray("items")
                    ?: JSONArray()
            }
        }
        (0 until root.length()).mapNotNull { item -> root.optJSONObject(item)?.toStaticModule() }
    }.onFailure { Log.w(TAG, "failed to parse module catalogue", it) }.getOrDefault(emptyList())

    private fun JSONObject.toStaticModule(): StaticModule? {
        // Aggregated-list shape.
        val release = optJSONObject("latestRelease")
        val moduleId = optString("moduleId").ifBlank {
            // Magisk-classic shape.
            optString("name").takeIf { it.isNotBlank() && optString("zipUrl").isNotBlank() } ?: return null
        }
        val author = when {
            optJSONArray("authors") != null -> buildList {
                val arr = optJSONArray("authors") ?: return@buildList
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }.joinToString(", ")
            else -> optString("author")
        }
        return StaticModule(
            id = moduleId,
            name = optString("moduleName").ifBlank { moduleId },
            version = release?.optString("name") ?: optString("version"),
            versionCode = release?.optLong("versionCode", 0L) ?: optLong("versionCode", 0L),
            author = author,
            description = optString("summary").ifBlank { optString("description") },
            downloadUrl = release?.optString("downloadUrl") ?: optString("zipUrl"),
            stars = optInt("stargazerCount", 0),
            zygisk = optBoolean("zygisk", false),
            metamodule = optBoolean("metamodule", false),
        )
    }
}
