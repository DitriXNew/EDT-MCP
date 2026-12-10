# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exact 4x2 vs 1x4 and alone-vs-mixed checks; optional alternating throughput.

Uses only the Python standard library (except for optional --harness Jet data).
All model files are read-only. By default samples BSL from this checkout.
"""
import argparse
import ctypes
import json
import os
from pathlib import Path
import random
import re
import statistics
import subprocess
import sys
import time


def cpu_percent():
    def tick():
        if os.name == "nt":
            vals = [ctypes.c_ulonglong() for _ in range(3)]
            if not ctypes.windll.kernel32.GetSystemTimes(*(ctypes.byref(v) for v in vals)):
                raise OSError("GetSystemTimes")
            idle, kernel, user = (v.value for v in vals)
            return idle, kernel + user
        fields = list(map(int, Path("/proc/stat").read_text().splitlines()[0].split()[1:9]))
        return fields[3] + fields[4], sum(fields)
    i, t = tick()
    time.sleep(0.5)
    i2, t2 = tick()
    return round(100 * (1 - (i2 - i) / (t2 - t)), 1)


def thread_count(pid):
    if os.name != "nt":
        return int(next(line.split()[1] for line in
                        Path(f"/proc/{pid}/status").read_text().splitlines()
                        if line.startswith("Threads:")))
    from ctypes import wintypes as w

    class ThreadEntry(ctypes.Structure):
        _fields_ = [("dwSize", w.DWORD), ("cntUsage", w.DWORD),
                    ("th32ThreadID", w.DWORD), ("th32OwnerProcessID", w.DWORD),
                    ("tpBasePri", w.LONG), ("tpDeltaPri", w.LONG), ("dwFlags", w.DWORD)]

    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.CreateToolhelp32Snapshot.argtypes = [w.DWORD, w.DWORD]
    kernel.CreateToolhelp32Snapshot.restype = w.HANDLE
    kernel.Thread32First.argtypes = kernel.Thread32Next.argtypes = [w.HANDLE, ctypes.POINTER(ThreadEntry)]
    kernel.Thread32First.restype = kernel.Thread32Next.restype = w.BOOL
    kernel.CloseHandle.argtypes = [w.HANDLE]
    snapshot = kernel.CreateToolhelp32Snapshot(4, 0)  # TH32CS_SNAPTHREAD
    if snapshot == ctypes.c_void_p(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        entry = ThreadEntry(dwSize=ctypes.sizeof(ThreadEntry))
        present = kernel.Thread32First(snapshot, ctypes.byref(entry))
        count = 0
        while present:
            count += entry.th32OwnerProcessID == pid
            present = kernel.Thread32Next(snapshot, ctypes.byref(entry))
        assert count > 0, f"no threads found for {pid}"
        return count
    finally:
        kernel.CloseHandle(snapshot)


class Sidecar:
    def __init__(self, binary, model_dir, sessions, threads):
        self.proc = subprocess.Popen([str(binary.resolve())],
            env={**os.environ, "RCORE_SIDECAR_PARENT_PID": str(os.getpid())},
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, encoding="utf-8")
        try:
            params = dict(model_path=str(model_dir.resolve()), model_file="model-int8.onnx",
                sessions=sessions, micro_batch=1, truncate_dim=256, max_length=512,
                query_prefix="search_query: ", document_prefix="search_document: ")
            if threads is not None:
                params["intra_threads"] = threads
            self.info = self.call("configure", params)
        except BaseException:
            self.close()
            raise

    def call(self, method, params):
        self.proc.stdin.write(json.dumps(dict(method=method, params=params), ensure_ascii=False)+"\n")
        self.proc.stdin.flush()
        reply = json.loads(self.proc.stdout.readline())
        if not reply["ok"]:
            raise RuntimeError(reply["error"])
        return reply["result"]

    def embed(self, texts, role="document"):
        result = self.call("embed", dict(texts=texts, role=role))
        assert result["dim"] == 256 and len(result["vectors"]) == len(texts)
        return result["vectors"]

    def close(self):
        self.proc.stdin.close()
        self.proc.wait()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()


def sample(harness, count):
    if harness:
        sys.path.insert(0, str(harness))
        from bench.docs import load_corpus, embed_text
        docs = [embed_text(d, "pwsd") for d in random.Random(1129).sample(load_corpus("jet"), count)]
    else:
        root = Path(__file__).resolve().parents[3]
        docs = []
        for path in sorted(root.glob("**/*.bsl")):
            if "target" in path.parts:
                continue
            source = path.read_text(encoding="utf-8-sig")
            docs.extend(m.group(0) for m in re.finditer(
                r"(?ims)^\s*(?:Процедура|Функция)\s+.*?^\s*(?:КонецПроцедуры|КонецФункции)\b", source))
        docs = random.Random(1129).sample(docs, min(count, len(docs)))
    assert len(docs) >= count, f"only {len(docs)} input texts for requested {count}"
    return docs


def log(**row):
    print(json.dumps(row), flush=True)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary", type=Path)
    p.add_argument("model_dir", type=Path)
    p.add_argument("--harness", type=Path, help="optional semantic-bench Jet corpus")
    p.add_argument("--count", type=int, default=16)
    p.add_argument("--rounds", type=int, default=0, help="alternating throughput rounds")
    p.add_argument("--baseline", type=Path, help="pre-fix binary for same-config 4x2 comparison")
    p.add_argument("--resident-pairs", type=int, default=0,
                   help="additional alternating 4x2 runs with both processes warm/resident")
    a = p.parse_args()
    docs = sample(a.harness, a.count)
    probe = docs[:16]
    with Sidecar(a.binary, a.model_dir, 1, 4) as sc:
        reference = {role: sc.embed(probe, role) for role in ("document", "query")}
    with Sidecar(a.binary, a.model_dir, 4, 2) as sc:
        for role in reference:
            mixed = sc.embed(probe, role)
            alone = [sc.embed([text], role)[0] for text in probe]
            assert reference[role] == mixed == alone, f"{role} session/batch drift"
            log(role=role, count=len(probe), cross_session_byte_equal=True, alone_mixed_byte_equal=True)
    configs = [("default", a.binary, 1, None), ("4x2", a.binary, 4, 2)]
    if a.baseline:
        configs.append(("before_4x2", a.baseline, 4, 2))
    rates = {label: [] for label, *_ in configs}
    for round_no in range(a.rounds):
        # Reverse the order each round to avoid systematically favoring one arm.
        for label, binary, sessions, threads in (configs if round_no % 2 == 0 else configs[::-1]):
            before = cpu_percent()
            with Sidecar(binary, a.model_dir, sessions, threads) as sc:
                sc.embed(docs[:min(16, len(docs))])
                idle_threads = thread_count(sc.proc.pid)
                load = cpu_percent()
                start = time.perf_counter()
                for i in range(0, len(docs), 32):
                    sc.embed(docs[i:i+32])
                elapsed = time.perf_counter() - start
                rate = len(docs)/elapsed
                rates[label].append(rate)
                log(round=round_no+1, config=label, sessions=sessions,
                    threads=sc.info["intra_threads"], idle_process_threads=idle_threads, cpu_before=before,
                    cpu_before_timing=load, count=len(docs), seconds=elapsed, docs_s=rate)
    for label, values in rates.items():
        if values:
            log(config=label, median_docs_s=statistics.median(values), min_docs_s=min(values), max_docs_s=max(values))
    if a.resident_pairs:
        assert a.baseline, "--resident-pairs requires --baseline"
        with Sidecar(a.binary, a.model_dir, 4, 2) as new, Sidecar(a.baseline, a.model_dir, 4, 2) as old:
            configs = [("new_4x2", new), ("before_4x2", old)]
            for _, sc in configs:
                sc.embed(docs[:min(16, len(docs))])
            rates = {label: [] for label, _ in configs}
            for pair in range(a.resident_pairs):
                for label, sc in (configs if pair % 2 == 0 else configs[::-1]):
                    threads = thread_count(sc.proc.pid)
                    load = cpu_percent()
                    start = time.perf_counter()
                    for i in range(0, len(docs), 32):
                        sc.embed(docs[i:i+32])
                    elapsed = time.perf_counter() - start
                    rate = len(docs)/elapsed
                    rates[label].append(rate)
                    log(resident_pair=pair+1, config=label, idle_process_threads=threads,
                        cpu_before_timing=load, count=len(docs), seconds=elapsed, docs_s=rate)
            for label, values in rates.items():
                log(resident_config=label, median_docs_s=statistics.median(values),
                    min_docs_s=min(values), max_docs_s=max(values))


if __name__ == "__main__":
    main()
