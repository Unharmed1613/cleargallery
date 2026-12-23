package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PRIMARY = "external_primary"
private const val CARD = "1a2b-3c4d"
private const val WHATSAPP = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"

class AlbumsTest {
    private val photo = item(1, 1_000, relativePath = "Download/")
    private val video = item(2, 1_000, relativePath = "Download/", kind = Kind.VIDEO)
    private val onCard = item(3, 1_000, volume = CARD)

    private fun folder(path: String, volume: String = PRIMARY) = Folder(volume, path, emptyList())

    private fun paths(folders: List<Folder>, items: List<MediaItem>, placement: Placement = Placement.MOVE) =
        targets(folders, items, placement).map { it.relativePath }

    private val everywhere = listOf("Movies/X/", "DCIM/Camera/", "Download/", "Pictures/A/", "", "Pictures/", WHATSAPP)
        .map { folder(it) }

    @Test fun foldersAndItemsTellTheirKey() {
        assertEquals(FolderKey(CARD, "Pictures/"), folder("Pictures/", CARD).key)
        assertEquals(FolderKey(CARD, "DCIM/Camera/"), onCard.folder)
    }

    @Test fun photosGoToDcimAndPicturesOnlyInTheGivenOrder() {
        assertEquals(listOf("DCIM/Camera/", "Pictures/A/", "Pictures/"), paths(everywhere, listOf(photo)))
    }

    @Test fun videosGoToMoviesAsWell() {
        assertEquals(
            listOf("Movies/X/", "DCIM/Camera/", "Pictures/A/", "Pictures/"),
            paths(everywhere, listOf(video)),
        )
    }

    @Test fun anItemCanOnlyGoBackWhereItsKindMayGo() {
        fun back(path: String, kind: Kind) =
            Change(item(1, 1_000, relativePath = path, kind = kind), FolderKey(CARD, "Pictures/A/"), "1.jpg").canBeUndone

        for (path in listOf("DCIM/Camera/", "Pictures/", "pictures/A/")) for (kind in Kind.entries) assertTrue(back(path, kind))
        assertTrue(back("Movies/X/", Kind.VIDEO))
        assertFalse(back("Movies/X/", Kind.PHOTO))
        for (path in listOf("Download/", "", WHATSAPP)) for (kind in Kind.entries) assertFalse(back(path, kind))
    }

    @Test fun aPhotoAmongVideosRulesOutMovies() {
        assertEquals(listOf("DCIM/Camera/", "Pictures/A/", "Pictures/"), paths(everywhere, listOf(video, photo)))
    }

    @Test fun thePrimaryDirectoryCountsWithoutRegardToCase() {
        assertEquals(listOf("pictures/a/"), paths(listOf(folder("pictures/a/")), listOf(photo)))
    }

    @Test fun movingStaysOnTheVolumeOfTheItems() {
        val folders = listOf(folder("Pictures/"), folder("Pictures/", CARD))

        assertEquals(listOf(CARD), targets(folders, listOf(onCard), Placement.MOVE).map { it.volume })
    }

    @Test fun movingLeavesOutTheFolderThatHoldsAllItems() {
        val folders = listOf(folder("pictures/a/"), folder("Pictures/B/"))
        val inA = item(4, 1_000, relativePath = "Pictures/A/")
        val inB = item(5, 1_000, relativePath = "Pictures/B/")

        assertEquals(listOf("Pictures/B/"), paths(folders, listOf(inA)))
        assertEquals(listOf("pictures/a/", "Pictures/B/"), paths(folders, listOf(inA, inB)))
    }

    @Test fun copyingGoesToEveryVolumeAndTheOwnFolder() {
        val folders = listOf(folder("DCIM/Camera/"), folder("DCIM/Camera/", CARD), folder("Download/"))

        assertEquals(
            listOf(PRIMARY, CARD),
            targets(folders, listOf(item(1, 1_000)), Placement.COPY).map { it.volume },
        )
    }

    @Test fun itemsOfAnotherAppCanOnlyBeCopied() {
        val items = listOf(item(1, 1_000, relativePath = WHATSAPP))

        assertEquals(MoveLimit.OTHER_APP, moveLimit(items))
        assertEquals(emptyList<String>(), paths(everywhere, items))
        assertEquals(listOf("DCIM/Camera/", "Pictures/A/", "Pictures/"), paths(everywhere, items, Placement.COPY))
    }

    @Test fun itemsOnSeveralVolumesCanOnlyBeCopied() {
        val items = listOf(photo, onCard)

        assertEquals(MoveLimit.SEVERAL_VOLUMES, moveLimit(items))
        assertEquals(emptyList<String>(), paths(everywhere, items))
    }

    @Test fun anotherAppIsTheStrongerLimit() {
        val items = listOf(onCard, item(1, 1_000, relativePath = WHATSAPP.lowercase()))

        assertEquals(MoveLimit.OTHER_APP, moveLimit(items))
    }

    @Test fun ownItemsCanBeMoved() {
        assertNull(moveLimit(listOf(item(1, 1_000))))
    }

    @Test fun aNewAlbumIsUnderPicturesOnTheVolumeOfTheItems() {
        assertEquals(FolderKey(PRIMARY, "Pictures/Urlaub/"), newAlbum("Urlaub", listOf(photo), emptyList()))
        assertEquals(FolderKey(CARD, "Pictures/Urlaub/"), newAlbum("Urlaub", listOf(onCard), emptyList()))
        assertEquals(FolderKey(PRIMARY, "Pictures/Urlaub/"), newAlbum("Urlaub", listOf(onCard, photo), emptyList()))
    }

