"""Blind cross-check of intent goldens (card #1129, Phase 0A).

    python -m bench.blind export intents/erp.yaml --batch 10      # out/blind/<file>-<n>.json: questions only
    python -m bench.blind compare intents/erp.yaml out/blind/answers-*.json

A blind annotator gets only the questions and the corpus, and answers up to 5 method keys per intent
(`path::Name`, most likely first). `compare` lists, per intent, where the annotator and the golden disagree:
an annotator key outside the golden is a candidate for a missed twin or an ambiguous question.
"""
import argparse
import json
from pathlib import Path

import yaml

from .docs import OUT, load_corpus


def _intents(path):
    with open(path, encoding="utf-8") as f:
        return yaml.safe_load(f)


def export(a):
    intents = _intents(a.intents)
    dest = OUT / "blind"
    dest.mkdir(parents=True, exist_ok=True)
    stem = Path(a.intents).stem
    for n, start in enumerate(range(0, len(intents), a.batch), 1):
        batch = [{"id": it["id"], "corpus": next(iter(it["targets"])), "ru": it.get("ru"), "en": it.get("en")}
                 for it in intents[start:start + a.batch]]
        p = dest / f"{stem}-{n:02d}.json"
        p.write_text(json.dumps(batch, ensure_ascii=False, indent=1), encoding="utf-8")
        print(p)


TOP = 5


def load_answers(paths, intent_ids):
    """Answer files are objects {intent id: [key, ...]}; returns (answers, problems), malformed entries dropped."""
    answers, problems = {}, []
    for p in paths:
        data = json.loads(Path(p).read_text(encoding="utf-8"))
        if not isinstance(data, dict):
            problems.append(f"{p}: not an object of intent id -> list of keys")
            continue
        for iid, keys in data.items():
            if iid not in intent_ids:
                problems.append(f"{p}: {iid}: unknown intent id")
            if not isinstance(keys, list):
                problems.append(f"{p}: {iid}: not a list of keys: {keys!r}")
                continue
            good = []
            for k in keys:
                if isinstance(k, str) and "::" in k and k.strip():
                    good.append(k.strip())
                else:
                    problems.append(f"{p}: {iid}: malformed key {k!r} (expected 'path.bsl::Name')")
            answers[iid] = good
    return answers, problems


def top_unique(keys, n=TOP):
    """The first n distinct keys (case-insensitive), in the annotator's order."""
    out, seen = [], set()
    for k in keys:
        if k.lower() not in seen:
            seen.add(k.lower())
            out.append(k)
    return out[:n]


def compare(a):
    intents = {it["id"]: it for it in _intents(a.intents)}
    answers, problems = load_answers(a.answers, intents)
    if problems:
        print(f"{len(problems)} malformed answer entries (dropped):")
        print("\n".join("  " + x for x in problems) + "\n")
    known = {}
    top1 = any_hit = 0
    rows = []
    for iid, it in intents.items():
        corpus, targets = next(iter(it["targets"].items()))
        if corpus not in known:
            known[corpus] = {d["key"].rsplit("#", 1)[0].lower() for d in load_corpus(corpus)}
        gold = {t["key"].lower(): t.get("grade", 3) for t in targets}
        got = top_unique(answers.get(iid, []))
        if not got:
            rows.append(f"- {iid}: NO ANSWER")
            continue
        hits = [k for k in got if k.lower() in gold]
        top1 += got[0].lower() in gold
        any_hit += bool(hits)
        extra = [k + ("" if k.lower() in known[corpus] else " (NOT IN SCOPE)") for k in got if k.lower() not in gold]
        missed3 = [t["key"] for t in targets if t.get("grade", 3) == 3 and t["key"].lower() not in {g.lower() for g in got}]
        if extra or not hits:
            rows.append(f"- {iid} [d{it.get('difficulty', '?')}] hit={'yes' if hits else 'NO'}\n"
                        f"    ru: {it.get('ru')}\n    extra: {extra}\n    gold grade-3 not named: {missed3}")
    n = sum(1 for i in intents if top_unique(answers.get(i, [])))
    print(f"answered {n}/{len(intents)}; annotator top-1 in golden {top1}/{n}; "
          f"any of the first {TOP} distinct answers in golden {any_hit}/{n}\n")
    print("\n".join(rows))


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    e = sub.add_parser("export")
    e.add_argument("intents")
    e.add_argument("--batch", type=int, default=10)
    c = sub.add_parser("compare")
    c.add_argument("intents")
    c.add_argument("answers", nargs="+")
    a = ap.parse_args()
    export(a) if a.cmd == "export" else compare(a)


if __name__ == "__main__":
    main()
