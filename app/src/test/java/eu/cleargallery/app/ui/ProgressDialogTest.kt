package eu.cleargallery.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressDialogTest {
    @Test fun theDialogWaitsForWhatIsLeftOfItsPatience() {
        assertEquals(500L, patienceLeft(startedAt = 1_000, now = 1_000))
        // Turned after 200 ms: the wait goes on, it does not begin again.
        assertEquals(300L, patienceLeft(startedAt = 1_000, now = 1_200))
    }

    @Test fun onceItIsOverTheDialogComesAtOnce() {
        assertEquals(0L, patienceLeft(startedAt = 1_000, now = 1_500))
        assertEquals(0L, patienceLeft(startedAt = 1_000, now = 60_000))
    }
}
