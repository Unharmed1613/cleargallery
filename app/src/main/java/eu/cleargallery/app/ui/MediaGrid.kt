package eu.cleargallery.app.ui

import android.graphics.Bitmap
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Heading
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.Pinch
import eu.cleargallery.app.core.Row as TimelineRow
import eu.cleargallery.app.core.SwipeSelection
import eu.cleargallery.app.core.Timeline
import eu.cleargallery.app.core.columnAt
import eu.cleargallery.app.core.headingFor
import eu.cleargallery.app.core.itemIndexAt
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val LocalThumbnails = staticCompositionLocalOf<Thumbnails> { error("No thumbnails provided") }

private val GAP = 2.dp

/** How long the scroller has to rest before pictures are loaded again. */
private const val REST_MS = 100L

/** The largest letters on a narrow tile, whatever the font size of the phone. */
private val NARROW_TEXT = 13.dp

private val SCRIM = Color(0x99000000)

/** A badge of a grid's own on a tile: [short] is shown, [spoken] is read out with the tile. */
data class TileBadge(val short: String, val spoken: String)

/** A tile with a badge of its own has the video badge at the top, where it must leave room for the selection mark. */
internal fun showsDuration(durationMs: Long, ownBadge: Boolean, selecting: Boolean): Boolean =
    durationMs > 0 && !(ownBadge && selecting)

/** The width of a heart with its margins, and of a video badge without its duration. See [Badge]. */
private val HEART = 24.dp
private val VIDEO = 26.dp

/** The width of a duration under an hour in the letters of a badge, at normal font size: "12:34", rounded up. */
private val DURATION = 31.dp

/**
 * Whether a tile is too narrow for a heart and a duration side by side in letters of the usual size.
 * Everything on such a tile is kept small enough for 48 dp.
 */
