package eu.cleargallery.app.backup

import java.io.InputStream
import java.time.Instant
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val ROOT = "cleargallery"
private const val FOLDER = "application/vnd.google-apps.folder"

/** The folder "cleargallery" in a Google Drive. The app sees only what it has put there itself. */
class GoogleDrive(
    http: Http,
    tokens: Tokens,
    private val host: String = "https://www.googleapis.com",
    firstWaitMs: Long = 1_000,
) : HttpCloud(http, tokens, firstWaitMs) {
    private fun reason(e: HttpFailure): String = try {
        JSONObject(e.text).getJSONObject("error").getJSONArray("errors").getJSONObject(0).optString("reason")
    } catch (_: JSONException) {
        ""
    }

    override fun isBusy(e: HttpFailure) = e.status == 403 && reason(e) in setOf("rateLimitExceeded", "userRateLimitExceeded")
    override fun isFull(e: HttpFailure) = e.status == 403 && reason(e) == "storageQuotaExceeded"

    override fun account(): String = patiently {
        send("GET", "$host/drive/v3/about?" + query("fields" to "user(emailAddress)")) {
            JSONObject(it.text()).getJSONObject("user").getString("emailAddress")
        }
    }

    /** Drive knows folders only by number. The key is the path with a slash at its end, empty for the folder of the app. */
    private var folders: HashMap<String, String>? = null

    override fun list(all: Boolean): List<RemoteFile> {
        val entries = ArrayList<JSONObject>()
        var next = ""
        do {
            val page = patiently {
                val fields = "nextPageToken,files(id,name,mimeType,size,modifiedTime,parents)"
                val paging = if (next.isEmpty()) emptyArray() else arrayOf("pageToken" to next)
                val which = arrayOf("q" to "trashed=false", "orderBy" to "createdTime", "pageSize" to "1000", "fields" to fields)
                send("GET", "$host/drive/v3/files?" + query(*which, *paging)) { JSONObject(it.text()) }
            }
            entries += page.getJSONArray("files").objects()
            next = page.optString("nextPageToken")
        } while (next.isNotEmpty())

        fun parent(entry: JSONObject) = entry.optJSONArray("parents")?.optString(0).orEmpty()
        val known = entries.filter { it.getString("mimeType") == FOLDER }.associateBy { it.getString("id") }
        // The oldest, should there ever be two.
        val root = known.values.find { it.getString("name") == ROOT && parent(it) !in known }?.getString("id")
        val paths = HashMap<String, String?>()
        fun pathOf(id: String): String? = if (id == root) "" else paths.getOrPut(id) {
            known[id]?.let { folder -> pathOf(parent(folder))?.let { "$it${folder.getString("name")}/" } }
        }
        val byPath = HashMap<String, String>()
        if (root != null) for (id in known.keys) pathOf(id)?.let { byPath.putIfAbsent(it, id) }
        folders = byPath
        if (root == null) return emptyList()
        return entries.filter { it.getString("mimeType") != FOLDER }.mapNotNull {
            val folder = pathOf(parent(it)) ?: return@mapNotNull null
            if (!all && folder.isNotEmpty()) return@mapNotNull null
            RemoteFile(folder + it.getString("name"), it.optLong("size"), seconds(it.getString("modifiedTime")), it.getString("id"))
        }
    }

    private fun folderId(path: String): String {
        val known = folders ?: run {
            list(all = true)
            checkNotNull(folders)
        }
        known[path]?.let { return it }
        val metadata = JSONObject().put("mimeType", FOLDER)
        if (path.isEmpty()) {
            metadata.put("name", ROOT)
        } else {
            val parent = path.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) it else "$it/" }
            metadata.put("name", path.trimEnd('/').substringAfterLast('/')).put("parents", JSONArray().put(folderId(parent)))
        }
        val id = patiently {
            send("POST", "$host/drive/v3/files?fields=id", body = Body("application/json", metadata.toString())) {
                JSONObject(it.text()).getString("id")
            }
        }
        known[path] = id
        return id
    }

    override fun put(file: LocalFile, old: RemoteFile?, onSent: (Long) -> Unit) {
        val folder = file.path.substringBeforeLast('/', "").let { if (it.isEmpty()) it else "$it/" }
        val metadata = JSONObject().put("modifiedTime", Instant.ofEpochSecond(file.modifiedAt.coerceAtLeast(0)).toString())
        if (old == null) {
            metadata.put("name", file.path.substringAfterLast('/')).put("parents", JSONArray().put(folderId(folder)))
        }
        val start = "$host/upload/drive/v3/files" + (if (old == null) "" else "/${old.id}") + "?uploadType=resumable&fields=id"
        // Java knows no PATCH. Google takes it this way as well.
        val method = if (old == null) emptyMap() else mapOf("X-HTTP-Method-Override" to "PATCH")
        // Each try from the start: a session that broke off holds an unknown part of the file.
        patiently {
            val session = send(
                "POST",
                start,
                method + ("X-Upload-Content-Length" to file.size.toString()),
                Body("application/json; charset=UTF-8", metadata.toString()),
            ) { it.header("Location") } ?: throw CloudFailure(Trouble.REFUSED)
            // The token goes there too.
            if (!session.startsWith("$host/")) throw CloudFailure(Trouble.REFUSED)
            send("PUT", session, body = part(file, "application/octet-stream", 0, file.size, onSent)) {}
        }
    }

    override fun <T> get(file: RemoteFile, read: (InputStream) -> T): T =
        once(read) { reading -> send("GET", "$host/drive/v3/files/${file.id}?alt=media") { reading(it.stream) } }
}
