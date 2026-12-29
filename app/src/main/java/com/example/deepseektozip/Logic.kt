package com.example.deepseektozip

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MarkdownParser {

    private val filePathPattern = Pattern.compile(
        "^(?:[a-zA-Z0-9_.\\-]+/)+[a-zA-Z0-9_.\\-]+$|^\\.[a-zA-Z0-9_\\-]+$|^[a-zA-Z0-9_\\-]+\\.[a-zA-Z0-9_.\\-]+$|^(?:Dockerfile|Makefile|Procfile|Gemfile|Rakefile|Jenkinsfile|Vagrantfile|LICENSE|README|CHANGELOG|CNAME)$"
    )
    private val pathRegex = Regex(
        "(?:[a-zA-Z0-9_.\\-]+/)+[a-zA-Z0-9_.\\-]+|\\.[a-zA-Z0-9_\\-]+|[a-zA-Z0-9_\\-]+\\.[a-zA-Z0-9_.\\-]+|\\b(?:Dockerfile|Makefile|Procfile|Gemfile|Rakefile|Jenkinsfile|Vagrantfile|LICENSE|README|CHANGELOG|CNAME)\\b"
    )
    private val fenceRegex = Regex("^\\s*(`{3,}|~{3,})\\s*([a-zA-Z0-9_+\\-]*)\\s*$")
    private val anyFenceRegex = Regex("^\\s*(`{3,}|~{3,})\\s*(.*)$")
    private val inlineCodeRegex = Regex("`([^`\\n]+)`")
    private val pathMarkerLineRegex = Regex("(?m)^`[^`\\n]+`\\s*$")

    private val knownNoExt = setOf(
        "Dockerfile", "Makefile", "Procfile", "Gemfile", "Rakefile",
        "Jenkinsfile", "Vagrantfile", "LICENSE", "README", "CHANGELOG", "CNAME"
    )

    private val knownExtensions = setOf(
        "py", "kt", "kts", "java", "js", "jsx", "ts", "tsx", "html", "htm",
        "css", "scss", "xml", "json", "yml", "yaml", "gradle", "properties",
        "md", "txt", "sh", "bash", "bat", "ps1", "sql", "c", "h", "cpp", "hpp",
        "cs", "go", "rs", "rb", "php", "toml", "lock", "env", "ini", "cfg",
        "conf", "dockerfile", "svg", "png", "jpg", "jpeg", "webp", "ico"
    )

    fun parse(text: String, filterTrees: Boolean = true): List<ParsedFile> {
        val files = mutableListOf<ParsedFile>()
        val pendingPaths = ArrayDeque<String>()
        val lines = text.lines()
        val textBuffer = StringBuilder()

        fun flushText() {
            if (textBuffer.isNotEmpty()) {
                extractPathsFromText(textBuffer.toString(), pendingPaths)
                textBuffer.clear()
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val fenceMatch = fenceRegex.matchEntire(line)

            if (fenceMatch != null) {
                val fenceChars = fenceMatch.groupValues[1]
                val fenceChar = fenceChars[0]
                val fenceLen = fenceChars.length
                val language = fenceMatch.groupValues[2].trim()

                flushText()

                val content = StringBuilder()
                var j = i + 1
                var nestedDepth = 0

                while (j < lines.size) {
                    val curLine = lines[j]
                    val curMatch = anyFenceRegex.matchEntire(curLine)

                    if (curMatch != null) {
                        val curFenceChars = curMatch.groupValues[1]
                        val curChar = curFenceChars[0]
                        val curLen = curFenceChars.length
                        val curInfo = curMatch.groupValues[2].trim()

                        if (curChar == fenceChar && curLen >= fenceLen) {
                            if (curInfo.isEmpty()) {
                                if (nestedDepth == 0) {
                                    j++
                                    break
                                } else {
                                    nestedDepth--
                                    content.append(curLine).append("\n")
                                    j++
                                    continue
                                }
                            } else {
                                nestedDepth++
                                content.append(curLine).append("\n")
                                j++
                                continue
                            }
                        }
                    }

                    content.append(curLine).append("\n")
                    j++
                }

                val code = content.toString().trimEnd('\n')
                i = j

                val pathMarkerCount = pathMarkerLineRegex.findAll(code).count()
                if (fenceLen >= 4 && pathMarkerCount >= 3) {
                    files.addAll(parse(code, filterTrees))
                    continue
                }

                if (filterTrees && isTreeBlock(language, code)) {
                    continue
                }

                val path = pendingPaths.removeFirstOrNull()
                    ?: generateFallbackPath(language, files.size)
                files.add(ParsedFile(sanitizePath(path), code, language))
            } else {
                textBuffer.append(line).append("\n")
                i++
            }
        }
        flushText()
        return files
    }

    private fun extractPathsFromText(text: String, queue: ArrayDeque<String>) {
        val found = mutableListOf<Pair<Int, String>>()

        inlineCodeRegex.findAll(text).forEach { m ->
            val content = m.groupValues[1].trim()
            if (filePathPattern.matcher(content).matches() && isLikelyPlainPath(content)) {
                found.add(m.range.first to content)
            }
        }

        val withoutInline = inlineCodeRegex.replace(text) { m -> " ".repeat(m.value.length) }
        pathRegex.findAll(withoutInline).forEach { m ->
            val path = m.value
            if (filePathPattern.matcher(path).matches() && isLikelyPlainPath(path)) {
                found.add(m.range.first to path)
            }
        }

        found.sortedBy { it.first }.forEach { pair ->
            val path = pair.second
            if (queue.lastOrNull() != path) {
                queue.addLast(path)
            }
        }
    }

    private fun isValidExtension(ext: String): Boolean {
        if (ext.isEmpty() || ext.length > 10) return false
        if (!ext[0].isLetter()) return false
        return ext.all { it.isLetterOrDigit() }
    }

    private fun isLikelyPlainPath(path: String): Boolean {
        if (path.startsWith("http://") || path.startsWith("https://") || path.startsWith("www.")) {
            return false
        }
        if (path.startsWith(".")) return true
        if (path in knownNoExt) return true

        if (path.contains('/')) {
            val name = path.substringAfterLast('/')
            if (name in knownNoExt || name.startsWith(".")) return true
            val ext = name.substringAfterLast('.', "").lowercase()
            return isValidExtension(ext)
        }

        val ext = path.substringAfterLast('.', "").lowercase()
        return isValidExtension(ext) && ext in knownExtensions
    }

    private fun isTreeBlock(language: String, content: String): Boolean {
        val lang = language.lowercase()
        if (lang.isNotEmpty() && lang !in setOf("text", "txt", "plaintext", "markdown", "md")) {
            return false
        }
        val treeChars = listOf('\u251C', '\u2514', '\u2502', '\u252C', '\u2500')
        if (content.count { it in treeChars } < 2) return false
        val hasBranch = content.contains("\u251C\u2500\u2500") ||
            content.contains("\u2514\u2500\u2500") ||
            content.contains("\u2502   ")
        return hasBranch
    }

    fun sanitizePath(path: String): String {
        var p = path.trim().trimStart('/').replace("\\", "/")
        p = p.replace("..", "")
        p = p.replace(Regex("/+"), "/")
        if (p == "github/workflows/build.yml") {
            p = ".github/workflows/build.yml"
        }
        return p.ifBlank { "file.txt" }
    }

    private fun generateFallbackPath(language: String, index: Int): String {
        if (language.equals("dockerfile", ignoreCase = true)) return "Dockerfile"
        val ext = when (language.lowercase()) {
            "kotlin", "kt" -> "kt"
            "java" -> "java"
            "python", "py" -> "py"
            "javascript", "js" -> "js"
            "typescript", "ts" -> "ts"
            "html" -> "html"
            "css" -> "css"
            "xml" -> "xml"
            "json" -> "json"
            "yaml", "yml" -> "yml"
            "bash", "sh" -> "sh"
            "sql" -> "sql"
            "c", "cpp", "c++" -> "cpp"
            "csharp", "cs" -> "cs"
            "go" -> "go"
            "rust", "rs" -> "rs"
            "ruby", "rb" -> "rb"
            "php" -> "php"
            "markdown", "md" -> "md"
            "groovy", "gradle" -> "gradle"
            "properties" -> "properties"
            else -> "txt"
        }
        return "snippet_${index + 1}.$ext"
    }
}

object ZipBuilder {

    fun sanitizeArchiveName(name: String): String {
        val cleaned = name.trim()
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), "_")
            .ifBlank { "project" }
        return if (cleaned.endsWith(".zip", ignoreCase = true)) cleaned else "$cleaned.zip"
    }

    fun buildZip(context: Context, archiveName: String, files: List<ParsedFile>): File {
        val zipFile = File(context.cacheDir, sanitizeArchiveName(archiveName))
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            for (file in files) {
                val idx = files.indexOf(file)
                val safePath = file.path
                    .replace("\\", "/")
                    .trimStart('/')
                    .let { if (it.contains("..")) "invalid_$idx.txt" else it }
                    .ifBlank { "file_$idx.txt" }

                val entry = ZipEntry(safePath)
                zos.putNextEntry(entry)
                zos.write(file.content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return zipFile
    }

    fun saveToDownloads(context: Context, zipFile: File, subFolder: String = "DeepSeekZip"): String {
        val fileName = zipFile.name
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + subFolder
                )
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw RuntimeException("Не удалось создать файл в Downloads")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(zipFile).use { input -> input.copyTo(out) }
            } ?: throw RuntimeException("Не удалось открыть поток записи")
            "Download/$subFolder/$fileName"
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                subFolder
            )
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, fileName)
            zipFile.copyTo(dest, overwrite = true)
            dest.absolutePath
        }
    }
}

