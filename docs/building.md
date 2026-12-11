# Building from source

The plugin is a Maven/Tycho project under [mcp/](../mcp/). CI builds it via [.github/workflows/build.yml](../.github/workflows/build.yml); the same flow can be run locally with [source/compile.sh](../source/compile.sh).

> **Build & Unit Tests**, **E2E**, and **MCP Conformance** all run on stock GitHub-hosted runners (cloud CI) — no docker image, no self-hosted runner. E2E and Conformance run against **EDT 2026.2** (build 2026.2, Eclipse 4.38 / Java 25): the setup step installs a headless EDT of that version on the runner via `p2 director`. E2E additionally imports the test fixtures into an empty workspace via the plugin's headless bootstrap (`EDT_MCP_IMPORT_PROJECTS`) and skips the live-infobase tools, so no 1C platform is needed. Each badge reflects its latest run.

> [!TIP]
> **Contributing / making changes?** Read [CLAUDE.md](../CLAUDE.md) first — it's the code-conduct "minefield map": hard don'ts and the stop-and-think-twice zones for this codebase (BM transactions, the bilingual ru/en model, cascading rename, etc.). Detailed how-to lives in the skills under `.claude/skills/`.

> The plugin is COMPILED against the 2026.2 target platform but **to Java 17**
> (`release 17` plus `Bundle-RequiredExecutionEnvironment: JavaSE-17`). Building it needs
> a JDK 25 (Tycho 5 reads the platform's Java 25 class files); that is the JDK that
> *runs* the build, not the level it emits.

## Prerequisites

- JDK 25 (e.g. Temurin) - Tycho 5 needs JDK 21+ to run and reads the platform's Java 25 class files; the plugin itself is still compiled to Java 17
- Apache Maven 3.9.x — Maven 3.10 breaks the Tycho build (see `.github/actions/setup-maven/action.yml`) (no `mvnw` wrapper is committed — install Maven manually or via a package manager: `winget`, Homebrew, `apt`, SDKMAN, etc.)
- `bash` (Git Bash on Windows works) and either `zip` or the `jar` binary that ships with the JDK
- Network access to `https://edt.1c.ru/`, `https://download.eclipse.org/` and Maven Central — Tycho downloads the EDT p2 repository and Eclipse SDK on the first run (hundreds of MB, cached afterwards under `~/.m2/`)

## Quick start

```bash
# from the repo root
bash source/compile.sh --skip-tests
```

Output:

```
source/dist/MCP-EDT.v<VERSION>.zip
```

This is a valid p2 update site — install via EDT → *Help → Install New Software → Add → Archive…*.

The default reactor builds and tests the main feature (core + semantic API) and the separate
optional semantic-search feature. To build and test only the core and API:

```bash
bash source/compile.sh --core-only
```

The core-only archive is named `MCP-EDT-core-only.v<VERSION>.zip` and has no Lucene 10 dependency. The optional feature requires EDT's
Lucene core and analysis-common bundles in the range `[10.3,11)`.

## Script options

`source/compile.sh` accepts every path as a flag (with matching environment-variable fallback) so it can be driven from CI or run against an out-of-tree checkout:

| Flag | ENV fallback | Default | Meaning |
|---|---|---|---|
| `--skip-tests` | — | off | Skip Maven Surefire tests |
| `--core-only` | — | off | Build core + API without the optional semantic-search feature |
| `--version X.Y.Z` | — | parsed from `README.md`, falls back to `dev` | Version label used in the output zip name |
| `--archive-prefix PREFIX` | — | `MCP-EDT.v` | Archive name prefix (final name: `<prefix><version>.zip`) |
| `--project-root PATH` | `EDT_MCP_PROJECT_ROOT` | parent of script dir | Repo root containing `mcp/` |
| `--mcp-dir PATH` | — | `<project-root>/mcp` | Maven project directory |
| `--repo-dir PATH` | — | `<project-root>/mcp/repositories/com.ditrix.edt.mcp.server.repository/target/repository` | Tycho p2 output to repackage |
| `--output-dir PATH` | `EDT_MCP_OUTPUT_DIR` | `<script-dir>/dist` | Where the final zip lands |
| `--java-home PATH` | `JAVA_HOME` | — | JDK 25 home; if set, prepended to `PATH` for Maven |
| `--maven-home PATH` | `MAVEN_HOME` / `M2_HOME` | — | Maven home (uses `<maven-home>/bin/mvn`); otherwise falls back to `mvn` on `PATH` |
| `-h`, `--help` | — | — | Show help |

## Examples

```bash
# Self-contained invocation, no env tweaks required
bash source/compile.sh \
    --java-home "/c/Program Files/Java/jdk-25" \
    --maven-home /d/Soft/maven \
    --skip-tests \
    --version 1.27.1

# Drop the artifact somewhere else
bash source/compile.sh --output-dir /tmp/edt-mcp-builds

# Same, configured via environment
JAVA_HOME="/c/Program Files/Java/jdk-25" \
MAVEN_HOME=/d/Soft/maven \
EDT_MCP_OUTPUT_DIR=/tmp/edt-mcp-builds \
bash source/compile.sh
```

## Architecture checks

`tools/arch-check` is a plain Maven module outside the Tycho reactor. It reads the compiled classes and the sources of `com.ditrix.edt.mcp.server`, so build the plugin first (`--skip-tests` is enough). CI runs it after the main build.

```bash
mvn -f tools/arch-check/pom.xml test      # ArchUnit layering rules
mvn -f tools/arch-check/pom.xml pmd:pmd   # PMD coupling/complexity report -> tools/arch-check/target/pmd.xml
```

- **Strict rules** hold today and fail on any violation: `tools.impl` (with subpackages) holds only concrete `IMcpTool` classes; `ipc` has no Eclipse/OSGi/EDT, `tags` or `groups` dependency; `utils` and `protocol` do not depend on `tools.impl`; only `ProjectContext`, the write gate and the create/import helpers call or reference `IWorkspaceRoot.getProject(String)`.
- **Frozen rules** accept the violations recorded in `tools/arch-check/archunit_store` and fail only on a new one: package dependency cycles (one entry per package edge inside a cycle), `tags` -> `groups` and `groups` -> `tags`.
- The store only shrinks. When a change removes a frozen violation, CI fails with `Updating frozen violations is disabled` until the store is refreshed and committed:
  `mvn -f tools/arch-check/pom.xml test -Darchunit.freeze.store.default.allowStoreUpdate=true`.
  Never refresh the store to admit a new violation; fix the dependency instead.
- The store is keyed by the rule's description. Rewording a frozen rule would start a fresh baseline that admits every current violation, so `storeHoldsExactlyTheFrozenRules` fails until the key in `archunit_store/stored.rules` is renamed to the new wording (the baseline file stays).
- PMD is a report only: CI attaches `pmd.xml` and writes per-rule counts to the job summary, and never fails on it.

## Notes

- A full first build pulls the EDT 2026.2 p2 repository (`mcp/targets/default/default.target`) and the Eclipse 2025-12 release — expect several minutes. Subsequent `--skip-tests` builds run in ~1 minute thanks to the local p2 cache; the full unit suite takes much longer (tens of minutes).
- `bash source/verify-oldest-platform.sh <edt-install-dir>` is an optional local check, not a release requirement: it compiles the same sources against an installed older EDT and so finds calls to APIs that release does not have. It takes the defaults for 2026.1, and `--ee JavaSE-25 --keep-svg` for 2026.2.0.
- The output zip uses forward-slash entries (produced by `jar` when `zip` is unavailable) so it installs cleanly on both Windows and Linux EDT instances.
- `source/dist/` is gitignored; only the script itself is tracked.