    @Test fun aNewAlbumIsTheExistingFolderOfThatName() {
        val folders = listOf(folder("Pictures/URLAUB/", CARD), folder("Pictures/Urlaub/"))

        assertEquals(FolderKey(PRIMARY, "Pictures/Urlaub/"), newAlbum("urlaub", listOf(photo), folders))
    }

    @Test fun aNewAlbumNameIsTrimmed() {
        assertEquals("Pictures/Urlaub/", newAlbum("  Urlaub ", listOf(photo), emptyList()).relativePath)
    }

    @Test fun aBlankNameIsEmpty() {
        assertEquals(NameProblem.EMPTY, nameProblem(""))
        assertEquals(NameProblem.EMPTY, nameProblem("   "))
    }

    @Test fun charactersAFileCannotHaveAreInvalid() {
        for (c in listOf('/', '\\', ':', '*', '?', '"', '<', '>', '|', '\u0000', '\n', '\u007f')) {
            assertEquals("character ${c.code}", NameProblem.INVALID, nameProblem("a${c}b"))
        }
        assertEquals(NameProblem.INVALID, nameProblem(".x"))
        assertEquals(NameProblem.INVALID, nameProblem(" .x"))
    }

    @Test fun aNameHasAtMost200Bytes() {
        assertNull(nameProblem("ä".repeat(100)))
        assertEquals(NameProblem.TOO_LONG, nameProblem("ä".repeat(101)))
    }

    @Test fun spacesAndEmojiAreFine() {
        assertNull(nameProblem("Sommer 2026 🌞"))
    }

    @Test fun theExtensionIsSplitAtTheLastDot() {
        assertEquals(FileName("IMG_1.tar", ".jpg"), splitName("IMG_1.tar.jpg"))
        assertEquals(FileName("IMG_1", ""), splitName("IMG_1"))
        assertEquals(FileName(".hidden", ""), splitName(".hidden"))
    }

    private val first = item(1, 1_000, name = "IMG_1.jpg")
    private val library = listOf(first, item(2, 1_000, name = "IMG_2.JPG"))

    @Test fun theNameOfAnotherItemInTheFolderIsTaken() {
        assertEquals(NameProblem.TAKEN, renameProblem(first, "img_2", library))
        assertEquals(NameProblem.TAKEN, renameProblem(first, " img_2 ", library))
    }

    @Test fun changingOnlyTheCaseIsAllowed() {
        assertNull(renameProblem(first, "img_1", library))
    }

    @Test fun theSameNameElsewhereIsNotTaken() {
        val elsewhere = listOf(
            first,
            item(2, 1_000, relativePath = "Pictures/", name = "IMG_2.jpg"),
            item(3, 1_000, volume = CARD, name = "IMG_2.jpg"),
        )

        assertNull(renameProblem(first, "IMG_2", elsewhere))
    }

    @Test fun aProblemWithTheNameItselfComesFirst() {
        val dotted = item(2, 1_000, name = ".x.jpg")

        assertEquals(NameProblem.INVALID, renameProblem(first, ".x", listOf(first, dotted)))
    }

    @Test fun theNameOnTheWayKeepsExtensionAndLimit() {
        assertEquals("IMG_1~.jpg", temporaryNames("IMG_1.jpg").first())
        assertEquals("IMG_1~2.jpg", temporaryNames("IMG_1.jpg").elementAt(1))
        // 200 bytes of base already: the mark takes the room of whole characters.
        assertEquals("ä".repeat(99) + "~.jpg", temporaryNames("ä".repeat(100) + ".jpg").first())
        assertEquals("a" + "🌞".repeat(49) + "~.jpg", temporaryNames("a" + "🌞".repeat(50) + ".jpg").first())
    }

    @Test fun aRenamedItemGetsTheTrimmedNameAndKeepsItsExtension() {
        assertEquals("Strand.jpg", newName(first, "  Strand "))
        assertEquals("a.b.jpg", newName(first, "a.b"))
        assertEquals("Strand", newName(item(3, 1_000, name = "IMG_3"), "Strand"))
    }

    @Test fun aHiddenFolderTakesNeitherItsSubfoldersNorItsNamesakeOnAnotherVolume() {
        val inA = item(1, 1_000, relativePath = "Pictures/A/")
        val below = item(2, 1_000, relativePath = "Pictures/A/B/")
        val onCardInA = item(3, 1_000, volume = CARD, relativePath = "Pictures/A/")

        assertEquals(
            listOf(below, onCardInA),
            withoutHidden(listOf(inA, below, onCardInA), setOf(FolderKey(PRIMARY, "Pictures/A/"))),
        )
    }

    @Test fun nothingHiddenLeavesTheSameList() {
        val items = listOf(photo, onCard)

        assertSame(items, withoutHidden(items, emptySet()))
    }

    @Test fun hidingIsFastInALargeLibrary() {
        val items = (0 until 50_000).map { item(it.toLong(), 1_000, relativePath = "Pictures/${it % 200}/") }
        val hidden = (0 until 20).mapTo(HashSet()) { FolderKey(PRIMARY, "Pictures/$it/") }

        val start = System.nanoTime()
        val shown = withoutHidden(items, hidden)
        val millis = (System.nanoTime() - start) / 1_000_000

        assertEquals(45_000, shown.size)
        assertTrue("took $millis ms", millis < 100)
    }
}
