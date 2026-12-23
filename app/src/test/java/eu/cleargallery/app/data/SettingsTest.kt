package eu.cleargallery.app.data

import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import eu.cleargallery.app.core.FolderKey
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val ODD = FolderKey("external_primary", "Pictures/Trip: 1, 2/🌞 Sea/")
private val ON_CARD = FolderKey("1a2b-3c4d", "Pictures/A/")

class SettingsTest {
    @get:Rule val directory = TemporaryFolder()

    private val file by lazy { File(directory.root, "settings.preferences_pb") }
    private val failures = mutableListOf<Exception>()

    /** Runs [use] on the settings in [file], opened anew, as after a restart. */
    private fun <T> open(use: suspend (Settings) -> T): T = runBlocking {
        val job = Job()
        // Through okio: with java.io.File, the JVM on Windows cannot replace a file that exists.
        val storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { file.toOkioPath() }
        val store = PreferenceDataStoreFactory.create(storage, scope = CoroutineScope(Dispatchers.IO + job))
        try {
            withTimeout(5_000) { use(Settings(store) { failures += it }) }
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
}
