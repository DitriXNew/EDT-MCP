---
name: edt-mcp-security
description: Review or implement security-sensitive EDT-MCP changes involving listeners, credentials, permissions, filesystem access, subprocesses, untrusted input, dependencies or publishing. Use alongside edt-mcp-code-review for affected PRs.
---

# Security changes and review

Read the [threat model](../../../docs/threat-model.md) and the affected section
of [security.md](../../../docs/security.md). Check the actual implementation
against each relevant boundary.

1. Name the actor, controlled value, destination and capability. Locate the
   shared owner and trace every route to the first observable effect. Include
   alternate transports, retries, queued work and cleanup.
2. Check the effective policy at that point. Review browser admission in
   `McpOriginValidator`, endpoint identity in `EndpointProof`, consent in
   `DestructiveConsentGate`, private files in `PrivatePaths`, history in
   `McpCallHistory` and credential-bearing text in `SecretScrubber`.
   Inspect the owner before introducing an exception.
3. Prove a legitimate operation succeeds and a denied operation produces
   the exact refusal with no protected effect. Use synthetic secrets, a
   disposable fixture and local test doubles. Check every sink, including
   the failure path. For resource limits, hold work at a deterministic
   barrier, advance a test clock where possible and prove recovery.
4. For CI, inspect trigger, checkout SHA, cache writers, permissions,
   artifact origin and secret scope together. Distinguish observed repository
   settings from requirements documented in the tree.
5. Report new or worsened findings at a changed line. Identify the reachable
   input, effect, missing check and smallest regression test. Label any
   unverified assumption. Keep sensitive details out of public comments.

## Regression checks by boundary

- `BootstrapBuild` packages `StdioEntry` and `PrivatePaths` in the published
  ABI 1 launcher. Even adding a method changes its bytes. Use the existing
  API from runtime code and run `BootstrapPackagingTest`. Preserve the
  published digest unless an explicit ABI migration is part of the task.
- When moving shared checks across package boundaries, run
  `mvn -f tools/arch-check/pom.xml test` after compiling the plugin.
  A direct dependency on IPC from history creates a cycle. Supply
  `PrivateLogFiles::prepare` at startup and when applying preferences.
  Keep the existing ArchUnit baseline intact.
- For consent changes, test each subcommand and its aliases. Check dedicated
  clone and init suites as well as the main Git suite. Cross-check blocked
  options against the guide and regenerate tool pages from the actual tool.
- For filesystem changes, exercise public and private fixtures, a reopen
  after a delayed writer, foreign-project refusals and the corresponding
  owner-project success. A success test must reach its intended operation.
- For transport changes, distinguish proof, admission, send and response.
  Hold a test peer at each boundary and check the number of operations it
  received, the client retry guidance and the remaining response budget.

For fixes, update the operator guide and threat model if the trust boundary
changes. Run affected tests and the ready-to-deploy checklist. Record what
was tested locally and what needs an EDT stand or hosted CI.
