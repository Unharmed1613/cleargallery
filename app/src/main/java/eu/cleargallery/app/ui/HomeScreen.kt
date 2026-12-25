package eu.cleargallery.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.GalleryViewModel
import eu.cleargallery.app.GridModel
import eu.cleargallery.app.R
import eu.cleargallery.app.Source
import eu.cleargallery.app.Tab
import eu.cleargallery.app.backup.BackupActivity
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.PER_ROW
import eu.cleargallery.app.core.folderName
import eu.cleargallery.app.ui.theme.LocalClearColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SOURCE_CODE = "https://github.com/Unharmed1613/cleargallery"

private val Tab.title get() = when (this) {
    Tab.TIMELINE -> R.string.tab_timeline
    Tab.FOLDERS -> R.string.tab_folders
    Tab.FAVORITES -> R.string.tab_favorites
}

private val Tab.icon get() = when (this) {
    Tab.TIMELINE -> R.drawable.ic_photo
    Tab.FOLDERS -> R.drawable.ic_folder
    Tab.FAVORITES -> R.drawable.ic_heart
}

/** Everything behind the permission: the areas of the bottom bar with the bar above them. */
@Composable
fun HomeScreen(model: GalleryViewModel, access: Access, trash: TrashRequests) {
    val trashOpen by model.trashOpen.collectAsStateWithLifecycle()
    if (trashOpen) {
        TrashScreen(model, trash)
        return
    }
    val colors = LocalClearColors.current
    val tab by model.tab.collectAsStateWithLifecycle()
    val folder by model.folder.collectAsStateWithLifecycle()
    val openFolder = folder.takeIf { tab == Tab.FOLDERS }
    val hidden by model.hidden.collectAsStateWithLifecycle()
    val perRow by model.perRow.collectAsStateWithLifecycle()

    BackHandler(enabled = openFolder != null || tab != Tab.TIMELINE) {
        if (openFolder != null) model.closeFolder() else model.selectTab(Tab.TIMELINE)
    }

    val selection = model.selection
    val selecting = selection.isNotEmpty()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val noPage = stringResource(R.string.no_settings_page)
    // Declared after the one above, so that back ends the selection first.
    BackHandler(enabled = selecting) { model.clearSelection() }

    Scaffold(
        containerColor = colors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            if (selecting) {
                SelectionTopBar(selection.size, onClose = model::clearSelection) { model.selectAll(model.shownGrid()) }
            } else {
                val title = if (openFolder == null) stringResource(tab.title) else openFolderTitle(model, openFolder)
                TopBar(
                    title,
                    onBack = if (openFolder == null) null else model::closeFolder,
                    // Unknown, and so not offered, until the setting is read.
                    folderHidden = openFolder?.let { open ->
                        hidden?.contains(FolderKey(open.volume, open.relativePath))
                    },
                    onFolderHidden = { on -> openFolder?.let { model.setHidden(it, on) } },
                    perRow = perRow,
                    onPerRow = model::setPerRow,
                    onTrash = model::openTrash,
                    onMediaAccess = {
                        scope.launch {
                            if (!trash.openMediaAccessSettings()) {
                                Toast.makeText(context, noPage, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                )
            }
        },
        bottomBar = { if (selecting) ActionBar(model, trash) else BottomBar(tab, model::selectTab) },
        snackbarHost = { MessageHost(model.snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (access == Access.PARTIAL) PartialBanner()
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val width = maxWidth.value
                LaunchedEffect(width) { model.setWidth(width) }

                CompositionLocalProvider(LocalThumbnails provides model.thumbnails) {
                    when {
                        openFolder != null -> FolderGrid(model, openFolder, width)
                        tab == Tab.FOLDERS -> Folders(model)
                        tab == Tab.FAVORITES -> FavoritesGrid(model, width)
                        else -> TimelineGrid(model, width)
                    }
                }
            }
        }
    }
}

@Composable
private fun openFolderTitle(model: GalleryViewModel, folder: Source.InFolder): String {
    val list by model.folders.collectAsStateWithLifecycle()
    // Until the folders are read, the card is not known either.
    val cards = list?.cardNames ?: return folderName(folder.relativePath).orEmpty()
    return folderTitle(folder.relativePath, cards[folder.volume]).name
}

@Composable
private fun TimelineGrid(model: GalleryViewModel, width: Float) {
    val grid by model.timeline.collectAsStateWithLifecycle()
    val empty = if (grid?.allHidden == true) R.string.timeline_all_hidden else R.string.timeline_empty
    Grid(model, grid, width, model.timelinePosition, empty)
}

@Composable
private fun FolderGrid(model: GalleryViewModel, folder: Source.InFolder, width: Float) {
    val grid by model.folderTimeline.collectAsStateWithLifecycle()
    // Until the folder that was just opened is ready, the one before is still there.
    Grid(model, grid?.takeIf { it.source == folder }, width, model.folderPosition, R.string.folder_empty)
}

@Composable
private fun FavoritesGrid(model: GalleryViewModel, width: Float) {
    val grid by model.favoriteTimeline.collectAsStateWithLifecycle()
    Grid(model, grid, width, model.favoritesPosition, R.string.favorites_empty)
}

@Composable
private fun Grid(
    model: GalleryViewModel,
    grid: GridModel?,
    width: Float,
    position: GridPosition,
    emptyText: Int,
) {
    val calendar by model.calendar.collectAsStateWithLifecycle()
    val favorites by model.favoriteIds.collectAsStateWithLifecycle()
    val failed by model.failed.collectAsStateWithLifecycle()
    when {
        failed && (grid == null || grid.timeline.items.isEmpty() && !grid.complete) -> Failed(model::readAgain)
        grid == null || grid.timeline.items.isEmpty() && !grid.complete -> Loading()
        grid.timeline.items.isEmpty() -> {
            // No grid is left to drop what has vanished from the selection.
            LaunchedEffect(Unit) { model.clearSelection() }
            Empty(emptyText)
        }
        // Just turned, the timeline is still cut for the old width. Laid out, it could end up
        // shorter than the place the list is at, and that place would be lost. In another size of the
        // tiles, or in a width with as many columns, the old grid stays until the new one is there.
        !grid.cut.fits(width, model.perRowNow()) -> Unit
        else -> {
            LaunchedEffect(grid.version) { model.keepSelection(grid.version) }
            Snapshot.withoutReadObservation { position.follow(grid, width) }
            // The app counts as started once the first rows are laid out, with pictures or placeholders.
            ReportDrawnWhen { position.list.layoutInfo.totalItemsCount > 0 }
            model.reveal?.let { item ->
                LaunchedEffect(item, grid) {
                    position.reveal(grid, item)
                    model.revealed()
                }
            }
            MediaGrid(
                timeline = grid.timeline,
                columns = grid.cut.columns,
                listState = position.list,
                favorites = favorites,
                today = calendar.today,
                zone = grid.zone,
                onOpen = { model.openViewer(grid, it) },
                selection = model.selectionFor(grid.version),
                onSelect = { model.select(it, grid.version) },
                perRow = model::perRowNow,
                onPerRow = model::setPerRow,
                version = grid.version,
                complete = grid.complete,
            )
        }
    }
}

@Composable
private fun Folders(model: GalleryViewModel) {
    val list by model.folders.collectAsStateWithLifecycle()
    val folders = list?.folders
    val failed by model.failed.collectAsStateWithLifecycle()
    val hidden by model.hidden.collectAsStateWithLifecycle()
    when {
        failed && (folders == null || folders.isEmpty() && list?.complete == false) -> Failed(model::readAgain)
        folders == null || folders.isEmpty() && list?.complete == false -> Loading()
        folders.isEmpty() -> Empty(R.string.folders_empty)
        else -> FoldersScreen(folders, model.foldersState, list?.cardNames.orEmpty(), hidden.orEmpty()) {
            model.openFolder(Source.InFolder(it.volume, it.relativePath))
        }
    }
}

@Composable
internal fun Loading() {
    val label = stringResource(R.string.loading)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            color = LocalClearColors.current.mark,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

/** Stands in for an area while nothing of the library could be read. */
@Composable
private fun Failed(onRetry: () -> Unit) {
    val colors = LocalClearColors.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.library_failed),
                color = colors.body,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.try_again), color = colors.mark)
            }
        }
    }
}

