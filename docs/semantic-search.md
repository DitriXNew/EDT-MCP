# How semantic search works

Find an existing BSL method by meaning before writing a new one, even if
you do not know its name. Read the actual method before reusing it.
**Method bodies are not indexed.** Use [search_in_code](tools/search_in_code.md)
for exact text inside code. Use [get_method_call_hierarchy](tools/get_method_call_hierarchy.md)
for static callers, or [find_references](tools/find_references.md) for metadata-object usages.
Semantic search is optional in EDT 2026.2+; its keyword index does not require native code.

## What is indexed

### BSL methods

Saved functions and procedures are indexed in one workspace index across all open configurations, extensions and external-objects projects. An optional multi-project filter limits search hits.

Choose the indexing scope in **Preferences > MCP Server > Semantic search**:

| Scope | Methods included |
| --- | --- |
| Exported methods except forms (default) | Exported methods in common, manager, object and other modules |
| All exported methods | Also exported methods in form modules |
| All methods | Both exported and non-exported methods in all module kinds |

Object modules include object, record set and value manager modules.
Other modules are the remaining module types. Coverage reports skipped declarations.

Each method has a locator (project, module path, declaration lines and name)
and searchable text:

- Call path, such as `CommonModule.Method` or
  `Справочники.Номенклатура.ПолучитьРеквизиты`.
- Method name split into words, so a descriptive identifier is useful even
  without a comment.
- BSL signature, including parameters and the export marker.
- The documentation comment immediately before the declaration:
  description, parameter and return-value sections for the keyword index.
  The vector text uses the call path, signature, split name and description
  (the description may be shortened to fit the text budget).

Visibility is recorded separately: `publicApi` and `internalApi` identify
methods in API regions; otherwise visibility is `exported` or private.
Export itself is a separate flag. Deprecated methods (marked by documentation
or a deprecated region) are included by default, but can be filtered out.

### Documentation and tests (opt-in)

Set **Documentation folders** and **Test folders** in the preferences.
The index can include Markdown sections and Gherkin scenarios alongside
methods. Results identify the file, line range, heading or scenario and
an excerpt; test hits also report tags.

A scenario is indexed by its title, tags, description and comments, with
the feature and rule headers and their comments. Steps, tables and doc
strings are not indexed: the hit's line range covers the whole scenario, so
read the file there for the steps. Step-library features and scenarios tagged
`@ExportScenarios` (Vanessa Automation export scenarios) are skipped.

