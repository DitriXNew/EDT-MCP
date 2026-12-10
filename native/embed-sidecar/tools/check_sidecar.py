# SPDX-License-Identifier: AGPL-3.0-or-later
"""Measure the real sidecar's singleton path on the same Jet pwsd sample."""
import argparse
import base64
import json
import random
import subprocess
import sys
import time
from pathlib import Path

import numpy as np


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("sidecar", type=Path)
    p.add_argument("model_dir", type=Path)
    p.add_argument("harness", type=Path)
    p.add_argument("--model", default="model-int8.onnx")
    p.add_argument("--count", type=int, default=2000)
    a = p.parse_args()
    sys.path.insert(0, str(a.harness))
    from bench.docs import embed_text, load_corpus
    docs = ["search_document: " + embed_text(d, "pwsd")
            for d in random.Random(1129).sample(load_corpus("jet"), 2000)[:a.count]]
    with subprocess.Popen([str(a.sidecar.resolve())], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, text=True, encoding="utf-8") as proc:
        request_id = 0

        def call(method, params=None):
            nonlocal request_id
            request_id += 1
            line = json.dumps({"id": request_id, "method": method, "params": params},
                              ensure_ascii=False)
            proc.stdin.write(line + "\n")
            proc.stdin.flush()
            response = json.loads(proc.stdout.readline())
            assert response["id"] == request_id, response
            if not response["ok"]:
                raise RuntimeError(response["error"])
            return response["result"]

        config = call("configure", {"model_path": str(a.model_dir.resolve()),
                                    "model_file": a.model, "intra_threads": 4,
                                    "max_length": 512, "truncate_dim": 256})
        print("configure", {key: config[key] for key in
                            ("model_fingerprint", "max_length", "dim", "sessions")}, flush=True)

        def embed(batch):
            result = call("embed", {"role": "document", "texts": batch})
            assert result["encoding"] == "base64-f32le"
            assert len(result["vectors"]) == len(batch)
            vectors = np.array([np.frombuffer(base64.b64decode(v), dtype="<f4")
                                for v in result["vectors"]])
            assert vectors.shape == (len(batch), 256)
            assert np.isfinite(vectors).all()
            assert np.allclose(np.linalg.norm(vectors, axis=1), 1, atol=1e-5)
            return vectors

        single = embed([docs[0]])[0]
        mixed = embed([docs[1], docs[0], docs[2]])[1]
        assert np.array_equal(single, mixed), "document batch drift"
        start = time.perf_counter()
        for i in range(0, len(docs), 32):
            embed(docs[i:i + 32])
        elapsed = time.perf_counter() - start
        speed = len(docs) / elapsed
        print(f"native {a.model} count={len(docs)} seconds={elapsed:.2f} "
              f"docs/s={speed:.3f} ERP_minutes={94438/speed/60:.2f}", flush=True)
        call("shutdown")
        assert proc.wait() == 0


if __name__ == "__main__":
    main()