@Composable
internal fun Empty(text: Int) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            stringResource(text),
            color = LocalClearColors.current.body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            // In large letters on a turned phone there can be less height than the sentence needs.
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        )
    }
}

@Composable
private fun TopBar(
    title: String,
    onBack: (() -> Unit)?,
    /** Whether the open folder is hidden, null if there is none. */
    folderHidden: Boolean?,
    onFolderHidden: (Boolean) -> Unit,
    /** The size of the tiles, null until it is read. */
    perRow: Int?,
    onPerRow: (Int) -> Unit,
    onTrash: () -> Unit,
    onMediaAccess: () -> Unit,
) {
    val context = LocalContext.current
    var menu by rememberSaveable { mutableStateOf(false) }
    var sizes by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    var licenses by rememberSaveable { mutableStateOf(false) }
    TopRow {
        if (onBack != null) {
            IconButton(onClick = onBack) { BarIcon(R.drawable.ic_back, R.string.back) }
        }
        TopTitle(title)
        Box {
            IconButton(onClick = { menu = true }) { BarIcon(R.drawable.ic_more, R.string.menu) }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                if (folderHidden != null) {
                    val label = if (folderHidden) R.string.show_in_timeline else R.string.hide_from_timeline
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        onClick = {
                            menu = false
                            onFolderHidden(!folderHidden)
                        },
                    )
                }
                if (perRow != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.per_row)) },
                        onClick = {
                            menu = false
                            sizes = true
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.trash)) },
                    onClick = {
                        menu = false
                        onTrash()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.backup)) },
                    onClick = {
                        menu = false
                        context.startActivity(Intent(context, BackupActivity::class.java))
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.about)) },
                    onClick = {
                        menu = false
                        about = true
                    },
                )
            }
        }
    }
    if (sizes && perRow != null) {
        PerRowDialog(perRow, onDismiss = { sizes = false }) {
            sizes = false
            onPerRow(it)
        }
    }
    if (about) AboutDialog(onDismiss = { about = false }, onMediaAccess, onLicenses = { licenses = true })
    if (licenses) LicensesDialog(onDismiss = { licenses = false })
}

