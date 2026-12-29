package com.example.deepseektozip

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ParsedFile(
    val path: String,
    val content: String,
    val language: String = ""
)

data class Project(
    val id: String,
    var name: String,
    var isPrivate: Boolean,
    var rawText: String = "",
    var files: List<ParsedFile> = emptyList(),
    var repoUrl: String? = null,
    var updatedAt: Long = System.currentTimeMillis(),
    var fileCount: Int = 0
)

object ProjectStore {

    private const val INDEX_FILE = "projects_index.json"
    private const val LEGACY_FILE = "projects.json"
    private const val DATA_DIR = "projects_data"
    private val lock = Any()
    private val cache = ConcurrentHashMap<String, Project>()

    private fun indexFile(context: Context): File = File(context.filesDir, INDEX_FILE)

    private fun dataDir(context: Context): File {
        val dir = File(context.filesDir, DATA_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun dataFile(context: Context, id: String): File =
        File(dataDir(context), "$id.json")

    private fun migrateLegacyIfNeeded(context: Context) {
        val legacy = File(context.filesDir, LEGACY_FILE)
        val index = indexFile(context)
        if (!legacy.exists() || index.exists()) return
        try {
            val arr = JSONArray(legacy.readText())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val filesArr = obj.optJSONArray("files") ?: JSONArray()
                val files = mutableListOf<ParsedFile>()
                for (j in 0 until filesArr.length()) {
                    val fo = filesArr.getJSONObject(j)
                    files.add(
                        ParsedFile(
                            path = fo.optString("path"),
                            content = fo.optString("content"),
                            language = fo.optString("language")
                        )
                    )
                }
                val p = Project(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    name = obj.optString("name", "Без названия"),
                    isPrivate = obj.optBoolean("isPrivate", false),
                    rawText = obj.optString("rawText", ""),
                    files = files,
                    repoUrl = obj.optString("repoUrl").ifBlank { null },
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                    fileCount = files.size
                )
                writeFullAndIndex(context, p)
            }
            legacy.delete()
        } catch (_: Throwable) {}
    }

    fun loadAll(context: Context): MutableList<Project> = synchronized(lock) {
        migrateLegacyIfNeeded(context)
        val f = indexFile(context)
        if (!f.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(f.readText())
            val result = mutableListOf<Project>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                result.add(
                    Project(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        name = obj.optString("name", "Без названия"),
                        isPrivate = obj.optBoolean("isPrivate", false),
                        rawText = "",
                        files = emptyList(),
                        repoUrl = obj.optString("repoUrl").ifBlank { null },
                        updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                        fileCount = obj.optInt("fileCount", 0)
                    )
                )
            }
            result
        } catch (_: Throwable) {
            mutableListOf()
        }
    }

    fun getById(context: Context, id: String): Project? = synchronized(lock) {
        migrateLegacyIfNeeded(context)
        val cached = cache[id]
        val indexEntry = loadAll(context).firstOrNull { it.id == id }
        if (cached != null) {
            if (indexEntry != null) {
                cached.name = indexEntry.name
                cached.isPrivate = indexEntry.isPrivate
                cached.repoUrl = indexEntry.repoUrl
                cached.updatedAt = indexEntry.updatedAt
                cached.fileCount = indexEntry.fileCount
            }
            return cached
        }

        val f = dataFile(context, id)
        if (!f.exists()) {
            return indexEntry
        }
        return try {
            val obj = JSONObject(f.readText())
            val filesArr = obj.optJSONArray("files") ?: JSONArray()
            val files = mutableListOf<ParsedFile>()
            for (j in 0 until filesArr.length()) {
                val fo = filesArr.getJSONObject(j)
                files.add(
                    ParsedFile(
                        path = fo.optString("path"),
                        content = fo.optString("content"),
                        language = fo.optString("language")
                    )
                )
            }
            val p = Project(
                id = obj.optString("id", id),
                name = indexEntry?.name ?: obj.optString("name", "Без названия"),
                isPrivate = indexEntry?.isPrivate ?: obj.optBoolean("isPrivate", false),
                rawText = obj.optString("rawText", ""),
                files = files,
                repoUrl = indexEntry?.repoUrl ?: obj.optString("repoUrl").ifBlank { null },
                updatedAt = indexEntry?.updatedAt ?: obj.optLong("updatedAt", System.currentTimeMillis()),
                fileCount = files.size
            )
            cache[id] = p
            p
        } catch (_: Throwable) {
            indexEntry
        }
    }

