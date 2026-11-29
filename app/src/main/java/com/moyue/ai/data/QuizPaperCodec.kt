package com.moyue.ai.data

import com.google.gson.Gson
import com.moyue.ai.model.QuizAttempt
import com.moyue.ai.model.QuizPaper
import com.moyue.ai.model.QuizQuestion

/**
 * QuizPaper ⇄ 数据库行 的纯函数编解码（不依赖 Android，可离线单测）。
 *
 * 映射规则与原 SharedPreferences 版保持**完全一致**：
 *  - questions / attempts 用 Gson 原样序列化；
 *  - answers 键统一存字符串（Gson 对 Int 键的兼容性在各版本间不稳，历史上就踩过）。
 */
object QuizPaperCodec {
    private val gson = Gson()

    fun toEntity(paper: QuizPaper): QuizPaperEntity = QuizPaperEntity(
        id = paper.id,
        bookId = paper.bookId,
        bookTitle = paper.bookTitle,
        chapterIndex = paper.chapterIndex,
        chapterTitle = paper.chapterTitle,
        scope = paper.scope,
        scopeLabel = paper.scopeLabel,
        difficulty = paper.difficulty,
        count = paper.count,
        createdAt = paper.createdAt,
        questionsJson = encodeQuestions(paper.questions.filterNotNull()),
        answersJson = encodeAnswers(paper.answers),
        submitted = paper.submitted,
        attemptsJson = encodeAttempts(paper.attempts.filterNotNull()),
        source = paper.source,
    )

    fun toModel(entity: QuizPaperEntity): QuizPaper = QuizPaper(
        id = entity.id,
        bookId = entity.bookId,
        bookTitle = entity.bookTitle,
        chapterIndex = entity.chapterIndex,
        chapterTitle = entity.chapterTitle,
        scope = entity.scope,
        scopeLabel = entity.scopeLabel,
        difficulty = entity.difficulty,
        count = entity.count,
        createdAt = entity.createdAt,
        questions = decodeQuestions(entity.questionsJson),
        answers = decodeAnswers(entity.answersJson),
        submitted = entity.submitted,
        attempts = decodeAttempts(entity.attemptsJson),
        source = entity.source,
    )

    fun encodeQuestions(questions: List<QuizQuestion>): String = gson.toJson(questions.toTypedArray())

    fun decodeQuestions(json: String?): List<QuizQuestion> = try {
        // 用「数组」而非泛型集合：R8 压缩下泛型签名可能丢，数组类型则是直白的 Class，最稳
        val raw: Array<QuizQuestion>? = gson.fromJson(json ?: "", arrayOf<QuizQuestion>().javaClass)
        (raw ?: emptyArray()).filterNotNull()
    } catch (e: Exception) {
        emptyList()
    }

    fun encodeAnswers(answers: Map<Int, String>): String =
        gson.toJson(answers.mapKeys { it.key.toString() })

    fun decodeAnswers(json: String?): Map<Int, String> = try {
        val raw: Map<*, *>? = gson.fromJson(json ?: "", Map::class.java)
        (raw ?: emptyMap<Any, Any>()).mapNotNull { (k, v) ->
            (k as? String)?.toIntOrNull()?.let { it to v.toString() }
        }.toMap()
    } catch (e: Exception) {
        emptyMap()
    }

    fun encodeAttempts(attempts: List<QuizAttempt>): String = gson.toJson(attempts.toTypedArray())

    fun decodeAttempts(json: String?): List<QuizAttempt> = try {
        val raw: Array<QuizAttempt>? = gson.fromJson(json ?: "", arrayOf<QuizAttempt>().javaClass)
        (raw ?: emptyArray()).filterNotNull()
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * 解析旧版 SharedPreferences 里的全量 JSON（迁移用）。
     * 按老代码的容错口径处理：坏数据一律回落空表，绝不抛异常。
     */
    fun decodeLegacyPapers(json: String?): List<QuizPaper> = try {
        val raw: Array<QuizPaper>? = gson.fromJson(json ?: "", arrayOf<QuizPaper>().javaClass)
        (raw ?: emptyArray())
            .filterNotNull()
            .map { p -> p.copy(questions = (p.questions ?: emptyList()).filterNotNull()) }
    } catch (e: Exception) {
        emptyList()
    }

    /** 解析旧版独立作答键 `quiz_paper_answers_<id>` */
    fun decodeLegacyAnswers(json: String?): Map<Int, String> = decodeAnswers(json)
}
