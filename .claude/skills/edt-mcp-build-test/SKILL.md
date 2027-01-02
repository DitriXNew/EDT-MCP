---
name: edt-mcp-build-test
description: How to build the EDT-MCP Eclipse plugin (Tycho/Maven) and run its unit and e2e tests, plus the test conventions for this repo. Use when building the plugin, running or writing tests, or verifying a change before committing.
---

# EDT-MCP — build and tests

## Layout

- Maven/Tycho reactor: `mcp/` (bom, bundles, features, repositories, targets, tests).
- Bundles: the core `com.ditrix.edt.mcp.server`, the `com.ditrix.edt.mcp.server.semantic.api` contract, and the optional semantic-search bundle `com.ditrix.edt.mcp.server.semantic` (dropped by `-Dsemantic.coreOnly`, i.e. `compile.sh --core-only`).
- Unit tests: `mcp/tests/com.ditrix.edt.mcp.server.tests/src` (JUnit4, a plug-in fragment); the semantic bundle's tests live in the `mcp/tests/com.ditrix.edt.mcp.server.semantic.tests` fragment, skipped with `-Dsemantic.coreOnly`.
- Stdio runtime: generated during `process-classes` from the live registrar/schemas, compiled for Java 17 and embedded in the plugin; packaging tests verify the shipped artifact.
- E2E: `tests/e2e/run_all.py` + `tools/test_<tool>.py` (Python; runs the MCP server against the fixture `tests/TestConfiguration`, project `TestConfiguration`).

## Build

A Tycho build from `mcp/` (Maven, JDK 25 - Tycho 5 needs 21+ and the EDT 2026.2 platform is Java 25; the bundle itself still compiles to release 17). The artifact is a p2 update-site in `repositories/com.ditrix.edt.mcp.server.repository/target`.

