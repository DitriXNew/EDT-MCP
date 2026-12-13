# Security policy

## Private reports

Email the [maintainer](mailto:ditrixnew@gmail.com) with the affected version, EDT and
OS versions, transport, configuration and observed impact. Include a minimal example
with synthetic data. Remove credentials, tokens, workspace paths and customer data.
Keep sensitive details out of public issues, pull requests and CI logs.

## Reviewing changes

Read [AGENTS.md](AGENTS.md) and the [threat model](docs/threat-model.md) before
reviewing changes to trust boundaries. Follow inputs through every entry point to
the operation they authorize. Check the refusal path before the first side effect,
including history and diagnostic writes. Require a regression test that fails on
the previous behavior, and document any remaining risk in [Security](docs/security.md).

For CI and releases, trace the revision supplying each script, action, artifact
and cache. Keep unreviewed code away from secrets and publication permissions.
Verify external action pins against the upstream repository and validate downloaded
tools before running them. Review changes to lock files, bundled library hashes
and release checks together with the dependencies they cover.

## Automated checks

Keep GitHub CodeQL default setup enabled for Actions, Java/Kotlin, Python and
Rust. Verify these checks on the PR head when changing a workflow or supported
language. Dependabot tracks GitHub Actions, the Maven proxy and the pinned
conformance runner in [.github/dependabot.yml](.github/dependabot.yml).

## Release controls

The release workflow accepts stable `vMAJOR.MINOR.PATCH` tags on commits reachable
from `master`. A separate job in the `release` environment publishes the assets,
their SHA-256 checksums and GitHub build attestations. See
[installation and verification](docs/installation.md#verify-release-downloads).
The PR build runs tests without Sonar credentials. Sonar analysis runs on pushes
to `master`, including combined coverage after successful E2E runs.

The [release tag ruleset](https://github.com/DitriXNew/EDT-MCP/rules/29378786)
reserves creation, movement and deletion of `v*` tags for repository administrators.
Creating a release tag authorizes automatic publication after the workflow checks.
The release workflow then deploys the attested archive to GitHub Pages with a
separate job that has no repository write permission.
There is no separate human approval step. Verify the commit and its CI results before
tagging. A tag can select its own workflow revision, so keep tag protection active.

The `master` ruleset requires a pull request and squash merge. It has no mandatory
approvals or status checks. Follow the merge checks in [CLAUDE.md](CLAUDE.md).
Keep the default workflow token read-only and disallow approval of pull requests
by Actions. Review repository settings alongside changes to these workflows.
