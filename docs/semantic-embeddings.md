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
Known cost: even a doc-only change re-extracts every module's AST; unchanged vectors are reused from cache.
Tags remain searchable in chunk text; there is no tag filter parameter.
The Gherkin step catalogue is out of scope.
In headless mode use the `EDT_MCP_SEMANTIC_DOC_DIRS` and
`EDT_MCP_SEMANTIC_TEST_DIRS` environment variables (OS path separator).

## Model and settings

The default model is PruhaNLP/USER2-1C-code, upstream revision
`b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4`, rowwise int8 ONNX and 256 output
components. Java applies the document/query templates. The CPU engine uses
512 tokens and singleton inference. Windows auto mode selects a hardware DirectX 12 adapter
with the most dedicated VRAM, using DirectML, only if it has at least 1900 MiB of
dedicated video memory (nominal 2 GB cards and above). Shared system memory
does not count toward this floor.
If no adapter qualifies or initialization fails, auto falls back to CPU and
reports the reason (including the adapter name and dedicated memory when below the floor).
Auto also switches subsequent bulk launches to CPU for the rest of the EDT session after a DirectML inference error; the failed
batch can be retried without tripping the breaker for that error.
Explicit GPU mode selects the best hardware adapter regardless of the 1900 MiB floor
and fails instead of falling back. Query sidecars always use CPU.
Linux is CPU-only. Status reports the bulk and query devices and adapter/VRAM when applicable.
The embedding identity is independent of device and GPU batch size, so switching
devices does not invalidate cached vectors or indexes; the cosine canary still
checks for incompatible vectors.

| Environment variable | Default / meaning |
| --- | --- |
| `EDT_MCP_SEMANTIC_PROVIDER` | `builtin`; use `openai` for an embeddings server, `none` for keyword only |
| `EDT_MCP_SEMANTIC_SIDECAR_DIR` | Self-provided directory containing the executable and adjacent runtime files; overrides downloads |
| `EDT_MCP_SEMANTIC_SIDECAR_MIRROR` | Base URL of the pinned release semantic-sidecar-rcore-0.1.0 |
| `EDT_MCP_SEMANTIC_DEVICE` | `auto` (default), `cpu`, or `gpu` (Windows only) |
| `EDT_MCP_SEMANTIC_GPU_BATCH` | 16, integer 1–32; document micro-batch on DirectML |
| `EDT_MCP_SEMANTIC_MIN_RELATIVE_SCORE` | 80, integer 0–100; the Semantic search view hides dense matches below this % of the best (0 hides nothing) |
| `EDT_MCP_SEMANTIC_MODEL_DIR` | Self-provided model directory; never downloaded or modified by the plugin |
| `EDT_MCP_SEMANTIC_MODEL_MIRROR` | Base URL of the pinned release semantic-model-user2-1c-onnx-int8-1.0.0 |
| `EDT_MCP_SEMANTIC_BULK_SESSIONS` | min(4, max(1, CPU logical cores / 2)) |
| `EDT_MCP_SEMANTIC_INTRA_THREADS` | 2 (1 on a single-core host) |
| `EDT_MCP_SEMANTIC_IDLE_MINUTES` | 10 |
| `EDT_MCP_SEMANTIC_TRUNCATE_DIM` | 256 |

Settings also accept JVM properties after `-vmargs` in `1cedt.ini`; see the
[complete settings table](../README.md) for spellings and precedence. Each bulk
CPU session loads its own model instance; higher concurrency increases memory usage
and may slow EDT during indexing. Reduce sessions or threads if needed. DirectML clamps
bulk sessions to one and uses micro-batching; queries remain singleton.

The managed model directory is
`<user>/.edt-mcp/models/user2-1c-onnx/<revision>/`. A self-provided directory
uses the same flat layout:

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
that the model was modified by conversion to ONNX int8.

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

## Native build and sidecar release

The plugin and product p2 repository contain no native payload. The sidecar
is an independent versioned GitHub release, installed to
`<user>/.edt-mcp/sidecar/<version>/<os>-x86_64/` (`win32` or `linux`).
The pinned release is `semantic-sidecar-rcore-0.1.0`; a build whose pins are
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