**A local build is available — use it to validate Java edits** (don't claim "verified by review/grep only"). The canonical script is `source/compile.sh` (one `mvn clean verify -T 1C`, full by default, core-only with `--core-only`; the CI build job in `.github/workflows/build.yml` runs a core-only build with `-Dsemantic.coreOnly` checked by `source/VerifySemanticRepository.java`, then the full build `mvn clean verify -T 1C`):

```bash
# from the repo root: compile + unit tests
bash source/compile.sh
# compile only (no Surefire) — faster
bash source/compile.sh --skip-tests
```

- The toolchain (JDK 25 + Maven 3.9.x — Maven 3.10 breaks Tycho, see `.github/actions/setup-maven/action.yml`) is often **not on `PATH`** — pass it explicitly: `--java-home <JDK25 home> --maven-home <maven home>` (or env `JAVA_HOME`/`MAVEN_HOME`). The exact paths are **machine-specific — discover them on the spot**, don't hardcode into committed files. Exact options are in [Building from source](../../../docs/building.md).
- **The first build is slow**: Tycho pulls the EDT p2 repository (`edt.1c.ru`) + the Eclipse SDK (hundreds of MB). Once the caches are warm (`~/.m2/repository/p2`, `.cache/tycho`) a `--skip-tests` build runs in ~1 minute; the full unit suite takes much longer (tens of minutes). If the caches are absent and there's no network, the build legitimately can't run — say so, don't fake "green".
- **Unit tests need the target platform too** (Mockito/JUnit come from the p2 target, not plain Maven Central) — a green `compile.sh` is the real proof for Java edits; grep only catches anchor/text problems.
- When sharing a local Tycho cache, hold the shared build lock for the entire Maven process. With a warm cache, `mvn -o clean verify --batch-mode -T 1` is the offline equivalent. Locally run the targeted unit classes (`-Dtest=XxxToolTest,...`) plus the ratchets your change can trip; CI runs the full unit and e2e suites. Discover toolchain/cache/lock paths locally.

## Live redeploy (Tier 2 — the only proof of runtime behaviour)

A green build proves Java logic; only a redeploy proves a tool's schema, description, response and behaviour. The loop itself (non-elevated EDT copy, `edt-redeploy.ps1`, `MCP server UP on 8765`, exit 1 ≠ failure, anti-stale jar check, kill + `-clean` when EDT wedges) is in `edt-mcp-testing` and `edt-mcp-ready-to-deploy`. The traps that belong to the build:

- **Redeploy without a `-Build` flag only swaps the LAST built jar** — run `compile.sh` first (or pass `-Build`), else you ship stale code and validate the previous build.
- **Kill the whole stand before swapping**: `taskkill /IM 1cedt.exe /T /F`, plus `1cv8.exe` if an infobase is running. Terminate both again when done.
- **Inspect payloads with `Invoke-RestMethod`** (PowerShell), not `curl` — curl mangles nested JSON. Tools with a JSON responseType put the data in `result.structuredContent`; `content[0].text` is only a `Done`/`Error` placeholder. **Do the handshake first**: the server validates its session, so a cold `tools/call` answers `400` — send `initialize`, keep the `Mcp-Session-Id` it returns and put that header on every later request (the e2e harness client does this for you).
- **Infobase-dependent tools** need a configured application and an accessible infobase. `run_yaxunit_tests` starts its own client, including with `debug=true`. Its default pre-launch update requires exclusive access.

## Unit tests — conventions

- One `XxxToolTest` per tool (`tools/impl/`), JUnit4.
- Base pattern: `tool.execute(params)` + a sentinel-message check (e.g. "Project not found") for argument validation. Reference: `WriteModuleSourceToolTest`.
- **Bilingual invariant**: for tools that resolve metadata/code, a case with a Russian identifier/synonym (reference `WriteModuleSourceToolTest.testResolveRussianObjectName`). See skill `edt-mcp-bilingual`.

## Coverage gate

`BuiltInToolTestCoverageTest` (unit) fails the build if a registered tool has no `XxxToolTest`; the e2e coverage ratchet (`tools/test_coverage_ratchet.py`) fails the suite if a `tools/list` tool has no `test_<tool>.py`. A tool without a unit test fails the build; a tool without an e2e test fails the e2e suite.

## E2E

`tests/e2e/run_all.py` (+ `tools/test_<tool>.py`, one per tool) runs scenarios against the live server and the `tests/TestConfiguration` fixture (project `TestConfiguration`) with git-fixture isolation. The round-trip of Cyrillic synonyms and the synonym-keyed-by-language-code check live in `test_create_metadata.py` / `test_get_metadata_details.py`. A new tool — add `tools/test_<tool>.py`. Full guide: `edt-mcp-e2e-testing` (and `tests/e2e/SKILL.md`).

## Protocol conformance

The focused `tests/e2e/stdio_transport.py` runner attaches two bootstrap processes to the live EDT used by HTTP e2e. Set explicit `EDT_MCP_EDT_INSTALL`, `EDT_MCP_EDT_WORKSPACE` and `JAVA_HOME`; it discovers the shipped jar through the private registry and uses `java -jar`, including on Linux CI. It verifies real calls, live catalog parity, UTF-8, per-client capabilities and EDT survival after EOF, reusing the harness's output-schema validation. It does not exercise Windows cold startup; verify that with the real client on the stand. In CI, `tests/e2e/stdio_headless.py` (display-free host acceptance on a provisioned Linux EDT runner) runs in the same step right after `stdio_transport.py`, on the FIRST core shard only - the check does not depend on the shard, so one run per EDT line covers it (pinned by `runner_tests/test_ci_job_bounds.py`).

A separate gate from the e2e business-logic suite: the official `modelcontextprotocol/conformance` suite validates the SERVER against the MCP wire spec (handshake, capabilities, session-id, `isError`, `ping`, SSE). Lives in `tests/conformance/` (`baseline.yml` pins the intentional gaps; `README.md` explains the layer split). Run: `npx @modelcontextprotocol/conformance@latest server --url http://127.0.0.1:8765/mcp --spec-version 2025-11-25 --expected-failures tests/conformance/baseline.yml`.

## Before committing
- [ ] Build passes
- [ ] Unit tests green; a new/changed tool has a test
- [ ] If metadata/code resolution is touched — a bilingual case exists
- [ ] (if applicable) the e2e scenario is updated
- [ ] For a finished piece of work, run the full `edt-mcp-ready-to-deploy` checklist (build → README → live redeploy → golden → e2e → conformance → clean tree)
