# Built-in semantic embeddings

For an overview of the index, search modes and workflows, see
[How semantic search works](semantic-search.md).

The semantic search feature is optional and requires EDT 2026.2+. Its keyword
index and OpenAI-compatible provider do not require native code. The built-in
engine additionally requires the optional native feature for Windows x86_64
or Linux x86_64. On macOS and when that fragment is absent, search stays
keyword-only unless an embeddings server is configured.

## IDE setup and search

Open Preferences → MCP Server → Semantic search to choose a provider, scope,
and local or managed model. The OpenAI-compatible option accepts a base URL,
model, query/document prefixes, module chain, output and truncation dimensions,
timeout and optional revision. The API key is kept in Eclipse secure storage,
not ordinary preferences; if no secure key is saved, the environment key is used.
Bulk sessions and intra threads show their effective inherited defaults in the page.
An explicit preference takes precedence over the JVM option and then the
environment; leave fields blank to inherit. When Built-in is selected, the
OpenAI-compatible endpoint preferences are retained for switching back but do not
affect the built-in engine; JVM and environment overrides still apply. The page
lists inherited settings and warns about invalid inherited values without blocking
preference saves. Restart EDT to apply changes.

Start indexing explicitly from the Semantic search status indicator next to MCP,
or with the indexing tool. The indicator shows each project's keyword and vector
progress, including estimated rates and time remaining; its menu also stops,
reindexes or clears a project index (only after confirmation naming the project). Cache export, import and confirmed clearing
are available on the preference page. Clearing the shared cache affects all
registered workspaces, not just the current project.

Open the Semantic search view with Ctrl+Alt+Shift+K (Windows/Linux); type a
query or enable Follow selection in BSL editors. Results can be filtered and
opened at their source lines. Quick Access (Ctrl+3) offers a small result list.
Use Find similar methods in the BSL context menu to find duplicates of the
enclosing saved method, or use a selected comment as a natural-language query.
A selected code fragment is not a separate search mode.

Documentation and test folder lists are opt-in. In Preferences → MCP Server → Semantic search,
enter one folder per line. Absolute paths are shared; relative paths resolve against each project root.
Only user settings can supply folders; no MCP parameter accepts a path.
Markdown (.md/.markdown) sections and Gherkin (.feature) scenarios are indexed recursively with
methods. Hidden folders, .git, node_modules, symlinks, files larger than 2 MiB and invalid UTF-8 files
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
configuration base per 30 minutes within the service session; method/model-triggered or explicit jobs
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
Folder embeddings have a 768-character budget including path, titles, tags and header; long sections split
at paragraphs, lines and characters, with one-paragraph overlap when it fits. Extremely long prefixes/headers are clipped only for the vector; full metadata remains searchable.
Document and test chunks use their own stored script for hybrid versus dense routing.
Use `sources=["documentation"]` or `sources=["tests"]` for separate searches, or omit `sources` for all three.
Method filters do not affect folder hits, which include a path, line range, titles and excerpt; scenario
hits also include tags. Run `semantic_index action=start` to reconcile file changes, or wait for the
ten-minute automatic walk (subject to the 30-minute per-base job limit). Changing folder preferences takes effect on service restart.
Known cost: even a doc-only change re-extracts every module's AST; unchanged vectors are reused from cache.
Tags remain searchable in chunk text; there is no tag filter parameter.
The Gherkin step catalogue is out of scope.
In headless mode use the `EDT_MCP_SEMANTIC_DOC_DIRS` and
`EDT_MCP_SEMANTIC_TEST_DIRS` environment variables (OS path separator).

## Model and settings

The default model is PruhaNLP/USER2-1C-code, upstream revision
`b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4`, rowwise int8 ONNX and 256 output
components. Java applies the document/query templates. The CPU engine uses
512 tokens and singleton inference.

| Environment variable | Default / meaning |
| --- | --- |
| `EDT_MCP_SEMANTIC_PROVIDER` | `builtin`; use `openai` for an embeddings server, `none` for keyword only |
| `EDT_MCP_SEMANTIC_MODEL_DIR` | Self-provided model directory; never downloaded or modified by the plugin |
| `EDT_MCP_SEMANTIC_MODEL_MIRROR` | Base URL of the pinned release semantic-model-user2-1c-onnx-int8-1.0.0 |
| `EDT_MCP_SEMANTIC_BULK_SESSIONS` | min(4, max(1, CPU logical cores / 2)) |
| `EDT_MCP_SEMANTIC_INTRA_THREADS` | 2 (1 on a single-core host) |
| `EDT_MCP_SEMANTIC_IDLE_MINUTES` | 10 |
| `EDT_MCP_SEMANTIC_TRUNCATE_DIM` | 256 |

