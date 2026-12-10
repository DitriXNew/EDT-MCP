import hashlib
import json

import numpy as np
import pytest

from bench import embed
from bench.embed import VectorStore, embed_texts

FP = {"hf": "org/model", "revision": "abc", "document_prompt": "doc: ", "max_seq_length": 512, "quant": "none",
      "torch": "t", "sentence_transformers": "s"}


class Encoder:
    def __init__(self):
        self.seen = []

    def __call__(self, texts):
        self.seen.extend(texts)
        return np.array([[len(t), 1.0, 0.0] for t in texts], np.float32)


def test_hit_and_miss(tmp_path):
    store, enc = VectorStore(tmp_path / "m"), Encoder()
    vecs, n = embed_texts(["a", "bb", "a"], store, FP, enc)
    assert n == 2 and enc.seen == ["a", "bb"]
    assert vecs.shape == (3, 3) and vecs[0, 0] == 1 and vecs[1, 0] == 2 and vecs[2, 0] == 1

    enc2 = Encoder()
    vecs2, n2 = embed_texts(["bb", "ccc"], VectorStore(tmp_path / "m"), FP, enc2)  # reloaded from disk
    assert n2 == 1 and enc2.seen == ["ccc"]
    assert vecs2[:, 0].tolist() == [2, 3]


def test_fingerprint_change_invalidates(tmp_path):
    store = VectorStore(tmp_path / "m")
    embed_texts(["a", "b"], store, FP, Encoder())
    enc = Encoder()
    _, n = embed_texts(["a", "b"], store, dict(FP, revision="def"), enc)
    assert n == 2 and enc.seen == ["a", "b"]
    _, n = embed_texts(["a"], store, dict(FP, max_seq_length=128), Encoder())
    assert n == 1


def test_torn_tail_is_dropped(tmp_path):
    store = VectorStore(tmp_path / "m")
    embed_texts(["a", "b"], store, FP, Encoder())
    with open(store.vec_path, "ab") as f:  # a crash after writing vectors, before their hashes
        f.write(np.ones(3, np.float32).tobytes())
    store = VectorStore(tmp_path / "m")
    assert len(store) == 2
    vecs, n = embed_texts(["a", "ccc"], store, FP, Encoder())
    assert n == 1 and vecs[:, 0].tolist() == [1, 3]
    assert len(VectorStore(tmp_path / "m")) == 3


def test_migrate_checks_digest(tmp_path, monkeypatch):
    docs = [{"call_path": "M.A", "name": "A", "signature": "Function A()", "description": "", "parameters": ""},
            {"call_path": "M.B", "name": "B", "signature": "Function B()", "description": "", "parameters": ""}]
    monkeypatch.setattr(embed, "CACHE", tmp_path)
    monkeypatch.setattr(embed, "load_corpus", lambda corpus, scope: docs)
    monkeypatch.setattr(embed, "fingerprint", lambda model_id: FP)
    old = tmp_path / "c" / "m"
    old.mkdir(parents=True)
    texts = [embed.embed_text(d, "pwsd") for d in docs]
    np.save(old / "default__pwsd.npy", np.eye(2, 3, dtype=np.float32))
    (old / "default__pwsd.keys.json").write_text(json.dumps({"digest": "stale"}), encoding="utf-8")
    with pytest.raises(SystemExit, match="does not match"):
        embed.migrate("c", "m")
    digest = hashlib.sha256("\x00".join(texts).encode("utf-8")).hexdigest()
    (old / "default__pwsd.keys.json").write_text(json.dumps({"digest": digest}), encoding="utf-8")
    embed.migrate("c", "m")
    vecs, n = embed_texts(texts, VectorStore(old), FP, None)
    assert n == 0 and vecs.tolist() == np.eye(2, 3).tolist()


def test_migrate_accepts_a_cache_built_with_the_old_splitter(tmp_path, monkeypatch):
    docs = [{"call_path": "M.GCPизGTIN", "name": "GCPизGTIN", "signature": "Function GCPизGTIN()",
             "description": "", "parameters": ""},
            {"call_path": "M.B", "name": "B", "signature": "Function B()", "description": "", "parameters": ""}]
    monkeypatch.setattr(embed, "CACHE", tmp_path)
    monkeypatch.setattr(embed, "load_corpus", lambda corpus, scope: docs)
    monkeypatch.setattr(embed, "fingerprint", lambda model_id: FP)
    old = tmp_path / "c" / "m"
    old.mkdir(parents=True)
    legacy = [embed.embed_text(d, "pwsd", legacy_split=True) for d in docs]
    np.save(old / "default__pwsd.npy", np.eye(2, 3, dtype=np.float32))
    digest = hashlib.sha256("\x00".join(legacy).encode("utf-8")).hexdigest()
    (old / "default__pwsd.keys.json").write_text(json.dumps({"digest": digest}), encoding="utf-8")
    embed.migrate("c", "m")
    current = [embed.embed_text(d, "pwsd") for d in docs]
    assert current[0] != legacy[0] and current[1] == legacy[1]
    enc = Encoder()
    vecs, n = embed_texts(current, VectorStore(old), FP, enc)
    assert n == 1 and enc.seen == [current[0]]
    assert vecs[1].tolist() == [0.0, 1.0, 0.0]
