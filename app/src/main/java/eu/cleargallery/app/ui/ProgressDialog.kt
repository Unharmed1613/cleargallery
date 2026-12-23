package eu.cleargallery.app.ui

import android.os.SystemClock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.GalleryViewModel
import eu.cleargallery.app.R
import kotlinx.coroutines.delay

/** What is done sooner shows no dialog, which would only flash. */
private const val PATIENCE_MS = 500L

/** How long a change that began at [startedAt] still goes without a dialog. */
internal fun patienceLeft(startedAt: Long, now: Long): Long = (startedAt + PATIENCE_MS - now).coerceAtLeast(0)

/** How far a long change is, and the way to stop it. */
@Composable
fun ProgressDialog(model: GalleryViewModel) {
    val running by model.progress.collectAsStateWithLifecycle()
    val progress = running ?: return
    val startedAt = progress.startedAt
    // From the start of the change, so that turning the phone neither hides the dialog nor puts it off.
    var late by remember(startedAt) { mutableStateOf(patienceLeft(startedAt, SystemClock.uptimeMillis()) == 0L) }
    LaunchedEffect(startedAt) {
        delay(patienceLeft(startedAt, SystemClock.uptimeMillis()))
        late = true
    }
    if (!late) return
    AlertDialog(
        // Only the button stops it, not a tap beside it.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        text = {
            Text(
                stringResource(R.string.progress, progress.done, progress.total),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        confirmButton = { TextButton(onClick = model::cancelChange) { Text(stringResource(R.string.cancel)) } },
    )
}
