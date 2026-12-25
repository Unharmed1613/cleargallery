package eu.cleargallery.app.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LicensesTest {
    private val text = File("src/main/res/raw/licenses.txt").readText().replace("\r\n", "\n")

    @Test fun theParagraphsAreTheSameWithEitherLineEnding() {
        val expected = listOf("# One", "a\nb", "c")
        assertEquals(expected, licenseParagraphs("# One\n\na\nb\n\nc\n"))
        assertEquals(expected, licenseParagraphs("# One\r\n\r\na\r\nb\r\n\r\nc\r\n"))
    }

    @Test fun theFileHasEachLicenseUnderAHeadingOfItsOwn() {
        for (file in listOf(text, text.replace("\n", "\r\n"))) {
            val paragraphs = licenseParagraphs(file)
            assertEquals(
                listOf("# Apache License 2.0", "# BSD 3-Clause License", "# Android Software Development Kit License"),
                paragraphs.filter { it.startsWith("# ") },
            )
            assertFalse(paragraphs.any { "\r" in it || it.isBlank() })
        }
    }
}
