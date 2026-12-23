package eu.cleargallery.app.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.snap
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.columnsFor
import eu.cleargallery.app.core.indexAfterChange
import eu.cleargallery.app.data.uri
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.saket.telephoto.subsamplingimage.SubSamplingImage
import me.saket.telephoto.subsamplingimage.SubSamplingImageErrorReporter
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.rememberSubSamplingImageState
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable

private const val TAG = "Viewer"

/** The size of the still picture that stands in for a video or for a photo that is being read. */
internal const val STILL_PX = 1080

/** No side of a photo that has to be decoded as a whole is longer than this. */
private const val MAX_SIDE = 4096

private val BAR = Color(0x99000000)
private val BAR_HEIGHT = 64.dp

/**
 * The pictures of the single view and the page that is open. Held by the ViewModel, so that turning the
 * phone keeps both.
 */
@Stable
class ViewerPosition(items: List<MediaItem>, page: Int) {
    var items by mutableStateOf(items)
        private set
    val pager = PagerState(currentPage = page) { this.items.size }

    val current: MediaItem? get() = items.getOrNull(pager.currentPage)

    /**
     * Takes over [new] with the open picture kept on screen, or its neighbour if it is gone. While [new]
     * is not [complete], a missing picture proves nothing and nothing changes. False if nothing is left.
     */
    suspend fun adopt(new: List<MediaItem>, complete: Boolean): Boolean {
        while (new !== items) {
            // A page must not move under the finger.
            snapshotFlow { pager.isScrollInProgress }.first { !it }
            val old = items
            val current = current?.id ?: return new.isNotEmpty()
            val (page, gone) = withContext(Dispatchers.Default) {
                val ids = new.map { it.id }
                indexAfterChange(old.map { it.id }, ids, current) to (current !in ids)
            }
            // The user went on meanwhile.
            if (pager.isScrollInProgress || this.current?.id != current) continue
            if (gone && !complete) return true
            if (page == null) return false
            // Both at once, so that no other picture shows in between.
            items = new
            pager.requestScrollToPage(page)
        }
        return true
    }
}

