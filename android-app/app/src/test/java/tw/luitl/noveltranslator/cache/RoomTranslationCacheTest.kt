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

    @Test
    fun loadChapterSeparatesTraditionalAndSimplifiedChineseEntries() = runBlocking {
        val dao = RecordingDao()
        val cache = RoomTranslationCache(dao)
        cache.save(
            listOf(
                CachedTranslationEntity(
                    serverBaseKey = "on-device",
                    serverNamespace = "ns",
                    chapterKey = "ch-1",
                    sourceHash = "hash-1",
                    targetLanguage = "zh-Hant-TW",
                    translatedText = "他不在這裡。",
                    updatedAtEpochMillis = 1L,
                ),
                CachedTranslationEntity(
                    serverBaseKey = "on-device",
                    serverNamespace = "ns",
                    chapterKey = "ch-1",
                    sourceHash = "hash-1",
                    targetLanguage = "zh-CN",
                    translatedText = "他不在这里。",
                    updatedAtEpochMillis = 2L,
                ),
            ),
        )

        val tw = cache.loadChapter("on-device", "ns", "ch-1", "zh-Hant-TW")
        val cn = cache.loadChapter("on-device", "ns", "ch-1", "zh-CN")
        assertEquals(listOf("他不在這裡。"), tw.map(CachedTranslationEntity::translatedText))
        assertEquals(listOf("他不在这里。"), cn.map(CachedTranslationEntity::translatedText))
    }

    private class RecordingDao : TranslationDao {
        val deleteCutoffs = mutableListOf<Long>()
        private val rows = linkedMapOf<List<String>, CachedTranslationEntity>()

        override suspend fun deleteOlderThan(cutoffEpochMillis: Long): Int {
            deleteCutoffs += cutoffEpochMillis
            return 0
        }

        override suspend fun loadChapter(
            serverBaseKey: String,
            serverNamespace: String,
            chapterKey: String,
            targetLanguage: String,
        ): List<CachedTranslationEntity> = rows.values.filter {
            it.serverBaseKey == serverBaseKey &&
                it.serverNamespace == serverNamespace &&
                it.chapterKey == chapterKey &&
                it.targetLanguage == targetLanguage
        }

        override suspend fun confirmedNamespace(serverBaseKey: String): String? = null
        override suspend fun upsertAll(entries: List<CachedTranslationEntity>) {
            entries.forEach { entry ->
                rows[
                    listOf(
                        entry.serverBaseKey,
                        entry.serverNamespace,
                        entry.chapterKey,
                        entry.sourceHash,
                        entry.targetLanguage,
                    ),
                ] = entry
            }
        }
        override suspend fun upsertNamespace(entry: ServerNamespaceEntity) = Unit
        override suspend fun clearTranslations() = Unit
        override suspend fun clearNamespaces() = Unit
    }
}
