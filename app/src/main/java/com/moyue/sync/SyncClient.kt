package com.moyue.app.sync

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * 墨阅云端书库 + 进度同步客户端
 */
class SyncClient(private val context: Context) {

    companion object {
        private const val PREF_NAME = "moreader_sync"
        private const val KEY_SERVER = "sync_server"
        private const val KEY_TOKEN = "sync_token"
        private const val KEY_EMAIL = "sync_email"
        private const val KEY_PASSWORD = "sync_password"
        private const val DEFAULT_SERVER = "http://p-plus.duckdns.org:5001"
        private const val FALLBACK_SERVER = "http://powerplus.blogsyte.com:5001"

        private val JSON_MEDIA = "application/json".toMediaType()
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun getCandidateServerUrls(): List<String> {
        val current = getServerUrl().trimEnd('/')
        return if (current == DEFAULT_SERVER || current == FALLBACK_SERVER) {
            listOf(DEFAULT_SERVER, FALLBACK_SERVER)
        } else {
            listOf(current)
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 大文件专用（PDF 上传 / 转换等待可达数十分钟，普通 30s 超时不够用） */
    private val longClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(600, TimeUnit.SECONDS)
        // 写超时只管「单次写阻塞」：正常上传里每一小段都在动，不会误杀；
        // 服务端不读（接收窗口收 0）时 60 秒内必失败，交给看门狗/换线逻辑救。
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    // ── 认证状态 ──────────────────────────────────────

    fun getServerUrl(): String = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
    fun getToken(): String? = prefs.getString(KEY_TOKEN, null)
    fun getEmail(): String? = prefs.getString(KEY_EMAIL, null)
    fun getSavedPassword(): String? = prefs.getString(KEY_PASSWORD, null)
    fun isLoggedIn(): Boolean = getToken() != null || (!getEmail().isNullOrBlank() && !getSavedPassword().isNullOrBlank())

    fun saveLogin(token: String, email: String, password: String? = null) {
        val editor = prefs.edit()
            .putString(KEY_TOKEN, token)
            .putString(KEY_EMAIL, email)
        if (password != null) {
            editor.putString(KEY_PASSWORD, password)
        }
        editor.apply()
    }

    fun logout() {
        prefs.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_EMAIL)
            .remove(KEY_PASSWORD)
            .apply()
    }

    // ── HTTP 辅助 ─────────────────────────────────────

    private suspend fun api(
        method: String,
        path: String,
        body: String? = null,
        auth: Boolean = true,
        canRetryAuth: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        var lastException: Exception? = null
        for (server in getCandidateServerUrls()) {
            try {
                val url = server.trimEnd('/') + path
                val req = Request.Builder().url(url).method(method, body?.toRequestBody(JSON_MEDIA))
                if (auth) {
                    var token = getToken()
                    if (token == null) {
                        // 尝试用保存的密码静默重新登录
                        val email = getEmail()
                        val pass = getSavedPassword()
                        if (!email.isNullOrBlank() && !pass.isNullOrBlank()) {
                            val reloginResult = login(email, pass)
                            token = reloginResult.getOrNull()
                        }
                    }
                    if (token == null) return@withContext Result.failure(Exception("未登录"))
                    req.addHeader("Authorization", "Bearer $token")
                }
                val resp = client.newCall(req.build()).execute()
                val respBody = resp.body?.string() ?: ""

                // 如果遇到 401 Unauthorized 且支持重试，尝试静默重新登录一次
                if (resp.code == 401 && auth && canRetryAuth) {
                    val email = getEmail()
                    val pass = getSavedPassword()
                    if (!email.isNullOrBlank() && !pass.isNullOrBlank()) {
                        val relogin = login(email, pass)
                        if (relogin.isSuccess) {
                            return@withContext api(method, path, body, auth, canRetryAuth = false)
                        }
                    }
                }

                if (resp.isSuccessful) {
                    return@withContext Result.success(respBody)
                } else if (resp.code in 500..599) {
                    lastException = Exception("HTTP ${resp.code}: $respBody")
                    continue
                } else {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}: $respBody"))
                }
            } catch (e: Exception) {
                lastException = e
            }
        }
        Result.failure(lastException ?: Exception("Network request failed"))
    }

    // ── 登录 ──────────────────────────────────────────

    suspend fun login(email: String, password: String): Result<String> {
        val body = """{"email":"$email","password":"$password"}"""
        val result = api("POST", "/sync/auth/login", body, auth = false, canRetryAuth = false)
        return result.map { json ->
            val obj = JSONObject(json)
            val token = obj.getString("token")
            saveLogin(token, email, password)
            token
        }
    }

    // ── 书库 ──────────────────────────────────────────

    data class BookInfo(
        val id: Int,
        val title: String,
        val author: String,
        val fileSize: Long,
        val createdAt: String,
        val hasCover: Boolean = false,
    )

    suspend fun listBooks(): Result<List<BookInfo>> {
        return api("GET", "/sync/books").map { json ->
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val b = arr.getJSONObject(i)
                BookInfo(
                    id = b.getInt("id"),
                    title = b.optString("title", ""),
                    author = b.optString("author", ""),
                    fileSize = b.optLong("file_size", 0),
                    createdAt = b.optString("created_at", ""),
                    hasCover = b.optBoolean("has_cover", false),
                )
            }
        }
    }