/** The size of the tiles to choose from, for everyone who cannot or does not want to use two fingers. */
@Composable
private fun PerRowDialog(perRow: Int, onDismiss: () -> Unit, onChoose: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.per_row)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                for (count in PER_ROW) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(count == perRow, role = Role.RadioButton) { onChoose(count) }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // The row takes the tap and says whether it is chosen.
                        RadioButton(selected = count == perRow, onClick = null)
                        Text(count.toString(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** The row at the top of a screen, below the system's bar. */
@Composable
internal fun TopRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(LocalClearColors.current.page)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
internal fun RowScope.TopTitle(title: String) {
    Text(
        title,
        color = LocalClearColors.current.heading,
        style = MaterialTheme.typography.titleLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).padding(start = 12.dp, end = 12.dp).semantics { heading() },
    )
}

/** Stands in place of the top bar while items are selected. */
@Composable
internal fun SelectionTopBar(count: Int, onClose: () -> Unit, onSelectAll: () -> Unit) {
    TopRow {
        IconButton(onClick = onClose) { BarIcon(R.drawable.ic_close, R.string.close) }
        TopTitle(pluralStringResource(R.plurals.items, count, count))
        IconButton(onClick = onSelectAll) { BarIcon(R.drawable.ic_select_all, R.string.select_all) }
    }
}

/** What can be done with the selected items. */
@Composable
private fun ActionBar(model: GalleryViewModel, trash: TrashRequests) {
    val colors = LocalClearColors.current
    val context = LocalContext.current
    val favorites by model.favoriteIds.collectAsStateWithLifecycle()
    val selection = model.selection
    val marked = remember(selection, favorites) { selection.all { it in favorites } }
    NavigationBar(containerColor = colors.raised) {
        BarButton(R.drawable.ic_share, R.string.share) {
            if (!context.tooManyToShare(selection.size)) model.withSelection(context::share)
        }
        BarButton(if (marked) R.drawable.ic_heart else R.drawable.ic_heart_outline, R.string.favorite) {
            model.toggleFavorite()
        }
        BarButton(R.drawable.ic_album, R.string.to_album) { model.chooseAlbum() }
        BarButton(R.drawable.ic_delete, R.string.delete) { model.deleteSelection(trash) }
    }
}

@Composable
internal fun RowScope.BarButton(
    icon: Int,
    label: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalClearColors.current
    NavigationBarItem(
        selected = false,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        icon = {
            Image(
                painterResource(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.heading),
                modifier = Modifier.size(24.dp),
            )
        },
        label = { BarLabel(label) },
        colors = NavigationBarItemDefaults.colors(unselectedTextColor = colors.body),
    )
}

/** One line: in large letters a word can be wider than its part of the bar, and becomes smaller then. */
@Composable
private fun BarLabel(label: Int) {
    val size = LocalTextStyle.current.fontSize
    Text(
        stringResource(label),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = size, stepSize = 0.5.sp),
    )
}

