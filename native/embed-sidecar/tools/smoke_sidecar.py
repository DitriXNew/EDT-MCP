# SPDX-License-Identifier: AGPL-3.0-or-later
"""Smoke the actual extracted release binary, not a cargo test executable."""
import argparse
import base64
import json
import os
from pathlib import Path
import struct
import subprocess
import math
import uuid


def make_fixture(directory):
    """A tiny opset-17 Gather graph, with input_ids + attention_mask, dynamic
    batch/sequence, and last_hidden_state from table [[0,0],[1,2],[3,4]].
    Serialized ONNX ModelProto (IR 8); no Python ML dependencies or downloads.
    """
    directory.mkdir(parents=True, exist_ok=False)
    (directory / "model.onnx").write_bytes(base64.b64decode(
        "CAgSC3Jjb3JlIHNtb2tlOvQBCi0KBXRhYmxlCglpbnB1dF9pZHMSEWxhc3RfaGlkZGVuX3N0YXRlIgZHYXRoZXISC3RpbnlfZ2F0aGVy"
        "KicIAwgCEAEiGAAAAAAAAAAAAACAPwAAAEAAAEBAAACAQEIFdGFibGVaKAoJaW5wdXRfaWRzEhsKGQgHEhUKBxIFYmF0Y2gKChIIc2VxdWVuY2Va"
        "LQoOYXR0ZW50aW9uX21hc2sSGwoZCAcSFQoHEgViYXRjaAoKEghzZXF1ZW5jZWI0ChFsYXN0X2hpZGRlbl9zdGF0ZRIfCh0IARIZCgcSBWJhdGNo"
        "CgoSCHNlcXVlbmNlCgIIAkICEBE="))
    files = {
        "tokenizer.json": {
            "version": "1.0", "truncation": None, "padding": None,
            "added_tokens": [], "normalizer": None, "pre_tokenizer": {"type": "Whitespace"},
            "post_processor": None, "decoder": None,
            "model": {"type": "WordLevel", "vocab": {"[PAD]": 0, "[UNK]": 1, "probe": 2},
                      "unk_token": "[UNK]"},
        },
        "tokenizer_config.json": {"pad_token": "[PAD]", "model_max_length": 16},
        "config.json": {"pad_token_id": 0, "max_position_embeddings": 16},
        "modules.json": [{"type": "Transformer", "path": ""},
                         {"type": "Pooling", "path": "1_Pooling"}],
        "1_Pooling/config.json": {"pooling_mode_mean_tokens": True, "word_embedding_dimension": 2},
    }
    for name, data in files.items():
        path = directory / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data), encoding="utf-8")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary", type=Path)
    model = p.add_mutually_exclusive_group()
    model.add_argument("--model-dir", type=Path)
    model.add_argument("--fixture-dir", type=Path)
    p.add_argument("--model-file", default="model-int8.onnx")
    p.add_argument("--device", choices=("auto", "cpu", "dml"), default="auto")
    a = p.parse_args()
    if a.fixture_dir:
        make_fixture(a.fixture_dir)
        a.model_dir, a.model_file = a.fixture_dir, "model.onnx"
    requests = [{"id": 1, "method": "info"}]
    if a.model_dir:
        requests.extend([
            {"id": 2, "method": "configure", "params": {
                "model_path": str(a.model_dir.resolve()), "model_file": a.model_file,
                "intra_threads": 1, "truncate_dim": 2, "device": a.device}},
            {"id": 3, "method": "embed", "params": {"texts": ["probe"], "role": "query"}},
        ])
    binary = a.binary.resolve()
    missing = binary.parent / ("missing-model-" + uuid.uuid4().hex)
    requests.append({"id": 4, "method": "configure", "params": {
        "model_path": str(missing), "intra_threads": 1}})
    requests.append({"id": 5, "method": "shutdown"})
    out = subprocess.run(
        [str(binary), "--parent-pid", str(os.getpid())],
        input="".join(json.dumps(r) + "\n" for r in requests),
        encoding="utf-8", cwd=binary.parent, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, timeout=120, check=True,
    )
    replies = [json.loads(line) for line in out.stdout.splitlines()]
    assert len(replies) == len(requests), out
    for request, reply in zip(requests, replies):
        assert reply["id"] == request["id"], reply
        if request["id"] == 4:
            assert reply["ok"] is False and reply["error"]["code"] == "model_load_failed", reply
        else:
            assert reply["ok"] is True, reply
    assert replies[-1]["result"]["shutdown"] is True, replies[-1]
    info = replies[0]["result"]
    assert info["protocol"] == 1 and info["fastembed"] is True and info["model"] is None, info
    assert info["directml"] == (os.name == "nt"), info
    if a.model_dir:
        configured = replies[1]["result"]
        assert configured["device"] in ("dml", "cpu"), configured
        if a.device != "auto":
            assert configured["device"] == a.device, configured
        elif configured["device"] == "cpu":
            assert configured["fallback_reason"], configured
        print("Effective configuration:", configured)
        result = replies[2]["result"]
        assert result["dim"] == 2 and result["encoding"] == "base64-f32le", result
        assert len(result["vectors"]) == 1, result
        vector = struct.unpack("<2f", base64.b64decode(result["vectors"][0], validate=True))
        assert all(map(math.isfinite, vector)) and abs(math.hypot(*vector) - 1) < 1e-5, vector
        if a.fixture_dir:
            assert abs(vector[0] - 0.6) < 1e-6 and abs(vector[1] - 0.8) < 1e-6, vector
    print(f"Packaged sidecar smoke passed: {binary} ({len(replies)} replies)")


if __name__ == "__main__":
    main()
