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
import eu.cleargallery.app.core.lookUp
import eu.cleargallery.app.core.matchFavorites
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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

    val ids: Flow<Set<Long>> = marked.map { it.ids }.distinctUntilChanged()

    suspend fun set(items: List<MediaItem>, on: Boolean): Unit = writing.withLock {
        withContext(Dispatchers.Default) {
            val rows = dao.rows()
            val list = library.value
            val find = lookUp(rows.map { it.favorite }, items, holds(dao.version(), list))
            if (on) {
                val present = rows.mapNotNullTo(HashSet()) { find(it.favorite)?.id }
                val new = items.distinctBy { it.id }.filterNot { it.id in present }
                    .map { FavoriteRow(Favorite(it.id, it.volume, it.relativePath, it.name, it.size)) }
                // Without older favorites the numbers in the table are those of this list.
                if (new.isNotEmpty()) dao.add(new, list?.version.takeIf { rows.isEmpty() })
            } else {
                val gone = rows.filter { find(it.favorite) != null }
                if (gone.isNotEmpty()) dao.delete(gone)
            }
        }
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
                Log.w(TAG, "Matching the favorites failed", e)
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
                if (version != stored || !saved.toHashSet().containsAll(next)) dao.replace(next, version)
            }
        }
    }
}
