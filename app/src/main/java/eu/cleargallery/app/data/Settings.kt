package eu.cleargallery.app.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import eu.cleargallery.app.core.FolderKey
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The file of the [Settings]. To be opened once per process. */
val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    "settings",
    // A damaged file is replaced, else nothing could ever be stored again.
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

// Each entry is "volume:path". The name of a volume has no colon, a path can have some.
private val HIDDEN = stringSetPreferencesKey("hiddenFolders")

private const val TAG = "Settings"

/** What the user has set up. */
class Settings(
    private val store: DataStore<Preferences>,
    private val onFailure: (Exception) -> Unit = { Log.w(TAG, "Reading or storing the settings failed", it) },
) {
    /** The folders that are left out of the timeline, none if that cannot be read. */
    val hidden: Flow<Set<FolderKey>> = store.data
        .catch {
            if (it !is IOException) throw it
            onFailure(it)
            emit(emptyPreferences())
        }
        .map { preferences ->
            preferences[HIDDEN].orEmpty().mapTo(HashSet()) {
                FolderKey(it.substringBefore(':'), it.substringAfter(':'))
            }
        }
        .distinctUntilChanged()

    suspend fun setHidden(folder: FolderKey, hidden: Boolean) {
        val entry = "${folder.volume}:${folder.relativePath}"
        try {
            store.edit {
                val before = it[HIDDEN].orEmpty()
                it[HIDDEN] = if (hidden) before + entry else before - entry
            }
        } catch (e: IOException) {
            onFailure(e)
        }
    }
}