    /** 云端书库封面小图（带本地磁盘缓存，命中即秒开） */
    fun coverCacheFile(bookId: Int): File =
        File(File(context.cacheDir, "cloud_covers").apply { mkdirs() }, "$bookId.jpg")

    suspend fun fetchBookCover(bookId: Int, force: Boolean = false): ByteArray? = withContext(Dispatchers.IO) {
        val cacheFile = coverCacheFile(bookId)
        if (!force && cacheFile.exists() && cacheFile.length() > 0) {
            return@withContext runCatching { cacheFile.readBytes() }.getOrNull()
        }
        var lastException: Exception? = null
        for (server in getCandidateServerUrls()) {
            try {
                val url = "${server.trimEnd('/')}/sync/books/$bookId/cover"
                val req = Request.Builder().url(url)
                    .addHeader("Authorization", "Bearer ${getToken() ?: ""}")
                    .get()
                    .build()
                val resp = client.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bytes = resp.body?.bytes()
                    if (bytes != null && bytes.isNotEmpty()) {
                        runCatching { cacheFile.writeBytes(bytes) }
                        return@withContext bytes
                    }
                    return@withContext null
                }
                if (resp.code in 500..599) {
                    lastException = Exception("HTTP ${resp.code}")
                    continue
                }
                return@withContext null
            } catch (e: Exception) {
                lastException = e
            }
        }
        Log.w("Sync", "取封面失败 book=$bookId", lastException)
        null
    }

    class PdfConvertException(val code: String, val serverDetail: String) : Exception(serverDetail)

    data class PdfConvertResult(
        val epub: ByteArray,
        val pages: Int,
        val chapters: Int,
        val paragraphs: Int,
        val chars: Int,
        val title: String,
        val author: String,
    )

    /**
     * TXT → 墨阅流式精读本 EPUB（服务端转换：编码自动识别 + 智能分章）
     * 失败时若服务端给出可识别错误码，抛 PdfConvertException(code = not_text/empty/too_large/login_required)
     */
    suspend fun convertTxtToEpub(
        txtFile: File,
        title: String? = null,
        author: String? = null,
    ): Result<PdfConvertResult> = withContext(Dispatchers.IO) {
        if (!txtFile.exists()) return@withContext Result.failure(PdfConvertException("missing", "文件不存在"))
        if (!isLoggedIn()) return@withContext Result.failure(PdfConvertException("login_required", "未登录"))

        var lastException: Exception? = null
        for (server in getCandidateServerUrls()) {
            try {
                val url = "${server.trimEnd('/')}/sync/txt/convert"
                val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file", txtFile.name,
                        txtFile.asRequestBody("text/plain".toMediaType()),
                    )
                if (!title.isNullOrBlank()) builder.addFormDataPart("title", title)
                if (!author.isNullOrBlank()) builder.addFormDataPart("author", author)
                val req = Request.Builder().url(url)
                    .addHeader("Authorization", "Bearer ${getToken() ?: ""}")
                    .post(builder.build())
                    .build()
                val resp = longClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    if (bytes.isEmpty()) {
                        return@withContext Result.failure(PdfConvertException("empty", "转换结果为空"))
                    }
                    val decodedTitle = runCatching {
                        String(android.util.Base64.decode(resp.header("X-Moreader-Title") ?: "", android.util.Base64.DEFAULT))
                    }.getOrDefault(title ?: txtFile.nameWithoutExtension)
                    val decodedAuthor = runCatching {
                        String(android.util.Base64.decode(resp.header("X-Moreader-Author") ?: "", android.util.Base64.DEFAULT))
                    }.getOrDefault(author ?: "")
                    return@withContext Result.success(
                        PdfConvertResult(
                            epub = bytes,
                            pages = 0,
                            chapters = resp.header("X-Moreader-Chapters")?.toIntOrNull() ?: 0,
                            paragraphs = resp.header("X-Moreader-Paragraphs")?.toIntOrNull() ?: 0,
                            chars = resp.header("X-Moreader-Chars")?.toIntOrNull() ?: 0,
                            title = decodedTitle,
                            author = decodedAuthor,
                        )
                    )
                }
                val bodyText = resp.body?.string() ?: ""
                val code = runCatching { JSONObject(bodyText).optString("code", "") }.getOrDefault("")
                val detail = runCatching { JSONObject(bodyText).optString("detail", bodyText) }.getOrDefault(bodyText)
                if (resp.code == 401) {
                    return@withContext Result.failure(PdfConvertException("login_required", detail))
                }
                if (resp.code in 400..499) {
                    return@withContext Result.failure(
                        PdfConvertException(code.ifBlank { "failed" }, detail)
                    )
                }
                lastException = PdfConvertException(code, "HTTP ${resp.code}: $detail")
            } catch (e: Exception) {
                lastException = e
            }
        }
        Result.failure(lastException ?: PdfConvertException("failed", "网络请求失败"))
    }

    // ── 上传书籍 ──────────────────────────────────────
    suspend fun uploadBook(bookId: String): Result<Int> = withContext(Dispatchers.IO) {
        val book = com.moyue.app.data.BookDatabase.getInstance(context)
            .bookDao().getBook(bookId) ?: return@withContext Result.failure(Exception("找不到书籍"))
        val file = File(book.filePath)
        if (!file.exists()) return@withContext Result.failure(Exception("文件不存在"))

        var lastException: Exception? = null
        for (server in getCandidateServerUrls()) {
            try {
                val url = "${server.trimEnd('/')}/sync/books/upload"
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("file", "${book.title}.epub",
                        file.asRequestBody("application/epub+zip".toMediaType()))
                    .addFormDataPart("title", book.title)
                    .addFormDataPart("author", book.author)
                    .build()
                val req = Request.Builder().url(url)
                    .addHeader("Authorization", "Bearer ${getToken() ?: ""}")
                    .post(body)
                    .build()
                val resp = client.newCall(req).execute()
                val respBody = resp.body?.string() ?: ""
                if (resp.isSuccessful) {
                    val serverId = JSONObject(respBody).optInt("id", -1)
                    Log.i("Sync", "上传成功: ${book.title} (server_id=$serverId)")
                    return@withContext Result.success(serverId)
                } else if (resp.code in 500..599) {
                    lastException = Exception("HTTP ${resp.code}: $respBody")
                    continue
                } else {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}: $respBody"))
                }
            } catch (e: Exception) {
                lastException = e
            }
        }
        Log.e("Sync", "上传失败", lastException)
        Result.failure(lastException ?: Exception("上传失败"))
    }

    /** 上传书籍 + 推送元数据（书签+高亮+进度）一步完成 */
    suspend fun uploadBookWithMetadata(bookId: String, repo: com.moyue.app.data.BookRepository): Result<String> {
        val serverIdResult = uploadBook(bookId)
        if (serverIdResult.isFailure) return Result.failure(serverIdResult.exceptionOrNull()!!)
        val serverId = serverIdResult.getOrThrow()
        val book = com.moyue.app.data.BookDatabase.getInstance(context)
            .bookDao().getBook(bookId) ?: return Result.success("已上传（元数据跳过：找不到本地书）")
        val bms = repo.getBookmarksOnce(bookId).map { bm ->
            BookmarkSync(bm.chapterIndex, bm.chapterTitle, bm.paragraphIndex, bm.paragraphText, bm.progress, bm.createdAt)
        }
        val hls = repo.getHighlightsOnce(bookId).map { hl ->
            HighlightSync(hl.chapterIndex, hl.startParagraph, hl.startOffset, hl.endParagraph, hl.endOffset, hl.text, hl.note, hl.color, hl.createdAt)
        }
        return pushBookMetadata(serverId, book, bms, hls).map { "已上传（含元数据）" }
    }

    /**
     * 【新增】只推送笔记（书签+高亮+进度），不重传书籍文件。
     * 使用场景：
     *  1) 书已在云端，用户只想把本地新记的书签/高亮同步上去；
     *  2) 阅读中途随时「同步到云端」；
     *  3) 批量补传历史笔记。
     * 书名匹配由服务端做宽松归一化，未匹配会返回 warnings。
     */
    suspend fun pushMetadataOnly(bookId: String, repo: com.moyue.app.data.BookRepository): Result<PushResult> {
        val book = com.moyue.app.data.BookDatabase.getInstance(context)
            .bookDao().getBook(bookId) ?: return Result.failure(Exception("找不到本地书籍"))
        val bms = repo.getBookmarksOnce(bookId).map { bm ->
            BookmarkSync(bm.chapterIndex, bm.chapterTitle, bm.paragraphIndex, bm.paragraphText, bm.progress, bm.createdAt)
        }
        val hls = repo.getHighlightsOnce(bookId).map { hl ->
            HighlightSync(hl.chapterIndex, hl.startParagraph, hl.startOffset, hl.endParagraph, hl.endOffset, hl.text, hl.note, hl.color, hl.createdAt)
        }
        val body = JSONObject().apply { put("books", JSONArray().put(buildPushItem(book, bms, hls))) }.toString()
        android.util.Log.i("Sync", "pushMetadataOnly 发送: title=${book.title} bm=${bms.size} hl=${hls.size} bytes=${body.length}")
        return api("POST", "/sync/push", body).map { json ->
            val obj = runCatching { JSONObject(json) }.getOrNull()
            val synced = obj?.optJSONObject("synced")
            val warns = mutableListOf<String>()
            obj?.optJSONArray("warnings")?.let { arr ->
                for (i in 0 until arr.length()) warns.add(arr.optString(i, ""))
            }
            PushResult(
                bookmarks = synced?.optInt("bookmarks", 0) ?: 0,
                highlights = synced?.optInt("highlights", 0) ?: 0,
                progress = synced?.optInt("progress", 0) ?: 0,
                warnings = warns,
            )
        }
    }

    /** 【新增】批量补传：把本地所有书的笔记推到云端（书在不在云端都能补） */
    suspend fun pushAllMetadataOnly(repo: com.moyue.app.data.BookRepository): Result<PushResult> {
        val books = repo.getAllBooksOnce()
        val items = JSONArray()
        var localBm = 0
        var localHl = 0
        for (book in books) {
            val bms = repo.getBookmarksOnce(book.id).map { bm ->
                BookmarkSync(bm.chapterIndex, bm.chapterTitle, bm.paragraphIndex, bm.paragraphText, bm.progress, bm.createdAt)
            }
            val hls = repo.getHighlightsOnce(book.id).map { hl ->
                HighlightSync(hl.chapterIndex, hl.startParagraph, hl.startOffset, hl.endParagraph, hl.endOffset, hl.text, hl.note, hl.color, hl.createdAt)
            }
            localBm += bms.size
            localHl += hls.size
            items.put(buildPushItem(book, bms, hls))
        }
        val body = JSONObject().apply { put("books", items) }.toString()
        return api("POST", "/sync/push", body).map { json ->
            val obj = runCatching { JSONObject(json) }.getOrNull()
            val synced = obj?.optJSONObject("synced")
            val warns = mutableListOf<String>()
            obj?.optJSONArray("warnings")?.let { arr ->
                for (i in 0 until arr.length()) warns.add(arr.optString(i, ""))
            }
            PushResult(
                bookmarks = synced?.optInt("bookmarks", 0) ?: 0,
                highlights = synced?.optInt("highlights", 0) ?: 0,
                progress = synced?.optInt("progress", 0) ?: 0,
                warnings = warns,
                localBookmarks = localBm,
                localHighlights = localHl,
            )
        }
    }

    /** 推送结果 */
    data class PushResult(
        val bookmarks: Int = 0,
        val highlights: Int = 0,
        val progress: Int = 0,
        val warnings: List<String> = emptyList(),
        val localBookmarks: Int = 0,
        val localHighlights: Int = 0,
    )

    suspend fun downloadBook(bookId: Int, destFile: File): Result<File> = withContext(Dispatchers.IO) {
        var lastException: Exception? = null
        for (server in getCandidateServerUrls()) {
            try {
                val url = "${server.trimEnd('/')}/sync/books/$bookId/download"
                val req = Request.Builder().url(url)
                    .addHeader("Authorization", "Bearer ${getToken() ?: ""}")
                    .build()
                val resp = client.newCall(req).execute()
                if (!resp.isSuccessful) {
                    lastException = Exception("HTTP ${resp.code}")
                    continue
                }
                val body = resp.body ?: continue
                val bytes = body.bytes()
                FileOutputStream(destFile).use { it.write(bytes) }
                android.util.Log.i("Sync", "下载书籍: ${destFile.name} (${bytes.size} bytes)")
                return@withContext Result.success(destFile)
            } catch (e: Exception) {
                lastException = e
            }
        }
        Result.failure(lastException ?: Exception("下载失败"))
    }

    suspend fun deleteCloudBook(bookId: Int): Result<String> = withContext(Dispatchers.IO) {
        try {
            val url = "${getServerUrl().trimEnd('/')}/sync/books/$bookId"
            val req = Request.Builder().url(url)
                .delete()
                .addHeader("Authorization", "Bearer ${getToken() ?: ""}")
                .build()
            val resp = client.newCall(req).execute()
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    Exception("HTTP ${resp.code}: ${resp.body?.string() ?: ""}")
                )
            }
            val body = resp.body!!.string()
            val obj = JSONObject(body)
            Result.success(obj.optString("detail", "已删除"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ── 同步元数据（书签+高亮+进度） ────────────────────

    data class BookmarkSync(
        val chapterIndex: Int,
        val chapterTitle: String?,
        val paragraphIndex: Int,
        val paragraphText: String?,
        val progress: Float,
        val createdAt: Long,
    )

    data class HighlightSync(
        val chapterIndex: Int,
        val startParagraph: Int,
        val startOffset: Int,
        val endParagraph: Int,
        val endOffset: Int,
        val text: String,
        val note: String?,
        val color: Int,
        val createdAt: Long,
    )

    /** 上传单本书的元数据到服务器（上传书籍后调用） */
    suspend fun pushBookMetadata(serverBookId: Int, book: com.moyue.app.data.models.Book,
                                 bookmarks: List<BookmarkSync>, highlights: List<HighlightSync>): Result<String> {
        val body = buildMetadataBody(book, bookmarks, highlights)
        return api("POST", "/sync/books/$serverBookId/metadata", body)
    }

    /** 从服务器拉取单本书的元数据 */
    suspend fun pullBookMetadata(serverBookId: Int): Result<String> {
        return api("GET", "/sync/books/$serverBookId/metadata")
    }

    /**
     * 【新增】合并式拉取单本书的笔记（书已在本地时使用）。
     * 规则（梁老师拍板）：
     *  - 进度：取更靠后的那一个（云端 > 本地才更新，不倒退）
     *  - 书签：按「章节+段落+文字」严格判重，只补本地没有的
     *  - 高亮：按「章节+起止段落+起止偏移+文字」严格判重，只补本地没有的
     * 不删除任何本地数据，只做加法。
     */
    suspend fun mergeMetadataForLocalBook(
        localBookId: String,
        repo: com.moyue.app.data.BookRepository,
        cloudTitle: String,
    ): Result<MergeResult> {
        // 1) 找云端对应书籍 id（宽松匹配）
        val books = listBooks().getOrElse { return Result.failure(it) }
        val norm = ::normalizeTitle
        val target = books.find { it.title == cloudTitle }
            ?: books.find { norm(it.title) == norm(cloudTitle) }
            ?: return Result.failure(Exception("云端未找到同名书籍：$cloudTitle"))

        // 2) 拉元数据
        val metaJson = pullBookMetadata(target.id).getOrElse { return Result.failure(it) }
        val obj = runCatching { JSONObject(metaJson) }.getOrNull()
            ?: return Result.failure(Exception("云端元数据解析失败"))

        val localBook = repo.getBook(localBookId) ?: return Result.failure(Exception("找不到本地书籍"))

        var addedBm = 0
        var addedHl = 0
        var progressUpdated = false
        var cloudPct = 0f

        // 3) 进度：取靠后
        if (obj.has("progress") && !obj.isNull("progress")) {
            val p = obj.getJSONObject("progress")
            cloudPct = p.optDouble("percentage", 0.0).toFloat()
            if (cloudPct > localBook.currentProgress) {
                repo.updateProgress(
                    localBookId,
                    p.optString("chapter_href", null),
                    p.optInt("chapter_index", 0),
                    cloudPct,
                    null,
                    p.optInt("paragraph_index", 0),
                    localBook.themeId, localBook.fontSize,
                )
                progressUpdated = true
            }
        }

        // 4) 书签：严格判重（章节+段落+文字）
        val existingBm = repo.getBookmarksOnce(localBookId)
        val bmKeys = existingBm.map { bmKey(it.chapterIndex, it.paragraphIndex, it.paragraphText ?: "") }.toMutableSet()
        if (obj.has("bookmarks")) {
            val arr = obj.getJSONArray("bookmarks")
            val toAdd = mutableListOf<com.moyue.app.data.models.Bookmark>()
            for (j in 0 until arr.length()) {
                val b = arr.getJSONObject(j)
                val ci = b.optInt("chapter_index", 0)
                val pi = b.optInt("paragraph_index", 0)
                val pt = b.optString("paragraph_text", "")
                val key = bmKey(ci, pi, pt)
                if (bmKeys.contains(key)) continue
                bmKeys.add(key)
                toAdd.add(
                    com.moyue.app.data.models.Bookmark(
                        bookId = localBookId,
                        chapterIndex = ci,
                        chapterTitle = b.optString("chapter_title", null),
                        paragraphIndex = pi,
                        paragraphText = pt,
                        progress = b.optDouble("progress", 0.0).toFloat(),
                        createdAt = b.optLong("created_at", System.currentTimeMillis()),
                    )
                )
            }
            if (toAdd.isNotEmpty()) {
                repo.importBookmarks(toAdd)
                addedBm = toAdd.size
            }
        }

        // 5) 高亮：严格判重（章节+起止段落+起止偏移+文字）
        val existingHl = repo.getHighlightsOnce(localBookId)
        val hlKeys = existingHl.map {
            hlKey(it.chapterIndex, it.startParagraph, it.startOffset, it.endParagraph, it.endOffset, it.text)
        }.toMutableSet()
        if (obj.has("highlights")) {
            val arr = obj.getJSONArray("highlights")
            val toAdd = mutableListOf<com.moyue.app.data.models.Highlight>()
            for (j in 0 until arr.length()) {
                val h = arr.getJSONObject(j)
                val ci = h.optInt("chapter_index", 0)
                val sp = h.optInt("start_paragraph", 0)
                val so = h.optInt("start_offset", 0)
                val ep = h.optInt("end_paragraph", 0)
                val eo = h.optInt("end_offset", 0)
                val tx = h.optString("text", "")
                val key = hlKey(ci, sp, so, ep, eo, tx)
                if (hlKeys.contains(key)) continue
                hlKeys.add(key)
                toAdd.add(
                    com.moyue.app.data.models.Highlight(
                        bookId = localBookId,
                        chapterIndex = ci,
                        startParagraph = sp,
                        startOffset = so,
                        endParagraph = ep,
                        endOffset = eo,
                        text = tx,
                        note = h.optString("note", null).takeIf { it?.isNotBlank() == true },
                        color = h.optInt("color", 0xFFFFFF00.toInt()),
                        createdAt = h.optLong("created_at", System.currentTimeMillis()),
                    )
                )
            }
            if (toAdd.isNotEmpty()) {
                repo.importHighlights(toAdd)
                addedHl = toAdd.size
            }
        }

        return Result.success(
            MergeResult(
                addedBookmarks = addedBm,
                addedHighlights = addedHl,
                progressUpdated = progressUpdated,
                cloudProgress = cloudPct,
                localProgressBefore = localBook.currentProgress,
            )
        )
    }

    /** 合并拉取结果 */
    data class MergeResult(
        val addedBookmarks: Int,
        val addedHighlights: Int,
        val progressUpdated: Boolean,
        val cloudProgress: Float,
        val localProgressBefore: Float,
    )

    /** 书名归一化（与 Python 端 _norm_title 保持一致） */
    fun normalizeTitle(t: String?): String {
        if (t.isNullOrBlank()) return ""
        val sb = StringBuilder()
        for (ch in t) {
            val code = ch.code
            when {
                code == 0x3000 -> sb.append(' ')
                code in 0xFF01..0xFF5E -> sb.append((code - 0xFEE0).toChar())
                else -> sb.append(ch)
            }
        }
        var s = sb.toString().lowercase()
        for (ch in "《》〈〉「」『』\"'“”‘’()（）[]【】<>.,:;!?、，。：；！？-_—…·\u3000 ") {
            s = s.replace(ch.toString(), "")
        }
        return s.trim()
    }

    private fun bmKey(chapterIndex: Int, paragraphIndex: Int, text: String): String =
        "$chapterIndex|$paragraphIndex|${text.trim()}"

    private fun hlKey(ci: Int, sp: Int, so: Int, ep: Int, eo: Int, text: String): String =
        "$ci|$sp|$so|$ep|$eo|${text.trim()}"

    /** 全量推送：将所有本地书的进度+书签+高亮推到服务器（按标题+作者匹配） */
    suspend fun pushAllMetadata(repo: com.moyue.app.data.BookRepository): Result<String> {
        val books = repo.getAllBooksOnce()
        val items = JSONArray()
        for (book in books) {
            val bms = repo.getBookmarksOnce(book.id).map { bm ->
                BookmarkSync(bm.chapterIndex, bm.chapterTitle, bm.paragraphIndex, bm.paragraphText, bm.progress, bm.createdAt)
            }
            val hls = repo.getHighlightsOnce(book.id).map { hl ->
                HighlightSync(hl.chapterIndex, hl.startParagraph, hl.startOffset, hl.endParagraph, hl.endOffset, hl.text, hl.note, hl.color, hl.createdAt)
            }
            items.put(buildPushItem(book, bms, hls))
        }
        val body = JSONObject().apply { put("books", items) }.toString()
        return api("POST", "/sync/push", body)
    }

    /** 上传到云端：本地数据覆盖云端（DELETE-INSERT 语义，删了的就删了） */
    suspend fun uploadToCloud(repo: com.moyue.app.data.BookRepository): Result<String> {
        val pushResult = pushAllMetadata(repo)
        return pushResult.map { "上传完成" }
    }

    /** 从云端下载：云端数据完全覆盖本地（书签+高亮+进度，进度取大值） */
    suspend fun downloadFromCloud(repo: com.moyue.app.data.BookRepository): Result<String> {
        // 1) 拉取云端数据
        val pullResult = api("GET", "/sync/pull")
        if (pullResult.isFailure) return pullResult.map { "" }
        val pullJson = pullResult.getOrThrow()
        val obj = JSONObject(pullJson)
        val items = obj.optJSONArray("books")

        if (items == null || items.length() == 0) {
            return Result.success("下载完成：云端无数据")  // internal, shown as syncResult
        }

        // 2) 读取本地所有书
        val localBooks = repo.getAllBooksOnce()
        var progressUpdated = 0
        var bmCount = 0
        var hlCount = 0

        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val title = item.optString("title", "")
            if (title.isBlank()) continue
            val localBook = localBooks.find { it.title == title }
            if (localBook == null) continue

            // ── 进度：取大值 ──
            if (item.has("progress") && !item.isNull("progress")) {
                val p = item.getJSONObject("progress")
                val cloudPct = p.optDouble("percentage", 0.0).toFloat()
                if (cloudPct > localBook.currentProgress) {
                    repo.updateProgress(localBook.id,
                        p.optString("chapter_href", null),
                        p.optInt("chapter_index", 0),
                        cloudPct, null,
                        p.optInt("paragraph_index", 0),
                        localBook.themeId, localBook.fontSize)
                    progressUpdated++
                }
            }

            // ── 书签：删除全部本地 → 写入全部云端 ──
            val oldBms = repo.getBookmarksOnce(localBook.id)
            for (bm in oldBms) {
                repo.deleteBookmark(bm.id)
            }
            if (item.has("bookmarks")) {
                val bmsArr = item.getJSONArray("bookmarks")
                val newBms = mutableListOf<com.moyue.app.data.models.Bookmark>()
                for (j in 0 until bmsArr.length()) {
                    val b = bmsArr.getJSONObject(j)
                    newBms.add(com.moyue.app.data.models.Bookmark(
                        bookId = localBook.id,
                        chapterIndex = b.optInt("chapter_index", 0),
                        chapterTitle = b.optString("chapter_title", null),
                        paragraphIndex = b.optInt("paragraph_index", 0),
                        paragraphText = b.optString("paragraph_text", ""),
                        progress = b.optDouble("progress", 0.0).toFloat(),
                        createdAt = b.optLong("created_at", System.currentTimeMillis()),
                    ))
                }
                if (newBms.isNotEmpty()) {
                    repo.importBookmarks(newBms)
                    bmCount += newBms.size
                }
            }

            // ── 高亮：删除全部本地 → 写入全部云端 ──
            val oldHls = repo.getHighlightsOnce(localBook.id)
            for (hl in oldHls) {
                repo.deleteHighlightById(hl.id)
            }
            if (item.has("highlights")) {
                val hlsArr = item.getJSONArray("highlights")
                val newHls = mutableListOf<com.moyue.app.data.models.Highlight>()
                for (j in 0 until hlsArr.length()) {
                    val h = hlsArr.getJSONObject(j)
                    newHls.add(com.moyue.app.data.models.Highlight(
                        bookId = localBook.id,
                        chapterIndex = h.optInt("chapter_index", 0),
                        startParagraph = h.optInt("start_paragraph", 0),
                        startOffset = h.optInt("start_offset", 0),
                        endParagraph = h.optInt("end_paragraph", 0),
                        endOffset = h.optInt("end_offset", 0),
                        text = h.optString("text", ""),
                        note = h.optString("note", null),
                        color = h.optInt("color", 0xFFFFFF00.toInt()),
                        createdAt = h.optLong("created_at", System.currentTimeMillis()),
                    ))
                }
                if (newHls.isNotEmpty()) {
                    repo.importHighlights(newHls)
                    hlCount += newHls.size
                }
            }
        }

        val parts = mutableListOf("下载完成")
        if (progressUpdated > 0) parts.add("${progressUpdated}本进度已更新")
        if (bmCount > 0) parts.add("${bmCount}条书签")
        if (hlCount > 0) parts.add("${hlCount}条高亮")
        return Result.success(parts.joinToString("，"))
    }

    // ── 构建 JSON 辅助 ─────────────────────────────────

    private fun buildMetadataBody(book: com.moyue.app.data.models.Book,
                                   bookmarks: List<BookmarkSync>, highlights: List<HighlightSync>): String {
        return buildPushItem(book, bookmarks, highlights).toString()
    }

    private fun buildPushItem(book: com.moyue.app.data.models.Book,
                               bookmarks: List<BookmarkSync>, highlights: List<HighlightSync>): JSONObject {
        // 防御：NaN / Infinity 会让 org.json 抛 JSONException，整次同步失败
        fun safeFloat(v: Float): Double =
            if (v.isNaN() || v.isInfinite()) 0.0 else v.toDouble()
        return JSONObject().apply {
            put("title", book.title)
            put("author", book.author ?: "")
            put("progress", JSONObject().apply {
                put("chapter_index", book.currentChapterIndex)
                put("chapter_href", book.currentChapterHref ?: "")
                put("paragraph_index", book.currentParagraphIndex)
                put("percentage", safeFloat(book.currentProgress))
            })
            put("bookmarks", JSONArray(bookmarks.map { bm ->
                JSONObject().apply {
                    put("chapter_index", bm.chapterIndex)
                    put("chapter_title", bm.chapterTitle ?: "")
                    put("paragraph_index", bm.paragraphIndex)
                    put("paragraph_text", bm.paragraphText ?: "")
                    put("progress", safeFloat(bm.progress))
                    put("created_at", bm.createdAt)
                }
            }))
            put("highlights", JSONArray(highlights.map { hl ->
                JSONObject().apply {
                    put("chapter_index", hl.chapterIndex)
                    put("start_paragraph", hl.startParagraph)
                    put("start_offset", hl.startOffset)
                    put("end_paragraph", hl.endParagraph)
                    put("end_offset", hl.endOffset)
                    put("text", hl.text ?: "")
                    put("note", hl.note ?: "")
                    put("color", hl.color)
                    put("created_at", hl.createdAt)
                }
            }))
        }
    }
}
