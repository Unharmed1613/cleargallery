package eu.cleargallery.app.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val STORAGE = "android.permission.READ_EXTERNAL_STORAGE"
private const val IMAGES = "android.permission.READ_MEDIA_IMAGES"
private const val VIDEO = "android.permission.READ_MEDIA_VIDEO"
private const val SELECTED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
private const val LOCATION = "android.permission.ACCESS_MEDIA_LOCATION"

class AccessTest {
    private fun access(sdk: Int, vararg granted: String) = accessFor(sdk) { it in granted }

    @Test fun permissionsUpTo12L() {
        for (sdk in 30..32) assertArrayEquals(arrayOf(STORAGE, LOCATION), permissionsFor(sdk))
    }

    @Test fun permissionsOn13() {
        assertArrayEquals(arrayOf(IMAGES, VIDEO, LOCATION), permissionsFor(33))
    }

    @Test fun permissionsFrom14() {
        for (sdk in 34..36) assertArrayEquals(arrayOf(IMAGES, VIDEO, SELECTED, LOCATION), permissionsFor(sdk))
    }

    @Test fun storageGrantsEverythingUpTo12L() {
        assertEquals(Access.FULL, access(32, STORAGE))
        assertEquals(Access.NONE, access(32))
        assertEquals(Access.NONE, access(32, LOCATION))
    }

    @Test fun bothKindsAreFullAccess() {
        assertEquals(Access.FULL, access(33, IMAGES, VIDEO))
        assertEquals(Access.FULL, access(34, IMAGES, VIDEO, SELECTED))
    }

    @Test fun oneKindIsPartialAccess() {
        assertEquals(Access.PARTIAL, access(33, IMAGES))
        assertEquals(Access.PARTIAL, access(34, VIDEO))
    }

    @Test fun selectedItemsArePartialAccess() {
        assertEquals(Access.PARTIAL, access(34, SELECTED))
    }

    @Test fun nothingGrantedIsNoAccess() {
        assertEquals(Access.NONE, access(34, LOCATION))
        assertEquals(Access.NONE, access(33, STORAGE))
    }

    @Test fun denyingForGoodBlocksTheDialog() {
        assertTrue(isDialogBlocked(rationaleBefore = true, rationaleAfter = false, elapsedMs = 3_000))
    }

    @Test fun answerWithoutDialogMeansBlocked() {
        assertTrue(isDialogBlocked(rationaleBefore = false, rationaleAfter = false, elapsedMs = 40))
    }

    @Test fun dismissingTheFirstDialogDoesNotBlock() {
        assertFalse(isDialogBlocked(rationaleBefore = false, rationaleAfter = false, elapsedMs = 2_000))
    }

    private fun opens(before: Boolean, after: Boolean, ms: Long, unanswered: Boolean) =
        opensSettings(before, after, ms, unanswered)

    @Test fun aTapThatShowsNothingOpensTheSettings() {
        assertTrue(opens(before = false, after = false, ms = 40, unanswered = false))
    }

    @Test fun onASlowPhoneTheSecondTapWithoutAnAnswerOpensTheSettings() {
        assertFalse(opens(before = false, after = false, ms = 900, unanswered = false))
        assertTrue(opens(before = false, after = false, ms = 900, unanswered = true))
    }

    @Test fun aDialogThatWasAnsweredDoesNotLeadToTheSettings() {
        for (unanswered in listOf(false, true)) {
            assertFalse(opens(before = false, after = true, ms = 900, unanswered))
            assertFalse(opens(before = true, after = true, ms = 900, unanswered))
            // Denied for good just now. The next tap opens them.
            assertFalse(opens(before = true, after = false, ms = 900, unanswered))
        }
    }

    @Test fun aSecondTapDuringARequestIsIgnoredAndTheButtonComesBack() {
        val one = OneRequest()
        assertTrue(one.begin())
        assertFalse(one.begin())
        assertFalse(one.begin())
        // With the result, or when the screen is in front again without one.
        one.end()
        assertTrue(one.begin())
    }

    @Test fun firstDenialDoesNotBlock() {
        assertFalse(isDialogBlocked(rationaleBefore = false, rationaleAfter = true, elapsedMs = 2_000))
        assertFalse(isDialogBlocked(rationaleBefore = true, rationaleAfter = true, elapsedMs = 40))
    }
}
