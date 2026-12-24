Read a 1C infobase **event log** (журнал регистрации) WITHOUT a running 1C session, by parsing the raw log files directly with Java. The single tool for "what happened in this infobase" — errors, user actions, document posting, authentication — for diagnostics.

## When to use
- Investigate an error or an unexpected change: filter by `severity=Error` over a period.
- Audit a user's actions (`user`) or a specific event kind (`event` / `eventContains`).
- Trace what a session did (`session`), or find every mention of a metadata object (`metadataContains`).

## How the log is located
Provide **one** of:
- `projectName` (+ optional `applicationId`) — resolves a **FILE** infobase's `<db>/1Cv8Log` directory from the EDT project model. If the project has several infobases, pass `applicationId` (from `get_applications`) to disambiguate; the error lists the candidate ids when it is ambiguous. An extension/external-objects project without applications of its own resolves to its base project's infobase (as `get_applications` shows) and the result carries `inheritedFromProject`; a refusal says whether the project is not linked to a base project, its base project is closed or not loaded, or the base has no applications.
  A **standalone-server** application (`ServerApplication.<Name>`, type `wst-server`) serving a file database is read from `<databaseDirectory>/1Cv8Log` (`infobaseType` `STANDALONE_SERVER`): pass its id as `applicationId`; without `applicationId` it counts as a candidate beside the ordinary infobases, so a project with both kinds (or several of either) is ambiguous and the error lists every id. A server over an RDBMS asks for `logDir`.
- `logDir` — a `1Cv8Log` directory as `<root>/<path>`, read directly. Use it for an **offline / off-host copy** of a log, or for a **SERVER-mode** infobase (the cluster log path is not derivable from the EDT model, so `logDir` is required there). `logDir` overrides `projectName`/`applicationId`.

The resolved directory is echoed back as `resolvedLogDir`, and `infobaseType` reports how it was found (`FILE` / `STANDALONE_SERVER` / `SERVER` / `OVERRIDE`).

## Supported format (v1)
- **Legacy text "ver 2.0"** only: a `1Cv8.lgf` references dictionary plus dated `*.lgp` record partitions (UTF-8). This is the format a FILE infobase writes by default when the log mode is "text".
- A modern **SQLite `.lgd`** log (a directory with a `.lgd` file and no `1Cv8.lgf`) is **not supported yet** — the tool returns an actionable error rather than an empty result (the SQLite driver is not bundled in EDT; deferred to a later version). Switch the infobase's log to text mode, or read the `.lgd` with another tool.

## Filters
- `from` / `to` — ISO-8601 period bounds (`2026-04-01` or `2026-04-01T09:00:00`). Omit either for an open bound. Partitions fully outside the window are skipped without reading.
- `user` — array of user names (exact). JSON array `["Иванов"]` or comma-separated.
- `event` — exact event id/name (e.g. `_$Session$_.Authentication`, `_$Data$_.Post`).
- `eventContains` — case-insensitive substring of the event name (use instead of `event` for a fuzzy match).
- `severity` — array; accepts one-letter `I`/`W`/`E`/`N`, the English words `Information`/`Warning`/`Error`/`Note`, or the Russian `Информация`/`Предупреждение`/`Ошибка`/`Примечание`. Normalised to the one-letter code internally.
- `commentContains` — case-insensitive substring of the event comment.
- `metadataContains` — case-insensitive substring of the metadata **full name** as stored in the log (e.g. `Document.SalesOrder`, or the localized `Документ.ЗаказПокупателя` token on a Russian configuration) — **not** a localized synonym like "Заказ покупателя".
- `session` — session number.

## Pagination
- `limit` — max events returned (default 100, max 1000; clamped, never rejected).
- `offset` — number of matching events to skip.
- `order` — `date_asc` (oldest first, default) or `date_desc` (newest first).

`matched` is the total number of records that passed the filters; `returned` is the size of this page; `scanned` is how many raw records were read. If the scan hits its internal cap, `truncated` is `true` and `matched`/`scanned` are lower bounds — narrow the `from`/`to` window and page through.

**Check `warnings` before trusting an empty or short result.** `newestEventIso` is the date of the newest event in the log files read (ignoring filters) and `logModifiedIso` is the last-modified time of the newest `*.lgp`. `newestEventIso`, `from`, `to` and every event `date` are the infobase's local log time with no time zone, while `logModifiedIso` is the time of the host running EDT with its UTC offset, so do not compare them directly. A window that only partly extends past the end of the log (`from` before it, `to` unset or after it) raises no warning: compare `newestEventIso` with the end of the window you need. `warnings` is a list of strings, present only when something is off: the log ends before the `from` you asked for (1C may not have flushed newer events to disk yet, or `logDir` holds an outdated copy - `matched: 0` then does NOT mean "no errors"); not raised when the newest log file also has an undecodable or cut-off record, as the end of the log is then not established), a log file ends in the middle of a record (`incompleteTail: true`, still being written or truncated), or records could not be decoded (`skippedRecords`). `skippedRecords` and `incompleteTail` appear only when non-zero / true.

## What you get
A JSON result (`structuredContent`):
```
{ "success": true, "resolvedLogDir": "...", "infobaseType": "FILE", "format": "text-2.0",
  "matched": 1234, "scanned": 5000, "returned": 100, "limit": 100, "offset": 0,
  "truncated": false, "newestEventIso": "2026-04-06T12:40:01", "logModifiedIso": "2026-04-06T12:41:10+07:00",
  "events": [ { "date": "2026-04-06T12:34:56", "severity": "E",
                "severityPresentation": "Error", "user": "Иванов", "computer": "PC-01",
                "application": "1CV8C", "event": "_$Data$_.Post", "comment": "...",
                "metadata": "Document.SalesOrder", "metadataUuid": "a1b2c3d4-....",
                "session": 42, "data": "..." } ] }
```

Per-event fields: `severity` is the one-letter code (`I`/`W`/`E`/`N`) and `severityPresentation` its English word (`Information`/`Warning`/`Error`/`Note`). `metadata` is the metadata **full name** as stored in the log (e.g. `Document.SalesOrder`) with its `metadataUuid` — the log does **not** store a localized metadata synonym, so no `metadataPresentation` is emitted. `data` is the event's data value or presentation (a scalar such as an error message surfaces its value; a reference surfaces its caption) and may carry PII; it is omitted when the record has no data.

## PII note
The event log **contains personal data**: user names, computer names, and value presentations in `data`. Treat this output as sensitive. This tool is flagged `returnsInfobaseData`: with PII redaction on (see `get_variables`), its result passes through the redactor. The bundled default rules have no NAME rule for the `user` and `computer` keys, so those come back in plain text unless the value itself matches a content rule (e-mail, phone, document number); to mask them, add a NAME rule for these keys.

## Errors (actionable)
- Neither `projectName` nor `logDir` given → tells you to provide one (points at `list_projects`).
- Invalid `order` → echoes the bad value and lists `date_asc`, `date_desc`.
- Project not found / closed, or infobase ambiguous → names the value and steers to `list_projects` / `get_applications`.
- Resolved directory has no `1Cv8Log` / no `1Cv8.lgf` → names the path that was checked.
- SERVER-mode infobase without `logDir` → asks for an explicit `logDir`.
- SQLite `.lgd`-only log → "not supported" with the reason.

## Notes & gotchas
- Read-only: never opens a session, never touches the model, never mutates the project — pure file read.
- For **validation** problems (errors/warnings on the configuration source) use `get_project_errors` / `get_problem_summary` instead — those are EDT markers, not the infobase runtime log.
