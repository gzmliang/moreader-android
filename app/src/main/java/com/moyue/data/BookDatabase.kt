package com.moyue.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.moyue.app.data.models.Book
import com.moyue.app.data.models.Bookmark
import com.moyue.app.data.models.Highlight
import com.moyue.app.data.models.Vocabulary
import com.moyue.ai.data.QuizPaperDao
import com.moyue.ai.data.QuizPaperEntity

@Database(entities = [Book::class, Bookmark::class, Highlight::class, Vocabulary::class, QuizPaperEntity::class], version = 10, exportSchema = false)
abstract class BookDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun highlightDao(): HighlightDao
    abstract fun vocabularyDao(): VocabularyDao
    abstract fun quizPaperDao(): QuizPaperDao

    companion object {
        @Volatile
        private var INSTANCE: BookDatabase? = null

        fun getInstance(context: Context): BookDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    BookDatabase::class.java,
                    "moreader.db"
                )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
                .fallbackToDestructiveMigration()
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
