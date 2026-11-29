package com.moyue.ai.data

import android.content.Context
import android.content.SharedPreferences
import com.moyue.ai.model.AiQuizResult
import com.moyue.ai.model.QuizAttempt
import com.moyue.ai.model.QuizPaper
import com.moyue.app.data.BookDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.Executors

/**
 * 「我的试卷」仓库 —— v1.1.79 起底层由 SharedPreferences 全量 JSON 改为 SQLite（Room）。
 *
 * 设计要点（对上层 API 完全兼容，只换地基）：
 *  1. **一卷一行**：答题每点一个选项只重写该卷自己那一行，不再「解析全表 → 重写全表」；
 *  2. **内存为准**：进程内只有一份内存列表（StateFlow），所有读接口都读它，绝不阻塞主线程；
 *     写操作先改内存（UI 立即生效）再排到单线程队列落库（顺序严格）；
 *  3. **旧的「独立作答键」并入卷子本体**：历史上「我的试卷」与阅读器成绩本是两本账，
 *     `quiz_paper_answers_<id>` 那套独立键迁移时合并进卷子，作答只有一份真相；
 *  4. **老数据零丢失**：首次启动把 `moreader_ai_prefs` 里的老 JSON 全量导入数据库，
 *     导入成功才清理旧键；导入失败则保留旧数据，下次启动重试。
 */
class QuizPaperRepository(context: Context) {

    private val store = QuizPaperStore.instance(context.applicationContext)

    // ── 读 ──────────────────────────────────────────────────────

    /** 观察全部卷子（列表页用；任何写入都会自动推新值） */
    fun observeAll(): Flow<List<QuizPaper>> = store.observe()

    fun listAll(): List<QuizPaper> = store.papers()

    fun listByBook(bookId: String): List<QuizPaper> =
        listAll().filter { it.bookId == bookId }

    /**
     * 列表页专用：历史上这里要额外合并「独立作答键」，
     * 现在作答就是卷子本身的一部分，直接返回即可（保留方法名以免上层改动）。
     */
    fun listAllWithProgress(): List<QuizPaper> = listAll()

    fun get(id: String): QuizPaper? = store.get(id)

    // ── 写 ──────────────────────────────────────────────────────

    /** 新增或更新一份卷子（按 id 匹配） */
    fun save(paper: QuizPaper): Boolean = store.upsert(paper)

    fun delete(id: String): Boolean = store.delete(id)

    fun deleteByBook(bookId: String): Boolean = store.deleteByBook(bookId)

    // ── 作答进度（已并入卷子本体）────────────────────────────────

    fun saveAnswers(paperId: String, answers: Map<Int, String>) =
        store.updateAnswers(paperId, answers)

    fun loadAnswers(paperId: String): Map<Int, String> =
        store.get(paperId)?.answers ?: emptyMap()

    fun clearAnswers(paperId: String) = store.updateAnswers(paperId, emptyMap())

    // ── 交卷 ────────────────────────────────────────────────────

    /** 记录一次交卷成绩，并把卷子标记为已交卷 */
    fun recordAttempt(paperId: String, attempt: QuizAttempt): QuizPaper? =
        store.recordAttempt(paperId, attempt)

    /** 重做：清空当前作答与交卷状态，成绩历史保留 */
    fun resetForRetry(paperId: String): QuizPaper? = store.resetForRetry(paperId)

    // ── 最近打开的卷子 ──────────────────────────────────────────

    fun setCurrentPaper(id: String) = store.setCurrentId(id)

    fun getCurrentPaper(): QuizPaper? = store.currentId()?.let { get(it) }

    fun clearCurrentPaper() = store.setCurrentId(null)

    /** 找出同书同范围同章节的卷子 id（作答/交卷回写用；不存在则返回 null） */
    fun findTargetPaperId(bookId: String, scope: String, chapterIndex: Int): String? =
        listAll().firstOrNull { isSameTarget(it, bookId, scope, chapterIndex) }?.id

