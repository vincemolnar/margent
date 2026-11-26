package app.margent.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.margent.core.cursor.DragAxis
import app.margent.core.cursor.DragClassifier
import app.margent.core.cursor.RawChunks
import app.margent.core.cursor.StepAccumulator
import app.margent.core.cursor.cursorAt
import app.margent.core.cursor.sentenceAt
import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.Sentence
import app.margent.core.model.Span
import app.margent.core.note.NoteEvent
import app.margent.core.note.NoteState
import app.margent.settings.ReaderSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Voice entry points, provided by the voice layer (M3). Reading mode: long press starts a
 * voice note on the selected unit, release ends the take.
 */
interface VoiceHooks {
    fun startFromUnit()
    fun release()

    /** Modifier for the note field: hold to dictate (append). */
    @Composable
    fun fieldModifier(): Modifier = Modifier

    @Composable
    fun Indicator() {}

    @Composable
    fun Clips() {}

    object None : VoiceHooks {
        override fun startFromUnit() = Unit
        override fun release() = Unit
    }
}

@Composable
fun ReaderScreen(
    vm: ReaderViewModel,
    settings: ReaderSettings,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    voice: VoiceHooks = VoiceHooks.None,
    extraMenu: @Composable (close: () -> Unit) -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val note by vm.note.collectAsStateWithLifecycle()
    val noteState by vm.noteState.collectAsStateWithLifecycle()
    val undo by vm.undo.collectAsStateWithLifecycle()
    val annotations by vm.annotations.collectAsStateWithLifecycle()
    val clips by vm.clips.collectAsStateWithLifecycle()
    var barVisible by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var showNotes by remember { mutableStateOf(false) }
    var sheetTop by remember { mutableFloatStateOf(0f) }
    var focusRequest by remember { mutableStateOf<Pair<Int, Int?>?>(null) }

    // Back = Cancel in note mode; closes the Notes list; otherwise leaves the reader.
    BackHandler(enabled = note != null) { vm.cancelNote() }
    BackHandler(enabled = note == null && showNotes) { showNotes = false }

    Box(Modifier.fillMaxSize()) {
        when (val s = state) {
            ReaderState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is ReaderState.Failed -> Text(
                "Cannot open this document: ${s.message}",
                Modifier.align(Alignment.Center).padding(24.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            is ReaderState.Ready -> RawReader(
                vm = vm,
                doc = s.doc,
                settings = settings,
                annotations = annotations,
                note = note,
                sheetTop = sheetTop,
                focusRequest = focusRequest,
                onFocusDone = { focusRequest = null },
                onBarVisible = { barVisible = it },
                onTap = { if (vm.openNote()) barVisible = false },
                onLongPress = {
                    if (vm.openNote(NoteEvent.LONG_PRESS_UNIT)) {
                        barVisible = false
                        voice.startFromUnit()
                    }
                },
                onLongPressRelease = voice::release,
            )
        }
        val ready = (state as? ReaderState.Ready)?.doc
        TopBar(
            visible = barVisible && note == null,
            title = ready?.title ?: "",
            language = ready?.entity?.languageOverride,
            detected = ready?.language,
            onBack = onBack,
            onLanguage = vm::setLanguage,
            onNotes = { showNotes = true },
            onSettings = onOpenSettings,
            onInfo = { showInfo = true },
            extraMenu = extraMenu,
        )
        note?.let { draft ->
            NoteSheet(
                draft = draft,
                state = noteState,
                onText = vm::editText,
                onLanguage = vm::setNoteLanguage,
                onCancel = vm::cancelNote,
                onSave = vm::saveNote,
                onDelete = vm::deleteNote,
                onSheetTop = { sheetTop = it },
                modifier = Modifier.align(Alignment.BottomCenter),
                fieldModifier = voice.fieldModifier(),
                voiceSlot = { voice.Indicator() },
                clipsSlot = { voice.Clips() },
            )
        }
        if (note == null && undo != null) {
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                    Text("Note discarded", Modifier.weight(1f), color = MaterialTheme.colorScheme.inverseOnSurface)
                    TextButton(onClick = vm::undoCancel) { Text("Undo", color = MaterialTheme.colorScheme.inversePrimary) }
                }
            }
        }
        if (showNotes) {
            NotesList(
                annotations = annotations,
                clips = clips,
                onOpen = { a ->
                    showNotes = false
                    val unit = vm.unitOf(a)
                    if (unit != null && a.status == AnchorStatus.ANCHORED) {
                        vm.select(unit.first, unit.second)
                        focusRequest = unit
                    } else {
                        vm.openExisting(a)
                    }
                },
                onClose = { showNotes = false },
            )
        }
        if (showInfo && ready != null) InfoDialog(ready, annotations.size) { showInfo = false }
    }
}

