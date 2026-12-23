package eu.cleargallery.app.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Timeline
import eu.cleargallery.app.core.fractionAt
import eu.cleargallery.app.core.monthStepRow
import eu.cleargallery.app.core.rowAtFraction
import eu.cleargallery.app.ui.theme.LocalClearColors
import java.time.YearMonth
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val HANDLE = 48.dp
private const val LINGER_MS = 1500L

/** Whether a screen reader explores by touch. It cannot make a hidden handle appear by scrolling. */
@Composable
private fun touchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/**
 * A handle at the end edge that appears while the list scrolls. Dragging it jumps through
 * [timeline], with the month shown beside it. [onDrag] is called for every movement.
 */
@Composable
fun FastScroller(timeline: Timeline, listState: LazyListState, onDrag: () -> Unit) {
    val colors = LocalClearColors.current
    val locale = LocalConfiguration.current.locales[0]
    val monthFormat = remember(locale) { dateFormat(locale, "yMMMM") }
    fun name(month: YearMonth?) = month?.let { monthFormat.format(it.atDay(1)) }.orEmpty()

    val current by rememberUpdatedState(timeline)
    val scrollable by remember { derivedStateOf { listState.canScrollForward || listState.canScrollBackward } }
    var dragging by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(false) }
    var dragged by remember { mutableFloatStateOf(0f) }
    var jump by remember { mutableStateOf<Int?>(null) }
    val exploring = touchExploration()

    val moving = dragging || listState.isScrollInProgress
    LaunchedEffect(moving) {
        if (moving) {
            recent = true
        } else {
            delay(LINGER_MS)
            recent = false
        }
    }
    // Only the newest jump matters while the finger moves.
    LaunchedEffect(jump) {
        jump?.let { listState.scrollToItem(it) }
    }

    /** The first visible row of a list scrolled to its end, as far as what is visible now tells. */
    fun lastFirstRow() = (current.rows.size - listState.layoutInfo.visibleItemsInfo.size).coerceAtLeast(0)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val track = with(LocalDensity.current) { (maxHeight - HANDLE).toPx() }.coerceAtLeast(1f)
        val position by remember(track) {
            derivedStateOf { fractionAt(listState.firstVisibleItemIndex, lastFirstRow()) }
        }
        fun top() = ((if (dragging) dragged else position) * track).roundToInt()

        val month by remember { derivedStateOf { current.monthAt(listState.firstVisibleItemIndex) } }

        AnimatedVisibility(
            visible = scrollable && (dragging || recent || exploring),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            val next = stringResource(R.string.next_month)
            val previous = stringResource(R.string.previous_month)
            val label = stringResource(R.string.scroller)
            fun step(newer: Boolean): Boolean {
                val atEnd = !listState.canScrollForward
                val row = monthStepRow(current, listState.firstVisibleItemIndex, newer, atEnd) ?: return false
                listState.requestScrollToItem(row)
                return true
            }
            val state = rememberDraggableState { delta ->
                dragged = (dragged + delta / track).coerceIn(0f, 1f)
                jump = rowAtFraction(dragged, lastFirstRow(), current.rows.size)
                onDrag()
            }
            Box(
                Modifier
                    .offset { IntOffset(0, top()) }
                    .size(HANDLE)
                    .draggable(
                        state = state,
                        orientation = Orientation.Vertical,
                        onDragStarted = {
                            dragged = position
                            jump = null
                            dragging = true
                        },
                        onDragStopped = { dragging = false },
                    )
                    .semantics {
                        contentDescription = label
                        stateDescription = name(month)
                        customActions = listOf(
                            CustomAccessibilityAction(next) { step(newer = true) },
                            CustomAccessibilityAction(previous) { step(newer = false) },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(40.dp).shadow(3.dp, CircleShape).background(colors.raised, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.ic_scroll),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.heading),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        if (dragging) {
            Text(
                text = name(month),
                color = colors.onAction,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, top()) }
                    .padding(end = HANDLE + 16.dp, top = 6.dp)
                    .shadow(3.dp, CircleShape)
                    .background(colors.action, CircleShape)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}