    fun upsert(context: Context, project: Project) = synchronized(lock) {
        project.updatedAt = System.currentTimeMillis()
        project.fileCount = project.files.size
        cache[project.id] = project
        writeFullAndIndex(context, project)
    }

    fun updateIndexOnly(context: Context, project: Project) = synchronized(lock) {
        project.updatedAt = System.currentTimeMillis()
        cache[project.id] = project
        val all = loadAll(context)
        val idx = all.indexOfFirst { it.id == project.id }
        if (idx >= 0) all[idx] = project else all.add(project)
        writeIndex(context, all)
    }

    fun delete(context: Context, id: String) = synchronized(lock) {
        cache.remove(id)
        try {
            dataFile(context, id).delete()
        } catch (_: Throwable) {}
        val all = loadAll(context)
        all.removeAll { it.id == id }
        writeIndex(context, all)
    }

    private fun writeFullAndIndex(context: Context, p: Project) {
        val obj = JSONObject()
        obj.put("id", p.id)
        obj.put("name", p.name)
        obj.put("isPrivate", p.isPrivate)
        obj.put("rawText", p.rawText)
        obj.put("updatedAt", p.updatedAt)
        obj.put("repoUrl", p.repoUrl ?: "")
        obj.put("fileCount", p.files.size)
        val filesArr = JSONArray()
        for (f in p.files) {
            val fo = JSONObject()
            fo.put("path", f.path)
            fo.put("content", f.content)
            fo.put("language", f.language)
            filesArr.put(fo)
        }
        obj.put("files", filesArr)
        try {
            dataFile(context, p.id).writeText(obj.toString())
        } catch (_: Throwable) {}

        val all = loadAll(context)
        val idx = all.indexOfFirst { it.id == p.id }
        if (idx >= 0) all[idx] = p else all.add(p)
        writeIndex(context, all)
    }

    private fun writeIndex(context: Context, projects: List<Project>) {
        val arr = JSONArray()
        for (p in projects) {
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("name", p.name)
            obj.put("isPrivate", p.isPrivate)
            obj.put("updatedAt", p.updatedAt)
            obj.put("repoUrl", p.repoUrl ?: "")
            obj.put("fileCount", p.fileCount)
            arr.put(obj)
        }
        try {
            indexFile(context).writeText(arr.toString())
        } catch (_: Throwable) {}
    }
}

object SettingsStore {

    private const val PREFS = "app_settings"
    private const val KEY_TOKEN = "github_token"
    private const val KEY_FILTER_TREES = "filter_trees"
    private const val KEY_DEFAULT_PRIVATE = "default_private"
    private const val KEY_THEME = "theme_mode"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getToken(context: Context): String =
        prefs(context).getString(KEY_TOKEN, "") ?: ""

    fun setToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_TOKEN, token.trim()).apply()
    }

    fun clearToken(context: Context) {
        prefs(context).edit().remove(KEY_TOKEN).apply()
    }

    fun isFilterTrees(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FILTER_TREES, true)

    fun setFilterTrees(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_FILTER_TREES, value).apply()
    }

    fun isDefaultPrivate(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DEFAULT_PRIVATE, false)

    fun setDefaultPrivate(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_DEFAULT_PRIVATE, value).apply()
    }

    fun getThemeMode(context: Context): String =
        prefs(context).getString(KEY_THEME, "system") ?: "system"

    fun setThemeMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_THEME, mode).apply()
    }
}