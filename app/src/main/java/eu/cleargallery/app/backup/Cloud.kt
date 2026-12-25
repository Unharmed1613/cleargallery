package eu.cleargallery.app.backup

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.json.JSONException

enum class Service(val title: String) { KOOFR("Koofr"), GOOGLE_DRIVE("Google Drive"), DROPBOX("Dropbox") }

/** A file in the folder of the app at a cloud service. [path] has no slash at its start, [modifiedAt] is in seconds. */
data class RemoteFile(val path: String, val size: Long, val modifiedAt: Long, val id: String)

/** A file to upload. [open] is asked anew for each try. */
class LocalFile(val path: String, val size: Long, val modifiedAt: Long, val open: () -> InputStream)

enum class Trouble { OFFLINE, DISCONNECTED, FULL, REFUSED }

class CloudFailure(val trouble: Trouble, cause: IOException? = null) : IOException(trouble.name, cause)

/** The folder of the app at one service. Everything blocks until [abort], after which nothing works any more. */
interface Cloud {
    /** Whose account it is. */
    fun account(): String

    /** The files right in the folder, or also those in all folders below it. */
    fun list(all: Boolean): List<RemoteFile>

    /** Puts up [file], in place of [old] if there is one. [onSent] is told how much of it is through. */
    fun put(file: LocalFile, old: RemoteFile?, onSent: (Long) -> Unit)

    /** Not repeated if [read] fails. */
    fun <T> get(file: RemoteFile, read: (InputStream) -> T): T

    fun abort()
}

/** The way to a token that lets the app in. */
interface Tokens {
    /** [refused] is one the service no longer took. Throws [CloudFailure] if there is none. */
    fun get(refused: String? = null): String
}

private const val REPEATS = 5
private const val LONGEST_WAIT_MS = 60_000L

/** What the services have in common: the token, and patience with a line or a service that fails for a moment. */
abstract class HttpCloud(
    protected val http: Http,
    private val tokens: Tokens,
    private val firstWaitMs: Long = 1_000,
) : Cloud {
    override fun abort() = http.abort()

    /** Whether the failure only says to come back later, or that there is no room left. */
    protected abstract fun isBusy(e: HttpFailure): Boolean
    protected abstract fun isFull(e: HttpFailure): Boolean

    /** One request with the token. If that is refused, it is renewed once. */
    protected fun <T> send(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: Body? = null,
        read: (Answer) -> T,
    ): T {
        fun with(token: String) = http.call(method, url, headers + ("Authorization" to "Bearer $token"), body, read)
        val token = tokens.get()
        return try {
            with(token)
        } catch (e: HttpFailure) {
            if (e.status != 401) throw e
            with(tokens.get(refused = token))
        }
    }

    /** Runs [block] again while the trouble may pass, and turns what remains into a [CloudFailure]. */
    protected fun <T> patiently(block: () -> T): T {
        var tries = 0
        while (true) {
            val wait = try {
                return block()
            } catch (e: CloudFailure) {
                throw e
            } catch (e: SourceFailure) {
                throw e
            } catch (e: JSONException) {
                // Something else than the service has answered.
                throw CloudFailure(Trouble.REFUSED, IOException(e))
            } catch (e: HttpFailure) {
                if (e.status == 401) throw CloudFailure(Trouble.DISCONNECTED, e)
                if (isFull(e)) throw CloudFailure(Trouble.FULL, e)
                val passing = e.status == 429 || e.status >= 500 || isBusy(e)
                if (!passing) throw CloudFailure(Trouble.REFUSED, e)
                if (tries >= REPEATS) throw CloudFailure(Trouble.OFFLINE, e)
                e.retryAfterMs.coerceAtMost(LONGEST_WAIT_MS)
            } catch (e: IOException) {
                if (http.aborted || tries >= REPEATS) throw CloudFailure(Trouble.OFFLINE, e)
                0
            }
            // Longer each time.
            if (!http.pause(maxOf(wait, firstWaitMs shl tries))) throw CloudFailure(Trouble.OFFLINE)
            tries++
        }
    }

    /** Like [patiently] for a download: what has been [read] in part is not read again, its failure comes out as it is. */
    protected fun <T> once(read: (InputStream) -> T, request: ((InputStream) -> T) -> T): T = patiently {
        var failure: Throwable? = null
        try {
            Result.success(
                request {
                    try {
                        read(it)
                    } catch (e: Throwable) {
                        failure = e
                        throw e
                    }
                },
            )
        } catch (e: Throwable) {
            if (failure == null) throw e
            Result.failure(e)
        }
    }.getOrThrow()

    /** [size] bytes of [file] from [from] on. */
    protected fun part(file: LocalFile, type: String, from: Long, size: Long, onSent: (Long) -> Unit) =
        Body(type, size) { copyPart(file, it, from, size, onSent) }

    protected fun copyPart(file: LocalFile, to: OutputStream, from: Long, size: Long, onSent: (Long) -> Unit) {
        source(file).use { input ->
            var left = from
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped <= 0) throw SourceFailure(IOException("The file is shorter than it should be"))
                left -= skipped
            }
            var sent = from
            onSent(sent)
            val block = ByteArray(256 * 1024)
            while (sent < from + size) {
                val count = input.read(block, 0, minOf(block.size.toLong(), from + size - sent).toInt())
                if (count < 0) throw SourceFailure(IOException("The file is shorter than it should be"))
                to.write(block, 0, count)
                sent += count
                onSent(sent)
            }
        }
    }

    /** The file, with its failures told apart from those of the network. */
    private fun source(file: LocalFile): InputStream {
        fun <T> own(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            throw SourceFailure(e)
        }
        val input = own(file.open)
        return object : InputStream() {
            override fun read(): Int = own { input.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = own { input.read(b, off, len) }
            override fun skip(n: Long): Long = own { input.skip(n) }
            override fun close() = input.close()
        }
    }
}
