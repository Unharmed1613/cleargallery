package eu.cleargallery.app.backup

import java.io.InputStream
import java.net.URLEncoder
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

private const val ROOT = "/cleargallery"

/** The folder "cleargallery" in the user's own storage at Koofr, which has no folders that belong to an app. */
class Koofr(
    http: Http,
    tokens: Tokens,
    private val host: String = "https://app.koofr.net",
    firstWaitMs: Long = 1_000,
) : HttpCloud(http, tokens, firstWaitMs) {
    private fun code(e: HttpFailure): String = try {
        JSONObject(e.text).getJSONObject("error").optString("code")
    } catch (_: JSONException) {
        ""
    }

    override fun isBusy(e: HttpFailure) = false
    override fun isFull(e: HttpFailure) =
        e.status == 507 || e.status == 413 || code(e).let { "quota" in it.lowercase() || "space" in it.lowercase() }

    private val files: String by lazy {
        val places = patiently { send("GET", "$host/api/v2.1/places") { JSONObject(it.text()) } }
        val own = places.getJSONArray("places").objects().find { it.optBoolean("isPrimary") }
            ?: throw CloudFailure(Trouble.REFUSED)
        "/api/v2.1/mounts/${URLEncoder.encode(own.getString("id"), "UTF-8")}/files"
    }

    override fun account(): String = patiently { send("GET", "$host/api/v2.1/user") { JSONObject(it.text()).getString("email") } }

    override fun list(all: Boolean): List<RemoteFile> {
        val found = ArrayList<RemoteFile>()
        val folders = ArrayDeque(listOf(""))
        while (folders.isNotEmpty()) {
            val folder = folders.removeFirst()
            for (entry in entries(folder)) {
                val path = folder + entry.getString("name")
                if (entry.getString("type") == "dir") {
                    if (all) folders += "$path/"
                } else {
                    found += RemoteFile(path, entry.getLong("size"), entry.optLong("modified") / 1000, path)
                }
            }
        }
        return found
    }

    private fun entries(folder: String): List<JSONObject> = patiently {
        try {
            send("GET", "$host$files/list?" + query("path" to "$ROOT/$folder".trimEnd('/'))) {
                JSONObject(it.text()).getJSONArray("files").objects()
            }
        } catch (e: HttpFailure) {
            // Before the first backup.
            if (e.status == 404) emptyList() else throw e
        }
    }

    override fun put(file: LocalFile, old: RemoteFile?, onSent: (Long) -> Unit) {
        val path = "$ROOT/${file.path}"
        val folder = path.substringBeforeLast('/')
        val name = path.substringAfterLast('/')
        val url = "$host/content$files/put?" + query(
            "path" to folder,
            "filename" to name,
            "info" to "true",
            "autorename" to "false",
            "overwrite" to "true",
            "modified" to (file.modifiedAt * 1000).toString(),
        )
        val boundary = "cleargallery-" + UUID.randomUUID()
        val quoted = name.replace("\"", "%22").replace("\r", "").replace("\n", "")
        val head = (
            "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$quoted\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
            ).toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        val body = Body("multipart/form-data; boundary=$boundary", head.size + file.size + tail.size) {
            it.write(head)
            copyPart(file, it, 0, file.size, onSent)
            it.write(tail)
        }
        patiently {
            // Made first: else the whole file would go up only to be refused.
            makeFolder(folder)
            send("POST", url, body = body) {}
        }
    }

    private val made = HashSet<String>()

    private fun makeFolder(folder: String) {
        if (folder.isEmpty() || folder in made) return
        val parent = folder.substringBeforeLast('/')
        makeFolder(parent)
        try {
            val name = JSONObject().put("name", folder.substringAfterLast('/')).toString()
            send("POST", "$host$files/folder?" + query("path" to parent.ifEmpty { "/" }), body = Body("application/json", name)) {}
        } catch (e: HttpFailure) {
            // It is there already.
            if (e.status != 409) throw e
        }
        made += folder
    }

    override fun <T> get(file: RemoteFile, read: (InputStream) -> T): T {
        val name = URLEncoder.encode(file.path.substringAfterLast('/'), "UTF-8").replace("+", "%20")
        return once(read) { reading ->
            send("GET", "$host/content$files/get/$name?" + query("path" to "$ROOT/${file.path}")) { reading(it.stream) }
        }
    }
}
