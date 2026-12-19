---
name: edt-mcp-ready-to-deploy
description: The final "definition of done" / ready-to-deploy checklist for EDT-MCP — the ordered gate to run when a piece of work is finished, before declaring it done or merging. Covers code hygiene, tests written, build+unit, README, live redeploy, golden, e2e, protocol conformance, and a clean git tree. Use when wrapping up a change, verifying everything still works, or before a commit/merge.
---

# EDT-MCP — ready to deploy (final checklist)

Run this when a piece of work is finished — it is the gate that proves the whole thing still works. Walk it **top to bottom and stop on the first red**; each step proves a layer the previous one can't. Companion skills do the "how": `edt-mcp-build-test`, `edt-mcp-e2e-testing`, `edt-mcp-testing`, `edt-mcp-bilingual`, `edt-mcp-tool-conventions`.

> A green lower tier does NOT prove a higher one. "Compiles" ≠ "tests pass" ≠ "works live" ≠ "protocol-conformant". Don't declare done on review/grep alone.

## The ordered gate

1. **Code hygiene**
   - Surface is English only (tool descriptions, errors, README, skills) — no Russian prose, no transliteration.
   - Cyrillic in code only where it is real 1C/BSL data the code matches or documents (type tokens, BSL keywords, example FQNs) — keep it; regexes use `\uXXXX`. No raw Russian-prose comments. Fix the `1С`→`1C` homoglyph (Cyrillic Es). (See CLAUDE.md don't #7, `edt-mcp-bilingual`.)
   - Parameters lowerCamelCase; errors via `ToolResult.error(...).toJson()`; model touched only inside a transaction boundary; markdown table cells escaped.
   - Review your own diff with the `edt-mcp-code-review` skill before the build: no second owner of an existing helper, no scheduler-dependent tests, a regression test that fails on the unfixed code.

2. **Tests written** (the unit ratchets fail the build otherwise; the e2e coverage ratchet fails the e2e suite)
   - New/changed tool → an `XxxToolTest` (unit) **and** `tests/e2e/tools/test_<tool>.py` (e2e).
   - Changed metadata/code resolution → a bilingual case (English `Name`, Russian `Name`, synonym). (`edt-mcp-bilingual`.)
   - Persistence changes → assert submitted exports on disk before another MCP call, then model read-back; verify post-commit error markers. Transport/history changes → cover malformed names, capped error status/stats and identity-safe interruption; check status-bar overlap manually. Module-query changes → cover both dialects, mapped locations and explicit skips.

3. **Build + unit (Tier 1)** — `bash source/compile.sh --skip-tests` → **BUILD SUCCESS**, then the targeted unit classes through Maven with `-Dtest=...` (`edt-mcp-build-test`) → the changed code's tests and the unit ratchets your change can trip green (`BuiltInToolTestCoverageTest`, `ToolContractConsistencyTest`, the table below). The e2e coverage ratchet (`tests/e2e/tools/test_coverage_ratchet.py`) is a live e2e test: it runs with the e2e suite (step 7), not in `compile.sh`. Toolchain isn't on PATH — pass `--java-home`/`--maven-home`.
   - **Update the branch by rebase onto `origin/master`** (`git rebase origin/master`, then `git push --force-with-lease`), never by merging master in. Locally run only the targeted unit classes; CI runs the full unit suite. The ratchets new work trips most often:

     | Ratchet | Trips when | Fix |
     |---|---|---|
     | `ToolDocsRatchetTest` | a tool's description, schema or guide changed | regenerate `docs/tools/<tool>.md` (step 6) |
     | `GuideOutputSizeTest`, `ModifyMetadataGuideHeadroomTest` | a default `get_tool_guide` answer is over 80k or a section of a guide with topics is over 12k | move the new section below `## Topics on request` or split it (`edt-mcp-tool-descriptions`) |
     | `SchemaExecuteParamParityTest` | a declared parameter is not read in `execute()` by its literal name | read it by its declared name |
     | `ToolGroupCoverageTest` | a registered tool belongs to no `ToolGroup` (or to more than one) | add it to exactly one group (`edt-mcp-new-tool`) |
     | `ToolPresetReadOnlyPolicyTest` | a tool without a `readOnlyHint` stays enabled in a read-only preset (`ANALYSIS_ONLY`, `CODE_REVIEW`) | put it in a group those presets disable, or in `ToolPreset.ReadOnlyPolicy.READ_ONLY_EXCLUDED_BY_NAME` |
     | `HostToolCapabilitiesTest`, `BootstrapBuild` (`process-classes`) | a registered tool has no entry in `tools/HostToolCapabilities` | classify it `HEADLESS` / `HEADLESS_DEGRADED` / `WINDOWED_ONLY` with a reason |
     | `ToolSettingsServiceTest` (read-only preset growth) | a writer joins a group the read-only presets disable | register the preset migration the test names |
     | `MessagesParityTest` | a preferences key exists in one locale file only | add it to every `messages*.properties` |
     | `ToolsetsTest`, `ToolGroupTest`, `WriteScopeInventoryTest` | a new tool lacks a toolset/group or a writer is missing from the write inventory | register it in each inventory |
     | `ProjectContextAdoptionRatchetTest` | a new `ResourcesPlugin.getWorkspace()` in `tools/impl` | resolve through `ProjectContext` |
     | `ToolImplementationPackageRatchetTest` | a production top-level class in `tools/impl` or a subpackage does not implement `IMcpTool`, directly or by inheritance | move helpers to `utils/` and abstract bases to `tools/base/` |
     | e2e runner `test_fixture_hygiene` | fixture objects were added on purpose | `EDT_MCP_UPDATE_FIXTURE_DECLARATIONS=1 python -m unittest discover -s tests/e2e/runner_tests -p "test_*.py"`, commit the pin |
   - **Python contract tests** — the CI build job runs them before Maven; `compile.sh` does not. Run the ones your change touches:
     - harness/runner changes: `python -m unittest discover -s tests/e2e/runner_tests -p "test_*.py"` (output-schema validator and call-path contracts live there);
     - doc generator changes: `python -m unittest discover -s docs/tests -p "test_*.py"`;
     - release workflow changes: `python .github/scripts/test_release_workflows.py`.
   - **Then run the agent-pack validator: `python docs/validate_agent_skills.py`.** It is a step of the CI build job (`Validate business-project skills`) that `compile.sh` does not run, and it owns its own ratchets — the tool-docs↔registrar match and the single-word tool-name list. On Windows ignore its `CR/CRLF is not allowed` lines: those are the local checkout's line endings, and the committed blobs are LF (`git show HEAD:<file> | grep -c $'\r'` → 0).

4. **Documentation updated** — keep README as a landing page with a compact toolset summary and a link to `docs/tools/README.md`. Update preference-group membership in `docs/tool-management.md`, usage summaries in `docs/tool-overviews.md`, and feature articles under `docs/`; parameters must match the schema. Regeneration refreshes both detailed tool indexes and their counts, leaving README unchanged. Tool counts live only in the generated indexes and are checked by `ToolDocsRatchetTest`; nobody updates counts in `docs/tool-management.md`.

5. **Live redeploy (Tier 2)** — redeploy the freshly built bundle to the non-elevated dev EDT copy (`edt-redeploy.ps1`; signal `MCP server UP on 8765`, exit 1 ≠ failure). **Anti-stale:** confirm the DEPLOYED jar contains your change (`unzip -p <jar> path/Class.class | grep <literal>`). Wait for both projects `ready`. If EDT wedges → kill + `-clean` relaunch.

6. **Golden + tool docs** — if `tools/list` changed (new tool / description / schema / annotations), regenerate and commit the golden (`EDT_MCP_UPDATE_GOLDEN=1 python tests/e2e/run_all.py --project TestConfiguration --filter tools_list`); the golden snapshot test must pass. A description, schema or GUIDE change also needs its `docs/tools/<tool>.md` page regenerated: `python docs/generate_tool_docs.py --port <port>` against a server running THIS branch's build, then commit only the pages of the tools the branch changed (plus the indexes for a new tool). Never generate pages from an integration build that holds several branches: a page embeds the whole guide, so it would carry the other branches' text.
   - Without a live server, regenerate only changed pages from `ToolDocsRatchetTest.pageText(tool)` using a temporary write mode, remove that mode completely, and rerun the ratchet. Never hand-edit generated pages. Guide-only changes do not change the tools/list golden.

7. **E2e (Tier 3)** — locally run the changed e2e tests by name (`python tests/e2e/run_all.py --project TestConfiguration --filter <test name>` or `--tool <name>`) → all pass, **fixture clean: True**; CI runs the full suite, coverage ratchet included (a handful of env-gated skips are normal). Each exercised success shape must pass the harness's cached `outputSchema` validation. (`edt-mcp-e2e-testing`.) For ordering/insert positions, verify optional autosort-present refusals and plugin-absent persistence, with exact model and `.mdo` order and the shared notice/user-action contract; assert no autosort preference writes. Record any unrun environment.
   - **Read the EDT log afterwards** — `<workspace>/.metadata/.log` plus the rotated `.bak_*.log`. A new ERROR of this plugin fails `tests/e2e/tools/test_edt_log_ratchet.py` (accepted messages: `tests/e2e/edt_log_baseline.txt`). Triage every entry as OURS-real (fix), OURS-noise (demote a validation refusal below ERROR) or PLATFORM (record it and move on).

8. **Protocol conformance** — run the official suite against the live server and pin known gaps:
   `npx @modelcontextprotocol/conformance@latest server --url http://127.0.0.1:8765/mcp --spec-version 2025-11-25 --expected-failures tests/conformance/baseline.yml`
   → **no NEW failures** beyond the committed baseline. A new failure = a real protocol regression → fix the server. (`tests/conformance/README.md` explains the layer split: e2e = business logic, conformance = protocol.)
   - *Optional, for a release that changes tool wording, refusals or the addressing contract:* a blind run (`tests/blind-run/README.md`) on two model families.

9. **Clean git tree** — `git status` clean: no stray files, no leftover fixture churn (the e2e run reverts its fixtures; if not, sync them). The diff should read as exactly the intended change.

10. **Commit** — adversarially review the diff, then commit on the working branch. Pushing, the draft PR and the merge follow the PR rules in CLAUDE.md ("For agents": draft → merge gate → squash-merge).

## Quick "definition of done"
- [ ] No stray Cyrillic / English surface / lowerCamelCase / `ToolResult.error` / tx boundary
- [ ] Unit `XxxToolTest` + e2e `test_<tool>.py` (+ bilingual case if resolution changed)
- [ ] Branch rebased onto `origin/master`; `compile.sh` BUILD SUCCESS + targeted unit classes and affected ratchets green; touched Python contract tests and `docs/validate_agent_skills.py` clean
- [ ] README toolset summary + detailed docs/indexes updated
- [ ] Redeployed live; deployed jar verified (anti-stale); projects `ready`
- [ ] Golden regenerated + committed (if `tools/list` changed); `docs/tools/<tool>.md` regenerated for every tool whose description/schema/guide changed
- [ ] Changed e2e tests green + fixture clean; EDT log triaged (full e2e runs in CI)
- [ ] Conformance: no new failures vs `tests/conformance/baseline.yml`
- [ ] `git status` clean; diff reviewed; committed; push and open a DRAFT PR per CLAUDE.md
