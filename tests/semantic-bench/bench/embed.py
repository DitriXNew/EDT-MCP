"""Embed a corpus with one model and one embedText variant; vectors are cached under cache/.

    python -m bench.embed --corpus jet --model user2-1c --variant pwsd
"""
import argparse
import hashlib
import json
import time

import numpy as np

from .docs import CACHE, embed_text, load_corpus
from .models import MODELS, load, parse


def cache_paths(corpus, model_id, variant, scope):
    d = CACHE / corpus / model_id
    d.mkdir(parents=True, exist_ok=True)
    stem = f"{scope}__{variant}"
    return d / f"{stem}.npy", d / f"{stem}.keys.json"


def embed_corpus(corpus, model_id, variant, scope="default", batch_size=32, model=None):
    vec_path, keys_path = cache_paths(corpus, model_id, variant, scope)
    docs = load_corpus(corpus, scope)
    texts = [embed_text(d, variant) for d in docs]
    digest = hashlib.sha256("\x00".join(texts).encode("utf-8")).hexdigest()
    if vec_path.exists() and keys_path.exists():
        meta = json.loads(keys_path.read_text(encoding="utf-8"))
        if meta["digest"] == digest:
            return docs, np.load(vec_path), None
    if model is None:
        model, spec = load(model_id)
    else:
        spec = MODELS[parse(model_id)[0]]
    t0 = time.time()
    parts, chunk = [], 512
    for start in range(0, len(texts), chunk):
        parts.append(model.encode(texts[start:start + chunk], prompt=spec["document"], batch_size=batch_size,
                                  normalize_embeddings=True, show_progress_bar=False, convert_to_numpy=True))
        done = min(start + chunk, len(texts))
        rate = done / (time.time() - t0)
        print(f"  {model_id}: {done}/{len(texts)} docs, {rate:.1f} docs/s, "
              f"eta {(len(texts) - done) / rate / 60:.1f} min", flush=True)
    vecs = np.concatenate(parts)
    elapsed = time.time() - t0
    np.save(vec_path, vecs.astype(np.float32))
    keys_path.write_text(json.dumps({"digest": digest, "keys": [d["key"] for d in docs],
                                     "seconds": elapsed, "docs_per_s": len(texts) / max(elapsed, 1e-9)},
                                    ensure_ascii=False), encoding="utf-8")
    return docs, vecs, elapsed


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus", required=True)
    ap.add_argument("--model", required=True, help="model id, optionally with @int8 / @lenN / @int8+lenN")
    ap.add_argument("--variant", default="pwsd")
    ap.add_argument("--scope", default="default")
    ap.add_argument("--batch-size", type=int, default=32)
    a = ap.parse_args()
    docs, vecs, elapsed = embed_corpus(a.corpus, a.model, a.variant, a.scope, a.batch_size)
    rate = f"{len(docs) / elapsed:.1f} docs/s" if elapsed else "cached"
    print(f"{a.corpus} {a.model} {a.variant}: {len(docs)} docs, dim {vecs.shape[1]}, {rate}")


if __name__ == "__main__":
    main()
