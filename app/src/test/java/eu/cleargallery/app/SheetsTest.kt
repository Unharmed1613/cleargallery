package eu.cleargallery.app

import eu.cleargallery.app.core.Picked
import eu.cleargallery.app.core.ShareOptions
import eu.cleargallery.app.core.foldersOf
import eu.cleargallery.app.core.item
import eu.cleargallery.app.data.Shared
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SheetsTest {
    private val items = listOf(item(1, 1), item(2, 2))
    private val picked = Picked(setOf(1, 2), "a")

    private inner class Screen(scope: TestScope) {
        val shares = ShareHolder(
            scope = scope.backgroundScope,
            messenger = Messenger(scope.backgroundScope) { false },
            version = { "a" },
            prepare = { _, _, _, _ -> awaitCancellation() },
            asIs = { Shared(it, "asis:${it.id}") },
            clock = { 0 },
        )
        val albums = AlbumChooser(
            scope = scope.backgroundScope,
            folders = flowOf(FolderList(foldersOf(items), emptyMap(), complete = true, version = "a")),
            version = { "a" },
            libraryChanged = {},
            place = { _, _, _, _ -> },
            worker = UnconfinedTestDispatcher(scope.testScheduler),
        )
        val sheets = Sheets(shares, albums)

        init {
            // The album sheet on screen.
            scope.backgroundScope.launch { albums.choice.collect {} }
        }
    }

    private fun test(run: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { run() }

    @Test fun theShareSheetTakesThePlaceOfTheAlbumSheet() = test {
        val screen = Screen(this)
        screen.sheets.album(picked)
        assertNotNull(screen.albums.choice.value)
        screen.sheets.share(items, "a")
        assertNotNull(screen.shares.choice.value)
        assertNull(screen.albums.choice.value)
    }

    @Test fun theAlbumSheetTakesThePlaceOfTheShareSheet() = test {
        val screen = Screen(this)
        screen.sheets.share(items, "a")
        screen.sheets.album(picked)
        assertNull(screen.shares.choice.value)
        assertNotNull(screen.albums.choice.value)
    }

    @Test fun aShareSheetThatDoesNotOpenClosesNothing() = test {
        val screen = Screen(this)
        screen.sheets.share(items, "a")
        screen.shares.start(ShareOptions())
        screen.sheets.album(picked)
        // One share is still being prepared.
        screen.sheets.share(items, "a")
        assertNull(screen.shares.choice.value)
        assertNotNull(screen.albums.choice.value)
    }
}
