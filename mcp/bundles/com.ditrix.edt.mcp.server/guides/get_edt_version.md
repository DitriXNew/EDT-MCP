The version of 1C:EDT this MCP server is running inside, as a plain string.

## When to use
- You need to know which EDT release you are driving - for version-specific behaviour, bug reports, or to confirm a setup before running version-sensitive tools.
- As a quick liveness check that the server is attached to a real EDT.

## Parameter details
None.

## What you get
The release, such as `2027.1.0.609`. An EDT assembled from the update site does not name its release: the answer is then the EDT core bundle version, such as `29.0.0.v202612181030` (core 28 is EDT 2026.2, core 29 is EDT 2027.1). Returns `Unknown` if the version cannot be determined at all.

## Notes & gotchas
- For the broader picture (port, protocol version, plugin version, enabled tool counts, render flags) use `get_server_status`, which includes this same EDT version.

## When the version cannot be read

If the EDT version cannot be determined the tool reports it as unknown rather than failing.
