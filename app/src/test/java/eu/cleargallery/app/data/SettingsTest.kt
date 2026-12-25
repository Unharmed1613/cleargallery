package eu.cleargallery.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import eu.cleargallery.app.core.DEFAULT_PER_ROW
import eu.cleargallery.app.core.FolderKey
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val ODD = FolderKey("external_primary", "Pictures/Trip: 1, 2/🌞 Sea/")
private val ON_CARD = FolderKey("1a2b-3c4d", "Pictures/A/")

/** A store in memory whose reads fail as long as [broken], and whose writes wait for [gate] and fail while [full]. */
private class FakeStore : DataStore<Preferences> {
    val state = MutableStateFlow(emptyPreferences())
    var broken = false
    var full = false
    var reads = 0
    val writes = mutableListOf<Preferences>()
    var gate = CompletableDeferred(Unit)

    override val data: Flow<Preferences> = flow {
        reads++
        emitAll(state.onEach { if (broken) throw IOException("broken") })
    }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        gate.await()
        if (full) throw IOException("full")
        return transform(state.value).also {
            writes += it
            state.value = it
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsTest {
    @get:Rule val directory = TemporaryFolder()

    private val file by lazy { File(directory.root, "settings.preferences_pb") }
    private val failures = mutableListOf<Exception>()

    /** Runs [use] on the settings in [file], opened anew, as after a restart. */
    private fun <T> open(retryMs: Long = 60_000, use: suspend (Settings) -> T): T = runBlocking {
        val job = Job()
        // Through okio: with java.io.File, the JVM on Windows cannot replace a file that exists.
        val storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { file.toOkioPath() }
        val scope = CoroutineScope(Dispatchers.IO + job)
        val store = PreferenceDataStoreFactory.create(storage, scope = scope)
        try {
            withTimeout(5_000) { use(Settings(store, scope, retryMs) { failures += it }) }
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun nothingIsHiddenAtFirst() {
        assertEquals(emptySet<FolderKey>(), open { it.hidden.first() })
    }

    @Test fun hiddenFoldersSurviveARestart() {
        open { it.setHidden(ODD, true) }
        open { it.setHidden(ON_CARD, true) }

        assertEquals(setOf(ODD, ON_CARD), open { it.hidden.first() })
    }

    @Test fun aFolderCanBeShownAgain() {
        open {
            it.setHidden(ODD, true)
            it.setHidden(ON_CARD, true)
            it.setHidden(ODD, false)
        }

        assertEquals(setOf(ON_CARD), open { it.hidden.first() })
    }

    @Test fun anUnreadableFileHidesNothing() {
        file.writeText("no preferences")

        assertEquals(emptySet<FolderKey>(), open { it.hidden.first() })
        assertEquals(1, failures.size)
        assertEquals(true, failures.single() is IOException)
    }

    @Test fun aFailedWriteIsOnlyReported() {
        // A damaged file cannot be edited: this store has no handler that would replace it.
        file.writeText("no preferences")

        open { it.setHidden(ODD, true) }

        assertEquals(1, failures.size)
    }

    @Test fun fourPerRowAtFirst() {
        assertEquals(DEFAULT_PER_ROW, open { it.perRow.first() })
    }

    @Test fun theSizeSurvivesARestart() {
        open { it.setPerRow(6) }

        assertEquals(6, open { it.perRow.first() })
    }

    @Test fun theSizeIsAlwaysWithinItsLimits() {
        open { it.setPerRow(1) }
        assertEquals(2, open { it.perRow.first() })

        open { it.setPerRow(99) }
        assertEquals(6, open { it.perRow.first() })
    }

    @Test fun anUnreadableFileMeansFourPerRowUntilItCanBeRead() {
        open { it.setPerRow(3) }
        val good = file.readBytes()
        file.writeText("no preferences")

        val seen = open(retryMs = 20) { settings ->
            val before = settings.perRow.first()
            file.writeBytes(good)
            before to settings.perRow.first { it != before }
        }

        assertEquals(4 to 3, seen)
    }

    private fun TestScope.settings(store: FakeStore) = Settings(store, backgroundScope, 1_000) { failures += it }

    @Test fun aFailedReadIsTriedAgainForBothSettings() = runTest {
        val store = FakeStore()
        settings(store).run {
            setHidden(ODD, true)
            setPerRow(5)
        }
        store.broken = true
        val settings = settings(store)
        val hidden = mutableListOf<Set<FolderKey>>()
        val perRow = mutableListOf<Int>()
        backgroundScope.launch { settings.hidden.toList(hidden) }
        backgroundScope.launch { settings.perRow.toList(perRow) }
        runCurrent()
        // The defaults come at once, so that the timeline does not wait for the next try.
        assertEquals(listOf(emptySet<FolderKey>()), hidden)
        assertEquals(listOf(4), perRow)

        store.broken = false
        advanceTimeBy(1_001)

        assertEquals(listOf(emptySet(), setOf(ODD)), hidden)
        assertEquals(listOf(4, 5), perRow)
        assertEquals(1, failures.size)
    }

    @Test fun aGoodReadEndsTheGrowingPauses() = runTest {
        val store = FakeStore()
        settings(store).setPerRow(5)
        store.broken = true
        val perRow = mutableListOf<Int>()
        backgroundScope.launch { settings(store).perRow.toList(perRow) }
        // Tries after 0, 1, 3 and 6 seconds, the next one after 10.
        advanceTimeBy(6_001)
        assertEquals(4, store.reads)
        store.broken = false
        advanceTimeBy(4_000)
        assertEquals(5, store.reads)

        // The next write makes the running read fail.
        store.broken = true
        settings(store).setPerRow(6)
        runCurrent()
        store.broken = false
        advanceTimeBy(1_001)

        assertEquals(6, store.reads)
        // What was known holds until then, so no four in between.
        assertEquals(listOf(4, 5, 6), perRow)
    }

    @Test fun aFailedWriteOfTheSizeIsMadeUpFor() = runTest {
        val store = FakeStore().apply { full = true }
        val size = ChosenPerRow(settings(store), backgroundScope)
        size.choose(6)
        advanceTimeBy(500)
        assertEquals(6, size.value.value)
        assertEquals(1, failures.size)

        store.full = false
        advanceTimeBy(501)

        assertEquals(6, settings(store).perRow.first())
        // Once is enough.
        advanceTimeBy(60_000)
        assertEquals(1, store.writes.size)
    }

    @Test fun aNewerSizeIsNotHeldUpByAFailedWrite() = runTest {
        val store = FakeStore().apply { full = true }
        val size = ChosenPerRow(settings(store), backgroundScope)
        size.choose(6)
        runCurrent()
        store.full = false
        size.choose(3)
        runCurrent()

        assertEquals(3, settings(store).perRow.first())
        advanceTimeBy(60_000)
        assertEquals(1, store.writes.size)
    }

    @Test fun bothSettingsComeFromOneRead() = runTest {
        val store = FakeStore()
        val settings = settings(store)

        settings.hidden.first()
        settings.perRow.first()

        assertEquals(1, store.reads)
    }

    @Test fun aChosenSizeCountsBeforeItIsStoredAndTheLastOneIsStored() = runTest {
        val store = FakeStore()
        val size = ChosenPerRow(settings(store), backgroundScope)
        runCurrent()
        assertEquals(4, size.value.value)

        store.gate = CompletableDeferred()
        for (perRow in listOf(5, 6, 3)) {
            size.choose(perRow)
            runCurrent()
            assertEquals(perRow, size.value.value)
        }
        assertEquals(emptyList<Preferences>(), store.writes)

        store.gate.complete(Unit)
        runCurrent()
        assertEquals(3, size.value.value)
        assertEquals(3, settings(store).perRow.first())
    }

    @Test fun theSizeIsUnknownUntilTheSettingsAreRead() = runTest {
        val store = FakeStore()
        settings(store).setPerRow(2)

        val size = ChosenPerRow(settings(store), backgroundScope)

        // No four in between, which would show a grid that jumps.
        assertEquals(null, size.value.value)
        assertEquals(2, size.value.first { it != null })
    }

    @Test fun aBackupHidesFoldersInAdditionToThoseHidden() = runTest {
        val settings = settings(FakeStore())
        assertEquals(emptySet<FolderKey>() to null, settings.stored())
        settings.setHidden(ON_CARD, true)
        settings.setPerRow(3)

        settings.hide(setOf(ODD, ON_CARD))

        assertEquals(setOf(ODD, ON_CARD) to 3, settings.stored())
    }
}
