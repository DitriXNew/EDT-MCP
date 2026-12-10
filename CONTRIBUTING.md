# Contributing to EDT-MCP

EDT-MCP is a 1C:EDT plugin (Maven/Tycho, Eclipse OSGi) that exposes an MCP server driving EDT. Most changes are
written with a coding agent. The rules below hold for people and agents alike. By taking part, you agree to the
[Code of Conduct](CODE_OF_CONDUCT.md).

## Before you start

1. **Start from an issue.** Open one with an issue form, which applies the type and area labels. Fill in the cases:
   a change without stated cases cannot be reviewed against anything. Issue text may be English or Russian.
2. **Check for work in progress.** Look at the open PRs that reference the issue, not only its assignees.
3. **Read the rules for your area.** [CLAUDE.md](CLAUDE.md) lists the hard don'ts and the "think twice" zones.
   The skills in [.claude/skills/](.claude/skills/) describe how to do each kind of change right. They are plain
   Markdown, so agents other than Claude Code should read them too ([AGENTS.md](AGENTS.md) maps them).

## Labels and triage

The rule is [discussion #518](https://github.com/DitriXNew/EDT-MCP/discussions/518); in short:

- Every open issue carries exactly one label on each axis: `type:` (bug, feature, enhancement, infra, docs,
  research), `area:` (where the fix goes, not where the symptom shows), `prio:` (P0-critical to P3-low) and
  `effort:` (XS to XL, sized by the proof needed, not by lines). The form sets `type:` and `area:`; triage sets
  `prio:` and `effort:`.
- `risk:` (data-loss, security, cascade) is optional and comes from the form. A `risk:` issue is not taken without
  the maintainer's go-ahead.
- Flags: `agent-ready` (repro, expected result and building blocks are stated), `quick-win`, `needs:decision` (ask
  in the issue, do not start coding), `needs:verification`, `blocked`, `epic`, `status:in-progress`, `duplicate`
  (link the overlapping issue, do not close silently).
- `bug` vs `enhancement`: a tool that answers success with a wrong or partial result is a bug; one that refuses
  honestly and documents the gap is an enhancement.

## Making the change

- **One PR per issue, opened as a draft**, on a branch rebased on current `master`. A PR is squash-merged.
- **Reuse before you write.** Search `utils/`, `protocol/` and `tools/base/` for an owner of the concept before
  adding a helper, validator, regex or "once" guard. A second copy is a review finding, not a style choice.
  See [edt-mcp-code-review](.claude/skills/edt-mcp-code-review/SKILL.md), section 1.
- **English-only surface:** tool descriptions, errors, guides, docs and code comments. Cyrillic is allowed only as
  real 1C data that the code matches.
- **Commit and PR titles** follow the log: `<tool or area>: <what changed> (closes #N)`, or `(part of #N)`.

## Definition of done

The PR is ready when the [edt-mcp-ready-to-deploy](.claude/skills/edt-mcp-ready-to-deploy/SKILL.md) gate passes.
In short:

- **Tests that fail without the change.** Each new or changed tool has its `XxxToolTest` and its
  `tests/e2e/tools/test_<tool>.py`. Metadata or code resolution is tested in both languages (an English `Name`, a
  Russian `Name`, a synonym). The PR says how the regression test was seen failing on the unfixed code.
- **Build and unit tests are green:** `bash source/compile.sh`. CI runs the full gate: build, protocol conformance
  and e2e.
- **Docs follow the code:** the tool's guide, the regenerated `docs/tools/` page and the `tools/list` golden.
- **The PR description matches the final code** and lists the cases it covers.

## Review

Every PR is reviewed, with the help of Codex and other agents, against
[edt-mcp-code-review](.claude/skills/edt-mcp-code-review/SKILL.md).

- Answer **every** finding in its thread with what was done and the evidence (test name, file:line), or with a
  reasoned decline. Then resolve the thread.
- A reviewer finding is a lead, not a verdict. Reproduce it against the code before acting on it.
- After a fix round, push, reply to the findings, and ask for a re-review with `@codex review` and a short list of
  what to check.
- Flip the PR from draft to ready only when CI is green on its head, every thread is answered, and there is no
  conflict with `master`.
