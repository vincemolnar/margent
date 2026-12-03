package app.margent.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.margent.core.cursor.DragAxis
import app.margent.core.cursor.DragClassifier
import app.margent.core.cursor.StepAccumulator
import app.margent.core.cursor.cursorAt
import app.margent.core.cursor.sentenceAt
import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.Span
import app.margent.settings.ReaderSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One way of showing the document as a lazy list of items: the raw view or the rendered view. */
interface ViewAdapter {
    val itemCount: Int

    /** The item that shows source [offset]. */
    fun itemAt(offset: Int): Int

    /** Item [index]; it registers its geometry and paints highlights with [highlight]. */
    @Composable
    fun Item(index: Int, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState)
}

/** Accumulates user scroll (for hysteresis) and decides top-bar visibility. */
class ScrollTracker(private val hidePx: Float, private val showPx: Float) : NestedScrollConnection {
    var position = 0f
    var onBarVisible: (Boolean) -> Unit = {}
    private var towardsHide = 0f
    private var towardsShow = 0f

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val dy = consumed.y
        position -= dy
        if (dy < 0f) {
            towardsHide -= dy
            towardsShow = 0f
            if (towardsHide > hidePx) onBarVisible(false)
        } else if (dy > 0f) {
            towardsShow += dy
            towardsHide = 0f
            if (towardsShow > showPx) onBarVisible(true)
        }
        return Offset.Zero
    }
}

/**
 * Reading mode over any [ViewAdapter] (SPEC.md → Reading mode): the scroll-driven cursor with
 * hysteresis and settling at rest, word mode, taps and long presses, note-mode scrolling, and
 * keeping the selected unit on the focus line when the view opens (Rendered/Raw switch).
 */
