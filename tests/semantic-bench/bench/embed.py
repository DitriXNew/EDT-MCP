"""Embed a corpus with one model and one embedText variant; vectors are cached per document.

    python -m bench.embed --corpus jet --model user2-1c --variant pwsd
    python -m bench.embed --migrate jet user2-1c@int8 --verify 5   # old whole-corpus cache -> per-document store

The store (cache/<corpus>/<model>/vectors.f32 + hashes.bin) holds one float32 row per document text, keyed by
sha256(fingerprint + NUL + text). A re-extraction re-encodes only the documents whose text changed; a change of
model revision, prompt, length limit, quantization or library version misses the cache.
"""
import argparse
import hashlib
import json
import random
import time
from pathlib import Path

import numpy as np

from .docs import CACHE, embed_text, load_corpus
from .models import fingerprint, load, parse

HASH_BYTES = 32
OLD_CHUNK = 512  # the old format encoded the corpus in chunks of this many docs


def fingerprint_text(fp):
    return json.dumps(fp, sort_keys=True, ensure_ascii=False)


def doc_hash(fp_text, text):
    return hashlib.sha256((fp_text + "\0" + text).encode("utf-8")).digest()


class VectorStore:
    """Append-only rows: hashes.bin (32 bytes each) and vectors.f32 (dim float32 each), in the same order."""

    def __init__(self, directory):
        self.dir = Path(directory)
        self.vec_path, self.hash_path = self.dir / "vectors.f32", self.dir / "hashes.bin"
        self.meta_path = self.dir / "store.json"
        self.meta = json.loads(self.meta_path.read_text(encoding="utf-8")) if self.meta_path.exists() else {}
        self.dim = self.meta.get("dim")
        self.index = {}
        self._parts = [np.zeros((0, self.dim or 0), np.float32)]
        if self.dim and self.hash_path.exists() and self.vec_path.exists():
            hashes = self.hash_path.read_bytes()
            vec = np.fromfile(self.vec_path, dtype=np.float32)
            n = min(len(hashes) // HASH_BYTES, vec.size // self.dim)  # a torn tail is ignored
            self._parts = [vec[: n * self.dim].reshape(n, self.dim)]
            for row in range(n):
                self.index.setdefault(hashes[row * HASH_BYTES:(row + 1) * HASH_BYTES], row)

    @property
    def vectors(self):
        if len(self._parts) > 1:  # appended chunks are joined once, on read
            self._parts = [np.concatenate(self._parts)]
        return self._parts[0]

    def __len__(self):
        return sum(p.shape[0] for p in self._parts)

    def append(self, hashes, vecs, fp=None):
        vecs = np.ascontiguousarray(vecs, dtype=np.float32)
        if len(hashes) != vecs.shape[0]:
            raise ValueError(f"{len(hashes)} hashes for {vecs.shape[0]} vectors")
        if self.dim is None:
            self.dim = vecs.shape[1]
            self._parts = [np.zeros((0, self.dim), np.float32)]
        elif vecs.shape[1] != self.dim:
            raise ValueError(f"vector dim {vecs.shape[1]} != store dim {self.dim} in {self.dir}")
        self.dir.mkdir(parents=True, exist_ok=True)
        if fp is not None:
            fp_id = hashlib.sha256(fingerprint_text(fp).encode("utf-8")).hexdigest()[:16]
            self.meta.setdefault("fingerprints", {})[fp_id] = fp
        self.meta["dim"] = self.dim
        self.meta_path.write_text(json.dumps(self.meta, ensure_ascii=False, indent=1), encoding="utf-8")
        n = len(self)
        for path, size in ((self.vec_path, n * self.dim * 4), (self.hash_path, n * HASH_BYTES)):
            if path.exists() and path.stat().st_size != size:  # drop a torn tail before appending
                with open(path, "r+b") as f:
                    f.truncate(size)
        with open(self.vec_path, "ab") as f:
            f.write(vecs.tobytes())
        with open(self.hash_path, "ab") as f:
            f.write(b"".join(hashes))
        for h in hashes:
            self.index.setdefault(h, n)
            n += 1
        self._parts.append(vecs)


def missing(texts, store, fp):
    """(hash per text, [(hash, text)] not in the store, each distinct text once)."""
    fp_text = fingerprint_text(fp)
    hashes = [doc_hash(fp_text, t) for t in texts]
    todo, seen = [], set()
    for h, t in zip(hashes, texts):
        if h not in store.index and h not in seen:
            seen.add(h)
            todo.append((h, t))
    return hashes, todo


def embed_texts(texts, store, fp, encode, chunk=512, label=""):
    """Vectors for texts, encoding only the ones missing from the store; returns (vectors, encoded count)."""
    hashes, todo = missing(texts, store, fp)
    t0 = time.time()
    for start in range(0, len(todo), chunk):
        part = todo[start:start + chunk]
        store.append([h for h, _ in part], encode([t for _, t in part]), fp)
        done = start + len(part)
        rate = done / max(time.time() - t0, 1e-9)
        print(f"  {label}: {done}/{len(todo)} new docs, {rate:.1f} docs/s, "
              f"eta {(len(todo) - done) / rate / 60:.1f} min", flush=True)
    return store.vectors[[store.index[h] for h in hashes]], len(todo)


def store_for(corpus, model_id):
    return VectorStore(CACHE / corpus / model_id)


def embed_corpus(corpus, model_id, variant, scope="default", batch_size=32, model=None):
    """(docs, vectors, stats); the model is loaded only when some document text is not cached.

    model: an already loaded (model, spec, fingerprint) from models.load."""
    from huggingface_hub.errors import LocalEntryNotFoundError

    docs = load_corpus(corpus, scope)
    texts = [embed_text(d, variant) for d in docs]
    store = store_for(corpus, model_id)
    try:
        fp = model[2] if model else fingerprint(model_id)
    except LocalEntryNotFoundError:  # not in the local Hub cache yet: load() downloads it
        model = load(model_id)
        fp = model[2]
    if not missing(texts, store, fp)[1]:
        return docs, embed_texts(texts, store, fp, None)[0], {"encoded": 0, "seconds": 0.0}
    if model is None:
        model = load(model_id)
    m, spec, loaded_fp = model
    batch_size = parse(model_id)[1].get("batch", batch_size)
    if loaded_fp != fp:
        raise SystemExit(f"{model_id}: loaded fingerprint {loaded_fp} != {fp}")

    def encode(batch):
        return m.encode(batch, prompt=spec["document"], batch_size=batch_size, normalize_embeddings=True,
                        show_progress_bar=False, convert_to_numpy=True)

    t0 = time.time()
    vecs, encoded = embed_texts(texts, store, fp, encode, label=model_id)
    return docs, vecs, {"encoded": encoded, "seconds": time.time() - t0}


def old_cache_paths(corpus, model_id, variant, scope):
    d = CACHE / corpus / model_id
    return d / f"{scope}__{variant}.npy", d / f"{scope}__{variant}.keys.json"


def migrate(corpus, model_id, variant="pwsd", scope="default", verify=0, batch_size=32):
    """Copy an old whole-corpus cache into the per-document store; refuses when the docs texts changed."""
    vec_path, keys_path = old_cache_paths(corpus, model_id, variant, scope)
    if not (vec_path.exists() and keys_path.exists()):
        raise SystemExit(f"no old-format cache at {vec_path}")
    docs = load_corpus(corpus, scope)
    meta = json.loads(keys_path.read_text(encoding="utf-8"))
    # Caches built before the splitter fix hash texts split by the old rule: vectors are stored under the text
    # they were computed from, so documents whose text changed since simply miss and get re-encoded.
    for legacy in (False, True):
        texts = [embed_text(d, variant, legacy_split=legacy) for d in docs]
        if meta.get("digest") == hashlib.sha256("\x00".join(texts).encode("utf-8")).hexdigest():
            break
    else:
        raise SystemExit(f"{corpus}/{model_id}: the old cache digest does not match the current docs texts; "
                         "re-embed instead of migrating")
    old = np.load(vec_path)
    if old.shape[0] != len(texts):
        raise SystemExit(f"{corpus}/{model_id}: {old.shape[0]} old vectors for {len(texts)} docs")
    fp = fingerprint(model_id)  # no weights; fails when the model is not in the local Hub cache
    store = store_for(corpus, model_id)
    hashes, todo = missing(texts, store, fp)
    rows = {}
    for r, h in enumerate(hashes):
        rows.setdefault(h, r)
    if todo:
        store.append([h for h, _ in todo], old[[rows[h] for h, _ in todo]], fp)
    resolved = sum(h in store.index for h in hashes)
    stale = sum(t != embed_text(d, variant) for t, d in zip(texts, docs)) if legacy else 0
    print(f"{corpus}/{model_id}: {len(todo)} vectors added, {resolved}/{len(docs)} docs resolve, "
          f"store rows {len(store)}, revision {fp['revision'][:12]}"
          + (f"; old splitter: {stale} docs' current text differs and will be re-encoded" if legacy else ""))
    if resolved != len(docs):
        raise SystemExit("migration incomplete")
    if verify:
        # Re-encode one old 512-doc chunk as the old run batched it: @int8 (dynamic activation
        # quantization) gives a different vector for the same text in a different batch.
        start = random.Random(0).randrange(0, len(texts), OLD_CHUNK) // OLD_CHUNK * OLD_CHUNK
        chunk = list(range(start, min(start + OLD_CHUNK, len(texts))))
        sample = random.Random(1).sample(range(len(chunk)), min(verify, len(chunk)))
        m, spec, _ = load(model_id)
        fresh = m.encode([texts[r] for r in chunk], prompt=spec["document"], batch_size=batch_size,
                         normalize_embeddings=True, show_progress_bar=False, convert_to_numpy=True)[sample]
        cos = (fresh * store.vectors[[store.index[hashes[chunk[s]]] for s in sample]]).sum(axis=1)
        print(f"  spot-check cosine over {len(sample)} docs of chunk {start}: min {cos.min():.7f}, mean {cos.mean():.7f}")
        if cos.min() <= 0.999:
            raise SystemExit("spot-check failed")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus")
    ap.add_argument("--model", help="model id, optionally with @int8 / @lenN / @int8+lenN")
    ap.add_argument("--migrate", nargs=2, metavar=("CORPUS", "MODEL"),
                    help="convert an old-format cache (<scope>__<variant>.npy + .keys.json) into the per-document store")
    ap.add_argument("--verify", type=int, default=0,
                    help="with --migrate: re-encode one old chunk (--batch-size as in the old run) and compare N of its docs")
    ap.add_argument("--variant", default="pwsd")
    ap.add_argument("--scope", default="default")
    ap.add_argument("--batch-size", type=int, default=32)
    a = ap.parse_args()
    if a.migrate:
        migrate(a.migrate[0], a.migrate[1], a.variant, a.scope, a.verify, a.batch_size)
        return
    if not (a.corpus and a.model):
        ap.error("--corpus and --model are required (or --migrate CORPUS MODEL)")
    docs, vecs, stats = embed_corpus(a.corpus, a.model, a.variant, a.scope, a.batch_size)
    rate = f", {stats['encoded'] / stats['seconds']:.1f} docs/s" if stats["encoded"] else ""
    print(f"{a.corpus} {a.model} {a.variant}: {len(docs)} docs, dim {vecs.shape[1]}, "
          f"{stats['encoded']} encoded{rate}")


if __name__ == "__main__":
    main()
