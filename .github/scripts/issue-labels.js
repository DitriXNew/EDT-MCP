'use strict';
// Labels from the answers of an issue form (.github/ISSUE_TEMPLATE/*.yml). A form renders each answer under
// "### <label>"; the leading token of a chosen option names the label. Only labels listed here are applied.

// The axes and their vocabulary are the triage rule of discussion #518; prio:, effort: and the flags are set at triage.
const AREAS = new Set(['metadata', 'bsl', 'forms', 'query-dcs', 'infobase', 'roles', 'launch-debug', 'templates',
  'git', 'project', 'protocol', 'ui-settings', 'perf', 'e2e-ci', 'build', 'process', 'workmate']);
const KINDS = new Set(['feature', 'enhancement', 'infra', 'docs', 'research']);
const RISKS = new Set(['data-loss', 'cascade', 'security']);

function sections(body) {
  const answers = new Map();
  const parts = String(body || '').replace(/\r\n/g, '\n').split(/^### /m).slice(1);
  for (const part of parts) {
    const newline = part.indexOf('\n');
    if (newline < 0) continue;
    answers.set(part.slice(0, newline).trim(), part.slice(newline + 1).trim());
  }
  return answers;
}

function tokens(answer) {
  // A multiple-choice answer is the chosen options joined by ", "; options carry no commas.
  return String(answer || '').split(',').map(option => (option.trim().match(/^[a-z][a-z0-9-]*/) || [''])[0]);
}

function labelsFor(body) {
  const answers = sections(body);
  const labels = [];
  for (const token of tokens(answers.get('Area'))) if (AREAS.has(token)) labels.push('area:' + token);
  for (const token of tokens(answers.get('Kind'))) if (KINDS.has(token)) labels.push('type:' + token);
  for (const token of tokens(answers.get('Risk'))) if (RISKS.has(token)) labels.push('risk:' + token);
  return [...new Set(labels)];
}

module.exports = { labelsFor };
