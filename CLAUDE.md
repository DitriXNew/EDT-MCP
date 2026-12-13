# EDT-MCP — code conduct (the minefield map)

A 1C:EDT plugin (Maven/Tycho, Eclipse OSGi) exposing an MCP server that drives EDT. This file is **what NOT to do** and **where to stop and think twice**. Claude Code loads it automatically; the "how to do it right" lives in the skills.

> **Prime directive.** The project is mid-refactor toward shared helpers. Write new code against the **target** architecture (the skills), do NOT copy the existing duplication. Do not grow the debt.

> **Surface is English-only.** Tool descriptions, errors, READMEs, and skills are English — no Russian prose, no transliteration (Russian-in-Latin-letters is garbage). Cyrillic in code is fine where it is real 1C/BSL data the code matches or documents (type tokens, BSL keywords, example FQNs) — keep it, including in comments. Remove only redundant Russian-language glosses where the English already says it, and the `1С`→`1C` homoglyph (Cyrillic Es). Regexes use `\uXXXX` (don't #7).

---

## 📚 The skills (load the relevant one before working — `.claude/skills/`)

The `edt-mcp-*` skills carry the "how to do it right"; each one's description says when to load it, and the `.claude/hooks/edt-skill-router.js` hook auto-suggests the matching skill when you touch a file. **Wrapping up a piece of work is the one you must not skip: `edt-mcp-ready-to-deploy` is the final "definition of done" gate before declaring done or merging.**

---

## ❌ Hard don'ts (violating these = a bug or corruption)

1. **Touch the model only inside a transaction boundary.** Reads in a read boundary, writes in a write boundary (`BmTransactions.read/write`). A real bug of this class happened: `get_project_errors` read markers outside a read transaction (fixed in `25d7851`).
2. **The metadata synonym is keyed by the language CODE** (`getLanguageCode()` → `"ru"`/`"en"`), **never** by `getDefaultLanguage().getName()` (that returns the name "Russian" — it misses the EMap and silently breaks on a multi-language config). Reference: `MetadataLanguageUtils.resolveLanguageCode`; a synonym write goes through `MetadataLanguageUtils.resolveSynonymLanguage`, which refuses an undeclared code.
3. **Do not hardcode `"ru"`** as the language fallback. Use the code of the first configured language.
4. **Do not add hand-rolled resolution.** Project and BM-model resolution go through `ProjectContext.of(...)` / `AbstractMetadataWriteTool.resolveProjectAndConfig` and `BmModelResolver`; `ProjectContextAdoptionRatchetTest` and `BmModelResolverAdoptionRatchetTest` fail a hand-rolled `ResourcesPlugin.getWorkspace()...` or a direct model lookup; metadata type/object resolution goes through `MetadataTypeUtils` / `MetadataNodeResolver` (the shared bilingual resolvers — do NOT rewrite them).
5. **`tools/impl/` holds `IMcpTool` classes only.** No utilities or abstract bases there (use `utils/`, `tools/base/`).
6. **Every parameter read in `execute()` must be declared in `getInputSchema()`** (else it is invisible to schema-driven clients), and vice versa. Parameter names are **lowerCamelCase** (`ToolContractConsistencyTest` fails snake_case).
7. **Cyrillic in regexes goes through `\uXXXX`**, not raw UTF-8 literals (risk of corruption under a non-UTF-8 Tycho build). Reference: `BslSyntaxChecker`. Elsewhere, justified Cyrillic — real 1C type tokens / BSL keywords / 1C terms the code matches or documents — is fine, including in comments and string literals (`MetadataTypeUtils` type tokens, `JUnitMarkdownFormatter` YAXUnit frame tokens). Do NOT transliterate it and do NOT strip it; remove only redundant Russian glosses (where the English already says it) and the `1С`→`1C` homoglyph (Cyrillic Es).
8. **Errors go through `ToolResult.error(...).toJson()`** — not a bare `"Error: …"` string, not an exception escaping the tool. Make them actionable (name the bad value + the fix / sibling tool).
9. **Escape markdown table cells** (`MarkdownUtils` / the shared table builder). An unescaped `|` / newline breaks the table.
10. **Autosort is the user’s project setting.** Tools may read it but must never write it. For manual metadata order, use `MetadataAutoSort` notices to ask the user through the verified EDT UI path; do not change the setting yourself.

---

## 🛑 "Stop and think twice" zones (large blast radius)

| Where | Why it's dangerous | Do this before editing |
|---|---|---|
| `RenameMetadataObjectTool` | **Cascading edits across the whole configuration** — BSL, forms, metadata. A mistake = mass corruption. | Run on a test config; verify the cascade scope; only on an explicit request. |
| BM write tools (`create_metadata`/`modify_metadata`/`delete_metadata` — all FQN-addressed — + `rename_metadata_object` + `adopt_metadata_object` + `dcs`) | Model mutation + transactions + cascade + disk export. | Export the TOP object; metadata writes and `dcs` share `WriteExportBarrier`. Await outside SWT/BM transactions; preserve post-commit error markers. |
| `update_database`, `delete_metadata` (confirm-preview), `delete_project` | Destructive / irreversible. | Only on an explicit user request. |
| `clean_project` | A rebuild/revalidation — discards UNSAVED model changes (recoverable, NOT destructive). | Save unsaved edits first; otherwise safe. |
| `McpServer`, `dispatch/`, `execution/` | A cancelled request can overlap a new call. | Clear the interrupt slot by call identity and classify history before truncation. Register tools in the relevant `tools/registry/*ToolCatalogue`. Only `BuiltInToolRegistrar` publishes the assembled list. |
| `Activator`, `EdtServices` | Startup and shutdown change which EDT services are available. | Use typed `EdtAccess` capabilities in consumers and `host/Log` for logging. Verify activation, restart and disposal order. |
| `tags/`, `groups/`, `navigator/` | Tags and groups share folder filtering and object lookup. | Make shared changes in `navigator/` and test both clients. Keep feature-specific rules inside each feature. |
| Form rendering (`get_form_screenshot`, `get_form_layout_snapshot`) | Depends on a JVM flag + native/Java render mode. **A blank result ≠ a code bug.** | Check the memory/skill about the JVM flag before "fixing" it. |
| Metadata formatter layer (`tools/metadata/*`) | The synonym-table output contract (keyed by language CODE) is what agents parse. | Unit tests (`AbstractMetadataFormatterTest`, `UniversalMetadataFormatterTest`) and e2e both pin it; a format change updates both. |

---

## 🌐 Two languages (ru/en) — the main recurring mine

1C is bilingual at several layers; most bugs live here. Any change to resolution/reading/writing/searching of metadata or code: go through the **`edt-mcp-bilingual`** skill. In short:
- Synonym is keyed by language code (don't #2). An object name resolves by its programmatic `Name`, **not** by the synonym; only the TYPE token (e.g. `Справочник`/`Catalog`) is bilingual.
- `search_in_code` is **literal**, not dialect-aware. For identifiers, use the AST tools.
- 1C queries are bilingual; the platform parser is dialect-aware — do not assume a single dialect.

---

## Security-sensitive changes

Use `edt-mcp-security` for changes to a boundary in [the threat model](docs/threat-model.md),
including review of a new caller of an existing privileged helper. Follow [SECURITY.md](SECURITY.md)
for private reports.

## ✅ Before you write code

1. **Is there already a shared helper?** `grep` under `utils/`, `protocol/` and `tools/base/` (`MetadataTypeUtils`, `MetadataNodeResolver`, `ProjectContext`, `BmModelResolver`, `BmTransactions`, `BoundedJob`, `PlatformFailures`, `JsonUtils`, `Pagination`, `MarkdownUtils`). Don't write the 47th copy — a second owner of a concept is a review finding (`edt-mcp-code-review` §1).
2. **What's the canonical parameter/error/output?** → `edt-mcp-tool-conventions`.
3. **Writing or cutting a tool's description / parameter prose?** → `edt-mcp-tool-descriptions`. Every sentence in `tools/list` is paid on every request; the capability index can go, the protocol clause cannot, and "move it to the guide" deletes the behaviour rather than relocating it. A/B it through `tests/tool-choice/` before shipping.
4. **Is this bilingual?** → `edt-mcp-bilingual`.
5. **God-class / cascade / mirror feature?** → the "think twice" section above.
6. **A new tool?** → `edt-mcp-new-tool`.
7. **Reviewing a PR, answering findings, or about to push a fix round?** → `edt-mcp-code-review`.

---

## 🧪 The testing cycle (four tiers — know which one proves what)

For package moves and compiler diagnostics, follow [the architecture verification steps](.claude/skills/edt-mcp-architecture/references/checks.md).

Each tier proves a different layer. A green lower tier does NOT prove the higher one. Do not claim "done" by review/grep alone.

- **Tier 1 — compile + unit tests.** `bash source/compile.sh` (the same flow as CI). Proves Java logic and the build ratchets: `BuiltInToolTestCoverageTest` (every tool has an `XxxToolTest`), `ToolContractConsistencyTest` (lowerCamelCase params), the adoption ratchets under `tools/*RatchetTest`. The offline Python contract tests are NOT part of `compile.sh`; CI's build job runs them, and a harness/runner change runs them locally: `python3 -m unittest discover -s tests/e2e/runner_tests -p "test_*.py"`. Mechanics + the toolchain/cache gotchas: `edt-mcp-build-test`.
- **Tier 2 — live redeploy.** The ONLY proof of a tool's schema/description/response/behaviour, and of the MCP wire contract. Run against a non-elevated COPY of EDT, never the `Program Files` install. Mechanics: `edt-mcp-testing` + `edt-mcp-build-test`; the anti-stale jar check: `edt-mcp-ready-to-deploy`.
- **Tier 3 — automated black-box e2e (`tests/e2e/`).** Real MCP client → live server → asserts the real effect, including the e2e coverage ratchet (`tests/e2e/tools/test_coverage_ratchet.py`: every tool in `tools/list` has a test) and the `tools/list` golden. The wire shape of answers and errors is proven only here. Mechanics: `edt-mcp-e2e-testing`.
- **Tier 4 — protocol conformance.** Validates the SERVER against the MCP wire spec; `tests/conformance/baseline.yml` pins the intentional gaps, so a new failure = a protocol regression. Mechanics: `edt-mcp-build-test`.

> **A green suite is NOT the whole verdict — read the EDT log afterwards.** `<workspace>/.metadata/.log` (plus the rotated `.bak_*.log`; the file rotates at ~1 MB, so a run spans several). Aggregate by severity and by exception type rather than skimming, e.g.
> `cat .bak_*.log .log | grep -A1 "^!ENTRY .* 4 " | grep "^!MESSAGE" | sort | uniq -c | sort -rn`.
> A tool can return a perfectly good answer while logging a stack trace, so failures hide here that no assertion catches: a `catch (Exception)` around reflection that swallows a platform API change and degrades to an empty result, an unattached-BM-object throw, a silent fallback. That is exactly how `TextSearcher`'s constructor change went unnoticed while every rename test stayed green. Triage each entry into: OURS-real (fix), OURS-noise (a validation refusal must not be logged at ERROR — demote it), or PLATFORM (record it and move on).

**Mandatory test minimum for a change:**
- Changed metadata/code resolution → a test for **both** languages (English `Name`, Russian `Name`, synonym). Reference: `WriteModuleSourceToolTest.testResolveRussianObjectName`.
- New/changed tool → an `XxxToolTest` (+ the `test_<tool>.py` e2e file).

> **When the whole change is done, run the `edt-mcp-ready-to-deploy` skill** — the ordered final gate (hygiene → tests written → build+unit → README → live redeploy → golden → full e2e → conformance → clean tree) that confirms everything still works before you call it done or merge.

---

## 🤖 For agents (specifically)

- **Verify the class/method/helper exists** before referencing or calling it — `grep`/`Read`, don't invent (agents have invented non-existent classes).
- **Do not present an undone refactor as fact.** Describe the target state as target; current code may still duplicate.
- **No drive-by "tidy everything" edits.** The refactor proceeds one topic at a time.
- **Destructive actions** (metadata rename/delete, `update_database`, `delete_project`) — only on an explicit request.
- **Never commit to the default branch** — branch first (a worktree when other sessions share the checkout). Review every commit before making it. Push only to your own PR branch; master changes only through a merged PR.
- **Open every PR as a DRAFT, and flip it to ready ONLY when it is actually mergeable.** `gh pr create --draft` (an already-open one: `gh pr ready --undo`). Draft means "do not merge yet": the full gate is not green, a reviewer finding is unanswered, or CI is still running. Mark it ready (`gh pr ready`) only once the whole `edt-mcp-ready-to-deploy` gate has passed, every review thread is answered, and CI is green — that flip is the signal the PR may be merged. A non-draft PR that still has work pending invites a merge of unfinished work.
- **The merge gate, and who merges.** A PR may be merged when: CI is green on its HEAD (build, conformance AND the e2e result — the e2e verdict lands last), there are no open review threads, and the Codex verdict covers the branch's current code. Then flip it to ready and **squash-merge it yourself** (`gh pr merge <n> --squash`), in dependency order — a CI/infrastructure fix first; after each merge, a branch that now conflicts is rebased onto `origin/master` (`git push --force-with-lease`; never merge master in) and its CI re-run. Do not ask "should I flip/merge?" for a PR that passes the gate.
- **Validating a PR = answering its comments, not just its code.** Every review comment and review thread gets a REPLY saying what was done (or why it was declined) — silence reads as "ignored". Then RESOLVE the thread — a fixed one and a reasoned decline alike, so an open thread always means "still being worked on". Never resolve one by pushing a commit without replying. `gh pr view <n> --json reviews,comments` and `gh api .../pulls/<n>/comments` list them. The two single-comment endpoints are MIRRORED, and each 404s in the other's form: **reply** → `repos/<o>/<r>/pulls/<n>/comments/<id>/replies`, **read one** → `repos/<o>/<r>/pulls/comments/<id>` (no `<n>`). A thread is resolved through `gh api graphql` (`resolveReviewThread`), which needs the thread id from a `reviewThreads` query — `gh pr` alone cannot resolve.
- **Tag Codex on every PR, with what to check especially.** Pushes to a draft are NOT reviewed on their own. After opening a PR and after each fix round, post `@codex review` followed by a short "Please focus especially on:" list of THIS PR's concrete risks. Examples: a transaction boundary, what a hash or preview covers, a race between two completion paths, byte-exact preservation, migration idempotence, a wrong-object match. A generic "check for bugs" aims nothing. Read its verdict from the PR (the review-summary comment names the reviewed commit; findings arrive as review threads). Check the reviewed SHA against the head: when the branch's OWN changes differ from the reviewed commit's (`git range-diff $(git merge-base origin/master <reviewedSha>)..<reviewedSha> origin/master..origin/<branch>` — it sees through a rebase), wait for the verdict on the new head; when the only differences are the rebase itself, regenerated docs/goldens/fixture pins, or a trivial change you reviewed line by line, the earlier verdict stands. Answer and resolve every finding per the rule above.
- **A reviewer finding is a lead, not a verdict — check its work.** Its findings have been right about real bugs AND wrong about a "limitation" that the platform grammar disproved. Reproduce every claim against the code or EDT's sources before acting on it, and say in the reply what you checked; never fix on the reviewer's word alone, and never dismiss on your own. Wrong findings get a reasoned decline, not a silent one.
- **An open PR of yours must be SUBSCRIBED to.** As soon as you open or push to one, start a background watch on it and keep it running: report new review comments, new PR comments, and each CI verdict as they land, instead of polling by hand or discovering them a turn later. Unsubscribe on exactly two events — the PR is MERGED/CLOSED, or the user asks you to stop. A watch left unarmed is how a reviewer's finding sits unanswered. Poll with ONE GraphQL query per PR (head SHA, check runs, review threads, comments) every 5 minutes or slower — per-endpoint REST polling of a dozen PRs exhausts the shared 5000/h limit — and skip non-OPEN PRs. Re-check every open PR against the merge gate on each wake-up instead of reacting event by event: a single "e2e passed" line in a batch is easy to miss.
- **Defects you find in passing are fixed or parked — never dropped, never scope creep.** A defect outside the current PR's scope is either fixed on the spot when it is cheap and safe to fold in, or recorded as a card on the local kanban (`.devtool/features/`, label `incidental`) under the incidental-defects epic, with the evidence (where seen, exact message, which PR surfaced it).

---

## Where to look next

- "How to do it right" — the skills in `.claude/skills/` (auto-suggested by `.claude/hooks/edt-skill-router.js`).
- Build details — [docs/building.md](docs/building.md).
- Refactor backlog — `.devtool/features/*.md`.