@Composable
fun UnitReader(
    vm: ReaderViewModel,
    doc: LoadedDocument,
    adapter: ViewAdapter,
    settings: ReaderSettings,
    annotations: List<Annotation>,
    note: NoteDraft?,
    sheetTop: Float,
    focusRequest: Pair<Int, Int?>?,
    onFocusDone: () -> Unit,
    onBarVisible: (Boolean) -> Unit,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onLongPressRelease: () -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val selectionState = vm.selection.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val geometry = remember(adapter) { HashMap<Int, ItemGeometry>() }
    val tracker = remember { ScrollTracker(hidePx = with(density) { 24.dp.toPx() }, showPx = with(density) { 12.dp.toPx() }) }
    tracker.onBarVisible = onBarVisible
    var programmatic by remember { mutableStateOf(false) }
    var positioned by remember(adapter) { mutableStateOf(false) }
    var scrollJob by remember { mutableStateOf<Job?>(null) }
    val noteOpen = note != null
    val currentNoteOpen by rememberUpdatedState(noteOpen)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnRelease by rememberUpdatedState(onLongPressRelease)
    val sentences = doc.sentences

    LaunchedEffect(density) { vm.setHysteresisPx(with(density) { 4.dp.toPx() }) }

    // Highlights: cross-fade between the previous and the current selection (SPEC.md: 120 ms).
    val fade = remember { Animatable(1f) }
    val highlight = remember(doc) {
        HighlightState(
            sentence = { sel ->
                if (sel.isRange) {
                    val a = sentences.getOrNull(sel.first)
                    val b = sentences.getOrNull(sel.last)
                    if (a != null && b != null) Span(a.start, b.end) else null
                } else {
                    sentences.getOrNull(sel.sentence)?.span
                }
            },
            // A range is whole sentences (SPEC.md → Range selection): no word highlight inside it.
            word = { sel -> if (sel.isRange) null else sel.word?.let { p -> sentences.getOrNull(p.sentence)?.words?.getOrNull(p.word)?.span } },
        )
    }
    highlight.fade = { fade.value }
    highlight.primary = settings.selectionColor.takeIf { it != 0 }?.let { Color(it) } ?: MaterialTheme.colorScheme.primary
    highlight.tertiary = settings.noteColor.takeIf { it != 0 }?.let { Color(it) } ?: MaterialTheme.colorScheme.tertiary
    highlight.strength = settings.highlightStrength
    highlight.density = density.density
    LaunchedEffect(annotations) {
        highlight.notes = annotations.filter { it.status == AnchorStatus.ANCHORED && it.target.end <= doc.source.length }.map { it.target.span }
    }
    // Keyed on the state too: a rebuilt document (view switch) keeps the same selection value,
    // and its fresh highlight state must still learn it.
    LaunchedEffect(highlight, selectionState.value) {
        highlight.previous = highlight.current
        highlight.current = selectionState.value
        fade.snapTo(0f)
        fade.animateTo(1f, tween(120))
    }

    val gestureInsets = WindowInsets.systemGestures
    val layoutDirection = LocalLayoutDirection.current
    val edgeLeft by rememberUpdatedState(gestureInsets.getLeft(density, layoutDirection).toFloat())
    val edgeRight by rememberUpdatedState(gestureInsets.getRight(density, layoutDirection).toFloat())
    val statusTop = WindowInsets.statusBars.getTop(density).toFloat()
    val currentSettings by rememberUpdatedState(settings)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewportPx = constraints.maxHeight.toFloat()
        val focusPx = viewportPx * settings.focusFraction
        val topPad = with(density) { focusPx.toDp() }
        val bottomPad = with(density) { (viewportPx - focusPx).toDp() }

        /** Item and item-local y that put [offset] on the focus line. */
        fun target(offset: Int): Pair<Int, Int> {
            val index = adapter.itemAt(offset).coerceAtLeast(0)
            val y = geometry[index]?.yAt(offset) ?: 0f
            return index to y.toInt()
        }

        /**
         * Brings [offset] (a source offset) onto the focus line. An item that was not laid out
         * yet has no geometry, so the first jump lands on its top; after a frame the position
         * is refined from the real geometry.
         */
        suspend fun moveTo(offset: Int, animate: Boolean) {
            val (index, y) = target(offset)
            if (animate) listState.animateScrollToItem(index, y) else listState.scrollToItem(index, y)
            withFrameNanos { }
            val (i2, y2) = target(offset)
            if (i2 != index || kotlin.math.abs(y2 - y) > 1) listState.scrollToItem(i2, y2)
        }

        fun scrollToOffset(offset: Int, animate: Boolean = true) {
            scrollJob?.cancel()
            scrollJob = scope.launch {
                programmatic = true
                try {
                    moveTo(offset, animate)
                } finally {
                    programmatic = false
                    vm.resetHysteresis()
                }
            }
        }

        fun scrollToSentence(sentence: Int) {
            sentences.getOrNull(sentence)?.let { scrollToOffset(it.start) }
        }

        // Opening this view (or switching Rendered/Raw) keeps the selected unit on the focus
        // line. Until that is done the cursor stays quiet, so it cannot re-select whatever
        // happens to be at the top of the fresh list.
        LaunchedEffect(adapter) {
            val sel = vm.selection.value
            val s = sentences.getOrNull(sel.sentence)
            if (s != null) {
                val w = sel.word?.let { s.words.getOrNull(it.word) }
                programmatic = true
                try {
                    moveTo(w?.start ?: s.start, animate = false)
                } finally {
                    programmatic = false
                    vm.resetHysteresis()
                }
            }
            positioned = true
        }

        // Notes list: bring the chosen unit to the focus line.
        LaunchedEffect(focusRequest) {
            val req = focusRequest ?: return@LaunchedEffect
            val s = sentences.getOrNull(req.first)
            if (s != null) {
                val w = req.second?.let { s.words.getOrNull(it) }
                scrollToOffset(w?.start ?: s.start)
            }
            onFocusDone()
        }

        fun cursorSentence(): Int? {
            val info = listState.layoutInfo
            val offset = cursorAt(focusPx + info.viewportStartOffset, ItemsDocLayout(info, geometry)) ?: return null
            return sentenceAt(sentences, offset)
        }

        // At rest, the selection settles on the sentence under the focus line.
        LaunchedEffect(adapter, focusPx) {
            snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                if (scrolling || programmatic || !positioned || sentences.isEmpty() || currentNoteOpen) return@collect
                cursorSentence()?.let { vm.settleCursor(it) }
            }
        }

        // Reading cursor: every layout pass maps the focus line to a sentence.
        LaunchedEffect(adapter, focusPx) {
            snapshotFlow { listState.layoutInfo }.collect {
                if (programmatic || !positioned || sentences.isEmpty() || currentNoteOpen) return@collect
                cursorSentence()?.let { vm.onCursor(tracker.position, it) }
            }
        }

        // Reading resumes where it was: the scroll position is remembered when a note opens
        // and restored when it closes (the sheet and keyboard may have scrolled the view).
        var savedScroll by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        LaunchedEffect(noteOpen) {
            if (noteOpen) {
                if (savedScroll == null) savedScroll = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            } else {
                val saved = savedScroll ?: return@LaunchedEffect
                savedScroll = null
                programmatic = true
                try {
                    listState.animateScrollToItem(saved.first, saved.second)
                } finally {
                    programmatic = false
                    vm.resetHysteresis()
                }
            }
        }

        // SPEC.md → Note mode: on open, the unit's bottom sits 16 dp above the sheet; a unit
        // taller than the space left is aligned to the top of the viewport instead.
        LaunchedEffect(note?.target, sheetTop) {
            val span = note?.target?.span ?: return@LaunchedEffect
            if (sheetTop <= 0f) return@LaunchedEffect
            val b = boundsOf(span, adapter, listState.layoutInfo, geometry) ?: return@LaunchedEffect
            val gap = with(density) { 16.dp.toPx() }
            val available = sheetTop - gap - statusTop
            val delta = if (b.second - b.first > available) b.first - statusTop else b.second - (sheetTop - gap)
            if (kotlin.math.abs(delta) > 1f) {
                programmatic = true
                try {
                    listState.animateScrollBy(delta)
                } finally {
                    programmatic = false
                }
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .nestedScroll(tracker)
                .pointerInput(adapter) {
                    val slop = viewConfiguration.touchSlop
                    val longPressMs = viewConfiguration.longPressTimeoutMillis
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // Read now: in the Initial pass the list has not yet seen this down,
                        // so a running fling is still running (SPEC.md → Taps).
                        val stoppedFling = listState.isScrollInProgress
                        // Leave the system back-gesture edges alone (SPEC.md → Word mode).
                        if (down.position.x < edgeLeft || down.position.x > size.width - edgeRight) return@awaitEachGesture
                        val s = currentSettings
                        val acc = StepAccumulator(s.stepDp * density.density, s.leftIsForward)
                        var axis: DragAxis? = null
                        var total = Offset.Zero
                        var longPressed = false
                        val downAt = down.uptimeMillis
                        // SPEC.md → Range selection: a second finger resting while this one drags.
                        var restId: PointerId? = null
                        var restStart = Offset.Zero
                        var primaryGone = false
                        var vertical = false

                        fun watchOthers(event: PointerEvent) {
                            for (c in event.changes) {
                                if (c.id == down.id) continue
                                if (c.id == restId) {
                                    val moved = (c.position - restStart).getDistance() > 2 * slop
                                    if (!c.pressed || moved) {
                                        vm.endRange()
                                        restId = null
                                    }
                                } else if (restId == null && c.changedToDown() && axis != null && !primaryGone &&
                                    s.rangeSelection && !currentNoteOpen && sentences.isNotEmpty()
                                ) {
                                    restId = c.id
                                    restStart = c.position
                                    vm.beginRange()
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                        }

                        while (true) {
                            val event = if (axis == null && !longPressed) {
                                val remaining = longPressMs - (android.os.SystemClock.uptimeMillis() - downAt)
                                if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Initial) } else null
                            } else {
                                awaitPointerEvent(PointerEventPass.Initial)
                            }
                            if (event != null) watchOthers(event)
                            // After a vertical drag (the list scrolls by itself) or once the dragging
                            // finger lifted, only the resting finger is watched, until all lift.
                            if (event != null && (vertical || primaryGone)) {
                                if (event.changes.none { it.pressed }) break
                                continue
                            }
                            if (event == null) {
                                // Long-press timeout with no movement: voice note while held.
                                if (!stoppedFling && !currentNoteOpen && sentences.isNotEmpty()) {
                                    longPressed = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentOnLongPress()
                                } else {
                                    longPressed = true // swallow the rest of this touch
                                }
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (longPressed) {
                                    currentOnRelease()
                                } else if (axis == null && !stoppedFling && !currentNoteOpen && sentences.isNotEmpty()) {
                                    // A button inside the content (a figure's expand button) takes
                                    // its own tap: it consumes the release in the Main pass, which
                                    // the Final pass of the same event shows.
                                    val final = awaitPointerEvent(PointerEventPass.Final)
                                    val up = final.changes.firstOrNull { it.id == down.id }
                                    if (up == null || !up.isConsumed) currentOnTap()
                                }
                                if (restId == null) break
                                primaryGone = true
                                continue
                            }
                            if (longPressed) {
                                // Movement after the long press fires is ignored.
                                change.consume()
                                continue
                            }
                            val delta = change.position - change.previousPosition
                            total += delta
                            if (axis == null) {
                                axis = DragClassifier.classify(total.x, total.y, slop)
                                // The first ordinary drag after a range collapses it (SPEC.md → Range selection).
                                if (axis != null) vm.collapseRange()
                                when (axis) {
                                    DragAxis.HORIZONTAL -> {
                                        if (currentNoteOpen || sentences.isEmpty()) break
                                        change.consume()
                                        val steps = if (!vm.selection.value.wordMode) {
                                            // Entering word mode is the first step, taken at once.
                                            val forward = if (s.leftIsForward) total.x < 0 else total.x > 0
                                            if (forward) 1 else -1
                                        } else {
                                            // Already in word mode: one step per step distance, counted from touch-down.
                                            acc.add(total.x)
                                        }
                                        if (steps != 0) {
                                            val crossed = vm.stepWords(steps)
                                            if (s.wordHaptics) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            if (crossed) scrollToSentence(vm.selection.value.sentence)
                                        }
                                        continue
                                    }
                                    DragAxis.VERTICAL -> {
                                        vm.exitWordMode()
                                        // Keep watching (without consuming) for a resting second finger.
                                        vertical = true
                                        continue
                                    }
                                    null -> continue
                                }
                            }
                            if (axis == DragAxis.HORIZONTAL) {
                                change.consume()
                                val steps = acc.add(delta.x)
                                if (steps != 0) {
                                    val crossed = vm.stepWords(steps)
                                    if (s.wordHaptics) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    if (crossed) scrollToSentence(vm.selection.value.sentence)
                                }
                            }
                        }
                    }
                },
        ) {
            // Settings → Text size scales the reading text only (sp), not the app's chrome.
            CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * settings.textScale)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = topPad, bottom = bottomPad),
                ) {
                    items(adapter.itemCount, key = { it }) { index ->
                        adapter.Item(index, geometry, highlight)
                    }
                }
            }
            if (doc.tooLarge) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                ) {
                    Text(
                        "Over 1 MB: shown read-only without sentence selection.",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

/** Viewport top and bottom of a source span, if the items showing it are laid out. */
private fun boundsOf(
    span: Span,
    adapter: ViewAdapter,
    info: androidx.compose.foundation.lazy.LazyListLayoutInfo,
    geometry: Map<Int, ItemGeometry>,
): Pair<Float, Float>? {
    fun y(offset: Int, bottom: Boolean): Float? {
        val i = adapter.itemAt(offset)
        val item = info.visibleItemsInfo.firstOrNull { it.index == i } ?: return null
        val g = geometry[i] ?: return null
        return item.offset + g.yOf(offset, bottom) - info.viewportStartOffset
    }
    val top = y(span.start, bottom = false) ?: return null
    val bottom = y((span.end - 1).coerceAtLeast(span.start), bottom = true) ?: return null
    return top to bottom
}
