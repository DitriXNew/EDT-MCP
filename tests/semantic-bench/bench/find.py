"""Browse a corpus while writing intents: methods whose key/description match all given regexes.

    python -m bench.find erp "Цен" "Номенклатур" --scope default --limit 40
    python -m bench.find erp --modules "Ценообраз"     # modules with their exported-method counts
"""
import argparse
import re
from collections import Counter

from .docs import load_corpus


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("corpus")
    ap.add_argument("patterns", nargs="*")
    ap.add_argument("--scope", default="default")
    ap.add_argument("--limit", type=int, default=40)
    ap.add_argument("--modules", default=None, help="list modules whose path matches this regex")
    ap.add_argument("--desc", action="store_true", help="match patterns against the description too")
    ap.add_argument("--full", action="store_true", help="print the whole description")
    a = ap.parse_args()
    docs = load_corpus(a.corpus, a.scope)
    if a.modules is not None:
        c = Counter(d["key"].split("::")[0] for d in docs if re.search(a.modules, d["key"], re.I))
        for m, n in c.most_common(a.limit):
            print(f"{n:5d} {m}")
        return
    rx = [re.compile(p, re.I) for p in a.patterns]
    shown = 0
    for d in docs:
        hay = d["key"] + ("\n" + d["description"] if a.desc else "")
        if all(r.search(hay) for r in rx):
            desc = d["description"].strip()
            desc = desc if a.full else desc.split("\n")[0][:140]
            print(f"{d['key'].split('#')[0]}  |  {desc}")
            shown += 1
            if shown >= a.limit:
                break


if __name__ == "__main__":
    main()