Settings also accept JVM properties after `-vmargs` in `1cedt.ini`; see the
[complete settings table](../README.md) for spellings and precedence. Each bulk
session loads its own model instance; higher concurrency increases memory usage
and may slow EDT during indexing. Reduce sessions or threads if needed.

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

The mirror serves each file as a separate asset (the pooling config is named
`1_Pooling-config.json`). Each managed asset has a pinned size and SHA-256.
The first explicit indexing request downloads missing files under a
cross-process lock; partial files ending in `.part` are resumed via HTTP
Range, verified and atomically renamed. Status reports download progress
and the failure reason. No implicit download occurs on incremental indexing
or search. Eclipse proxy settings and the JVM truststore apply; an HTTPS proxy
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
interval. The query process has one session and at most two threads. A query
waiting for a cold start polls startup for at most 200 ms and falls back to BM25
while the sidecar starts; a fresh query can lease it. The `EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS`
(or `-Dedt.mcp.semantic.queryTimeoutSeconds`) budget defaults to 3 seconds (1–30 seconds).
Short caller budgets and interruptions are not sidecar failures: an outstanding
request continues in the same process, and its reply is discarded after matching
its request ID before a new request is sent. A query request is considered stalled
only after max(30 seconds, 3 × configured query budget) from send time. A stalled
sidecar is terminated and counted as a failure. Status shows a slow-query hint
until a query embedding succeeds. Fatal startup errors also count toward the breaker.
Three genuine sidecar failures within five minutes open the breaker
for five minutes, after which requests can retry. Windows requires the VC++ x64 redistributable and DirectML.dll;
corporate AV or AppLocker/WDAC can block unsigned binaries. Linux requires
glibc 2.28 or newer.

## Native build and optional CI release

The ordinary build and release ZIP contain no native payload. To build the
native feature and its separate p2 repository, provide unpacked inputs:

    <native-root>/win32.x86_64/
        rcore-sidecar.exe
        DirectML.dll
        THIRD-PARTY-NOTICES
        onnxruntime-licenses/{LICENSE,ThirdPartyNotices.txt}
        directml-licenses/{LICENSE.txt,LICENSE-CODE.txt,ThirdPartyNotices.txt}
    <native-root>/linux.x86_64/
        rcore-sidecar
        libonnxruntime.so.1.24.2
        libonnxruntime.so.1
        THIRD-PARTY-NOTICES
        onnxruntime-licenses/{LICENSE,ThirdPartyNotices.txt}

Use the extracted archives from the in-repository sidecar workflow, or copy
the listed files and directories from a local build of
[native/embed-sidecar](../native/embed-sidecar/README.md) including the
generated notices and licenses. The Linux fragment materializes the SONAME
alias from the versioned library as a regular file; unrelated Cargo files
are not included.

Run from `mcp/`: `mvn clean verify -Dsemantic.native=<native-root>`.
For a local Windows-only fragment build, use
`mvn clean verify -Dsemantic.native.win=<windows-release-directory>`
(e.g. the absolute path to the staged `target/x86_64-pc-windows-msvc/release`).

To reproduce release packaging, download the two workflow artifacts into
`native-artifacts/sidecar-windows/` and `native-artifacts/sidecar-linux/`
and run `bash source/semantic-native-release.sh native-artifacts`. Both
archives are SHA-256 verified before either is extracted.

The native feature and repository are separate from the main site. The
release gate is off unless the repository variable
`SEMANTIC_NATIVE_RELEASE` is set to `true`. When enabled, the release calls
the sidecar workflow at the same ref and publishes the native metadata and
JARs only after a successful native build. The ordinary release ZIP never
contains a native repository reference. At Pages deployment, the presence
of native metadata for the selected product release (not the current
variable value) controls the channel. Deployment verifies the metadata and
the size/SHA-256 of every referenced native JAR before writing
`_site/native/` and adding the p2 references to the main site. Missing or
corrupt declared native assets stop deployment; releases without native
metadata deploy an ordinary site without native references plus a valid,
empty p2 repository at `native/`. This keeps the URL readable for EDT
installations that discovered it in an earlier release. Already-installed
native fragments stay installed: their Fragment-Host version range
`[1.0.0,2.0.0)` still matches the updated semantic host. The empty repository
does not offer new native installs or updates.
Model release tags never trigger product update-site deployment.

After publishing a product release, manually dispatch the
[`deploy-update-site.yml` workflow](../.github/workflows/deploy-update-site.yml)
to deploy the update site. The release workflow publishes using
`GITHUB_TOKEN`, so its release event does not trigger the deployment workflow.
Manual dispatch selects the highest stable product version, ignoring model
releases, drafts and prereleases.

Before releasing any product that pins a new model tag, publish and verify
that model release without making it Latest. Follow the
[model release checklist](../tools/semantic-model/README.md#create-a-draft-manual-authorized-release-operator-only).
