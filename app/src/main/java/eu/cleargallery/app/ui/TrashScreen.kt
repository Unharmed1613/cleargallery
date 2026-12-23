package eu.cleargallery.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.GalleryViewModel
import eu.cleargallery.app.GridModel
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.ui.theme.LocalClearColors

/** What Android still keeps of the deleted items. They can be looked at and restored, nothing else. */
@Composable
fun TrashScreen(model: GalleryViewModel, requests: TrashRequests) {
    val colors = LocalClearColors.current
    val state by model.trash.collectAsStateWithLifecycle()
    val selection = model.selection
    val selecting = selection.isNotEmpty()
    var previewId by rememberSaveable { mutableStateOf<Long?>(null) }
    val grid = state?.grid

    // Also reads it for the first time.
    LaunchedEffect(Unit) { model.libraryChanges.collect { model.loadTrash() } }
    // Items can be gone for good meanwhile, which changes nothing in the library.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.loadTrash() }

    val preview = previewId?.let { id -> grid?.timeline?.items?.find { it.id == id } }
    BackHandler {
        when {
            preview != null -> previewId = null
            selecting -> model.clearSelection()
            else -> model.closeTrash()
        }
    }

    CompositionLocalProvider(LocalThumbnails provides model.thumbnails) {
        if (preview != null) {
            Preview(preview) { previewId = null }
            return@CompositionLocalProvider
        }
        Scaffold(
            containerColor = colors.page,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                if (selecting) {
                    SelectionTopBar(selection.size, onClose = model::clearSelection) { model.selectAll(grid) }
                } else {
                    TopRow {
                        IconButton(onClick = model::closeTrash) { BarIcon(R.drawable.ic_back, R.string.back) }
                        TopTitle(stringResource(R.string.trash))
                    }
                }
            },
            bottomBar = {
                // Always there, unseen without a selection: a bar that appears under a finger would make
                // the grid shorter and move other items under it.
                NavigationBar(containerColor = if (selecting) colors.raised else colors.page) {
                    BarButton(
                        R.drawable.ic_restore,
                        R.string.restore,
                        modifier = if (selecting) Modifier else Modifier.alpha(0f).clearAndSetSemantics {},
                        enabled = selecting,
                    ) { model.restoreSelection(requests) }
                }
            },
            snackbarHost = { MessageHost(model.snackbar) },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Text(
                    stringResource(R.string.trash_note),
                    color = colors.heading,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().background(colors.soft).padding(horizontal = 16.dp, vertical = 12.dp),
                )
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val width = maxWidth.value
                    LaunchedEffect(width) { model.setWidth(width) }
                    val read = state
                    when {
                        read == null -> Loading()
                        read.grid == null -> Empty(R.string.trash_failed)
                        read.grid.timeline.items.isEmpty() -> {
                            LaunchedEffect(Unit) { model.clearSelection() }
                            Empty(R.string.trash_empty)
                        }
                        // Just turned. Else the old grid stays until the new one is there.
                        !read.grid.cut.fits(width, model.perRowNow()) -> Unit
                        else -> TrashGrid(model, read.grid, width, read.daysLeft) { previewId = it.id }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrashGrid(
    model: GalleryViewModel,
    grid: GridModel,
    width: Float,
    daysLeft: Map<Long, Int>,
    onOpen: (MediaItem) -> Unit,
) {
    val position = model.trashPosition
    LaunchedEffect(grid.version) { model.keepSelection(grid.version) }
    Snapshot.withoutReadObservation { position.follow(grid, width) }
    val calendar by model.calendar.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    MediaGrid(
        timeline = grid.timeline,
        columns = grid.cut.columns,
        listState = position.list,
        favorites = emptySet(),
        today = calendar.today,
        zone = grid.zone,
        onOpen = onOpen,
        selection = model.selectionFor(grid.version),
        onSelect = { model.select(it, grid.version) },
        perRow = model::perRowNow,
        onPerRow = model::setPerRow,
        version = grid.version,
        badge = { item ->
            val days = daysLeft[item.id] ?: 0
            TileBadge(
                short = resources.getQuantityString(R.plurals.days_left_short, days, days),
                spoken = resources.getQuantityString(R.plurals.days_left, days, days),
            )
        },
    )
}

/** The still picture of a deleted item. A video is not played from the trash. */
@Composable
private fun Preview(item: MediaItem, onClose: () -> Unit) {
    val description = stringResource(if (item.kind == Kind.VIDEO) R.string.kind_video else R.string.kind_photo)
    SystemBars(visible = true)
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        val bitmap = thumbnail(item, STILL_PX)
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else {
            BarImage(if (item.kind == Kind.VIDEO) R.drawable.ic_video else R.drawable.ic_photo, description)
        }
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopStart).size(48.dp)) {
            BarImage(R.drawable.ic_back, stringResource(R.string.back))
        }
    }
}

/** The message about what has been moved, in the colors of the app. */
@Composable
fun MessageHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    val colors = LocalClearColors.current
    SnackbarHost(state, modifier) {
        Snackbar(it, containerColor = colors.action, contentColor = colors.onAction, actionColor = colors.onAction)
    }
}

/** Offers, once, to let Android delete, move and rename without asking each time. */
@Composable
fun MediaAccessOffer(model: GalleryViewModel) {
    val open by model.mediaOffer.collectAsStateWithLifecycle()
    val offer = open ?: return
    AlertDialog(
        // Turning away from the question leaves the items where they are.
        onDismissRequest = { offer.complete(null) },
        // The title scrolls too: in large letters on a turned phone it alone can fill the dialog.
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.media_offer_title),
                    color = AlertDialogDefaults.titleContentColor,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(bottom = 16.dp).semantics { heading() },
                )
                Text(stringResource(R.string.media_offer_text))
            }
        },
        confirmButton = {
            TextButton(onClick = { offer.complete(true) }) { Text(stringResource(R.string.media_offer_allow)) }
        },
        dismissButton = {
            TextButton(onClick = { offer.complete(false) }) { Text(stringResource(R.string.media_offer_later)) }
        },
    )
}
