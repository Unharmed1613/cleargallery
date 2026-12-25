package eu.cleargallery.app.data

import eu.cleargallery.app.core.Favorite
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.UNRESOLVED
import eu.cleargallery.app.core.item
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/** The database as a list in memory. */
private class FakeDao : FavoritesDao() {
    private data class Tables(val rows: List<FavoriteRow> = emptyList(), val version: String? = null)

    private val tables = MutableStateFlow(Tables())
    private var nextKey = 1L
    var writes = 0
        private set

    /** Holds back the next read of the rows until completed. */
    var gate: CompletableDeferred<Unit>? = null

    /** Thrown by every read of the rows while set. */
    var failure: Exception? = null

    val favorites get() = tables.value.rows.map { it.favorite }
    val storedVersion get() = tables.value.version

    override fun observe(): Flow<List<StoredFavorite>> =
        tables.map { t -> t.rows.map { StoredFavorite(it.favorite, t.version) } }

    override suspend fun rows(): List<FavoriteRow> {
        failure?.let { throw it }
        val rows = tables.value.rows
        gate?.also { gate = null }?.await()
        return rows
    }

    override suspend fun version() = tables.value.version

    override suspend fun insert(rows: List<FavoriteRow>) {
        if (rows.isEmpty()) return
        writes++
        tables.value = tables.value.copy(rows = tables.value.rows + rows.map { it.copy(rowKey = nextKey++) })
    }

    override suspend fun delete(rows: List<FavoriteRow>) {
        if (rows.isEmpty()) return
        writes++
        val keys = rows.map { it.rowKey }.toSet()
        tables.value = tables.value.copy(rows = tables.value.rows.filterNot { it.rowKey in keys })
    }

    override suspend fun clear() {
        writes++
        tables.value = tables.value.copy(rows = emptyList())
    }