    /**
     * 出题入库（同书同范围重出时**覆盖旧卷**）：规则集中在 QuizPaperUpsert 里，便于单测。
     */
    fun upsertFromQuizResult(
        quiz: AiQuizResult,
        bookTitle: String,
        chapterTitle: String,
        scopeLabel: String,
        source: String = "epub"
    ): QuizPaper {
        val paper = QuizPaperUpsert.resolve(
            existing = listAll(),
            quiz = quiz,
            bookTitle = bookTitle,
            chapterTitle = chapterTitle,
            scopeLabel = scopeLabel,
            source = source,
            newId = UUID.randomUUID().toString(),
            now = System.currentTimeMillis()
        )
        // 新一轮题目：作答清空（旧卷命中时 QuizPaperUpsert 已给出空 answers）
        store.upsert(paper)
        store.setCurrentId(paper.id)
        return paper
    }

    private fun isSameTarget(existing: QuizPaper, bookId: String, scope: String, chapterIndex: Int): Boolean =
        QuizPaperUpsert.isSameTarget(existing, bookId, scope, chapterIndex)

    companion object {
        /** 单卷最多保留的交卷次数 */
        const val MAX_ATTEMPTS = QuizPaperStore.MAX_ATTEMPTS

        /** 预热（例如 App 启动时提前把老数据迁进数据库），不影响任何行为 */
        fun warmUp(context: Context) {
            QuizPaperStore.instance(context.applicationContext)
        }
    }
}

/**
 * 「我的试卷」进程内单例状态：内存列表 + 单线程落库队列。
 *
 * 全 App 共用一个实例（多个界面各 new 一个 QuizPaperRepository 也只是拿到同一份状态），
 * 因此列表页徽章、阅读器进度、独立页面之间天然一致。
 */
private class QuizPaperStore private constructor(private val context: Context) {

    companion object {
        private const val PREFS = "moreader_ai_prefs"
        private const val KEY_LEGACY_PAPERS = "quiz_papers"
        private const val KEY_LEGACY_ANSWERS_PREFIX = "quiz_paper_answers_"
        private const val KEY_CURRENT = "quiz_paper_current"
        private const val KEY_MIGRATED = "quiz_papers_migrated_v10"

        const val MAX_ATTEMPTS = 20

        @Volatile
        private var INSTANCE: QuizPaperStore? = null

        fun instance(context: Context): QuizPaperStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: QuizPaperStore(context).also { INSTANCE = it }
            }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val dao: QuizPaperDao = BookDatabase.getInstance(context).quizPaperDao()

