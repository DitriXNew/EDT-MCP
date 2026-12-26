# Release scan

The scan starts a real 1C:EDT with the plugin installed and calls its MCP tools on a small 1C configuration that the
scanner creates. It checks each answer against what the configuration is known to contain, and compares the result
with a baseline: the `master` commit a pull request is merged onto, or a published release. It looks for these problems:

- a tool, a parameter or an enum value disappeared, a parameter changed its type or became required;
- a check that passed on the baseline fails now, or a failure the baseline did not have (a property that is no
  longer written, a Java error shown to the user, a call that hangs) appears in a tool the baseline already had;
- the reference configuration does not load, so almost nothing could be checked;
- a part of an answer (a JSON field, a front matter key, a section, a table column) disappeared from every answer;
- the server does not start, stops answering, or crashes.

Answers that only got longer or reworded are not problems. They are listed in the report for a person to read.

## In CI

The scan is advisory everywhere: whatever it finds is a warning annotation and `result.yaml`, never a red check.
A pull request may remove a parameter on purpose, and the result simply shows it.

- **On a pull request.** The `scan` job of *E2E 2026.2* (`.github/workflows/e2e-tests.yml`, input `scan`) runs next
  to the shards on the same plugin build and the same cached EDT base. It compares the build with the scan of the
  `master` commit the pull request is merged onto (the first parent of the merge commit). If that scan is missing,
  cut short, or was saved by another version of the scanner (the pull request changes the scanner), the `master`
  build is scanned too: the plugin build of that `master` run, or a build of the commit in the job. The job never
  fails the run, and every caller of `e2e-tests.yml` grants the `actions: read` it asks for.
- **On a push to `master`.** The same job scans the build with nothing to compare and keeps the report for the pull
  requests.
- **By hand, while a release is being prepared.** Actions → *Release scan* → *Run workflow*
  (`.github/workflows/release-scan.yml`). It scans a published version against another, or, with `master` in the
  first field, a build of the current `master` against the latest release before the tag exists. Leave both fields
  empty to scan the latest release against the one before it.

The `release-scan` artifact holds `result.yaml`, `report.html`, `report.json`, `summary.txt` and the log. It is
uploaded whatever the result; if the scanner itself crashed, only the log may be there. The step summary shows
`result.yaml`.

EDT comes from the public update site `edt.1c.ru`, with no account. The 1C platform is not installed, so the scan does
not cover tools that need it.

## The result

`result.yaml` holds only what the build introduced compared with the baseline: no passed checks and no failures the
baseline already has.

```yaml
scan: {"base": "<master sha>", "head": "<pr sha>", "result": "problems"}
broken:  # passed on the baseline, fails here
  - {"id": "module.Цены.list", "tool": "list_modules", "expected": "...", "actual": "...", "problem": "worked before and stopped working"}
lost_fields:  # a part of the answer is gone
  - {"tool": "...", "field": "..."}
contract_changes:  # removed or retyped parameters, lost enum values; may be intended
  - {"tool": "...", "param": "...", "change": "parameter removed"}
not_checked:  # steps that did not run, and why
  - "..."
unstable: []  # the server went down or did not start in time in one run of two
```

A clean scan writes `"result": "clean"` with empty lists, so it differs from a scan that did not run. Every value is
JSON, and JSON is valid YAML, so any YAML reader takes the file and the scanner needs no YAML library.

Every problem is confirmed by a second run of the same build. Some checks depend on timing, and a problem that does
not repeat is not listed. This covers every kind of problem: a failed check, a call that hangs, a check that passed
before and now did not run or was skipped, a lost part of an answer, and a tool or parameter missing from
`tools/list`. A server that went down, or did not start in time, in both runs is in `broken`; in one run of two it is
in `unstable`.

A check that the baseline passed and that now cannot read its answer is broken: a changed answer that the scanner
cannot read is a problem too. With nothing to compare, it goes to `not_checked`.

## Exit codes

CI turns every code into a warning; they matter when the scan is run by hand.

| Code | Meaning |
|---|---|
| 0 | nothing broke |
| 1 | a problem: see the "Problem:" lines in the log |
| 2 | the server did not start, stopped answering, or crashed, in both runs |
| 3 | not everything was checked: nothing broke in what ran, but a part of the scan did not run (a step or the scanner's self-check broke, or with nothing to compare a check could not read an answer) or the build could not be compared (the baseline did not download, or twice did not run to the end or failed the self-check). The map names the reason at the top |
| 4 | the scanner itself crashed |

## Known issues

`known_issues.json` links known failures to their issues (`checks` takes `*` as a wildcard, an optional `actual` is a
regular expression the failure text must match). A linked failure is still reported, but the report shows the link.
Failures that are not linked to an issue get a draft text in `new_issues/`, one file per cause.

## Locally

Python 3.9 or newer, standard library only.

```text
python tests/release_scan/scan.py --edt <EDT folder> --release 2.33.0 --baseline 2.32.1
python tests/release_scan/scan.py --edt <EDT folder> --site mcp/repositories/com.ditrix.edt.mcp.server.repository/target/repository --name local
python tests/release_scan/scan.py --edt <EDT folder> --site <build> --baseline-site <master build> --baseline-name master
python tests/release_scan/scan.py --help
```

On Linux x86_64 `--edt` can be left out: the scanner downloads EDT into `tests/release_scan/cache`. The plugin is
always installed into a copy of EDT, never into the given folder, and a build given by `--site` or `--baseline-site`
is installed again on every run. Reports go to `tests/release_scan/results/<name>/`, with `-quick` added for
`--quick` runs.

The report of a previous release is reused from that folder only if the same version of the scanner saved it. After a
change to the scanner the previous release is scanned again, because the two reports would run different checks. A
report given as `--baseline <file>.json` is used as it is; if it is missing, empty, cut short, or another version of
the scanner saved it, the `--baseline-site` build is scanned instead. Without one, a missing or empty report stops
the scan, and a report cut short or from another version is used with a warning. The scan runs git, and EDT,
without the user's git settings, so options such as commit signing or colours change no answer.

The comparison rules have unit tests that need no EDT; CI runs them in *Build*:

```text
python -m unittest discover -s tests/release_scan -p "test_*.py"
```