object GitHubUploader {

    private const val API_BASE = "https://api.github.com"
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()

    fun sanitizeRepoName(name: String): String {
        val cleaned = name.trim()
            .replace(Regex("[^a-zA-Z0-9._-]"), "-")
            .replace(Regex("-+"), "-")
            .trim('-', '.')
            .ifBlank { "deepseek-project" }
        return cleaned
    }

    fun testToken(token: String): String = getUser(token)

    fun upload(
        token: String,
        repoName: String,
        isPrivate: Boolean,
        files: List<ParsedFile>
    ): String {
        val safeRepo = sanitizeRepoName(repoName)
        val username = getUser(token)
        if (!repoExists(token, username, safeRepo)) {
            createRepo(token, safeRepo, isPrivate)
        }
        for (file in files) {
            uploadFile(token, username, safeRepo, file)
        }
        return "https://github.com/$username/$safeRepo"
    }

    private fun getUser(token: String): String {
        val request = Request.Builder()
            .url("$API_BASE/user")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("Ошибка авторизации (${resp.code}): проверьте токен")
            }
            return JSONObject(resp.body!!.string()).getString("login")
        }
    }

    private fun repoExists(token: String, owner: String, repo: String): Boolean {
        val request = Request.Builder()
            .url("$API_BASE/repos/$owner/$repo")
            .header("Authorization", "Bearer $token")
            .build()
        client.newCall(request).execute().use { return it.isSuccessful }
    }

    private fun createRepo(token: String, repoName: String, isPrivate: Boolean) {
        val body = JSONObject().apply {
            put("name", repoName)
            put("private", isPrivate)
            put("auto_init", false)
        }.toString().toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url("$API_BASE/user/repos")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .post(body)
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException(
                    "Не удалось создать репозиторий (${resp.code}): ${
                        resp.body?.string()?.take(200)
                    }"
                )
            }
        }
    }

    private fun uploadFile(token: String, owner: String, repo: String, file: ParsedFile) {
        val safePath = file.path.replace("\\", "/").trimStart('/')
        val contentB64 = Base64.encodeToString(
            file.content.toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )

        var lastError: String? = null
        for (attempt in 1..3) {
            val existingSha = getFileSha(token, owner, repo, safePath)
            val json = JSONObject().apply {
                put("message", "Add/update ${file.path}")
                put("content", contentB64)
                if (existingSha != null) put("sha", existingSha)
            }
            val body = json.toString().toRequestBody("application/json".toMediaType())

            val urlBuilder = "$API_BASE/repos/$owner/$repo/contents/"
                .toHttpUrlOrNull()
                ?.newBuilder()
                ?: throw RuntimeException("Bad URL")
            safePath.split("/")
                .filter { it.isNotBlank() }
                .forEach { urlBuilder.addPathSegment(it) }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .put(body)
                .build()

            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) return
                lastError = resp.body?.string() ?: ""
                if (resp.code != 409) {
                    throw RuntimeException(
                        "Ошибка загрузки ${file.path} (${resp.code}): ${
                            lastError?.take(200)
                        }"
                    )
                }
            }
        }
        throw RuntimeException(
            "Не удалось загрузить ${file.path} после 3 попыток: ${lastError?.take(200)}"
        )
    }

    private fun getFileSha(
        token: String,
        owner: String,
        repo: String,
        path: String
    ): String? {
        val urlBuilder = "$API_BASE/repos/$owner/$repo/contents/"
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?: return null
        path.split("/")
            .filter { it.isNotBlank() }
            .forEach { urlBuilder.addPathSegment(it) }
        urlBuilder.addQueryParameter("_t", System.currentTimeMillis().toString())

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer $token")
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string() ?: return null)
            return json.optString("sha").ifBlank { null }
        }
    }
}

