# Release scan

The scan answers one question: which contracts, answers and side effects of the plugin changed between two builds,
and which comparisons could not be completed. It starts a real 1C:EDT with each build, loads the same small 1C
configuration, makes the same reading calls and compares what came back.

It does not know what a right answer is. A tool that was wrong before and is wrong now in the same way is not a
finding: what an answer must hold is checked by the e2e suite (`tests/e2e`).

## What is compared

- **The contract**, from every page of `tools/list`: a tool or a parameter that is gone; a parameter that became
  required or came as required; a type, an enum value or a field taken away; a limit, a pattern or a default that
  changed; an output schema that promises less; annotations. What was only added or reworded is counted.
- **The answers** to the calls of `probes.json`: values, rows, their order, parts of the answer, and the way a call
  ends (an answer, a refusal, a JSON-RPC error, an answer that breaks its own output schema, no answer).
- **What a call leaves behind**: a file of the project that changed, an error entry of the plugin in the EDT log.
- **The server**: it does not start, stops answering or goes down.

New fields and reworded sentences are for information. The values a sentence names, such as numbers, module addresses
or a Java exception, are compared.

JSON is compared as a tree: the new answer must hold all the old one held, with every value in the record it was in. A
new key at any depth is a new field; a value of an old key is compared whole, so a word or a number more in it is a
change. The rows of a list are compared by position. Where EDT gives them in no order of its own (`unordered`), each old
row needs a new row of its own that holds it; in a part of such a list (`page`) only the number of the rows and their
columns are compared. A copy of `structuredContent` in a text is compared with it as it was sent: every type and every id
counts.

Markdown follows the same rule. A new field is a new label, heading, column or labelled item of a list, with all that
stands under a new heading. A sentence is one value, made of the values it names, and so is a block of code, made of its
lines: a first number or line in it, or two of them swapped, is a change, and so is a sentence, a block or an item without
a label more in a section that was there. The level of a heading counts too.

Every build is asked everything twice. What the baseline itself does not repeat is left out where it stands and
counted: one value of one sentence, one field of one row, the order of one table. The next sentence, the other fields
of the row and the other tables are compared as ever. What both answers of the baseline hold is compared too: values,
lines or rows that only changed places must all be there, and any two of them that stand in the same order in both
answers must keep it. Values that changed rows together, such as a line and a column, must still stand in one row.
What only one of the two answers holds, such as a field, a label or a block of code, may be missing, but may not be
another one, and the order of all the others is compared as ever. Two things are known only in part: a list with
another number of rows each time may hold any further row, and a sentence with another number of values each time is
known by its words. A place where only the build under test gives two answers is a finding. If anything differs from
the baseline, the build is scanned once more in a new workspace. Only the same difference in both attempts is a
finding, and a difference of one attempt is listed under `not_compared`; the attempts are never merged into one
status.

## What is not covered

`clean` speaks of the calls in `probes.json`, not of every tool. A tool may be left out for one of these reasons, and
none of them means that the tool is broken:

- **It writes or starts something.** The scan only reads. What such a tool does is checked by the e2e suite.
- **It needs what the machine does not have.** The runner has no 1C platform, so tools that need one are not called.
  Nor are forms rendered: the form editor of EDT needs `libwebkit2gtk-4.0`, which the runner does not have, and without
  it the editor opens in one start of EDT and fails in the next.

One call is covered but may tell a difference that is none: `find_references` with a `limit` gives the first references
the search finds, and in another start of EDT these may be other ones. Both answers of one start are alike, so the scan
cannot see it. Before such a finding is taken for a change, scan the build against itself.

## In CI

The scan is advisory everywhere: a finding or a failed setup is a warning annotation and `result.yaml`, never a red
check. A pull request may change a contract on purpose, and the result simply shows it.

- **On a pull request.** The `scan` job of *E2E 2026.2* (`.github/workflows/e2e-tests.yml`, input `scan`) runs next to
  the shards on the same plugin build and the same cached EDT base. It compares the build of the merge commit with
  the `master` commit the pull request is merged onto. It takes the observation that the push run of that commit
  kept. When there is none, or it was made another way (another scanner, EDT, Java or machine), it scans the plugin
  build of that run, or builds the commit.
- **On a push to `master`.** The same job keeps the observation for those pull requests (artifact
  `release-scan-baseline`).
- **By hand, while a release is being prepared.** Actions → *Release scan* → *Run workflow*
  (`.github/workflows/release-scan.yml`). Both builds are named: a release (`X.Y.Z`) or `master`.

