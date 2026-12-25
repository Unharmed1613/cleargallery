package eu.cleargallery.app.backup

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The server said no. [text] is its answer, which never goes into a message or the log. */
class HttpFailure(val status: Int, val text: String, val retryAfterMs: Long) : IOException("HTTP $status")

/** What is sent. [write] must put out exactly [size] bytes, and again if the request is repeated. */
class Body(val type: String, val size: Long, val write: (OutputStream) -> Unit) {
    constructor(type: String, text: String) : this(type, text.toByteArray())
    constructor(type: String, bytes: ByteArray) : this(type, bytes.size.toLong(), { it.write(bytes) })
}

class Answer(val stream: InputStream, private val connection: HttpURLConnection) {
    fun text(): String = stream.readBytes().toString(Charsets.UTF_8)
    fun header(name: String): String? = connection.getHeaderField(name)
}

/** One request after the other, until [abort] ends the running one and all that would follow. */
class Http {
    @Volatile private var current: HttpURLConnection? = null
    private val stop = CountDownLatch(1)

    val aborted: Boolean get() = stop.count == 0L

    fun abort() {
        stop.countDown()
        current?.disconnect()
    }

    /** False if it was aborted meanwhile. */
    fun pause(ms: Long): Boolean = !stop.await(ms, TimeUnit.MILLISECONDS)

    fun <T> call(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: Body? = null,
        read: (Answer) -> T,
    ): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        current = connection
        try {
            if (aborted) throw IOException("Aborted")
            connection.requestMethod = method
            // Another address must not get the token.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 120_000
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", body.type)
                connection.setFixedLengthStreamingMode(body.size)
                try {
                    connection.outputStream.use(body.write)
                } catch (e: SourceFailure) {
                    throw e
                } catch (e: IOException) {
                    // A server that refuses early closes the line. Its answer says more, if there is one.
                    val status = try {
                        connection.responseCode
                    } catch (_: IOException) {
                        throw e
                    }
                    if (status in 200..299) throw e
                }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val text = try {
                    connection.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                } catch (_: IOException) {
                    ""
                }
                val wait = connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 0
                throw HttpFailure(status, text, wait * 1000)
            }
            return connection.inputStream.use { read(Answer(it, connection)) }
        } finally {
            current = null
            connection.disconnect()
        }
    }
}

/** The photo itself could not be read, which is not the fault of the network. */
class SourceFailure(cause: IOException) : IOException(cause)

internal fun query(vararg fields: Pair<String, String>): String =
    fields.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode(value, "UTF-8") }