object NetworkHelper {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val deepSeekShareRegex = Regex("""chat\.deepseek\.com/share/([A-Za-z0-9_-]+)""")

    fun fetchTextFromUrl(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: throw RuntimeException("Некорректный URL")
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            throw RuntimeException("Поддерживаются только http/https")
        }

        val shareMatch = deepSeekShareRegex.find(url)
        if (shareMatch != null) {
            val shareId = shareMatch.groupValues[1]
            val errors = mutableListOf<String>()
            val endpoints = listOf(
                "https://chat.deepseek.com/api/v0/chat/share_conversation?share_id=$shareId",
                "https://chat.deepseek.com/api/v0/share/content?share_id=$shareId"
            )

            for (endpoint in endpoints) {
                try {
                    val jsonText = getString(
                        endpoint,
                        referer = "https://chat.deepseek.com/share/$shareId"
                    )
                    val extracted = DeepSeekShareParser.extract(jsonText)
                    if (!extracted.isNullOrBlank()) {
                        return extracted
                    }
                    errors.add("Пустой ответ от API")
                } catch (e: Throwable) {
                    errors.add(e.message ?: e.javaClass.simpleName)
                }
            }

            throw RuntimeException("Не удалось получить ответ DeepSeek: ${errors.joinToString("; ")}")
        }

