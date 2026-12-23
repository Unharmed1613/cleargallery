package eu.cleargallery.app.ui

import android.graphics.Bitmap
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Heading
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.Row as TimelineRow
import eu.cleargallery.app.core.Timeline
import eu.cleargallery.app.core.headingFor
import eu.cleargallery.app.data.Thumbnails
import eu.cleargallery.app.ui.theme.LocalClearColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

val LocalThumbnails = staticCompositionLocalOf<Thumbnails> { error("No thumbnails provided") }

private val GAP = 2.dp

/** How long the scroller has to rest before pictures are loaded again. */
private const val REST_MS = 100L

private val SCRIM = Color(0x99000000)

/** The wording of a date as it is usual in [locale], with the fields of [skeleton]. */
internal fun dateFormat(locale: Locale, skeleton: String): DateTimeFormatter =
    DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)

/** Writes a moment as date and time, the way both are usual on this phone. */
@Composable
internal fun rememberDateAndTime(zone: ZoneId): (Long) -> String {
    val locale = LocalConfiguration.current.locales[0]
    val context = LocalContext.current
    return remember(locale, context, zone) {
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
        val time = DateFormat.getTimeFormat(context).apply { timeZone = TimeZone.getTimeZone(zone) }
        val write: (Long) -> String = { millis ->
            val moment = Instant.ofEpochMilli(millis)
            "${date.format(moment.atZone(zone))}, ${time.format(Date.from(moment))}"
        }
        write
    }
}

/** A picture of [item] once it is loaded, null until then and for a broken file. */
@Composable
internal fun thumbnail(item: MediaItem, sizePx: Int, paused: () -> Boolean = { false }): Bitmap? {
    val thumbnails = LocalThumbnails.current
    val isPaused by rememberUpdatedState(paused)
    val bitmap by produceState(thumbnails.cached(item), item.volume, item.id, item.modifiedAt, sizePx) {
        snapshotFlow { isPaused() }.first { !it }
        value = thumbnails.load(item, sizePx)
    }
    return bitmap
}

/**
 * The tiles of [timeline] under a heading per day, [columns] in a row as the timeline was cut,
 * with a scroller at the end edge.
 */
@Composable
fun MediaGrid(
    timeline: Timeline,
    columns: Int,
    listState: LazyListState,
    favorites: Set<Long>,
    today: LocalDate,
    zone: ZoneId,
    onOpen: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val dayFormat = remember(locale) { dateFormat(locale, "EEEdMMMM") }
    val yearFormat = remember(locale) { dateFormat(locale, "EEEdMMMMyyyy") }
    val labelOf = rememberDateAndTime(zone)

    var resting by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val restTimer = remember { arrayOfNulls<Job>(1) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val gapPx = with(LocalDensity.current) { GAP.roundToPx() }
        val tilePx = ((constraints.maxWidth - (columns - 1) * gapPx) / columns).coerceAtLeast(1)

        LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(GAP)) {
            items(
                count = timeline.rows.size,
                key = { index ->
                    when (val row = timeline.rows[index]) {
                        is TimelineRow.Header -> "day ${row.day}"
                        is TimelineRow.Items -> "item ${timeline.items[row.first].id}"
                    }
                },
                contentType = { if (timeline.rows[it] is TimelineRow.Header) 0 else 1 },
            ) { index ->
                when (val row = timeline.rows[index]) {
                    is TimelineRow.Header -> DayHeading(
                        when (headingFor(row.day, today)) {
                            Heading.TODAY -> stringResource(R.string.today)
                            Heading.YESTERDAY -> stringResource(R.string.yesterday)
                            Heading.DATE -> dayFormat.format(row.day)
                            Heading.DATE_WITH_YEAR -> yearFormat.format(row.day)
                        },
                    )

                    is TimelineRow.Items -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                        for (column in 0 until columns) {
                            if (column >= row.count) {
                                Spacer(Modifier.weight(1f))
                                continue
                            }
                            val item = timeline.items[row.first + column]
                            key(item.id) {
                                val dateAndTime = remember(item.takenAt, labelOf) { labelOf(item.takenAt) }
                                Tile(
                                    item = item,
                                    sizePx = tilePx,
                                    favorite = item.id in favorites,
                                    dateAndTime = dateAndTime,
                                    paused = { !resting },
                                    onOpen = onOpen,
                                    modifier = Modifier.weight(1f).aspectRatio(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        FastScroller(
            timeline = timeline,
            listState = listState,
            onDrag = {
                resting = false
                restTimer[0]?.cancel()
                restTimer[0] = scope.launch {
                    delay(REST_MS)
                    resting = true
                }
            },
        )
    }
}

@Composable
private fun DayHeading(text: String) {
    Text(
        text = text,
        color = LocalClearColors.current.heading,
        style = MaterialTheme.typography.titleSmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)
            .semantics { heading() },
    )
}

@Composable
private fun Tile(
    item: MediaItem,
    sizePx: Int,
    favorite: Boolean,
    dateAndTime: String,
    paused: () -> Boolean,
    onOpen: (MediaItem) -> Unit,
    modifier: Modifier,
) {
    val colors = LocalClearColors.current
    val kind = stringResource(if (item.kind == Kind.VIDEO) R.string.kind_video else R.string.kind_photo)
    val marked = if (favorite) ", " + stringResource(R.string.favorite) else ""
    val description = "$kind, $dateAndTime$marked"
    val open by rememberUpdatedState(onOpen)
    val bitmap = thumbnail(item, sizePx, paused)

    Box(
        modifier
            .background(colors.soft)
            .clickable(role = Role.Button) { open(item) }
            .semantics { contentDescription = description },
    ) {
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Image(
                painter = painterResource(if (item.kind == Kind.VIDEO) R.drawable.ic_video else R.drawable.ic_photo),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.mark),
                modifier = Modifier.align(Alignment.Center).size(28.dp),
            )
        }
        if (favorite) {
            Badge(Modifier.align(Alignment.BottomStart)) { Symbol(R.drawable.ic_heart) }
        }
        if (item.kind == Kind.VIDEO) {
            Badge(Modifier.align(Alignment.BottomEnd)) {
                Symbol(R.drawable.ic_play)
                // Unknown for a broken file.
                if (item.durationMs > 0) {
                    Text(
                        DateUtils.formatElapsedTime(item.durationMs / 1000),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        // The description of the tile says what it is.
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

/** A mark on a tile, readable on any picture. */
@Composable
private fun Badge(modifier: Modifier, content: @Composable () -> Unit) {
    Row(
        modifier.padding(4.dp).background(SCRIM, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) { content() }
}

@Composable
private fun Symbol(icon: Int) {
    Image(painterResource(icon), null, Modifier.size(12.dp), colorFilter = ColorFilter.tint(Color.White))
}
