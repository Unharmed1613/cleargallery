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
import eu.cleargallery.app.R
import kotlinx.coroutines.delay

/** What is done sooner shows no dialog, which would only flash. */
private const val PATIENCE_MS = 500L

/** How long work that began at [startedAt] still goes without a dialog. */
internal fun patienceLeft(startedAt: Long, now: Long): Long = (startedAt + PATIENCE_MS - now).coerceAtLeast(0)

/**
 * How far long work is, and the way to stop it. [startedAt] is when it began and tells it from the
 * next. With a [title] a single item is not counted.
 */
@Composable
fun ProgressDialog(done: Int, total: Int, startedAt: Long, title: Int?, onCancel: () -> Unit) {
    // From the start of the work, so that turning the phone neither hides the dialog nor puts it off.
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
        title = title?.let { { Text(stringResource(it)) } },
        text = if (title == null || total > 1) {
            {
                Text(
                    stringResource(R.string.progress, done, total),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        } else {
            null
        },
        confirmButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
