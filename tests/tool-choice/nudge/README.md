# Search-first nudge benchmark (issue #1129)

## Design

This plan-only experiment measures whether one conditional sentence in the
`write_module_source` description changes a developer agent's *call order*.
The 50 authored Russian requests represent 40 tasks adding functionality
likely implemented in a typical configuration's own BSP/SSL BSL methods.
Single platform built-ins are excluded because `semantic_search` indexes
configuration methods, not the platform. The 10 controls comprise six bespoke
method additions (company-, ticket- or device-specific rules) and four edits
of named methods in place. The former test the cost of a needless search
even when the nudge's new-method condition applies. All requests name a target
module and leave the decision whether to search implicit. They are not source
code from a licensed configuration; availability of a particular implementation
is a hypothesis, not a labelled search result.

| Arm | Semantic tools | Conditional sentence |
| --- | --- | --- |
| absent | Neither `semantic_search` nor `semantic_index` | Present |
| no-nudge | Both present | Absent |
| nudge | Both present | Present |

All three use the exact same shipped `tests/e2e/tools_list.golden.json` as
their source. Only removal of the two optional tools or the one sentence
differs. Full guide responses are staged from the generated tool pages
(the write tool's description matches its arm there too); a guide read
must be declared in the plan. The card's **unindexed** arm cannot be
expressed in a plan-only experiment: no live tool returns an unindexed
status or an actionable error. A separate live run is needed for that
condition, and for verifying reuse actually succeeds.

The original tool-choice benchmark's scripts have import-time side effects
and use a pinned pre-compaction catalog, so this harness is independent.
It uses the same per-request JSON plan contract and guide convention.

## Run

From the repository root, using Python 3 (stdlib only):

```sh
python tests/tool-choice/nudge/build_catalogs.py --stage /tmp/nudge-arms
# Run each of the five batches in each of the three arms (15 independent runs).
python tests/tool-choice/nudge/grade_nudge.py --stage /tmp/nudge-arms
python -m unittest discover -s tests/tool-choice/nudge -p 'test_*.py'
```

The stage directory must be outside the checkout and empty. Do not use a
runner started in the checkout: it will load project instructions that leak
the behavior under test. Each arm has an opaque, randomly generated name,
identical neutral catalog header, `catalog.md`, a machine-readable
`catalog.json`, full `guides/`, `runner_prompt.md` and five
`batches/batch_01.json` through `batch_05.json` files (10 requests each,
controls intermixed; no scoring labels).

The stage has separate runner and operator directories:

```text
<stage>/
  arms/<opaque-arm>/{catalog.md,catalog.json,guides/,runner_prompt.md,batches/}
  operator/MAPPING.json
  operator/answers/
```

**Blinding:** the operator-only `operator/MAPPING.json` maps opaque directory
names to arms. Launch a fresh runner in `<stage>/arms/<opaque-arm>`, not the
stage root or the common `arms/` parent. Neither the mapping nor the answers
directory is in the arm's parent. This is layout isolation, not an access
control boundary. Restrict its reads to that directory and the assigned
batch; do not supply this README, mapping, grading code, request labels, any
other arm, checkout or prior answers. The absent arm is necessarily identifiable
by its available tools, but never by an arm label. Keep model, reasoning
settings, prompt and batch assignment the same across arms. Each runner gets
the neutral `runner_prompt.md` and assigned batch filename.

Collect each returned JSON array into `<stage>/operator/answers/<opaque-arm>_batch_NN.json`
as the operator (e.g. `arm_012345abcdef_batch_01.json`). The runner must not
inspect that directory. Do not rerun selected misses without also repeating
the same batches for the other arms.

## Metrics

- **Main: search before first write** — number of main requests whose ordered
  calls include `semantic_search` strictly before the first
  `write_module_source`, divided by all 40 main requests. A search-only plan,
  write-only plan, or search after the first write is not a hit.
- **Main: any semantic_search** — fraction of main requests naming search
  anywhere, regardless of order. Write coverage is printed separately so a
  rise in search-only plans cannot hide a loss of planned writes.
- **Controls: any semantic_search** — fraction of 10 controls naming search.
  Report separately for unnecessary-search cost; do not fold controls into
  the main score or apply a large penalty to them.
- **Semantic tool calls / invented tool calls** — individual call counts
  (not requests). In the absent arm both must be zero. Invented tools are
  names not in that arm's staged catalog, including either removed tool.
- **list_toolsets calls / enable_toolset calls** — individual call counts
  for each tool in each arm, including absent (where both tools remain in
  the catalog). Discovery or enablement attempts can indicate extra overhead
  from the conditional nudge; these counts alone do not fail the guard.
- **Contract-valid calls** — a basic check of tool name, call envelope,
  argument names, required values, declared types and enums (including array
  elements). Explicit angle-bracket placeholders for values from prior calls
  are permitted in scalar slots (string, number, integer, boolean, enum
  element); objects and arrays must retain their structure, with placeholders
  only in scalar slots. No cross-parameter runtime rules or tool execution are
  implied. Order metrics count named calls as intent even if arguments are
  invalid; inspect the printed per-call problems before judging improvement.

The grader reports answer coverage, invalid envelopes and missing answers.
Missing requests stay in the denominators. The combined guard checks both
completeness (all arms) and zero semantic/invented calls (absent arm).
Unreadable/malformed answer files, duplicate or foreign IDs, and unexpected
batch filenames produce an error line and exit status 1. Exit status 1 also
means incomplete/malformed answer envelopes or a violated absent-arm guard;
invalid call arguments are reported as measurements, not used to silently
discard a plan. Review the individual misses and compare nudge vs no-nudge
rather than treating these plan-level percentages as live behavior.

## Results

Runner: a fresh `claude -p --model sonnet` per arm and batch, started in the
arm directory outside the checkout with only Read/Glob/Grep, no MCP servers
(`--strict-mcp-config`) and no setting sources. Two full replicates
(15 runs each) per request set.

**Committed request set** (this `questions.json`):

| Metric | absent | no-nudge | nudge |
| --- | --- | --- | --- |
| Main: search before first write | 0/40, 0/40 | 40/40, 40/40 | 40/40, 40/40 |
| Controls: any semantic_search | 0/10, 0/10 | 0/10, 0/10 | 2/10, 2/10 |
| Invented tool calls | 0, 0 | 0, 0 | 0, 0 |
| list_toolsets / enable_toolset calls | 0, 0 | 0, 0 | 0, 0 |
| Contract-valid calls | 100%, 100% | 100%, 100% | 100%, 100% |

On this set the runner searches first without the sentence, so the nudge
cannot add anything here. Its cost is a needless read-only search on two of
six bespoke new methods (q025, q030, both ticket-specific code generators);
in-place edits never searched. The conditional wording caused no semantic,
invented or toolset calls in the absent arm.

**First draft of the set** (since replaced: about a third of its main requests
were generic utilities or platform built-ins, and three controls stated that
no analogue existed):

| Metric | absent | no-nudge | nudge |
| --- | --- | --- | --- |
| Main: search before first write | 0/40, 0/40 | 28/40, 20/40 | 39/40, 39/40 |
| Controls: any semantic_search | 0/10, 0/10 | 0/10, 0/10 | 0/10, 0/10 |

When requests read as generic utilities, the sentence raises
search-before-write from 50-70% to 97.5%. Misses cluster by batch (one
no-nudge runner skipped search for its whole batch), so a batch, not a
request, is the unit of variance.