internal fun isNarrow(tileDp: Float, fontScale: Float): Boolean =
    tileDp < HEART.value + VIDEO.value + DURATION.value * fontScale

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
 *
 * Holding a tile selects it, swiping on from there extends the selection. While [selection] is not
 * empty, a tap toggles. What is no longer in a [complete] timeline drops out of the selection.
 * Two fingers change the size of the tiles: from [perRow] as they touch down, each step to [onPerRow].
 * [badge] says what else a tile shows and reads out.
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
    selection: Set<Long>,
    onSelect: (Set<Long>) -> Unit,
    perRow: () -> Int,
    onPerRow: (Int) -> Unit,
    modifier: Modifier = Modifier,
    complete: Boolean = true,
    version: String? = null,
    badge: ((MediaItem) -> TileBadge)? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val dayFormat = remember(locale) { dateFormat(locale, "EEEdMMMM") }
    val yearFormat = remember(locale) { dateFormat(locale, "EEEdMMMMyyyy") }
    val labelOf = rememberDateAndTime(zone)

    var resting by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val restTimer = remember { arrayOfNulls<Job>(1) }

    val selected by rememberUpdatedState(selection)
    val select by rememberUpdatedState(onSelect)
    val selecting = selection.isNotEmpty()

    // Again once a swipe is over, which may have brought back what had vanished during it.
    val swipe = remember { mutableStateOf<Swipe?>(null) }
    val swiping = swipe.value != null
    LaunchedEffect(timeline, complete, swiping) {
        val before = selected
        if (!complete || before.isEmpty()) return@LaunchedEffect
        val kept = withContext(Dispatchers.Default) {
            timeline.items.mapNotNullTo(HashSet()) { item -> item.id.takeIf { it in before } }
        }
        // Not if the selection has changed meanwhile: the next timeline or action sorts that out.
        if (kept.size != before.size && selected === before) select(kept)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val gapPx = with(LocalDensity.current) { GAP.roundToPx() }
        val tilePx = ((constraints.maxWidth - (columns - 1) * gapPx) / columns).coerceAtLeast(1)
        val narrow = with(LocalDensity.current) { isNarrow(tilePx.toDp().value, fontScale) }

        LazyColumn(
            Modifier.fillMaxSize()
                .pinch(ignored = { swipe.value != null }, perRow, onPerRow)
                .swipeSelection(swipe, timeline, complete, version, columns, gapPx, listState, { selected }, { select(it) }),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(GAP),
        ) {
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
                                    selected = if (selecting) item.id in selection else null,
                                    onToggle = { id -> select(if (id in selected) selected - id else selected + id) },
                                    badge = badge?.invoke(item),
                                    narrow = narrow,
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
    selected: Boolean?,
    onToggle: (Long) -> Unit,
    badge: TileBadge?,
    narrow: Boolean,
    modifier: Modifier,
) {
    val colors = LocalClearColors.current
    val kind = stringResource(if (item.kind == Kind.VIDEO) R.string.kind_video else R.string.kind_photo)
    val marked = if (favorite) ", " + stringResource(R.string.favorite) else ""
    val description = "$kind, $dateAndTime$marked" + if (badge != null) ", ${badge.spoken}" else ""
    val open by rememberUpdatedState(onOpen)
    val toggle by rememberUpdatedState(onToggle)
    val bitmap = thumbnail(item, sizePx, paused)
    val select = stringResource(R.string.select)
    // Each tile can be chosen on its own, also with a screen reader, which cannot swipe.
    val action = if (selected == null) {
        Modifier
            .clickable(role = Role.Button) { open(item) }
            .semantics {
                onLongClick(select) {
                    toggle(item.id)
                    true
                }
            }
    } else {
        Modifier.toggleable(selected, role = Role.Checkbox) { toggle(item.id) }
    }

    Box(
        modifier
            .background(if (selected == true) colors.tint else colors.soft)
            .then(action)
            .semantics { contentDescription = description },
    ) {
        if (bitmap != null) {
            val picture = if (selected == true) {
                Modifier.fillMaxSize().padding(8.dp).clip(RoundedCornerShape(8.dp))
            } else {
                Modifier.fillMaxSize()
            }
            Image(bitmap.asImageBitmap(), null, picture, contentScale = ContentScale.Crop)
        } else {
            Image(
                painter = painterResource(if (item.kind == Kind.VIDEO) R.drawable.ic_video else R.drawable.ic_photo),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.mark),
                modifier = Modifier.align(Alignment.Center).size(28.dp),
            )
        }
        if (selected != null) SelectionMark(selected, Modifier.align(Alignment.TopStart))
        if (favorite) {
            // The duration takes the whole lower edge of a narrow tile.
            val atTop = narrow && item.kind == Kind.VIDEO && badge == null
            Badge(narrow, Modifier.align(if (atTop) Alignment.TopEnd else Alignment.BottomStart)) {
                Symbol(R.drawable.ic_heart)
            }
        }
        if (badge != null) {
            Badge(narrow, Modifier.align(Alignment.BottomStart)) {
                // The description of the tile says it.
                BadgeText(badge.short, narrow)
            }
        }
        if (item.kind == Kind.VIDEO) {
            // A badge of its own takes the whole lower edge of a small tile.
            // A duration of hours gets smaller letters rather than reach under the heart.
            val besideHeart = favorite && badge == null && !narrow
            Badge(
                narrow,
                Modifier.align(if (badge == null) Alignment.BottomEnd else Alignment.TopEnd)
                    .padding(start = if (besideHeart) HEART else 0.dp),
            ) {
                // Unknown for a broken file.
                val timed = showsDuration(item.durationMs, ownBadge = badge != null, selecting = selected != null)
                // On a narrow tile the duration alone has to say that it is a video.
                if (!narrow || !timed) Symbol(R.drawable.ic_play)
                // The description of the tile says what it is.
                if (timed) BadgeText(DateUtils.formatElapsedTime(item.durationMs / 1000), narrow)
            }
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier) {
    val colors = LocalClearColors.current
    val circle = modifier.padding(6.dp).size(22.dp)
    if (selected) {
        Box(circle.background(colors.action, CircleShape), contentAlignment = Alignment.Center) {
            Image(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.onAction),
                modifier = Modifier.size(16.dp),
            )
        }
    } else {
        Box(circle.background(SCRIM, CircleShape).border(2.dp, Color.White, CircleShape))
    }
}

/** A mark on a tile, readable on any picture. */
@Composable
private fun Badge(narrow: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    Row(
        modifier
            .padding(if (narrow) 2.dp else 4.dp)
            .background(SCRIM, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) { content() }
}

/** The words of a badge, not read out. In large letters a small tile is too narrow: smaller, but one line. */
@Composable
private fun BadgeText(text: String, narrow: Boolean) {
    val normal = MaterialTheme.typography.labelSmall
    // Room above is needed for the selection mark or another badge, so the height has a limit as well.
    val limit = with(LocalDensity.current) { NARROW_TEXT.toSp() }
    val style = if (!narrow) normal else normal.copy(
        fontSize = minOf(normal.fontSize.value, limit.value).sp,
        lineHeight = 1.2.em,
    )
    Text(
        text,
        color = Color.White,
        style = style,
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 4.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
        modifier = Modifier.clearAndSetSemantics {},
    )
}

@Composable
private fun Symbol(icon: Int) {
    Image(painterResource(icon), null, Modifier.size(12.dp), colorFilter = ColorFilter.tint(Color.White))
}

/**
 * Two fingers that change the size of the tiles. From the second finger on until all are lifted, nothing
 * else gets to see them, so that neither a tap nor a scroll comes of it. While [ignored], as the second
 * finger touches down, whatever is going on keeps them.
 */
@Composable
private fun Modifier.pinch(ignored: () -> Boolean, perRow: () -> Int, onPerRow: (Int) -> Unit): Modifier {
    val isIgnored by rememberUpdatedState(ignored)
    val current by rememberUpdatedState(perRow)
    val change by rememberUpdatedState(onPerRow)
    val haptic = LocalHapticFeedback.current
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var event: PointerEvent
            do {
                event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.none { it.pressed }) return@awaitEachGesture
            } while (event.changes.count { it.pressed } < 2)
            // Waits until all fingers are lifted, so a finger added later starts nothing either.
            if (isIgnored()) return@awaitEachGesture

            var size = current()
            val pinch = Pinch(size)
            while (true) {
                event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) break
                // 1 while only one finger is left.
                val now = pinch.zoomBy(event.calculateZoom())
                if (now != size) {
                    size = now
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    change(now)
                }
                event = awaitPointerEvent(PointerEventPass.Initial)
            }
        }
    }
}

