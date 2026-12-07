"""Measure encoding throughput of a model on a sample of a corpus.

    python -m bench.probe --corpus jet --model user2-1c --n 256 --threads 12 --max-len 512
"""
import argparse
import random
import time

import torch

from .docs import embed_text, load_corpus
from .models import load


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus", required=True)
    ap.add_argument("--model", required=True, help="model id, optionally with @int8 / @lenN / @int8+lenN")
    ap.add_argument("--variant", default="pwsd")
    ap.add_argument("--n", type=int, default=256)
    ap.add_argument("--threads", type=int, default=0)
    ap.add_argument("--max-len", type=int, default=512, help="token limit unless the model id carries @lenN")
    ap.add_argument("--batch-size", type=int, default=32)
    a = ap.parse_args()
    if a.threads:
        torch.set_num_threads(a.threads)
    docs = load_corpus(a.corpus)
    random.Random(1).shuffle(docs)
    texts = [embed_text(d, a.variant) for d in docs[: a.n]]
    model, spec, _ = load(a.model, a.max_len)
    limit = model.max_seq_length  # the effective limit: @lenN and the tokenizer's own cap applied
    # What the model sees: the document prompt + the text, measured untruncated.
    tok = model.tokenizer([spec["document"] + t for t in texts], truncation=False)["input_ids"]
    lens = sorted(len(t) for t in tok)
    over = sum(n > limit for n in lens)
    model.encode(texts[:8], prompt=spec["document"])  # warm-up
    t0 = time.time()
    model.encode(texts, prompt=spec["document"], batch_size=a.batch_size, normalize_embeddings=True)
    dt = time.time() - t0
    total = len(load_corpus(a.corpus))
    print(f"{a.model}: threads={torch.get_num_threads()} max_seq_length={limit} batch={a.batch_size} "
          f"prompt+text tokens p50={lens[len(lens) // 2]} p90={lens[int(len(lens) * 0.9)]} max={lens[-1]} "
          f"truncated={over}/{len(lens)} | "
          f"{a.n / dt:.1f} docs/s -> corpus of {total}: {total / (a.n / dt) / 60:.1f} min")


if __name__ == "__main__":
    main()
