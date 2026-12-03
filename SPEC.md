# Margent — Android sentence-focus review app

Feasibility review and implementation spec · 26 Nov 2026

## Feasibility verdict

Everything described is buildable with Claude Code, and nothing needs a paid API. The real engineering cost is not voice: it is keeping rendered Markdown, raw source and annotations aligned through edits. Voice is a device-dependent risk that a one-day spike (milestone M0) retires before anything else is built.

| Feature | Verdict | Why |
| --- | --- | --- |
| Sentence follows scroll | Feasible | Compose text layout exposes line geometry. Needs a scroll-to-character mapping so short sentences sharing one line are each selectable (see Reading mode). |
| Horizontal word stepping | Feasible | Axis-locked drag. Must stay clear of the system back-gesture edges. |
| Keyboard notes | Feasible | Standard IME insets plus a bottom sheet. |
| Hold-to-dictate, EN + HU, free | Likely; device-dependent | Android's `SpeechRecognizer` is free to call. Whether Hungarian runs on-device on your phone is checked at runtime via [`RecognitionSupport`](https://developer.android.com/reference/android/speech/RecognitionSupport). The docs warn the default implementation [likely streams audio to remote servers](https://developer.android.com/reference/android/speech/SpeechRecognizer). |
| Keep audio while transcribing | Feasible on Android 13+ | API 33 added [`EXTRA_AUDIO_SOURCE`](https://developer.android.com/sdk/api_diff/33/changes/android.speech.RecognizerIntent): the app owns the microphone and feeds the recognizer, so one take yields both audio and text. |
| Audio-only fallback | Feasible | Trivial with `AudioRecord` + `MediaCodec`. |
| Offline transcription fallback | Feasible, not live | whisper.cpp runs on Android. Stock Whisper small is weak on Hungarian (46.8% WER); a [Hungarian fine-tune](https://huggingface.co/SubZtep/whisper-small-hu) reaches 15.6% WER / 3.3% CER. Text appears only after release. |
| Annotate rendered and raw Markdown | Feasible; main cost | Needs a parser with source offsets on every node plus a custom renderer. Markwon or a WebView would lose the mapping. |
| Edit mode with surviving notes | Feasible; needs care | Quote + position anchors with fuzzy re-anchoring. |
| JSON + zip export | Feasible | Standard library zip. |

## Changes I recommend to the original idea

The concept holds up; these nine changes fix gaps that would bite in daily use.

1. **Reading cursor, not "sentence at the middle".** With a purely geometric rule, two short sentences on the same line can never be selected separately, and the first and last sentences never reach mid-screen. Fix: map scroll position to a character offset (the cursor sweeps left to right across a line as that line scrolls past the focus line), and pad the content top and bottom by the focus-line distance.
2. **Hysteresis.** Switch sentence only after the cursor has been inside the new sentence for 4 dp of scroll; otherwise the highlight flickers at boundaries during slow scrolling.
3. **Keep audio and transcript, not either/or.** Recognition will mangle technical terms and Hungarian suffixes. The audio is ground truth and costs about 0.25 MB per minute at 32 kbps mono AAC. Default on, switchable off.
4. **A tap that stops a fling is not a note tap.** Otherwise every attempt to stop scrolling opens the keyboard.
5. **Release waits for the final result.** On finger release, call `stopListening()` and keep the sheet in a "finishing…" state for up to 2 s until the final transcript lands; Save is disabled until then.
6. **Language per note, from a dropdown of the major languages** (see Language below; originally EN / HU). Default from the document's detected language, then last used. Android 14's automatic language switch is an experiment flag, not a dependency.
7. **One note per span, overlaps allowed.** A sentence note and a word note inside it may coexist. Tap opens the note for the exact currently selected unit. (Your spec said "sentence or line"; "line" meant word.)
8. **Code blocks and tables are units too.** A code block is one sentence with one word per line. A table row is a sentence and each cell a word (decided 27 Nov 2026, replacing the earlier "small table = one sentence" rule).
9. **Export as a W3C Web Annotation subset.** Its quote + position selectors are exactly the robust anchoring this app needs anyway, and the result is readable by existing tooling. Include a snapshot of the document in the zip: offsets are meaningless without the text they point into.

## Platform and stack

Kotlin + Jetpack Compose, minSdk 33 (Android 13), single-activity app, no network permission needed except for optional model download.

| Concern | Choice | Reason |
| --- | --- | --- |
| UI | Jetpack Compose, Material 3, dynamic colour | `TextLayoutResult` gives per-line geometry for highlights and the cursor. |
| Markdown parser | `org.jetbrains:markdown` (GFM flavour) | Start/end source offsets on every AST node, tables included. Fallback: commonmark-java with `IncludeSourceSpans.BLOCKS_AND_INLINES`. |
| Rendering | Own renderer: `LazyColumn` of blocks, each a `BasicText` with an `AnnotatedString` | Keeps an exact rendered-to-source offset map. No Markwon, no WebView. |
| Images | Coil 3 | Relative paths resolved against the document's folder when a tree URI is granted; otherwise placeholder. |
| Segmentation | `android.icu.text.BreakIterator` (sentence + word) + post-pass rules | Built in, locale-aware for any language; post-pass rules for `en`, `hu`, and `de`. |
| Persistence | Room | Documents, annotations, clips. |
| File access | Storage Access Framework, persistable URI permissions; `ACTION_VIEW` / `ACTION_SEND` intent filters for `text/markdown`, `text/plain` | Open from Files, Drive, Obsidian etc.; write back in edit mode. |
| Speech | `SpeechRecognizer` (on-device preferred), audio injected via `EXTRA_AUDIO_SOURCE` | Free; live partial results. |
| Audio | `AudioRecord` 16 kHz mono PCM → `MediaCodec` AAC → `.m4a` | One capture feeds both file and recognizer. |
| Offline STT fallback | whisper.cpp via JNI, optional module, model downloaded on demand | Only if M0 shows the system recognizer is inadequate. |
| Fuzzy anchoring | diff-match-patch (Java port) | `match_main` for re-anchoring quotes. |
| Serialization / export | kotlinx.serialization, `java.util.zip`, `FileProvider` | — |

Target device: Samsung Galaxy S23 Ultra on Android 16 (targetSdk 36). compileSdk is 37.2, because current AndroidX releases (Compose 1.12+, core 1.19+, lifecycle-compose 2.11+) require compileSdk 37.1 or newer; this changes only which APIs compile, not runtime behaviour, and lint's NewApi check guards against calling API 37 methods. Every API in this spec is available on the target device, including Android 14's automatic language switch.

**Document sources.** Everything goes through the Storage Access Framework; no cloud SDKs.

| Source | How it is opened | Edit-mode save | Relative images |
| --- | --- | --- | --- |
| Phone storage / Downloads | Open file, or Open folder (tree URI) | Yes | Yes, with Open folder |
| Git checkout on phone | Open folder on the repo directory; the checkout must live in shared storage (e.g. `Documents/`), not in the git app's private folder | Yes; the app never runs git, commit with your git app | Yes |
| Google Drive | Open file via the Drive document provider | Only if the provider reports `FLAG_SUPPORTS_WRITE`; otherwise Save as copy | No; placeholder shown |
| OneDrive | Open file via the OneDrive document provider | Same rule as Drive | No; placeholder shown |

The start screen lists recent documents; each keeps its persisted URI permission.

## Document model and segmentation

Units are computed once, in source coordinates, from the AST; both the rendered and the raw view highlight the same units, so an annotation is identical in either view.

**Pipeline:** source string → AST with offsets → render model (blocks, each with rendered text and a piecewise offset map rendered→source) → unit list. A `Unit` is `{kind: SENTENCE | WORD, srcStart, srcEnd, renderedRanges}`; each sentence owns an ordered list of word units. All internal offsets are UTF-16 indices into the source string; export converts to code points.

| Markdown element | Sentence unit | Word units |
| --- | --- | --- |
| Paragraph, list item, blockquote | ICU sentences within the block | ICU words |
| Heading | Whole heading | ICU words |
| Fenced / indented code block | Whole block | One per line |
| Table (GFM, and HTML `<table>`) | Each row, header included | One per cell |
| Block image (image alone in its paragraph) | The image | None |
| Inline image, inline code span, autolink, inline math | Part of its sentence | One word each |
| Link | Part of its sentence | Words of the link text |
| HTML block, math block | Whole block | One per line (math: per formula line, `\begin`/`\end` lines and trailing `\\` excluded) |
| Footnote reference `[^n]` | Part of its sentence | One word (the label) |
| Footnote definition `[^n]: …` | Like a paragraph; `[^n]:` is markup | ICU words (a URL-only definition: the URL) |
| HTML block made only of layout wrappers (`<div …>`, `</div>`, `<p>`, `<center>`…) | Skipped (markup) | — |
| Thematic break, blank lines | Skipped | — |
| YAML front matter (`---` on line 1, closed by `---` or `...`, every line in between YAML-shaped: key, list item, comment, indented or blank) | Skipped in rendered view; one unit in raw view | One per line |

Plain `.txt`: paragraphs split on blank lines, then ICU sentences and words.

**Word units** are ICU word-iterator segments whose rule status is not `WORD_NONE` (letters, numbers, ideographs); punctuation and spaces are never units. Hyphenated compounds stay one word.

**Sentence post-pass (required, ICU alone gets these wrong):**

- Ordinals (Hungarian and German documents): a digit run followed by `.` is not a sentence end when the next word starts lowercase or is a month name of that language: `2026. november 26.`, `a 3. fejezetben`, `am 3. Oktober`.
- Abbreviation lists, case-insensitive, extensible in settings. The English list applies to every document (citations and figure references appear in any language); the others only to documents in their language. English: e.g., i.e., etc., vs., cf., Fig., Eq., Sec., Dr., Mr., Ms., No. Hungarian: pl., stb., ill., kb., ún., ld., vö., dr., Kft., Zrt., Bt., u., sz., ford., szerk. German: z. B., d. h., u. a., u. U., z. T., usw., bzw., ca., vgl., evtl., ggf., inkl., bspw., sog., Nr., S., Abb., Tab., Kap., Bd., Hrsg., Jh., Mio., Mrd., St., Str., Hr., Fr., Prof., Dr., Dipl., Ing., and a few more (`z.` and `u.` alone, because ICU breaks after them before a capital). ICU's own abbreviation data (`ss=standard`) is not used: for German it joins real sentences. Exception: "etc.", "stb.", and "usw." often end a sentence, so after them a break is kept when the next word starts with a capital ("…körte stb. A Kft. is." is two sentences). "No." counts as an abbreviation only before a number ("No. 5"); otherwise it is the answer "No." and ends a sentence.
- Word units map tightly to source: a word never includes surrounding markup (`**`, backticks, link syntax), while a sentence does. Backslash escapes belong to the escaped character. A number and its suffix joined by `%-` or `°-` ("30%-kal") is one word, like hyphenated compounds.
- No break inside inline code, links, inline math, URLs, decimals or version strings (`v2.0`, `3.14`).
- A Markdown hard line break does not end a sentence; a blank line or block boundary always does.
- Sentence segmentation locale: per document, from a language guess, overridable in the top bar (see Language under Speech recognition): Android's on-device language detector (`TextClassifier.detectLanguage`, no network) on a sample of the prose (code and math removed), accepted at confidence 0.5 or more; otherwise the letter heuristic (share of `őű` and other Hungarian-specific letters over a threshold → Hungarian, else English).

Segmentation and render-model building run off the main thread; target a 1 MB source in under 500 ms on a mid-range phone.

## Reading mode

The selection is a pure function of scroll position (sentence mode) or of horizontal drag steps (word mode); it is never set by touching text directly.

**Focus line.** A horizontal line at 50% of the viewport height (setting: 35–65%). Content gets top and bottom padding equal to the focus line's distance from each edge, so the first and last sentence can reach it.

**Reading cursor (sentence mode).** Each frame, map the focus line to a source offset, then select the sentence containing it:

```kotlin
// pure function, unit-tested on the JVM
fun cursorAt(focusY: Float, layout: DocLayout): Int {
    val line = layout.visualLineAt(focusY)            // in content coordinates
    val f = ((focusY - line.top) / line.height).coerceIn(0f, 1f)
    val r = line.startRendered + (f * (line.endRendered - line.startRendered)).roundToInt()
    return line.block.toSource(r)                     // rendered -> source offset
}
// gaps between blocks map to the nearest preceding unit; images/tables map to their unit
```

This gives every sentence a slice of scroll proportional to its length on that line, so short sentences sharing a line are each selected in turn. Apply 4 dp hysteresis before switching. When scrolling comes to rest, the selection settles on the cursor's sentence at once: a fling passes sentences faster than 4 dp each and can stop abruptly at the end of the document, so hysteresis applies only while moving. Programmatic scrolls (word mode crossing sentences, bring-into-view) set a flag that suppresses cursor updates until the animation ends.

**Word mode.**

- Entered by a drag whose horizontal travel exceeds touch slop and `|dx| > 1.5 × |dy|`. Drag left = next word, drag right = previous word, like turning pages (direction is a setting). The first step selects the sentence's first word (dragging left) or last word (dragging right).
- One word step per 24 dp of horizontal travel (setting: 16–40 dp). No fling; discrete steps only.
- Past the last word, continue into the next sentence's first word and smoothly scroll so that sentence sits on the focus line; symmetric at the start.
- Exit: the next vertical drag beyond touch slop returns to sentence mode; the selected sentence becomes the one containing the current word, with no jump.
- Ignore drags that start inside `WindowInsets.systemGestures` so the back gesture keeps working.
- Inside a table in the rendered view, horizontal drag still steps cells; a table is never scrolled sideways by hand. A table counts as **too wide** when its columns cannot sit side by side without breaking a word (each column needs its longest word plus cell padding). A table that fits is a wrapped grid. A too-wide table is laid out by Settings → Appearance → Wide tables:
  - **Cards** (default): one card per row; the first cell is the card's title, and each other non-empty cell is a line "column header: value". The header row is a card listing the column names. Units are unchanged (row = sentence, cell = word).
  - **Grid that follows the selection**: the grid at its natural width, first column pinned; it starts at the first columns and pans sideways by itself (animated) whenever the selected cell is out of view, all rows of the table together.

**Range selection** (Settings → Reading, off by default).

- While one finger scrolls or steps words, a second finger that touches the screen and stays still (within twice the touch slop) holds a range: the sentence selected when it landed is the anchor, and from then on the selection is every sentence from the anchor to the sentence on the focus line (or the word-step position), in either direction. Ranges are whole sentences at both ends and may cross blocks (a paragraph and the table after it).
- When the resting finger lifts, the range stays selected and frozen: tap opens a note on the whole range, long press a voice note. The next ordinary drag collapses it to the sentence at the range's moving end, and reading continues from there.
- A resting finger that moves (two-finger scroll or pinch) ends the hold. A gesture in which a range was held never also counts as a tap or long press.
- A range note is a SENTENCE-kind annotation whose span covers several sentences; the sheet shows "N sentences". In annotated Markdown, a range note inside one paragraph or heading is inline; one that crosses blocks goes to the end list as a "Passage" with its line range, first line, and last line.

**Taps.**

- Tap (no movement past slop, released before the long-press timeout, and not the touch that stopped a fling) → keyboard note on the selected unit.
- Long press (system timeout, default ≈ 400 ms) → voice note while held. Movement after the long press fires is ignored.

**Highlight styling** (Material 3 colour roles, light and dark):

| State | Style |
| --- | --- |
| Selected sentence | `primary` at 10% alpha, per-line rounded rects (4 dp) |
| Selected word | `primary` at 22% alpha + 2 dp underline; its sentence keeps the 10% tint |
| Annotated span (not selected) | `tertiary` at 7% alpha + a 4 dp dot in the left gutter |
| Annotated and selected | Selection tint over annotation tint; gutter dot turns solid |
| Orphaned annotation | Not shown in text; listed under "Detached notes" |

The tints above are multiplied by Settings → Highlight strength (1–4×, default 2×: the base values proved too faint on the phone), capped at 85 %. Settings → Appearance also sets the selection and note colours (theme colours by default), the theme (system, light, dark) and the reading text size (80–160 %, reading text only). Highlight changes cross-fade over 120 ms. Haptics: a light segment tick per word step; none on sentence change by default.

**Chrome.** A top bar of icons (back, file name, Edit, Rendered/Raw switch showing the view a tap switches to, the document language as a flag marked "auto" when guessed, opening the language dropdown with "Auto" first, overflow: Notes list, Share review, Export, Import, Settings, Document info) that hides on scroll and returns on a short upward scroll. The Notes list shows all annotations in document order; tapping one scrolls its unit to the focus line and selects it.

## Note mode

Note mode freezes the selection and turns scrolling into plain viewing; Save or Cancel returns to reading with the same unit selected.

**The note sheet** sits at the bottom, above the keyboard when it is open (`WindowInsets.ime`). Top to bottom:

- An excerpt of the target unit (first 80 characters, one line, quiet text), with the unit kind (Sentence / Word / Table / Image).
- The note text field, 1–6 lines, scrolling beyond that. Partial voice results appear inline in a quieter colour until finalised.
- Clip list, if any: play/pause, duration, delete; the clip's transcript shown beneath it in small text.
- A row with the note's language as a flag (opening the language dropdown), a mic state indicator, and Cancel / Delete / Save as icons (✕, bin, ✓; Delete only for an existing note). For left- or right-hand use, swiping that row towards a side moves the buttons there (Save nearest the edge) and the flags to the other side; Settings → Appearance has the same choice.

**Behaviour:**

- On open, scroll so the target unit's bottom sits 16 dp above the sheet; if the unit is taller than the remaining space, align its top to the top of the viewport.
- While open, vertical scroll moves the view only. The highlight stays on the frozen target.
- On Save or Cancel, the scroll position from before the note opened is restored, so reading resumes with the same unit on the focus line (the sheet, the keyboard and manual scrolling may have moved the view).
- Existing note on the exact same span: its text and clips load for editing. Voice appends, separated by a space (or a newline if the existing text ends with sentence punctuation).
- Inside the sheet: tap the text field → keyboard; long-press the text field → voice append while held, cursor moved to the end.
- Save with empty text and no clips deletes the note. Cancel discards changes; Back = Cancel, with a 5-second Undo snackbar if text was typed or dictated.
- Recording and recognition stop if the app goes to background; whatever was captured is kept in the draft.

**States** (the diagram below is the contract for the UI state machine):

```mermaid
stateDiagram-v2
    state Reading {
        Sentence --> Word: horizontal drag
        Word --> Sentence: vertical drag
    }
    Reading --> Keyboard: tap
    Reading --> VoiceHeld: long press
    Keyboard --> VoiceHeld: hold field
    VoiceHeld --> Finishing: release
    Finishing --> Idle: final text (max 2 s)
    Idle --> Keyboard: tap field
    Idle --> VoiceHeld: hold field
    Keyboard --> Reading: Save / Cancel
    Idle --> Reading: Save / Cancel
```

Note mode (Keyboard, VoiceHeld, Finishing, Idle): selection frozen, scroll moves the view only. Save is disabled in Finishing.

Voice always passes through Finishing, so a note can never be saved with a half-received transcript; Keyboard and Idle accept Save or Cancel.

## Speech recognition

Primary path: the app captures the microphone itself and pipes the same audio to the system recognizer, so every voice note yields live text plus an `.m4a` clip. Fallbacks degrade gracefully and are chosen at runtime, never at build time.

**Capture pipeline (API 33+):**

1. Long press → request `RECORD_AUDIO` on first use → start `AudioRecord` (source `VOICE_RECOGNITION`, 16 kHz, mono, PCM 16-bit).
2. A capture coroutine tees each buffer to (a) a `MediaCodec` AAC encoder → `MediaMuxer` `.m4a` at 32 kbps, and (b) the write end of `ParcelFileDescriptor.createPipe()`.
3. Start the recognizer with `EXTRA_AUDIO_SOURCE` = the pipe's read end, plus `EXTRA_AUDIO_SOURCE_CHANNEL_COUNT`, `_ENCODING`, `_SAMPLING_RATE`, `EXTRA_LANGUAGE` (the note's language tag, e.g. `de-DE`), `EXTRA_PARTIAL_RESULTS = true`, `EXTRA_LANGUAGE_MODEL = FREE_FORM`.
4. Request `EXTRA_SEGMENTED_SESSION = EXTRA_AUDIO_SOURCE` so the recognizer does not end on silence while the finger is held; consume `onSegmentResults`, finish on `onEndOfSegmentedSession`. If the recognizer does not support segmented sessions, restart a new session on `onResults` while still held, appending text; the audio file stays continuous. Restart after a short delay, or by calling `startListening` again on the same recognizer: in M0, destroying the recognizer and creating a new one at once failed with `ERROR_SERVER_DISCONNECTED` about 20 ms later.
5. Release → close the pipe's write end, `stopListening()`, wait up to 2 s for final results, finalise the `.m4a`, attach clip + transcript to the draft.

**Recognizer selection** (all `SpeechRecognizer` calls on the main thread; always `destroy()`):

- If `isOnDeviceRecognitionAvailable()` and `checkRecognitionSupport()` lists the language in installed on-device languages → `createOnDeviceSpeechRecognizer()`.
- If listed as supported but not installed → offer a one-time `triggerModelDownload()`.
- Otherwise → `createSpeechRecognizer()` (usually Google, online), only if online recognition is allowed for this document (see Per-document online switch). Otherwise the transcript is deferred.
- `checkRecognitionSupport()` is not always answered: Google's speech service returns `ERROR_CANNOT_CHECK_SUPPORT` (M0). An unanswered query is not a "no". Start the session and treat `ERROR_LANGUAGE_NOT_SUPPORTED`, `ERROR_LANGUAGE_UNAVAILABLE` or `ERROR_NETWORK` before the first result as "unusable now": the clip keeps recording and the transcript is deferred (L3).

**Degradation ladder:**

| Level | Condition | Behaviour |
| --- | --- | --- |
| L1 | Recognizer accepts injected audio | Live text + clip (the target experience) |
| L2 | Recognizer ignores `EXTRA_AUDIO_SOURCE` | Recognizer owns the mic: live text, no clip |
| L3 | Offline, no on-device pack for the language, or online disallowed for this document | Clip saved, transcript pending; filled in later by deferred transcription, or by the whisper.cpp module if installed |

During a take, L2 is acted on at once: the app stops its own capture, discards the clip, and restarts the recognizer without `EXTRA_AUDIO_SOURCE` so that it owns the mic; the level is remembered per service and language, so the next take starts directly at L2. A recognizer error that arrives before any text and means "not now" (language not supported or unavailable, network or server errors) turns the take into L3: recording continues and the transcript is left pending. A take the recognizer heard but returned no text for is kept with `transcriptStatus = FAILED` ("no speech recognised"), not PENDING, so deferred transcription does not retry silence.

The app stores the detected level per language and shows it in Settings → Voice check, a screen that picks a language from the dropdown, runs the support query for it against every installed service, and offers a 5-second test dictation. L2 is detected when the pipe is never read within 1 s of `onReadyForSpeech`.

**Language.** Documents, notes, and dictation support the major languages (decided 27 Nov 2026; the app's interface stays English). Languages are BCP 47 tags (`de-AT`); older bare values (`en`, `hu`) are read as the first listed tag of that language, and the recognizer gets a bare language with its most likely region (`hu` → `hu-HU`). The dropdown (top bar, note sheet, Voice check) lists, by English name with the flag of the tag's region and the language's own name: English (US, UK), German (Germany, Austria, Switzerland), French (France, Canada), Spanish (Spain, Mexico), Portuguese (Brazil, Portugal), Italian, Dutch, Polish, Russian, Turkish, Hungarian, Chinese, Japanese, Korean, Hindi, Indonesian, Thai, and Vietnamese: the languages of Google's on-device recognizer on the target phone, plus Hungarian and Dutch. A detected or imported language outside the list is shown too. The note's language sets `EXTRA_LANGUAGE`. Default = document language, then last used per document. On API 34+, an experimental setting enables `EXTRA_ENABLE_LANGUAGE_SWITCH` with the note's and the document's languages as allowed languages, for mixed-language notes. A language the recognizer cannot do falls back to L3 (clip saved, transcript pending), as for any unavailable recognizer.

**Per-document online switch.** Document menu → "Allow online speech recognition", default on; it is stored on the document row (`allowOnlineStt`). When off, the mic in the note sheet shows a lock badge and audio never leaves the device: on-device recognition, or a pending transcript.

**Deferred transcription.** A clip recorded without a transcript (offline, no on-device pack, online disallowed, recognizer error) is saved with `transcriptStatus = PENDING`. A `WorkManager` job (network required; WorkManager adds the `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED` and `FOREGROUND_SERVICE` permissions, but no `INTERNET`) retries whenever a usable recognizer exists: it decodes the `.m4a` to 16 kHz PCM and feeds it through `EXTRA_AUDIO_SOURCE` exactly like live capture. The online path runs only if the document allows it and the device is connected. The result fills the clip's transcript and is appended to the note text, marked "(transcribed later)", for you to edit. Pending clips show a clock badge; the Notes list can filter for them.

**Samsung specifics (Galaxy S23 Ultra).** The system default recognizer can be Samsung's or Google's. The app lists installed recognition services (`queryIntentServices` with `RecognitionService.SERVICE_INTERFACE`; declare that action in the manifest's `<queries>` for package visibility). You pick one in Settings → Voice, and the app binds it with `createSpeechRecognizer(context, componentName)`. Voice check runs the support queries against each installed service. On the test phone (M0) there is no Samsung recognizer. Three services are installed: Google's speech service (`com.google.android.tts`, the system default), Android System Intelligence (`com.google.android.as`, which backs the on-device recognizer), and Claude's (`com.anthropic.claude`). Claude's service refuses other apps (`ERROR_CLIENT`, `ERROR_INSUFFICIENT_PERMISSIONS`), so Settings → Voice shows it as unavailable.

**M0 results** (Galaxy S23 Ultra, Android 16, 26 Nov 2026):

- **Online, the system default (Google) is at L1 for both `hu-HU` and `en-US`.**
  - It reads the injected pipe 140–175 ms after `onReadyForSpeech`.
  - Segmented sessions work: pauses split segments without ending the session, and `onEndOfSegmentedSession` arrives 130–185 ms after release.
  - The first partial arrives 240–500 ms after speech begins, and later partials come every 100–200 ms (median).
  - The clip length matches the hold.
- **There is no on-device Hungarian.** The on-device recognizer and Android System Intelligence list 31 downloadable languages, and Hungarian is not one of them. `en-US` is downloadable but not installed. Google's service cannot be queried; with `EXTRA_PREFER_OFFLINE` it answers `hu-HU` with `ERROR_LANGUAGE_NOT_SUPPORTED` but `en-US` with `ERROR_LANGUAGE_UNAVAILABLE`.
- **Offline (airplane mode), every recognizer fails.** Google still reads the pipe, then reports `ERROR_NETWORK`. Offline Hungarian is therefore L3 on this phone, and deferred transcription is the offline path.
- **Gate:** Hungarian reached L1, so `:whisper` is skipped until later.

**whisper.cpp module (only if M0 shows L3 for Hungarian):** a dynamic feature or separate build flavour; models downloaded on demand to app storage: a Hungarian fine-tuned small model for `hu`, `base.en` or `small.en` for English. Transcription runs in a foreground service after release; text replaces the clip's placeholder transcript when done.

## Annotation storage and anchoring

Each annotation stores both a position and a quote with context, so it survives in-app edits exactly and external edits approximately.

**Target of an annotation:** `unitKind` (SENTENCE / WORD), `start`, `end` (source UTF-16 offsets), `exact` (the quoted source text), `prefix` and `suffix` (up to 32 characters each, from the source).

**Document identity:** a document row keyed by its persisted URI, with display name, SHA-256 of the content at last open, and last-opened time. Annotations live in the app's database, not next to the file; export is the portable form.

**In-app edits (edit mode):** every text change is a `replace(range, newText)`. Annotations entirely after the range shift by the length delta; entirely before stay; overlapping ones clip to the surviving text, and are marked orphaned if nothing survives. `exact`, `prefix`, `suffix` are refreshed on save.

**External edits (hash changed on open)** — re-anchor each annotation in order, stopping at the first success:

1. Text at `[start, end)` equals `exact` → keep.
2. Exact occurrences of `exact` in the new text: pick the one whose surrounding text best matches `prefix`/`suffix`, ties broken by distance from the old `start`.
3. Fuzzy: diff-match-patch `match_main` near the old `start` (threshold 0.4); for quotes over 32 characters, match the first and last 32 characters separately and take the span between. A fuzzy span is trimmed of surrounding whitespace (a length change inside the quote can shift its edge by a character).
4. Otherwise → orphaned: kept, listed under "Detached notes", exported with `"status": "orphaned"`.

**Annotation ↔ unit matching.** A unit shows "has note" when an annotation's span equals the unit's span after trimming surrounding whitespace. A re-anchored span that no longer matches any unit is still drawn as an annotation highlight, but opens only from the Notes list. Tapping a unit always opens or creates the note for that exact unit.

**Room schema:**

| Table | Columns |
| --- | --- |
| `document` | `id` PK, `uri` unique, `displayName`, `contentSha256`, `lastOpenedAt`, `languageOverride`, allowOnlineStt, `localPath` (app-storage copy of content received with a temporary grant; `uri` is then `local:<sha256>`), `canWrite` (a persistable write permission was taken) |
| `annotation` | `id` (UUID) PK, `documentId` FK, `unitKind`, `start`, `end`, `exact`, `prefix`, `suffix`, `text`, `language`, `status` (ANCHORED / ORPHANED), `createdAt`, `modifiedAt` |
| `clip` | `id` (UUID) PK, `annotationId` FK, `fileName`, `durationMs`, `transcript`, `language`, `recognizerLevel`, transcriptStatus (DONE / PENDING / FAILED), `createdAt`, `position` |

Clips live in `filesDir/clips/<annotationId>/<clipId>.m4a`; deleting a clip or annotation deletes its files in the same transaction (delete files after commit; a startup sweep removes strays).

## Edit mode and the two review views

Three views of one source string: Rendered review, Raw review, and Edit. Switching between them keeps the current unit at the focus line.

**Rendered review.** The custom Compose renderer. Supported: CommonMark + GFM (tables, task lists, strikethrough, autolinks), fenced code with a monospace style (no syntax highlighting in v1), block and inline images, blockquotes, nested lists. Unsupported HTML is shown as its raw text in a quiet style. Task-list checkboxes are display-only.

- **Math** (`$…$`, GitLab `` $`…`$ ``, ```` ```math ```` fences) is drawn as styled Unicode text, with no TeX engine and no dependency: Greek letters, operators, relations, arrows, and set and logic symbols become their characters; Latin variables are italic; `^` and `_` become superscript and subscript styles; `\mathsf`, `\mathit`, `\mathbf`, `\mathrm`, and `\text` become text styles; `\mathbb` and `\mathcal` use the Unicode double-struck and script alphabets; `\vec{x}` is bold (ISO 80000-2), because the combining arrow collides with neighbouring glyphs; `\frac{a}{b}` is `a/b`; `\stackrel{?}{=}` puts the annotation as a superscript; an unknown command shows its name. A formula is one word, mapped to its LaTeX. Display math is centred, one line per formula line.
- **Inline HTML**: `<sup>`, `<sub>`, `<strong>`/`<b>`, `<em>`/`<i>`, `<code>`, `<s>`, `<a href>`, `<br>`, and `<span>` with `class="smallcaps"`, a `math` class, or a CSS `color` render as those styles, the tags as nothing. Named colours use readable mid tones; `nt`-prefixed names (`ntred`, `ntgreen`) count as the plain colour. Other tags stay visible in the quiet raw style.
- **HTML tables** render like GFM tables. Only the outermost `<tr>`/`<td>`/`<th>` count; a nested table's cells become text inside its cell. Empty cells are kept, so columns line up. Column widths follow content: the square root of each column's longest cell text (2 to 60 characters).
- **Footnotes**: a reference renders as a superscript label; a definition renders as a small paragraph with its label in the gutter. `[text]` is a link only when a definition for `text` exists; otherwise it stays as typed.
- **Figures and images** (Coil 3 with `coil-svg`; no network module, so web images show a placeholder): a block image's source is a path relative to the document, a `data:` URI, an inline `<svg>` (an HTML block, or a one-line SVG paragraph), or a lone `<img src>` HTML block. Relative paths resolve only inside a document opened from a zip (unpacked into `files/docs/bundles/<sha of the zip>/`; the main document is the only `.md`, else the shallowest, README or index first; paths leaving the bundle are refused; at most 5,000 entries and 200 MB). Pictures sit on a white card (figures are often dark lines on transparency) with an expand button that opens a full-screen viewer (pinch-zoom 1–8× and pan, decoded at three screen widths). A non-image file referenced with image syntax (`![](models/x.kerml)`) is shown as a monospace listing of its text (up to 256 KB). Inline images keep their placeholder glyph. TikZ is not rendered on the device. Zips open from the picker, "Open with", and sharing; a zip document's overflow menu has "Save as zip…". Fonts embedded in an SVG (`@font-face` with data URIs) are not used; its text falls back to a system face. The expand button takes its own tap: the reader opens a note only when no element inside the content consumed the release.

**Raw review.** The source text in the reading font (monospace optional), Markdown punctuation in a quieter colour, soft-wrapped. Same units, same highlights; a sentence's highlight covers its markup characters too.

**Edit mode.**

- A full-screen `BasicTextField` on the source, using the `TextFieldState` API, with undo/redo and an optional monospace font.
- Annotated spans keep their faint tint (via an output transformation); no sentence selection, no note gestures.
- Annotation offsets are transformed live on every change (see anchoring).
- Save writes back through SAF (`openOutputStream(uri, "wt")`). Before writing, re-hash the file on disk; if it changed since open, offer Overwrite / Save as copy / Cancel.
- Leaving edit mode with unsaved changes prompts Save / Discard / Stay. Units are re-segmented after leaving edit mode, in the background.

- **Markua attribute lines** (Leanpub book exports): a line that is only `{#id}`, `{key: value, …}`, `{word, key: value}`, `{blurb…}`, or `{/blurb}`, at the start or end of a paragraph, is markup. Before an image it gives the image's caption (its `title`). A `{blurb}` … `{/blurb}` (also `{aside}`), over one or several paragraphs, is shown as a quote. Ordinary braces in text (`{a, b}`) stay text.

**Size limits.** Smooth scrolling and selection up to 1 MB of source. Above that, open read-only in Raw review with a warning.

**Diffs (CriticMarkup changes).** A document may carry changes marked in CriticMarkup, typically from Claude: `{--deleted--}`, `{++added++}`, `{~~old~>new~~}`. Then the top bar offers three views of the same file: **Original** (changes rejected), **Edited** (changes accepted), and **Diff** (deleted text red and struck through, added text green and underlined). All three keep source offsets: a view hides text by treating it as markup, never by building a different string, so notes and the reading position are shared by the views.

- Units never fall inside deleted text, in any view: scrolling and word steps skip it, and it takes no notes. Added text, and text outside the marks, takes notes as usual.
- Share review of such a document annotates the edited text (changes accepted, notes mapped onto it); Claude's own marks are not sent back. Comments in CriticMarkup (`{>>…<<}`, `{==…==}`) are not changes and are shown as they are.
- Tapping the pencil asks "Accept Claude's changes and edit?". Accepting writes the edited text (marks resolved) to the document, maps the notes onto it, makes it the new original for edit tracking, and opens the editor.

**Edit tracking and exports.** Margent keeps the text as it was when the document was first opened (`files/originals/<documentId>.md`), or as it was after accepting Claude's changes. Export and the review bundle then offer "Include my edits" when the text differs from it. The zip gains `document.review.md` (the final text with the notes inline, the annotated review) and, with that option, `document.diff.md` (the final text with the in-app edits marked in CriticMarkup, at word level). The shared annotated Markdown is unchanged. Every "Include …" option is disabled when the document has nothing of that kind.

**Tutorial.** A hands-on tutorial runs on a bundled practice document (`assets/tutorial.md`, opened as the app-local "Margent tutorial.md"). While it is pending (on by default), a plain launch (not "Open with" or a share) opens the practice document, and a card under the top bar shows one step at a time, advancing when the step's gesture is done: scroll (the selection moves two sentences), step words, tap for a note, save a note, dictate a note (with "Skip this step", since the microphone may be unavailable), switch to Raw and back, open and close the Notes list, select a range (or, with range selection off, where to switch it on), and Share review (Done). Finishing, or Skip after a confirmation, turns it off. Settings → Tutorial switches it back on and starts it at once. The card hides while the Notes list is open.

**Reading position.** Each document remembers the source offset of the selected unit (`document.readingOffset`, written 0.8 s after the selection settles and when the reader closes). Opening the document again selects the unit at that offset and scrolls it to the focus line. The offset is a source position, so it survives Rendered/Raw switches; after an external edit it lands on whatever unit is now at that offset.

**Crash safety.** Nothing the reviewer did is held only in memory.

- Notes, clips, and saves are written in an app-wide scope, so leaving the screen or the view model being cleared cannot cancel a write halfway. Room writes are transactions; clips are written to their file before their row.
- The open note draft (text, language, target, clips taken so far) is kept in `files/drafts/note-<documentId>.json`, written 0.4 s after each change. On opening the document, a stored draft whose target still quotes the same text reopens in the note sheet; otherwise it is dropped with a message. The startup sweep keeps the clip files that a stored draft refers to.
- Unsaved edit-mode text and its cursor are kept in `files/drafts/edit-<documentId>.json`, written 1 s after each change and removed once the text matches the file again. On opening, a stored edit offers "Restore" (edit mode with the text applied as one change, so a single Undo reverts it and notes follow it) or "Discard".
- Draft files are replaced atomically (`AtomicFile`): a crash mid-write leaves the previous version. Forgetting a document removes its drafts.

## Export format

Export produces one zip: a JSON file that is a valid subset of the [W3C Web Annotation Data Model](https://www.w3.org/TR/annotation-model/), a snapshot of the document it points into, and the audio clips.

**Trigger:** overflow → Export → options (include document snapshot: on; include audio: on; include orphaned notes: on) → Share sheet (`FileProvider`) or Save to… (`ACTION_CREATE_DOCUMENT`).

**Zip layout:**

```text
margent-<docname>-<yyyyMMdd-HHmm>.zip
  annotations.json
  document.md                      # source exactly as annotated (original extension kept)
  audio/<annotationId>/<clipId>.m4a
```

**annotations.json:**

```json
{
  "@context": "http://www.w3.org/ns/anno.jsonld",
  "type": "AnnotationCollection",
  "generator": { "name": "Margent", "version": "1.0", "format": "margent-export/1" },
  "generated": "2026-11-26T18:40:00+01:00",
  "document": {
    "file": "document.md",
    "originalName": "review-notes.md",
    "format": "text/markdown",
    "sha256": "9f2c…",
    "lengthCodePoints": 18342,
    "language": "hu"
  },
  "items": [
    {
      "id": "urn:uuid:5b0e6a0c-1d1f-4c55-9a7e-3f0c2b1d9e10",
      "type": "Annotation",
      "created": "2026-11-26T18:12:03+01:00",
      "modified": "2026-11-26T18:14:40+01:00",
      "status": "anchored",
      "target": {
        "source": "document.md",
        "unit": "sentence",
        "selector": [
          { "type": "TextPositionSelector", "start": 1204, "end": 1291 },
          { "type": "TextQuoteSelector", "exact": "…", "prefix": "…", "suffix": "…" }
        ]
      },
      "body": [
        { "type": "TextualBody", "value": "Ez a mondat kétértelmű.", "language": "hu", "format": "text/plain" },
        {
          "id": "audio/5b0e6a0c-…/c1.m4a",
          "type": "Sound",
          "format": "audio/mp4",
          "duration": 7.4,
          "transcript": "ez a mondat kétértelmű",
          "language": "hu"
        }
      ]
    }
  ]
}
```

**Rules:**

- `start` / `end` count Unicode code points into `document.md`, as the W3C spec requires (convert from UTF-16 at export).
- `prefix` / `suffix` are up to 32 code points each.
- Items are sorted by `start`; orphaned items come last with no `TextPositionSelector`.
- Fields not in the W3C vocabulary (`status`, `unit`, `transcript`, `transcriptStatus`, `document`, `generator.format`) are extensions; consumers that only know W3C ignore them. `transcriptStatus` on a Sound body is `done` (default, omitted), `pending` or `failed`, so an import keeps pending clips pending.
- The JSON Schema is `docs/margent-export-1.schema.json`; the export test validates every generated file against it.
- Bump `margent-export/N` on any breaking change; never change the meaning of an existing field.

**Import (v1).** Overflow → Import → pick a `margent-*.zip`:

1. Check `generator.format`; refuse an unknown major version.
2. Find the target: a known document whose content SHA-256 equals `document.sha256`. Otherwise ask: pick a recent document, or open the bundled `document.md` as a read-only copy (Save as to make it editable).
3. If the target's text differs from the snapshot, re-anchor every item with the external-edit algorithm, using its quote selector.
4. Merge by annotation `id`: new ids are added; for an existing id the later `modified` wins; clips are merged by clip id.
5. Copy audio into `filesDir/clips/` and show a summary: added, updated, orphaned.

Acceptance: export, uninstall, reinstall, import reproduces every annotation and clip (audio byte-identical).

## Claude Code round trip

Margent registers as a Markdown handler, and shares a review back as annotated Markdown that Claude reads directly; the zip stays the full-fidelity option.

**Receiving files.**

- `ACTION_VIEW` (scheme `content` and `file`) for `text/markdown`, `text/x-markdown`, `text/plain`. Also `application/octet-stream`, accepted only when the display name (`OpenableColumns.DISPLAY_NAME`) ends in `.md`, `.markdown` or `.txt`.
- `ACTION_SEND` with the same types: `EXTRA_STREAM` opens the file; `EXTRA_TEXT` alone creates an app-local document named after its first heading, or "Shared text \<date>.md".
- `ACTION_SEND_MULTIPLE`: opens the first Markdown file; the rest go to Recents.
- Start screen: "New from clipboard", for when Claude puts the text in the chat rather than in a file.
- Shared URIs are temporary grants. On receive, copy the content into app storage and identify the document by hash. Save-back to the original is offered only if `takePersistableUriPermission` succeeds; otherwise edits go to the local copy and "Save as".
- Android picks handlers by MIME type, not extension. If the sending app labels a file `application/octet-stream`, Margent still shows under "Open with" but may not be eligible as the default.
- **Measured in M0:** the Claude app hands a file over as `ACTION_SEND` (not `ACTION_VIEW`), with type `text/markdown`, a `content://com.anthropic.claude.provider/…` URI in `EXTRA_STREAM`, and a readable display name (`snippet.md`). `takePersistableUriPermission` throws `SecurityException`, so the copy-on-receive rule above applies.

**Sharing back: overflow → Share review.**

Claude's share target ("Ask Claude") accepts `text/markdown`, `text/plain`, `application/zip`, and `EXTRA_TEXT` alone. It does not accept `application/octet-stream` and has no `ACTION_VIEW` handler (M0). It accepts files only in ordinary chats, not in Claude Code sessions; for those, use "Copy review" and paste.

| Format | MIME | Contents | Best for |
| --- | --- | --- | --- |
| Annotated Markdown (default) | `text/markdown` | The document with notes inline as [CriticMarkup](https://github.com/CriticMarkup/CriticMarkup-toolkit) | Asking Claude to revise the text |
| Notes only | `text/markdown` | Numbered list of quote + note | Long documents; fewer tokens |
| Bundle | `application/zip` | The export described above | Archive, import, audio |

The share dialog has an optional "Instruction for Claude" field (e.g. "Revise per these notes; change nothing else"), stored per document and placed at the top of the review. Markdown reviews are sent via `FileProvider` as `<docname>.review.md` and, under 100 KB, also as `EXTRA_TEXT`, so text-only targets receive them. "Copy review" puts the same text on the clipboard.

**Annotated Markdown format:**

```markdown
---
margent: review/1
document: plan.md
sha256: 9f2c…
reviewed: 2026-11-26T22:10:00+01:00
notes: 3
---
<!-- Margent review. {==text==}{>>note<<} = a reviewer note on the highlighted text (CriticMarkup). -->

> Instruction: Revise per these notes; change nothing else.

The rollout starts in March. {==Every team migrates in one weekend.==}{>>Unrealistic; stage it by team.<<} Support stays on call.
```

- Notes go inline only in prose blocks: paragraphs, headings, list items, blockquotes. Notes on tables, code blocks, images, HTML and math blocks go in a final `## Notes on blocks` list, each with its source line range and the quoted first line.
- A word note inside a sentence that also has a note: the word gets `{==word==}{>>…<<}`; the sentence note follows the sentence as `{>>(sentence) …<<}`.
- Voice notes use their transcript, prefixed `(voice)`. A pending transcript becomes `{>>(voice note, not transcribed; audio in the bundle)<<}`.
- Detached notes are listed at the end under `## Detached notes`, with their stored quote.
- If the source already contains CriticMarkup delimiters, the dialog switches to Notes only and says why.

**Claude skill.** `skills/margent-review/` is a Claude skill (installed for Claude Code in `~/.claude/skills/`, and as a `.skill` package for the Claude app) that reads the three review forms and writes revisions as CriticMarkup changes. Its script (`scripts/margent_review.py`, Python standard library) parses reviews, rebuilds and hash-checks the reviewed source, and checks a revision with the same resolve rules as `CriticMarkup.resolve`, so that rejecting every change reproduces the reviewed source. Keep the two in step when the formats change.

**Acceptance:** a review shared from Margent and pasted back into a fresh Claude Code session lets it apply every inline note without asking where the note belongs; the front matter's `sha256` matches the reviewed source.

## Architecture

All logic that can be pure is pure Kotlin in a JVM module with no Android dependencies, so segmentation, cursor mapping, anchoring and export are unit-tested without an emulator.

```text
:core            pure Kotlin/JVM, no Android imports
  model/         Unit, Block, RenderModel, OffsetMap, Annotation, Clip
  parse/         MarkdownParser (jetbrains markdown -> Blocks with offsets), PlainTextParser
  segment/       Segmenter interface; post-pass rules (ordinals, abbreviations, no-break zones)
  cursor/        cursorAt(), hysteresis, word stepping (pure functions over a DocLayout interface)
  anchor/        EditTransformer, ReAnchorer (diff-match-patch)
  export/        W3C JSON model + writer, code-point conversion, zip assembly
:app             Android
  data/          Room DB, DAOs, DocumentRepository, ClipStore
  segment/       IcuSegmenter (android.icu BreakIterator) implementing core Segmenter
  ui/reader/     ReaderScreen, RenderedView, RawView, highlight drawing, gesture handling
  ui/note/       NoteSheet, NoteViewModel (state machine below)
  ui/edit/       EditorScreen
  ui/notes/      Notes list, Detached notes
  ui/settings/   Settings, Voice check
  voice/         AudioCapture (AudioRecord + tee), AacEncoder, RecognizerController, LevelProbe
  io/            SAF open/save, intent handling, FileProvider export
:whisper         optional: JNI wrapper, model download, TranscribeService
```

- State: one `ReaderViewModel` per open document exposing `StateFlow<ReaderState>` (mode, view, selection, annotations, layout); `NoteViewModel` owns the note state machine.
- The `Segmenter` interface lets `:core` tests run with a JVM ICU4J implementation (`com.ibm.icu:icu4j`) that matches Android's behaviour closely enough for tests; on-device tests confirm parity on the fixture corpus.
- No DI framework needed; a small manual container in `Application` is enough at this size.

## Milestones and acceptance tests

Build in this order; each milestone ends with a usable app on your phone, and M0 decides how much of the voice ladder to build.

1. **M0 — Voice spike (throwaway app).** One screen: hold a button, dictate. Report for `en-US` and `hu-HU`: on-device support (installed / downloadable / none), whether injected audio via `EXTRA_AUDIO_SOURCE` is consumed, whether segmented sessions work, partial-result latency. On the S23 Ultra, run it against every installed recognition service (Samsung's and Google's), online and in airplane mode. Also check which share types the Claude app accepts (\`.md\`, \`.zip\`, plain text) and what MIME type it uses when it hands a file to "Open with". *Gate:* if Hungarian lands at L1 or L2, skip `:whisper` until later. *Done 26 Nov 2026:* Hungarian is L1 online and L3 offline, so `:whisper` is skipped (see Speech recognition → M0 results).
2. **M1 — Reader core.** Open `.md`/`.txt` via SAF and intents, Raw review only, segmentation, reading cursor, sentence and word modes, highlight styling, settings for focus line and step size.
3. **M2 — Keyboard notes.** Note sheet, Room persistence, annotated highlights, Notes list.
4. **M3 — Voice notes.** Capture pipeline, recognizer selection, degradation ladder, clip playback, Voice check screen.
5. **M4 — Rendered review.** Custom renderer, offset maps, Rendered/Raw switch keeping position, images, tables and code blocks as units.
6. **M5 — Edit mode.** Editor, live offset transformation, SAF write-back with conflict check, external-change re-anchoring, Detached notes.
7. **M6 — Export.** W3C JSON, zip, share/save; import with merge and re-anchoring; Share review in all three formats.

**Acceptance tests** (JVM unless marked device):

- [ ] Segmentation fixtures: `2026. november 26-án érkezett.` is one sentence; `Ld. a 3. fejezetet, pl. a 2. ábrát.` is one sentence; `See Fig. 2, e.g. the left panel. Then stop.` is two; a URL and `v2.0.1` never split.
- [ ] Unit mapping: for every unit in a 30-document fixture corpus, the rendered text of the unit maps back to a source span that contains it, and raw/rendered views select identical source spans.
- [ ] Cursor: on a line containing three short sentences, scrolling one line height selects each in order; first and last sentences of a document are reachable.
- [ ] Word stepping: 24 dp steps move exactly one word; crossing a sentence end selects the next sentence's first word; a subsequent vertical drag restores sentence mode on that sentence.
- [ ] Tapping to stop a fling does not open the note sheet (device).
- [ ] Anchoring: random edit sequences (insert/delete/replace, 1 000 runs) keep every non-orphaned annotation's `exact` equal to the text at its span.
- [ ] Re-anchoring: after an external edit that inserts a paragraph above and fixes a typo inside the quote, the annotation re-anchors to the right sentence.
- [ ] Voice (device): a 20-second Hungarian dictation held continuously with pauses produces one note with continuous text and one continuous clip.
- [ ] Export: `annotations.json` validates against a JSON Schema in the repo; code-point offsets into `document.md` reproduce each `exact` for text with emoji and Hungarian accents.

**How to hand this to Claude Code:**

- Save this doc as `SPEC.md` in an empty repo, and ask Claude Code to start with M0 as a separate module, then M1.
- Add a `CLAUDE.md` with: "Read SPEC.md before every task. Keep `:core` free of Android imports. Every pure function in `:core` gets JVM tests before UI work. Work one milestone at a time; stop for review at the end of each."
- Ask it to create the segmentation fixture corpus first, including real review documents in both languages; in a public repo, keep those in a gitignored \`fixtures-private/\` folder.

## Decisions

Answered on 26 Nov 2026; the sections above already reflect them.

| Question | Decision |
| --- | --- |
| Phone | Samsung Galaxy S23 Ultra, Android 16 |
| Online speech recognition | Per-document switch, default on; offline or disallowed → clip saved, transcript deferred |
| Document sources | Phone storage, Git checkout, Google Drive, OneDrive |
| "Sentence or line" | "Line" meant word |
| Tables | Row = sentence, cell = word, always (27 Nov 2026; first decided as adaptive by size) |
| Annotation storage | App database + export; no sidecar files |
| Import | Supported in v1, with merge and re-anchoring |
| Languages | The major languages for documents, notes, and dictation, from a dropdown; the interface stays English (27 Nov 2026) |
| Math, HTML, footnotes | Rendered as styled text, no TeX engine (27 Nov 2026) |
| Tables too wide for the screen | Cards per row or a grid that follows the selection, chosen in a setting; cards by default (27 Nov 2026) |
| Figures | Later, as SVG, including a zip with the `.md` and its SVGs; no TikZ on the device (27 Nov 2026) |
| Image sources | A zip with the `.md` and its images, and images embedded in the Markdown (inline `<svg>`, `data:` URIs); Open folder later (28 Nov 2026) |
| Editing a zip document | Saves go to the app's unpacked copy; "Save as" writes a new zip with the edited `.md` and its images; the original zip is never rewritten (28 Nov 2026) |
| Images in the review bundle | Included at their relative paths, behind an "Include images" export option, on by default (28 Nov 2026) |
| Range selection: after the resting finger lifts | The range stays selected; tap = note on it, long press = voice note; the next ordinary scroll collapses it (30 Nov 2026) |
| Range selection across blocks | Allowed (any run of consecutive units, e.g. a paragraph plus a table); in annotated Markdown a range note inside one paragraph stays inline, one crossing blocks goes to the end list with its line range and first and last lines (30 Nov 2026) |
| Range selection setting | Off by default, switched on in Settings → Reading (30 Nov 2026) |
| Range selection precision | Whole sentences at both ends (30 Nov 2026) |
| Tutorial | A short overlay tutorial, on by default, off after completion, switchable back on in Settings until the next completion (30 Nov 2026) |
| Tutorial document | A built-in practice document bundled with the app, opened on first launch and from Settings (30 Nov 2026) |
| Tutorial steps | Hands-on: each step waits until the gesture is performed on the sample; Skip always available (30 Nov 2026) |
| Tutorial Skip | Skip (after a confirmation) counts as completion; Settings starts it again (30 Nov 2026) |
| Diffs: priorities | (1) open a diff that Claude made; (2) track in-app edits, so that export can include them as a diff; (3) compare with the last reviewed version, if feasible (3 Dec 2026) |
| Diff format from Claude | CriticMarkup inline in one Markdown file: `{--deleted--}`, `{++added++}`, `{~~old~>new~~}`; Margent derives the original, edited, and diff views from it (3 Dec 2026) |
| Review of a diff document | Annotated review on the edited text (changes accepted), notes inline; Claude's change marks are not sent back (3 Dec 2026) |
| In-app edit tracking | Edits count from when the document was first opened in Margent (3 Dec 2026) |
| Edits in exports | In the zip bundle only: `document.review.md` (final text with the notes inline) and `document.diff.md` (final text with the in-app edits as CriticMarkup), behind "Include my edits"; the shared annotated Markdown is unchanged. Every "Include …" option is disabled when the document has nothing of that kind (3 Dec 2026) |
| Editing a document with Claude's changes | The pencil asks "Accept Claude's changes and edit?": the marks are resolved, and edit tracking starts from the accepted text; accepting or rejecting single changes is a possible later extra (3 Dec 2026) |
| Reading position and crash safety | The reading position is remembered per document; note drafts and unsaved edits survive a crash (30 Nov 2026) |
| Zooming into figures | An expand button on each image opens a full-screen viewer with pinch-zoom and pan (28 Nov 2026) |

## Sources

- [RecognizerIntent API 33 changes (EXTRA\_AUDIO\_SOURCE, EXTRA\_SEGMENTED\_SESSION)](https://developer.android.com/sdk/api_diff/33/changes/android.speech.RecognizerIntent)
- [RecognizerIntent API 34 changes (language detection and switch)](https://developer.android.com/sdk/api_diff/34/changes/android.speech.RecognizerIntent)
- [SpeechRecognizer reference](https://developer.android.com/reference/android/speech/SpeechRecognizer)
- [RecognitionSupport reference](https://developer.android.com/reference/android/speech/RecognitionSupport)
- [whisper-small-hu model card (Hungarian WER/CER)](https://huggingface.co/SubZtep/whisper-small-hu)
- [W3C Web Annotation Data Model](https://www.w3.org/TR/annotation-model/)
