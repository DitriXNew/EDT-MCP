# SPDX-License-Identifier: AGPL-3.0-or-later
"""Smoke the actual extracted release binary, not a cargo test executable."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import struct
import subprocess
import math
import uuid
import tempfile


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


APP_LOCAL = frozenset(("vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll",
                       "msvcp140_1.dll", "directml.dll"))


def verify_windows_modules(directory, imports, modules):
    directory = directory.resolve()
    files = {file.name.lower() for file in directory.iterdir() if file.is_file()}
    required = {name.lower() for name in imports}
    if not required or not required <= APP_LOCAL:
        raise ValueError(f"Unexpected app-local dependency list: {required}")
    if missing := required - files:
        raise ValueError(f"Missing app-local imports in archive: {missing}")
    loaded = set()
    for module in modules:
        module = Path(module)
        name = module.name.lower()
        if name in APP_LOCAL:
            print(f"Loaded {name}: {module}")
            if module.resolve().parent != directory:
                raise ValueError(f"Loaded {name} outside extracted archive: {module}")
            loaded.add(name)
    if missing := required - loaded - {"directml.dll"}:
        raise ValueError(f"Imported CRT not loaded: {missing}")


def windows_modules(pid):
    powershell = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"
    result = subprocess.run(
        [str(powershell), "-NoProfile", "-NonInteractive", "-Command",
         "$ErrorActionPreference = 'Stop'; [Console]::OutputEncoding = [Text.Encoding]::UTF8; "
         f"(Get-Process -Id {pid}).Modules | ForEach-Object {{ $_.FileName }}"],
        capture_output=True, encoding="utf-8", timeout=30, check=True)
    modules = result.stdout.splitlines()
    if not modules:
        raise ValueError(f"No loaded modules found for live sidecar {pid}")
    return modules


def rpc_session(binary, requests, local_imports):
    # Drain stderr to a file so a verbose ORT cannot deadlock the RPC pipe.
    with tempfile.TemporaryFile() as stderr, subprocess.Popen(
            [str(binary), "--parent-pid", str(os.getpid())],
            encoding="utf-8", cwd=binary.parent, stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=stderr) as process:
        def exchange():
            replies = []
            for request in requests:
                process.stdin.write(json.dumps(request) + "\n")
                process.stdin.flush()
                reply = json.loads(process.stdout.readline())
                replies.append(reply)
                if local_imports is not None and request["id"] == 3:
                    assert reply["ok"] is True, reply
                    # The next request (including shutdown) has not been sent.
                    verify_windows_modules(binary.parent, local_imports, windows_modules(process.pid))
            process.stdin.close()
            assert not process.stdout.read(), "Unexpected extra stdout"
            assert process.wait() == 0, "Sidecar exited abnormally"
            return replies

        with ThreadPoolExecutor(max_workers=1) as executor:
            future = executor.submit(exchange)
            try:
                return future.result(timeout=120)
            except BaseException:
                process.kill()
                process.wait()
                stderr.seek(0)
                print(stderr.read().decode("utf-8", errors="replace"))
                raise


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary", type=Path)
    model = p.add_mutually_exclusive_group()
    model.add_argument("--model-dir", type=Path)
    model.add_argument("--fixture-dir", type=Path)
    p.add_argument("--model-file", default="model-int8.onnx")
    p.add_argument("--device", choices=("auto", "cpu", "dml"), default="auto")
    p.add_argument("--windows-imports", type=Path, help="app-local dependency list from dumpbin")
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
    local_imports = a.windows_imports.read_text(encoding="ascii").splitlines() if a.windows_imports else None
    if local_imports is not None and (os.name != "nt" or not a.model_dir):
        p.error("--windows-imports requires Windows and a model/fixture")
    replies = rpc_session(binary, requests, local_imports)
    assert len(replies) == len(requests), replies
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