The scanner's own tests run in the same job, not in the blocking *Build*: a scanner that fails them makes the scan
incomplete and stops nobody.

EDT comes from the public update site `edt.1c.ru`, with no account.

## The result

`result.yaml`, the only file of the `release-scan` artifact, also shown in the step summary:

```yaml
scan: {"result": "changes", "run": "...", "head": {"name": "<merge sha>", ...}, "base": {...}, "probes": 338}
changes:
  - {"code": "value-changed", "tool": "list_modules", "probe": "list_modules.limit", "lost": 1, "added": 1}
contract:
  - {"code": "parameter-removed", "tool": "list_modules", "parameter": "nameFilter"}
not_compared:
  - {"code": "not-repeated", "tool": "get_markers", "probe": "get_markers"}
for_information: {"probes_compared": 338, "parameters_added": 2, "descriptions_changed": 1}
complete: true
```

| `result` | Meaning | Exit code of `scan.py` |
|---|---|---|
| `clean` | everything was compared, nothing changed | 0 |
| `recorded` | nothing to compare, the observation is kept (`--record`) | 0 |
| `changes` | everything was compared, something changed in both attempts | 1 |
| `server-failure` | the server did not start, went down or stopped answering at the same call in both attempts | 2 |
| `incomplete` | something could not be compared: `not_compared` says what. What was found is still listed | 3 |
| | the scanner itself failed (the result is `incomplete`), or a wrong option | 4 |

The file says `incomplete` from the moment the job starts and is replaced only at the end, so a job that was cancelled
or ran out of time does not pass for a clean one. The last line is `complete: true`: without it the file was cut short.

A result holds reason codes, tool, parameter and probe names, versions, counts and digests, and nothing else: no
answers, paths, exception texts or log lines. The same goes for the log of the job, and the kept observation holds
digests in place of texts and values (`scanner/publish.py`, `scanner/compare.py`). To see the answers behind a finding,
run the scan on your machine with `--evidence`.

## On your machine

Python 3.9 or newer, standard library only.

```text
python tests/release_scan/scan.py --edt <EDT folder> --head 2.34.1 --base 2.33.1
python tests/release_scan/scan.py --edt <EDT folder> --head <p2 folder or zip> --base <another one> --evidence <folder>
python tests/release_scan/scan.py --help
```

`--evidence` keeps the raw answers and logs of every attempt: `<folder>/<attempt>-<head or base>/<turn>_<probe>.json`.
They are not filtered; do not publish them.

On Linux x86_64 `--edt` can be left out: the scanner downloads EDT into `tests/release_scan/cache`. The plugin is
installed into a copy of EDT, never into the given folder. EDT runs on a workspace, a home folder and a port of its own.

## What the scan may do

- It calls a tool only when the build itself declares it read-only, or when the arguments are known to make the call a
  read (`harness.READ_ONLY_MODEL_ACTIONS`, `MIXED` in `observe.py`). The only write is the import of its two projects.
- Before that it makes the server write a token into its log and looks for it in the log of its own workspace, so the
  calls cannot reach another EDT.
- EDT is started without `EDT_MCP_DESTRUCTIVE_CONSENT` and without any token of the job.

## Files

| File | What it is |
|---|---|
| `scan.py` | the run: baseline, attempts, verdict |
| `observe.py` | asks one EDT everything, through `tests/e2e/harness.py`; a process of its own |
| `probes.json` | the calls, as data |
| `ci.py` | begins and finishes the result in a workflow |
| `scanner/collect.py` | one attempt: starts EDT and `observe.py`, stops both when they hang |
| `scanner/answer.py` | takes an answer apart into digests: JSON and Markdown alike become a tree |
| `scanner/compare.py` | compares two observations |
| `scanner/publish.py` | the only way out: lists of what may be written |
| `scanner/edt.py`, `scanner/release.py` | starting EDT; installing EDT and the builds |
| `scanner/fixture.py`, `scanner/fixture.sha256` | the reference configuration and the list of its files |

To add a call, add a line to `probes.json`: an `id`, the `tool` and its `args`, and no expected answer. `form` and
`varies` name what EDT itself answers differently from run to run; `Reader.read` in `scanner/answer.py` explains them.
Scan one build against itself before committing: the result must be `clean`.

A change to the scanner, the harness or the fixture makes kept observations unusable, and the baseline build is
scanned again. After a deliberate change of the fixture run `python tests/release_scan/scanner/fixture.py`.

```text
python -m unittest discover -s tests/release_scan -p "test_*.py"
```
