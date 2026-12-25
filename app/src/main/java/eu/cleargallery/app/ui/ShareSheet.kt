package eu.cleargallery.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.cleargallery.app.GalleryViewModel
import eu.cleargallery.app.R
import eu.cleargallery.app.ShareHolder
import eu.cleargallery.app.core.ShareOptions
import eu.cleargallery.app.core.ShareSize
import eu.cleargallery.app.data.Shared
import eu.cleargallery.app.ui.theme.LocalClearColors

private val ShareSize.label get() = when (this) {
    ShareSize.ORIGINAL -> R.string.share_original
    ShareSize.SMALL -> R.string.share_small
}

/** Asks what to leave out of the items to share, for as long as the model has any chosen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(model: GalleryViewModel) {
    val open by model.shares.choice.collectAsStateWithLifecycle()
    // Kept also while the sheet is closed. Else what a process that has ended left behind would come
    // back with the next sheet, and cleaning could be off without anyone having asked for it.
    var clean by rememberSaveable(open) { mutableStateOf(true) }
    var size by rememberSaveable(open) { mutableStateOf(ShareSize.ORIGINAL) }
    val choice = open ?: return
    val colors = LocalClearColors.current

    ModalBottomSheet(
        onDismissRequest = model.shares::close,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = colors.raised,
    ) {
        // One list for all of it, as in the album sheet: large letters on a turned phone need the room.
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(
                    pluralStringResource(R.plurals.share_items, choice.items.size, choice.items.size),
                    color = colors.heading,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp).semantics { heading() },
                )
            }
            item { CleanRow(clean) { clean = it } }
            if (choice.hasPhotos) {
                item {
                    Text(
                        stringResource(R.string.share_size),
                        color = colors.heading,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 24.dp).padding(top = 12.dp).semantics { heading() },
                    )
                }
                item { SizeRow(size) { size = it } }
                if (size == ShareSize.SMALL) {
                    item {
                        Text(
                            stringResource(R.string.share_small_note),
                            color = colors.body,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                }
            }
            item {
                Button(
                    onClick = { model.shares.start(ShareOptions(clean, size)) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.action,
                        contentColor = colors.onAction,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(top = 16.dp)
                        .heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.share)) }
            }
        }
    }
}

@Composable
private fun CleanRow(clean: Boolean, onChange: (Boolean) -> Unit) {
    val colors = LocalClearColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(clean, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 64.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.share_clean),
                color = colors.heading,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                stringResource(R.string.share_clean_note),
                color = colors.body,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        // The row takes the tap and says whether it is on.
        Switch(checked = clean, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SizeRow(selected: ShareSize, onSelect: (ShareSize) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
        ShareSize.entries.forEachIndexed { index, size ->
            SegmentedButton(
                selected = size == selected,
                onClick = { onSelect(size) },
                shape = SegmentedButtonDefaults.itemShape(index, ShareSize.entries.size),
                colors = segmentColors(),
                // In large letters on a narrow phone the words need all the room. The color and the heavier
                // letters show what is chosen, and TalkBack says it.
                icon = {},
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(size.label), fontWeight = if (size == selected) FontWeight.Bold else null) }
        }
    }
}

/** Asks what happens to the items that cannot be cleaned, for as long as the model wants to know. */
@Composable
fun ShareQuestion(model: GalleryViewModel) {
    val open by model.shares.question.collectAsStateWithLifecycle()
    val question = open ?: return
    AlertDialog(
        // Turning away from the question sends nothing.
        onDismissRequest = model.shares::dismissQuestion,
        // The title scrolls too, as in the offer of the media management access.
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    pluralStringResource(R.plurals.not_clean_title, question.count, question.count),
                    color = AlertDialogDefaults.titleContentColor,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(bottom = 16.dp).semantics { heading() },
                )
                Text(stringResource(R.string.not_clean_text))
            }
        },
        // All in one row that wraps, so that they stand below each other in large letters. A text of two
        // lines keeps to the side of the others.
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = model.shares::dismissQuestion) { Text(stringResource(R.string.cancel), textAlign = TextAlign.End) }
                if (question.othersReady) {
                    TextButton(onClick = { model.shares.answer(withThem = false) }) {
                        Text(stringResource(R.string.share_without_them), textAlign = TextAlign.End)
                    }
                }
                TextButton(onClick = { model.shares.answer(withThem = true) }) {
                    Text(stringResource(R.string.share_unchanged), textAlign = TextAlign.End)
                }
            }
        },
    )
}

/** Opens Android's share sheet with what is ready, but only while the app is in front. */
@Composable
fun ShareHandover(model: GalleryViewModel) {
    val activity = LocalActivity.current ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, activity, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            handOut(model.shares) { if (!activity.openChooser(it)) model.shares.notHandedOver(it) }
        }
    }
}

/**
 * Gives each list that is ready to [send], once. What was taken is gone from [shares], so nothing may
 * suspend between the two: a cancel there would lose the list. Runs anew each time the app comes to
 * the front.
 */
internal suspend fun handOut(shares: ShareHolder, send: (List<Shared>) -> Unit) {
    shares.inFront()
    shares.ready.collect {
        // Until nothing is left: a list that came while the one before was looked at is not reported
        // again if the two are equal.
        while (shares.ready.value != null) shares.take()?.let(send)
    }
}
