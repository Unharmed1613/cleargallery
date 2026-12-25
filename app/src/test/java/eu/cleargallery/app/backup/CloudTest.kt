package eu.cleargallery.app.backup

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The three services against small copies of them that keep the files in memory. */
class CloudTest {
    private class Stored(val bytes: ByteArray, val modified: String)

    private class Call(val method: String, val path: String, val query: Map<String, String>, val exchange: HttpExchange, val body: ByteArray) {
        fun header(name: String): String? = exchange.requestHeaders.getFirst(name)
    }

    private class Reply(val status: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap()) {
        constructor(status: Int, json: JSONObject) : this(status, json.toString().toByteArray())
    }

    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply { executor = threads }
    private val host = "http://127.0.0.1:${server.address.port}"

    /** Answers that come before the real one. */
    private val first = ArrayDeque<Reply>()
    private var requests = 0
    private val token = object : Tokens {
        var refused = 0
        override fun get(refused: String?): String {
            if (refused != null) this.refused++
            return "secret"
        }
    }

    private fun serve(answer: (Call) -> Reply) {
        server.createContext("/") { exchange ->
            exchange.use {
                val body = exchange.requestBody.readBytes()
                requests++
                val query = exchange.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate {
                    it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }
                val call = Call(exchange.requestMethod, exchange.requestURI.path, query, exchange, body)
                assertEquals("Bearer secret", call.header("Authorization"))
                val reply = first.removeFirstOrNull() ?: answer(call)
                for ((name, value) in reply.headers) exchange.responseHeaders.set(name, value)
                exchange.sendResponseHeaders(reply.status, if (reply.body.isEmpty()) -1 else reply.body.size.toLong())
                if (reply.body.isNotEmpty()) exchange.responseBody.write(reply.body)
            }
        }
        server.start()
    }

    @After
    fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun file(path: String, bytes: ByteArray, at: Long = 1_700_000_000) =
        LocalFile(path, bytes.size.toLong(), at) { ByteArrayInputStream(bytes) }

    private fun dropbox(): Pair<Dropbox, Map<String, Stored>> {
        val files = LinkedHashMap<String, Stored>()
        var session = ByteArray(0)
        serve { call ->
            val argument = call.header("Dropbox-API-Arg")?.let(::JSONObject)
            fun store(commit: JSONObject, bytes: ByteArray): Reply {
                files[commit.getString("path")] = Stored(bytes, commit.getString("client_modified"))
                return Reply(200, JSONObject())
            }
            when (call.path) {
                "/files/upload" -> store(argument!!, call.body)
                "/files/upload_session/start" -> Reply(200, JSONObject().put("session_id", "s"))
                "/files/upload_session/append_v2" -> {
                    val offset = argument!!.getJSONObject("cursor").getInt("offset")
                    if (offset != session.size) {
                        Reply(409, JSONObject().put("error", JSONObject().put("correct_offset", session.size)))
                    } else {
                        session += call.body
                        Reply(200)
                    }
                }
                "/files/upload_session/finish" -> store(argument!!.getJSONObject("commit"), session)
                "/files/download" -> Reply(200, files.getValue(argument!!.getString("path").removePrefix("id:")).bytes)
                "/files/list_folder", "/files/list_folder/continue" -> {
                    // One file per page.
                    val asked = JSONObject(String(call.body))
                    val index = asked.optInt("cursor", 0)
                    val entry = files.entries.elementAtOrNull(index)
                    val entries = JSONArray()
                    if (entry != null) {
                        entries.put(
                            JSONObject().put(".tag", "file").put("path_display", entry.key).put("id", "id:" + entry.key)
                                .put("size", entry.value.bytes.size).put("client_modified", entry.value.modified),
                        )
                    }
                    Reply(200, JSONObject().put("entries", entries).put("cursor", "${index + 1}").put("has_more", index + 1 < files.size))
                }
                else -> Reply(404)
            }
        }
        return Dropbox(Http(), token, host, host, chunk = 1000, firstWaitMs = 1) to files
    }

