package eu.cleargallery.app.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.GalleryViewModel
import eu.cleargallery.app.GridModel
import eu.cleargallery.app.R
import eu.cleargallery.app.Tab
import eu.cleargallery.app.core.ItemKey
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.indexAfterChange
import eu.cleargallery.app.core.key as itemKey
import eu.cleargallery.app.core.pagesStillThere
import eu.cleargallery.app.data.MediaList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

/** The size of the still picture that stands in for a video or for a photo that is being read. */
internal const val STILL_PX = 1080

/** How long a picture that took the place of one that is gone is safe from the rest of a double tap. */
private const val DOUBLE_TAP_MS = 500L

internal val BAR = Color(0x99000000)
internal val BAR_HEIGHT = 64.dp

/**
 * The pictures of the single view and the page that is open. Held by the ViewModel, so that turning the
 * phone keeps both. [complete] is false if the list it is opened from was still being read.
 */
@Stable
class ViewerPosition(
    items: List<MediaItem>,
    page: Int,
    version: String?,
    complete: Boolean = true,
    private val clock: () -> Long = SystemClock::uptimeMillis,
) {
    // By reference: an equal list from a newer read has to be taken over as well, or [adopt] never ends.
    var items by mutableStateOf(items, referentialEqualityPolicy())
        private set

    /** The library version [items] were read under. It changes only together with them. */
    var version = version
        private set

    // A read during a change of the version has none, which must not make the one before forgotten.
    private var lastKnown = version
    val pager = PagerState(currentPage = page) { this.items.size }

    val current: MediaItem? get() = items.getOrNull(pager.currentPage)

    /** What belongs to the view if it was opened from the favorites, see [follow]. */
    private val members = items.mapTo(HashSet()) { it.itemKey }

    /** Whether [members] holds all favorites there were. */
    var isWhole = complete
        private set

    /** What was moved to the trash from here on. That it is missing is certain, whatever has been read. */
    private val deleted = HashSet<ItemKey>()

    /** Tells that [items] have been moved to the trash. Call it before a list without them arrives. */
    fun onDeleted(items: List<MediaItem>) {
        items.mapTo(deleted) { it.itemKey }
    }

    /** The picture that took the place of one that is gone, and when. */
    private var broughtUp: Pair<ItemKey, Long>? = null

    /**
     * Whether the open picture has only just taken the place of one that is gone. A tap on Delete, or
     * one that moves it away, is then still meant for the one before: nobody reacts to a new picture that fast.
     */
    fun isTooSoonToDelete(): Boolean =
        broughtUp?.let { (key, at) -> key == current?.itemKey && clock() - at < DOUBLE_TAP_MS } ?: false

    /**
     * Keeps the pictures the view was opened with for as long as they are in [library], also those that
     * are no longer favorites: a second tap on the heart has to reach the same picture. If the view was
     * opened before all was read, the first complete [favorites] are added. False as [adopt].
     */
    suspend fun follow(library: MediaList, favorites: GridModel? = null): Boolean {
        // Which files these numbers stand for is not known. The next read tells.
        val newVersion = library.version ?: return true
        if (newVersion != version) return false
        if (!isWhole && favorites != null && favorites.complete && favorites.version == version) {
            favorites.timeline.items.mapTo(members) { it.itemKey }
            isWhole = true
        }
        val belonging = members.toSet()
        val shown = items
        val gone = deleted.toSet()
        val pages = withContext(Dispatchers.Default) {
            pagesStillThere(belonging, shown, library.items, library.complete, gone)
        }
        return adopt(pages, complete = true, newVersion)
    }

    /**
     * Takes over [new] with the open picture kept on screen, or its neighbour if it is gone. While [new]
     * is not [complete], a missing picture proves nothing and nothing changes. False if nothing is left,
     * or if [new] is of another library version, where the same number can be another picture.
     */
    suspend fun adopt(new: List<MediaItem>, complete: Boolean, newVersion: String?): Boolean {
        while (new !== items) {
            if (lastKnown != null && newVersion != null && lastKnown != newVersion) return false
            // A page must not move under the finger.
            snapshotFlow { pager.isScrollInProgress }.first { !it }
            val old = items
            val currentKey = this.current?.itemKey ?: return new.isNotEmpty()
            val current = currentKey.id
            val (page, gone) = withContext(Dispatchers.Default) {
                val ids = new.map { it.id }
                indexAfterChange(old.map { it.id }, ids, current) to (current !in ids)
            }
            // The user went on meanwhile.
            if (pager.isScrollInProgress || this.current?.id != current) continue
            if (gone && !complete && currentKey !in deleted) return true
            if (page == null) return false
            // Both at once, so that no other picture shows in between.
            items = new
            version = newVersion
            if (newVersion != null) lastKnown = newVersion
            pager.requestScrollToPage(page)
            // Whoever removed it: a read can show it gone before the deletion here is confirmed.
            if (gone) broughtUp = new[page].itemKey to clock()
        }
        return true
    }
}