    // 单线程落库队列：写入严格按调用顺序落库，避免并发写乱序
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "quiz-paper-store").apply { isDaemon = true }
    }
    private val scope = CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher())

    private val _papers = MutableStateFlow<List<QuizPaper>>(emptyList())

    init {
        // ① 先用旧存储播种内存（老数据在内存里本来就有一份，读它零成本），冷启动首帧就有数据
        val seeded = readLegacyPapers()
        _papers.value = seeded
        // ② 再把老数据迁进数据库，然后以数据库为准刷新内存
        scope.launch {
            migrateLegacyOnce(seeded)
            val loaded = runCatching {
                dao.getAllOnce().map(QuizPaperCodec::toModel).sortedByDescending { it.createdAt }
            }.getOrNull() ?: return@launch
            // 期间若有任何写入（内存列表已被换成新对象），以内存为准，避免丢掉刚做的作答
            if (_papers.value === seeded) _papers.value = loaded
        }
    }

    // ── 读 ──────────────────────────────────────────────────────

    fun observe(): Flow<List<QuizPaper>> = _papers.asStateFlow()

    fun papers(): List<QuizPaper> = _papers.value

    fun get(id: String): QuizPaper? = _papers.value.firstOrNull { it.id == id }

    // ── 写（改内存 → 排队落库）────────────────────────────────────

    private fun persist(paper: QuizPaper) {
        scope.launch { runCatching { dao.upsert(QuizPaperCodec.toEntity(paper)) } }
    }

    fun upsert(paper: QuizPaper): Boolean {
        val cur = _papers.value
        val idx = cur.indexOfFirst { it.id == paper.id }
        _papers.value = if (idx >= 0) {
            cur.toMutableList().also { it[idx] = paper }
        } else {
            (listOf(paper) + cur).sortedByDescending { it.createdAt }
        }
        persist(paper)
        return true
    }

    fun delete(id: String): Boolean {
        val cur = _papers.value
        if (cur.none { it.id == id }) return false
        _papers.value = cur.filterNot { it.id == id }
        scope.launch { runCatching { dao.deleteById(id) } }
        return true
    }

    fun deleteByBook(bookId: String): Boolean {
        val cur = _papers.value
        if (cur.none { it.bookId == bookId }) return false
        _papers.value = cur.filterNot { it.bookId == bookId }
        scope.launch { runCatching { dao.deleteByBook(bookId) } }
        return true
    }

    fun updateAnswers(paperId: String, answers: Map<Int, String>) {
        val paper = get(paperId) ?: return
        if (paper.answers == answers) return
        upsert(paper.copy(answers = answers))
    }

    fun recordAttempt(paperId: String, attempt: QuizAttempt): QuizPaper? {
        val paper = get(paperId) ?: return null
        val updated = paper.copy(
            answers = attempt.answers,
            submitted = true,
            attempts = (listOf(attempt) + paper.attempts).take(MAX_ATTEMPTS)
        )
        upsert(updated)
        return updated
    }

    fun resetForRetry(paperId: String): QuizPaper? {
        val paper = get(paperId) ?: return null
        val updated = paper.copy(answers = emptyMap(), submitted = false)
        upsert(updated)
        return updated
    }

    // ── 最近打开的卷子 ──────────────────────────────────────────

    fun setCurrentId(id: String?) {
        if (id == null) prefs.edit().remove(KEY_CURRENT).apply()
        else prefs.edit().putString(KEY_CURRENT, id).apply()
    }

    fun currentId(): String? = prefs.getString(KEY_CURRENT, null)

    // ── 旧数据迁移 ──────────────────────────────────────────────

    /** 读旧版 SharedPreferences 里的全量卷子 + 独立作答键（迁移用；老数据不在则为空） */
    private fun readLegacyPapers(): List<QuizPaper> {
        val json = prefs.getString(KEY_LEGACY_PAPERS, null) ?: return emptyList()
        val legacy = QuizPaperCodec.decodeLegacyPapers(json)
        if (legacy.isEmpty()) return emptyList()
        return legacy.map { p ->
            if (p.submitted) p
            else {
                val live = QuizPaperCodec.decodeLegacyAnswers(
                    prefs.getString(KEY_LEGACY_ANSWERS_PREFIX + p.id, null)
                )
                if (live.isEmpty()) p else p.copy(answers = live)
            }
        }
    }

    /**
     * 把老数据导入数据库；成功才清理旧键并打标记，失败保留老数据（下次启动重试）。
     */
    private suspend fun migrateLegacyOnce(seeded: List<QuizPaper>) {
        if (prefs.getBoolean(KEY_MIGRATED, false)) return
        val legacyKeys = prefs.all.keys.filter {
            it == KEY_LEGACY_PAPERS || it.startsWith(KEY_LEGACY_ANSWERS_PREFIX)
        }
        val ok = runCatching {
            if (seeded.isNotEmpty()) dao.upsertAll(seeded.map(QuizPaperCodec::toEntity))
            // 校验确实写进去了，避免「标记成功但数据没落库」
            seeded.isEmpty() || dao.count() >= seeded.size
        }.getOrDefault(false)

        if (!ok) return
        runCatching {
            val editor = prefs.edit()
            legacyKeys.forEach { editor.remove(it) }
            editor.putBoolean(KEY_MIGRATED, true)
            editor.apply()
        }
    }
}