    private fun koofr(): Pair<Koofr, Map<String, Stored>> {
        val files = LinkedHashMap<String, Stored>()
        val folders = hashSetOf("/")
        serve { call ->
            val at = call.query["path"].orEmpty()
            val route = call.path.substringAfter("/mounts/m/files/", call.path)
            fun below(path: String) = path.startsWith("$at/") && '/' !in path.removePrefix("$at/")
            when {
                call.path == "/api/v2.1/places" -> Reply(200, JSONObject("""{"places":[{"id":"x"},{"id":"m","isPrimary":true}]}"""))
                call.path == "/api/v2.1/user" -> Reply(200, JSONObject("""{"email":"a@example.com"}"""))
                route == "folder" -> {
                    val made = at.trimEnd('/') + "/" + JSONObject(String(call.body)).getString("name")
                    if (at !in folders) Reply(404) else if (folders.add(made)) Reply(201) else Reply(409)
                }
                route == "put" -> {
                    if (at !in folders) return@serve Reply(404)
                    val text = String(call.body, Charsets.ISO_8859_1)
                    val start = text.indexOf("\r\n\r\n") + 4
                    val end = text.lastIndexOf("\r\n--")
                    files["$at/${call.query["filename"]}"] = Stored(call.body.copyOfRange(start, end), call.query["modified"]!!)
                    Reply(200, JSONObject())
                }
                route == "list" -> {
                    if (at !in folders) return@serve Reply(404)
                    val entries = JSONArray()
                    folders.filter(::below).forEach { entries.put(JSONObject().put("type", "dir").put("name", it.substringAfterLast('/'))) }
                    files.filterKeys(::below).forEach { (path, file) ->
                        entries.put(
                            JSONObject().put("type", "file").put("name", path.substringAfterLast('/'))
                                .put("size", file.bytes.size).put("modified", file.modified.toLong()),
                        )
                    }
                    Reply(200, JSONObject().put("files", entries))
                }
                route.startsWith("get/") -> Reply(200, files.getValue(at).bytes)
                else -> Reply(404)
            }
        }
        return Koofr(Http(), token, host, firstWaitMs = 1) to files
    }

    private fun drive(): Pair<GoogleDrive, Map<String, Stored>> {
        val entries = LinkedHashMap<String, JSONObject>()
        val files = LinkedHashMap<String, Stored>()
        serve { call ->
            when {
                call.path == "/drive/v3/files" && call.method == "POST" -> {
                    val id = "f${entries.size}"
                    entries[id] = JSONObject(String(call.body)).put("id", id)
                    Reply(200, JSONObject().put("id", id))
                }
                call.path == "/drive/v3/files" -> {
                    val index = call.query["pageToken"]?.toInt() ?: 0
                    val page = JSONObject().put("files", JSONArray(listOfNotNull(entries.values.elementAtOrNull(index))))
                    if (index + 1 < entries.size) page.put("nextPageToken", "${index + 1}")
                    Reply(200, page)
                }
                call.path.startsWith("/upload/") && call.method == "POST" -> {
                    val patch = call.header("X-HTTP-Method-Override") == "PATCH"
                    val id = if (patch) call.path.substringAfterLast('/') else "f${entries.size}"
                    val entry = entries.getOrPut(id) { JSONObject().put("id", id).put("mimeType", "x/y") }
                    val sent = JSONObject(String(call.body))
                    for (key in sent.keys()) entry.put(key, sent.get(key))
                    Reply(200, headers = mapOf("Location" to "$host/session/$id"))
                }
                call.path.startsWith("/session/") -> {
                    val id = call.path.substringAfterLast('/')
                    files[id] = Stored(call.body, "")
                    entries.getValue(id).put("size", "${call.body.size}")
                    Reply(200, JSONObject())
                }
                call.query["alt"] == "media" -> Reply(200, files.getValue(call.path.substringAfterLast('/')).bytes)
                else -> Reply(404)
            }
        }
        return GoogleDrive(Http(), token, host, firstWaitMs = 1) to files
    }

