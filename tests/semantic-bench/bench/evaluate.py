"""Score systems on an intent set (card #1129, Phase 0A steps 6-7).

    python -m bench.evaluate --intents intents/jet.yaml --systems bm25,user2-1c,hybrid:user2-1c,pin:user2-1c

A system is `bm25`, `bm25body` (header + exported body), a model id (dense), `hybrid:<model>` (RRF of BM25 + dense), `hybridbody:<model>` or `pin:<system>`
(exact-name pinning in front of any system). `--dim N` truncates MRL vectors and re-normalizes.
Cells are query language x code language: ru->ru, en->ru, ru->en, en->en.
"""
import argparse
import json
import math
import warnings
from collections import defaultdict

import numpy as np
import yaml

from .bm25 import BM25
from .docs import OUT, bm25_text
from .embed import embed_corpus
from .models import load
from .splitter import split_word

WEIGHTS = {"ru->ru": 0.40, "en->ru": 0.20, "ru->en": 0.20, "en->en": 0.20}
K = 10
RRF_K = 60


def ndcg(ranked_keys, grades, k=K):
    dcg = sum((2 ** grades.get(key, 0) - 1) / math.log2(i + 2) for i, key in enumerate(ranked_keys[:k]))
    ideal = sorted(grades.values(), reverse=True)[:k]
    idcg = sum((2 ** g - 1) / math.log2(i + 2) for i, g in enumerate(ideal))
    return dcg / idcg if idcg else 0.0


def hit(ranked_keys, grades, k=K):
    return 1.0 if any(grades.get(key, 0) > 0 for key in ranked_keys[:k]) else 0.0


def target_grades(docs, targets):
    """Targets are 'module/path.bsl::Name' (all declarations of that name) with a grade 1..3."""
    by_method = defaultdict(list)
    for d in docs:
        by_method[d["key"].rsplit("#", 1)[0].lower()].append(d["key"])
    grades, missing = {}, []
    for t in targets:
        keys = by_method.get(t["key"].lower())
        if not keys:
            missing.append(t["key"])
            continue
        for key in keys:
            grades[key] = max(grades.get(key, 0), int(t.get("grade", 3)))
    return grades, missing


def rrf(*rankings, depth=100):
    score = defaultdict(float)
    for r in rankings:
        for i, idx in enumerate(r[:depth]):
            score[idx] += 1.0 / (RRF_K + i + 1)
    return sorted(score, key=score.get, reverse=True)


def pinned(query, docs, ranking):
    q = query.strip().lower()
    # Only identifier-looking tokens pin (CamelCase or Module.Method); plain words like "send" never do.
    tokens = {t.strip("().,;:\"'").lower() for t in query.split()
              if "." in t.strip(".") or len(split_word(t.strip("().,;:\"'"))) > 1}
    exact = [i for i, d in enumerate(docs)
             if d["name"].lower() == q or d["call_path"].lower() == q
             or d["name"].lower() in tokens or d["call_path"].lower() in tokens]
    seen = set(exact)
    return exact + [i for i in ranking if i not in seen]


class Corpus:
    def __init__(self, name, scope, variant):
        from .docs import load_corpus
        self.name = name
        self.docs = load_corpus(name, scope)
        self.script = self.docs[0]["script"]
        self.scope, self.variant = scope, variant
        self.bm25 = BM25([bm25_text(d) for d in self.docs])
        self._bm25_body = None
        self.vectors = {}

    @property
    def bm25_body(self):
        """Header + body in one BM25 field (the 'does Lucene over bodies help' variant)."""
        if self._bm25_body is None:
            from .docs import load_bodies
            bodies = load_bodies(self.name)
            self._bm25_body = BM25([bm25_text(d) + "\n" + bodies.get(d["key"], "") for d in self.docs])
        return self._bm25_body

    def dense(self, model_id, dim):
        if model_id not in self.vectors:
            _, vecs, _ = embed_corpus(self.name, model_id, self.variant, self.scope)
            self.vectors[model_id] = vecs
        v = self.vectors[model_id]
        if dim and dim < v.shape[1]:
            v = v[:, :dim]
            v = v / np.linalg.norm(v, axis=1, keepdims=True)
        return v


class QueryEncoder:
    def __init__(self):
        self.models = {}

    def __call__(self, model_id, texts, dim):
        if model_id not in self.models:
            self.models[model_id] = load(model_id)
        model, spec = self.models[model_id]
        q = model.encode(texts, prompt=spec["query"], normalize_embeddings=True, convert_to_numpy=True)
        if dim and dim < q.shape[1]:
            q = q[:, :dim]
            q = q / np.linalg.norm(q, axis=1, keepdims=True)
        return q


def rank(system, query, qvec_for, corpus, dim):
    if system.startswith("pin:"):
        return pinned(query, corpus.docs, rank(system[4:], query, qvec_for, corpus, dim))
    if system == "bm25":
        return corpus.bm25.rank(query)
    if system == "bm25body":
        return corpus.bm25_body.rank(query)
    if system.startswith("hybridbody:"):
        return rrf(corpus.bm25_body.rank(query), rank(system[11:], query, qvec_for, corpus, dim))
    if system.startswith("hybrid:"):
        model_id = system[7:]
        return rrf(corpus.bm25.rank(query), rank(model_id, query, qvec_for, corpus, dim))
    scores = corpus.dense(system, dim) @ qvec_for(system)
    return list(np.argsort(-scores)[:200])


