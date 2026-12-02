package tw.luitl.noveltranslator.cache

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.TimeUnit

class RoomTranslationCacheTest {
    @Test
    fun pruneExpiredDeletesRowsOlderThanRetention() = runBlocking {
        val dao = RecordingDao()
        val now = TimeUnit.DAYS.toMillis(1_000)

        RoomTranslationCache(dao).pruneExpired(now)

        assertEquals(listOf(now - TimeUnit.DAYS.toMillis(180)), dao.deleteCutoffs)
    }

    private class RecordingDao : TranslationDao {
        val deleteCutoffs = mutableListOf<Long>()

        override suspend fun deleteOlderThan(cutoffEpochMillis: Long): Int {
            deleteCutoffs += cutoffEpochMillis
            return 0
        }

        override suspend fun loadChapter(
            serverBaseKey: String,
            serverNamespace: String,
            chapterKey: String,
            targetLanguage: String,
        ): List<CachedTranslationEntity> = emptyList()

        override suspend fun confirmedNamespace(serverBaseKey: String): String? = null
        override suspend fun upsertAll(entries: List<CachedTranslationEntity>) = Unit
        override suspend fun upsertNamespace(entry: ServerNamespaceEntity) = Unit
        override suspend fun clearTranslations() = Unit
        override suspend fun clearNamespaces() = Unit
    }
}
