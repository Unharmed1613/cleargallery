package eu.cleargallery.app.data

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailsReaderTest {
    @Test fun theCameraIsMakerAndModel() = assertEquals("Google Pixel 9", cameraName("Google", "Pixel 9"))

    @Test fun aModelThatNamesItsMakerIsNotNamedTwice() = assertEquals("Canon EOS R6", cameraName("Canon", "Canon EOS R6"))

    @Test fun oneOfTheTwoIsEnough() {
        assertEquals("Pixel 9", cameraName(null, " Pixel 9 "))
        assertEquals("Google", cameraName("Google", ""))
        assertNull(cameraName(" ", null))
    }

    @Test fun aShortExposureIsAFraction() =
        assertEquals("1/120 s · f/1.8 · ISO 100 · 4.2 mm", exposureText(0.008333, 1.8, "100", 4.2, Locale.US))

    @Test fun numbersAreWrittenAsUsualInTheLanguage() =
        assertEquals("2,5 s · f/2,8 · 24 mm", exposureText(2.5, 2.8, null, 24.0, Locale.GERMANY))

    private fun time(seconds: Double) = exposureText(seconds, null, null, null, Locale.US)

    @Test fun aTimeCloseToAFractionIsWrittenAsOne() {
        assertEquals("1/2 s", time(0.5))
        assertEquals("1/3 s", time(1.0 / 3))
        assertEquals("1/60 s", time(1.0 / 60))
    }

    @Test fun aTimeNoFractionComesCloseToIsWrittenInDecimals() {
        assertEquals("0.3 s", time(0.3))
        assertEquals("0.4 s", time(0.4))
        assertEquals("0.6 s", time(0.6))
        assertEquals("0.8 s", time(0.8))
        assertEquals("1 s", time(1.0))
        assertEquals("0,8 s", exposureText(0.8, null, null, null, Locale.GERMANY))
    }

    @Test fun missingAndUselessValuesAreLeftOut() {
        assertEquals("ISO 400", exposureText(0.0, null, " 400 ", -1.0, Locale.US))
        assertNull(exposureText(null, 0.0, "0", Double.NaN, Locale.US))
    }

    @Test fun thePlaceOfAVideoIsRead() {
        assertEquals(52.5163 to 13.3777, parsePlace("+52.5163+013.3777/"))
        assertEquals(-33.8568 to 151.2153, parsePlace("-33.8568+151.2153+004.000/"))
    }

    @Test fun aPlaceThatIsNoneIsNotShown() {
        assertNull(parsePlace(null))
        assertNull(parsePlace("here"))
        assertNull(parsePlace("+95.0+010.0/"))
        assertNull(parsePlace("+00.0000+000.0000/"))
    }

    @Test fun coordinatesAreCopiedWithDotsInEveryLanguage() =
        assertEquals("52.516300, -13.377700", coordinates(52.5163, -13.3777))

    @Test fun theResolutionIsThatOfThePictureAsItIsShown() {
        assertEquals("1200 × 900", resolution(1200, 900, sideways = false))
        assertEquals("900 × 1200", resolution(1200, 900, sideways = true))
        assertNull(resolution(0, 900, sideways = false))
    }
}
