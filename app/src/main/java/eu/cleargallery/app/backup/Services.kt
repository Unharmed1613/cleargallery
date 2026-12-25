package eu.cleargallery.app.backup

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import eu.cleargallery.app.BuildConfig

/** The cloud services this build knows, and which of them the user has connected. */
class Services(context: Context) {
    private val context = context.applicationContext
    private val secrets = PhoneSecrets(this.context)
    private val notes = this.context.getSharedPreferences("last_backup", Context.MODE_PRIVATE)
    val google = GoogleAccess(this.context, secrets)

    private val clients = mapOf(
        Service.DROPBOX to OAuthClient(
            Service.DROPBOX,
            BuildConfig.DROPBOX_KEY,
            secret = null,
            redirect(Service.DROPBOX),
            "https://www.dropbox.com/oauth2/authorize",
            "https://api.dropboxapi.com/oauth2/token",
            mapOf("token_access_type" to "offline"),
        ),
        Service.KOOFR to OAuthClient(
            Service.KOOFR,
            BuildConfig.KOOFR_ID,
            BuildConfig.KOOFR_SECRET,
            redirect(Service.KOOFR),
            "https://app.koofr.net/oauth2/auth",
            "https://app.koofr.net/oauth2/token",
            mapOf("scope" to "user.read mounts.read files.read files.edit"),
        ),
    )

    private fun redirect(service: Service) = "${context.packageName}://oauth/${service.name.lowercase()}"

    val offered: List<Service> = Service.entries.filter {
        when (it) {
            Service.GOOGLE_DRIVE -> BuildConfig.GOOGLE_DRIVE && google.available()
            else -> clients.getValue(it).id.isNotEmpty()
        }
    }

    fun oauth(service: Service, http: Http = Http()) = OAuth(clients.getValue(service), secrets, http)

    /** The service a browser comes back from with this address. */
    fun serviceOf(address: Uri): Service? = clients.keys.find { address.path == "/" + it.name.lowercase() }

    fun open(service: Service): Cloud {
        val http = Http()
        return when (service) {
            Service.DROPBOX -> Dropbox(http, oauth(service, http))
            Service.KOOFR -> Koofr(http, oauth(service, http))
            Service.GOOGLE_DRIVE -> GoogleDrive(http, google)
        }
    }

    /** Whose account is connected, null if none is. */
    fun account(service: Service): String? =
        if (service == Service.GOOGLE_DRIVE) google.account else secrets.read("${service.name}.account")

    fun setAccount(service: Service, account: String) = secrets.write("${service.name}.account", account)

    fun disconnect(service: Service) {
        if (service == Service.GOOGLE_DRIVE) {
            google.forget()
        } else {
            oauth(service).forget()
            secrets.write("${service.name}.account", null)
        }
        notes.edit { remove(service.name) }
    }

    /** When the last backup there was finished, in milliseconds, 0 if never. */
    fun lastBackup(service: Service): Long = notes.getLong(service.name, 0)

    fun noteBackup(service: Service) = notes.edit { putLong(service.name, System.currentTimeMillis()) }
}