    private fun keepsFiles(cloud: Cloud) {
        val photo = ByteArray(2500) { it.toByte() }
        val name = "photos/external_primary/DCIM/Käse & \"Co\" + 100%/🙂 1.jpg"
        assertEquals(emptyList<RemoteFile>(), cloud.list(all = true))
        var sent = 0L
        cloud.put(file(name, photo), null) { sent = it }
        assertEquals(2500, sent)
        cloud.put(file("backup.json", ByteArray(3)), null) {}
        cloud.put(file("photos/external_primary/DCIM/empty.jpg", ByteArray(0)), null) {}

        assertEquals(listOf("backup.json"), cloud.list(all = false).map { it.path })
        val all = cloud.list(all = true).associateBy { it.path }
        assertEquals(setOf(name, "backup.json", "photos/external_primary/DCIM/empty.jpg"), all.keys)
        val remote = all.getValue(name)
        assertEquals(2500, remote.size)
        assertEquals(1_700_000_000, remote.modifiedAt)
        assertArrayEquals(photo, cloud.get(remote) { it.readBytes() })

        cloud.put(file(name, ByteArray(5), at = 1_700_000_009), remote) {}
        val replaced = cloud.list(all = true)
        assertEquals(3, replaced.size)
        assertEquals(5, replaced.single { it.path == name }.size)
        assertEquals(1_700_000_009, replaced.single { it.path == name }.modifiedAt)
    }

    // The copy of Dropbox knows no folders, so only that listing is told apart here.
    @Test
    fun dropboxKeepsFiles() {
        val (cloud, files) = dropbox()
        val photo = ByteArray(2500) { it.toByte() }
        cloud.put(file("photos/v/🙂 \"1\".jpg", photo), null) {}
        cloud.put(file("small.jpg", ByteArray(3)), null) {}
        assertArrayEquals(photo, files.getValue("/photos/v/🙂 \"1\".jpg").bytes)
        val all = cloud.list(all = true)
        assertEquals(listOf("photos/v/🙂 \"1\".jpg", "small.jpg"), all.map { it.path })
        assertEquals(1_700_000_000, all[0].modifiedAt)
        assertArrayEquals(photo, cloud.get(all[0]) { it.readBytes() })
    }

    @Test
    fun koofrKeepsFiles() = keepsFiles(koofr().first)

    @Test
    fun driveKeepsFiles() = keepsFiles(drive().first)

    @Test
    fun passingTroubleIsWaitedOut() {
        val (cloud, files) = dropbox()
        first += Reply(503)
        first += Reply(429)
        first += Reply(409, JSONObject().put("error_summary", "path/too_many_write_operations/.."))
        cloud.put(file("a", ByteArray(9)), null) {}
        assertEquals(9, files.getValue("/a").bytes.size)
        assertEquals(4, requests)
    }

    @Test
    fun refusedTokenIsRenewedOnce() {
        val (cloud, _) = koofr()
        first += Reply(401)
        assertEquals("a@example.com", cloud.account())
        assertEquals(1, token.refused)
        first += Reply(401)
        first += Reply(401)
        val e = assertThrows(CloudFailure::class.java) { cloud.account() }
        assertEquals(Trouble.DISCONNECTED, e.trouble)
    }

    @Test
    fun fullStorageIsToldAtOnce() {
        val (cloud, _) = dropbox()
        first += Reply(409, JSONObject().put("error_summary", "path/insufficient_space/."))
        val e = assertThrows(CloudFailure::class.java) { cloud.put(file("a", ByteArray(9)), null) {} }
        assertEquals(Trouble.FULL, e.trouble)
        assertEquals(1, requests)
    }

