# Built-in semantic embeddings

For an overview of the index, search modes and workflows, see
[How semantic search works](semantic-search.md).

The semantic search feature is optional and requires EDT 2026.2+. Its keyword
index and OpenAI-compatible provider do not require native code. The built-in
engine runs a separately downloaded sidecar on Windows x86_64 or Linux x86_64.
On macOS or when the sidecar/model is unavailable, search stays keyword-only
unless an embeddings server is configured.

## IDE setup and search

The index and InstanceScope settings live under the current workspace’s `.metadata`. JVM `-D` and environment options provide machine/process-wide overrides of defaults. Model files and the vector cache remain shared under `~/.edt-mcp` by default; `MODEL_DIR` and `CACHE_DIR` override their locations. Model identity keys isolate cached vectors across workspaces.

Open Preferences → MCP Server → Semantic search to choose a provider, scope,
and local or managed model (every control, with screenshots: [preferences reference](semantic-search.md#preferences-reference)). The OpenAI-compatible option accepts a base URL,
model, query/document prefixes, module chain, output and truncation dimensions,
timeout and optional revision. The API key is kept in Eclipse secure storage,
not ordinary preferences; if no secure key is saved, the environment key is used.
Bulk sessions and intra threads show their effective inherited defaults in the page.
An explicit preference takes precedence over the JVM option and then the
environment; leave fields blank to inherit. When Built-in is selected, the
OpenAI-compatible endpoint preferences are retained for switching back but do not
affect the built-in engine; JVM and environment overrides still apply. The page
lists inherited settings and warns about invalid inherited values without blocking
preference saves. Restart EDT to apply provider changes; indexing scope and folder changes require a new indexing pass.

Start indexing explicitly from the `Semantic:` status indicator left of MCP,
or with the indexing tool. The indicator shows the workspace keyword and vector
progress, including estimated rates and time remaining; its menu also stops,
reindexes or clears the workspace index (only after confirmation). Cache export, import and confirmed clearing
are available on the preference page. Clearing the shared cache affects all
registered workspaces, not just the current workspace.

Open the Semantic search view with Ctrl+Alt+Shift+K (Windows/Linux); type a
query or enable Follow selection in BSL editors. Results can be filtered and
opened at their source lines. Quick Access (Ctrl+3) offers a small result list.
Use Find similar methods in the BSL context menu to find duplicates of the
enclosing saved method, or use a selected comment as a natural-language query.
A selected code fragment is not a separate search mode.

Documentation and test folder lists are opt-in. In Preferences → MCP Server → Semantic search,
enter one folder per line. Absolute paths are scanned once by real path; outside-project folders have an empty project name. Relative paths resolve against each open project root.
A `+:path` line (or a bare path) adds folders and may use wildcards; a `-:pattern` line ignores matching files and
folders under every listed folder, with gitignore-style wildcards (no `!` negation or `#` comments). A folder on its own `+:` line is indexed even inside
an ignored one. Settings store the lines joined by the path separator; on Unix the `+:`/`-:` prefix survives that split.
A backslash separates folders on Windows and escapes the next character elsewhere. The **Check** button over each
field lists its current lines' folders without reading or indexing files and reports matching files, folders, ignored entries, oversize files and unread entries.
Only user settings can supply folders; no MCP parameter accepts a path.
Markdown (.md/.markdown) sections and Gherkin (.feature) scenarios are indexed recursively with
methods. A scenario is one document: its title, tags, description and comments plus the feature and rule
headers; steps, tables and doc strings are left out (the line range covers the whole scenario), and
scenarios tagged `@ExportScenarios` are skipped. Hidden folders, .git, node_modules, symlinks, Markdown files larger than 2 MiB, .feature files larger than 32 MiB and invalid UTF-8 files
are excluded; status counts excluded entries and reports up to the first ten paths and reasons per problem list (and the exact remaining count).
Windows reparse points are excluded only if they redirect to another real path (junctions and mount points);
non-redirecting placeholders and deduplicated files are eligible, and 8.3 aliases are expanded for the comparison.
Accepted non-redirecting reparse files are opened normally so Windows cloud/dedup filters can hydrate them;
ordinary files use a no-follow open. Nonempty all-NUL content is rejected as an unreadable placeholder.
On other systems only regular files are read: a FIFO, socket or device named like a document is skipped.
File link/stamp checks run before and after a read and at final reconciliation. Directory link checks
are cached within each run's pre-read, post-read and final-recheck phases, not repeated for each file.
This keeps accidental links out of the index but cannot stop a concurrent writer that swaps a parent
folder for a link mid-read: configure only folders that other OS users cannot write to.
A changed or vanished file or a recognized sharing/lock violation (including English and Russian
Windows messages) gets one automatic retry for the same problem-file set. If the retry still fails and
its end walk observes a different stamp for a problem file,
a subsequent walk matching that end stamp can schedule a further attempt to index the settled file.
A confirmed deletion in the retry's end walk triggers a subsequent run to drop stale chunks.
A later observed stamp change can also trigger a run; an unchanged, persistent sharing or lock violation
does not repeatedly retry. A configured folder whose stored indexing configuration (including the chunker
version) no longer matches is rebuilt automatically even when file stamps are unchanged.
Folder-triggered automatic jobs (including retries and configuration mismatches) are limited to one per
workspace per 30 minutes within the service session; method/model-triggered or explicit jobs
are unaffected. Stable read failures such as access denied or unreadable placeholders retain previous
chunks until a clean read or confirmed deletion; an incompletely walked subtree also retains prior chunks.
Oversize and invalid UTF-8 files are excluded, removing any previously indexed chunks. Stable problems
are reconsidered when the file's own size/mtime changes or on explicit start.
Path-based attributes give hard links the same stamp at enumeration and recheck. Automatic runs skip
reading/hashing an unchanged size/mtime with verified prior chunks; same-size edits that preserve mtime
(or fall within its resolution) can therefore be missed. Explicit start reads and hashes every eligible readable
file, including those with unchanged stamps, and reuses chunks by content hash where possible.
Folder churn does not invalidate a method checkpoint.
Markdown front matter is omitted when a bounded initial delimited block matches the YAML key heuristic.
A block whose first nonblank line starts with `#` is kept as Markdown (that line reads as a heading),
so front matter that opens with a YAML comment is indexed as text rather than dropped.
Folder embeddings have a 768-character budget including path, titles, tags and header; long Markdown sections split
at paragraphs, lines and characters, with one-paragraph overlap when it fits. Extremely long prefixes/headers are clipped only for the vector; full metadata remains searchable.
Document and test chunks use their own stored script for hybrid versus dense routing.
Use `sources=["documentation"]` or `sources=["tests"]` for separate searches, or omit `sources` for all three.
Method filters do not affect folder hits, which include a path, line range, titles and excerpt; scenario
hits also include tags. Run `semantic_index action=start` to reconcile file changes, or wait for the
ten-minute automatic walk (subject to the 30-minute per-workspace job limit). Changing folder preferences or scope marks the published index incomplete until a matching pass is published.
A doc-only change parses no modules: their methods and vectors are carried over (see [Indexing notes](#indexing-notes)).
Tags remain searchable in chunk text; there is no tag filter parameter.
The Gherkin step catalogue is out of scope.
In headless mode use the `EDT_MCP_SEMANTIC_DOC_DIRS` and
`EDT_MCP_SEMANTIC_TEST_DIRS` environment variables (OS path separator).

## Model and settings

The default model is PruhaNLP/USER2-1C-code, upstream revision
`b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4`, rowwise int8 ONNX and 256 output
components. When the engine runs on a GPU (device `gpu`, or `auto` that finds a qualifying
adapter), it uses the fp16 export of the same revision instead (`model-fp16.onnx`, about
300 MB): DirectML cannot run the int8 graph. That machine then embeds documents and queries
with the fp16 graph, so its vectors are not comparable with int8 ones (cosine about 0.998)
and switching between the two rebuilds the index. Java applies the document/query templates. The CPU engine uses
512 tokens and singleton inference. Windows auto mode selects a hardware DirectX 12 adapter
with the most dedicated VRAM, using DirectML, only if it has at least 1900 MiB of
dedicated video memory (nominal 2 GB cards and above). Shared system memory
does not count toward this floor.
If no adapter qualifies or initialization fails, auto falls back to CPU and
reports the reason (including the adapter name and dedicated memory when below the floor).
After a DirectML inference error the next bulk launch halves the GPU batch, down to 1. Only a
failure at batch 1 switches auto's subsequent bulk launches to CPU for the rest of the EDT session
(still the fp16 graph, so the index stays valid). The failed batch can be retried without tripping
the breaker for that error.
Explicit GPU mode selects the best hardware adapter regardless of the 1900 MiB floor
and fails instead of falling back. Query sidecars always use CPU.
Linux is CPU-only. Status reports the bulk and query devices and adapter/VRAM when applicable.
The embedding identity includes the model graph but not the device or GPU batch size: a CPU
fallback keeps the fp16 index, while moving between a CPU-only and a GPU machine setting
(int8 and fp16) starts a new index. The cosine canary still checks for incompatible vectors.

| Environment variable | Default / meaning |
| --- | --- |
| `EDT_MCP_SEMANTIC_PROVIDER` | `builtin`; use `openai` for an embeddings server, `none` for keyword only |
| `EDT_MCP_SEMANTIC_SIDECAR_DIR` | Self-provided directory containing the executable and adjacent runtime files; overrides downloads |
| `EDT_MCP_SEMANTIC_SIDECAR_MIRROR` | Base URL of the pinned release semantic-sidecar-rcore-0.1.1 |
| `EDT_MCP_SEMANTIC_DEVICE` | `auto` (default), `cpu`, or `gpu` (Windows only) |
| `EDT_MCP_SEMANTIC_GPU_BATCH` | 16, integer 1–32; document micro-batch on DirectML |
| `EDT_MCP_SEMANTIC_MIN_RELATIVE_SCORE` | 80, integer 0–100; the Semantic search view hides dense matches below this % of the best (0 hides nothing) |
| `EDT_MCP_SEMANTIC_MODEL_DIR` | Self-provided model directory; never downloaded or modified by the plugin |
| `EDT_MCP_SEMANTIC_MODEL_MIRROR` | Base URL of the pinned release semantic-model-user2-1c-onnx-int8-1.0.0, or -fp16-1.0.0 when the GPU graph is selected |
| `EDT_MCP_SEMANTIC_BULK_SESSIONS` | min(4, max(1, CPU logical cores / 2)) |
| `EDT_MCP_SEMANTIC_INTRA_THREADS` | 2 (1 on a single-core host) |
| `EDT_MCP_SEMANTIC_IDLE_MINUTES` | 10 |
| `EDT_MCP_SEMANTIC_TRUNCATE_DIM` | 256 |

Settings also accept JVM properties after `-vmargs` in `1cedt.ini`; see the
[complete settings table](#all-settings) for spellings and precedence. Each bulk
CPU session loads its own model instance; higher concurrency increases memory usage
and may slow EDT during indexing. Reduce sessions or threads if needed. DirectML clamps
bulk sessions to one and uses micro-batching; queries remain singleton.

The managed model directory is
`<user>/.edt-mcp/models/user2-1c-onnx/<revision>/`; both graphs share it and its other files.
A self-provided directory uses the same flat layout, and is used with the GPU only if it also
holds `model-fp16.onnx` (otherwise it keeps the int8 graph):

    model-int8.onnx
    tokenizer.json
    tokenizer_config.json
    special_tokens_map.json
    config.json
    modules.json
    1_Pooling/config.json

The model mirror serves each file as a separate asset (the pooling config is named
`1_Pooling-config.json`). The sidecar mirror serves the pinned archive for each
supported platform under its original asset name. Both mirrors accept HTTP(S)
base URLs without credentials, query strings or fragments; the JVM properties
`-Dedt.mcp.semantic.modelMirror` and `-Dedt.mcp.semantic.sidecarMirror` override
the corresponding environment variables. Neither has an IDE preference.
Each managed asset has a pinned size and SHA-256, unchanged by the mirror.
Only a start from the IDE that the user confirms downloads the sidecar archive and missing model files, under a
cross-process lock; partial files ending in `.part` are resumed via HTTP
Range, verified and atomically renamed. The indexing job and status vector-progress
line report bytes and, during transfer, rate and ETA for both downloads; status
reports the failure reason. The IDE question names the sizes, source host and target folders,
and offers to download, to choose folders that already hold the files, or to skip and index
without the engine. `semantic_index action=start`, automatic refresh, search and headless EDT
never download; they report that the engine is missing. Eclipse proxy settings and the JVM truststore apply; an HTTPS proxy
requiring Basic authentication needs
`-Djdk.http.auth.tunneling.disabledSchemes=` at JVM startup.

If the pinned model release or an asset returns HTTP 404, point to the exported
model folder or configure a verified mirror. A missing or failed model does not prevent
keyword indexing. Use `EDT_MCP_SEMANTIC_PROVIDER=openai` to select a compatible
embeddings server instead.
Publishing the model requires the Apache-2.0 license text and a NOTICE
identifying the authors, source repository and pinned revision and stating
that the model was modified by conversion to ONNX: rowwise int8 in the CPU release, float16
in the GPU release (`release_model.py` writes each variant's wording).

The engine runs separate bulk and query sidecars, unloaded after the idle
interval. After a successful explicit vector indexing job, query-sidecar startup
is requested in the background; automatic, cancelled or unsuccessful vector jobs
do not pre-warm it. A speculative launch failure does not count toward the breaker;
a crash of an existing resident process does count, even if discovered by pre-warm.
The query process has one session and at most two threads. A query
waiting for a cold start polls startup for at most 200 ms and falls back to BM25
while the sidecar starts; a fresh query can lease it. The `EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS`
(or `-Dedt.mcp.semantic.queryTimeoutSeconds`) budget defaults to 3 seconds (1–30 seconds).
Short caller budgets and interruptions are not sidecar failures: an outstanding
request continues in the same process, and its reply is discarded after matching
its request ID before a new request is sent. A query request is considered stalled
only after max(30 seconds, 3 × configured query budget) from send time. A stalled
sidecar is terminated and counted as a failure. Status shows a slow-query hint
until a query embedding succeeds. Fatal on-demand query startup errors also count toward the breaker.
Three genuine sidecar failures within five minutes open the breaker
for five minutes, after which requests can retry. Windows 10/11 GPU mode requires a DirectX 12 GPU and current drivers. The packaged
sidecar includes app-local VC++ runtime DLLs and DirectML.dll; no separate VC++
redistributable install is required;
corporate AV or AppLocker/WDAC can block unsigned binaries. Linux requires
glibc 2.28 or newer.

## All settings

Semantic settings can be set in the environment or in `1cedt.ini` after
`-vmargs` (one JVM option per line). The precedence is an explicitly set IDE
preference (when available), then the JVM property, then the environment, then
the default. Invalid winning values use defaults and are reported with their
source by `semantic_index action=status`.

| Environment variable | JVM option (append `=value`) | Default / meaning |
| --- | --- | --- |
| `EDT_MCP_SEMANTIC_ENABLED` | `-Dedt.mcp.semantic.enabled` | `true` |
| `EDT_MCP_SEMANTIC_SCOPES` | `-Dedt.mcp.semantic.scopes` | `default` (exported methods except forms); `exported` includes forms; `all` includes private methods |
| `EDT_MCP_SEMANTIC_MAX_RUN_MINUTES` | `-Dedt.mcp.semantic.maxRunMinutes` | 360 for headless leases (GUI leases do not expire) |
| `EDT_MCP_SEMANTIC_PROVIDER` | `-Dedt.mcp.semantic.provider` | `builtin`; `openai` or `none` |
| `EDT_MCP_SEMANTIC_BULK_SESSIONS` | `-Dedt.mcp.semantic.bulkSessions` | max(1, min(4, logical cores / 2)), integer 1–4 |
| `EDT_MCP_SEMANTIC_INTRA_THREADS` | `-Dedt.mcp.semantic.intraThreads` | min(2, logical cores) |
| `EDT_MCP_SEMANTIC_IDLE_MINUTES` | `-Dedt.mcp.semantic.idleMinutes` | 10 |
| `EDT_MCP_SEMANTIC_SIDECAR_DIR` | `-Dedt.mcp.semantic.sidecarDir` | Self-provided sidecar directory, otherwise pinned download |
| `EDT_MCP_SEMANTIC_SIDECAR_MIRROR` | `-Dedt.mcp.semantic.sidecarMirror` | Pinned sidecar release URL (semantic-sidecar-rcore-0.1.1) |
| `EDT_MCP_SEMANTIC_DEVICE` | `-Dedt.mcp.semantic.device` | `auto`; `cpu` or `gpu` (Windows only) |
| `EDT_MCP_SEMANTIC_GPU_BATCH` | `-Dedt.mcp.semantic.gpuBatch` | 16 (1–32); DirectML document micro-batch |
| `EDT_MCP_SEMANTIC_MIN_RELATIVE_SCORE` | `-Dedt.mcp.semantic.minRelativeScore` | 80 (0–100); the Semantic search view hides dense matches below this % of the best |
| `EDT_MCP_SEMANTIC_MODEL_DIR` | `-Dedt.mcp.semantic.modelDir` | Managed model directory; set for self-provided files |
| `EDT_MCP_SEMANTIC_MODEL_MIRROR` | `-Dedt.mcp.semantic.modelMirror` | Pinned model release URL (semantic-model-user2-1c-onnx-int8-1.0.0; -fp16-1.0.0 for the GPU graph) |
| `EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP` | `-Dedt.mcp.semantic.remoteDirtyCap` | 500 |
| `EDT_MCP_SEMANTIC_BATCH_SIZE` | `-Dedt.mcp.semantic.batchSize` | 64 (OpenAI-compatible provider) |
| `EDT_MCP_SEMANTIC_REMOTE_PARALLELISM` | `-Dedt.mcp.semantic.remoteParallelism` | 1 (1–32); concurrent indexing requests of the OpenAI-compatible provider; 1 sends batches one by one |
| `EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS` | `-Dedt.mcp.semantic.queryTimeoutSeconds` | 3 (1–30 seconds); one built-in query budget, separate validation and embedding budgets for OpenAI-compatible endpoints |
| `EDT_MCP_SEMANTIC_TIMEOUT_SECONDS` | `-Dedt.mcp.semantic.timeoutSeconds` | 10 + texts per request (OpenAI-compatible provider) |
| `EDT_MCP_SEMANTIC_MODEL` | `-Dedt.mcp.semantic.model` | `PruhaNLP/USER2-1C-code` |
| `EDT_MCP_SEMANTIC_CACHE_DIR` | `-Dedt.mcp.semantic.cacheDir` | `~/.edt-mcp/semantic-cache` |
| `EDT_MCP_SEMANTIC_URL` | `-Dedt.mcp.semantic.url` | `http://localhost:1234/v1` |
| `EDT_MCP_SEMANTIC_OUTPUT_DIM` | `-Dedt.mcp.semantic.outputDim` | Model descriptor; 1536 for other endpoint models |
| `EDT_MCP_SEMANTIC_TRUNCATE_DIM` | `-Dedt.mcp.semantic.truncateDim` | 256 for USER2; model-specific for other models |
| `EDT_MCP_SEMANTIC_REVISION` | `-Dedt.mcp.semantic.revision` | Descriptor revision for OpenAI-compatible endpoint |
| `EDT_MCP_SEMANTIC_QUERY_TEMPLATE` | `-Dedt.mcp.semantic.queryTemplate` | OpenAI-compatible query prefix from the descriptor |
| `EDT_MCP_SEMANTIC_DOCUMENT_TEMPLATE` | `-Dedt.mcp.semantic.documentTemplate` | OpenAI-compatible document prefix from the descriptor |
| `EDT_MCP_SEMANTIC_CHAIN` | `-Dedt.mcp.semantic.chain` | OpenAI-compatible module chain from the descriptor |
| `EDT_MCP_SEMANTIC_DOC_DIRS` | `-Dedt.mcp.semantic.docDirs` | Documentation folders (OS path separator) |
| `EDT_MCP_SEMANTIC_TEST_DIRS` | `-Dedt.mcp.semantic.testDirs` | Test folders (OS path separator) |
| `EDT_MCP_SEMANTIC_API_KEY` | **Not supported** | Environment for headless and IDE fallback when secure storage is blank; JVM property refused (never use plaintext `1cedt.ini`) |

The built-in bulk defaults favor throughput: indexing may slow EDT down. Each
bulk session loads its own model instance, so memory use grows with the session
count. Reduce sessions and/or intra threads to leave resources for EDT; their
product must not exceed twice the available processors. For example, put
`-Dedt.mcp.semantic.bulkSessions=2` and `-Dedt.mcp.semantic.intraThreads=2`
after `-vmargs`. Status reports the effective sessions × threads and setting sources.
Status and job progress report separate keyword and vector throughput (60-second rolling window,
30-second warm-up), estimated remaining work, ETA, embeddings and cache hits.

To enable an OpenAI-compatible embeddings endpoint, set `EDT_MCP_SEMANTIC_PROVIDER=openai`,
`EDT_MCP_SEMANTIC_URL` (base URL, default `http://localhost:1234/v1`),
`EDT_MCP_SEMANTIC_MODEL` (default `PruhaNLP/USER2-1C-code`) and, if required,
`EDT_MCP_SEMANTIC_API_KEY` in the environment (used in the IDE only when no secure key is saved). The USER2 descriptor defaults to
256 dimensions; `EDT_MCP_SEMANTIC_TRUNCATE_DIM` overrides this. For other model IDs,
set `EDT_MCP_SEMANTIC_OUTPUT_DIM` to the model's output dimension. Untruncated vectors
above 1024 dimensions are refused; truncate only if the model supports it.
`EDT_MCP_SEMANTIC_BATCH_SIZE` defaults to 64 (maximum 256). Set `EDT_MCP_SEMANTIC_TIMEOUT_SECONDS` to override the per-request timeout
(1–3600 seconds; default 10 + number of texts in the request). Indexing timeouts and transient HTTP
failures have bounded retries.
`EDT_MCP_SEMANTIC_REMOTE_PARALLELISM` (default 1, at most 32) sends that many indexing batches to the
endpoint at once; vectors keep the input order, and one failed batch fails the whole call and cancels
the requests still in flight. With more than one, HTTP 429 and 5xx answers are retried up to six times
per batch with doubling backoff (at most 30 s a wait), honour `Retry-After` (seconds or an HTTP date)
by pausing every new request, and halve the parallel requests; each run of successes as long as the
current limit restores one. A `Retry-After` above 60 s ends the run as rate limited instead of sleeping.
Stopping indexing cancels the requests in flight and any pause. Search queries never join the indexing
requests. Status shows the effective value and its source, and a limit reduced by rate limiting.
Built-in searches use one query budget for slot acquisition, canaries and embedding. A cold start continues in the background; searches
poll startup for at most 200 ms and return keyword-only results. The next query
uses a fresh budget. OpenAI-compatible searches use separate validation and
embedding budgets (validation is once per generation).
The budget is configured by `EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS` (1–30 seconds,
default 3). Waiting for startup or a busy slot, cancellation and a short-budget
expiry do not trigger the 60-second keyword-only cooldown. An expired query leaves
its request in flight; the reply is checked by request ID and discarded before a new
request is sent. Only a real stall (from send time, at least 30 seconds or three times
the configured query budget, whichever is greater) terminates the hung query sidecar
and counts toward the breaker. Status reports slow query embeddings until a query
embedding succeeds; raise the query timeout if needed. A failed vector refresh still publishes keywords and
keeps matching vectors from the preceding compatible generation. The coverage reports the reason
for an incomplete vector refresh. Queries cannot confirm model drift; two worker observations
at least five seconds apart are required to change the model epoch.
SOCKS proxies are refused rather than bypassed; for an HTTPS proxy using Basic
authentication, configure `-Djdk.http.auth.tunneling.disabledSchemes=` at JVM startup.
The remote auto-embedding dirty document cap defaults to 500 (`EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP`); explicit start confirms a
paused refresh. The cache is shared across workspaces under the user home unless
`EDT_MCP_SEMANTIC_CACHE_DIR` is set. Source headers and queries are sent to the configured
endpoint; its retention policy governs remote data. Use `EDT_MCP_SEMANTIC_PROVIDER=none` for
keyword-only operation. Vectors are stored as binary16 and ranked by exhaustive
filtered dot product. The shared cache uses a checksummed append-only pack per identity
epoch with a random pack generation header. Pruning scans registered indexes and compacts
packs outside the cache lock, then rechecks the cache generation before swapping files.
It defers while any indexing run is active, skips unreadable registered workspaces
with a reported count, and runs automatically at most daily when packs total at least 64 MiB
(seven-day grace). A synthetic 100,000-entry, 256-dimensional pack on JDK 25/Windows
retained approximately 19.7 MB of heap for its offset index (197 bytes per entry) and
59.0 MB on disk. The 100k × 256 latency benchmark is opt-in via
`-Dedt.mcp.semantic.benchmark=true`; CI runs a small deterministic ranking oracle instead.

## Indexing notes

Indexing covers all open EDT projects in the workspace (configurations, extensions and external objects), and serves committed partial results during
the first run. A rebuild preserves the complete searchable index until its replacement is committed.
An automatic refresh and `semantic_index action=start` parse only the modules that need it and carry the
others over from the published index with their vectors. A module is carried over when its fingerprint
matches: the SHA-256 of the saved module file, of its text and of the `.mdo` next to it. A stored method
depends on nothing else in the workspace except the project's code language and comment format. A pass still parses:

- a module that was skipped or only partly extracted last time, or that has methods without vectors;
- every module of a project in which a module was added, renamed or removed, or whose code language or comment format changed;
- every module after a change of scope or embedding model, after an update of the plugin or of
  EDT's BSL bundles, and for `semantic_index action=reindex`. A full reindex that was
  stopped or failed, at any point after it was accepted, stays due, also after an EDT restart: the next
  pass continues it.

The pass still reads and hashes the saved file of every module twice, before and after the work, so that a
module saved in between goes into the next refresh.
Stopped jobs can resume fingerprint-matched checkpoints with `semantic_index action=start`.
Unavailable modules are counted as skipped; a finished scan can report ready with skipped modules, but the workspace indicator shows incomplete coverage. Changing scope or configured folders marks the published index incomplete until a matching pass is published.
EDT's documentation-comment parser can log an ERROR and fall back to the old comment parser
when a new-format comment is malformed; this is an EDT diagnostic, not a failed indexing job.
The built-in provider reports a keyword-only fallback if the sidecar or model is unavailable.

## Native build and sidecar release

The plugin and product p2 repository contain no native payload. The sidecar
is an independent versioned GitHub release, installed to
`<user>/.edt-mcp/sidecar/<version>/<os>-x86_64/` (`win32` or `linux`).
The pinned release is `semantic-sidecar-rcore-0.1.1`; a build whose pins are
missing reports "Sidecar release not yet published" (use a self-provided
directory then). Both managed assets use pinned sizes and SHA-256,
resumable downloads and verified, atomic extraction (no symlinks or traversal).
The verified archive is retained beside the installation for reuse. A receipt records
the archive SHA-256 and per-file SHA-256 values derived from that archive, so file
integrity checks still work if the download directory is deleted.
A self-provided directory is never modified.

Archive layouts (all runtime files adjacent):

    rcore-sidecar-windows-x86_64.zip
        rcore-sidecar.exe
        DirectML.dll
        msvcp140.dll
        msvcp140_1.dll
        vcruntime140.dll
        vcruntime140_1.dll
        VC-RUNTIME-NOTICE
        LICENSE
        THIRD-PARTY-NOTICES
        BUILD-INFO
        onnxruntime-licenses/{LICENSE,ThirdPartyNotices.txt}
        directml-licenses/{LICENSE.txt,LICENSE-CODE.txt,ThirdPartyNotices.txt}

    rcore-sidecar-linux-x86_64.tar.gz
        rcore-sidecar
        libonnxruntime.so.1.24.2
        libonnxruntime.so.1
        LICENSE
        THIRD-PARTY-NOTICES
        BUILD-INFO
        onnxruntime-licenses/{LICENSE,ThirdPartyNotices.txt}

Build locally via [native/embed-sidecar](../native/embed-sidecar/README.md),
or use the extracted binaries from the sidecar CI workflow.
Windows CI tests the packaged executable with a system-only PATH, checks all
non-system imports exist in the extracted archive, and inspects the live RPC
process to ensure loaded CRT/DirectML DLLs come from the extraction directory.
Linux materializes the SONAME alias as a regular file. Each archive has a
companion .sha256 file and a BUILD-INFO file (commit SHA, workflow run ID, ORT version).

Use artifacts from **push or dispatch runs only** (GitHub Actions `push` or
`workflow_dispatch`), never a `pull_request` synthetic merge commit. Fetch the
relevant branch history and refs before checking the release. Download both CI
artifacts into a directory and run
`python tools/semantic-sidecar/release_sidecar.py <artifacts> --dry-run`
to verify checksums and print build provenance and Java pin rows. Update
SidecarStore with the release tag, build SHA (`SIDECAR_BUILD_COMMIT`), and asset
pins, then commit the pins. The pins commit necessarily follows the artifact
build commit since archive hashes include BUILD-INFO. With
`--dry-run --target <build-sha> --pins-commit <pins-sha>`, the guard checks both
archive provenance and the pinned values (the pins commit defaults to HEAD).
The build commit must be reachable from a local or remote-tracking branch and
be an ancestor of the pins commit.
An authorized release operator can use
`--create-draft --target <build-sha> --pins-commit <pins-sha>` to create a draft
(not Latest), and `--verify-published --target <build-sha> --pins-commit <pins-sha>`
after publication to check the assets and release target commit.
Sidecar and model tags never trigger product update-site deployment.

After publishing a product release, manually dispatch the
[`deploy-update-site.yml` workflow](../.github/workflows/deploy-update-site.yml)
to deploy the update site. The release workflow publishes using
`GITHUB_TOKEN`, so its release event does not trigger the deployment workflow.
Manual dispatch selects the highest stable product version, ignoring model and sidecar
releases, drafts and prereleases.

Before releasing any product that pins a new model tag, publish and verify
that model release without making it Latest. Follow the
[model release checklist](../tools/semantic-model/README.md#create-a-draft-manual-authorized-release-operator-only).
