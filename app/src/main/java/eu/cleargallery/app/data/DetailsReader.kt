package eu.cleargallery.app.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val TAG = "DetailsReader"

/** What the file itself tells about an item. Null is what it does not tell, or may not be read. */
data class Details(val camera: String?, val exposure: String?, val latitude: Double?, val longitude: Double?)

private val NONE = Details(null, null, null, null)

/** Whether the app may read where a picture was taken. Without it Android removes the place. */
fun mayReadPlace(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Reads the file of [item]. Never throws for a file that is broken or gone. */
suspend fun readDetails(context: Context, item: MediaItem): Details = withContext(Dispatchers.IO) {
    val details = try {
        val original = mayReadPlace(context)
        val uri = if (original) MediaStore.setRequireOriginal(item.uri()) else item.uri()
        when (item.kind) {
            Kind.PHOTO -> photoDetails(context, uri, context.resources.configuration.locales[0])
            Kind.VIDEO -> videoDetails(context, uri)
        }
    } catch (e: Exception) {
        // Only the kind of failure: its message could tell the place or the name of the file.
        Log.w(TAG, "No details for item ${item.id}: ${e.javaClass.simpleName}")
        NONE
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "No details for item ${item.id}: out of memory")
        NONE
    }
    ensureActive()
    details
}

private fun photoDetails(context: Context, uri: Uri, locale: Locale): Details {
    val stream = context.contentResolver.openInputStream(uri) ?: return NONE
    return stream.use {
        val exif = ExifInterface(it)
        val place = exif.latLong?.let { (latitude, longitude) -> place(latitude, longitude) }
        Details(
            camera = cameraName(
                exif.getAttribute(ExifInterface.TAG_MAKE),
                exif.getAttribute(ExifInterface.TAG_MODEL),
            ),
            exposure = exposureText(
                seconds = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0),
                aperture = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0),
                iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY),
                millimeters = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0),
                locale = locale,
            ),
            latitude = place?.first,
            longitude = place?.second,
        )
    }
}

private fun videoDetails(context: Context, uri: Uri): Details = MediaMetadataRetriever().use { retriever ->
    retriever.setDataSource(context, uri)
    val place = parsePlace(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
    Details(null, null, place?.first, place?.second)
}

/** "Maker Model", with the maker only once where the model already starts with it. */
internal fun cameraName(make: String?, model: String?): String? {
    val maker = make?.trim().orEmpty()
    val name = model?.trim().orEmpty()
    return when {
        name.isEmpty() -> maker.ifEmpty { null }
        maker.isEmpty() || name.startsWith(maker, ignoreCase = true) -> name
        else -> "$maker $name"
    }
}

/** Time, aperture, sensitivity and focal length, as far as they are known. Zero stands for unknown. */
internal fun exposureText(
    seconds: Double?,
    aperture: Double?,
    iso: String?,
    millimeters: Double?,
    locale: Locale,
): String? {
    val format = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
    fun known(value: Double?) = value?.takeIf { it > 0 && it.isFinite() }
    return listOfNotNull(
        known(seconds)?.let { if (it < 1) "1/${(1 / it).roundToInt()} s" else "${format.format(it)} s" },
        known(aperture)?.let { "f/${format.format(it)}" },
        iso?.trim()?.takeUnless { it.isEmpty() || it == "0" }?.let { "ISO $it" },
        known(millimeters)?.let { "${format.format(it)} mm" },
    ).joinToString(" · ").ifEmpty { null }
}

private val ISO_6709 = Regex("""^([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""")

/** The place as videos write it, for example "+52.5163+013.3777/". */
internal fun parsePlace(text: String?): Pair<Double, Double>? {
    val (latitude, longitude) = ISO_6709.find(text ?: return null)?.destructured ?: return null
    return place(latitude.toDouble(), longitude.toDouble())
}

/** Null for numbers that are no place on earth, and for 0, 0, which cameras write without a fix. */
private fun place(latitude: Double, longitude: Double): Pair<Double, Double>? {
    val onEarth = abs(latitude) <= 90 && abs(longitude) <= 180
    return (latitude to longitude).takeIf { onEarth && (latitude != 0.0 || longitude != 0.0) }
}

/** The coordinates as map apps read them, so with a dot whatever the language is. */
internal fun coordinates(latitude: Double, longitude: Double): String =
    String.format(Locale.ROOT, "%.6f, %.6f", latitude, longitude)
