package com.moyue.app.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.moyue.app.data.BookRepository
import com.moyue.app.data.models.Book
import com.moyue.app.sync.SyncClient
import com.moyue.util.TxtConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 合并后的书架条目：本地书（深色）或云端独有（浅色） */
data class LibraryItem(
    val localBook: Book? = null,          // 非空表示本地存在
    val cloudInfo: SyncClient.BookInfo? = null,  // 非空表示云端存在
) {
    val title: String get() = localBook?.title ?: cloudInfo?.title ?: ""
    val author: String get() = localBook?.author ?: cloudInfo?.author ?: ""
    val isCloudOnly: Boolean get() = localBook == null && cloudInfo != null
    val isLocalOnly: Boolean get() = localBook != null && cloudInfo == null
    val isOnBoth: Boolean get() = localBook != null && cloudInfo != null
    val lastReadOrAdded: Long get() = localBook?.lastReadAt ?: localBook?.addedAt ?: 0L
    val progress: Float get() = localBook?.currentProgress ?: 0f
}

enum class BookSortOrder {
    RECENT,      // 最近阅读 / 最新添加
    TITLE,       // 书名 A-Z
    AUTHOR,      // 作者名
    PROGRESS,    // 阅读进度
}


class LibraryViewModel(
    private val repository: BookRepository,
) : ViewModel() {

    init {
        repairMissingCovers()
    }

    /** 检查所有书籍，自动静默补齐缺失的封面（例如存量书籍或此前未抽到封面的书） */
    fun repairMissingCovers() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val allBooks = repository.getAllBooksOnce()
                var repairedCount = 0
                for (book in allBooks) {
                    val coverExists = !book.coverPath.isNullOrBlank() && File(book.coverPath).exists()
                    if (!coverExists) {
                        val newCover = repository.extractCover(book.id)
                        if (newCover != null) {
                            repository.updateBookCover(book.id, newCover)
                            repairedCount++
                            android.util.Log.d("CoverRepair", "Auto-repaired cover for: ${book.title}")
                        }
                    }
                }
                if (repairedCount > 0) {
                    android.util.Log.i("CoverRepair", "Successfully repaired $repairedCount book covers")
                }
            } catch (e: Exception) {
                android.util.Log.e("CoverRepair", "Failed to repair missing covers", e)
            }
        }
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    /** 搜索激活状态 — 持久化到 ViewModel，避免导航回来丢失 */
    private val _isSearchActive = MutableStateFlow(false)
    val isSearchActive: StateFlow<Boolean> = _isSearchActive

    val books: StateFlow<List<Book>> = repository.getAllBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _cloudBooks = MutableStateFlow<List<SyncClient.BookInfo>>(emptyList())
    val cloudBooks: StateFlow<List<SyncClient.BookInfo>> = _cloudBooks

    // Upload progress state
    private val _uploadProgress = MutableStateFlow(0)
    val uploadProgress: StateFlow<Int> = _uploadProgress
    private val _uploadTotal = MutableStateFlow(0)
    val uploadTotal: StateFlow<Int> = _uploadTotal
    private val _isUploading = MutableStateFlow(false)
    val isUploading: StateFlow<Boolean> = _isUploading

    private val _sortOrder = MutableStateFlow(BookSortOrder.RECENT)
    val sortOrder: StateFlow<BookSortOrder> = _sortOrder

    fun setSortOrder(order: BookSortOrder) {
        _sortOrder.value = order
    }

    /** 合并本地+云端书架，根据所选排序方式排序 */
    val mergedItems: StateFlow<List<LibraryItem>> = combine(books, _cloudBooks, _searchQuery, _sortOrder) { localBooks, cloudBooks, query, sort ->
        val localTitles = localBooks.map { it.title }.toMutableSet()

        val items = mutableListOf<LibraryItem>()

        // 1) 本地已有的书
        for (book in localBooks) {
            val cloudMatch = cloudBooks.find { it.title == book.title }
            if (cloudMatch != null) localTitles.remove(book.title) // 匹配上了就不算云端独有
            items.add(LibraryItem(localBook = book, cloudInfo = cloudMatch))
        }

        // 2) 云端独有（本地没有的）
        for (cb in cloudBooks) {
            if (cb.title in localTitles) {
                items.add(LibraryItem(cloudInfo = cb))
            }
        }

        // 3) 排序规则
        val sortedItems = when (sort) {
            BookSortOrder.RECENT -> items.sortedWith(
                compareByDescending<LibraryItem> { it.localBook != null } // 本地书优先于纯云端书
                    .thenByDescending { it.lastReadOrAdded }
            )
            BookSortOrder.TITLE -> items.sortedWith(
                compareBy(java.text.Collator.getInstance(java.util.Locale.CHINA)) { it.title }
            )
            BookSortOrder.AUTHOR -> items.sortedWith(
                compareBy(java.text.Collator.getInstance(java.util.Locale.CHINA)) { it.author }
            )
            BookSortOrder.PROGRESS -> items.sortedWith(
                compareByDescending<LibraryItem> { it.progress }
                    .thenByDescending { it.lastReadOrAdded }
            )
        }

        // 4) 搜索过滤
        if (query.isNotBlank()) {
            sortedItems.filter { it.title.contains(query, ignoreCase = true) || it.author.contains(query, ignoreCase = true) }
        } else sortedItems
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 从服务器加载云端书库清单 */
    fun loadCloudBooks(syncClient: SyncClient) {
        viewModelScope.launch {
            syncClient.listBooks().onSuccess { books ->
                _cloudBooks.value = books
            }
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
        _isSearchActive.value = true
    }

    fun setSearchActive(active: Boolean) {
        _isSearchActive.value = active
        if (!active) {
            _searchQuery.value = ""
        }
    }

    fun importBook(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val book = repository.importBook(uri)
                val coverPath = repository.extractCover(book.id)
                if (coverPath != null) {
                    repository.updateBookCover(book.id, coverPath)
                }
                // 如果 importBook 返回的是已存在的书（去重），提示用户
                if (repository.isRecentDuplicate) {
                    android.widget.Toast.makeText(context,
                        context.getString(com.moyue.app.R.string.import_duplicate_skip, book.title),
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    // ── TXT / 压缩包导入（v1.1.2 新增）────────────────────

    /** 本地 EPUB 文件（例如压缩包里解出来的）直接入库 */
    fun importLocalEpubFile(context: Context, epubFile: File) {
        viewModelScope.launch {
            try {
                val book = repository.importEpubFile(epubFile)
                repository.extractCover(book.id)?.let { repository.updateBookCover(book.id, it) }
                if (repository.isRecentDuplicate) {
                    toastShort(context, context.getString(com.moyue.app.R.string.import_duplicate_skip, book.title))
                }
            } catch (e: Exception) {
                android.util.Log.e("Import", "本地 EPUB 导入失败", e)
            }
        }
    }

    /** TXT：离线本地转换（编码识别 + 智能分章），无需登录也不再上传服务器 */
    fun importTxtFile(context: Context, txtFile: File) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val epubFile = File(context.cacheDir, "import_txt_${System.currentTimeMillis()}.epub")
                    TxtConverter.convertTxtToEpub(
                        txtFile, epubFile,
                        title = TxtConverter.titleFromFileName(txtFile.name)
                    )
                    epubFile
                }
            }
            txtFile.delete()
            result.fold(
                onSuccess = { epubFile ->
                    try {
                        val book = repository.importEpubFile(epubFile)
                        repository.extractCover(book.id)?.let { repository.updateBookCover(book.id, it) }
                        toastShort(
                            context,
                            context.getString(com.moyue.app.R.string.webdav_imported_success, book.title, "")
                        )
                    } catch (e: Exception) {
                        android.util.Log.e("Import", "TXT 转换后入库失败", e)
                        toastLong(
                            context,
                            context.getString(
                                com.moyue.app.R.string.webdav_txt_failed_fmt,
                                e.message ?: e.javaClass.simpleName
                            )
                        )
                    }
                },
                onFailure = { e ->
                    val msg = when (e) {
                        is TxtConverter.TxtNotTextException ->
                            context.getString(com.moyue.app.R.string.webdav_txt_not_text)
                        is TxtConverter.TxtEmptyException ->
                            context.getString(
                                com.moyue.app.R.string.webdav_txt_failed_fmt,
                                e.message ?: e.javaClass.simpleName
                            )
                        else -> context.getString(
                            com.moyue.app.R.string.webdav_txt_failed_fmt,
                            e.message ?: e.javaClass.simpleName
                        )
                    }
                    toastLong(context, msg)
                }
            )
        }
    }

    /** 本地 MOBI / AZW / PRC 文件（纯本地解析转 EPUB）直接入库 */
    fun importLocalMobiFile(context: Context, mobiFile: File) {
        viewModelScope.launch {
            try {
                val epubFile = File(context.cacheDir, "mobi_${System.currentTimeMillis()}.epub")
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    com.moyue.util.MobiConverter.convertMobiToEpub(mobiFile, epubFile)
                }
                mobiFile.delete()
                val book = repository.importEpubFile(epubFile)
                repository.extractCover(book.id)?.let { repository.updateBookCover(book.id, it) }
                if (repository.isRecentDuplicate) {
                    toastShort(context, context.getString(com.moyue.app.R.string.import_duplicate_skip, book.title))
                } else {
                    toastShort(context, context.getString(com.moyue.app.R.string.webdav_imported_success, book.title, ""))
                }
            } catch (e: Exception) {
                android.util.Log.e("Import", "本地 MOBI 导入失败", e)
                mobiFile.delete()
                toastLong(context, context.getString(com.moyue.app.R.string.import_failed))
            }
        }
    }

    /** 从系统 Uri 导入 MOBI / AZW / PRC：纯本地秒级复制与转换入库 */
    fun importMobiUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val displayName = queryDisplayName(context, uri) ?: "book.mobi"
                val tmp = copyUriToCache(context, uri, displayName)
                if (tmp == null || !tmp.exists()) {
                    android.util.Log.e("Import", "copyUriToCache 失败: uri=$uri, displayName=$displayName")
                    toastLong(context, context.getString(com.moyue.app.R.string.import_failed))
                    return@launch
                }
                importLocalMobiFile(context, tmp)
            } catch (e: Exception) {
                android.util.Log.e("Import", "MOBI Uri 导入失败: uri=$uri", e)
                toastLong(context, context.getString(com.moyue.app.R.string.import_failed))
            }
        }
    }

    /** 本地 PDF 文件（例如外部传入或已下载好的）直接入库 */
    fun importLocalPdfFile(context: Context, pdfFile: File) {
        viewModelScope.launch {
            try {
                val book = repository.importPdfFile(pdfFile)
                if (repository.isRecentDuplicate) {
                    toastShort(context, context.getString(com.moyue.app.R.string.import_duplicate_skip, book.title))
                } else {
                    toastShort(context, context.getString(com.moyue.app.R.string.webdav_imported_success, book.title, ""))
                }
            } catch (e: Exception) {
                android.util.Log.e("Import", "本地 PDF 导入失败", e)
                toastLong(context, context.getString(com.moyue.app.R.string.import_failed))
            }
        }
    }

    /** 从系统 Uri 导入 PDF：纯本地秒级复制与提取封面，无需云端 */
    fun importPdfUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val displayName = queryDisplayName(context, uri) ?: "document.pdf"
                val tmp = copyUriToCache(context, uri, displayName)
                if (tmp == null || !tmp.exists()) {
                    android.util.Log.e("Import", "copyUriToCache 失败: uri=$uri, displayName=$displayName")
                    toastLong(context, "导入失败：无法读取文件流 ($displayName)")
                    return@launch
                }
                val book = repository.importPdfFile(tmp, rawTitle = displayName)
                if (repository.isRecentDuplicate) {
                    toastShort(context, context.getString(com.moyue.app.R.string.import_duplicate_skip, book.title))
                } else {
                    toastShort(context, context.getString(com.moyue.app.R.string.webdav_imported_success, book.title, ""))
                }
            } catch (e: Exception) {
                android.util.Log.e("Import", "PDF Uri 导入失败: uri=$uri", e)
                toastLong(context, "导入异常：${e.message}")
            }
        }
    }

    /** 把 content:// 或 file:// 拷到缓存目录，返回临时文件（失败返回 null） */
    suspend fun copyUriToCache(context: Context, uri: Uri, fileName: String): File? =
        withContext(Dispatchers.IO) {
            try {
                // 如果是持久权限支持的 Uri，尝试保持读取权限
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }

                val safe = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "import.bin" }
                // 限制文件名长度，避免某些系统文件名过长报错
                val safeTruncated = if (safe.length > 80) safe.take(40) + "..." + safe.takeLast(30) else safe
                val tmp = File(context.cacheDir, "import_${System.currentTimeMillis()}_$safeTruncated")

                val openedStream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                    ?: runCatching {
                        // 兜底方案：如果是 file:// 协议或绝对路径
                        val filePath = when {
                            uri.scheme == "file" -> uri.path
                            uri.path?.startsWith("/") == true -> uri.path
                            else -> null
                        }
                        if (filePath != null) {
                            val f = File(filePath)
                            if (f.exists()) java.io.FileInputStream(f) else null
                        } else null
                    }.getOrNull()

                openedStream?.use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                } ?: return@withContext null

                if (tmp.length() > 0) tmp else {
                    tmp.delete()
                    null
                }
            } catch (e: Exception) {
                android.util.Log.e("Import", "copyUriToCache 异常", e)
                null
            }
        }

    private fun toastShort(context: Context, msg: String) {
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun toastLong(context: Context, msg: String) {
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    fun queryDisplayName(context: Context, uri: Uri): String? {
        // 1. 优先尝试 OpenableColumns 查询
        val fromProvider = try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                var idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx < 0) idx = c.getColumnIndex("_display_name")
                if (idx < 0) idx = c.getColumnIndex("_data")
                if (idx >= 0 && c.moveToFirst()) {
                    val raw = c.getString(idx)
                    if (!raw.isNullOrBlank()) raw.substringAfterLast("/") else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
        if (!fromProvider.isNullOrBlank()) return fromProvider

        // 2. 从 Uri 的 path 提取最后一段
        val lastSegment = uri.lastPathSegment
        if (!lastSegment.isNullOrBlank()) {
            val name = if (lastSegment.contains("/")) lastSegment.substringAfterLast("/") else lastSegment
            if (name.isNotBlank()) return name
        }

        // 3. 从整个 Uri 字符串中提取文件名
        val pathStr = uri.toString()
        val decoded = runCatching { java.net.URLDecoder.decode(pathStr, "UTF-8") }.getOrDefault(pathStr)
        val extracted = decoded.substringAfterLast("/").substringBefore("?")
        if (extracted.isNotBlank() && extracted.contains(".")) {
            return extracted
        }

        return null
    }

    /** 判断一个 Uri 是不是 PDF */
    fun isPdfUri(context: Context, uri: Uri): Boolean {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: ""
        if (mime.contains("pdf", ignoreCase = true)) return true
        val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: ""
        if (name.lowercase().endsWith(".pdf")) return true
        if (uri.path?.lowercase()?.endsWith(".pdf") == true) return true
        if (uri.toString().lowercase().contains(".pdf")) return true
        return false
    }

    /** 判断一个 Uri 是不是 MOBI / AZW / PRC */
    fun isMobiUri(context: Context, uri: Uri): Boolean {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: ""
        if (mime.contains("mobi", ignoreCase = true) || mime.contains("amazon", ignoreCase = true)) return true
        val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: ""
        val lower = name.lowercase()
        if (lower.endsWith(".mobi") || lower.endsWith(".azw") || lower.endsWith(".azw3") || lower.endsWith(".prc")) return true
        val pathLower = (uri.path ?: "").lowercase()
        if (pathLower.endsWith(".mobi") || pathLower.endsWith(".azw") || pathLower.endsWith(".azw3") || pathLower.endsWith(".prc")) return true
        return false
    }


    fun deleteBook(context: Context, book: Book) {
        viewModelScope.launch {
            repository.deleteBook(book)
        }
    }

    /** 修改本地书籍名称 */
    fun renameBook(context: Context, bookId: String, newTitle: String) {
        viewModelScope.launch {
            val clean = newTitle.trim()
            if (clean.isNotBlank()) {
                repository.updateBookTitle(bookId, clean)
                toastShort(context, context.getString(com.moyue.app.R.string.rename_success))
            }
        }
    }

    // ── 云同步 ──────────────────────────────────────────

    /** 上传全部本地书籍到云端（含书签和高亮），自动跳过已在云端的 */
    fun uploadAllToCloud(context: Context, syncClient: SyncClient) {
        viewModelScope.launch {
            _isUploading.value = true
            val repo = BookRepository(context)
            val allBooks = repo.getAllBooksOnce()

            // 先拉云端书单，构建书名集合用于去重
            val cloudTitles = syncClient.listBooks().getOrDefault(emptyList())
                .map { it.title }.toSet()

            val toUpload = allBooks.filter { it.title !in cloudTitles }
            val skipped = allBooks.size - toUpload.size

            _uploadTotal.value = toUpload.size
            _uploadProgress.value = 0
            var success = 0
            var fail = 0
            for ((i, book) in toUpload.withIndex()) {
                val result = syncClient.uploadBookWithMetadata(book.id, repo)
                if (result.isSuccess) success++ else fail++
                _uploadProgress.value = i + 1
            }
            _isUploading.value = false

            val msg = when {
                fail > 0 && skipped > 0 -> context.getString(com.moyue.app.R.string.sync_upload_all_fail_skip, success, fail, skipped)
                fail > 0 -> context.getString(com.moyue.app.R.string.sync_upload_result_fail, success, fail)
                skipped > 0 -> context.getString(com.moyue.app.R.string.sync_upload_all_skip, success, skipped)
                else -> context.getString(com.moyue.app.R.string.sync_upload_result_success, success)
            }
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** 上传全部本地书籍到 WebDAV 网盘（含书签和高亮），自动跳过已在网盘目录的 */
    fun uploadAllToWebDav(
        context: Context,
        webDavClient: com.moyue.app.sync.WebDavClient,
        onProgress: ((current: Int, total: Int, title: String) -> Unit)? = null,
        onFinished: ((String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            if (!webDavClient.isConfigured()) {
                val errMsg = context.getString(com.moyue.app.R.string.webdav_not_configured)
                android.widget.Toast.makeText(context, errMsg, android.widget.Toast.LENGTH_LONG).show()
                onFinished?.invoke(errMsg)
                return@launch
            }
            _isUploading.value = true
            val repo = BookRepository(context)
            val allBooks = repo.getAllBooksOnce()
            val destDir = webDavClient.getDefaultUploadDir()

            // 获取远程目录已有文件，跳过已上传的
            val remoteFiles = webDavClient.listFiles(destDir).getOrDefault(emptyList())
                .map { it.name }.toSet()

            val toUpload = allBooks.filter { 
                val ext = if (it.filePath.endsWith(".pdf", ignoreCase = true)) ".pdf" else ".epub"
                "${it.title}$ext" !in remoteFiles && "${it.title}.epub" !in remoteFiles
            }
            val skipped = allBooks.size - toUpload.size

            _uploadTotal.value = toUpload.size
            _uploadProgress.value = 0
            var success = 0
            var fail = 0
            for ((i, book) in toUpload.withIndex()) {
                onProgress?.invoke(i + 1, toUpload.size, book.title)
                val result = webDavClient.uploadBookWithMetadata(book.id, repo, destDir)
                if (result.isSuccess) success++ else fail++
                _uploadProgress.value = i + 1
            }
            _isUploading.value = false

            val msg = when {
                fail > 0 && skipped > 0 -> context.getString(com.moyue.app.R.string.sync_upload_all_fail_skip, success, fail, skipped)
                fail > 0 -> context.getString(com.moyue.app.R.string.sync_upload_result_fail, success, fail)
                skipped > 0 -> context.getString(com.moyue.app.R.string.sync_upload_all_skip, success, skipped)
                else -> context.getString(com.moyue.app.R.string.sync_upload_result_success, success)
            }
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
            onFinished?.invoke(msg)
        }
    }

    /** 上传单本书到 WebDAV 网盘（含书签和高亮） */
    fun uploadSingleBookToWebDav(
        context: Context,
        webDavClient: com.moyue.app.sync.WebDavClient,
        bookId: String,
        onFinished: ((Boolean, String) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val repo = BookRepository(context)
            val destDir = webDavClient.getDefaultUploadDir()
            val dirDesc = if (destDir.isBlank()) "根目录" else destDir
            android.widget.Toast.makeText(context, "正在备份到网盘 [$dirDesc]…", android.widget.Toast.LENGTH_SHORT).show()
            webDavClient.uploadBookWithMetadata(bookId, repo, destDir).fold(
                onSuccess = { msg ->
                    android.widget.Toast.makeText(context, "$msg\n已存入网盘：$dirDesc", android.widget.Toast.LENGTH_LONG).show()
                    onFinished?.invoke(true, msg)
                },
                onFailure = { e ->
                    val errMsg = context.getString(com.moyue.app.R.string.sync_webdav_upload_fail, e.message ?: "")
                    android.widget.Toast.makeText(context, errMsg, android.widget.Toast.LENGTH_LONG).show()
                    onFinished?.invoke(false, errMsg)
                }
            )
        }
    }

    /** 上传单本书到云端（含书签和高亮），已在云端则跳过 */
    fun uploadSingleBook(context: Context, syncClient: SyncClient, bookId: String) {
        viewModelScope.launch {
            val repo = BookRepository(context)
            val book = repo.getBook(bookId)
            if (book == null) {
                android.widget.Toast.makeText(context,
                    context.getString(com.moyue.app.R.string.sync_upload_fail, context.getString(com.moyue.app.R.string.error_book_not_found)),
                    android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            // 检查是否已在云端：书在也要把笔记推上去（不再直接跳过）
            val cloudBooks = syncClient.listBooks().getOrDefault(emptyList())
            val cloudTitles = cloudBooks.map { it.title }.toSet()
            val norm = syncClient::normalizeTitle
            val alreadyInCloud = book.title in cloudTitles ||
                cloudBooks.any { norm(it.title) == norm(book.title) }
            if (alreadyInCloud) {
                // 书已在云端 → 只补推笔记，不重传文件
                syncClient.pushMetadataOnly(bookId, repo).fold(
                    onSuccess = { r ->
                        val msg = if (r.warnings.isNotEmpty()) {
                            r.warnings.joinToString("\n")
                        } else {
                            context.getString(
                                com.moyue.app.R.string.sync_meta_push_done,
                                book.title, r.bookmarks, r.highlights
                            )
                        }
                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                    },
                    onFailure = { e ->
                        android.widget.Toast.makeText(context,
                            context.getString(com.moyue.app.R.string.sync_upload_fail, e.message ?: ""),
                            android.widget.Toast.LENGTH_LONG).show()
                    },
                )
                return@launch
            }
            syncClient.uploadBookWithMetadata(bookId, repo).fold(
                onSuccess = { msg ->
                    android.widget.Toast.makeText(context, msg,
                        android.widget.Toast.LENGTH_SHORT).show()
                },
                onFailure = { e ->
                    android.widget.Toast.makeText(context, context.getString(com.moyue.app.R.string.sync_upload_fail, e.message ?: ""),
                        android.widget.Toast.LENGTH_LONG).show()
                },
            )
        }
    }

    /** 下载云端独有书籍到本地（含书签和高亮） */
    fun downloadCloudBook(
        context: Context,
        syncClient: SyncClient,
        bookInfo: SyncClient.BookInfo,
        onDone: (String) -> Unit = {},
    ) {
        viewModelScope.launch {
            val tmpFile = File(context.cacheDir, "download_${bookInfo.id}.epub")
            syncClient.downloadBook(bookInfo.id, tmpFile).fold(
                onSuccess = { file ->
                    val repo = BookRepository(context)
                    val localBook = repo.importEpubFile(file)
                    val coverPath = repo.extractCover(localBook.id)
                    if (coverPath != null) {
                        repo.updateBookCover(localBook.id, coverPath)
                    }
                    file.delete()
                    // 拉取云端元数据（书签+高亮+进度）
                    var restoredBm = 0
                    var restoredHl = 0
                    syncClient.pullBookMetadata(bookInfo.id).onSuccess { metaJson ->
                        val obj = org.json.JSONObject(metaJson)
                        restoredBm = obj.optJSONArray("bookmarks")?.length() ?: 0
                        restoredHl = obj.optJSONArray("highlights")?.length() ?: 0
                        applyPullMetadata(repo, localBook.id, metaJson)
                    }
                    android.widget.Toast.makeText(context,
                        context.getString(com.moyue.app.R.string.cloud_shelf_download_done,
                            bookInfo.title, restoredBm, restoredHl),
                        android.widget.Toast.LENGTH_SHORT).show()
                    // 刷新书架（从云端独有列表里移除）
                    _cloudBooks.value = _cloudBooks.value.filter { it.id != bookInfo.id }
                    onDone(localBook.id)
                },
                onFailure = { e ->
                    android.widget.Toast.makeText(context,
                        context.getString(com.moyue.app.R.string.sync_download_fail, e.message ?: ""), android.widget.Toast.LENGTH_LONG).show()
                },
            )
        }
    }

    /** 上传到云端：本地数据覆盖云端 */
    fun uploadToCloud(context: Context, syncClient: SyncClient, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val repo = BookRepository(context)
            syncClient.uploadToCloud(repo).fold(
                onSuccess = { msg ->
                    android.util.Log.i("Sync", "Upload success: $msg")
                    onResult(msg)
                },
                onFailure = { e ->
                    android.util.Log.e("Sync", "Upload failed", e)
                    onResult(context.getString(com.moyue.app.R.string.sync_fail, e.message ?: ""))
                },
            )
        }
    }

    /** 从云端下载：云端数据完全覆盖本地（进度取大值） */
    fun downloadFromCloud(context: Context, syncClient: SyncClient, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val repo = BookRepository(context)
            syncClient.downloadFromCloud(repo).fold(
                onSuccess = { msg ->
                    android.util.Log.i("Sync", "Download success: $msg")
                    onResult(msg)
                },
                onFailure = { e ->
                    android.util.Log.e("Sync", "Download failed", e)
                    onResult(context.getString(com.moyue.app.R.string.sync_fail, e.message ?: ""))
                },
            )
        }
    }

    /**
     * 【统一到网盘】单本书：把本地笔记（书签+高亮+进度）推到网盘。
     * 书已在网盘 → 只推笔记；书不在网盘 → 先传书再推笔记。
     */
    fun syncBookToCloud(
        context: Context,
        webDavClient: com.moyue.app.sync.WebDavClient,
        bookId: String,
        onFinished: ((Boolean, String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            if (!webDavClient.isConfigured()) {
                onFinished?.invoke(false, context.getString(com.moyue.app.R.string.sync_not_configured))
                return@launch
            }
            val repo = BookRepository(context)
            val book = repo.getBook(bookId)
            if (book == null) {
                onFinished?.invoke(false, context.getString(com.moyue.app.R.string.error_book_not_found))
                return@launch
            }
            val destDir = webDavClient.getDefaultUploadDir()
            val remoteBookPath = webDavClient.remoteBookPath(book, destDir)
            val remoteName = remoteBookPath.substringAfterLast('/')
            // 兼容历史：旧版上传时未净化文件名（可能含 : / 等字符），两种名字都要认
            val legacyExt = if (book.filePath.endsWith(".pdf", ignoreCase = true)) ".pdf" else ".epub"
            val legacyName = "${book.title}$legacyExt"

            // 看网盘目录里是否已有这本书
            val remoteFiles = webDavClient.listFiles(destDir).getOrDefault(emptyList())
                .map { it.name }.toSet()
            val inCloud = remoteName in remoteFiles || legacyName in remoteFiles

            if (inCloud) {
                // 书已在网盘 → 只补推笔记
                webDavClient.uploadMetadataOnly(bookId, repo, destDir).fold(
                    onSuccess = { r ->
                        android.util.Log.i("Sync", "uploadMetadataOnly OK: bm=${r.bookmarks} hl=${r.highlights}")
                        onFinished?.invoke(
                            true,
                            context.getString(
                                com.moyue.app.R.string.sync_meta_push_done,
                                r.title, r.bookmarks, r.highlights
                            )
                        )
                    },
                    onFailure = { e ->
                        android.util.Log.e("Sync", "uploadMetadataOnly FAILED: ${book.title}", e)
                        val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                        onFinished?.invoke(false, context.getString(com.moyue.app.R.string.sync_fail, detail))
                    },
                )
            } else {
                // 书不在网盘 → 整本上传（含笔记）
                webDavClient.uploadBookWithMetadata(bookId, repo, destDir).fold(
                    onSuccess = { msg -> onFinished?.invoke(true, msg) },
                    onFailure = { e ->
                        android.util.Log.e("Sync", "uploadBookWithMetadata FAILED: ${book.title}", e)
                        val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                        onFinished?.invoke(false, context.getString(com.moyue.app.R.string.sync_fail, detail))
                    },
                )
            }
        }
    }

    /**
     * 【统一到网盘】单本书：从网盘拉取笔记并合并到本地（不删本地数据）。
     * 进度取靠后，书签/高亮按位置+文字严格去重。
     */
    fun syncBookFromCloud(
        context: Context,
        webDavClient: com.moyue.app.sync.WebDavClient,
        bookId: String,
        onFinished: ((Boolean, String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            if (!webDavClient.isConfigured()) {
                onFinished?.invoke(false, context.getString(com.moyue.app.R.string.sync_not_configured))
                return@launch
            }
            val repo = BookRepository(context)
            val book = repo.getBook(bookId)
            if (book == null) {
                onFinished?.invoke(false, context.getString(com.moyue.app.R.string.error_book_not_found))
                return@launch
            }
            webDavClient.mergeMetadataFromWebDav(bookId, repo, webDavClient.getDefaultUploadDir()).fold(
                onSuccess = { r ->
                    val msg = if (!r.cloudFound) {
                        context.getString(com.moyue.app.R.string.sync_meta_pull_nothing, book.title)
                    } else {
                        context.getString(
                            com.moyue.app.R.string.sync_meta_pull_done,
                            book.title, r.addedBookmarks, r.addedHighlights
                        )
                    }
                    onFinished?.invoke(true, msg)
                },
                onFailure = { e ->
                    android.util.Log.e("Sync", "mergeMetadataFromWebDav FAILED: ${book.title}", e)
                    val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                    onFinished?.invoke(false, context.getString(com.moyue.app.R.string.sync_fail, detail))
                },
            )
        }
    }

    /** 【统一到网盘】批量补传：把本地所有书的笔记推到网盘（救回历史数据） */
    fun pushAllMetadataToCloud(
        context: Context,
        webDavClient: com.moyue.app.sync.WebDavClient,
        onFinished: ((Boolean, String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            if (!webDavClient.isConfigured()) {
                onFinished?.invoke(false, context.getString(com.moyue.app.R.string.sync_not_configured))
                return@launch
            }
            val repo = BookRepository(context)
            val destDir = webDavClient.getDefaultUploadDir()
            val books = repo.getAllBooksOnce()
            var totalBm = 0
            var totalHl = 0
            var ok = 0
            var fail = 0
            for (book in books) {
                webDavClient.uploadMetadataOnly(book.id, repo, destDir).fold(
                    onSuccess = { r ->
                        totalBm += r.bookmarks
                        totalHl += r.highlights
                        ok++
                    },
                    onFailure = { e ->
                        android.util.Log.e("Sync", "补传笔记失败: ${book.title}", e)
                        fail++
                    },
                )
            }
            val msg = if (fail > 0) {
                "${context.getString(com.moyue.app.R.string.sync_meta_push_all_done, totalBm, totalHl)} (${ok}本成功 / ${fail}本失败)"
            } else {
                context.getString(com.moyue.app.R.string.sync_meta_push_all_done, totalBm, totalHl)
            }
            onFinished?.invoke(fail == 0, msg)
        }
    }

    /** 将拉取的元数据 JSON 写入本地书 */
    private suspend fun applyPullMetadata(repo: BookRepository, localBookId: String, json: String) {
        try {
            val obj = org.json.JSONObject(json)
            // 进度
            if (obj.has("progress") && !obj.isNull("progress")) {
                val p = obj.getJSONObject("progress")
                val chIdx = p.optInt("chapter_index", -1)
                if (chIdx >= 0) {
                    val localBook = repo.getBook(localBookId) ?: return
                    repo.updateProgress(localBookId,
                        p.optString("chapter_href", null), chIdx,
                        p.optDouble("percentage", 0.0).toFloat(), null,
                        p.optInt("paragraph_index", 0), localBook.themeId, localBook.fontSize)
                }
            }
            // 书签
            if (obj.has("bookmarks")) {
                val arr = obj.getJSONArray("bookmarks")
                val bms = (0 until arr.length()).map { j ->
                    val b = arr.getJSONObject(j)
                    com.moyue.app.data.models.Bookmark(
                        bookId = localBookId,
                        chapterIndex = b.optInt("chapter_index", 0),
                        chapterTitle = b.optString("chapter_title", null),
                        paragraphIndex = b.optInt("paragraph_index", 0),
                        paragraphText = b.optString("paragraph_text", null),
                        progress = b.optDouble("progress", 0.0).toFloat(),
                        createdAt = b.optLong("created_at", System.currentTimeMillis()),
                    )
                }
                repo.importBookmarks(bms)
            }
            // 高亮
            if (obj.has("highlights")) {
                val arr = obj.getJSONArray("highlights")
                val hls = (0 until arr.length()).map { j ->
                    val h = arr.getJSONObject(j)
                    com.moyue.app.data.models.Highlight(
                        bookId = localBookId,
                        chapterIndex = h.optInt("chapter_index", 0),
                        startParagraph = h.optInt("start_paragraph", 0),
                        startOffset = h.optInt("start_offset", 0),
                        endParagraph = h.optInt("end_paragraph", 0),
                        endOffset = h.optInt("end_offset", 0),
                        text = h.optString("text", ""),
                        note = h.optString("note", null),
                        color = h.optInt("color", 0xFFFFFF00.toInt()),
                        createdAt = h.optLong("created_at", System.currentTimeMillis()),
                    )
                }
                repo.importHighlights(hls)
            }
        } catch (e: Exception) {
            android.util.Log.e("Sync", "Failed to apply metadata", e)
        }
    }
}

class LibraryViewModelFactory(
    private val repository: BookRepository,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return LibraryViewModel(repository) as T
    }
}