/** Accumulates user scroll (for hysteresis) and decides top-bar visibility. */
private class ScrollTracker(private val hidePx: Float, private val showPx: Float) : NestedScrollConnection {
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

/** Viewport geometry of a source span, if its chunks are laid out. */
private data class SpanBounds(val top: Float, val bottom: Float)

private fun boundsOf(span: Span, doc: LoadedDocument, list: LazyListState, layouts: Map<Int, TextLayoutResult>): SpanBounds? {
    val info = list.layoutInfo
    fun yOf(offset: Int, bottom: Boolean): Float? {
        val ci = RawChunks.chunkAt(doc.chunks, offset)
        val item = info.visibleItemsInfo.firstOrNull { it.index == ci } ?: return null
        val layout = layouts[ci] ?: return null
        val local = (offset - doc.chunks[ci].start).coerceIn(0, layout.layoutInput.text.length)
        val line = layout.getLineForOffset(local)
        val y = if (bottom) layout.getLineBottom(line) else layout.getLineTop(line)
        return item.offset + y - info.viewportStartOffset
    }
    val top = yOf(span.start, bottom = false) ?: return null
    val bottom = yOf((span.end - 1).coerceAtLeast(span.start), bottom = true) ?: return null
    return SpanBounds(top, bottom)
}

@Composable
private fun RawReader(
    vm: ReaderViewModel,
    doc: LoadedDocument,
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
    val layouts = remember(doc) { HashMap<Int, TextLayoutResult>() }
    val tracker = remember { ScrollTracker(hidePx = with(density) { 24.dp.toPx() }, showPx = with(density) { 12.dp.toPx() }) }
    tracker.onBarVisible = onBarVisible
    var programmatic by remember { mutableStateOf(false) }
    var scrollJob by remember { mutableStateOf<Job?>(null) }
    val noteOpen = note != null
    val currentNoteOpen by rememberUpdatedState(noteOpen)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnRelease by rememberUpdatedState(onLongPressRelease)

    LaunchedEffect(density) { vm.setHysteresisPx(with(density) { 4.dp.toPx() }) }

    // Cross-fade between the previous and the current selection (SPEC.md: 120 ms).
    val fade = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(Selection()) }
    var current by remember { mutableStateOf(Selection()) }
    LaunchedEffect(selectionState.value) {
        previous = current
        current = selectionState.value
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

        /** Brings [offset] (a source offset) onto the focus line. */
        fun scrollToOffset(offset: Int) {
            val chunkIndex = RawChunks.chunkAt(doc.chunks, offset)
            val chunk = doc.chunks[chunkIndex]
            val layout = layouts[chunkIndex]
            val yInItem = if (layout != null) {
                val local = (offset - chunk.start).coerceIn(0, layout.layoutInput.text.length)
                val line = layout.getLineForOffset(local)
                val ls = layout.getLineStart(line)
                val le = layout.getLineEnd(line, visibleEnd = true).coerceAtLeast(ls + 1)
                val f = (local - ls).toFloat() / (le - ls)
                layout.getLineTop(line) + f * (layout.getLineBottom(line) - layout.getLineTop(line)) + 1f
            } else {
                0f
            }
            scrollJob?.cancel()
            scrollJob = scope.launch {
                programmatic = true
                try {
                    listState.animateScrollToItem(chunkIndex, yInItem.toInt())
                } finally {
                    programmatic = false
                    vm.resetHysteresis()
                }
            }
        }

        fun scrollToSentence(sentence: Int) {
            doc.sentences.getOrNull(sentence)?.let { scrollToOffset(it.start) }
        }

        // Notes list: bring the chosen unit to the focus line.
        LaunchedEffect(focusRequest) {
            val req = focusRequest ?: return@LaunchedEffect
            val s = doc.sentences.getOrNull(req.first)
            if (s != null) {
                val w = req.second?.let { s.words.getOrNull(it) }
                scrollToOffset(w?.start ?: s.start)
            }
            onFocusDone()
        }

        // At rest, the selection settles on the sentence under the focus line.
        LaunchedEffect(doc, focusPx) {
            snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                if (scrolling || programmatic || doc.sentences.isEmpty() || currentNoteOpen) return@collect
                val info = listState.layoutInfo
                val offset = cursorAt(focusPx + info.viewportStartOffset, ListDocLayout(info, layouts, doc.chunks)) ?: return@collect
                vm.settleCursor(sentenceAt(doc.sentences, offset))
            }
        }

