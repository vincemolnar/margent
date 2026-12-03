# Margent formats (reference)

Read this when you get a `margent-*.zip` bundle or need the exact JSON.

## Bundle layout

```text
margent-<docname>-<yyyyMMdd-HHmm>.zip
  annotations.json            # the notes (W3C Web Annotation subset)
  document.md                 # the reviewed source, exactly as annotated (original extension kept)
  document.review.md          # the annotated review (same as Share review → Annotated Markdown)
  document.diff.md            # optional: the user's own edits in Margent, as CriticMarkup
  images/…, figures/…         # optional: the document's images at their relative paths
  audio/<annotationId>/<clipId>.m4a   # optional: voice-note clips
```

`document.diff.md` marks what the *user* changed in the app since first opening the document
(`{--…--}`, `{++…++}`, `{~~old~>new~~}`). Accepting its changes gives `document.md`.

## annotations.json

```json
{
  "@context": "http://www.w3.org/ns/anno.jsonld",
  "type": "AnnotationCollection",
  "generator": { "name": "Margent", "version": "1.0", "format": "margent-export/1" },
  "generated": "2026-11-26T18:40:00+01:00",
  "document": {
    "file": "document.md", "originalName": "plan.md", "format": "text/markdown",
    "sha256": "9f2c…", "lengthCodePoints": 18342, "language": "en"
  },
  "items": [
    {
      "id": "urn:uuid:5b0e6a0c-…",
      "type": "Annotation",
      "created": "…", "modified": "…",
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
        { "type": "TextualBody", "value": "Unrealistic; stage it by team.", "language": "en", "format": "text/plain" },
        { "id": "audio/…/c1.m4a", "type": "Sound", "format": "audio/mp4", "duration": 7.4,
          "transcript": "unrealistic stage it by team", "language": "en" }
      ]
    }
  ]
}
```

- `start`/`end` count Unicode **code points** into `document.md` (Python string indices match;
  JavaScript/Java UTF-16 indices do not when the text has emoji or other astral characters).
- `unit` is `sentence` or `word`; a sentence-unit note may cover several sentences (a range).
- `status` is `anchored` or `orphaned`; orphaned items have no position selector, only the quote.
- A `Sound` body without a usable `transcript` has `transcriptStatus` `pending` or `failed`.
- `generator.format` is `margent-export/1`; a higher major version may differ.

## Annotated Markdown details

- Front matter keys: `margent: review/1`, `document`, `sha256` (SHA-256 of the reviewed source,
  UTF-8), `reviewed` (ISO time), `notes` (count, including detached).
- Inline notes only in prose (paragraphs, headings, list items, blockquotes); everything else is
  under `## Notes on blocks` as `- <Kind>, line(s) a–b, starting “first line”: note` or
  `- Passage, lines a–b, from “first line” to “last line”: note`.
- In a note's text, `<<}` is written `<< }` and `==}` as `= =}`, so notes never close a mark early.
- A document that itself contains CriticMarkup is shared as Notes only, or (if the marks are
  Claude's changes) annotated on the edited text with the changes accepted.
