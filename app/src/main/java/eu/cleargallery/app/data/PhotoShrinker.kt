package eu.cleargallery.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.clean.Format
import eu.cleargallery.app.core.sharedName
import eu.cleargallery.app.core.smallSize
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val QUALITY = 85

/** When and with what a photo was taken. Not the rotation: the small copy is stored upright. */
private val KEPT = listOf(
    ExifInterface.TAG_DATETIME,
    ExifInterface.TAG_DATETIME_ORIGINAL,
    ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME,
    ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
    ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
    ExifInterface.TAG_SUBSEC_TIME,
    ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
    ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
    ExifInterface.TAG_MAKE,
    ExifInterface.TAG_MODEL,
    ExifInterface.TAG_EXPOSURE_TIME,
    ExifInterface.TAG_F_NUMBER,
    ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
    ExifInterface.TAG_FOCAL_LENGTH,
)

/** Where it was taken. */
private val PLACE = listOf(
    ExifInterface.TAG_GPS_VERSION_ID,
    ExifInterface.TAG_GPS_LATITUDE_REF,
    ExifInterface.TAG_GPS_LATITUDE,
    ExifInterface.TAG_GPS_LONGITUDE_REF,
    ExifInterface.TAG_GPS_LONGITUDE,
    ExifInterface.TAG_GPS_ALTITUDE_REF,
    ExifInterface.TAG_GPS_ALTITUDE,
    ExifInterface.TAG_GPS_TIMESTAMP,
    ExifInterface.TAG_GPS_DATESTAMP,
    ExifInterface.TAG_GPS_PROCESSING_METHOD,
    ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
    ExifInterface.TAG_GPS_IMG_DIRECTION,
    ExifInterface.TAG_GPS_SPEED_REF,
    ExifInterface.TAG_GPS_SPEED,
)

/** Stops the decoding after the header. */
private class KeepsItsSize : RuntimeException()

/** Android cannot decode this picture, though the file can be read. */
internal class NotDecodable : IOException()

/**
 * Writes a small copy of [item] to [directory]. Null if it is to keep its size (small already, or
 * animated). Throws [NotDecodable] if Android does not know the format or the picture is broken. The
 * copy says nothing about the photo, unless [keepMetadata] takes over when, where and with what it was
 * taken. Blocks, so not for the main thread.
 */
internal suspend fun shrink(context: Context, item: MediaItem, directory: File, keepMetadata: Boolean): File? {
    val source = ImageDecoder.createSource(context.contentResolver, item.uri())
    // The decoder turns the picture upright itself.
    val bitmap = try {
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = smallSize(info.size.width, info.size.height)
            if (size == null || info.isAnimated) throw KeepsItsSize()
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setTargetSize(size.first, size.second)
        }
    } catch (_: KeepsItsSize) {
        return null
    } catch (e: ImageDecoder.DecodeException) {
        // Reading failed, not decoding.
        if (e.error == ImageDecoder.DecodeException.SOURCE_EXCEPTION) throw e
        requireReadable(context, item)
        throw NotDecodable()
    }
    // Compressed into memory first: a full storage would only make compress() return false.
    val bytes = ByteArrayOutputStream()
    val format = try {
        currentCoroutineContext().ensureActive()
        val format = if (bitmap.hasAlpha()) Format.PNG else Format.JPEG
        val compression = if (format == Format.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        if (!bitmap.compress(compression, QUALITY, bytes)) throw IOException("The picture cannot be written")
        format
    } finally {
        bitmap.recycle()
    }
    makeDirectory(directory)
    val copy = File(directory, sharedName(item.name, format))
    copy.outputStream().use { bytes.writeTo(it) }
    if (keepMetadata) copyMetadata(context, item, copy)
    currentCoroutineContext().ensureActive()
    return copy
}

/** Throws if nothing can be read of [item]: the decoder can take that for a broken picture. */
private fun requireReadable(context: Context, item: MediaItem) {
    val stream = context.contentResolver.openInputStream(item.uri()) ?: throw IOException("No file to read")
    if (stream.use { it.read() } < 0) throw IOException("An empty file")
}

/** Without the right to read the place Android hands out an emptied one, which is left out then. */
private fun copyMetadata(context: Context, item: MediaItem, copy: File) {
    val original = mayReadPlace(context)
    val uri = if (original) MediaStore.setRequireOriginal(item.uri()) else item.uri()
    val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("No file to read")
    val from = stream.use { ExifInterface(it) }
    val to = ExifInterface(copy)
    var any = false
    for (tag in if (original) KEPT + PLACE else KEPT) {
        val value = from.getAttribute(tag) ?: continue
        to.setAttribute(tag, value)
        any = true
    }
    if (any) to.saveAttributes()
}
