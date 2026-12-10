# Instructions for coding agents

[CLAUDE.md](CLAUDE.md) is the rulebook for every agent working in this repository, not only Claude: the hard
don'ts, the "think twice" zones, the bilingual (ru/en) rules and the testing tiers. Read it first.

The skills in [.claude/skills/](.claude/skills/) are plain Markdown. Read the one that matches the task:

| Task | Skill |
|---|---|
| Where code belongs, shared helpers | `edt-mcp-architecture` |
| Parameters, errors, output format | `edt-mcp-tool-conventions` |
| Tool description or parameter prose | `edt-mcp-tool-descriptions` |
| Metadata, synonyms, BSL identifiers (ru/en) | `edt-mcp-bilingual` |
| A new tool | `edt-mcp-new-tool` |
| Build and unit tests | `edt-mcp-build-test` |
| Automated e2e tests (`tests/e2e/`) | `edt-mcp-e2e-testing` |
| Reviewing a PR, answering findings | `edt-mcp-code-review` |
| Finishing a change | `edt-mcp-ready-to-deploy` |

Contribution workflow: [CONTRIBUTING.md](CONTRIBUTING.md).

## Review guidelines

Apply [edt-mcp-code-review](.claude/skills/edt-mcp-code-review/SKILL.md). Flag as **P1** a wrong result or data
loss, and as **P2**:

- A second owner of an existing concept: a helper, validator, regex, status set, "once" guard or deadline formula
  that `utils/`, `protocol/` or `tools/base/` already has. Name the existing owner and its file.
- Two completion paths releasing one guard, ordered by timing, instead of `BoundedJob.DeferredCleanup`. An ignored
  `boolean`, `Result` or `Outcome` return value.
- A field of a shared or cached object reset or refilled per request.
- Classification by exception message text instead of a type, `Refusals.Marker` or a `PlatformFailures` predicate.
- Content of a caller-named file (a line, key, token or parser message) echoed in an error or diagnostic.
- Model access outside `BmTransactions.read/write`. A synonym keyed by language name instead of language code.
  A hardcoded `"ru"`.
- A parameter read in `execute()` but missing from `getInputSchema()`, or the reverse. An error not built with
  `ToolResult.error(...).toJson()`.
- A regression test that passes on the unfixed code, depends on `Thread.sleep` or on a wall-clock deadline
  started before the work runs, asserts key presence instead of values, or (in e2e) passes on a tool that does
  nothing.

Do not flag what was already on `master` unless the PR makes it worse.
