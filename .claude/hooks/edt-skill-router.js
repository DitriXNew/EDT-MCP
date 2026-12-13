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

  const input = data.tool_input || {};
  // Edit/Write use file_path; some tools may carry path/notebook_path.
  const raw = input.file_path || input.path || input.notebook_path || '';
  if (!raw) process.exit(0);

  const p = String(raw).replace(/\\/g, '/'); // normalize Windows separators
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
  const inAssociations = /\/(tags|groups)\//.test(p);
  const inE2eTests = /\/tests\/e2e\//.test(p);
  // Adding/removing a tool touches the registrar and (for new EDT API) the MANIFEST — the
  // strongest, lowest-noise signal that the full add-a-tool checklist applies.
  const isToolWiring = /^BuiltInToolRegistrar\.java$/.test(base) || /^MANIFEST\.MF$/.test(base);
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
    review.push('integer from JSON: JsonUtils.parseIntegralInt / parseIntegralLong (section 1)');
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
    if (inAssociations) {
      tips.push('tags/* and groups/* must share a common base, not diverge — change both in sync until the shared base exists; see /edt-mcp-architecture');
    }
    if (isToolWiring) {
      tips.push('adding/removing a tool? follow the WHOLE checklist — use /edt-mcp-new-tool (class+schema+getGuide, registry, MANIFEST Import-Package, the unit + e2e coverage ratchets, golden regen, README, and the compile→Opus→redeploy→live contour)');
    }
    if (isYaxunit) {
      tips.push('YAXUnit run/debug — use /edt-mcp-yaxunit (the YAxUnit.cfe engine must be loaded in the infobase; the "tests" extension; applicationId fallback, confirm-preview update_database, jobId polling)');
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
    'EDT-MCP convention reminder for ' + base + ':\n- ' + tips.join('\n- ') +
    '\nDescribe target architecture, not the current duplicated state (refactor in progress; see .devtool/features/).';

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