/** How close to the upper or lower edge a swipe scrolls the grid, and how fast at most. */
private val EDGE = 72.dp
private val EDGE_SPEED = 1200.dp

/** One swipe of a selection, from holding a tile until the finger is lifted. */
private class Swipe(val selection: SwipeSelection, val start: Offset) {
    var at by mutableStateOf(start)

    /** Whether the finger has gone further than a finger that is merely held. */
    var moved = false
}

/**
 * Holding a tile and swiping on from there. It takes the pointer before the tiles and the list do,
 * so that neither a tap nor a scroll comes of it.
 */
@Composable
private fun Modifier.swipeSelection(
    held: MutableState<Swipe?>,
    timeline: Timeline,
    complete: Boolean,
    version: String?,
    columns: Int,
    gapPx: Int,
    listState: LazyListState,
    selection: () -> Set<Long>,
    onSelect: (Set<Long>) -> Unit,
): Modifier {
    val current by rememberUpdatedState(timeline)
    val isComplete by rememberUpdatedState(complete)
    val currentVersion by rememberUpdatedState(version)
    val currentColumns by rememberUpdatedState(columns)
    val rtl by rememberUpdatedState(LocalLayoutDirection.current == LayoutDirection.Rtl)
    val haptic = LocalHapticFeedback.current
    var swipe by held
    var size by remember { mutableStateOf(IntSize.Zero) }

    fun itemAt(at: Offset, clamp: Boolean): Int? {
        val y = at.y.roundToInt().coerceIn(0, (size.height - 1).coerceAtLeast(0))
        val row = listState.layoutInfo.visibleItemsInfo.find { y >= it.offset && y < it.offset + it.size + gapPx }
            ?: return null
        val column = columnAt(at.x, size.width, currentColumns, gapPx, rtl)
        return itemIndexAt(current, row.index, column, clamp)
    }

    fun update(swipe: Swipe) {
        val to = itemAt(swipe.at, clamp = true) ?: return
        swipe.selection.moveTo(current, to, isComplete, currentVersion)?.let(onSelect)
    }

    val density = LocalDensity.current
    val running = swipe
    LaunchedEffect(running) {
        if (running == null) return@LaunchedEffect
        val edge = with(density) { EDGE.toPx() }
        val fastest = with(density) { EDGE_SPEED.toPx() }
        var before = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val seconds = (now - before) / 1e9f
            before = now
            val y = running.at.y
            val depth = when {
                !running.moved -> 0f
                y < edge -> -(edge - y) / edge
                y > size.height - edge -> (y - size.height + edge) / edge
                else -> 0f
            }.coerceIn(-1f, 1f)
            if (depth != 0f && listState.scrollBy(depth * fastest * seconds) != 0f) update(running)
        }
    }

    return onSizeChanged { size = it }.pointerInput(listState) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // A tap that stops a fling is not the start of a selection.
            if (listState.isScrollInProgress || !heldStill(down)) return@awaitEachGesture
            val start = itemAt(down.position, clamp = false) ?: return@awaitEachGesture
            val begun = Swipe(SwipeSelection(current.items[start], selection(), currentVersion), down.position)
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            // Selects the held item itself.
            update(begun)
            swipe = begun
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val finger = event.changes.find { it.id == down.id }
                    event.changes.forEach { it.consume() }
                    if (finger == null || !finger.pressed) break
                    begun.at = finger.position
                    if ((begun.at - begun.start).getDistance() > viewConfiguration.touchSlop) begun.moved = true
                    // A held finger that trembles selects nothing else, even if the grid moves under it.
                    if (begun.moved) update(begun)
                }
            } finally {
                swipe = null
            }
        }
    }
}

/** Whether one finger stays where it went down for as long as a long press takes. */
private suspend fun AwaitPointerEventScope.heldStill(down: PointerInputChange): Boolean =
    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val event = awaitPointerEvent()
            val finger = event.changes.find { it.id == down.id }
            if (finger == null || !finger.pressed || finger.isConsumed || event.changes.size > 1) break
            if ((finger.position - down.position).getDistance() > viewConfiguration.touchSlop) break
        }
        false
    } ?: true
