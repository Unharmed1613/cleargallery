package eu.cleargallery.app.ui

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import eu.cleargallery.app.core.NameProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenameDialogTest {
    @Test fun onlyTheTextThatWasCheckedCanBeConfirmed() {
        assertTrue(mayRename("Strand", CheckedName("Strand", null)))
        // The check of the newer text is still running.
        assertFalse(mayRename("Strand2", CheckedName("Strand", null)))
        assertFalse(mayRename("Strand", null))
    }

    @Test fun onlyAPhoneLyingOnItsSideIsFlat() {
        assertTrue(isFlat(width = 923f, height = 411f))
        assertFalse(isFlat(width = 411f, height = 923f))
        assertFalse(isFlat(width = 1280f, height = 800f))
        // Half of a split screen is too narrow for one row.
        assertFalse(isFlat(width = 411f, height = 440f))
    }

    /** What turning the phone does to the typed name, which the dialogs keep with this saver. */
    @Test fun theTypedNameKeepsItsCursorAndSelection() {
        for (range in listOf(TextRange(3), TextRange(1, 2))) {
            val typed = TextFieldValue("abc", range)
            val saved = with(TextFieldValue.Saver) { SaverScope { true }.save(typed) }
            assertEquals(typed, TextFieldValue.Saver.restore(saved!!))
        }
    }

    @Test fun aTextWithAProblemCannotBeConfirmed() {
        assertFalse(mayRename("Strand", CheckedName("Strand", NameProblem.TAKEN)))
    }
}
