package eu.cleargallery.app.data

import android.content.Context
import android.util.Log
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import eu.cleargallery.app.core.Favorite
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.UNRESOLVED
import eu.cleargallery.app.core.lookUp
import eu.cleargallery.app.core.matchFavorites
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Entity(tableName = "favorite")
data class FavoriteRow(
    @Embedded val favorite: Favorite,
    @PrimaryKey(autoGenerate = true) val rowKey: Long = 0,
)

/** MediaStore's version under which the numbers of the favorites were stored. A table of one row. */
@Entity(tableName = "library")
data class StoredVersion(val version: String, @PrimaryKey val row: Int = 0)

/** A favorite together with the stored version, read in one query so that the two fit each other. */
data class StoredFavorite(@Embedded val favorite: Favorite, val version: String?)

@Dao
abstract class FavoritesDao {
    @Query("SELECT id, volume, relativePath, name, size, (SELECT version FROM library) AS version FROM favorite")
    abstract fun observe(): Flow<List<StoredFavorite>>

    @Query("SELECT * FROM favorite")
    abstract suspend fun rows(): List<FavoriteRow>

    @Query("SELECT version FROM library")
    abstract suspend fun version(): String?

    @Insert
    abstract suspend fun insert(rows: List<FavoriteRow>)

    @Delete
    abstract suspend fun delete(rows: List<FavoriteRow>)

    @Query("DELETE FROM favorite")
    abstract suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setVersion(version: StoredVersion)

    @Transaction
    open suspend fun add(rows: List<FavoriteRow>, version: String?) {
        insert(rows)
        if (version != null) setVersion(StoredVersion(version))
    }

    /** The result of a matching: the numbers and the version they belong to change together. */
    @Transaction
    open suspend fun replace(favorites: List<Favorite>, version: String) {
        clear()
        insert(favorites.map { FavoriteRow(it) })
        setVersion(StoredVersion(version))
    }
}

/** The favorites. No destructive migration: a later version has to carry them over. */
@Database(entities = [FavoriteRow::class, StoredVersion::class], version = 1)
abstract class FavoritesDb : RoomDatabase() {
    abstract fun favorites(): FavoritesDao

    companion object {
        @Volatile private var instance: FavoritesDb? = null

        fun get(context: Context): FavoritesDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, FavoritesDb::class.java, "favorites.db")
                .build().also { instance = it }
        }
    }
}

/** The marked items of [list]. Not a data class: comparing would walk all items. */
class Marked(val list: MediaList, val ids: Set<Long>)

/** Stored numbers only mean something for the MediaStore version they were stored under. */
private fun holds(stored: String?, list: MediaList?) = stored != null && stored == list?.version

private const val TAG = "Favorites"

private fun MediaItem.favorite(id: Long) = Favorite(id, volume, relativePath, name, size)

/** The items the user has marked. [library] is what has been read from MediaStore. */
class Favorites internal constructor(private val dao: FavoritesDao, private val library: StateFlow<MediaList?>) {
    constructor(db: FavoritesDb, library: StateFlow<MediaList?>) : this(db.favorites(), library)

    // A matching and a set each read, decide and write. One must not overwrite the other.
    private val writing = Mutex()

    /**
     * The marked items of what has been read. Found anew for each list, so that an old number never
     * marks another picture, also before anything has been matched or with access to only some photos.
     */
    val marked: Flow<Marked> = combine(dao.observe(), library.filterNotNull()) { stored, list ->
        val find = lookUp(stored.map { it.favorite }, list.items, holds(stored.firstOrNull()?.version, list))
        Marked(list, stored.mapNotNullTo(HashSet()) { find(it.favorite)?.id })
    }.flowOn(Dispatchers.Default)

    /** [set] in [scope]. A failure is only reported: the hearts show what is stored in any case. */
    fun launchSet(
        scope: CoroutineScope,
        items: List<MediaItem>,
        on: Boolean,
        onFailure: (Exception) -> Unit = { Log.w(TAG, "Storing the favorites failed: ${it.javaClass.simpleName}") },
    ): Job = scope.launch {
        try {
            set(items, on)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure(e)
        }
    }

