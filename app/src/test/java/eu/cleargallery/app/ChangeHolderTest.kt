package eu.cleargallery.app

import eu.cleargallery.app.core.Change
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.folder
import eu.cleargallery.app.core.item
import eu.cleargallery.app.core.undone
import eu.cleargallery.app.data.CopyResult
import eu.cleargallery.app.data.copyInOrder
import eu.cleargallery.app.ui.ChangeAccess
import eu.cleargallery.app.ui.ChangeResult
import eu.cleargallery.app.ui.changeInBatches
import eu.cleargallery.app.ui.columnsOf
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChangeHolderTest {
    private val two = listOf(item(1, 1000), item(2, 2000))
    private val album = FolderKey("external_primary", "Pictures/Urlaub/")
    private val stale = moved(0, undo = false, stale = true)

    private fun moved(done: Int, failed: Int = 0, undo: Boolean = true, stale: Boolean = false) =
        ChangeMessage(ChangeKind.MOVED, done, failed, "Urlaub", undo, stale)

    private fun movedBack(done: Int, failed: Int, stale: Boolean = false) =
        ChangeMessage(ChangeKind.MOVED_BACK, done, failed, null, undo = false, stale)

    private fun copied(done: Int, failed: Int = 0, stale: Boolean = false, note: ChangeNote? = null) =
        ChangeMessage(ChangeKind.COPIED, done, failed, "Urlaub", undo = false, stale, note)

    /** Android behind the real order of steps, see [changeInBatches] and [copyInOrder]. */
    private class Access : ChangeAccess {
        val asked = mutableListOf<List<Change>>()
        var manages = true
        var version: String? = "a"
        var agrees = true
        var apply: (Change) -> Boolean = { true }

        /** Where the files are that have been changed. A number is added to a name that is [taken]. */
        val files = mutableMapOf<Long, MediaItem>()
        var taken: String? = null

        /** Changes [files] as Android does: what is not written stays. */
        fun keepFiles() {
            apply = { change ->
                val file = files[change.item.id] ?: change.item
                val columns = columnsOf(change)
                val path = columns["relative_path"] ?: file.relativePath
                val name = columns["_display_name"] ?: file.name
                val collides = name == taken && path != file.relativePath
                files[file.id] = file.copy(relativePath = path, name = if (collides) name.replace(".", " (1).") else name)
                true
            }
        }

        /** The items of each call and the folder they were to be copied to. */
        val copies = mutableListOf<Pair<List<MediaItem>, FolderKey>>()
        var free: Long? = null
        var withoutPlace = false
        var copyItem: suspend (MediaItem) -> Unit = {}

        /** Set to keep a request waiting. */
        var waiting: CompletableDeferred<Unit>? = null

        override suspend fun change(
            changes: List<Change>,
            holds: suspend () -> Boolean,
            onDone: (Int) -> Unit,
        ): ChangeResult {
            asked += changes
            return changeInBatches(
                changes,
                holds = holds,
                onDone = onDone,
                onFailure = {},
                mayWrite = { false },
                ask = {
                    waiting?.await()
                    agrees
                },
                current = { files[it.id] ?: it },
                apply = { apply(it) },
            )
        }

        override suspend fun copy(
            items: List<MediaItem>,
            to: FolderKey,
            holds: suspend () -> Boolean,
            onDone: (Int) -> Unit,
        ): CopyResult {
            copies += items to to
            return copyInOrder(items, { free }, { it.size }, holds, onDone, onFailure = {}) { copyItem(it) }
                .copy(withoutPlace = withoutPlace)
        }

        override suspend fun libraryVersion() = version
        override fun managesMedia() = manages
        override suspend fun openMediaAccessSettings() = true
    }

    private class Screen(scope: TestScope) {
        val said = mutableListOf<Message>()

        /** Completed with true when the user taps undo on the message of the same place in [said]. */
        val taps = mutableListOf<CompletableDeferred<Boolean>>()
        val dismissed = mutableListOf<Message>()
        val deselected = mutableListOf<List<Long>>()
        var changed = 0

        /** What the clock shows. */
        var now = 0L
        val messenger = Messenger(scope.backgroundScope) { message ->
            said += message
            val tap = CompletableDeferred<Boolean>().also { taps += it }
            try {
                tap.await()
            } catch (e: CancellationException) {
                dismissed += message
                throw e
            }
        }
        val gate = MediaAccessGate(canOffer = true, offered = { false }, setOffered = {})
        val holder = ChangeHolder(
            scope = scope.backgroundScope,
            messenger = messenger,
            gate = gate,
            deselect = { items -> deselected += items.map { it.id } },
            changed = { changed++ },
            worker = EmptyCoroutineContext,
            clock = { now },
        )

        /** Follows the library for both, as in the app. */
        val trash = TrashHolder(
            scope = scope.backgroundScope,
            messenger = messenger,
            gate = gate,
            deselect = {},
            clearSelection = {},
            removed = { _, _ -> },
            changed = {},
            worker = EmptyCoroutineContext,
        )
    }

    /** Moves [items], read under the version "a". */
    private fun Screen.move(items: List<MediaItem>, access: Access) = holder.move({ items }, album, "a", access)

    /** Copies [items], read under the version "a". */
    private fun Screen.copy(items: List<MediaItem>, access: Access) = holder.copy({ items }, album, "a", access)

    private fun test(run: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { run() }

    @Test fun aMoveIsSaidAndLeavesTheSelection() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(two, access)
        assertEquals(two.map { Change(it, to = album) }, access.asked.single())
        assertEquals(listOf<Message>(moved(2)), screen.said)
        assertEquals(listOf(listOf(1L, 2L)), screen.deselected)
        assertEquals(1, screen.changed)
        assertNull(screen.holder.progress.value)
    }

    @Test fun undoTakesEverythingBackWithoutAWord() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(two, access)
        screen.taps.single().complete(true)
        assertEquals(two.map { Change(it, to = album).undone() }, access.asked.last())
        assertEquals(1, screen.said.size)
        assertEquals(2, screen.changed)
    }

    @Test fun undoTakesBackOnlyWhatWasMoved() = test {
        val screen = Screen(this)
        val access = Access().apply { apply = { it.item.id == 1L } }
        screen.move(two, access)
        assertEquals(listOf<Message>(moved(1, failed = 1)), screen.said)
        assertEquals(listOf(listOf(1L)), screen.deselected)
        screen.taps.single().complete(true)
        assertEquals(listOf(1L), access.asked.last().map { it.item.id })
    }

    @Test fun anUndoThatFailsInPartIsSaid() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(two, access)
        access.apply = { it.item.id == 1L }
        screen.taps.single().complete(true)
        assertEquals(movedBack(done = 1, failed = 1), screen.said.last())
    }

    @Test fun anUndoUnderAnotherVersionTouchesNothingAndSaysSo() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(two, access)
        var applied = 0
        access.apply = { applied++; true }
        access.version = "b"
        screen.taps.single().complete(true)
        assertEquals(0, applied)
        assertEquals(movedBack(done = 0, failed = 2, stale = true), screen.said.last())
    }

    @Test fun anUndoThatIsCancelledSaysWhatStayed() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move((1L..5).map { item(it, it) }, access)
        access.apply = { if (it.item.id == 2L) screen.holder.cancel(); true }
        screen.taps.single().complete(true)
        assertEquals(movedBack(done = 2, failed = 3), screen.said.last())
    }

    @Test fun anUndoThatIsDeclinedSaysWhatStayed() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(two, access)
        access.agrees = false
        screen.taps.single().complete(true)
        assertEquals(movedBack(done = 0, failed = 2), screen.said.last())
    }

    @Test fun whatAndroidWouldNotTakeBackHasNoUndo() = test {
        val download = item(3, 3000, relativePath = "Download/")
        for (items in listOf(listOf(download), two + download)) {
            val screen = Screen(this)
            screen.move(items, Access())
            assertEquals(listOf<Message>(moved(items.size, undo = false)), screen.said)
        }
    }

    @Test fun onlyWhatWasMovedDecidesAboutTheUndo() = test {
        val screen = Screen(this)
        val access = Access().apply { apply = { it.item.id != 3L } }
        screen.move(two + item(3, 3000, relativePath = "Download/"), access)
        assertEquals(listOf<Message>(moved(2, failed = 1)), screen.said)
    }

    @Test fun aVideoFromMoviesCanBeTakenBack() = test {
        val screen = Screen(this)
        screen.move(listOf(item(3, 3000, relativePath = "Movies/", kind = Kind.VIDEO)), Access())
        assertEquals(listOf<Message>(moved(1)), screen.said)
    }

    @Test fun decliningSaysNothingAndKeepsTheSelection() = test {
        val screen = Screen(this)
        screen.move(two, Access().apply { agrees = false })
        assertEquals(emptyList<Message>(), screen.said)
        assertEquals(emptyList<Any>(), screen.deselected)
        assertEquals(0, screen.changed)
    }

    @Test fun aNewVersionTakesTheUndoAway() = test {
        val screen = Screen(this)
        val access = Access()
        screen.trash.onLibrary("a")
        screen.move(two, access)
        screen.trash.onLibrary("b")
        assertEquals(screen.said, screen.dismissed)
        screen.taps.single().complete(true)
        assertEquals(1, access.asked.size)
    }

    @Test fun turningAwayFromTheOfferMovesNothing() = test {
        val screen = Screen(this)
        val access = Access().apply { manages = false }
        screen.move(two, access)
        screen.gate.offer.value!!.complete(null)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(emptyList<Message>(), screen.said)
    }

    @Test fun anOfferClosedByANewVersionIsNotSilent() = test {
        val screen = Screen(this)
        val access = Access().apply { manages = false }
        screen.trash.onLibrary("a")
        screen.move(two, access)
        access.version = "b"
        screen.trash.onLibrary("b")
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(listOf<Message>(stale), screen.said)
    }

    @Test fun itemsOfAnotherVersionAreNotTouched() = test {
        for (live in listOf("b", null)) {
            val screen = Screen(this)
            val access = Access().apply { version = live }
            screen.move(two, access)
            assertEquals(emptyList<Any>(), access.asked)
            assertEquals(listOf<Message>(stale), screen.said)
            assertEquals(1, screen.changed)
        }
    }

    @Test fun cancellingKeepsAndReportsWhatWasMoved() = test {
        val screen = Screen(this)
        val access = Access()
        access.apply = { if (it.item.id == 3L) screen.holder.cancel(); true }
        screen.move((1L..10).map { item(it, it) }, access)
        assertEquals(listOf<Message>(moved(3)), screen.said)
        assertEquals(listOf(listOf(1L, 2L, 3L)), screen.deselected)
        screen.taps.single().complete(true)
        assertEquals(listOf(1L, 2L, 3L), access.asked.last().map { it.item.id })
    }

    @Test fun progressCountsWhatIsDoneOnceAndroidHasAgreed() = test {
        val screen = Screen(this)
        val seen = mutableListOf<Progress?>()
        val access = Access().apply { waiting = CompletableDeferred() }
        access.apply = { seen += screen.holder.progress.value; true }
        screen.move(two, access)
        // Android's own question is on screen.
        assertNull(screen.holder.progress.value)
        access.waiting!!.complete(Unit)
        assertEquals(listOf(Progress(ChangeKind.MOVED, 0, 2, startedAt = 0), Progress(ChangeKind.MOVED, 1, 2, startedAt = 0)), seen)
        assertNull(screen.holder.progress.value)
    }

    @Test fun whatIsInTheAlbumAlreadyIsNotAskedFor() = test {
        val screen = Screen(this)
        val access = Access()
        // Android does not tell folders apart by case.
        val there = item(3, 3000, relativePath = "Pictures/urlaub/")
        screen.move(two + there, access)
        assertEquals(listOf(1L, 2L), access.asked.single().map { it.item.id })
        assertEquals(listOf<Message>(moved(2)), screen.said)
    }

    @Test fun ifAllAreInTheAlbumAlreadyNothingIsAskedOrSaid() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(listOf(item(3, 3000, relativePath = album.relativePath)), access)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(emptyList<Message>(), screen.said)
    }

    @Test fun ifAllHaveVanishedTheLibraryIsReadAgain() = test {
        val screen = Screen(this)
        screen.move(emptyList(), Access())
        assertEquals(1, screen.changed)
        assertEquals(emptyList<Message>(), screen.said)
    }

    @Test fun aSecondMoveWhileOneIsRunningIsIgnored() = test {
        val screen = Screen(this)
        val access = Access().apply { waiting = CompletableDeferred() }
        screen.move(two, access)
        screen.move(two, access)
        access.waiting!!.complete(Unit)
        assertEquals(1, access.asked.size)
        // Once that is over, the next one runs.
        screen.move(two, access)
        assertEquals(2, access.asked.size)
    }

    @Test fun anUndoWaitsForARunningMoveInsteadOfBeingLost() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(two, access)
        access.waiting = CompletableDeferred()
        screen.move(listOf(item(3, 3000)), access)
        screen.taps.first().complete(true)
        assertEquals(2, access.asked.size)
        access.waiting!!.complete(Unit)
        assertEquals(listOf(1L, 2L), access.asked.last().map { it.item.id })
    }

    @Test fun aCopyIsSaidAndClearsTheSelection() = test {
        val screen = Screen(this)
        val access = Access()
        screen.copy(two, access)
        assertEquals(listOf(two to album), access.copies)
        assertEquals(listOf<Message>(copied(2)), screen.said)
        assertEquals(listOf(listOf(1L, 2L)), screen.deselected)
        assertEquals(1, screen.changed)
        assertNull(screen.holder.progress.value)
    }

    @Test fun whatCouldNotBeCopiedIsSaidAndStaysSelected() = test {
        val screen = Screen(this)
        val access = Access().apply { copyItem = { if (it.id == 2L) throw IOException() } }
        screen.copy(two + item(3, 3000), access)
        assertEquals(listOf<Message>(copied(2, failed = 1)), screen.said)
        assertEquals(listOf(listOf(1L, 3L)), screen.deselected)
    }

    @Test fun ifNothingCouldBeCopiedThatIsSaid() = test {
        val screen = Screen(this)
        screen.copy(two, Access().apply { copyItem = { throw IOException() }; withoutPlace = true })
        // There are no copies that could lack the place.
        assertEquals(listOf<Message>(copied(0, failed = 2)), screen.said)
        assertEquals(emptyList<Any>(), screen.deselected)
    }

    @Test fun withoutEnoughSpaceNothingIsCopied() = test {
        val screen = Screen(this)
        var begun = 0
        screen.copy(two, Access().apply { free = 1; copyItem = { begun++ } })
        assertEquals(0, begun)
        assertEquals(listOf<Message>(copied(0, note = ChangeNote.NO_SPACE)), screen.said)
        assertEquals(emptyList<Any>(), screen.deselected)
    }

    @Test fun copiesWithoutThePlaceAreSaidToLackIt() = test {
        val screen = Screen(this)
        screen.copy(two, Access().apply { withoutPlace = true })
        assertEquals(listOf<Message>(copied(2, note = ChangeNote.WITHOUT_PLACE)), screen.said)
    }

    @Test fun copyingNeitherOffersTheMediaAccessNorAsksAndroid() = test {
        val screen = Screen(this)
        val access = Access().apply { manages = false }
        screen.copy(two, access)
        assertNull(screen.gate.offer.value)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(listOf<Message>(copied(2)), screen.said)
    }

    @Test fun whatIsInTheAlbumAlreadyCanBeCopiedThere() = test {
        val screen = Screen(this)
        val access = Access()
        screen.copy(listOf(item(3, 3000, relativePath = album.relativePath)), access)
        assertEquals(listOf<Message>(copied(1)), screen.said)
    }

    @Test fun itemsOfAnotherVersionAreNotCopied() = test {
        for (live in listOf("b", null)) {
            val screen = Screen(this)
            val access = Access().apply { version = live }
            screen.copy(two, access)
            assertEquals(emptyList<Any>(), access.copies)
            assertEquals(listOf<Message>(copied(0, stale = true)), screen.said)
            assertEquals(1, screen.changed)
        }
    }

    @Test fun aVersionThatChangesWhileCopyingStopsIt() = test {
        val screen = Screen(this)
        val access = Access()
        access.copyItem = { access.version = "b" }
        screen.copy(two, access)
        assertEquals(listOf<Message>(copied(1, stale = true)), screen.said)
        assertEquals(listOf(listOf(1L)), screen.deselected)
    }

    @Test fun cancellingACopyKeepsAndReportsWhatIsFinished() = test {
        val screen = Screen(this)
        val access = Access()
        access.copyItem = {
            if (it.id == 3L) {
                screen.holder.cancel()
                awaitCancellation()
            }
        }
        screen.copy((1L..10).map { item(it, it) }, access)
        assertEquals(listOf<Message>(copied(2)), screen.said)
        assertEquals(listOf(listOf(1L, 2L)), screen.deselected)
        assertNull(screen.holder.progress.value)
    }

    @Test fun cancellingTheFirstCopySaysNothing() = test {
        val screen = Screen(this)
        val access = Access().apply { copyItem = { screen.holder.cancel(); awaitCancellation() } }
        screen.copy(two, access)
        assertEquals(emptyList<Message>(), screen.said)
        assertEquals(emptyList<Any>(), screen.deselected)
    }

    @Test fun eachActionHasOneStartOfItsOwn() = test {
        val screen = Screen(this)
        val seen = mutableListOf<Long?>()
        val access = Access().apply { waiting = CompletableDeferred() }
        access.apply = {
            seen += screen.holder.progress.value?.startedAt
            screen.now += 100
            true
        }
        screen.move(two, access)
        // The time Android's question takes does not count.
        screen.now = 1_000
        access.waiting!!.complete(Unit)
        assertEquals(listOf<Long?>(1_000, 1_000), seen)
        screen.now = 5_000
        screen.move(two, access)
        assertEquals(listOf<Long?>(5_000, 5_000), seen.drop(2))
    }

    @Test fun copyingShowsItsProgress() = test {
        val screen = Screen(this)
        val seen = mutableListOf<Progress?>()
        screen.copy(two, Access().apply { copyItem = { seen += screen.holder.progress.value } })
        assertEquals(listOf(Progress(ChangeKind.COPIED, 0, 2, startedAt = 0), Progress(ChangeKind.COPIED, 1, 2, startedAt = 0)), seen)
    }

    @Test fun aCopyWhileAMoveIsRunningIsIgnored() = test {
        val screen = Screen(this)
        val access = Access().apply { waiting = CompletableDeferred() }
        screen.move(two, access)
        screen.copy(two, access)
        access.waiting!!.complete(Unit)
        assertEquals(emptyList<Any>(), access.copies)
        assertEquals(listOf<Message>(moved(2)), screen.said)
    }

    private val photo = item(1, 1000, name = "IMG_1.jpg")
    private val notRenamed =
        ChangeMessage(ChangeKind.RENAMED, done = 0, failed = 1, album = null, undo = false)
    private val staleRename =
        ChangeMessage(ChangeKind.RENAMED, done = 0, failed = 0, album = null, undo = false, stale = true)

    /** Renames [items], read under the version "a". */
    private fun Screen.rename(items: List<MediaItem>, base: String, access: Access) =
        holder.rename({ items }, base, "a", access)

    @Test fun renamingKeepsFolderAndExtensionAndSaysNothing() = test {
        val screen = Screen(this)
        val access = Access()
        screen.rename(listOf(photo), " Strand ", access)
        assertEquals(listOf(Change(photo, name = "Strand.jpg")), access.asked.single())
        assertEquals(emptyList<Message>(), screen.said)
        assertEquals(1, screen.changed)
        assertNull(screen.holder.progress.value)
    }

    @Test fun aNameThatCouldNotBeChangedIsSaid() = test {
        val screen = Screen(this)
        screen.rename(listOf(photo), "Strand", Access().apply { apply = { false } })
        assertEquals(listOf<Message>(notRenamed), screen.said)
    }

    @Test fun theSameNameAsBeforeChangesNothing() = test {
        val screen = Screen(this)
        val access = Access().apply { manages = false }
        screen.rename(listOf(photo), " IMG_1 ", access)
        assertNull(screen.gate.offer.value)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(emptyList<Message>(), screen.said)
    }

    @Test fun changingOnlyTheCaseIsARename() = test {
        val screen = Screen(this)
        val access = Access()
        screen.rename(listOf(photo), "img_1", access)
        assertEquals("img_1.jpg", access.asked.single().single().name)
    }

    @Test fun anItemThatIsGoneOrOfAnotherVersionIsNotRenamed() = test {
        for ((items, live) in listOf(emptyList<MediaItem>() to "a", listOf(photo) to "b", listOf(photo) to null)) {
            val screen = Screen(this)
            val access = Access().apply { version = live }
            screen.rename(items, "Strand", access)
            assertEquals(emptyList<Any>(), access.asked)
            assertEquals(listOf<Message>(staleRename), screen.said)
            assertEquals(1, screen.changed)
        }
    }

    @Test fun decliningARenameSaysNothing() = test {
        val screen = Screen(this)
        screen.rename(listOf(photo), "Strand", Access().apply { agrees = false })
        assertEquals(emptyList<Message>(), screen.said)
        assertEquals(0, screen.changed)
    }

    @Test fun renamingPassesTheSameOfferAsMoving() = test {
        val screen = Screen(this)
        val access = Access().apply { manages = false }
        screen.rename(listOf(photo), "Strand", access)
        screen.gate.offer.value!!.complete(null)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(emptyList<Message>(), screen.said)
    }

    @Test fun anOfferForARenameClosedByANewVersionIsNotSilent() = test {
        val screen = Screen(this)
        val access = Access().apply { manages = false }
        screen.trash.onLibrary("a")
        screen.rename(listOf(photo), "Strand", access)
        access.version = "b"
        screen.trash.onLibrary("b")
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(listOf<Message>(staleRename), screen.said)
    }

    @Test fun aRenameAfterAMoveTakesTheUndoAway() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(listOf(photo), access)
        screen.rename(listOf(photo.copy(relativePath = album.relativePath)), "Strand", access)
        assertEquals(listOf<Message>(moved(1)), screen.dismissed)
        screen.taps.single().complete(true)
        assertEquals(2, access.asked.size)
    }

    @Test fun aRenameThatChangedNothingLeavesTheUndo() = test {
        val screen = Screen(this)
        val access = Access()
        screen.move(listOf(photo), access)
        access.agrees = false
        screen.rename(listOf(photo), "Strand", access)
        assertEquals(emptyList<Message>(), screen.dismissed)
    }

    @Test fun aRenameLeavesTheUndoOfADeletion() = test {
        val screen = Screen(this)
        screen.messenger.tell(TrashMessage(restoring = false, done = 1, failed = 0, unchecked = 0, undo = true))
        screen.rename(listOf(photo), "Strand", Access())
        assertEquals(emptyList<Message>(), screen.dismissed)
    }

    private fun Access.placeOf(item: MediaItem) = files.getValue(item.id).let { it.relativePath to it.name }

    @Test fun aMoveOfAnOutdatedItemKeepsItsNewNameAlsoAfterTheUndo() = test {
        val screen = Screen(this)
        val access = Access().apply { keepFiles() }
        screen.rename(listOf(photo), "Strand", access)
        // The list has not been read again, so the item still has its old name.
        screen.move(listOf(photo), access)
        assertEquals(album.relativePath to "Strand.jpg", access.placeOf(photo))
        screen.taps.single().complete(true)
        assertEquals(photo.relativePath to "Strand.jpg", access.placeOf(photo))
    }

    @Test fun aRenameOfAnOutdatedItemKeepsItsNewFolder() = test {
        val screen = Screen(this)
        val access = Access().apply { keepFiles() }
        screen.move(listOf(photo), access)
        screen.rename(listOf(photo), "Strand", access)
        assertEquals(album.relativePath to "Strand.jpg", access.placeOf(photo))
    }

    @Test fun undoTakesTheNumberOffTheNameAgain() = test {
        val screen = Screen(this)
        val access = Access().apply { keepFiles(); taken = photo.name }
        screen.move(listOf(photo), access)
        assertEquals(album.relativePath to "IMG_1 (1).jpg", access.placeOf(photo))
        access.taken = null
        screen.taps.single().complete(true)
        assertEquals(photo.relativePath to photo.name, access.placeOf(photo))
    }
}
