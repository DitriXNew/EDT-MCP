#!/usr/bin/env node
/*
 * EDT-MCP path-scoped skill router (PostToolUse hook).
 *
 * When Claude edits/writes a file under a sensitive area of the plugin, this
 * hook injects a short reminder pointing at the relevant project skill, so the
 * right conventions get loaded even when the skill wasn't auto-discovered by
 * description alone.
 *
 * Mechanism: Claude Code hook matchers filter by TOOL NAME only; file-path
 * scoping is done here in code (reading tool_input.file_path from stdin).
 * The hook only ever emits `additionalContext` — it never blocks a tool call.
 *
 * Registered in .claude/settings.json under hooks.PostToolUse (matcher Edit|Write).
 */
'use strict';

function readStdin() {
  try {
    return require('fs').readFileSync(0, 'utf8');
  } catch (e) {
    return '';
  }
}

function main() {
  let data;
  try {
    data = JSON.parse(readStdin() || '{}');
  } catch (e) {
    process.exit(0); // never block on parse failure
  }

  const input = data?.tool_input || {};
  // Edit/Write use file_path; some tools may carry path/notebook_path.
  const raw = input.file_path || input.path || input.notebook_path || '';
  if (!raw) process.exit(0);

  const p = '/' + String(raw).replace(/\\/g, '/'); // normalize Windows separators
  const base = p.split('/').pop() || '';

  const tips = [];
  if (/(^|\/)(proxy|transport|ipc|history|\.github\/(actions|workflows))\//.test(p) ||
      /Consent|Credential|Secret|PrivatePaths|AllowedRoots|OriginValidator|EndpointProof|GitTool|Workmate|RegexBudget/.test(base)) {
    tips.push('security boundary - use /edt-mcp-security and docs/threat-model.md to check alternate routes, secret sinks and refusal before side effects');
  }

  const inImpl = /\/tools\/impl\//.test(p);
  const isMetadata =
    /\/tools\/metadata\//.test(p) ||
    /Metadata/.test(base) ||
    /Synonym/.test(base) ||
    /Subsystem/.test(base) ||
    /Translation/.test(base);
  const isBslCode =
    /(Module|Method|Symbol|Reference|Definition|ContentAssist|SearchInCode|Query|CallHierarchy|Bsl)/.test(base);
  const inAssociations = /\/(tags|groups|navigator)\//.test(p);
  const isArchitecture = /\/tools\/arch-check\//.test(p) ||
    /\/server\/(host|settings|dispatch|execution|transport|ipc|tools\/(base|registry))\//.test(p) ||
    /^(Activator|EdtServices|McpServer|EdtAccess|Toolsets|HostToolCapabilities)\.java$/.test(base) ||
    /\/server\/utils\/(Form|Metadata|Predefined|Dcs)\w*\.java$/.test(p);
  const inE2eTests = /\/tests\/e2e\//.test(p);
  // Adding/removing a tool touches the registrar and (for new EDT API) the MANIFEST — the
  // strongest, lowest-noise signal that the full add-a-tool checklist applies.
  const isToolWiring = /^(BuiltInToolRegistrar|\w+ToolCatalogue)\.java$/.test(base) || /^MANIFEST\.MF$/.test(base);
  const isYaxunit = /yaxunit/i.test(base);
  const isBuild = /^(compile\.sh|pom\.xml)$/.test(base);

  // Content triggers: the text being written (Edit new_string / Write content), for the defects
  // reviews keep finding. Each names the section of /edt-mcp-code-review that covers it.
  const added = String(input.new_string || input.content || '');
  const isJavaTest = /(^|\/)mcp\/tests\/.*\.java$/.test(p);
  const isJavaMain = /(^|\/)mcp\/bundles\/.*\.java$/.test(p);
  const review = [];
  if (isJavaTest && /\bThread\.sleep\s*\(/.test(added)) {
    review.push('Thread.sleep in a test: force each ordering with latches/seams and assert it was reached; inject the clock (LongSupplier) instead of a wall-clock deadline (section 6)');
  }
  if (isJavaMain && /getMessage\(\)\s*(\.\w+\(\)\s*)*\.(contains|equals|startsWith|endsWith|matches)\s*\(/.test(added)) {
    review.push('classifying by message text: use a type, Refusals.Marker or a PlatformFailures.isXxx predicate (section 4)');
  }
  if (isJavaMain && /\b(AtomicBoolean|compareAndSet\s*\(|CountDownLatch)\b/.test(added) && !/\/utils\/(BoundedJob|Runnables|SharedRelease)\.java$/.test(p)) {
    review.push('a hand-rolled once/release guard? reuse BoundedJob.DeferredCleanup, Runnables.once or SharedRelease (sections 1, 3)');
  }
  if (isJavaMain && /\b(Integer\.parseInt|Long\.parseLong|new BigDecimal)\s*\(/.test(added) && /\b(Json\w*|getAsString)\b/.test(added)) {
    review.push('integer from JSON: JsonNumbers.parseIntegralInt / parseIntegralLong (section 1)');
  }
  if (isJavaMain && /\/tools\//.test(p) && /\bInvocationTargetException\b/.test(added) && /getStackTrace|getCause\(\)/.test(added)) {
    review.push('recognising a platform exception signature: add a PlatformFailures.isXxx(Throwable) (section 4)');
  }
  if (inE2eTests && /isinstance\(\s*\w+\.structured\s*,\s*dict\s*\)/.test(added)) {
    review.push('a structuredContent guard that skips a missing/non-object envelope: require it, then assert the exact fields (section 6, e2e)');
  }

  if (inE2eTests) {
    // e2e test files (Python, tests/e2e/) have names like test_get_module_structure.py
    // that would false-match the Java-plugin rules below, so the e2e tip is EXCLUSIVE.
    tips.push('automated black-box e2e suite — use /edt-mcp-e2e-testing (git-fixture isolation; happy + negative + error-quality; for write-metadata assert BOTH model read-back AND on-disk structure via poll_diff_contains; anti-cheat mutation thinking; full guide: tests/e2e/SKILL.md)');
  } else {
    if (inImpl) {
      tips.push('cross-tool contract — use /edt-mcp-tool-conventions (param naming, ToolResult.error, shared resolvers, schema↔code)');
      tips.push('touching getDescription() or a parameter description? — use /edt-mcp-tool-descriptions (cut the capability index, KEEP the protocol clause and make it imperative; moving a rule to the guide deletes it; A/B it through tests/tool-choice/ before shipping)');
    }
    if (isMetadata || isBslCode) {
      tips.push('1C ru/en correctness — use /edt-mcp-bilingual (synonym keyed by language CODE, resolve by Name, dialect-aware vs literal)');
    }
    if (isArchitecture) {
      tips.push('architecture — use /edt-mcp-architecture and references/checks.md. Check domain owners, caller imports, ArchUnit and PMD across all affected classes.');
    }
    if (inAssociations) {
      tips.push('keep tags/ and groups/ independent. Shared selection and folder contracts belong in navigator/. See /edt-mcp-architecture.');
    }
    if (isToolWiring) {
      tips.push('for tool additions, removals or alias retirement, use /edt-mcp-new-tool. Check the domain catalogue, host capability, groups, toolsets, guides, MANIFEST, coverage, golden snapshot and live tools/list.');
    }
    if (isYaxunit) {
      tips.push('YAXUnit — use /edt-mcp-yaxunit. Use run_yaxunit_tests for reports and debug=true for a launch handle. Poll Pending by jobId and call wait_for_break after the handle arrives.');
    }
    if (isBuild) {
      tips.push('build & validate locally — use /edt-mcp-build-test (compile.sh with JDK 25 + Maven 3.9.x; tests need the p2 target platform; verify the DEPLOYED jar actually carries your change)');
    }
  }

  if (review.length > 0) {
    tips.push('review lens — /edt-mcp-code-review: ' + review.join('; '));
  }

  if (tips.length === 0) process.exit(0);

  const msg =
    'EDT-MCP convention reminder for ' + base + ':\n- ' + tips.join('\n- ');

  process.stdout.write(
    JSON.stringify({
      hookSpecificOutput: {
        hookEventName: 'PostToolUse',
        additionalContext: msg,
      },
    })
  );
  process.exit(0);
}

main();
