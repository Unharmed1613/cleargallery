package eu.cleargallery.app.backup

import eu.cleargallery.app.core.Favorite
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.UNRESOLVED
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What the app itself stores: everything but the photos, which are files of the phone. */
data class AppData(val favorites: List<Favorite>, val hidden: Set<FolderKey>, val perRow: Int?)

/** The file is no backup of this app, or a damaged one. */
class NotABackup : IOException("Not a backup of cleargallery")

/** The backup was written by a later version of the app, which knows things this one would lose. */
class NewerBackup : IOException("Backup of a newer version")

private const val APP = "cleargallery"
private const val FORMAT = 1

fun encode(data: AppData): String = JSONObject()
    .put("app", APP)
    .put("format", FORMAT)
    .put("perRow", data.perRow ?: JSONObject.NULL)
    .put(
        "hidden",
        JSONArray(data.hidden.map { JSONObject().put("volume", it.volume).put("path", it.relativePath) }),
    )
    .put(
        "favorites",
        JSONArray(
            data.favorites.map {
                // Not its number: that means nothing on another phone.
                JSONObject().put("volume", it.volume).put("path", it.relativePath).put("name", it.name).put("size", it.size)
            },
        ),
    )
    .toString()

fun decode(text: String): AppData = try {
    val json = JSONObject(text)
    if (json.optString("app") != APP) throw NotABackup()
    if (json.getInt("format") > FORMAT) throw NewerBackup()
    AppData(
        favorites = json.getJSONArray("favorites").objects().map {
            Favorite(UNRESOLVED, it.getString("volume"), it.getString("path"), it.getString("name"), it.getLong("size"))
        },
        hidden = json.getJSONArray("hidden").objects()
            .mapTo(LinkedHashSet()) { FolderKey(it.getString("volume"), it.getString("path")) },
        perRow = if (json.isNull("perRow")) null else json.getInt("perRow"),
    )
} catch (_: JSONException) {
    throw NotABackup()
}

internal fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)

/** Each backup has a name of its own, so that none ever takes the place of an earlier one. */
fun backupName(at: LocalDateTime): String = "cleargallery-backup-${STAMP.format(at)}"

private val NAME = Regex("""cleargallery-backup-(\d{4}-\d{2}-\d{2}-\d{6})\.json""")

/** When the backup with this file name was made, null if it is no such name. */
fun backupTime(name: String): LocalDateTime? = NAME.matchEntire(name)?.let {
    try {
        LocalDateTime.parse(it.groupValues[1], STAMP)
    } catch (_: java.time.DateTimeException) {
        null
    }
}

/** Where a photo or video lies in a backup, and in the phone it comes from. */
data class MediaPath(val volume: String, val relativePath: String, val name: String) {
    override fun toString() = "$FOLDER/$volume/$relativePath$name"

    companion object {
        private const val FOLDER = "photos"

        /** Null for anything that is not a plain file below the folder of the photos. */
        fun parse(path: String): MediaPath? {
            val parts = path.split('/')
            if (parts.size < 3 || parts[0] != FOLDER) return null
            if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
            val folders = parts.subList(2, parts.size - 1)
            return MediaPath(parts[1], folders.joinToString("") { "$it/" }, parts.last())
        }
    }
}
