package com.moyue.ai.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * 「我的试卷」DAO —— 单行读写，绝不做「全表读改写」。
 */
@Dao
interface QuizPaperDao {
    @Query("SELECT * FROM quiz_papers")
    fun observeAll(): Flow<List<QuizPaperEntity>>

    @Query("SELECT * FROM quiz_papers")
    suspend fun getAllOnce(): List<QuizPaperEntity>

    @Query("SELECT * FROM quiz_papers WHERE id = :id")
    suspend fun getById(id: String): QuizPaperEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: QuizPaperEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<QuizPaperEntity>)

    @Query("DELETE FROM quiz_papers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM quiz_papers WHERE bookId = :bookId")
    suspend fun deleteByBook(bookId: String)

    @Query("SELECT COUNT(*) FROM quiz_papers")
    suspend fun count(): Int
}
