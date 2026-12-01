package com.owlynights.mihonlift.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

enum class ChapterType { FOLDER, CBZ }

enum class ChapterStatus {
    /** Seen on disk, never processed. */
    NEW,

    /** In the upscale queue. */
    PENDING,
    RUNNING,
    DONE,

    /** Every page was skipped (already large enough, unsupported, ...). */
    SKIPPED,
    FAILED,

    /** Deleted from disk (by Mihon) - kept so the UI can show it, removed on the next scan. */
    GONE,

    /** Originals were restored by the user; auto-upscale ignores it. */
    RESTORED,

    /** Removed from the queue before it was upscaled; auto-upscale ignores it, Upscale still works. */
    EXCLUDED,
}

@Entity(
    tableName = "chapters",
    indices = [Index("status"), Index("source", "manga")],
)
data class ChapterEntity(
    /** Path relative to the downloads folder: "<source>/<manga>/<chapter dir | chapter.cbz>". */
    @PrimaryKey val relPath: String,
    val source: String,
    val manga: String,
    /** Display name (chapter dir name, .cbz stripped). */
    val name: String,
    val type: ChapterType,
    val documentId: String,
    val pageCount: Int,
    val sizeBytes: Long,
    val lastModified: Long,
    /** Fingerprint of the chapter as currently on disk. */
    val fingerprint: String,
    val status: ChapterStatus = ChapterStatus.NEW,
    /** configHash the chapter was upscaled with. */
    val configHash: String? = null,
    val configSummary: String? = null,
    /** Fingerprint right after we wrote it; differs => Mihon re-downloaded the chapter. */
    val doneFingerprint: String? = null,
    val pagesDone: Int = 0,
    val pagesSkipped: Int = 0,
    val lastError: String? = null,
    val queuedAt: Long = 0,
    val updatedAt: Long = System.currentTimeMillis(),
    val upscaledAt: Long = 0,
    val bytesBefore: Long = 0,
    val bytesAfter: Long = 0,
    /** True once a verified backup of the originals exists (whole .cbz, or every page of a folder). */
    val hasBackup: Boolean = false,
    val seenAt: Long = System.currentTimeMillis(),
) {
    val mangaKey: String get() = "$source/$manga"
}

enum class PageState { BACKED_UP, DONE, SKIPPED }

/** Per-page journal for folder chapters, so an interrupted chapter resumes safely. */
@Entity(tableName = "pages", primaryKeys = ["chapterPath", "origName"])
data class PageEntity(
    val chapterPath: String,
    val origName: String,
    /** Name in the chapter folder after processing (differs when converted, e.g. .avif -> .webp). */
    val liveName: String,
    val state: PageState,
    val origSize: Long,
    val writtenSize: Long = 0,
    /** Where the original copy lives: "backup" (backup tree) or "cache" (app cache, backups off). */
    val origLocation: String,
    /** configHash the DONE / SKIPPED decision was made with. */
    val configHash: String? = null,
    val note: String? = null,
)

@Dao
interface ChapterDao {
    @Query("SELECT * FROM chapters WHERE status != 'GONE' ORDER BY source, manga")
    fun observeAll(): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters")
    suspend fun getAll(): List<ChapterEntity>

    @Query("SELECT * FROM chapters WHERE source = :source AND manga = :manga AND status != 'GONE'")
    fun observeManga(source: String, manga: String): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE source = :source AND manga = :manga AND status != 'GONE'")
    suspend fun getManga(source: String, manga: String): List<ChapterEntity>

    @Query("SELECT * FROM chapters WHERE relPath = :relPath")
    suspend fun get(relPath: String): ChapterEntity?

    @Query("SELECT * FROM chapters WHERE relPath = :relPath")
    fun observe(relPath: String): Flow<ChapterEntity?>

    @Query("SELECT * FROM chapters WHERE status IN ('PENDING','RUNNING') ORDER BY status = 'RUNNING' DESC, queuedAt, relPath")
    fun observeQueue(): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE status = 'PENDING' ORDER BY queuedAt, relPath LIMIT 1")
    suspend fun nextPending(): ChapterEntity?

    @Query("SELECT COUNT(*) FROM chapters WHERE status = 'PENDING'")
    suspend fun pendingCount(): Int

    @Query("SELECT COUNT(*) FROM chapters WHERE status = 'RUNNING'")
    suspend fun runningCount(): Int

    @Query("UPDATE chapters SET status = 'PENDING' WHERE status = 'RUNNING'")
    suspend fun resetRunning(): Int

    @Upsert
    suspend fun upsert(chapter: ChapterEntity)

    @Upsert
    suspend fun upsertAll(chapters: List<ChapterEntity>)

    @Query("DELETE FROM chapters WHERE relPath IN (:paths)")
    suspend fun deleteAll(paths: List<String>)

    @Query("UPDATE chapters SET status = 'NEW', queuedAt = 0 WHERE status = 'PENDING'")
    suspend fun clearQueue()

    @Query("UPDATE chapters SET pagesDone = :done, pagesSkipped = :skipped, updatedAt = :now WHERE relPath = :relPath")
    suspend fun updateProgress(relPath: String, done: Int, skipped: Int, now: Long = System.currentTimeMillis())
}

@Dao
interface PageDao {
    @Query("SELECT * FROM pages WHERE chapterPath = :chapterPath")
    suspend fun forChapter(chapterPath: String): List<PageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(page: PageEntity)

    /** Makes every page decision stale, so the next run redoes them from the originals. */
    @Query("UPDATE pages SET configHash = NULL WHERE chapterPath = :chapterPath")
    suspend fun invalidate(chapterPath: String)

    @Query("DELETE FROM pages WHERE chapterPath = :chapterPath")
    suspend fun clearChapter(chapterPath: String)

    @Transaction
    @Query("DELETE FROM pages WHERE chapterPath IN (:paths)")
    suspend fun clearChapters(paths: List<String>)
}

@Database(entities = [ChapterEntity::class, PageEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chapters(): ChapterDao
    abstract fun pages(): PageDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "mihonlift.db")
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
