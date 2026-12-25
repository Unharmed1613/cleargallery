package eu.cleargallery.app.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import eu.cleargallery.app.core.DEFAULT_PER_ROW
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.PER_ROW
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The file of the [Settings]. To be opened once per process. */
val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    "settings",
    // A damaged file is replaced, else nothing could ever be stored again.
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

// Each entry is "volume:path". The name of a volume has no colon, a path can have some.
private val HIDDEN = stringSetPreferencesKey("hiddenFolders")

private val SIZE = intPreferencesKey("perRow")

private const val TAG = "Settings"

/** The pause after the first failure in a row. It grows with each further one, up to ten times as long. */
private const val RETRY_MS = 2_000L

/** What the user has set up. The file is read once in [scope], from the first look at any of it on. */
class Settings(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope,
    private val retryMs: Long = RETRY_MS,
    private val onFailure: (Exception) -> Unit = {
        Log.w(TAG, "Reading or storing the settings failed: ${it.javaClass.simpleName}")
    },
) {
    private val preferences: Flow<Preferences> = flow {
        var known = false
        var failed = 0
        emitAll(
            store.data.onEach {
                known = true
                failed = 0
            }.retryWhen { cause, _ ->
                if (cause !is IOException) return@retryWhen false
                onFailure(cause)
                // The timeline must not wait for the next try. What was read before still holds.
                if (!known) emit(emptyPreferences())
                delay(pauseAfter(++failed))
                true
            },
        )
    }.shareIn(scope, SharingStarted.Lazily, replay = 1)

    /** The folders that are left out of the timeline, none as long as that cannot be read. */
    val hidden: Flow<Set<FolderKey>> = preferences
        .map { preferences ->
            preferences[HIDDEN].orEmpty().mapTo(HashSet()) {
                FolderKey(it.substringBefore(':'), it.substringAfter(':'))
            }
        }
        .distinctUntilChanged()

    /** How many items are in a row, [DEFAULT_PER_ROW] if unset or unreadable, always within [PER_ROW]. */
    val perRow: Flow<Int> = preferences
        .map { (it[SIZE] ?: DEFAULT_PER_ROW).coerceIn(PER_ROW) }
        .distinctUntilChanged()

    suspend fun setHidden(folder: FolderKey, hidden: Boolean) {
        val entry = "${folder.volume}:${folder.relativePath}"
        edit {
            val before = it[HIDDEN].orEmpty()
            it[HIDDEN] = if (hidden) before + entry else before - entry
        }
    }

    /** What is stored, for a backup: the hidden folders and the size of the tiles, null if unset. Throws if unreadable. */
    suspend fun stored(): Pair<Set<FolderKey>, Int?> = store.data.first().let { stored ->
        stored[HIDDEN].orEmpty().mapTo(HashSet()) {
            FolderKey(it.substringBefore(':'), it.substringAfter(':'))
        } to stored[SIZE]
    }

    /** Hides [folders] as well. False if it could not be stored. */
    suspend fun hide(folders: Set<FolderKey>): Boolean = edit {
        it[HIDDEN] = it[HIDDEN].orEmpty() + folders.map { folder -> "${folder.volume}:${folder.relativePath}" }
    }

    /** False if it could not be stored. */
    suspend fun setPerRow(perRow: Int): Boolean = edit { it[SIZE] = perRow.coerceIn(PER_ROW) }

    /** How long to wait before the next try, after [failed] failures in a row. */
    internal fun pauseAfter(failed: Int): Long = retryMs * minOf(failed, 10)

    private suspend fun edit(change: (MutablePreferences) -> Unit): Boolean =
        try {
            store.edit { change(it) }
            true
        } catch (e: IOException) {
            onFailure(e)
            false
        }
}

/**
 * How many items are in a row right now: what was chosen last, else what is stored. A choice counts at
 * once and is stored in [scope], one after the other, so that the last one is what stays. If that
 * fails, it is tried again until it works or something else is chosen.
 */
class ChosenPerRow(settings: Settings, scope: CoroutineScope) {
    private val chosen = MutableStateFlow<Int?>(null)

    /** Null until the settings are read. */
    val value: StateFlow<Int?> = combine(chosen, settings.perRow) { chosen, stored -> chosen ?: stored }
        .stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch {
            chosen.filterNotNull().collect { perRow ->
                var failed = 0
                while (chosen.value == perRow && !settings.setPerRow(perRow)) {
                    // A newer choice ends the pause and is stored next.
                    withTimeoutOrNull(settings.pauseAfter(++failed)) { chosen.first { it != perRow } }
                }
            }
        }
    }

    fun choose(perRow: Int) {
        chosen.value = perRow.coerceIn(PER_ROW)
    }
}
