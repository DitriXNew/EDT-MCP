"""Corpus loading, scope filters and embedText variants (card #1129, sections 1 and Phase 0A step 5)."""
import json
import re
from pathlib import Path

from .splitter import words_of

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "out"
CACHE = ROOT / "cache"

DESCRIPTION_CHARS = 900  # ~256-token budget for the whole embedText; path and signature are never cut

SCOPES = {
    "default": lambda d: d["exported"] and d["module_kind"] != "form",
    "exported": lambda d: d["exported"],
    "all": lambda d: True,
}


def load_corpus(corpus, scope="default"):
    keep = SCOPES[scope]
    with open(OUT / corpus / "docs.jsonl", encoding="utf-8") as f:
        return [d for d in map(json.loads, f) if keep(d)]


def _trim(text, limit=DESCRIPTION_CHARS):
    text = re.sub(r"[ \t]+", " ", text).strip()
    if len(text) <= limit:
        return text
    cut = text[:limit]
    stop = max(cut.rfind(". "), cut.rfind(".\n"), cut.rfind("\n"))
    return cut[: stop + 1] if stop > limit // 2 else cut


def embed_text(d, variant, legacy_split=False):
    """Variants: p=call path, s=signature, d=description, w=name split into words, a=parameters section."""
    parts = []
    if "p" in variant:
        parts.append(d["call_path"])
    if "w" in variant:
        parts.append(words_of(d["name"], legacy_split))
    if "s" in variant:
        parts.append(d["signature"])
    if "d" in variant and d["description"]:
        parts.append(_trim(d["description"]))
    if "a" in variant and d["parameters"]:
        parts.append(_trim(d["parameters"], 400))
    return "\n".join(parts)


def bm25_text(d):
    return "\n".join([d["call_path"], d["signature"], d["description"], d["parameters"]])


def load_bodies(corpus):
    """Exported methods' bodies by key (written by `extract --bodies`); keyword channel only, never embedded."""
    with open(OUT / corpus / "bodies.jsonl", encoding="utf-8") as f:
        return {b["key"]: b["body"] for b in map(json.loads, f)}
