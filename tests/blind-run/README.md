# Blind run

A blind run gives a model that has never seen this server a set of ordinary user tasks
(`prompt.md`). The model works only from the server's instructions, `tools/list`, the
schemas and the answers. Its report shows where the server's own text left it guessing:
a refusal that does not say what to do next, a parameter it could not place, an answer
it misread.

Run it before a release that changes tool descriptions, refusals or the addressing
contract.

## Set up

1. Start a throwaway EDT with the build under test.
2. Import the e2e fixture projects (`tests/TestConfiguration`, `tests/tests`) from a
   COPY, never from this checkout: the run creates and deletes objects.
3. Note the MCP port of that EDT.

## Run

Start the agent in an empty directory outside the repository, so it cannot read the
server's sources, `CLAUDE.md` or the project files.

**Codex** (the server connected as a native MCP client):

```
codex exec -m <model> -s read-only -c 'mcp_servers.edt.url="http://127.0.0.1:<port>/mcp"' \
  -C <empty dir> --skip-git-repo-check -o report.md - < tests/blind-run/prompt.md
```

**Any agent with shell access**: copy `mcp_client.py` into the empty directory. In the
prompt, replace "connected to you as the MCP server `edt`" with the three client commands:

```
python mcp_client.py --port <port> list
python mcp_client.py --port <port> schema <tool>
python mcp_client.py --port <port> call <tool> <args.json>
```

The port also comes from `EDT_MCP_PORT`; the default is 8765. A native MCP client hands the
server's instructions to the model when it connects; here `list` prints them first, under
`SERVER INSTRUCTIONS:`, so tell the agent to run `list` before anything else.

## Rules

- The agent must not read the repository or the project files on disk.
- Run it on at least two different model families. One model's confusion can be its own;
  a point that two families report is the server's.

## Use the report

- Fix each confusing point in the ANSWER or the refusal text first: say what to do next
  where the agent stands. Change a `tools/list` description only when nothing else works,
  and follow the `edt-mcp-tool-descriptions` skill when you do.
- Re-run after the fixes and compare the two reports.
