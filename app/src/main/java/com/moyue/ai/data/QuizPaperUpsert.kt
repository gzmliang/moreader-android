package com.moyue.ai.data

import com.moyue.ai.model.AiQuizResult
import com.moyue.ai.model.QuizPaper

/**
 * 「我的试卷」入库规则（纯函数，无 Android 依赖，便于单元测试）。
 *
 * 规则：同一本书 + 同一范围 + 同一章节再次出题时**覆盖旧卷**——
 *  - 换上新题目（题数与难度一并更新）
 *  - 清空当前作答与交卷状态
 *  - **保留历次成绩历史（attempts）与卷子 id**
 *
 * 位置判定（isSameTarget）：
 *  - 全书卷 `book`：范围串本身已含位置，不看 chapterIndex
 *  - 自定义章节范围卷 `range:a:b`：同上
 *  - 章节卷 / 研读定制 / 阅读页卷：按 chapterIndex 区分
 */
object QuizPaperUpsert {

    fun isSameTarget(existing: QuizPaper, bookId: String, scope: String, chapterIndex: Int): Boolean {
        if (existing.bookId != bookId) return false
        if (existing.scope != scope) return false
        return when {
            scope == "book" -> true
            scope.startsWith("range:") -> true
            else -> existing.chapterIndex == chapterIndex
        }
    }

    /**
     * 计算本次出题应该落库的那份卷子：命中同位置旧卷则原地换新，否则新建一份。
     *
     * @param newId 未命中旧卷时使用的新卷 id（由调用方生成，保持本函数纯粹可测）
     */
    fun resolve(
        existing: List<QuizPaper>,
        quiz: AiQuizResult,
        bookTitle: String,
        chapterTitle: String,
        scopeLabel: String,
        source: String,
        newId: String,
        now: Long
    ): QuizPaper {
        val hit = existing.firstOrNull { isSameTarget(it, quiz.bookId, quiz.scope, quiz.chapterIndex) }
        return if (hit != null) {
            hit.copy(
                bookTitle = bookTitle,
                chapterTitle = chapterTitle,
                difficulty = quiz.difficulty,
                count = quiz.questions.size,
                questions = quiz.questions,
                scopeLabel = scopeLabel,
                answers = emptyMap(),
                submitted = false,
                source = source,
                createdAt = now
            )
        } else {
            QuizPaper(
                id = newId,
                bookId = quiz.bookId,
                bookTitle = bookTitle,
                chapterIndex = quiz.chapterIndex,
                chapterTitle = chapterTitle,
                scope = quiz.scope,
                scopeLabel = scopeLabel,
                difficulty = quiz.difficulty,
                count = quiz.questions.size,
                questions = quiz.questions,
                source = source,
                createdAt = now
            )
        }
    }
}
