---
name: margent-review
description: 'Read reviews made with Margent (a phone app for reviewing Markdown sentence by sentence) and write revisions that Margent shows as a diff. Use this whenever the user shares, pastes, or attaches a Margent review — Markdown with `margent: review/1` front matter, reviewer notes as CriticMarkup highlights with comments (`{==text==}` followed by the note), a numbered "notes only" list of quotes and notes, or a `margent-*.zip` bundle with `annotations.json` — and whenever they ask to revise a document per notes taken on their phone, or ask for a revision "with tracked changes", "as a diff", or "in CriticMarkup" for Margent. Use it even if Margent is not named but the input has that front matter or those marks.'
---

# Margent reviews

Margent is an Android app in which the user reads a Markdown document sentence by sentence and
attaches notes (typed or dictated) to sentences, words, table rows, or passages. It shares the
review back to you, and it opens your revision as a diff (deleted text red and struck through,
added text green and underlined), so the user can review your changes on the phone and send
notes again. Your job is usually: read the notes, revise the document, and hand back a revision
with your changes marked, so the loop can continue.

## 1. Recognize and read the review

There are three forms. Run the helper first; it removes guesswork about where each note belongs.

```bash
python <skill-dir>/scripts/margent_review.py parse REVIEW.md --source-out reviewed.md
python <skill-dir>/scripts/margent_review.py bundle margent-plan-20261203-1812.zip
```

`parse` lists every note with its kind, line, quote, and text; rebuilds the reviewed source
(`--source-out`); and checks that source against the `sha256` in the front matter. If you only
have the review pasted into the chat, save it to a file first, or read it by hand using the rules
below.

**Annotated Markdown** (the default). Front matter `margent: review/1`, `document:` (file name),
`sha256:` (of the reviewed source), `notes:`; a comment line; optionally
`> Instruction: …` (the user's instruction for this round — it governs scope, e.g. "change nothing
else"); then the whole document with the notes inline:

- `{==text==}{>>note<<}` — a note on exactly the highlighted text (a word, a sentence, or a passage
  inside one paragraph).
- `{>>(sentence) note<<}` right after a sentence — a note on that whole sentence, used when a word
  inside it has its own note (CriticMarkup cannot nest).
- `## Notes on blocks` at the end — notes on tables, code blocks, images, HTML, formulas, and
  passages crossing blocks, each with the line range and the quoted first (and last) line of the
  reviewed source.
- `## Detached notes` at the end — notes whose text the document no longer contains (it changed
  after the note was taken); each keeps its original quote. If the quoted text moved or was
  reworded, find the place by meaning; if the note is about the removal itself ("Was this
  intended?"), you cannot see the history: ask.

**Notes only**: same front matter, then `N. (line L) “quote”` with the note on the next line. Use
the quote (not the line number alone) to find the place; a short quote like one word may occur
several times, and the line number tells which one.

**Bundle** (`margent-*.zip`): `annotations.json` (W3C Web Annotation subset; positions count
Unicode code points into `document.md`), `document.md` (the reviewed source), `document.review.md`
(the annotated review), optionally `document.diff.md` (the user's own edits made in Margent, in
CriticMarkup — respect them, they are the user's decisions), images, and `audio/` clips. See
`references/formats.md` for the JSON.

Notes starting with `(voice)` were dictated; the transcript may contain recognition errors, so read
them for intent. `(voice note, not transcribed; audio in the bundle)` means there is no text: say
so and ask, rather than guess.

## 2. Apply the notes

Treat each note as a request about its highlighted text, read in its context. Notes are often
terse ("Which year?", "Unrealistic"): a question usually means the text should answer it, not that
the user wants an answer in chat — but if the answer is a fact you do not have (a date, a name, a
number), do not invent it. Follow the `> Instruction:` line if there is one; without one, change
what the notes ask for and keep everything else as it was, so the diff the user reviews shows only
what matters.

When some notes can be applied and others need facts from the user, do both in one round: deliver
the revision with the notes you could apply, leave the other places unchanged (no placeholders
like "March [year?]" — they would show up in the diff as if they were text), and ask the open
questions in your message. The user answers, and the next round fills them in.

If the user's current file no longer matches the review's `sha256` (they edited it since), apply
the notes by their quotes, not by line numbers.

## 3. Write the revision as a Margent diff

Return the **whole revised document** with your changes marked in CriticMarkup, unless the user
asks for a clean copy:

- `{--deleted text--}`, `{++added text++}`, `{~~old~>new~~}` for a replacement.
- Mark changes at word level where you change words ("starts in {~~March~>April 2027~~}"), and
  whole sentences when you rewrite a sentence. Unchanged text stays byte-for-byte identical,
  including spaces and line breaks: rejecting all your changes must give back the reviewed source
  exactly, which is how Margent shows the original.
- For a whole block (a heading, paragraph, list, table, code block), put the delimiters at the very
  start and end, enclosing the full block: `{--## Old section` … `last line.--}`. Never put a mark
  around part of a code fence.
- In tables, mark changes inside a cell (`| Pilot | {~~March~>May~~} |`). To add, remove, or
  rewrite a row, mark whole rows on their own lines — `{--| Pilot | March |--}` on one line and
  `{++| Pilot | May |++}` on the next — never `{~~| row |~>| row |~~}` on one line, which Margent
  cannot show as a table. Leave the header and separator rows (`|---|---|`) unmarked.
- Never nest marks, and leave none of the review's own marks (`{==`, `{>>`, `==}`, `<<}`) in the
  result: the review markup is the user's annotation layer, not part of the document.
- Keep the front matter and other content you were not asked to change.

Then check the file you will deliver against the reviewed source — this catches unbalanced or
nested marks and any accidental change outside them:

```bash
python <skill-dir>/scripts/margent_review.py check reviewed.md <deliverable>.md --accepted-out clean.md
```

`check` must report `reject-all reproduces the original: yes` and no problems. Fix and re-run until
it does. (It resolves changes with Margent's own rules, so "yes" means Margent will show the
original exactly.)

**Deliver** the marked-up revision:

- In the Claude app (the usual case: the user shares to and from the phone), attach it as a file
  named after the document (`document:` in the front matter, e.g. `plan.md`), so the user can
  share it to Margent.
- In Claude Code, the document is usually a working file (often in git): do not overwrite it with
  change marks unless the user asks. Write the marked-up revision beside it as
  `<name>.changes.md` (e.g. `plan.changes.md`) for the phone, and offer to apply the clean version
  (`clean.md`, the changes accepted) to the original once the user has reviewed it.

Below it, give a short list mapping each note to what you changed, and name every note you did not
apply, with the question you need answered.

## Example

Review excerpt (the notes supply the facts):

```markdown
The rollout starts in {==March==}{>>2027, not this year<<}. {==Every team migrates in one weekend.==}{>>Unrealistic; give each team two weeks.<<}
```

Revision:

```markdown
The rollout starts in {~~March~>March 2027~~}. {~~Every team migrates in one weekend.~>Each team migrates in its own two-week window.~~}
```

Had the first note only said "Which year?", "March" would stay unchanged and your message would
ask which year.