        // Reading cursor: every layout pass maps the focus line to a sentence.
        LaunchedEffect(doc, focusPx) {
            snapshotFlow { listState.layoutInfo }.collect { info ->
                if (programmatic || doc.sentences.isEmpty() || currentNoteOpen) return@collect
                val y = focusPx + info.viewportStartOffset
                val offset = cursorAt(y, ListDocLayout(info, layouts, doc.chunks)) ?: return@collect
                vm.onCursor(tracker.position, sentenceAt(doc.sentences, offset))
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
            val target = note?.target ?: return@LaunchedEffect
            if (sheetTop <= 0f) return@LaunchedEffect
            val b = boundsOf(target.span, doc, listState, layouts) ?: return@LaunchedEffect
            val gap = with(density) { 16.dp.toPx() }
            val available = sheetTop - gap - statusTop
            val delta = if (b.bottom - b.top > available) b.top - statusTop else b.bottom - (sheetTop - gap)
            if (kotlin.math.abs(delta) > 1f) {
                programmatic = true
                try {
                    listState.animateScrollBy(delta)
                } finally {
                    programmatic = false
                }
            }
        }

        val quiet = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        val textColor = MaterialTheme.colorScheme.onSurface
        val primary = MaterialTheme.colorScheme.primary
        val tertiary = MaterialTheme.colorScheme.tertiary
        val style = MaterialTheme.typography.bodyLarge.copy(
            color = textColor,
            lineHeight = 1.5.em,
            fontFamily = if (settings.rawMonospace) FontFamily.Monospace else MaterialTheme.typography.bodyLarge.fontFamily,
        )
        val markupByChunk = remember(doc) { markupPerChunk(doc) }
        val notesByChunk = remember(doc, annotations) { annotationsPerChunk(doc, annotations) }

        Box(
            Modifier
                .fillMaxSize()
                .nestedScroll(tracker)
                .pointerInput(doc) {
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
                        while (true) {
                            val event = if (axis == null && !longPressed) {
                                val remaining = longPressMs - (android.os.SystemClock.uptimeMillis() - downAt)
                                if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Initial) } else null
                            } else {
                                awaitPointerEvent(PointerEventPass.Initial)
                            }
                            if (event == null) {
                                // Long-press timeout with no movement: voice note while held.
                                if (!stoppedFling && !currentNoteOpen && doc.sentences.isNotEmpty()) {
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
                                } else if (axis == null && !stoppedFling && !currentNoteOpen && doc.sentences.isNotEmpty()) {
                                    currentOnTap()
                                }
                                break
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
                                when (axis) {
                                    DragAxis.HORIZONTAL -> {
                                        if (currentNoteOpen || doc.sentences.isEmpty()) break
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
                                        break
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
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = topPad, bottom = bottomPad),
            ) {
                itemsIndexed(doc.chunks, key = { i, _ -> i }) { index, chunk ->
                    val text = remember(doc, index, quiet) { annotate(doc.source, chunk, markupByChunk[index], quiet) }
                    BasicText(
                        text = text,
                        style = style,
                        onTextLayout = { layouts[index] = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .drawBehind {
                                val layout = layouts[index] ?: return@drawBehind
                                val f = fade.value
                                val radius = 4.dp.toPx()
                                val pad = 2.dp.toPx()
                                val under = 2.dp.toPx()
                                val selectedSpan = selectedSpan(doc.sentences, current)
                                drawNotes(layout, chunk, notesByChunk[index].orEmpty(), selectedSpan, tertiary, radius, pad)
                                drawSelection(layout, chunk, doc.sentences, previous, primary, 1f - f, radius, pad, under)
                                drawSelection(layout, chunk, doc.sentences, current, primary, f, radius, pad, under)
                            },
                    )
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

private fun selectedSpan(sentences: List<Sentence>, selection: Selection): Span? {
    val s = sentences.getOrNull(selection.sentence) ?: return null
    val pos = selection.word
    val w = pos?.let { sentences.getOrNull(it.sentence)?.words?.getOrNull(it.word) }
    return w?.span ?: s.span
}

/** Annotated spans: tertiary at 7 % and a 4 dp gutter dot, solid when the unit is selected. */
private fun DrawScope.drawNotes(
    layout: TextLayoutResult,
    chunk: Span,
    notes: List<Span>,
    selected: Span?,
    tertiary: Color,
    radius: Float,
    pad: Float,
) {
    for (n in notes) {
        drawRangeHighlight(layout, n.start - chunk.start, n.end - chunk.start, tertiary.copy(alpha = 0.07f), radius, pad)
        if (n.start < chunk.start || n.start > chunk.end) continue
        val local = (n.start - chunk.start).coerceIn(0, layout.layoutInput.text.length)
        val line = layout.getLineForOffset(local)
        val cy = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
        val cx = -10.dp.toPx()
        val r = 2.dp.toPx()
        if (selected != null && selected == n) {
            drawCircle(tertiary, r, Offset(cx, cy))
        } else {
            drawCircle(tertiary, r, Offset(cx, cy), style = Stroke(width = 1.dp.toPx()))
        }
    }
}

private fun DrawScope.drawSelection(
    layout: TextLayoutResult,
    chunk: Span,
    sentences: List<Sentence>,
    selection: Selection,
    primary: Color,
    alpha: Float,
    radius: Float,
    pad: Float,
    underline: Float,
) {
    if (alpha <= 0.01f) return
    val sentence = sentences.getOrNull(selection.sentence) ?: return
    if (sentence.end <= chunk.start || sentence.start > chunk.end) return
    drawRangeHighlight(
        layout, sentence.start - chunk.start, sentence.end - chunk.start,
        primary.copy(alpha = 0.10f * alpha), radius, pad,
    )
    val pos = selection.word ?: return
    val word = sentences.getOrNull(pos.sentence)?.words?.getOrNull(pos.word) ?: return
    drawRangeHighlight(
        layout, word.start - chunk.start, word.end - chunk.start,
        primary.copy(alpha = 0.22f * alpha), radius, pad,
        underlineColor = primary.copy(alpha = alpha), underlinePx = underline,
    )
}

/** Markup spans clipped to each chunk, in chunk-local offsets. */
private fun markupPerChunk(doc: LoadedDocument): List<List<Span>> {
    val markup = doc.document?.markup.orEmpty()
    return doc.chunks.map { chunk ->
        markup.filter { it.end > chunk.start && it.start < chunk.end }
            .map { Span(maxOf(it.start, chunk.start) - chunk.start, minOf(it.end, chunk.end) - chunk.start) }
    }
}

/** Anchored annotation spans (source offsets) per chunk they touch. */
private fun annotationsPerChunk(doc: LoadedDocument, annotations: List<Annotation>): Map<Int, List<Span>> {
    val out = HashMap<Int, MutableList<Span>>()
    for (a in annotations) {
        if (a.status != AnchorStatus.ANCHORED) continue
        val span = a.target.span
        if (span.end > doc.source.length) continue
        val first = RawChunks.chunkAt(doc.chunks, span.start)
        val last = RawChunks.chunkAt(doc.chunks, (span.end - 1).coerceAtLeast(span.start))
        for (i in first..last) out.getOrPut(i) { ArrayList() } += span
    }
    return out
}

/** Raw source of a chunk with Markdown punctuation in a quieter colour (SPEC.md → Raw review). */
private fun annotate(source: String, chunk: Span, markup: List<Span>, quiet: Color): AnnotatedString = buildAnnotatedString {
    append(source, chunk.start, chunk.end)
    for (m in markup) addStyle(SpanStyle(color = quiet), m.start, m.end)
}

@Composable
private fun TopBar(
    visible: Boolean,
    title: String,
    language: String?,
    detected: String?,
    onBack: () -> Unit,
    onLanguage: (String?) -> Unit,
    onNotes: () -> Unit,
    onSettings: () -> Unit,
    onInfo: () -> Unit,
    extraMenu: @Composable (close: () -> Unit) -> Unit,
) {
    val offset by animateFloatAsState(if (visible) 0f else -1f, tween(180), label = "bar")
    var menu by remember { mutableStateOf(false) }
    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationY = offset * size.height },
    ) {
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("‹", style = MaterialTheme.typography.headlineSmall) }
            Text(
                title,
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
            )
            // Language: Auto (guess) → EN → HU → Auto.
            val label = when (language) {
                null -> "Auto·${(detected ?: "en").uppercase()}"
                else -> language.uppercase()
            }
            TextButton(onClick = {
                onLanguage(
                    when (language) {
                        null -> "en"
                        "en" -> "hu"
                        else -> null
                    },
                )
            }) { Text(label) }
            Box {
                TextButton(onClick = { menu = true }) { Text("⋮", style = MaterialTheme.typography.titleLarge) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Notes") }, onClick = { menu = false; onNotes() })
                    extraMenu { menu = false }
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; onSettings() })
                    DropdownMenuItem(text = { Text("Document info") }, onClick = { menu = false; onInfo() })
                }
            }
        }
    }
}

@Composable
private fun InfoDialog(doc: LoadedDocument, notes: Int, onDismiss: () -> Unit) {
    val words = doc.sentences.sumOf { it.words.size }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(doc.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${doc.source.length} characters · ${doc.sentences.size} sentences · $words words · $notes notes")
                Text("Language: ${doc.language}${if (doc.entity.languageOverride == null) " (guessed)" else " (set by you)"}")
                Text("Segmentation: ${doc.buildMs} ms")
                Text(
                    if (doc.entity.localPath != null) "Stored as a copy in the app" else "Opened from its original location",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
}