        val body = getString(url, referer = null)
        val trimmed = body.trimStart()
        if (trimmed.startsWith("{")) {
            val extracted = DeepSeekShareParser.extract(body)
            if (!extracted.isNullOrBlank()) return extracted
        }
        return body
    }

    private fun getString(url: String, referer: String?): String {
        val builder = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            .header("Accept", "application/json, text/plain, */*")

        if (referer != null) {
            builder.header("Referer", referer)
            builder.header("Origin", "https://chat.deepseek.com")
        }

        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("HTTP ${resp.code}")
            }
            val body = resp.body?.string() ?: throw RuntimeException("Пустой ответ")
            if (body.length > 10_000_000) {
                throw RuntimeException("Ответ слишком большой (>10 МБ)")
            }
            return body
        }
    }
}

object DeepSeekShareParser {

    fun extract(jsonText: String): String? {
        return try {
            val root = JSONObject(jsonText)
            val parts = mutableListOf<String>()

            val messages = findMessagesArray(root)
            if (messages != null) {
                for (i in 0 until messages.length()) {
                    val msg = messages.optJSONObject(i) ?: continue
                    appendMessageMarkdown(msg, parts)
                }
            }

            if (parts.isEmpty()) {
                val fragments = mutableListOf<String>()
                findResponseFragments(root, fragments)
                parts.addAll(fragments)
            }

            if (parts.isEmpty()) {
                val codeStrings = mutableListOf<String>()
                collectStringsWithCode(root, codeStrings)
                parts.addAll(codeStrings)
            }

            if (parts.isEmpty()) {
                null
            } else {
                parts.joinToString("\n\n").trim().ifBlank { null }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun appendMessageMarkdown(msg: JSONObject, out: MutableList<String>) {
        val fragments = msg.optJSONArray("fragments")
        if (fragments != null && fragments.length() > 0) {
            var added = false
            for (j in 0 until fragments.length()) {
                val f = fragments.optJSONObject(j) ?: continue
                val type = f.optString("type").uppercase()
                if (type == "THINK" || type == "REQUEST") continue

                val content = extractAnyContent(f)
                if (!content.isNullOrBlank()) {
                    out.add(content)
                    added = true
                }
            }
            if (added) return
        }

        val role = msg.optString("role").lowercase()
        val sender = msg.optString("sender").lowercase()
        val isAssistant = role == "assistant" || sender == "assistant"
        if (isAssistant) {
            val content = extractAnyContent(msg)
            if (!content.isNullOrBlank()) out.add(content)
        }
    }

    private fun extractAnyContent(obj: JSONObject): String? {
        val direct = obj.optString("content")
        if (direct.isNotBlank()) return direct

        when (val contentObj = obj.opt("content")) {
            is JSONObject -> return extractTextFromJson(contentObj)
            is JSONArray -> return extractTextFromArray(contentObj)
        }

        for (key in listOf("text", "value", "response", "answer", "markdown", "message")) {
            val v = obj.optString(key)
            if (v.isNotBlank()) return v
        }
        return null
    }

    private fun extractTextFromJson(obj: JSONObject): String? {
        for (key in listOf("content", "text", "value", "response", "answer", "markdown")) {
            val v = obj.optString(key)
            if (v.isNotBlank()) return v
        }
        return null
    }

    private fun extractTextFromArray(arr: JSONArray): String? {
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            val text = when (item) {
                is String -> item
                is JSONObject -> extractTextFromJson(item)
                else -> null
            }
            if (!text.isNullOrBlank()) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append(text)
            }
        }
        return sb.toString().ifBlank { null }
    }

    private fun findMessagesArray(root: JSONObject): JSONArray? {
        val data = root.optJSONObject("data")
        val biz = data?.optJSONObject("biz_data") ?: root.optJSONObject("biz_data")

        val candidates = listOf(
            data?.optJSONArray("chat_messages"),
            biz?.optJSONArray("chat_messages"),
            data?.optJSONArray("messages"),
            root.optJSONArray("chat_messages"),
            root.optJSONArray("messages")
        )

        for (c in candidates) {
            if (c != null && c.length() > 0) return c
        }
        return findArrayByKeys(root, setOf("chat_messages", "messages"))
    }

    private fun findArrayByKeys(obj: JSONObject, keys: Set<String>): JSONArray? {
        val names = obj.keys()
        while (names.hasNext()) {
            val name = names.next()
            val value = obj.opt(name)

            if (name in keys && value is JSONArray && value.length() > 0) {
                return value
            }

            when (value) {
                is JSONObject -> {
                    val found = findArrayByKeys(value, keys)
                    if (found != null) return found
                }
                is JSONArray -> {
                    for (i in 0 until value.length()) {
                        val child = value.optJSONObject(i)
                        if (child != null) {
                            val found = findArrayByKeys(child, keys)
                            if (found != null) return found
                        }
                    }
                }
            }
        }
        return null
    }

    private fun findResponseFragments(obj: Any?, out: MutableList<String>) {
        when (obj) {
            is JSONObject -> {
                val type = obj.optString("type").uppercase()
                if (type == "RESPONSE" || type == "ANSWER") {
                    val c = extractAnyContent(obj)
                    if (!c.isNullOrBlank()) out.add(c)
                    return
                }
                val keys = obj.keys()
                while (keys.hasNext()) {
                    findResponseFragments(obj.opt(keys.next()), out)
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) {
                    findResponseFragments(obj.opt(i), out)
                }
            }
        }
    }

    private fun collectStringsWithCode(obj: Any?, out: MutableList<String>) {
        when (obj) {
            is JSONObject -> {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = obj.opt(key)
                    if (value is String && value.contains("```")) {
                        out.add(value)
                    } else {
                        collectStringsWithCode(value, out)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) {
                    collectStringsWithCode(obj.opt(i), out)
                }
            }
        }
    }
}