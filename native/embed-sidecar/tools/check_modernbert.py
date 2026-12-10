# SPDX-License-Identifier: AGPL-3.0-or-later
"""Measure export parity, batch drift and CPU throughput on a local corpus."""
import argparse
import random
import sys
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch
from sentence_transformers import SentenceTransformer
from transformers import AutoTokenizer


def session(path):
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    options.inter_op_num_threads = 1
    return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])


def encode(sess, tokenizer, texts, batch_size):
    vectors = []
    for start in range(0, len(texts), batch_size):
        inputs = tokenizer(texts[start:start + batch_size], padding=True, truncation=True,
                           max_length=512, return_tensors="np")
        mask = inputs["attention_mask"]
        hidden = sess.run(["last_hidden_state"], {
            "input_ids": inputs["input_ids"], "attention_mask": mask})[0]
        pooled = (hidden * mask[..., None]).sum(axis=1) / mask.sum(axis=1, keepdims=True)
        vectors.append(pooled / np.linalg.norm(pooled, axis=1, keepdims=True))
    return np.concatenate(vectors)


def summary(name, values):
    print(name, "min/p05/median/mean/max",
          np.round([values.min(), np.percentile(values, 5), np.median(values),
                    values.mean(), values.max()], 6), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("model_dir", type=Path)
    parser.add_argument("harness", type=Path)
    parser.add_argument("--count", type=int, default=2000)
    parser.add_argument("--quality-only", action="store_true")
    parser.add_argument("--model", choices=["model.onnx", "model-int8.onnx", "model-int8-dynamic.onnx"])
    a = parser.parse_args()
    sys.path.insert(0, str(a.harness))
    from bench.docs import embed_text, load_corpus
    rng = random.Random(1129)
    documents = [embed_text(d, "pwsd") for d in rng.sample(load_corpus("jet"), a.count)]
    # Real corpus methods and both languages of the locked intents.
    import yaml
    pools = [load_corpus(corpus) for corpus in ("jet", "irp", "erp5k")]
    samples = [embed_text(d, "pwsd") for pool, n in zip(pools, (70, 65, 65))
               for d in rng.sample(pool, n)]
    descriptions = [d["description"] for pool in pools for d in pool
                    if len(d["description"]) > 150]
    for i in range(5):
        samples[i] += "\n" + "\n".join(rng.sample(descriptions, 20))
    queries = [item[lang] for name in ("en.yaml", "erp.yaml")
               for item in yaml.safe_load((a.harness / "intents" / name).read_text(encoding="utf-8"))
               for lang in ("ru", "en") if item.get(lang)]
    texts = ["search_document: " + t for t in samples] + ["search_query: " + t for t in queries]
    torch.set_num_threads(4)
    st = SentenceTransformer(str(a.source), local_files_only=True)
    st.max_seq_length = 512
    reference = st.encode(texts, prompt="", normalize_embeddings=True,
                          batch_size=8, show_progress_bar=False)
    del st
    tokenizer = AutoTokenizer.from_pretrained(a.model_dir, local_files_only=True)
    print("ORT", ort.__version__, "torch", torch.__version__, "samples", len(texts), flush=True)
    docs = ["search_document: " + d for d in documents]
    acceptance = True
    for model in ([a.model] if a.model else ["model.onnx", "model-int8.onnx"]):
        sess = session(a.model_dir / model)
        alone = encode(sess, tokenizer, texts, 1)
        batched = encode(sess, tokenizer, texts, 32)
        summary(model + " reference b1", np.sum(alone * reference, axis=1))
        summary(model + " reference b32", np.sum(batched * reference, axis=1))
        summary(model + " b1 vs b32", np.sum(alone * batched, axis=1))
        if model == "model.onnx":
            acceptance = min(np.sum(alone * reference, axis=1).min(),
                             np.sum(batched * reference, axis=1).min()) >= .999
        for batch in ([] if a.quality_only else [1, 32]):
            encode(sess, tokenizer, docs[:batch], batch)
            start = time.perf_counter()
            encode(sess, tokenizer, docs, batch)
            elapsed = time.perf_counter() - start
            rate = len(docs) / elapsed
            print(f"{model} batch={batch} count={len(docs)} seconds={elapsed:.2f} "
                  f"docs/s={rate:.3f} ERP_minutes={94438/rate/60:.2f}", flush=True)
        del sess
    if not acceptance:
        raise SystemExit("FP32 parity failed")


if __name__ == "__main__":
    main()