def score_matrix(results_s, cells, ids):
    """Per-intent nDCG per cell as an (intents x cells) array; NaN where an intent has no query in that cell."""
    m = np.full((len(ids), len(cells)), np.nan)
    for j, c in enumerate(cells):
        for i, iid in enumerate(ids):
            v = results_s.get(c, {}).get(iid)
            if v is not None:
                m[i, j] = v[0]
    return m


def pooled_score(m, cells):
    """Declared cell weights over cell means: sum_c W_c * mean_c / sum of W_c over the cells present.

    Averaging per-intent weighted scores instead would re-weight the cells whenever an intent covers
    only some cells (each intent lives in one code-language corpus)."""
    w = np.array([WEIGHTS[c] for c in cells])
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)  # a cell absent from a resample is NaN, excluded below
        means = np.nanmean(m, axis=-2)
    present = ~np.isnan(means)
    return np.where(present, means, 0).dot(w) / (present * w).sum(axis=-1)


def bootstrap_diff(ma, mb, cells, n=10000, seed=7):
    """Paired difference of the pooled estimator, resampling intents; returns point, lo, hi."""
    rng = np.random.default_rng(seed)
    idx = rng.integers(0, ma.shape[0], size=(n, ma.shape[0]))
    diffs = pooled_score(ma[idx], cells) - pooled_score(mb[idx], cells)
    point = pooled_score(ma, cells) - pooled_score(mb, cells)
    return float(point), float(np.nanpercentile(diffs, 2.5)), float(np.nanpercentile(diffs, 97.5))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--intents", required=True, nargs="+")
    ap.add_argument("--systems", required=True)
    ap.add_argument("--baseline", default="bm25")
    ap.add_argument("--variant", default="pwsd")
    ap.add_argument("--scope", default="default")
    ap.add_argument("--dim", type=int, default=0)
    ap.add_argument("--split", choices=["dev", "locked", "all"], default="all")
    ap.add_argument("--report", default="")
    a = ap.parse_args()

    intents = []
    for path in a.intents:
        with open(path, encoding="utf-8") as f:
            intents.extend(yaml.safe_load(f))
    if a.split != "all":
        intents = [i for i in intents if i.get("split", "dev") == a.split]
    systems = a.systems.split(",")
    corpora = {}
    enc = QueryEncoder()

    # per system: cell -> intent id -> (ndcg, hit)
    results = {s: defaultdict(dict) for s in systems}
    misses = []
    for it in intents:
        for corpus_name, targets in it["targets"].items():
            if corpus_name not in corpora:
                corpora[corpus_name] = Corpus(corpus_name, a.scope, a.variant)
            corpus = corpora[corpus_name]
            grades, missing = target_grades(corpus.docs, targets)
            misses += [f"{it['id']}/{corpus_name}: {m}" for m in missing]
            if not grades:
                continue
            for qlang in ("ru", "en"):
                query = it.get(qlang)
                if not query:
                    continue
                cell = f"{qlang}->{corpus.script}"
                cache = {}

                def qvec_for(model_id, _q=query, _c=cache):
                    if model_id not in _c:
                        _c[model_id] = enc(model_id, [_q], a.dim)[0]
                    return _c[model_id]

                for s in systems:
                    ranking = rank(s, query, qvec_for, corpus, a.dim)
                    keys = [corpus.docs[i]["key"] for i in ranking]
                    results[s][cell][f"{it['id']}/{corpus_name}"] = (ndcg(keys, grades), hit(keys, grades))

    if misses:
        print("Targets not found in the corpus scope:")
        for m in misses:
            print("  " + m)

    cells = [c for c in WEIGHTS if any(results[s].get(c) for s in systems)]
    print(f"\nnDCG@10 / Hit@10, scope={a.scope}, variant={a.variant}, dim={a.dim or 'full'}, split={a.split}")
    print("| system | " + " | ".join(f"{c} (n={len(results[systems[0]][c])})" for c in cells) + " | pooled nDCG |")
    print("|---|" + "---|" * (len(cells) + 1))
    ids = sorted({iid for s in systems for c in cells for iid in results[s][c]})
    mats = {s: score_matrix(results[s], cells, ids) for s in systems}
    for s in systems:
        row = []
        for c in cells:
            vals = list(results[s][c].values())
            row.append(f"{np.mean([v[0] for v in vals]):.3f} / {np.mean([v[1] for v in vals]):.2f}")
        print(f"| {s} | " + " | ".join(row) + f" | {pooled_score(mats[s], cells):.3f} |")

    if a.baseline in mats:
        print(f"\nPaired difference vs {a.baseline} (pooled nDCG@10 points, 95% bootstrap CI by intent):")
        for s in systems:
            if s == a.baseline:
                continue
            m, lo, hi = bootstrap_diff(mats[s], mats[a.baseline], cells)
            print(f"  {s}: {100 * m:+.1f} [{100 * lo:+.1f}, {100 * hi:+.1f}]")

    if a.report:
        OUT.mkdir(exist_ok=True)
        with open(a.report, "w", encoding="utf-8") as f:
            json.dump({s: {c: results[s][c] for c in cells} for s in systems}, f, ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
