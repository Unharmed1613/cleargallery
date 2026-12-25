package eu.cleargallery.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.GalleryViewModel
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Folder
import eu.cleargallery.app.core.MoveLimit
import eu.cleargallery.app.core.Placement
import eu.cleargallery.app.core.key
import eu.cleargallery.app.core.nameProblem
import eu.cleargallery.app.ui.theme.LocalClearColors

private val PICTURE = 48.dp

private val Placement.label get() = when (this) {
    Placement.MOVE -> R.string.move
    Placement.COPY -> R.string.copy
}

private val MoveLimit.reason get() = when (this) {
    MoveLimit.OTHER_APP -> R.string.move_other_app
    MoveLimit.SEVERAL_VOLUMES -> R.string.move_several_volumes
}

/** Asks which album the chosen items are to go to, for as long as the model has any chosen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumSheet(model: GalleryViewModel, access: ChangeAccess) {
    val open by model.albums.choice.collectAsStateWithLifecycle()
    val sharing by model.shares.choice.collectAsStateWithLifecycle()
    // What this sheet shows is worked out off the main thread, so it goes later than the share sheet comes.
    val choice = open.takeIf { sharing == null } ?: return
    val hidden by model.hidden.collectAsStateWithLifecycle()
    val colors = LocalClearColors.current
    var wanted by rememberSaveable { mutableStateOf(Placement.MOVE) }
    val placement = if (choice.limit == null) wanted else Placement.COPY
    var naming by rememberSaveable { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = model.albums::close,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = colors.raised,
    ) {
        CompositionLocalProvider(LocalThumbnails provides model.thumbnails) {
            // One list for all of it: in large letters on a turned phone the top alone can fill the sheet.
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    Text(
                        stringResource(R.string.to_album),
                        color = colors.heading,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(horizontal = 24.dp).semantics { heading() },
                    )
                }
                item { PlacementRow(placement, mayMove = choice.limit == null) { wanted = it } }
                choice.limit?.let { limit ->
                    item {
                        Text(
                            stringResource(limit.reason),
                            color = colors.body,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                }
                item { NewAlbumRow { naming = true } }
                items(choice.targetsFor(placement), key = { "${it.volume}:${it.relativePath}" }) { folder ->
                    FolderRow(folder, choice.cardNames[folder.volume], folder.key in hidden.orEmpty()) {
                        model.albums.placeIn(folder.key, placement, access)
                    }
                }
            }
        }
    }
    if (naming) {
        NewAlbumDialog(onDismiss = { naming = false }) { name ->
            model.albums.placeInNewAlbum(name, placement, access)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlacementRow(selected: Placement, mayMove: Boolean, onSelect: (Placement) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
        Placement.entries.forEachIndexed { index, placement ->
            SegmentedButton(
                selected = placement == selected,
                onClick = { onSelect(placement) },
                shape = SegmentedButtonDefaults.itemShape(index, Placement.entries.size),
                enabled = placement == Placement.COPY || mayMove,
                colors = segmentColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(placement.label)) }
        }
    }
}

/** How the parts of a choice look in a sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun segmentColors(): SegmentedButtonColors {
    val colors = LocalClearColors.current
    return SegmentedButtonDefaults.colors(
        activeContainerColor = colors.tint,
        activeContentColor = colors.heading,
        activeBorderColor = colors.mark,
        inactiveContainerColor = colors.raised,
        inactiveContentColor = colors.body,
        inactiveBorderColor = colors.mark,
        // Only what is not chosen can be blocked.
        disabledInactiveContainerColor = colors.raised,
        disabledInactiveContentColor = colors.body.copy(alpha = 0.6f),
        disabledInactiveBorderColor = colors.mark.copy(alpha = 0.4f),
    )
}

@Composable
private fun NewAlbumRow(onClick: () -> Unit) {
    val colors = LocalClearColors.current
    SheetRow(onClick, picture = { RowIcon(R.drawable.ic_album) }) {
        Text(stringResource(R.string.new_album), color = colors.heading, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun FolderRow(folder: Folder, card: String?, hidden: Boolean, onClick: () -> Unit) {
    val colors = LocalClearColors.current
    val title = folderTitle(folder.relativePath, card)
    val bitmap = thumbnail(folder.items.first(), with(LocalDensity.current) { PICTURE.roundToPx() })
    SheetRow(
        onClick,
        picture = {
            if (bitmap != null) {
                Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                RowIcon(R.drawable.ic_folder)
            }
        },
    ) {
        Text(
            title.name,
            color = colors.heading,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val count = pluralStringResource(R.plurals.items, folder.items.size, folder.items.size)
        // What goes to a hidden folder leaves the timeline.
        val note = if (hidden) stringResource(R.string.folder_hidden) else null
        Text(
            listOfNotNull(count, title.card, note).joinToString(" · "),
            color = colors.body,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SheetRow(onClick: () -> Unit, picture: @Composable () -> Unit, words: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(PICTURE).clip(RoundedCornerShape(8.dp)).background(LocalClearColors.current.soft),
            contentAlignment = Alignment.Center,
        ) { picture() }
        Column(Modifier.weight(1f)) { words() }
    }
}

@Composable
private fun RowIcon(icon: Int) {
    Image(
        painterResource(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(LocalClearColors.current.mark),
        modifier = Modifier.size(24.dp),
    )
}

/** Asks for the name of a new album. */
@Composable
private fun NewAlbumDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    // An album that exists is used, so a name is never taken.
    val problem = nameProblem(name.text)
    NameDialog(
        title = R.string.new_album,
        label = R.string.album_name,
        confirm = R.string.create,
        value = name,
        onValueChange = { name = it },
        problem = problem,
        canConfirm = problem == null,
        // Asked of the text as it is now, which can be newer than what is on screen.
        onConfirm = { if (nameProblem(name.text) == null) onCreate(name.text) },
        onDismiss = onDismiss,
        capitalization = KeyboardCapitalization.Sentences,
    )
}