    @Test
    fun serviceThatStaysAwayIsOffline() {
        val (cloud, _) = koofr()
        repeat(9) { first += Reply(500) }
        assertEquals(Trouble.OFFLINE, assertThrows(CloudFailure::class.java) { cloud.account() }.trouble)
        assertEquals(6, requests)
    }

    @Test
    fun unreadablePhotoIsNotTheNetworksFault() {
        val (cloud, files) = koofr()
        val short = LocalFile("a", 10, 0) { ByteArrayInputStream(ByteArray(4)) }
        assertThrows(SourceFailure::class.java) { cloud.put(short, null) {} }
        val gone = LocalFile("a", 10, 0) { throw IOException() }
        assertThrows(SourceFailure::class.java) { cloud.put(gone, null) {} }
        assertTrue(files.isEmpty())
    }

    @Test
    fun brokenDownloadIsNotReadTwice() {
        val (cloud, _) = koofr()
        cloud.put(file("a", ByteArray(9)), null) {}
        var reads = 0
        assertThrows(IOException::class.java) {
            cloud.get(RemoteFile("a", 9, 0, "a")) {
                reads++
                throw IOException()
            }
        }
        assertEquals(1, reads)
    }

    @Test
    fun answerThatMakesNoSenseIsAFailure() {
        val (cloud, _) = koofr()
        first += Reply(200, "<html>".toByteArray())
        assertEquals(Trouble.REFUSED, assertThrows(CloudFailure::class.java) { cloud.account() }.trouble)
    }

    @Test
    fun nothingGoesOutAfterAnAbort() {
        val (cloud, _) = koofr()
        cloud.abort()
        assertThrows(CloudFailure::class.java) { cloud.account() }
        assertEquals(0, requests)
    }

    @Test
    fun driveSendsTheTokenOnlyToGoogle() {
        val (cloud, files) = drive()
        cloud.put(file("a", ByteArray(1)), null) {}
        val old = cloud.list(all = true).single()
        first += Reply(200, headers = mapOf("Location" to "http://localhost:1/steal"))
        assertThrows(CloudFailure::class.java) { cloud.put(file("a", ByteArray(2)), old) {} }
        assertEquals(1, files.values.single().bytes.size)
    }

    private class Memory : Secrets {
        val values = HashMap<String, String>()
        override fun read(name: String) = values[name]
        override fun write(name: String, value: String?) {
            if (value == null) values.remove(name) else values[name] = value
        }
    }

    @Test
    fun signInTakesOnlyItsOwnAnswerAndOnlyOnce() {
        val asked = ArrayList<String>()
        server.createContext("/token") { exchange ->
            exchange.use {
                asked += String(exchange.requestBody.readBytes())
                val refresh = if (asked.size == 1) ""","refresh_token":"r"""" else ""
                val reply = """{"access_token":"t${asked.size}","expires_in":100$refresh}""".toByteArray()
                exchange.sendResponseHeaders(200, reply.size.toLong())
                exchange.responseBody.write(reply)
            }
        }
        server.start()
        var now = 0L
        val memory = Memory()
        val client = OAuthClient(Service.DROPBOX, "id", null, "app://back", "https://example.com/auth", "$host/token", emptyMap())
        val oauth = OAuth(client, memory, Http()) { now }
        assertThrows(CloudFailure::class.java) { oauth.get() }

        val page = oauth.begin()
        val state = page.substringAfter("&state=").substringBefore('&')
        assertTrue("code_challenge_method=S256" in page)
        assertFalse(oauth.finish("wrong", "c"))
        assertFalse(oauth.finish(null, "c"))
        assertTrue(oauth.finish(state, "c"))
        assertFalse(oauth.finish(state, "c"))
        assertEquals("t1", oauth.get())
        // Another request has renewed it already.
        assertEquals("t1", oauth.get(refused = "t0"))
        now = 41_000
        assertEquals("t2", oauth.get())
        assertEquals("t3", oauth.get(refused = "t2"))
        assertTrue("refresh_token=r" in asked.last())
        oauth.forget()
        assertTrue(memory.values.isEmpty())
    }
}
