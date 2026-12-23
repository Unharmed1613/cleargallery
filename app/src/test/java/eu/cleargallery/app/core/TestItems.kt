package eu.cleargallery.app.core

import java.time.LocalDateTime
import java.time.ZoneId

internal val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

internal fun item(
    id: Long,
    takenAt: Long,
    volume: String = "external_primary",
    relativePath: String = "DCIM/Camera/",
    kind: Kind = Kind.PHOTO,
    name: String = "$id.jpg",
) = MediaItem(
    id = id,
    volume = volume,
    kind = kind,
    takenAt = takenAt,
    modifiedAt = takenAt / 1000,
    relativePath = relativePath,
    name = name,
    mimeType = "image/jpeg",
    size = 1,
    width = 1,
    height = 1,
    durationMs = 0,
)

internal fun millis(local: String, zone: ZoneId = BERLIN): Long =
    LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()