/** One picture or video after the other on black, with bars that a tap hides and shows. */
@Composable
fun ViewerScreen(model: GalleryViewModel) {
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
        val columns = columnsFor(maxWidth.value)
        LaunchedEffect(columns) { model.ensureColumns(columns) }

        val position = model.viewer
        if (position == null) {
            Restore(model, grid)
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        } else {
            CompositionLocalProvider(LocalThumbnails provides model.thumbnails) {
                Viewer(model, position, grid)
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
            model.restoreViewer(items, page)
        } else if (grid.complete) {
            model.closeViewer()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Viewer(model: GalleryViewModel, position: ViewerPosition, grid: GridModel?) {
    val latest by rememberUpdatedState(grid)
    LaunchedEffect(position) {
        snapshotFlow { latest }.filterNotNull().collectLatest {
            if (!position.adopt(it.timeline.items, it.complete)) model.closeViewer()
        }
    }
    LaunchedEffect(position) {
        snapshotFlow { position.current }.filterNotNull().collect(model::viewing)
    }

    var bars by rememberSaveable { mutableStateOf(true) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    SystemBars(visible = bars)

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
            when (item.kind) {
                Kind.PHOTO -> PhotoPage(item, away, description, toggle)
                Kind.VIDEO -> VideoPage(item, model.video, bars, between, description, toggle)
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
            }
            val favorites by model.favoriteIds.collectAsStateWithLifecycle()
            val favorite = item.id in favorites
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(BAR)
                    .windowInsetsPadding(safe.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                BarAction(
                    icon = if (favorite) R.drawable.ic_heart else R.drawable.ic_heart_outline,
                    label = R.string.favorite,
                    modifier = Modifier.weight(1f).toggleable(favorite, role = Role.Switch) { on ->
                        // The item as it is now: after a rename an older one no longer finds its mark.
                        position.current?.let { model.setFavorite(listOf(it), on) }
                    },
                )
                BarAction(
                    icon = R.drawable.ic_info,
                    label = R.string.details,
                    modifier = Modifier.weight(1f).clickable(role = Role.Button) { showDetails = true },
                )
            }
        }

        if (showDetails && item != null) {
            val folders by model.folders.collectAsStateWithLifecycle()
            key(item.id, item.modifiedAt) {
                DetailsSheet(item, dateAndTime(item.takenAt), folders?.cardNames?.get(item.volume)) {
                    showDetails = false
                }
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
private fun BarImage(icon: Int, description: String?) {
    Image(painterResource(icon), description, Modifier.size(24.dp), colorFilter = ColorFilter.tint(Color.White))
}

/** Light symbols on the black ground, and the system's bars hidden together with the viewer's. */
@Composable
private fun SystemBars(visible: Boolean) {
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

/** A photo that zooms. Only the part on screen is decoded in full, so that any size fits in memory. */
@Composable
private fun PhotoPage(item: MediaItem, away: Boolean, description: String, onTap: () -> Unit) {
    val zoomable = rememberZoomableState()
    // A page that was left starts over.
    LaunchedEffect(away) { if (away) zoomable.resetZoom(animationSpec = snap()) }

    // A file that was written again is read again.
    key(item.modifiedAt) {
        var inParts by remember { mutableStateOf(true) }
        if (inParts) {
            TiledPhoto(item, zoomable, description, onTap) { inParts = false }
        } else {
            WholePhoto(item, zoomable, description, onTap)
        }
    }
}

@Composable
private fun TiledPhoto(
    item: MediaItem,
    zoomable: ZoomableState,
    description: String,
    onTap: () -> Unit,
    onUnsupported: () -> Unit,
) {
    val thumbnails = LocalThumbnails.current
    // Taken once: another preview would be another source.
    val preview = remember { thumbnails.cached(item)?.asImageBitmap() }
    val source = remember { SubSamplingImageSource.contentUri(item.uri(), preview) }
    val failed by rememberUpdatedState(onUnsupported)
    val errors = remember {
        object : SubSamplingImageErrorReporter {
            override fun onImageLoadingFailed(e: IOException, imageSource: SubSamplingImageSource) {
                Log.w(TAG, "Item ${item.id} cannot be read in parts: ${e.javaClass.simpleName}")
                failed()
            }
        }
    }
    val image = rememberSubSamplingImageState(source, zoomable, errorReporter = errors)

    Box(Modifier.fillMaxSize()) {
        if (preview == null && !image.isImageDisplayed) Still(item)
        SubSamplingImage(
            state = image,
            contentDescription = description,
            modifier = Modifier.fillMaxSize().zoomable(zoomable, onClick = { onTap() }),
        )
    }
}

private class Decoded(val bitmap: Bitmap?)

/** For what cannot be read in parts, such as a GIF, and for broken files. */
@Composable
private fun WholePhoto(
    item: MediaItem,
    zoomable: ZoomableState,
    description: String,
    onTap: () -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val decoded by produceState<Decoded?>(null) {
        value = Decoded(withContext(Dispatchers.IO) { decode(resolver, item) })
    }
    val bitmap = decoded?.bitmap
    if (bitmap != null) {
        LaunchedEffect(bitmap) {
            val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
            zoomable.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(size))
        }
        Box(Modifier.fillMaxSize().zoomable(zoomable, onClick = { onTap() })) {
            Image(bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = ContentScale.Inside)
        }
        return
    }
    Box(
        Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        if (decoded == null) {
            Still(item)
        } else {
            Column(
                Modifier.padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BarImage(R.drawable.ic_photo, null)
                Text(
                    stringResource(R.string.photo_error),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { contentDescription = description },
                )
            }
        }
    }
}

@Composable
private fun Still(item: MediaItem) {
    val bitmap = thumbnail(item, STILL_PX) ?: return
    Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
}

/** The whole picture, at most [MAX_SIDE] long. Null if the file is broken, gone or too much. */
private fun decode(resolver: ContentResolver, item: MediaItem): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, item.uri())) { decoder, info, _ ->
        val side = maxOf(info.size.width, info.size.height)
        if (side > MAX_SIDE) decoder.setTargetSampleSize((side + MAX_SIDE - 1) / MAX_SIDE)
    }
} catch (e: Exception) {
    Log.w(TAG, "Item ${item.id} cannot be decoded: ${e.javaClass.simpleName}")
    null
} catch (e: OutOfMemoryError) {
    Log.w(TAG, "Item ${item.id} is too large to decode")
    null
}
