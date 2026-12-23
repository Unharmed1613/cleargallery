package eu.cleargallery.app.core

import java.time.LocalDateTime
import java.time.ZoneId

internal val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

internal fun item(
    id: Long,
    takenAt: Long,
    volume: String = "external_primary",
    relativePath: String = "DCIM/Camera/",
) = MediaItem(
    id = id,
    volume = volume,
    kind = Kind.PHOTO,
    takenAt = takenAt,
    modifiedAt = takenAt / 1000,
    relativePath = relativePath,
    name = "$id.jpg",
    mimeType = "image/jpeg",
    size = 1,
    width = 1,
    height = 1,
    durationMs = 0,
)

internal fun millis(local: String, zone: ZoneId = BERLIN): Long =
    LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()
