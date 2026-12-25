package eu.cleargallery.app.backup

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/** Keeps short texts that nobody else may read. Null removes one. */
interface Secrets {
    fun read(name: String): String?
    fun write(name: String, value: String?)
}

/** How a service lets an app in through the browser. Koofr wants a [secret], Dropbox a proof (PKCE) instead. */
class OAuthClient(
    val service: Service,
    val id: String,
    val secret: String?,
    val redirect: String,
    val authorize: String,
    val token: String,
    val extra: Map<String, String>,
)

private const val FLOW_MS = 15 * 60_000L

/**
 * The sign-in at a service in the browser and the tokens it leads to. The password of the user never
 * comes near the app.
 */
class OAuth(
    private val client: OAuthClient,
    private val secrets: Secrets,
    private val http: Http,
    private val now: () -> Long = System::currentTimeMillis,
) : Tokens {
    private val link = "${client.service.name}.link"
    private val flow = "${client.service.name}.flow"

    private fun random(): String {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** The page to open in the browser. */
    fun begin(): String {
        val state = random()
        val verifier = random()
        secrets.write(flow, JSONObject().put("state", state).put("verifier", verifier).put("at", now()).toString())
        val proof = if (client.secret != null) {
            emptyMap()
        } else {
            val hash = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
            mapOf(
                "code_challenge" to Base64.getUrlEncoder().withoutPadding().encodeToString(hash),
                "code_challenge_method" to "S256",
            )
        }
        val fields = mapOf(
            "client_id" to client.id,
            "response_type" to "code",
            "redirect_uri" to client.redirect,
            "state" to state,
        ) + proof + client.extra
        return client.authorize + "?" + query(*fields.toList().toTypedArray())
    }

    /**
     * The browser has come back with these fields. False if they do not belong to a sign-in this app
     * has begun: any app can send such an address. Throws [CloudFailure] if the sign-in failed.
     */
    fun finish(state: String?, code: String?): Boolean {
        val begun = secrets.read(flow)?.let(::JSONObject) ?: return false
        val expected = begun.getString("state").toByteArray()
        if (state == null || !MessageDigest.isEqual(expected, state.toByteArray())) return false
        // Good for one time.
        secrets.write(flow, null)
        if (code.isNullOrEmpty() || now() - begun.getLong("at") > FLOW_MS) throw CloudFailure(Trouble.REFUSED)
        val fields = mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to client.redirect)
        val proof = if (client.secret == null) mapOf("code_verifier" to begun.getString("verifier")) else emptyMap()
        store(ask(fields + proof), null)
        return true
    }

    @Synchronized
    override fun get(refused: String?): String {
        val stored = secrets.read(link)?.let(::JSONObject) ?: throw CloudFailure(Trouble.DISCONNECTED)
        val token = stored.getString("access")
        if (refused == null && now() < stored.getLong("until") || refused != null && refused != token) return token
        val renewal = stored.getString("refresh")
        return store(ask(mapOf("grant_type" to "refresh_token", "refresh_token" to renewal)), renewal)
    }

    private fun store(answer: JSONObject, renewal: String?): String {
        try {
            val token = answer.getString("access_token")
            // A minute early, so that it does not end under way.
            val until = now() + (answer.optLong("expires_in", 3600) - 60).coerceAtLeast(0) * 1000
            val refresh = answer.optString("refresh_token").ifEmpty { renewal } ?: throw CloudFailure(Trouble.REFUSED)
            secrets.write(link, JSONObject().put("access", token).put("refresh", refresh).put("until", until).toString())
            return token
        } catch (e: JSONException) {
            throw CloudFailure(Trouble.REFUSED, IOException(e))
        }
    }

    private fun ask(fields: Map<String, String>): JSONObject {
        val all = fields + ("client_id" to client.id) + (client.secret?.let { mapOf("client_secret" to it) } ?: emptyMap())
        val body = Body("application/x-www-form-urlencoded", query(*all.toList().toTypedArray()))
        return try {
            http.call("POST", client.token, body = body) { JSONObject(it.text()) }
        } catch (e: HttpFailure) {
            // Only this says that the user or the service has ended the access.
            throw CloudFailure(if ("invalid_grant" in e.text) Trouble.DISCONNECTED else Trouble.OFFLINE, e)
        } catch (e: JSONException) {
            throw CloudFailure(Trouble.REFUSED, IOException(e))
        }
    }

    fun forget() {
        secrets.write(link, null)
        secrets.write(flow, null)
    }
}
