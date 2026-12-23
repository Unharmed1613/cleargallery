package eu.cleargallery.app.ui

import eu.cleargallery.app.core.NameProblem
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

    @Test fun aTextWithAProblemCannotBeConfirmed() {
        assertFalse(mayRename("Strand", CheckedName("Strand", NameProblem.TAKEN)))
    }
}
