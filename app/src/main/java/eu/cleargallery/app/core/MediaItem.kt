package eu.cleargallery.app.core

enum class Kind { PHOTO, VIDEO }

/** A single photo or video on the device. */
data class MediaItem(
    val id: Long,
    val volume: String,
    val kind: Kind,
    /** Milliseconds since 1970, see [effectiveDate]. */
    val takenAt: Long,
    /** Seconds since 1970. */
    val modifiedAt: Long,
    val relativePath: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
)

/** The date an item is shown at: when it was taken, or when the file last changed if that is unknown. */
fun effectiveDate(dateTakenMs: Long?, dateModifiedS: Long): Long =
    dateTakenMs?.takeIf { it > 0 } ?: (dateModifiedS * 1000)
