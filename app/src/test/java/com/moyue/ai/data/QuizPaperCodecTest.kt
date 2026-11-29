package com.moyue.ai.data

import com.moyue.ai.model.QuizAttempt
import com.moyue.ai.model.QuizPaper
import com.moyue.ai.model.QuizQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 试卷存储从 SharedPreferences 迁到 SQLite 后，唯一的新风险是「编解码把数据弄丢/弄乱」。
 * 这里锁住三件事：字段无损往返、作答的 Int 键不丢、坏数据不炸。
 */
class QuizPaperCodecTest {

    private fun question(id: Int, correct: String = "A") = QuizQuestion(
        id = id,
        questionOriginal = "Q$id",
        questionTranslation = "Q$id 译文",
        options = listOf("甲", "乙", "丙", "丁"),
        correctAnswer = correct,
        analysisOriginal = "analysis $id"
    )

    private fun paper() = QuizPaper(
        id = "paper-1",
        bookId = "book-1",
        bookTitle = "《测试书》",
        chapterIndex = 7,
        chapterTitle = "第7章",
        scope = "range:3-9",
        scopeLabel = "第 3-9 章",
        difficulty = "Advanced",
        count = 2,
        createdAt = 1_700_000_000_000L,
        questions = listOf(question(1), question(2, "C")),
        answers = mapOf(1 to "A", 12 to "D"),
        submitted = true,
        attempts = listOf(QuizAttempt(id = "a1", timestamp = 5L, score = 2, total = 2, answers = mapOf(1 to "A"))),
        source = "pdf"
    )

    @Test
    fun `round trip keeps every field`() {
        val original = paper()
        val restored = QuizPaperCodec.toModel(QuizPaperCodec.toEntity(original))
        assertEquals(original, restored)
    }

    @Test
    fun `answers keep integer keys across encode and decode`() {
        val encoded = QuizPaperCodec.encodeAnswers(mapOf(1 to "A", 12 to "D"))
        // 键统一写成字符串：Gson 对 Int 键的兼容性在各版本间不稳，历史上就踩过这个坑
        assertEquals("{\"1\":\"A\",\"12\":\"D\"}", encoded)
        assertEquals(mapOf(1 to "A", 12 to "D"), QuizPaperCodec.decodeAnswers(encoded))
    }

    @Test
    fun `decode tolerates broken or empty payloads`() {
        assertTrue(QuizPaperCodec.decodeQuestions(null).isEmpty())
        assertTrue(QuizPaperCodec.decodeQuestions("not json").isEmpty())
        assertTrue(QuizPaperCodec.decodeAnswers("").isEmpty())
        assertTrue(QuizPaperCodec.decodeAnswers("[1,2,3]").isEmpty())
        assertTrue(QuizPaperCodec.decodeAttempts("{}").isEmpty())
        assertTrue(QuizPaperCodec.decodeLegacyPapers("<<<").isEmpty())
    }

    @Test
    fun `legacy prefs json is readable for migration`() {
        val json = com.google.gson.Gson().toJson(listOf(paper()))
        val legacy = QuizPaperCodec.decodeLegacyPapers(json)
        assertEquals(1, legacy.size)
        assertEquals("paper-1", legacy[0].id)
        assertEquals(2, legacy[0].questions.size)
        assertEquals("D", legacy[0].answers[12])
    }

    /**
     * 最强的一道保险：直接拿**真实设备上 v1.1.78 写下的 prefs 原文**（模拟器上导出的 4.6KB）
     * 跑一遍迁移解码，报证两份卷子（含 5 道题、一次 3/5 交卷记录）一字不差地读得出来。
     */
    @Test
    fun `real v1_1_78 device payload survives decoding`() {
        val json = javaClass.classLoader!!
            .getResourceAsStream("legacy_quiz_papers_v1_1_78.json")!!
            .bufferedReader()
            .use { it.readText() }

        val papers = QuizPaperCodec.decodeLegacyPapers(json)
        assertEquals(2, papers.size)

        val pdf = papers.first { it.id == "b10e8c6a-ae88-4c1c-a62c-6703e90f3413" }
        assertEquals("test pdf lookup", pdf.bookTitle)
        assertEquals("pdf", pdf.source)
        assertEquals("第 2-2 页", pdf.scopeLabel)
        assertEquals(2, pdf.chapterIndex)
        assertEquals(5, pdf.questions.size)
        assertEquals("C", pdf.questions[0].correctAnswer)
        assertEquals(4, pdf.questions[0].options.size)
        assertTrue(pdf.questions[0].questionOriginal.isNotBlank())

        val epub = papers.first { it.id == "011c5e80-8630-4ff4-852e-bbd885219d06" }
        assertEquals("epub", epub.source)
        assertEquals(1, epub.attempts.size)
        assertEquals(3, epub.attempts[0].score)
        assertEquals(5, epub.attempts[0].total)
    }

    @Test
    fun `legacy answers key is readable for migration`() {
        assertEquals(mapOf(3 to "B"), QuizPaperCodec.decodeLegacyAnswers("{\"3\":\"B\"}"))
    }

    /**
     * 迁移读的是**旧版本 App 写下的 JSON**，字段名一旦变动就会静默丢数据。
     * 这里用一段字面量 JSON 把线上的格式钉死。
     */
    @Test
    fun `legacy prefs json literal from v1_1_78 is readable`() {
        val json = """
        [{"id":"p-old","bookId":"b-1","bookTitle":"《旧卷》","chapterIndex":3,
          "chapterTitle":"第3章","scope":"chapter","scopeLabel":"第 3 章",
          "difficulty":"Intermediate","count":1,"createdAt":1699999999999,
          "questions":[{"id":1,"questionOriginal":"Q?","questionTranslation":"问题？",
            "options":["A. x","B. y"],"correctAnswer":"B","analysisOriginal":"why","analysisTranslation":"因为"}],
          "answers":{"1":"B"},"submitted":false,
          "attempts":[{"id":"t1","timestamp":88,"score":1,"total":1,"answers":{"1":"B"}}],
          "source":"epub"}]
        """.trimIndent()

        val paper = QuizPaperCodec.decodeLegacyPapers(json).single()
        assertEquals("p-old", paper.id)
        assertEquals("第 3 章", paper.scopeLabel)
        assertEquals(3, paper.chapterIndex)
        assertEquals("Q?", paper.questions.single().questionOriginal)
        assertEquals("B", paper.questions.single().correctAnswer)
        assertEquals(mapOf(1 to "B"), paper.answers)
        assertEquals(1, paper.attempts.single().score)
        assertEquals(mapOf(1 to "B"), paper.attempts.single().answers)
    }
}
