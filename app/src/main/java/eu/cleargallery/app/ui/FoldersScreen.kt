package eu.cleargallery.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Folder
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.folderName
import eu.cleargallery.app.core.key
import eu.cleargallery.app.ui.theme.LocalClearColors

private val TILE = 150.dp

/** What a folder is called, and the card it is on unless the name already says so. */
data class FolderTitle(val name: String, val card: String?)

@Composable
fun folderTitle(relativePath: String, card: String?): FolderTitle {
    val name = folderName(relativePath)
    return when {
        name != null -> FolderTitle(name, card)
        card != null -> FolderTitle(card, null)
        else -> FolderTitle(stringResource(R.string.internal_storage), null)
    }
}

/** The folders, each with its newest item, its name and the number of items. */
@Composable
fun FoldersScreen(
    folders: List<Folder>,
    state: LazyGridState,
    cardNames: Map<String, String?>,
    hidden: Set<FolderKey>,
    onOpen: (Folder) -> Unit,
) {
    // The grid keeps the folder in view by its key. At the very top it shall stay at the top instead.
    val last = remember { arrayOfNulls<List<Folder>>(1) }
    if (last[0] !== folders) {
        last[0] = folders
        Snapshot.withoutReadObservation {
            if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(TILE),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(folders, key = { "${it.volume}:${it.relativePath}" }) { folder ->
            val title = folderTitle(folder.relativePath, cardNames[folder.volume])
            FolderTile(folder, title, folder.key in hidden, onOpen)
        }
    }
}

@Composable
private fun FolderTile(folder: Folder, title: FolderTitle, hidden: Boolean, onOpen: (Folder) -> Unit) {
    val colors = LocalClearColors.current
    val shape = RoundedCornerShape(12.dp)
    val sizePx = with(LocalDensity.current) { (TILE * 1.5f).roundToPx() }
    val bitmap = thumbnail(folder.items.first(), sizePx)
    Column(Modifier.clip(shape).clickable(role = Role.Button) { onOpen(folder) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(colors.soft)) {
            if (bitmap != null) {
                Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Image(
                    painterResource(R.drawable.ic_folder),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.mark),
                    modifier = Modifier.align(Alignment.Center).size(40.dp),
                )
            }
        }
        Text(
            title.name,
            color = colors.heading,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
        )
        val count = pluralStringResource(R.plurals.items, folder.items.size, folder.items.size)
        Text(
            listOfNotNull(count, title.card).joinToString(" · "),
            color = colors.body,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = if (hidden) 0.dp else 4.dp),
        )
        // Read by TalkBack as part of the tile.
        if (hidden) {
            Text(
                stringResource(R.string.folder_hidden),
                color = colors.body,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
            )
        }
    }
}
