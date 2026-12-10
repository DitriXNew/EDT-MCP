<!-- Open the PR as a draft. Flip it to ready only when CI is green, every review thread is answered and there is no conflict with master. -->

Closes #

## What changes

<!-- The behaviour before and after, from the agent's point of view: the call, and the answer it now gets. -->

## Cases covered

<!-- One line per case: input → outcome → the test that pins it (unit class.method and/or e2e test). Include errors and both languages where metadata or code is resolved. -->

- <input> → <outcome> → <test>

## How the regression test was seen failing

<!-- The test name and its failure on the unfixed code (revert the fix locally, or run it on master). -->

## Checklist

- [ ] No second copy of an existing helper, validator or guard ([edt-mcp-code-review](https://github.com/DitriXNew/EDT-MCP/blob/master/.claude/skills/edt-mcp-code-review/SKILL.md) §1)
- [ ] Unit tests (`XxxToolTest`) and e2e tests (`tests/e2e/tools/test_<tool>.py`) for each new or changed tool
- [ ] Guide, `docs/tools/` page and the `tools/list` golden updated when the wire surface changed
- [ ] Rebased on current `master`; the description matches the final code
