# MCP protocol conformance

This is the **protocol** gate. It checks that the EDT-MCP *server* obeys the MCP
wire spec — initialize handshake, capability/version negotiation, `Mcp-Session-Id`,
`Accept`/`Content-Type`, `isError` semantics, `ping`, SSE streams, DNS-rebinding
protection. It is run by the **official** suite [`modelcontextprotocol/conformance`](https://github.com/modelcontextprotocol/conformance),
which connects to the server as a real MCP client.

## Two gates, do not mix
- **`tests/e2e/`** — the tool **business logic**: on-disk effects, happy/negative
  paths, error quality, anti-cheat. Our value-add; nothing official replaces it.
- **`tests/conformance/`** (this) — **protocol compliance**, validated by the
  official suite. Different layer, authoritative external tool.

## Run it (needs a live server on :8765)
```
npx @modelcontextprotocol/conformance@latest server \
  --url http://127.0.0.1:8765/mcp \
  --spec-version 2025-11-25 \
  --expected-failures tests/conformance/baseline.yml
```
With the baseline, the run is GREEN as long as only the pinned (intentional)
gaps fail. A failure of any scenario **not** in `baseline.yml` is a real protocol
regression → fix the server. If a pinned scenario starts passing, drop it from
the baseline.

- List scenarios: `npx @modelcontextprotocol/conformance@latest list --server`
- Verbose (JSON): add `--verbose`.

## Stateless HTTP and Skills

Run `bash tests/conformance/modern.sh` with Node 22+ against the direct plugin endpoint.
An optional first argument overrides the URL. Keep guided workflows off for this profile.
The runner uses conformance 0.2.0 for `--spec-version 2026-07-28`. The legacy CI package
0.1.16 predates that wire format.

`baseline-2026-07-28.yml` is provisional, derived from the suite's fixture requirements.
Check every expected failure on the first live run, particularly the composite caching scenario.
Inspect its individual resource and tool checks even when the missing prompts endpoint fails.
Keep `server-stateless` unpinned so a missing diagnostic tool cannot hide discovery or
subscription regressions. Report untestable fixture checks separately. The script also runs
standard header validation and both mandatory Skills scenarios individually without exclusions.

## Baseline (`baseline.yml`)
Captured 2026-06-07: **8 passed / 24 failed**, the 24 all intentional.
- **Passing (8):** server-initialize, ping, tools-list, server-sse-multiple-streams (2), resources-list, dns-rebinding-protection (2).
- **Pinned failures (24):** the `tools-call-*` conformance-fixture-tool scenarios (a production server doesn't ship test fixtures) + unadvertised capabilities (logging, completion, elicitation, resources-read, prompts). See the comments in `baseline.yml`.

One real bug was found and fixed during the first run: `ping` returned
`-32601 Method not found` (it MUST return `{}`) — fixed in commit `6935ee9`.

## CI
`.github/workflows/conformance.yml` runs this on **stock GitHub-hosted runners**
(`ubuntu-latest`) — no docker image, no self-hosted runner. A `build` job builds
the plugin once; a `conformance` job then runs against the latest **EDT 2026.2**
(currently 2026.2.2), and the [`setup-edt`](../../.github/actions/setup-edt/action.yml)
composite action materializes Eclipse + 1C:EDT of that version (from the public p2
via `p2 director`) + the built plugin and boots EDT headless under Xvfb, so the
conformance client can hit the local `:8765`. Protocol-only conformance needs no
EDT project and no 1C platform license, so it runs unattended in the cloud.

All CI runs on the latest EDT (2026.2: Eclipse 4.38 / Java 25); compatibility with
earlier versions is not guaranteed. The gate stays parameterized by EDT version (a thin
`conformance-2026.2.yml` caller), so the next EDT is a one-line change; EDT version ⇄
Eclipse base ⇄ JDK is one tuple.

The headless-EDT boot is new — the first real CI run validates it end-to-end (the
job uploads the EDT log as an artifact for diagnosis). Until it's confirmed green,
also run the gate locally per the dev loop (see the `edt-mcp-ready-to-deploy` skill).

The repo shows a **MCP Conformance** badge (README) reflecting the latest run.
