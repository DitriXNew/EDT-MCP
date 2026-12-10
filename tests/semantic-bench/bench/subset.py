"""Cut a large corpus down to a fixed-size subcorpus that keeps every intent target.

    python -m bench.subset erp erp5k --intents intents/erp.yaml --size 5000

Keeps (1) every target declaration, (2) the other methods of the targets' modules (the hardest, same-module
distractors), capped per module, and (3) a seeded random sample of the rest up to --size. Default scope only.
Scores on a subcorpus are easier than on the full corpus: compare systems on it, not absolute numbers.
"""
import argparse
import json
import random
from collections import defaultdict

import yaml

from .docs import OUT, load_corpus


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("source")
    ap.add_argument("target")
    ap.add_argument("--intents", required=True, nargs="+")
    ap.add_argument("--size", type=int, default=5000)
    ap.add_argument("--per-module", type=int, default=40, help="cap on same-module neighbours per target module")
    ap.add_argument("--seed", type=int, default=7)
    a = ap.parse_args()

    docs = load_corpus(a.source, "default")
    by_method = defaultdict(list)
    by_module = defaultdict(list)
    for i, d in enumerate(docs):
        by_method[d["key"].rsplit("#", 1)[0].lower()].append(i)
        by_module[d["module_path"]].append(i)

    targets = set()
    for path in a.intents:
        with open(path, encoding="utf-8") as f:
            for it in yaml.safe_load(f):
                for t in it["targets"].get(a.source, []):
                    found = by_method.get(t["key"].lower())
                    if not found:
                        raise SystemExit(f"target not in {a.source}: {t['key']}")
                    targets.update(found)

    rng = random.Random(a.seed)
    keep = set(targets)
    for module in sorted({docs[i]["module_path"] for i in targets}):
        rest = [i for i in by_module[module] if i not in keep]
        rng.shuffle(rest)
        keep.update(rest[:a.per_module])
    if len(keep) > a.size:
        raise SystemExit(f"targets and their modules already hold {len(keep)} > --size {a.size}; lower --per-module")
    rest = [i for i in range(len(docs)) if i not in keep]
    keep.update(rng.sample(rest, a.size - len(keep)))

    out = OUT / a.target
    out.mkdir(parents=True, exist_ok=True)
    with open(out / "docs.jsonl", "w", encoding="utf-8") as f:
        for i in sorted(keep):
            f.write(json.dumps(docs[i], ensure_ascii=False) + "\n")
    bodies = OUT / a.source / "bodies.jsonl"
    if bodies.exists():
        keys = {docs[i]["key"] for i in keep}
        with open(bodies, encoding="utf-8") as src, open(out / "bodies.jsonl", "w", encoding="utf-8") as dst:
            for line in src:
                if json.loads(line)["key"] in keys:
                    dst.write(line)
    meta = json.loads((OUT / a.source / "meta.json").read_text(encoding="utf-8"))
    meta.update({"corpus": a.target, "subset_of": a.source, "size": len(keep), "targets": len(targets),
                 "seed": a.seed, "per_module": a.per_module})
    (out / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"{a.target}: {len(keep)} docs ({len(targets)} target declarations)")


if __name__ == "__main__":
    main()
