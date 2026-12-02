package tw.luitl.noveltranslator.cache

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import java.util.concurrent.TimeUnit

private val CACHE_RETENTION_MILLIS = TimeUnit.DAYS.toMillis(180)

@Entity(
    tableName = "translated_paragraphs",
    primaryKeys = ["serverBaseKey", "serverNamespace", "chapterKey", "sourceHash", "targetLanguage"],
    indices = [
        Index(value = ["serverBaseKey", "serverNamespace", "chapterKey", "targetLanguage"]),
        Index(value = ["serverBaseKey", "updatedAtEpochMillis"]),
    ],
)
data class CachedTranslationEntity(
    val serverBaseKey: String,
    val serverNamespace: String,
    val chapterKey: String,
    val sourceHash: String,
    val targetLanguage: String,
    val translatedText: String,
    val updatedAtEpochMillis: Long,
)

@Entity(tableName = "server_namespace_state")
data class ServerNamespaceEntity(
    @PrimaryKey val serverBaseKey: String,
    val serverNamespace: String,
    val confirmedAtEpochMillis: Long,
)

@Dao
interface TranslationDao {
    @Query(
        """SELECT * FROM translated_paragraphs
           WHERE serverBaseKey = :serverBaseKey AND serverNamespace = :serverNamespace
             AND chapterKey = :chapterKey AND targetLanguage = :targetLanguage""",
    )
    suspend fun loadChapter(
        serverBaseKey: String,
        serverNamespace: String,
        chapterKey: String,
        targetLanguage: String,
    ): List<CachedTranslationEntity>

    @Query("SELECT serverNamespace FROM server_namespace_state WHERE serverBaseKey = :serverBaseKey")
    suspend fun confirmedNamespace(serverBaseKey: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<CachedTranslationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNamespace(entry: ServerNamespaceEntity)

    @Query("DELETE FROM translated_paragraphs WHERE updatedAtEpochMillis < :cutoffEpochMillis")
    suspend fun deleteOlderThan(cutoffEpochMillis: Long): Int

    @Query("DELETE FROM translated_paragraphs")
    suspend fun clearTranslations()

    @Query("DELETE FROM server_namespace_state")
    suspend fun clearNamespaces()

    @Transaction
    suspend fun clearAll() {
        clearTranslations()
        clearNamespaces()
    }
}

@Database(
    entities = [CachedTranslationEntity::class, ServerNamespaceEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun translationDao(): TranslationDao
}

interface TranslationCache {
    suspend fun loadChapter(
        serverBaseKey: String,
        serverNamespace: String,
        chapterKey: String,
        targetLanguage: String,
    ): List<CachedTranslationEntity>

    suspend fun confirmedNamespace(serverBaseKey: String): String?

    suspend fun saveConfirmedNamespace(
        serverBaseKey: String,
        serverNamespace: String,
        confirmedAtEpochMillis: Long,
    )

    suspend fun save(entries: List<CachedTranslationEntity>)

    suspend fun clear()
}

class RoomTranslationCache(
    private val dao: TranslationDao,
) : TranslationCache {
    override suspend fun loadChapter(
        serverBaseKey: String,
        serverNamespace: String,
        chapterKey: String,
        targetLanguage: String,
    ): List<CachedTranslationEntity> = dao.loadChapter(
        serverBaseKey,
        serverNamespace,
        chapterKey,
        targetLanguage,
    )

    override suspend fun confirmedNamespace(serverBaseKey: String): String? =
        dao.confirmedNamespace(serverBaseKey)

    override suspend fun saveConfirmedNamespace(
        serverBaseKey: String,
        serverNamespace: String,
        confirmedAtEpochMillis: Long,
    ) = dao.upsertNamespace(
        ServerNamespaceEntity(serverBaseKey, serverNamespace, confirmedAtEpochMillis),
    )

    override suspend fun save(entries: List<CachedTranslationEntity>) {
        if (entries.isNotEmpty()) dao.upsertAll(entries)
    }

    override suspend fun clear() = dao.clearAll()

    /** Rows are only ever upserted, so drop the ones nobody has rewritten for months. */
    suspend fun pruneExpired(nowEpochMillis: Long) {
        dao.deleteOlderThan(nowEpochMillis - CACHE_RETENTION_MILLIS)
    }
}
