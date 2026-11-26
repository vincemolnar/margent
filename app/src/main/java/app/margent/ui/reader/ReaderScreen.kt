package app.margent.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemGestures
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
import app.margent.core.model.Sentence
import app.margent.core.model.Span
import app.margent.settings.ReaderSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun ReaderScreen(
    vm: ReaderViewModel,
    settings: ReaderSettings,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var barVisible by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        when (val s = state) {
            ReaderState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is ReaderState.Failed -> Text(
                "Cannot open this document: ${s.message}",
                Modifier.align(Alignment.Center).padding(24.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            is ReaderState.Ready -> RawReader(vm, s.doc, settings, onBarVisible = { barVisible = it })
        }
        val ready = (state as? ReaderState.Ready)?.doc
        TopBar(
            visible = barVisible,
            title = ready?.title ?: "",
            language = ready?.entity?.languageOverride,
            detected = ready?.language,
            onBack = onBack,
            onLanguage = vm::setLanguage,
            onSettings = onOpenSettings,
            onInfo = { showInfo = true },
        )
        if (showInfo && ready != null) InfoDialog(ready) { showInfo = false }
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

@Composable
private fun RawReader(vm: ReaderViewModel, doc: LoadedDocument, settings: ReaderSettings, onBarVisible: (Boolean) -> Unit) {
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
    val currentSettings by rememberUpdatedState(settings)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewportPx = constraints.maxHeight.toFloat()
        val focusPx = viewportPx * settings.focusFraction
        val topPad = with(density) { focusPx.toDp() }
        val bottomPad = with(density) { (viewportPx - focusPx).toDp() }

        /** Brings [sentence] onto the focus line (word mode crossing sentences). */
        fun scrollToSentence(sentence: Int) {
            val s = doc.sentences.getOrNull(sentence) ?: return
            val chunkIndex = RawChunks.chunkAt(doc.chunks, s.start)
            val chunk = doc.chunks[chunkIndex]
            val layout = layouts[chunkIndex]
            val yInItem = if (layout != null) {
                val local = (s.start - chunk.start).coerceIn(0, layout.layoutInput.text.length)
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

        // Reading cursor: every layout pass maps the focus line to a sentence.
        LaunchedEffect(doc, focusPx) {
            snapshotFlow { listState.layoutInfo }.collect { info ->
                if (programmatic || doc.sentences.isEmpty()) return@collect
                val y = focusPx + info.viewportStartOffset
                val offset = cursorAt(y, ListDocLayout(info, layouts, doc.chunks)) ?: return@collect
                vm.onCursor(tracker.position, sentenceAt(doc.sentences, offset))
            }
        }

        val quiet = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        val textColor = MaterialTheme.colorScheme.onSurface
        val primary = MaterialTheme.colorScheme.primary
        val style = MaterialTheme.typography.bodyLarge.copy(
            color = textColor,
            lineHeight = 1.5.em,
            fontFamily = if (settings.rawMonospace) FontFamily.Monospace else MaterialTheme.typography.bodyLarge.fontFamily,
        )
        val markupByChunk = remember(doc) { markupPerChunk(doc) }

        Box(
            Modifier
                .fillMaxSize()
                .nestedScroll(tracker)
                .pointerInput(doc) {
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // Leave the system back-gesture edges alone (SPEC.md → Word mode).
                        if (down.position.x < edgeLeft || down.position.x > size.width - edgeRight) return@awaitEachGesture
                        if (doc.sentences.isEmpty()) return@awaitEachGesture
                        val s = currentSettings
                        val acc = StepAccumulator(s.stepDp * density.density, s.leftIsForward)
                        var axis: DragAxis? = null
                        var total = Offset.Zero
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.position - change.previousPosition
                            total += delta
                            if (axis == null) {
                                axis = DragClassifier.classify(total.x, total.y, slop)
                                when (axis) {
                                    DragAxis.HORIZONTAL -> {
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

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSelection(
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
    onSettings: () -> Unit,
    onInfo: () -> Unit,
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
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; onSettings() })
                    DropdownMenuItem(text = { Text("Document info") }, onClick = { menu = false; onInfo() })
                }
            }
        }
    }
}

@Composable
private fun InfoDialog(doc: LoadedDocument, onDismiss: () -> Unit) {
    val words = doc.sentences.sumOf { it.words.size }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(doc.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${doc.source.length} characters · ${doc.sentences.size} sentences · $words words")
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

