package eu.cleargallery.app.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.first

private val Context.hints: DataStore<Preferences> by preferencesDataStore("hints")

private val MEDIA_ACCESS_OFFERED = booleanPreferencesKey("mediaAccessOffered")

private const val TAG = "Hints"

/** What the app has already told the user once. */
class Hints(context: Context) {
    private val store = context.applicationContext.hints

    /** True if it cannot be told: better no offer than one before every deletion. */
    suspend fun mediaAccessOffered(): Boolean = try {
        store.data.first()[MEDIA_ACCESS_OFFERED] == true
    } catch (e: IOException) {
        Log.w(TAG, "Reading the hints failed: ${e.javaClass.simpleName}")
        true
    }

    suspend fun setMediaAccessOffered() {
        try {
            store.edit { it[MEDIA_ACCESS_OFFERED] = true }
        } catch (e: IOException) {
            Log.w(TAG, "Storing the hints failed: ${e.javaClass.simpleName}")
        }
    }
}
