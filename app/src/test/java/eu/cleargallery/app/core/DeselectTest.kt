package eu.cleargallery.app.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DeselectTest {
    private val moved = listOf(item(1, 1000), item(2, 2000))

    @Test fun whatWasMovedLeavesTheSelection() = runTest {
        var selection = setOf<Long>(1, 2, 3)
        deselectMoved(moved, { selection }, { selection = it }, Dispatchers.Unconfined)
        assertEquals(setOf<Long>(3), selection)
    }

    @Test fun alsoWhenTheSelectionChangesMeanwhile() = runTest {
        var selection = setOf<Long>(1, 2, 3)
        var reads = 0
        // Another item is selected while the first result is being worked out.
        deselectMoved(
            moved,
            { if (++reads == 2) selection = setOf(1, 2, 3, 4); selection },
            { selection = it },
            Dispatchers.Unconfined,
        )
        assertEquals(setOf<Long>(3, 4), selection)
    }

    @Test fun numbersSayNothingUnderAnotherVersion() {
        val picked = Picked(setOf(1, 2), "a")
        assertEquals(setOf<Long>(1, 2), picked.idsFor("a"))
        assertEquals(emptySet<Long>(), picked.idsFor("b"))
        assertEquals(emptySet<Long>(), picked.idsFor(null))
    }
}
