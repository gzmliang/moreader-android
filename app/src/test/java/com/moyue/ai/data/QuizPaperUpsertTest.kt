package com.moyue.ai.data

import com.moyue.ai.model.AiQuizResult
import com.moyue.ai.model.QuizAttempt
import com.moyue.ai.model.QuizPaper
import com.moyue.ai.model.QuizQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「我的试卷」入库规则测试：同书同范围重出时必须覆盖旧卷（换题、清作答、留成绩历史）。
 */
class QuizPaperUpsertTest {

    private fun q(id: Int, answer: String = "A") = QuizQuestion(
        id = id,
        questionOriginal = "Q$id",
        questionTranslation = "",
        options = listOf("A1", "B1", "C1", "D1"),
        correctAnswer = answer
    )

    private fun quiz(
        bookId: String = "book-1",
        scope: String = "chapter",
        chapterIndex: Int = 3,
        count: Int = 2,
        difficulty: String = "Intermediate",
        firstId: Int = 1
    ) = AiQuizResult(
        bookId = bookId,
        chapterIndex = chapterIndex,
        scope = scope,
        count = count,
        difficulty = difficulty,
        questions = (firstId until firstId + count).map { q(it) }
    )

    private fun paper(
        id: String = "paper-1",
        bookId: String = "book-1",
        scope: String = "chapter",
        chapterIndex: Int = 3,
        submitted: Boolean = true,
        answers: Map<Int, String> = mapOf(1 to "A", 2 to "B"),
        attempts: List<QuizAttempt> = listOf(QuizAttempt(score = 1, total = 2)),
        questions: List<QuizQuestion> = listOf(q(1), q(2)),
        createdAt: Long = 1000L
    ) = QuizPaper(
        id = id,
        bookId = bookId,
        bookTitle = "Book",
        chapterIndex = chapterIndex,
        chapterTitle = "Chapter 3",
        scope = scope,
        scopeLabel = "Chapter 3",
        difficulty = "Intermediate",
        count = questions.size,
        createdAt = createdAt,
        questions = questions,
        answers = answers,
        submitted = submitted,
        attempts = attempts
    )

    // ── 位置判定 ────────────────────────────────────────────────

    @Test
    fun `chapter scope only matches same chapter`() {
        val old = paper(scope = "chapter", chapterIndex = 3)
        assertTrue(QuizPaperUpsert.isSameTarget(old, "book-1", "chapter", 3))
        assertFalse(QuizPaperUpsert.isSameTarget(old, "book-1", "chapter", 4))
        assertFalse(QuizPaperUpsert.isSameTarget(old, "book-2", "chapter", 3))
        assertFalse(QuizPaperUpsert.isSameTarget(old, "book-1", "book", 3))
    }

    @Test
    fun `book and range scope ignore chapter index`() {
        assertTrue(QuizPaperUpsert.isSameTarget(paper(scope = "book", chapterIndex = 0), "book-1", "book", 7))
        assertTrue(
            QuizPaperUpsert.isSameTarget(paper(scope = "range:1:6", chapterIndex = 2), "book-1", "range:1:6", 5)
        )
        assertFalse(
            QuizPaperUpsert.isSameTarget(paper(scope = "range:1:6", chapterIndex = 2), "book-1", "range:2:4", 5)
        )
    }

    // ── 覆盖旧卷 ────────────────────────────────────────────────

    @Test
    fun `regenerate same target overwrites questions but keeps id and score history`() {
        val old = paper(id = "paper-old", submitted = true, createdAt = 1000L)
        val fresh = quiz(count = 3, firstId = 11)

        val merged = QuizPaperUpsert.resolve(
            existing = listOf(old),
            quiz = fresh,
            bookTitle = "Book",
            chapterTitle = "Chapter 3",
            scopeLabel = "Chapter 3",
            source = "epub",
            newId = "paper-new",
            now = 2000L
        )

        assertEquals("paper-old", merged.id)                 // 同一份卷子，id 不变
        assertEquals(1, merged.attempts.size)                // 成绩历史保留
        assertEquals(3, merged.questions.size)               // 题目换成新的
        assertEquals(listOf(11, 12, 13), merged.questions.map { it.id })
        assertTrue(merged.answers.isEmpty())                 // 作答清空
        assertFalse(merged.submitted)                        // 回到未交卷
        assertEquals(2000L, merged.createdAt)                // 时间刷新为本次出题
        assertEquals(3, merged.count)
    }

    @Test
    fun `different chapter same book creates a new paper`() {
        val old = paper(scope = "chapter", chapterIndex = 3)
        val merged = QuizPaperUpsert.resolve(
            existing = listOf(old),
            quiz = quiz(chapterIndex = 4),
            bookTitle = "Book",
            chapterTitle = "Chapter 4",
            scopeLabel = "Chapter 4",
            source = "epub",
            newId = "paper-new",
            now = 2000L
        )
        assertEquals("paper-new", merged.id)
        assertEquals(4, merged.chapterIndex)
        assertTrue(merged.attempts.isEmpty())
    }

    @Test
    fun `book scope regenerate overwrites no matter which chapter`() {
        val old = paper(scope = "book", chapterIndex = 0, submitted = true, createdAt = 1000L)
        val merged = QuizPaperUpsert.resolve(
            existing = listOf(old),
            quiz = quiz(scope = "book", chapterIndex = 9),
            bookTitle = "Book",
            chapterTitle = "Entire Book",
            scopeLabel = "Book",
            source = "epub",
            newId = "paper-new",
            now = 2000L
        )
        assertEquals(old.id, merged.id)
        assertEquals(1, merged.attempts.size)
        assertEquals("book", merged.scope)
    }

    @Test
    fun `pdf page range paper is overwritten by same page range`() {
        val old = paper(scope = "chapter", chapterIndex = 12, submitted = true)
        val merged = QuizPaperUpsert.resolve(
            existing = listOf(old),
            quiz = quiz(scope = "chapter", chapterIndex = 12, count = 5, firstId = 20),
            bookTitle = "PDF Book",
            chapterTitle = "Pages 12-13",
            scopeLabel = "Pages 12-13",
            source = "pdf",
            newId = "paper-new",
            now = 3000L
        )
        assertEquals(old.id, merged.id)
        assertEquals(5, merged.questions.size)
        assertEquals("pdf", merged.source)
        assertFalse(merged.submitted)
    }
}
