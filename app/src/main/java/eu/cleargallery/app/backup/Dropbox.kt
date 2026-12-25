package eu.cleargallery.app.backup

import java.io.InputStream
import java.time.Instant
import java.time.format.DateTimeParseException
import org.json.JSONException
import org.json.JSONObject

private const val JSON = "application/json"
private const val BYTES = "application/octet-stream"

internal fun seconds(iso: String): Long = try {
    Instant.parse(iso).epochSecond
} catch (_: DateTimeParseException) {
    0
}

/** The app's own folder in a Dropbox. Files larger than [chunk] go up in pieces, as Dropbox demands above 150 MB. */
class Dropbox(
    http: Http,
    tokens: Tokens,
    private val api: String = "https://api.dropboxapi.com/2",
    private val content: String = "https://content.dropboxapi.com/2",
    private val chunk: Long = 64L * 1024 * 1024,
    firstWaitMs: Long = 1_000,
) : HttpCloud(http, tokens, firstWaitMs) {
    private fun summary(e: HttpFailure): String = try {
        JSONObject(e.text).optString("error_summary")
    } catch (_: JSONException) {
        ""
    }

    override fun isBusy(e: HttpFailure) = e.status == 409 && "too_many_write_operations" in summary(e)
    override fun isFull(e: HttpFailure) = e.status == 409 && "insufficient_space" in summary(e)

    private fun ask(route: String, body: String): JSONObject = patiently {
        send("POST", "$api/$route", body = Body(JSON, body)) { JSONObject(it.text()) }
    }

    /** A header holds only ASCII. */
    private fun argument(value: JSONObject): Map<String, String> = mapOf(
        "Dropbox-API-Arg" to value.toString().map { if (it.code in 0x20..0x7e) "$it" else "\\u%04x".format(it.code) }.joinToString(""),
    )

    override fun account(): String = ask("users/get_current_account", "null").getString("email")

    override fun list(all: Boolean): List<RemoteFile> {
        val files = ArrayList<RemoteFile>()
        var page = ask("files/list_folder", JSONObject().put("path", "").put("recursive", all).toString())
        while (true) {
            page.getJSONArray("entries").objects().filter { it.getString(".tag") == "file" }.mapTo(files) {
                RemoteFile(
                    it.getString("path_display").removePrefix("/"),
                    it.getLong("size"),
                    seconds(it.getString("client_modified")),
                    it.getString("id"),
                )
            }
            if (!page.getBoolean("has_more")) return files
            page = ask("files/list_folder/continue", JSONObject().put("cursor", page.getString("cursor")).toString())
        }
    }

    override fun put(file: LocalFile, old: RemoteFile?, onSent: (Long) -> Unit) {
        val commit = JSONObject().put("path", "/" + file.path).put("mode", "overwrite").put("mute", true)
            .put("client_modified", Instant.ofEpochSecond(file.modifiedAt.coerceAtLeast(0)).toString())
        if (file.size <= chunk) {
            patiently { upload("files/upload", commit, part(file, BYTES, 0, file.size, onSent)) {} }
            return
        }
        val session = patiently {
            upload("files/upload_session/start", JSONObject(), Body(BYTES, "")) { JSONObject(it.text()).getString("session_id") }
        }
        fun cursor(at: Long) = JSONObject().put("session_id", session).put("offset", at)
        var at = 0L
        while (at < file.size) {
            val size = minOf(chunk, file.size - at)
            patiently {
                try {
                    val argument = JSONObject().put("cursor", cursor(at))
                    upload("files/upload_session/append_v2", argument, part(file, BYTES, at, size, onSent)) {}
                } catch (e: HttpFailure) {
                    // It had arrived, only the answer got lost.
                    if (correctOffset(e) != at + size) throw e
                }
            }
            at += size
        }
        patiently {
            val argument = JSONObject().put("cursor", cursor(at)).put("commit", commit)
            upload("files/upload_session/finish", argument, Body(BYTES, "")) {}
        }
    }

    private fun <T> upload(route: String, argument: JSONObject, body: Body, read: (Answer) -> T): T =
        send("POST", "$content/$route", argument(argument), body, read)

    private fun correctOffset(e: HttpFailure): Long? = try {
        JSONObject(e.text).getJSONObject("error").getLong("correct_offset")
    } catch (_: JSONException) {
        null
    }

    override fun <T> get(file: RemoteFile, read: (InputStream) -> T): T =
        once(read) { reading ->
            send("POST", "$content/files/download", argument(JSONObject().put("path", file.id))) { reading(it.stream) }
        }
}
