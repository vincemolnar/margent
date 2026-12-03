#!/usr/bin/env python3
"""Read Margent reviews and check Margent-compatible revisions. Standard library only.

  parse REVIEW.md [--source-out FILE] [--json]
      List the notes of an annotated or notes-only review; rebuild the reviewed source
      (annotated reviews) and check it against the front matter's sha256.
  check ORIGINAL.md REVISED.md [--accepted-out FILE]
      Validate CriticMarkup change marks in REVISED.md: balanced, not nested, no review marks
      left, and rejecting every change gives back ORIGINAL.md exactly.
  bundle BUNDLE.zip [--json]
      Summarize a margent-*.zip: document, notes from annotations.json, the user's own edits.
"""
import argparse
import hashlib
import json
import re
import sys
import zipfile

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8")

# ── shared ─────────────────────────────────────────────────────────────────

def read(path):
    with open(path, encoding="utf-8", newline="") as f:
        return f.read().lstrip("﻿")


def sha256(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def line_of(text, offset):
    return text.count("\n", 0, offset) + 1


def front_matter(text):
    """(dict, rest) for a leading '---' block; ({}, text) if there is none."""
    if not text.startswith("---\n"):
        return {}, text
    end = text.find("\n---\n", 4)
    if end < 0:
        return {}, text
    meta = {}
    for line in text[4:end].splitlines():
        if ":" in line:
            k, v = line.split(":", 1)
            meta[k.strip()] = v.strip()
    return meta, text[end + 5:]


# ── parse ──────────────────────────────────────────────────────────────────

INLINE = re.compile(r"\{==|==\}\{>>(.*?)<<\}|\{>>\(sentence\) (.*?)<<\}", re.S)
BLOCK_ITEM = re.compile(r"^- (.*?), lines? (\d+)(?:–(\d+))?, (?:starting “(.*?)”|from “(.*?)” to “(.*?)”): (.*)$")
DETACHED_ITEM = re.compile(r"^- “(.*?)”: (.*)$")
NOTES_ITEM = re.compile(r"^(\d+)\. \(line (\d+)\) “(.*)”$")


def unescape(note):
    return note.replace("<< }", "<<}").replace("= =}", "==}").strip()


def split_tail(body, title):
    """Cut a trailing '## <title>' section of '- ' items off body."""
    marker = "\n\n## " + title + "\n\n"
    i = body.rfind(marker)
    if i < 0:
        return body, []
    items = body[i + len(marker):].rstrip("\n").split("\n")
    if not items or not all(x.startswith("- ") for x in items):
        return body, []
    return body[:i + 1], items


def parse_review(text):
    meta, rest = front_matter(text)
    if meta.get("margent", "").split("/")[0] != "review":
        raise SystemExit("Not a Margent review: no 'margent: review/…' front matter.")
    lines = rest.split("\n")
    comment = lines[0] if lines and lines[0].startswith("<!--") else ""
    i = 1 if comment else 0
    if i < len(lines) and lines[i] == "":
        i += 1
    instruction = None
    if i < len(lines) and lines[i].startswith("> Instruction:"):
        instruction = lines[i][len("> Instruction:"):].strip()
        i += 1
        if i < len(lines) and lines[i] == "":
            i += 1
    body = "\n".join(lines[i:])
    result = {"meta": meta, "instruction": instruction, "notes": [], "source": None, "sha256_ok": None}
    if "notes only" in comment:
        result["kind"] = "notes-only"
        body, detached = split_tail(body, "Detached notes")
        current = None
        for line in body.split("\n"):
            m = NOTES_ITEM.match(line)
            if m:
                current = {"n": int(m.group(1)), "kind": "note", "line": int(m.group(2)), "quote": m.group(3), "note": ""}
                result["notes"].append(current)
            elif current is not None and line.strip():
                current["note"] = (current["note"] + "\n" + line.strip()).strip()
        for d in detached:
            m = DETACHED_ITEM.match(d)
            if m:
                result["notes"].append({"kind": "detached", "quote": m.group(1), "note": m.group(2)})
        for k, n in enumerate(result["notes"], 1):
            n["n"] = k
        return result

    result["kind"] = "annotated"
    body, detached = split_tail(body, "Detached notes")
    body, blocks = split_tail(body, "Notes on blocks")
    src = []
    out_len = 0
    stack = []
    notes = []
    pos = 0
    for m in INLINE.finditer(body):
        src.append(body[pos:m.start()])
        out_len += m.start() - pos
        pos = m.end()
        token = m.group(0)
        if token == "{==":
            stack.append(out_len)
        elif m.group(1) is not None:
            start = stack.pop() if stack else out_len
            notes.append({"kind": "highlight", "start": start, "end": out_len, "note": unescape(m.group(1))})
        else:
            notes.append({"kind": "sentence", "start": None, "end": out_len, "note": unescape(m.group(2))})
    src.append(body[pos:])
    source = "".join(src)
    for n in notes:
        if n["start"] is None:
            # The sentence ending here: back to the previous sentence end or line start.
            cut = max(source.rfind(". ", 0, n["end"] - 1), source.rfind("\n", 0, n["end"] - 1))
            n["start"] = cut + (2 if source[cut:cut + 2] == ". " else 1) if cut >= 0 else 0
        n["quote"] = source[n["start"]:n["end"]]
        n["line"] = line_of(source, n["start"])
    for b in blocks:
        m = BLOCK_ITEM.match(b)
        if m:
            what, a, z, first, frm, to, note = m.groups()
            notes.append({"kind": "block:" + what, "line": int(a), "last_line": int(z or a),
                          "quote": first if first is not None else frm + " … " + to, "note": note})
    for d in detached:
        m = DETACHED_ITEM.match(d)
        if m:
            notes.append({"kind": "detached", "quote": m.group(1), "note": m.group(2)})
    expected = meta.get("sha256")
    # Margent adds a final newline when the source had none.
    candidates = [source, source[:-1]] if source.endswith("\n") else [source]
    match = next((c for c in candidates if sha256(c) == expected), None)
    result["source"] = match if match is not None else source
    result["sha256_ok"] = match is not None if expected else None
    result["notes"] = sorted(notes, key=lambda n: (n.get("line") or 10 ** 9))
    for k, n in enumerate(result["notes"], 1):
        n["n"] = k
        n.pop("start", None)
        n.pop("end", None)
    return result


def cmd_parse(args):
    r = parse_review(read(args.review))
    if args.source_out and r["source"] is not None:
        with open(args.source_out, "w", encoding="utf-8", newline="") as f:
            f.write(r["source"])
    if args.json:
        print(json.dumps({k: v for k, v in r.items() if k != "source"}, ensure_ascii=False, indent=2))
        return
    m = r["meta"]
    print(f"Margent review ({r['kind']}) of {m.get('document', '?')}, reviewed {m.get('reviewed', '?')}, {m.get('notes', '?')} notes")
    if r["instruction"]:
        print(f"Instruction: {r['instruction']}")
    if r["sha256_ok"] is not None:
        print("Rebuilt source matches sha256: " + ("yes" if r["sha256_ok"] else "NO (apply notes by quote)"))
    if args.source_out and r["source"] is not None:
        print(f"Reviewed source written to {args.source_out}")
    for n in r["notes"]:
        where = f"line {n['line']}" if n.get("line") else "text no longer in the document"
        if n.get("last_line") and n["last_line"] != n["line"]:
            where = f"lines {n['line']}–{n['last_line']}"
        print(f"\n{n['n']}. [{n['kind']}, {where}] “{n['quote']}”\n   → {n['note']}")


# ── check ──────────────────────────────────────────────────────────────────

CHANGE = re.compile(r"\{--(.*?)--\}|\{\+\+(.*?)\+\+\}|\{~~(.*?)~>(.*?)~~\}", re.S)
DELIMS = ["{--", "--}", "{++", "++}", "{~~", "~~}", "~>"]
REVIEW_MARKS = ["{==", "==}", "{>>", "<<}"]


def resolve(text, accept):
    """Accept or reject every change, with exactly Margent's rules (CriticMarkup.resolve):
    a change that leaves nothing and fills its whole line takes its line break with it, and
    whitespace a removal leaves doubled is dropped."""
    keep = [True] * len(text)

    def drop(a, b):
        for i in range(a, b):
            keep[i] = False

    for m in CHANGE.finditer(text):
        s, e = m.start(), m.end()
        if m.group(1) is not None or m.group(2) is not None:
            g = 1 if m.group(1) is not None else 2
            drop(s, s + 3)
            drop(e - 3, e)
            deleted_side = g == 1
            if deleted_side == accept:
                drop(m.start(g), m.end(g))
            kept = "" if deleted_side == accept else m.group(g)
        else:
            drop(s, s + 3)
            drop(m.end(3), m.end(3) + 2)
            drop(e - 3, e)
            drop(*(m.span(3) if accept else m.span(4)))
            kept = m.group(4) if accept else m.group(3)
        whole_line = (s == 0 or text[s - 1] == "\n") and e < len(text) and text[e] == "\n"
        if not kept and whole_line:
            keep[e] = False
    out = []
    after_drop = False
    for i, c in enumerate(text):
        if not keep[i]:
            if not c.isspace() or c == "\n":
                after_drop = True
            continue
        if after_drop:
            last = out[-1] if out else ""
            redundant_space = c in " \t" and (not out or last in (" ", "\n"))
            redundant_line = c == "\n" and (not out or "".join(out[-2:]) == "\n\n")
            if redundant_space or redundant_line:
                continue
            if c not in " \n\t\r":
                after_drop = False
        out.append(c)
    return "".join(out)


def cmd_check(args):
    original = read(args.original)
    revised = read(args.revised)
    problems = []
    warnings = []
    changes = list(CHANGE.finditer(revised))
    for m in changes:
        inner = "".join(g for g in m.groups() if g)
        if any(d in inner for d in ("{--", "{++", "{~~")):
            problems.append(f"line {line_of(revised, m.start())}: nested change mark")
        if inner.count("```") % 2:
            warnings.append(f"line {line_of(revised, m.start())}: a change covers part of a code fence; wrap the whole block")
        if m.group(3) is not None and m.group(3).lstrip().startswith("|"):
            problems.append(f"line {line_of(revised, m.start())}: a table row replaced in place; mark it as "
                            "{--| old row |--} and {++| new row |++} on separate lines")
    leftover = CHANGE.sub("", revised)
    for d in DELIMS:
        if d in leftover:
            problems.append(f"unbalanced or stray '{d}' (line {line_of(leftover, leftover.index(d))} after removing marks)")
    for d in REVIEW_MARKS:
        if d in revised and d not in original:
            problems.append(f"review mark '{d}' left in the revision (line {line_of(revised, revised.index(d))})")
    rejected = resolve(revised, accept=False)
    same = rejected == original
    if not same:
        a, b = original.split("\n"), rejected.split("\n")
        k = next((i for i in range(min(len(a), len(b))) if a[i] != b[i]), min(len(a), len(b)))
        problems.append(f"text outside the marks differs from the original, first at line {k + 1}:\n"
                        f"   original: {a[k] if k < len(a) else '(end)'!r}\n"
                        f"   revision: {b[k] if k < len(b) else '(end)'!r}")
    counts = {"deletions": 0, "additions": 0, "replacements": 0}
    for m in changes:
        key = "deletions" if m.group(1) is not None else "additions" if m.group(2) is not None else "replacements"
        counts[key] += 1
    print(f"Changes: {counts['replacements']} replacements, {counts['additions']} additions, {counts['deletions']} deletions")
    print("reject-all reproduces the original: " + ("yes" if same else "NO"))
    if args.accepted_out:
        with open(args.accepted_out, "w", encoding="utf-8", newline="") as f:
            f.write(resolve(revised, accept=True))
        print(f"Accepted (clean) text written to {args.accepted_out}")
    for w in warnings:
        print("warning: " + w)
    for p in problems:
        print("problem: " + p)
    sys.exit(1 if problems else 0)


# ── bundle ─────────────────────────────────────────────────────────────────

def cmd_bundle(args):
    z = zipfile.ZipFile(args.bundle)
    names = z.namelist()
    coll = json.loads(z.read("annotations.json").decode("utf-8"))
    doc = coll.get("document", {})
    src_name = doc.get("file", "document.md")
    source = z.read(src_name).decode("utf-8").lstrip("﻿") if src_name in names else None
    out = {"format": coll.get("generator", {}).get("format"), "document": doc.get("originalName"),
           "files": names, "sha256_ok": (sha256(source) == doc.get("sha256")) if source is not None else None,
           "user_edits": None, "notes": []}
    if "document.diff.md" in names:
        diff = z.read("document.diff.md").decode("utf-8")
        out["user_edits"] = len(CHANGE.findall(diff))
    for item in coll.get("items", []):
        sel = {s["type"]: s for s in item.get("target", {}).get("selector", [])}
        pos = sel.get("TextPositionSelector")
        quote = sel.get("TextQuoteSelector", {}).get("exact", "")
        texts = [b.get("value", "") for b in item.get("body", []) if b.get("type") == "TextualBody"]
        sounds = [b for b in item.get("body", []) if b.get("type") == "Sound"]
        voice = [("(voice) " + s["transcript"]) if s.get("transcript") else f"(voice, {s.get('transcriptStatus', 'no transcript')})" for s in sounds]
        out["notes"].append({
            "unit": item.get("target", {}).get("unit"), "status": item.get("status"),
            "line": line_of(source, pos["start"]) if (pos and source is not None) else None,
            "quote": quote, "note": " / ".join([t for t in texts if t] + voice),
        })
    if args.json:
        print(json.dumps(out, ensure_ascii=False, indent=2))
        return
    print(f"Margent bundle ({out['format']}) of {out['document']}: {len(out['notes'])} notes")
    print("Files: " + ", ".join(names))
    if out["sha256_ok"] is not None:
        print("document matches sha256: " + ("yes" if out["sha256_ok"] else "NO"))
    if out["user_edits"]:
        print(f"document.diff.md: the user's own edits, {out['user_edits']} marked changes")
    for k, n in enumerate(out["notes"], 1):
        where = f"line {n['line']}" if n["line"] else n["status"]
        print(f"\n{k}. [{n['unit']}, {where}] “{n['quote']}”\n   → {n['note']}")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    a = sub.add_parser("parse")
    a.add_argument("review")
    a.add_argument("--source-out")
    a.add_argument("--json", action="store_true")
    a.set_defaults(func=cmd_parse)
    c = sub.add_parser("check")
    c.add_argument("original")
    c.add_argument("revised")
    c.add_argument("--accepted-out")
    c.set_defaults(func=cmd_check)
    b = sub.add_parser("bundle")
    b.add_argument("bundle")
    b.add_argument("--json", action="store_true")
    b.set_defaults(func=cmd_bundle)
    args = p.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
