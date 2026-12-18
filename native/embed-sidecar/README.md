# EDT-MCP embedding sidecar (protocol 1)

This standalone process was ported from the owner-authored
MCP-DB-Client embedding sidecar into EDT-MCP (issue #1129). The owner
licenses the port under AGPL-3.0-or-later. No C ABI or search/index store
is part of this crate. EDT-MCP builds and versions its own sidecar.

## Build and runtime layout

On Windows x86_64, use an x64 MSVC developer prompt (run
`vcvars64.bat` from a Visual Studio installation). Ensure `where link`
lists Microsoft's linker first, not Git's Unix tool of that name:

```powershell
cd native/embed-sidecar
./build-windows.ps1 -Test
# Optional: set RCORE_SIDECAR_TEST_MODEL_DIR before invoking the script
# to run the opt-in real-model tests.
```

The wrapper builds the locked release and stages a physical copy of
DirectML.dll from the exact ort-sys 2.0.0-rc.12 distribution, in the
release and deps directories, before running cargo test. Do not enable
ort's copy-dylibs feature: its implicit symlink/copy routine can fail when
Cargo output directories are missing or symlinks are unavailable. The
wrapper does not need Developer Mode or administrator privileges.
The wrapper uses `target/` by default; set `CARGO_TARGET_DIR` to a fresh
directory to verify a clean build. It creates all staging directories.

On Linux x86_64, build in a glibc 2.28 environment (the CI workflow uses
manylinux_2_28), then test:

```sh
cd native/embed-sidecar
bash build-linux.sh
```

This wrapper downloads Microsoft's official CPU ONNX Runtime 1.24.2
Linux x64 archive, verifies its pinned SHA-256, checks its ABI, and sets
`ORT_LIB_LOCATION` and `ORT_PREFER_DYNAMIC_LINK=1` for ort-sys rc.12
(API 24). It stages the shared library before running the locked release
tests. The Linux static archive from ort-sys requires a newer glibc and
is not used. The workflow checks both ELF files against the ABI limits
and checks the executable's `$ORIGIN` RUNPATH with `readelf`.

The default build enables the offline `sidecar-model` feature (no
Hugging Face download code). For transport-only tests without native
dependencies use `cargo test --locked --no-default-features`.
The model is not bundled; Java owns model download, process supervision,
indexing and vector cache.

Runtime layout (all files adjacent in the extracted archive directory):

| Platform | Files | Host prerequisites |
|---|---|---|
| Windows x86_64 | rcore-sidecar.exe, DirectML.dll, msvcp140.dll, msvcp140_1.dll, vcruntime140.dll, vcruntime140_1.dll, LICENSE, VC-RUNTIME-NOTICE, THIRD-PARTY-NOTICES, onnxruntime-licenses/, directml-licenses/ | Microsoft Visual C++ x64 2015–2022 Redistributable (dynamic CRT /MD) |
| Linux x86_64 | rcore-sidecar, libonnxruntime.so.1.24.2, libonnxruntime.so.1 (physical copy of libonnxruntime.so.1.24.2 in the archive), LICENSE, THIRD-PARTY-NOTICES, BUILD-INFO, onnxruntime-licenses/ | glibc >= 2.28, GCC 8-era ABI (GLIBCXX_3.4.25, CXXABI_1.3.11, GCC_7.0.0) |

ONNX Runtime 1.24.2 is statically linked on Windows; no onnxruntime.dll
is shipped. Linux dynamically links the official CPU-only shared library.
The loader needs the SONAME `libonnxruntime.so.1` in the same directory as
the binary. The local Linux build produces a relative symlink; CI materializes it as an
identical physical copy before packaging and smoke-tests that copy.
No system ONNX Runtime installation or `LD_LIBRARY_PATH` is needed. Ship
the corresponding upstream license and third-party notices alongside it.
Windows CPU and DirectML are compiled in; the DLL must be present even
for CPU mode. Never use the system DirectML.dll as a substitute.
CI checks Windows imports with `dumpbin /dependents` against an allow-list
and checks that every non-system import exists in the extracted archive.
The smoke test also checks the paths of all loaded CRT and DirectML modules
while the RPC process is alive.
Both archives include `onnxruntime-licenses/LICENSE` and
`onnxruntime-licenses/ThirdPartyNotices.txt` from the official 1.24.2
packages. Windows also includes `directml-licenses/LICENSE.txt`,
`directml-licenses/LICENSE-CODE.txt`, and
`directml-licenses/ThirdPartyNotices.txt` from Microsoft.AI.DirectML 1.15.4;
CI checks that the official package contains the exact shipped DLL.
The `THIRD-PARTY-NOTICES` file is generated with pinned cargo-about 0.9.3
from the locked dependency graphs of both platforms, failing on unknown
or unaccepted licenses. Preserve all these files in the release archives.
For local packaging, generate notices with
`cargo about generate --locked --fail -o <release-dir>/THIRD-PARTY-NOTICES about.hbs`
using cargo-about 0.9.3; on Windows also run
`tools/stage-windows-licenses.ps1 -ReleaseDir <release-dir>`.
See [native build instructions](../../docs/semantic-embeddings.md#native-build-and-sidecar-release)
for the archive layout and release guard.
Rust is pinned in rust-toolchain.toml; CI pins the Linux image by digest
and runs transport-only tests on both platforms in addition to release tests.

The reusable workflow .github/workflows/sidecar.yml packages and smoke
tests each binary in an extracted directory and uploads the archive and
its SHA-256 side file. Each archive includes `BUILD-INFO` with the source
commit SHA, workflow run ID, and ONNX Runtime version. It does not publish a release. Java should fall back
to keyword-only search with an actionable message when no matching
sidecar is installed.

### Transport

UTF-8 JSON lines on stdin/stdout: one request per line, one response per line,
flushed immediately; requests execute serially in arrival order. The optional
`id` (any JSON value, default null) is echoed. There is no startup banner.
ORT/tracing warnings and errors go to stderr; drain it separately. An ONNX Runtime
message that is not UTF-8 is decoded with the Windows ANSI code page, otherwise
its invalid bytes are written as `\xNN`. EOF exits normally; `shutdown`
acknowledges then exits. On Linux the process registers
`PR_SET_PDEATHSIG(SIGKILL)`. Java must supply its own process ID via
`RCORE_SIDECAR_PARENT_PID` or `--parent-pid <pid>` (the flag wins);
a mismatch exits nonzero on stderr, including
reparenting before startup. Without either setting only a parent change during
registration can be detected. Spawn from a dedicated long-lived Java thread:
Linux parent-death signals follow the spawning thread, not just the process.
PID 1 is valid when it is the expected JVM. On Windows Java must place each
sidecar in a Job Object with `KILL_ON_JOB_CLOSE`. The flag is accepted
on Windows but does not replace the Job Object. Unknown arguments,
repeated flags and invalid flag PIDs exit nonzero with a stderr diagnostic.

Request: `{"id":1,"method":"info","params":{}}`.
Success: `{"id":1,"ok":true,"result":{...}}`.
Error: `{"id":1,"ok":false,"error":{"code":"bad_payload","message":"..."}}`.
This is not JSON-RPC: the `jsonrpc` field is rejected.
Blank/whitespace-only lines are ignored. Invalid UTF-8 or malformed JSON
receives `bad_payload` with its top-level ID if recoverable (otherwise null);
valid JSON with a bad request shape echoes its ID.
The line limit is 8 MiB excluding LF (oversized lines are drained, with
`request_too_large` and null ID); each text including the prefix is limited to
65,536 Unicode scalar values before tokenization (`text_too_large`).
An embed request can contain at most 1024 texts (`request_too_large`).
Errors do not stop the protocol. Error codes: `bad_payload`,
`unknown_method`, `model_load_failed`, `not_configured`, `embed_failed`,
`tokenize_failed`, `internal`, `request_too_large`, `text_too_large`, `invalid_config`.
Tokenization failures are reported as `tokenize_failed` rather than
`embed_failed` (an inference failure). An error never carries partial vectors.

### configure

```json
{"id":1,"method":"configure","params":{"model_path":"/models/user2","model_file":"model-int8.onnx","max_length":512,"intra_threads":4,"device":"cpu","truncate_dim":256,"query_prefix":"","document_prefix":""}}
```

`model_path` is required (a local directory); `model_file` defaults to
`model.onnx` and must be a single ONNX filename in that directory. Use a
self-contained ONNX graph with transformer inputs `input_ids`,
`attention_mask` (optional `token_type_ids`) and token embeddings
`last_hidden_state`. Required companion files: `tokenizer.json`,
`tokenizer_config.json` (valid `pad_token`, `model_max_length`, right
padding and truncation), `config.json` (pad token id),
`modules.json`, `1_Pooling/config.json`. `special_tokens_map.json` is
optional; the tokenizer must already contain its special tokens when omitted.
The module chain must be Transformer + mean Pooling (including prompt tokens),
optionally Normalize. Dense, last-token and other chains are rejected until
supported. The sidecar applies masked mean pooling and L2 normalization.

`max_length` defaults to 512, range 2–512, capped by model/tokenizer limits.
`intra_threads` defaults to max(1, floor(available_parallelism / 2))
per session, where available_parallelism is Rust's available logical CPU
count (1 if unavailable). Explicit values must be in 1..=available_parallelism
and sessions × intra_threads must not exceed 2 × available_parallelism;
violations return `invalid_config` with the applicable limit.
Tokenizer-internal parallelism is disabled in the sidecar; ONNX sessions
provide the parallelism instead. `sessions` defaults to
1 (conservative fixed RAM budget), range 1–4. `micro_batch` defaults to 1,
range 1–32; opt-in only for documents. `device` defaults to `cpu` when omitted from the RPC request.
Explicit `auto` selects the Windows hardware D3D12 adapter with the most dedicated VRAM
only if it has at least 1900 MiB of dedicated video memory (nominal 2 GB cards and above);
otherwise it selects CPU with a fallback reason. Shared system memory does not count toward the floor.
`dml` explicitly requests Windows DirectML regardless of that floor; initialization failure stops explicit GPU mode
while auto falls back to CPU with the reason (ORT may partition unsupported graph operations onto CPU).
DirectML uses one session and disables memory pattern and parallel execution.
Explicit `cpu` preserves requested micro-batching; auto CPU fallback uses singleton inference. `truncate_dim`, if
omitted, uses the full model dimension. Both prefixes default to empty: Java
can apply its own templates exactly once. For USER2, use `search_query: `
and `search_document: ` either in Java or configure, never both.

The success result contains:

- `configured:true`, `model_fingerprint` (lowercase SHA-256 of exact ONNX
  bytes), `file_sha256` (filename-to-SHA-256 map for every loaded file);
- `max_length` (effective tokenizer truncation), `model_dim`, `dim` (default
  output dimension), `module_chain:["mean_pooling","l2_normalize"]`;
- `device`, `adapter_name`, `dedicated_vram` (bytes), `fallback_reason`, `sessions_reason`, `intra_threads`, `sessions`, `inference_batch_size` (document
  micro-batch size), `query_batch_size:1`,
  `query_prefix`, `document_prefix`.

Each session owns an independent model instance (memory scales with sessions).
A valid configure attempt unloads all old sessions before loading new ones. A load failure leaves the process
unconfigured; malformed configuration does not replace the old model.
Include the hashes, effective limits, prefixes, chain and output dimension
in Java's cache identity. No network fetches occur in the sidecar.

### embed

```json
{"id":2,"method":"embed","params":{"texts":["search_document: first method","search_document: second method"],"role":"document","truncate_dim":256}}
```

`role` is `document` or `query` (lowercase). The optional `truncate_dim`
overrides the configured default for this request; it must be in 1..model_dim.
After taking the first d components, the vector is re-normalized. The result
is `{"dim":256,"encoding":"base64-f32le","vectors":["...","..."]}`.
Each string is standard padded Base64 of exactly `dim * 4` bytes, IEEE 754
float32, **little endian**, no header. Count and order match input. An empty
list returns an empty list. All vectors are finite and have unit, nonzero
norm; any inference/count/dimension/norm error fails the whole request.
Java can decode with Base64 and a little-endian ByteBuffer, then convert to
float16 for storage if desired.

By default every text is inferred independently at **batch 1**, across
independent sessions; a JSON batch is only a transport batch. With
`micro_batch > 1`, document texts are sorted by actual truncated token count
and grouped into small ONNX batches, then results restored to input order.
Query texts always use singletons. Micro-batching is experimental; include
its setting in the cache identity and do not enable without quality validation. Dynamic activation quantization can change a vector when its
neighbours change; singleton inference prevents incremental/full-index drift.
Do not compare batched dynamic-int8 benchmark output with persisted singleton
vectors as if identical.

**Query priority:** Java must run a separate query-only sidecar (one session,
small thread budget) alongside its bulk sidecar, with identical model hashes,
limits, prefixes and truncation. The protocol is serial, so a dedicated session
inside this process would still wait behind the stdin/stdout dispatch loop.
Send bulk work in small requests (e.g. 32 texts); do not enqueue queries on
the bulk stream. The query process costs an additional model copy but never
waits behind bulk requests.

### info / shutdown

`{"id":3,"method":"info"}` returns
`{"protocol":1,"version":"0.1.1","fastembed":true,"directml":true,"model":{...}}`
where `model` is the configure result or null and `directml` reports compiled
support, not device availability. `{"id":4,"method":"shutdown"}` returns
`{"shutdown":true}` and terminates.

### USER2 export and measurement

Scripts in `tools/` work with a local sentence-transformers snapshot and a
separate Python environment. Export requires torch, transformers, onnx and
onnxruntime; measurement also needs sentence-transformers and numpy. Use a
pinned upstream revision, no downloads during conversion or measurement.
The exact export command, pinned dependencies and model release procedure
are in [the model release guide](../../tools/semantic-model/README.md).

```sh
python tools/export_modernbert.py <snapshot-dir> <output-dir>
python tools/check_modernbert.py <snapshot-dir> <output-dir> <semantic-bench-dir>
```

The export writes a self-contained fp32 graph and a rowwise-activation int8 graph
(reduced-range per-column MatMul weights, per-row embedding weights), along with tokenizer/module configs.
The raw Python check and native acceptance script use real bilingual method/query samples, including long
truncated texts. The original throughput recipe uses CPU-only ORT on 2,000 deterministic Jet
pwsd documents at 4 intra-op threads, batch 1 and 32. The benchmark corpus
is read-only and not copied into this repository. The real-model Rust test
checks the actual sidecar's int8 document invariance and fingerprint.
The optional `--dynamic-baseline` export reproduces batch-dependent per-tensor
activation quantization; it is an experiment, not the recommended model.
For actual binary throughput (same sample, including the wire protocol):

```sh
python tools/check_sidecar.py <sidecar-executable> <output-dir> <semantic-bench-dir>
```

For the revised acceptance run (200 real method descriptions and 200 real queries,
256 dimensions, actual release binary), and alternating throughput:

```sh
python tools/quantize_candidates.py <output-dir> <semantic-bench-dir> --candidate weight
python tools/quantize_candidates.py <output-dir> <semantic-bench-dir> --candidate static
python tools/measure_sidecar.py <sidecar-executable> <output-dir> <snapshot-dir> <semantic-bench-dir> --phase quality
python tools/measure_sidecar.py <sidecar-executable> <output-dir> <snapshot-dir> <semantic-bench-dir> --phase speed
python tools/check_session_identity.py <sidecar-executable> <output-dir> --harness <semantic-bench-dir>
python tools/check_session_identity.py <sidecar-executable> <output-dir> --count 48 --rounds 3 --baseline <pre-fix-executable>
```

See [measured export parity, batch drift and throughput](tools/MEASUREMENTS.md).
For the tested 12-logical-CPU VM, the recommended USER2 bulk configuration
is the rowwise model, four sessions of two intra-op threads, singleton
inference, 512 tokens and 256 dimensions; use a separate one-session/two-thread
query process. The protocol retains the conservative one-session default.
The measured embedding-only ERP projection for the bulk pool is about 121
minutes under full machine load, not tens of minutes.



