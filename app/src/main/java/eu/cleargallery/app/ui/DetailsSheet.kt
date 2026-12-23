package eu.cleargallery.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.data.Details
import eu.cleargallery.app.data.coordinates
import eu.cleargallery.app.data.mayReadPlace
import eu.cleargallery.app.data.readDetails
import eu.cleargallery.app.data.resolution
import eu.cleargallery.app.ui.theme.LocalClearColors
import java.text.NumberFormat

/**
 * What is known about [item]. What the library says stands at once, what only the file tells follows.
 * The caller keys it by the item, so that nothing of another one is ever shown.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsSheet(item: MediaItem, date: String, cardName: String?, onDismiss: () -> Unit) {
    val colors = LocalClearColors.current
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    var details by remember { mutableStateOf<Details?>(null) }
    LaunchedEffect(Unit) { details = readDetails(context, item) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // No half-open step: the sheet is short.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = colors.raised,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            Text(
                stringResource(R.string.details),
                color = colors.heading,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 8.dp).semantics { heading() },
            )
            Detail(R.string.detail_name, item.name)
            Detail(R.string.detail_date, date)
            val folder = folderTitle(item.relativePath, cardName)
            val path = item.relativePath.trimEnd('/').ifEmpty { folder.name }
            Detail(R.string.detail_folder, listOfNotNull(folder.card, path).joinToString(" · "))
            val megabytes = remember(item.size, locale) {
                NumberFormat.getNumberInstance(locale).apply {
                    minimumFractionDigits = 1
                    // A tiny file must not read as empty.
                    maximumFractionDigits = if (item.size < 10_000) 3 else 2
                }.format(item.size / 1_000_000.0)
            }
            Detail(R.string.detail_size, stringResource(R.string.size_mb, megabytes))
            // Only the file says whether the picture is turned, so this row waits for it.
            details?.let { resolution(item.width, item.height, it.sideways) }?.let {
                Detail(R.string.detail_resolution, it)
            }
            if (item.kind == Kind.VIDEO && item.durationMs > 0) {
                Detail(R.string.detail_duration, DateUtils.formatElapsedTime(item.durationMs / 1000))
            }
            details?.camera?.let { Detail(R.string.detail_camera, it) }
            details?.exposure?.let { Detail(R.string.detail_exposure, it) }
            Place(details)
        }
    }
}

@Composable
private fun Place(details: Details?) {
    val context = LocalContext.current
    if (!mayReadPlace(context)) {
        Detail(R.string.detail_place, stringResource(R.string.place_not_shared))
        return
    }
    val latitude = details?.latitude ?: return
    val longitude = details.longitude ?: return
    val place = coordinates(latitude, longitude)
    val label = stringResource(R.string.detail_place)
    val copied = stringResource(R.string.coordinates_copied)
    SelectionContainer { Detail(R.string.detail_place, place) }
    TextButton(
        onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText(label, place))
            // Newer versions of Android confirm it themselves.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
            }
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.copy_coordinates), color = LocalClearColors.current.mark)
    }
}

@Composable
private fun Detail(label: Int, value: String) {
    val colors = LocalClearColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {}) {
        Text(stringResource(label), color = colors.mark, style = MaterialTheme.typography.labelMedium)
        Text(value, color = colors.heading, style = MaterialTheme.typography.bodyLarge)
    }
}