/** One picture or video after the other on black, with bars that a tap hides and shows. */
@Composable
fun ViewerScreen(model: GalleryViewModel, trash: TrashRequests, changes: ChangeAccess) {
    val tab by model.tab.collectAsStateWithLifecycle()
    val folder by model.folder.collectAsStateWithLifecycle()
    val source = when (tab) {
        Tab.TIMELINE -> model.timeline
        Tab.FOLDERS -> model.folderTimeline
        Tab.FAVORITES -> model.favoriteTimeline
    }
    val latest by source.collectAsStateWithLifecycle()
    val grid = latest?.takeIf { tab != Tab.FOLDERS || it.source == folder }

    BackHandler { model.closeViewer() }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        // After the process was ended, no grid has said how to cut the timeline.
        val width = maxWidth.value
        LaunchedEffect(width) { model.ensureWidth(width) }

        val position = model.viewer
        if (position == null) {
            Restore(model, grid)
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        } else {
            CompositionLocalProvider(LocalThumbnails provides model.thumbnails) {
                Viewer(model, position, grid, trash, changes, favorites = tab == Tab.FAVORITES)
            }
        }
    }
}

/** Finds the picture that was open before the process was ended. Never opens another one. */
@Composable
private fun Restore(model: GalleryViewModel, grid: GridModel?) {
    LaunchedEffect(grid) {
        if (grid == null) return@LaunchedEffect
        val items = grid.timeline.items
        val wasViewed = model.viewedBefore()
        val page = withContext(Dispatchers.Default) { items.indexOfFirst(wasViewed) }
        if (page >= 0) {
            model.restoreViewer(grid, page)
        } else if (grid.complete) {
            model.closeViewer()
        }
    }
    // The area behind offers to try again.
    val failed by model.failed.collectAsStateWithLifecycle()
    LaunchedEffect(failed) { if (failed) model.closeViewer() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Viewer(
    model: GalleryViewModel,
    position: ViewerPosition,
    grid: GridModel?,
    trash: TrashRequests,
    changes: ChangeAccess,
    favorites: Boolean,
) {
    val latest by rememberUpdatedState(grid)
    LaunchedEffect(position, favorites) {
        if (favorites) {
            // Not the grid: what is unmarked here leaves it at once.
            val marked = if (position.isWhole) flowOf(null) else snapshotFlow { latest }
            combine(model.library, marked) { library, all -> library to all }.collectLatest { (library, all) ->
                if (!position.follow(library, all)) model.closeViewer()
            }
        } else {
            snapshotFlow { latest }.filterNotNull().collectLatest {
                if (!position.adopt(it.timeline.items, it.complete, it.version)) model.closeViewer()
            }
        }
    }
    LaunchedEffect(position) {
        snapshotFlow { position.current }.filterNotNull().collect(model::viewing)
    }

    var bars by rememberSaveable { mutableStateOf(true) }
    // The item whose details are open. The sheet never goes over to another one.
    var detailsOf by rememberSaveable { mutableStateOf<Long?>(null) }
    val openId = position.current?.id
    LaunchedEffect(openId) { if (openId != detailsOf) detailsOf = null }
    // The item that is being renamed and the library version it was shown under.
    var renameOf by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameUnder by rememberSaveable { mutableStateOf<String?>(null) }
    // Another picture or another library version closes the dialog for good.
    LaunchedEffect(openId, position.version) {
        if (openId != renameOf || position.version != renameUnder) renameOf = null
    }
    SystemBars(visible = bars)

    val context = LocalContext.current
    val activity = LocalActivity.current
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        // Turning the phone also stops the activity; the video goes on then.
        if (activity?.isChangingConfigurations != true) model.video.pause()
    }

    val calendar by model.calendar.collectAsStateWithLifecycle()
    val dateAndTime = rememberDateAndTime(calendar.zone)
    val photo = stringResource(R.string.kind_photo)
    val video = stringResource(R.string.kind_video)
    // The bars keep their room also while the system hides its own, so nothing jumps.
    val safe = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val between = safe.add(WindowInsets(top = BAR_HEIGHT, bottom = BAR_HEIGHT))

    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = position.pager,
            modifier = Modifier.fillMaxSize(),
            key = { position.items[it].id },
        ) { page ->
            val item = position.items.getOrNull(page) ?: return@HorizontalPager
            val away by remember(item.id) {
                derivedStateOf { position.items.getOrNull(position.pager.settledPage)?.id != item.id }
            }
            val description = "${if (item.kind == Kind.VIDEO) video else photo}, ${dateAndTime(item.takenAt)}"
            val toggle = { bars = !bars }
            val media = remember(item) { item.page() }
            when (item.kind) {
                Kind.PHOTO -> PhotoPage(media, away, description, toggle)
                Kind.VIDEO -> VideoPage(media, model.video, bars, between, description, toggle)
            }
        }

        val item = position.current
        if (bars && item != null) {
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(BAR)
                    .windowInsetsPadding(safe.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .heightIn(min = BAR_HEIGHT)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = model::closeViewer) {
                    BarImage(R.drawable.ic_back, stringResource(R.string.back))
                }
                Text(
                    dateAndTime(item.takenAt),
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 8.dp, end = 12.dp),
                )
                val useAs: () -> Unit = {
                    position.current?.let { open ->
                        model.withItem(open, position.version) { if (it.kind == Kind.PHOTO) context.useAs(it) }
                    }
                }
                OverflowMenu(
                    onRename = {
                        model.video.pause()
                        renameUnder = position.version
                        renameOf = position.current?.id
                    },
                    onToAlbum = {
                        model.video.pause()
                        position.current?.let { model.chooseAlbum(it, position.version) }
                    },
                    onUseAs = useAs.takeIf { item.kind == Kind.PHOTO },
                )
            }
            val marked by model.favoriteIds.collectAsStateWithLifecycle()
            val favorite = item.id in marked
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(BAR)
                    .windowInsetsPadding(safe.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                BarAction(
                    icon = R.drawable.ic_share,
                    label = R.string.share,
                    modifier = Modifier.weight(1f).clickable(role = Role.Button) {
                        model.video.pause()
                        position.current?.let { open ->
                            val version = position.version
                            model.withItem(open, version) { model.shares.open(listOf(it), version) }
                        }
                    },
                )
                BarAction(
                    icon = if (favorite) R.drawable.ic_heart else R.drawable.ic_heart_outline,
                    label = R.string.favorite,
                    modifier = Modifier.weight(1f).toggleable(favorite, role = Role.Switch) { on ->
                        // The item as it is now: after a rename an older one no longer finds its mark.
                        position.current?.let { model.setFavorite(it, position.version, on) }
                    },
                )
                BarAction(
                    icon = R.drawable.ic_info,
                    label = R.string.details,
                    modifier = Modifier.weight(1f).clickable(role = Role.Button) { detailsOf = item.id },
                )
                BarAction(
                    icon = R.drawable.ic_delete,
                    label = R.string.delete,
                    modifier = Modifier.weight(1f).clickable(role = Role.Button) {
                        model.video.pause()
                        position.current?.let { model.delete(it, position.version, trash) }
                    },
                )
            }
        }

        // A video has its controls at the bottom, so the message goes to the top there.
        val atTop = item?.kind == Kind.VIDEO
        MessageHost(
            model.snackbar,
            Modifier
                .align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
                .windowInsetsPadding(between),
        )

        if (item != null && item.id == renameOf && position.version == renameUnder) {
            RenameDialog(
                item,
                problemWith = { model.problemWithName(item, it) },
                onDismiss = { renameOf = null },
            ) { base ->
                renameOf = null
                model.rename(item, base, renameUnder, changes)
            }
        }

        if (item != null && item.id == detailsOf) {
            val folders by model.folders.collectAsStateWithLifecycle()
            key(item.id, item.modifiedAt) {
                DetailsSheet(item, dateAndTime(item.takenAt), folders?.cardNames?.get(item.volume)) {
                    detailsOf = null
                }
            }
        }
    }
}

