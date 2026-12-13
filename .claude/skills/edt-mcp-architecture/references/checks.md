# Checking a change to the EDT server architecture

Run from the repository root with the JDK and target configured in `docs/building.md`. Build the server first. Use a clean build after moving classes so deleted bytecode cannot introduce phantom edges. The architecture checks read the server bundle under `mcp/bundles/com.ditrix.edt.mcp.server`.

```bash
bash source/compile.sh
mvn -f tools/arch-check/pom.xml test
mvn -f tools/arch-check/pom.xml pmd:pmd
python3 tools/arch-check/pmd_summary.py tools/arch-check/target/pmd.xml
```

## Reading the reports

- ArchUnit checks compiled dependencies. Follow a reported edge back to the importing class. Put shared navigator behavior in `navigator/`, host state in `host/` and live registration in `tools/registry/`. Keep `tags/` and `groups/` independent. Rerun the complete module after moving a dependency.
- PMD checks production sources. Save the report before editing and compare the same rules afterward. Count both the entry point and the classes it now calls, including newly extracted helpers. Check the bundle total and any parsing errors too. A method move can shift findings to a caller.
- Tycho reports compiler diagnostics separately for the server and its test fragment. For a deprecated EDT call, inspect the actual target version and the replacement's behavior under reload. For restricted packages, verify workspace scheduling, refresh and search scope before replacing an operation. Record any remaining platform dependency and the affected scenarios.

## After moving a public method or retiring a tool

Search for qualified calls, static imports, reflective method names, bytecode inventories, source checks and links in Claude skills. Update the owner while preserving what each check proves. Exercise the affected code under Tycho when a test needs the Eclipse workspace or extension registry.

The registrar appends each `*ToolCatalogue` section in listing order and publishes the list once. Keep the tool name, guide, host capability, group, toolset and generated documentation in sync. Follow `edt-mcp-new-tool` for the e2e coverage and live checks. For removals, preserve existing user settings for surviving tools and test the replacement workflow.

```bash
python3 docs/validate_agent_skills.py
python3 -m unittest discover -s docs/tests
python3 -m unittest discover -s tests/e2e/runner_tests
```

These commands check the documentation and test harness. Report live EDT results separately.