    override suspend fun setVersion(version: StoredVersion) {
        writes++
        tables.value = tables.value.copy(version = version.version)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FavoritesTest {
    private val a = item(1, 1_000)
    private val b = item(2, 2_000)

    private fun whole(vararg items: MediaItem, version: String? = "v1") =
        MediaList(items.toList(), complete = true, version = version, full = true)

    private val dao = FakeDao()
    private val library = MutableStateFlow<MediaList?>(whole(a, b))
    private val favorites = Favorites(dao, library)

    private fun saved(item: MediaItem, id: Long = item.id) =
        Favorite(id, item.volume, item.relativePath, item.name, item.size)

    /** What the matching does with [lists], one after the other. */
    private fun kotlinx.coroutines.test.TestScope.matching() =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { favorites.keepMatched() }

    private suspend fun ids() = favorites.marked.first().ids

    private fun load(list: MediaList) = runBlocking {
        library.value = list
        favorites.match(list)
    }

    @Test fun setAndUnset() = runBlocking {
        favorites.set(listOf(a, b), on = true)
        favorites.set(listOf(a), on = true)

        assertEquals(listOf(saved(a), saved(b)), dao.favorites)
        assertEquals("v1", dao.storedVersion)
        assertEquals(setOf(1L, 2L), ids())

        favorites.set(listOf(a), on = false)

        assertEquals(setOf(2L), ids())
        assertEquals(listOf(saved(b)), dao.favorites)
    }

    @Test fun nothingIsWrittenWhenNothingChanged() = runBlocking {
        favorites.set(listOf(a), on = true)
        val writes = dao.writes

        favorites.set(listOf(a), on = true)
        favorites.set(listOf(b), on = false)
        favorites.match(whole(a, b))

        assertEquals(writes, dao.writes)
    }

    @Test fun aRenamedFavoriteIsStoredUnderItsNewName() = runBlocking {
        favorites.set(listOf(a), on = true)
        val renamed = a.copy(name = "renamed.jpg", relativePath = "Pictures/")

        load(whole(renamed, b))

        assertEquals(listOf(saved(renamed)), dao.favorites)
        assertEquals(setOf(1L), ids())
    }

    @Test fun onlyACompleteListReadWithFullAccessIsMatched() = runTest {
        favorites.set(listOf(a), on = true)
        val writes = dao.writes
        matching()

        library.value = MediaList(emptyList(), complete = false, version = "v2", full = true)
        library.value = MediaList(emptyList(), complete = true, version = "v2", full = false)
        library.value = MediaList(emptyList(), complete = true, version = null, full = true)
        testScheduler.advanceUntilIdle()

        assertEquals(writes, dao.writes)
        assertEquals("v1", dao.storedVersion)
        assertEquals(listOf(saved(a)), dao.favorites)
    }

    @Test fun eachWholeListIsMatched() = runBlocking {
        favorites.set(listOf(a), on = true)
        val job = launch { favorites.keepMatched() }

        library.value = whole(item(9, 1).copy(name = a.name, size = a.size), version = "v2")

        withTimeout(5_000) { while (dao.storedVersion != "v2") yield() }
        job.cancel()
        assertEquals(listOf(saved(a, id = 9)), dao.favorites)
    }

    @Test fun aFavoriteNeverMovesToAnotherPictureAfterAVersionChange() = runBlocking {
        favorites.set(listOf(a), on = true)
        val stranger = a.copy(name = "stranger.jpg")

        load(whole(stranger, version = "v2"))

        assertEquals("v2", dao.storedVersion)
        assertEquals(listOf(saved(a, id = UNRESOLVED)), dao.favorites)
        assertEquals(emptySet<Long>(), ids())

        load(whole(stranger, b, version = "v2"))

        assertEquals(emptySet<Long>(), ids())

        load(whole(stranger, a.copy(id = 8), version = "v2"))

        assertEquals(listOf(saved(a, id = 8)), dao.favorites)
        assertEquals(setOf(8L), ids())
    }

    @Test fun beforeTheMatchingOldNumbersDoNotCount() = runBlocking {
        favorites.set(listOf(a), on = true)
        val stranger = a.copy(name = "stranger.jpg")

        // The first items after a version change, or a selection of photos: never matched.
        library.value = MediaList(listOf(stranger, a.copy(id = 8)), complete = false, version = "v2")

        assertEquals(setOf(8L), ids())
        assertEquals("v1", dao.storedVersion)
    }

    @Test fun setOnNumbersNotYetMatchedMeansTheFileNotTheNumber() = runBlocking {
        favorites.set(listOf(a, b), on = true)
        // The numbers of the two are swapped, and nothing has been matched since.
        val newA = a.copy(id = 2)
        val newB = b.copy(id = 1)
        library.value = MediaList(listOf(newA, newB), complete = true, version = "v2")

        favorites.set(listOf(newA), on = false)

        assertEquals(listOf(saved(b)), dao.favorites)
        assertEquals(setOf(1L), ids())
    }

    @Test fun aFileUnderANewNumberIsFoundAgain() = runBlocking {
        favorites.set(listOf(a), on = true)

        load(whole(a.copy(id = 8), b))

        assertEquals(listOf(saved(a, id = 8)), dao.favorites)
        assertEquals(setOf(8L), ids())
    }

    @Test fun twoRowsForOneItemAreStoredAsOne() = runBlocking {
        favorites.set(listOf(a), on = true)
        val renumbered = a.copy(id = 8)
        library.value = whole(renumbered, b)
        favorites.set(listOf(renumbered), on = true)

        load(whole(renumbered, b))

        assertEquals(listOf(saved(a, id = 8)), dao.favorites)
    }

    @Test fun aListThatIsOnlyPartOfTheLibraryNeverChangesANumber() = runBlocking {
        favorites.set(listOf(a), on = true)

        library.value = MediaList(listOf(a.copy(id = 8), b), complete = true, version = "v1")
        favorites.set(listOf(b), on = true)

        assertEquals(listOf(saved(a), saved(b)), dao.favorites)
    }

    // MediaStore was rebuilt while the caller held on to the items: their numbers belong to other files now.
    private val stranger = a.copy(name = "stranger.jpg")
    private val renumberedA = a.copy(id = 8)

    @Test fun markingAnOutdatedItemGoesByItsFile() = runBlocking {
        load(whole(stranger, renumberedA, version = "v2"))

        favorites.set(listOf(a), on = true)

        assertEquals(listOf(saved(a, id = 8)), dao.favorites)
        assertEquals(setOf(8L), ids())
    }

    @Test fun markingAnOutdatedItemWhoseFileIsGoneStoresNoNumber() = runBlocking {
        load(whole(stranger, version = "v2"))

        favorites.set(listOf(a), on = true)

        assertEquals(listOf(saved(a, id = UNRESOLVED)), dao.favorites)
        assertEquals(emptySet<Long>(), ids())
    }

    @Test fun unmarkingAnOutdatedItemGoesByItsFile() = runBlocking {
        load(whole(stranger, renumberedA, version = "v2"))
        favorites.set(listOf(stranger, renumberedA), on = true)

        favorites.set(listOf(a), on = false)

        assertEquals(listOf(saved(stranger)), dao.favorites)

        favorites.set(listOf(a), on = false)

        assertEquals(listOf(saved(stranger)), dao.favorites)
    }

    @Test fun unmarkingAnOutdatedItemWhoseFileIsGoneRemovesOnlyItsOwnMark() = runBlocking {
        favorites.set(listOf(a), on = true)
        load(whole(stranger, version = "v2"))
        favorites.set(listOf(stranger), on = true)

        favorites.set(listOf(a), on = false)

        assertEquals(listOf(saved(stranger)), dao.favorites)
    }

    @Test fun unmarkingAlsoRemovesTheRowThatStillHasTheOldNumber() = runBlocking {
        favorites.set(listOf(a), on = true)
        library.value = whole(renumberedA, b)

        favorites.set(listOf(renumberedA), on = false)

        assertEquals(emptyList<Favorite>(), dao.favorites)
    }

    @Test fun aLaunchedSetWritesInTheGivenScope() = runBlocking {
        favorites.launchSet(this, listOf(a), on = true) { throw it }.join()

        assertEquals(listOf(saved(a)), dao.favorites)
    }

    @Test fun aFailingLaunchedSetIsReportedAndDoesNotEndTheScope() = runBlocking {
        val broken = IOException("disk full")
        dao.failure = broken
        val failures = mutableListOf<Exception>()

        coroutineScope { favorites.launchSet(this, listOf(a), on = true) { failures += it } }

        // Coroutines may hand on a copy with a longer stack trace.
        assertEquals(listOf(broken.message), failures.map { it.message })
    }

    @Test fun aSetDuringAMatchingIsNotLost() = runBlocking {
        favorites.set(listOf(a), on = true)
        val renamed = a.copy(name = "renamed.jpg")
        library.value = whole(renamed, b)
        val gate = CompletableDeferred<Unit>()
        dao.gate = gate

        val match = launch(start = CoroutineStart.UNDISPATCHED) { favorites.match(whole(renamed, b)) }
        withTimeout(5_000) { while (dao.gate != null) yield() }
        val set = launch(start = CoroutineStart.UNDISPATCHED) { favorites.set(listOf(b), on = true) }
        // Time for the set to get as far as it can while the matching holds what it read.
        kotlinx.coroutines.delay(100)
        gate.complete(Unit)
        match.join()
        set.join()

        assertEquals(listOf(saved(renamed), saved(b)), dao.favorites)
    }

    @Test fun aBackupAddsFavoritesByTheirFiles() = runBlocking {
        favorites.set(listOf(a), on = true)
        val elsewhere = saved(b).copy(id = UNRESOLVED, name = "not here yet.jpg")

        // The number in a backup would be one of another phone.
        favorites.restore(listOf(saved(a, 7), saved(b, 8), saved(b, 9), elsewhere))

        assertEquals(setOf(1L, 2L), ids())
        assertEquals(listOf(saved(a), saved(b, UNRESOLVED), elsewhere), dao.favorites)

        favorites.match(whole(a, b))
        assertEquals(listOf(saved(a), saved(b), elsewhere), favorites.stored())
    }
}
