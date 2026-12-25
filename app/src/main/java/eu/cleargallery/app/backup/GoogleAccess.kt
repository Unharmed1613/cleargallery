package eu.cleargallery.app.backup

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only files the app has made itself. */
private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
private const val ACCOUNT = "GOOGLE_DRIVE.account"

/** The access to Google Drive, which Google Play services keep. All of it blocks. */
class GoogleAccess(private val context: Context, private val secrets: Secrets) : Tokens {
    private val client get() = Identity.getAuthorizationClient(context)

    fun available(): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    val account: String? get() = secrets.read(ACCOUNT)

    private fun <T> wait(task: Task<T>): T = try {
        Tasks.await(task, 30, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        val status = (e.cause as? ApiException)?.statusCode
        val gone = status in setOf(
            CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT, CommonStatusCodes.RESOLUTION_REQUIRED,
        )
        val trouble = when {
            gone -> Trouble.DISCONNECTED
            // Google does not know this app: wrong package name or signing key in the Cloud project.
            status == CommonStatusCodes.DEVELOPER_ERROR -> Trouble.REFUSED
            else -> Trouble.OFFLINE
        }
        throw CloudFailure(trouble, IOException(e))
    } catch (e: TimeoutException) {
        throw CloudFailure(Trouble.OFFLINE, IOException(e))
    }

    private fun request(): AuthorizationRequest.Builder =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))

    /** The window in which the user picks an account and agrees, or null if that has happened already. */
    fun begin(): PendingIntent? {
        val request = request().setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT).build()
        val result = wait(client.authorize(request))
        if (result.hasResolution()) return result.pendingIntent
        remember(result)
        return null
    }

    /** What that window has led to. */
    fun finish(data: Intent?) = try {
        remember(client.getAuthorizationResultFromIntent(data))
    } catch (e: ApiException) {
        throw CloudFailure(Trouble.REFUSED, IOException(e))
    }

    private fun remember(result: AuthorizationResult) {
        val token = result.accessToken ?: throw CloudFailure(Trouble.REFUSED)
        val fresh = object : Tokens {
            override fun get(refused: String?) = if (refused == null) token else throw CloudFailure(Trouble.DISCONNECTED)
        }
        secrets.write(ACCOUNT, GoogleDrive(Http(), fresh).account())
    }

    override fun get(refused: String?): String {
        val account = account ?: throw CloudFailure(Trouble.DISCONNECTED)
        if (refused != null) wait(client.clearToken(ClearTokenRequest.builder().setToken(refused).build()))
        val result = wait(client.authorize(request().setAccount(Account(account, "com.google")).build()))
        if (result.hasResolution()) throw CloudFailure(Trouble.DISCONNECTED)
        return result.accessToken ?: throw CloudFailure(Trouble.OFFLINE)
    }

    fun forget() = secrets.write(ACCOUNT, null)
}
