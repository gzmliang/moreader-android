package com.moyue.ai.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 「我的试卷」持久化实体 —— 一份卷子一行（题目/作答/成绩历史存 JSON 列）。
 *
 * 为什么从 SharedPreferences 迁到 SQLite：
 * 旧方案把**全部卷子**塞进一个 SharedPreferences 字符串，答题时每点一个选项都要
 * 「解析全表 → 改一份 → 序列化全表 → 重写整个 XML」，且发生在主线程。
 * 卷子越攒越多，这个全量读改写就越来越重（大量临时对象 + 主线程卡顿）。
 * 改为一卷一行后，单次作答只重写自己那一行。
 */
@Entity(tableName = "quiz_papers")
data class QuizPaperEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val bookTitle: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val scope: String,
    val scopeLabel: String,
    val difficulty: String,
    val count: Int,
    val createdAt: Long,
    val questionsJson: String,
    val answersJson: String,
    val submitted: Boolean,
    val attemptsJson: String,
    val source: String,
)