@Composable
internal fun BarIcon(icon: Int, label: Int) {
    Image(
        painterResource(icon),
        contentDescription = stringResource(label),
        colorFilter = ColorFilter.tint(LocalClearColors.current.heading),
        modifier = Modifier.size(24.dp),
    )
}

@Composable
private fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val colors = LocalClearColors.current
    NavigationBar(containerColor = colors.raised) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = {
                    Image(
                        painterResource(tab.icon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(if (tab == selected) colors.heading else colors.body),
                        modifier = Modifier.size(24.dp),
                    )
                },
                label = { BarLabel(tab.title) },
                colors = NavigationBarItemDefaults.colors(
                    selectedTextColor = colors.heading,
                    unselectedTextColor = colors.body,
                    indicatorColor = colors.tint,
                ),
            )
        }
    }
}

/** Shown while the user has shared only some photos, or only photos or videos. */
@Composable
private fun PartialBanner() {
    val colors = LocalClearColors.current
    val activity = checkNotNull(LocalActivity.current)
    var rationaleBefore by rememberSaveable { mutableStateOf(false) }
    var askedAt by rememberSaveable { mutableLongStateOf(0L) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.isEmpty() || mediaAccess(activity) != Access.PARTIAL) return@rememberLauncherForActivityResult
        val elapsed = SystemClock.elapsedRealtime() - askedAt
        // Without a dialog this tap would otherwise do nothing.
        if (isDialogBlocked(rationaleBefore, activity.showsRationale(), elapsed)) activity.openAppSettings()
    }
    Column(
        Modifier.fillMaxWidth().background(colors.soft).padding(start = 16.dp, end = 8.dp, top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.partial_text), color = colors.heading, style = MaterialTheme.typography.bodyMedium)
        TextButton(
            onClick = {
                rationaleBefore = activity.showsRationale()
                askedAt = SystemClock.elapsedRealtime()
                request.launch(accessPermissions())
            },
            modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.partial_more), color = colors.mark)
        }
    }
}

@Composable
private fun AboutDialog(onDismiss: () -> Unit, onMediaAccess: () -> Unit, onLicenses: () -> Unit) {
    val context = LocalContext.current
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    val noBrowser = stringResource(R.string.no_browser)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.about_text, version))
                TextButton(
                    onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, SOURCE_CODE.toUri()))
                        } catch (e: ActivityNotFoundException) {
                            Toast.makeText(context, noBrowser, Toast.LENGTH_LONG).show()
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.source_code))
                }
                TextButton(onClick = onLicenses, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.licenses))
                }
                // Android 11 has no such access.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    TextButton(onClick = onMediaAccess, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.media_access))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** The paragraphs of [text]. Git may have given the file either kind of line ending. */
internal fun licenseParagraphs(text: String): List<String> = text.replace("\r\n", "\n").trim().split("\n\n")

/** The libraries in the app with the texts of their licenses, from a file of its own. */
@Composable
private fun LicensesDialog(onDismiss: () -> Unit) {
    val resources = LocalResources.current
    val paragraphs by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            licenseParagraphs(resources.openRawResource(R.raw.licenses).bufferedReader().use { it.readText() })
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.licenses)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(paragraphs) { paragraph ->
                    val title = paragraph.removePrefix("# ")
                    if (title == paragraph) {
                        Text(paragraph)
                    } else {
                        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