Enter one folder per line (relative to each project root, or shared absolute paths; each is scanned once and an outside-project folder has no project name).
Only user configuration can supply folders, not an MCP request. See the
[folder rules](semantic-embeddings.md#ide-setup-and-search) for exclusions,
chunking and refresh behavior. The Gherkin step catalogue is out of scope.

## How a query becomes results

```text
Saved BSL declarations / configured documentation and tests
                 |
                 +--> Keyword index (BM25)
                 +--> Embeddings --> Vector index (when available)
                                          |
Query --> exact-name matching + keyword / vector ranking --> Hits
```

Keyword indexing is always part of an indexing run. BM25 ranks matching
words from the name, signature and documentation (or folder text).
When an embedding provider is usable, the index also stores numerical
representations (vectors) of documents. The provider converts a query
into a vector so search can rank related descriptions, even when the
words differ.

Exact method names and call paths pin before ranked results, case-insensitively within the selected filters, for the whole stripped query and tokens containing a dot, underscore, lowercase-to-uppercase transition, or the sole token of a one-token query.
With usable vectors, the remaining results rank by meaning (**Dense (KNN)**,
vector similarity) unless a hybrid search is requested: `hybrid=true` in
`semantic_search`, or the hybrid toggle right of the query in the Semantic
search view. A hybrid search is routed by the query script and the BSL script variant of any indexed project in the selected set:

- **Hybrid (RRF)**: matching scripts combine keyword and vector rankings
  using reciprocal rank fusion.
- **Dense (KNN)**: different scripts still use vector similarity alone,
  rather than mixing unrelated keyword rankings.
- **Keyword-only (BM25)**: if vectors or the provider are unavailable,
  keyword search remains usable on the indexed snapshot. A cold query model waits up to ten seconds in the tool before falling back; if the first line says it is starting, repeat the query in a few seconds.

For folders, hybrid eligibility depends on each chunk's stored language,
so a mixed-source hybrid search can report hybrid even when method scripts differ.

Write a natural-language query like the first line of the desired
method's documentation, in an indexed project's code language, for example
“Returns the value of an object's attribute by reference” or
“Возвращает значение реквизита объекта по ссылке”. Matching scripts allow both keyword and vector evidence; different scripts
can still work with usable vectors. For folders, use the documents’ own language.

### Read the response header

Before trusting an empty result or assuming the whole workspace was
searched, read **Coverage** in the MCP response (or the IDE status):

- The `Index:` line, written for an agent to act on: **no changes seen** since the last completed pass (changes made while EDT was closed are not detected; start indexing after an external update); **indexing now** with the job ID, whether
  an automatic refresh or an explicit start (the user or a `semantic_index`
  call) began it, and the estimated finish; **needs indexing** with the
  reasons (changed settings or project set, an unfinished pass, vectors not
  built); or **not indexed**. While a pass runs, search answers from the last
  published index. `semantic_index action=start` during a pass joins it and
  returns its job ID, or queues an explicit pass after an automatic refresh;
  the response says which, so an agent waits on that job ID with
  `get_job_status` instead of starting another pass. If indexing or job-status tools are disabled, ask the user to use the Semantic status-bar indicator.
- Readiness: `notIndexed`, `indexing`, `stopped` or `ready`.
  A ready keyword snapshot does not imply that vectors are ready.
- Code language for each project, based on the BSL script variant.
- Actual search mode and any reason for falling back to keyword-only.
- Per-source scope and indexed, pending and skipped counts: methods
  indexed versus modules pending/skipped; folder chunks indexed versus
  files pending/skipped.
- Snapshot and vector coverage, including how many indexed documents have
  vectors. During indexing, the live count is separate from the published
  snapshot used by search. Check warnings about incomplete coverage, changed workspace
  project membership or requests outside the indexed scope.

## Choose an embedding provider

Open **Preferences > MCP Server > Semantic search**:

- **Built-in** (default): local USER2-1C-code engine on Windows or Linux
  x86_64. A start from the IDE asks before it downloads the missing
  sidecar (one archive per platform from a pinned release) and model files
  from the pinned model release; nothing else downloads them. Until the sidecar release is published and pinned,
  status reports that fact. A self-provided `EDT_MCP_SEMANTIC_SIDECAR_DIR`
  takes precedence over the managed sidecar. A self-provided model folder
  is also supported; the plugin does not download into or modify it.
  Use device `auto` (default), `cpu` or `gpu`. Windows 10/11 GPU inference
  uses DirectML and requires a DirectX 12 GPU. Auto requires at least 1900 MiB
  of dedicated video memory (nominal 2 GB cards and above; shared memory does not count).
  Otherwise it falls back to CPU with a reported reason (naming the best adapter and its memory if below the floor).
  Explicit GPU mode selects the best hardware adapter regardless of the memory floor
  and fails if unavailable. A GPU uses a separate fp16 model (about 300 MB, downloaded once
  after the same confirmation); moving between the CPU and GPU models rebuilds the index.
  Linux supports CPU only.
- **OpenAI-compatible**: use an embeddings server, either local or remote.
  Configure its endpoint, model and any required API key. No sidecar
  is needed.
- **Keyword only**: disable embeddings and use the keyword index.

If the built-in engine or model is unavailable, search falls back to
keyword-only and reports why. On unsupported platforms, use an embeddings
server if you want vectors.

Restart EDT after changing the provider or any field of its tab (Built-in engine or OpenAI-compatible server). Scope and folder settings take effect on the next indexing pass (**Start indexing**); until then, coverage shows an incomplete index. The view's hide threshold applies at the next search. See
[built-in embeddings and settings](semantic-embeddings.md#model-and-settings)
for the settings table, model layout, download details and configuration precedence.
Every control of the page is described in the [preferences reference](#preferences-reference).

## Preferences reference

**Preferences > MCP Server > Semantic search** holds the settings of the
feature. They belong to the current workspace: another workspace can use
another provider, scope and folders. A few process-wide options (the cache
folder, the sidecar idle interval, download mirrors) have no control and are
set only by environment variables; see the
[settings table](semantic-embeddings.md#model-and-settings). Hover any control
for a short explanation; this section is the long form. The link at the top
opens this page.

**Greyed values.** A blank field shows greyed the value it uses: one from a JVM
`-D` option or an `EDT_MCP_SEMANTIC_<FIELD>` environment variable, otherwise
the built-in default; the tooltip names the source. A greyed value is not
saved: the field stays blank and keeps following its source. Type a value to
override it; clear the field to inherit again.

The page has the **General** tab and, while **Built-in** or
**OpenAI-compatible** is selected, that provider's tab: **Built-in engine** or
**OpenAI-compatible server**. **Keyword only** has no tab. The
**Indexing status** panel at the bottom is shared by all tabs.

### General tab

![General tab](../img/semantic-preferences-general.png)

| Control | What it sets and why |
| --- | --- |
| Embedding provider | Where vectors come from. **Built-in** runs a local engine: once you confirm it, the first indexing from the IDE downloads the pinned sidecar and model, and nothing leaves the machine. **OpenAI-compatible** sends method signatures and descriptions, documentation and test text, and search queries to an embeddings server. **Keyword only** builds no vectors; search uses the keyword (BM25) index. A provider change applies after an EDT restart. |
| Scope | Which BSL methods are indexed: **Exported methods except forms** (default), **All exported methods**, or **All methods** including non-exported ones. A wider scope finds more and takes longer to index. |
| Documentation folders | Folders with Markdown documentation (`.md`, `.markdown`), one per line. A relative path (`docs`) is looked up under the root of every workspace project; a project without it is listed in the status as a missing entry. An absolute path (`D:\wiki`) is scanned once; its hits carry the project that contains it, or none. Empty: the folders set by `EDT_MCP_SEMANTIC_DOC_DIRS` (environment or JVM property) apply, and with none documentation is not indexed. |
| Test folders | Folders with Gherkin scenarios (`.feature`), one per line, resolved the same way. Empty: `EDT_MCP_SEMANTIC_TEST_DIRS` applies, and with none tests are not indexed. |
| Hide matches below this % of the best (0..100) | The Semantic search view hides matches by meaning weaker than this share of the best one behind **Show weaker matches**; `0` hides nothing. Default 80. Applies at the next search; the `semantic_search` tool is not affected. |
| Shared vector cache | Size of the vector cache in MiB and the number of workspaces that use it. Vectors are computed once per model and text and reused by every workspace on this machine, so a reindex or a second workspace costs little. |
| Export / Import | Save the current model's vectors to a file, or load a file exported elsewhere with the same model (entries of another model are skipped). Use it to hand a colleague a ready cache. |
| Clear shared cache | Delete the cache for all workspaces after a confirmation. Vectors already stored in a workspace index are kept and reused; only texts missing from it are embedded again. It frees disk space; it does not force fresh embeddings. |

Both folder lists also take ignore lines. `+:path`, or a bare path, adds a
folder; `-:pattern` ignores the files and folders it matches, in every listed
folder. Patterns are [gitignore-style](https://git-scm.com/docs/gitignore#_pattern_format) wildcards, not a full
.gitignore file: `!` negation and `#` comments are not supported.
`*` and `?` match within a name, `[abc]` one of a set, `**` any depth. A pattern
without `/` matches a name at any depth, one with a leading or inner `/` is
relative to the indexed folder, a trailing `/` matches only a folder, and an
absolute path matches that place. On Windows `\` separates folders like `/`;
elsewhere it escapes the next character, as in .gitignore. A `+:` path may use wildcards too, to add
several folders. An ignored folder is skipped with everything below it, but a
folder named on its own `+:` line is always indexed. The status counts what the
`-:` lines ignored.

**Check** above each folder field counts what its lines select right now,
before Apply: the files and folders, the entries the `-:` lines ignored, files
over the size limit, and the first entry that could not be read. It indexes
nothing, so try a pattern there before saving it.

```text
+:D:\CF\IRP\features
-:External/
-:**/Import*.feature
```

Scope and folder changes take effect on the next indexing pass. As soon as
you edit the scope or a folder list, the page says so at the top: press
**Apply**, then **Start indexing**. After Apply it reminds you to start
indexing, and until that pass the index is shown as incomplete, in the panel
and in the status bar, so a stale index never looks finished.

### Built-in engine tab

![Built-in engine tab](../img/semantic-preferences-builtin.png)

| Control | What it sets and why |
| --- | --- |
| Embedding device | The device for bulk indexing; search queries always run on the CPU. `auto` (default) uses a DirectX 12 GPU with at least 1900 MiB of dedicated memory, otherwise the CPU; the page shows which adapter `auto` would take. `cpu` always uses the CPU. `gpu` takes the best GPU and fails if there is none. GPU inference is Windows-only. |
| GPU micro-batch | How many documents one GPU inference call embeds (1..32, default 16). If the GPU runs out of memory, halve it (8, then 4) or switch the device to `cpu`. |
| Bulk sessions | Parallel model instances loaded for bulk indexing (1..4). More sessions index faster and use more memory. Default: half the CPU cores, 1..4. |
| Intra threads | Threads inside one model session. Default: 2 (1 on a single-core machine). Keep bulk sessions times intra threads at or below the CPU core count so indexing does not compete with EDT; the page refuses a product above twice the core count, and such a product from environment variables falls back to the defaults. For example, 4 cores: 2 x 2 (the default). |
| Self-provided sidecar folder | A folder with your own sidecar executable and its runtime files. When set, the plugin downloads no sidecar. |
| Built-in model: Local folder | Checked: use the model files from **Local model folder** and never download or change them. Unchecked: the plugin downloads and verifies the pinned model. |
| Local model folder | The folder with the model files (ONNX model, tokenizer, config); used only while **Local folder** is checked. |

### OpenAI-compatible server tab

![OpenAI-compatible server tab](../img/semantic-preferences-openai.png)

| Control | What it sets and why |
| --- | --- |
| Endpoint URL | Base URL of the server (LM Studio, Ollama, vLLM, a cloud API); the plugin calls `<URL>/embeddings`. Default `http://localhost:1234/v1` (LM Studio). |
| API key | Bearer key for the server. It is kept in Eclipse secure storage, never in plain preferences. Leave it empty for a local server without a key. |
| Model | Model name sent to the server. Default `PruhaNLP/USER2-1C-code`. A known model (`PruhaNLP/USER2-1C-code`, `intfloat/multilingual-e5-small`) brings its own templates and dimensions, shown greyed. |
| Timeout (seconds) | Per-request timeout of one indexing batch. Default: 10 s plus one second per text in the batch (74 s for the default batch of 64). |
| Parallel requests | Indexing batches sent to the server at the same time, 1 to 32. Default 1: one by one. Rate limiting (HTTP 429 or 5xx) halves it until requests succeed again; search queries are never queued behind indexing. See [the settings](semantic-embeddings.md#all-settings). |
| Query template | Prefix added to a search query before embedding, as the model expects (for example `search_query: `). |
| Document template | Prefix added to each indexed document before embedding (for example `search_document: `). |
| Module chain | The model's pooling, as text: `endpoint` (the server returns a ready vector) or `mean+normalize` (the server averages token vectors). The plugin does no pooling: the server must return one vector per text, which the plugin truncates and normalizes either way. The value is part of the vector cache identity, so vectors of another chain are never mixed in. Known models fill it in. |
| Output dimension | Vector length the server returns. A known model sets it itself. |
| Truncation dimension | Vector length kept in the index (at most the output dimension and at most 1024). Shorter vectors take less space and search faster. |
| Pinned revision | Optional model revision. Changing it leaves the cached vectors of the old revision unused. |

### Indexing status panel

The panel shows the whole workspace index: every configuration, extension
and external-objects project in one index. Its first line is the state
(Ready, Indexing, Incomplete, Keyword only, an error with its reason) and the
time the index was last completed; while indexing it adds the keyword and vector phases with their progress. Then one
line per source: the method count, and for documentation and tests the
matching files found and the chunks indexed from them; plus the pending and
skipped counts when they are not zero, and the reason when settings changed
since the last pass. A folder source that indexed nothing says why: no
matching files in the configured folders, or the folders look swapped, with
the number of files of the other kind found there (`.feature` files in the
documentation folders, Markdown in the test folders). A swap adds one line
with the fix: exchange the two values and press Start indexing. The buttons,
with icons, sit to the right of the statistics; the Semantic search view opens
with Ctrl+Alt+Shift+K or from the status-bar menu.

| Button | What it does |
| --- | --- |
| Start indexing | Index what changed since the last pass, or everything on the first run. |
| Stop indexing | Stop at a safe point; the last published index stays searchable, and the next start resumes from a compatible checkpoint. |
| Full reindex | Rebuild the whole index from scratch; vectors still come from the shared cache. |

Stop indexing is enabled only while an indexing job runs; Start indexing and
Full reindex only while none runs. The same state is on the `Semantic:`
indicator in the status bar; the full machine-readable report is
`semantic_index action=status`.

**Which action to use.**

| Action | Where | What it removes | What the next pass costs |
| --- | --- | --- | --- |
| Start indexing | Panel, status-bar menu, `semantic_index action=start` | Nothing | Reconciles the projects and folders with the index, parsing only new and changed modules and reusing unchanged entries and cached vectors; applies changed scope, folders and project set. |
| Full reindex | Panel, status-bar menu, `action=reindex` | Nothing until the new index is published | Re-reads every module; vectors come from the shared cache. |
| Clear workspace index | Status-bar menu, `action=clearIndex` | This workspace's index (search is empty until the next pass) | A full pass; vectors come from the shared cache. |
| Clear shared cache | General tab, status-bar menu | The cache files of every workspace | Texts already in a workspace index keep their vectors; the rest are embedded again. |

## Indexing and maintenance

The index and InstanceScope preferences are workspace-local (under the workspace’s `.metadata`). Environment variables and JVM `-D` options provide machine/process-wide settings; model files and the content-addressed vector cache are shared under `~/.edt-mcp` by default. `MODEL_DIR` and `CACHE_DIR` overrides select alternative locations. Vectors are keyed by model identity and safely reused across workspaces.

Nothing needs to be downloaded merely to open the IDE or issue a search.
Start indexing explicitly using the status indicator, the indexing status
on the preferences page, or `semantic_index action=start`. With a missing managed sidecar or model,
the keyword generation is published before the potentially long downloads.
Both downloads report bytes and, during transfer, rate and ETA.
Only the user starts a download. A start from the IDE asks first: the dialog names the model and
sidecar sizes, the source host and the target folders, and offers three choices. **Download and
index** downloads, then indexes. **Choose folders…** picks folders that already hold the model and
the sidecar, checks them, saves them as the self-provided folders and offers to restart EDT.
**Skip** indexes without the engine, so search matches keywords only. Closing the dialog starts
nothing. `semantic_index action=start`, automatic refresh and headless EDT never download: they
index keywords and report that the engine is missing.

Indexing runs as a background job. Inspect progress and the job ID
with `semantic_index action=status`, poll with `get_job_status`, or
stop with `cancel_job`. A subsequent start can resume a matching
checkpoint. Keyword and vector coverage may be partial while work runs.

After an index exists, saved project changes trigger incremental refresh: it parses the changed modules and carries
the others over ([what is parsed again](semantic-embeddings.md#indexing-notes)). Configured documentation/test folders are also checked periodically
(the normal walk interval is ten minutes, with a per-workspace automatic
folder-job limit of one per 30 minutes). Automatic refreshes wait while a project is loading or building
or a model-changing tool runs, for at most three minutes. Explicit start reconciles changes without waiting.

Use `reindex` (Full reindex) to rebuild rather than resume a checkpoint.
Use `clearIndex` to remove the workspace index and manifest, not the
shared vector cache; start again to restore search.

### Resource use and the shared cache

Reusable embeddings are cached across workspaces, so unchanged text
with a compatible model can avoid repeated embedding work. Preferences
provide cache size/workspace information, Export, Import and Clear shared
cache. Clearing this cache requires confirmation and affects all registered
workspaces; it is distinct from clearing the workspace index.

The built-in engine uses separate bulk and query sidecars. Bulk sessions
control the number of loaded model instances; intra threads control inference
parallelism. Reduce them if indexing competes with EDT for memory or CPU.
The DirectML document micro-batch is configurable (`EDT_MCP_SEMANTIC_GPU_BATCH`) and is
halved for the rest of the session after each DirectML inference error;
query inference remains singleton. The preferences page shows next to the device choice which GPU
`auto` would use: the DirectX 12 adapter with the most dedicated memory, at least 1900 MiB (nominal 2 GB cards). See the [settings table](semantic-embeddings.md#model-and-settings).

The sidecars unload after the configured idle interval (ten minutes by
default), freeing model memory while the index stays on disk. Repeated
sidecar failures can open a breaker for five minutes; the reason is
reported and keyword search remains available.

## Search from EDT

- **Status indicator**: `Semantic: <state>`, left of MCP in the status bar. Hover for a short
  summary: the state, progress while indexing, and the indexed count per source (the full report is
  `semantic_index action=status`); click it and choose Start indexing, Stop indexing, Full
  reindex, Clear workspace index, Clear shared cache and Open Semantic search. Green means complete coverage with vectors; keyword-only, incomplete, indexing and error states have distinct colors.
![Semantic search view](../img/semantic-search-view.png)

- **Semantic search view**: open with Ctrl+Alt+Shift+K on Windows/Linux, or Window > Show View > MCP Server > Semantic search.
  Type a query (the multi-project filter sits right of the hybrid toggle); the search runs as you type, ranks by
  meaning and returns up to 100 results. The toggle right of the query (two rings) switches to a hybrid search that also ranks by
  the query's words; the Similarity column is hidden then. After a search each filter shows its hit
  count. Methods, Documentation and Tests are all checked when the view opens. Hover a filter for
  the same explanation as in the table below.

  | Filter | What it does |
  | --- | --- |
  | All projects | Check one or more indexed projects to limit hits. Nothing checked means all projects, including workspace folders. The selection is remembered. |
  | Follow selection | Uses the text selected in a BSL editor as the query without changing the project filter. |
  | Include deprecated | Also shows deprecated methods: a description comment marked deprecated, or a method in a `Deprecated` / `УстаревшиеПроцедурыИФункции` region. They are labelled `[deprecated]`. |
  | Methods | Searches BSL methods by name, signature and description comment (not the body). |
  | Documentation | Searches Markdown files (`.md`, `.markdown`) in the documentation folders listed in Preferences > MCP Server > Semantic search. |
  | Tests | Searches Gherkin scenarios in the test folders listed in Preferences > MCP Server > Semantic search, by title, tags, description and comments; steps are not indexed. |
  | Common | Methods of common modules. |
  | Manager | Methods of manager modules (catalogs, documents, registers and so on). |
  | Object | Methods of object, record set and value manager modules. |
  | Other | Methods of every other module: commands, session, application, external connection and others. |
  | Form | Methods of form modules; indexed only when the indexing scope includes them (Preferences > MCP Server > Semantic search > General > Indexing > Scope). |

  Results form a tree by project, then metadata type and object (EDT's metadata
  icons), ordered by each group's best hit; each method shows its parameters and the BSL outline icon
  (function or procedure, exported or not), other hits an icon per source (documentation, feature
  file). The **Similarity** column shows each match by meaning relative to the best one (the best is
  100%), for methods, documentation and tests alike; a match found only by its words has none. A search by meaning (hybrid off) always returns its nearest methods,
  however far they are, so its matches below 80% of the best are hidden: **Show weaker matches (+N)**, right of the copy buttons, shows those
  of the returned results greyed. A hybrid search fuses the keyword and vector rankings and hides nothing. The threshold is the "Hide matches below this % of the best" setting
  on the preference page (`EDT_MCP_SEMANTIC_MIN_RELATIVE_SCORE`; 0 hides nothing).
  Each method row reads `Method(parameters) — first line of its description`; an object's row names
  the module in parentheses, for example `SalesOrder (ObjectModule)`. The cross in the query field clears it.
  Select a method for a highlighted preview of its saved source that starts with its comment; a documentation
  result shows its indexed excerpt (up to 600 characters); a test result shows the feature header, its rule
  and the whole scenario with its steps, read from the file. Double-click to open the file there. Between the tree and the preview, **Copy call** copies `Module.Method(parameters)` (an exported
  method of a common or manager module; otherwise `Method(parameters)`), **Copy path** copies the file path
  relative to its project (absolute for a file outside every project), and **Copy for AI** copies key: value details (project, paths, lines, call,
  declaration). The first search after EDT starts loads the query model; the view waits for it (up to a
  minute) instead of falling back to keyword search. With no results the preview explains why (not
  indexed, indexing progress).
- **Quick Access** (Ctrl+3): type a query of at least three characters
  for a small result list; if the workspace needs an index, a start action
  can be offered.
- **Find similar methods** in the BSL editor context menu: select a
  comment for a natural-language search; otherwise place the caret or
  select code inside a saved method. The enclosing method's description and signature
  (not the selected code fragment) are used for similarity.
  Save any unsaved method edits first. Searching from a method excludes that method; a selected comment
  runs an ordinary search.

## Search from an MCP agent

The two tools are [semantic_index](tools/semantic_index.md) and
[semantic_search](tools/semantic_search.md). A typical pre-write workflow:

1. Call `semantic_index` with `action: "status"`.
2. If necessary, call it with `action: "start"`. Poll the returned job
   with [get_job_status](tools/get_job_status.md), using a project
   name from the workspace if proxy routing requires it. To stop, preview [cancel_job](tools/cancel_job.md)
   and repeat with `confirm: true`.
3. Search in the reported code language. For example, in an English-script
   configuration:

   ```json
   {
     "projects": ["MyConfiguration", "MyExtension"],
     "query": "Returns the value of an object's attribute by reference",
     "sources": ["methods"],
     "moduleKinds": ["common", "manager"],
     "visibility": "exported",
     "includeDeprecated": false,
     "top": 20
   }
   ```

4. Read coverage and inspect promising hits with
   [read_method_source](tools/read_method_source.md) or
   [read_module_source](tools/read_module_source.md) for the indicated line
   range if the method name is duplicated. Reuse suitable methods.

Omit `projects` (or supply an empty array) to search the entire workspace, including absolute folders outside projects. Nonempty filters limit hits to the named indexed projects. By default MCP search includes all three sources and exported methods. Method filters
(`moduleKinds`, `visibility`, `includeDeprecated`) do not filter folder
hits. Use `visibility: "all"` to include non-exported methods if they were
indexed, or `publicApi` / `internalApi` to select API regions.
`top` (20 by default, maximum 100) is how many best-ranked candidates the search keeps besides
exact-name matches; `Found` counts only those. Use `limit` (`top` by default, maximum 50) and
`offset` to page through them.

Every hit is a candidate. A KNN score only orders the hits of one query, so compare it within
that result and never against a fixed number. A hybrid hit names its rank in the keyword and
the meaning ranking; agreement of both is the strongest evidence the search gives. Read a
method before reusing it. Before concluding that nothing exists, rephrase in the code language,
retry with `hybrid` and a larger `top`, and check likely names with `search_in_code`.

The [write_module_source](tools/write_module_source.md) tool reminds agents:
“Look for an existing method first: semantic_search when its index is
ready, else search_in_code.” Search is a recommendation, not a prerequisite
enforced by the write tool.

## Privacy

The keyword index, vector cache and built-in inference stay on the user's
machine. Sidecar and model downloads fetch release assets, not project source.
A remote OpenAI-compatible provider receives its embedding inputs:
method descriptions/signatures, folder text and search queries.
Configure only trusted folders and endpoints.

## Troubleshooting

| Status or message | What to do |
| --- | --- |
| Semantic search is not installed | Install the optional semantic-search feature in EDT 2026.2+. |
| Built-in engine not downloaded yet | Start indexing in EDT and confirm the download, or choose folders that already hold the sidecar and model. |
| Sidecar release not yet published | Set a self-provided `EDT_MCP_SEMANTIC_SIDECAR_DIR` or choose another provider. |
| Sidecar download failed | Check the Eclipse proxy, JVM truststore and release availability; retry or supply a local sidecar directory. |
| Built-in engine not available on ... | Use OpenAI-compatible or Keyword only. |
| CPU, ... threads; fallback: (reason) | Auto mode could not use DirectML. Check the reported reason, Windows version, DirectX 12 GPU, drivers and the 1900 MiB dedicated-memory floor; CPU inference remains available. Explicit GPU mode can opt into a below-floor adapter. |
| Not indexed with vectors; start indexing / Model missing | Start indexing explicitly; monitor keyword and vector progress separately. |
| Model download failed / Model release or asset missing | Check the Eclipse proxy, JVM truststore and pinned mirror; retry to resume or configure a complete local model folder. |
| Cannot configure embedding provider / Embedding endpoint unavailable | Check the endpoint, model, credentials, dimensions and connectivity. |
| Keyword-only (BM25) | Read the accompanying reason. Keyword search works, but semantic similarity is not available for this query; repair the provider and start/reindex if needed. |
| Sidecar breaker open | Check the sidecar failure reason; allow the breaker cooldown before retrying. |
| Stopped / Configured scope changed / Workspace project set changed | Start indexing: it resumes a stopped pass and applies a changed scope or project set. |
| Cannot read semantic index | Run clearIndex, then start. |

See the [embedding configuration reference](semantic-embeddings.md) for more details.