/** What is needed less often than the actions in the bottom bar. [onUseAs] is null for a video. */
@Composable
private fun OverflowMenu(onRename: () -> Unit, onToAlbum: () -> Unit, onUseAs: (() -> Unit)?) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { BarImage(R.drawable.ic_more, stringResource(R.string.menu)) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rename)) },
                onClick = {
                    open = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.to_album)) },
                onClick = {
                    open = false
                    onToAlbum()
                },
            )
            if (onUseAs != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.use_as)) },
                    onClick = {
                        open = false
                        onUseAs()
                    },
                )
            }
        }
    }
}

@Composable
private fun BarAction(icon: Int, label: Int, modifier: Modifier) {
    Column(
        modifier.heightIn(min = BAR_HEIGHT).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        BarImage(icon, null)
        Text(stringResource(label), color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun BarImage(icon: Int, description: String?) {
    Image(painterResource(icon), description, Modifier.size(24.dp), colorFilter = ColorFilter.tint(Color.White))
}

/** Light symbols on the black ground, and the system's bars hidden together with the viewer's. */
@Composable
internal fun SystemBars(visible: Boolean) {
    val view = LocalView.current
    val window = LocalActivity.current?.window ?: return
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    DisposableEffect(controller) {
        val lightStatus = controller.isAppearanceLightStatusBars
        val lightNavigation = controller.isAppearanceLightNavigationBars
        val contrast = window.isNavigationBarContrastEnforced
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        window.isNavigationBarContrastEnforced = false
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller.isAppearanceLightStatusBars = lightStatus
            controller.isAppearanceLightNavigationBars = lightNavigation
            window.isNavigationBarContrastEnforced = contrast
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    LaunchedEffect(controller, visible) {
        val bars = WindowInsetsCompat.Type.systemBars()
        if (visible) controller.show(bars) else controller.hide(bars)
    }
}
