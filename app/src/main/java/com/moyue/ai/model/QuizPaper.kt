package com.moyue.ai.model

import java.util.UUID

/**
 * 「我的试卷」—— 一份独立保存的 AI 出题卷子。
 *
 * 与 AiCacheRepository 的 quiz 缓存（按 书+范围+题数+难度 覆盖）完全独立：
 * 每次出题都新建一份 QuizPaper，永久保留，可随时打开重做。
 */
data class QuizPaper(
    val id: String = UUID.randomUUID().toString(),
    val bookId: String,
    val bookTitle: String,
    val chapterIndex: Int = 0,
    /** 章节标题（单章出题时为真实章节名，全书/范围时为对应标签） */
    val chapterTitle: String = "",
    /** 原始作用域：chapter / book / range:1-6 / interactive / page ... */
    val scope: String = "chapter",
    /** 人类可读的范围标签，如「第 1-6 章」「全书」「当前阅读页」 */
    val scopeLabel: String = "",
    val difficulty: String = "Intermediate",
    val count: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val questions: List<QuizQuestion> = emptyList(),
    /** 当前作答：questionId -> 选项（"A"/"B"...） */
    val answers: Map<Int, String> = emptyMap(),
    /** 是否已交卷（交卷后 answers 冻结、进入成绩历史） */
    val submitted: Boolean = false,
    /** 历次成绩，最新在前 */
    val attempts: List<QuizAttempt> = emptyList(),
    /** 来源标记：epub / pdf / interactive 等，仅用于展示 */
    val source: String = "epub"
) {
    val answeredCount: Int get() = answers.size
    val totalCount: Int get() = questions.size

    /** 最近一次成绩（未交卷则为 null） */
    val lastAttempt: QuizAttempt? get() = attempts.firstOrNull()

    /** 列表页状态：0 = 未做，1 = 做到一半，2 = 已交卷 */
    val status: Int
        get() = when {
            submitted -> 2
            answers.isNotEmpty() -> 1
            else -> 0
        }

    /** 是否曾经交过卷（重做后 submitted 会回到 false，但成绩历史还在） */
    val hasHistory: Boolean get() = attempts.isNotEmpty()
}

/** 一次交卷记录（同一份卷子可重做多次，全部保留） */
data class QuizAttempt(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val score: Int = 0,
    val total: Int = 0,
    val answers: Map<Int, String> = emptyMap()
)