    /**
     * Marks or unmarks [items]. They may come from an older list than the current one, and MediaStore
     * may have given out new numbers since: their files count, not their numbers.
     */
    suspend fun set(items: List<MediaItem>, on: Boolean): Unit = writing.withLock {
        withContext(Dispatchers.Default) {
            val rows = dao.rows()
            val list = library.value
            val valid = holds(dao.version(), list)
            val saved = rows.map { it.favorite }
            val files = items.map { it.favorite(UNRESOLVED) }.distinct()
            // The items of the current list with the same files. Only their numbers are certain.
            val findFile = lookUp(files, list?.items.orEmpty(), idsStillValid = false)
            // Where the favorites are in the current list, as their hearts show it.
            val find = lookUp(saved, list?.items.orEmpty(), valid)
            // A row whose number belongs to an item is that item's, whatever file it last had.
            fun numbered(favorite: Favorite) = valid && favorite.id != UNRESOLVED && find(favorite) != null
            if (on) {
                val present = saved.mapNotNullTo(HashSet()) { find(it)?.id }
                val storedFiles = saved.filterNot(::numbered).mapTo(HashSet()) { it.copy(id = UNRESOLVED) }
                val new = files.mapNotNull { file ->
                    val item = findFile(file)
                    when {
                        item == null -> file.takeUnless { it in storedFiles }
                        item.id in present -> null
                        // Without a version nothing says which numbers these are.
                        list?.version == null -> file
                        else -> item.favorite(item.id)
                    }
                }.map { FavoriteRow(it) }
                // Without older favorites the numbers in the table are those of this list.
                if (new.isNotEmpty()) dao.add(new, list?.version.takeIf { rows.isEmpty() })
            } else {
                val numbers = files.mapNotNull(findFile).mapTo(HashSet()) { it.id }
                val named = files.toHashSet()
                val gone = rows.filter {
                    val favorite = it.favorite
                    if (numbered(favorite)) find(favorite)?.id in numbers else favorite.copy(id = UNRESOLVED) in named
                }
                if (gone.isNotEmpty()) dao.delete(gone)
            }
        }
    }

    /** All favorites, also those whose files are missing at the moment. */
    suspend fun stored(): List<Favorite> = writing.withLock { dao.rows().map { it.favorite } }

    /** Adds the favorites of a backup. Those marked already stay as they are. Their files bring them back, see [UNRESOLVED]. */
    suspend fun restore(favorites: List<Favorite>): Unit = writing.withLock {
        val present = dao.rows().mapTo(HashSet()) { it.favorite.copy(id = UNRESOLVED) }
        val new = favorites.map { it.copy(id = UNRESOLVED) }.distinct().filter { it !in present }
        if (new.isNotEmpty()) dao.add(new.map { FavoriteRow(it) }, null)
    }

    /**
     * Brings the stored favorites up to date after every read of the whole library. Never after the
     * first items or with access to only some photos: most favorites would look missing.
     */
    suspend fun keepMatched() {
        library.collect { list ->
            if (list == null) return@collect
            try {
                match(list)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Matching the favorites failed: ${e.javaClass.simpleName}")
            }
        }
    }

    internal suspend fun match(list: MediaList) {
        val version = list.version
        if (!list.complete || !list.full || version == null) return
        writing.withLock {
            withContext(Dispatchers.Default) {
                val saved = dao.rows().map { it.favorite }
                val stored = dao.version()
                val matched = matchFavorites(saved, list.items, holds(stored, list))
                val next = matched.keep + matched.missing
                // Fewer rows: two have become one.
                val changed = next.size != saved.size || !saved.toHashSet().containsAll(next)
                if (changed || version != stored) dao.replace(next, version)
            }
        }
    }
}
