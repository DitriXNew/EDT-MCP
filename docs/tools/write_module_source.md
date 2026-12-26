# write_module_source

Create or edit BSL source, or remove a blank object/manager module. Edit in blocks, not the whole module: searchReplace, line or method modes, several in one call with edits; create writes only a missing or blank module. Returns the module's EDT markers and newMarkers. Look for an existing method first: semantic_search when its index is ready, else search_in_code. Returns a jobId when not finished within waitSeconds; poll get_job_status, do not repeat the call. Parameters and examples: get_tool_guide('write_module_source').

Skills: `edt-bsl-code`, `edt-module-address`: load one by name, or resources/read `skill://<name>/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required) |
| fqn | yes | string | Object that owns the module, e.g. 'CommonModule.Calc', 'Catalog.Goods', 'Catalog.Goods.Form.ItemForm', 'Configuration'. |
| moduleType | — | string | One of Module, ObjectModule, ManagerModule, RecordSetModule, ValueManagerModule, CommandModule, ManagedApplicationModule, OrdinaryApplicationModule, SessionModule, ExternalConnectionModule; Russian names accepted. Omit when the object has only one module. |
| fromFqn | — | string | Copy source: the object that owns the module, as fqn. |
| fromModuleType | — | string | Copy source module, as moduleType; omit when its object has only one. |
| source | — | string | BSL source to write: the new text for searchReplace and the line modes, text to add for append, exactly one complete method for a method mode, the module for create. Required unless fromFqn, deleteMethods, deleteLines, deleteModule or edits. |
| fromProjectName | — | string | Another open project to read fromFqn from instead of projectName. |
| methodNames | — | array | Methods to copy (with fromFqn: modes append (default), insertBefore, insertAfter, create of a missing or blank module) or delete (mode=deleteMethods), up to 100. |
| oldSource | — | string | Fragment to find and replace; required for searchReplace (must match exactly once, at most 500 characters: change a larger block with replaceLines) and replaceAll (every whole-word occurrence). |
| mode | — | string (one of: searchReplace, replaceLines, insertLines, deleteLines, replaceMethod, insertBefore, insertAfter, deleteMethods, append, create, replaceAll, deleteModule) | Write mode (default searchReplace). replaceLines/deleteLines take startLine..endLine, insertLines takes afterLine (0 = top): 1-based lines of the module as read. A text or line edit stays inside one method or outside all; add, remove or replace whole methods with the method modes. create writes a missing or blank module. |
| methodName | — | string | Existing anchor method; required for replaceMethod, insertBefore, and insertAfter. |
| startLine | — | integer | First line (1-based) for replaceLines and deleteLines. |
| endLine | — | integer | Last line (1-based, inclusive) for replaceLines and deleteLines. |
| afterLine | — | integer | insertLines: the line the source goes after, 0 for the top. |
| edits | — | array | Several block edits of this module in one call, 1..50: each {mode, ...its own arguments}; every position refers to the module as read, all or nothing, with expectedHash. Without a top-level mode or edit arguments. |
| skipSyntaxCheck | — | boolean | Skip blocking block-balance and duplicate-method-name checks (default false). |
| syntaxErrors | — | string (one of: new, all, none) | EDT parser errors after writing: new (default), all, none (parser not checked). Independent of skipSyntaxCheck and awaitMarkers; semantic checks use get_project_errors. |
| normalizeInvalidCharacters | — | boolean | Replace forbidden dashes/minus with '-', no-break space with space and drop soft hyphen in supplied code/comments (default true). String literals are never changed; retained characters are reported in keptInvalidCharacters. false writes source as sent. |
| expectedHash | — | string | Lost-update guard: the hash from the read that produced your edit; a module changed since is refused. Required for edits, the line modes, replaceMethod, insertBefore, insertAfter, deleteMethods, deleteModule. |
| awaitMarkers | — | boolean | Wait for EDT's validation and return the module's markers (default true); false returns at once. |
| rejectOnNewMarkers | — | string (one of: none, errors, major, all) | Undo the write when it adds EDT markers of this severity or higher to the module: errors (ERRORS/BLOCKER/CRITICAL), major (+MAJOR), all. Default none, or the Preferences setting. Needs awaitMarkers. |
| waitSeconds | — | integer | Per-call wait before a jobId is returned, default 20, 0 to 45. |

## Guide
Edit one BSL module of a metadata object in blocks, with syntax validation and lost-update guards.

## When to use

Edit in blocks, never by rewriting the whole module; several block edits of one module go in ONE call with `edits`.
- `searchReplace` (default): replace a fragment of up to 500 characters.
- `replaceLines` / `insertLines` / `deleteLines`: change, add or remove lines by number (from `read_module_source`).
- `replaceAll`: replace every whole-word occurrence of a name or fragment in the module, e.g. a renamed variable or a called procedure.
- `replaceMethod`: replace one complete procedure/function.
- `insertBefore` / `insertAfter`: add a complete procedure/function next to an anchor.
- `append`: add code at the end.
- `deleteMethods`: delete named procedures/functions.
- `create`: write a module that does not exist yet or is blank; the only mode that creates a file.
- `deleteModule`: remove a blank object/manager module file, without removing its metadata owner.
- `fromFqn` + `methodNames`: copy named methods from another module without sending their text (see Moving methods between modules).

## Targeting the module

`fqn` names the object that owns the module: `Document.MyDoc`, `CommonModule.MyModule`, `Document.MyDoc.Form.ItemForm` (a form module), `Catalog.Goods.Command.Print` (a command module), `CommonForm.Login`, `Configuration`. `moduleType` names the module (`ObjectModule`, `ManagerModule`, `RecordSetModule`, `ValueManagerModule`, `CommandModule`, `Module`, the application/session modules of `Configuration`; Russian names accepted); omit it when the object has only one module. A multi-module object without it, or a kind the object does not have, is refused with the object's kinds. `modulePath`, `objectName`, `formName`, `commandName` and `fromModulePath` are retired and refused.

## Parameter details

| Param | When | Notes |
|---|---|---|
| `projectName` | always | EDT project name. |
| `fqn` | always | the module's owner; see Bilingual. |
| `moduleType` | multi-module owner | the module kind. |
| `source` | unless fromFqn, deleteMethods, deleteLines, deleteModule or edits | the BSL to write (max 500000 chars); exactly one complete method for a method-targeted mode. |
| `fromFqn`, `fromModuleType` | to copy methods | the source module, addressed like `fqn` + `moduleType`, of the same project or of `fromProjectName`; replaces `source`. |
| `fromProjectName` | optional, with fromFqn | another open project (an extension, the base configuration) the source module is read from; never written. |
| `methodNames` | with fromFqn or deleteMethods | array of up to 100 method names, each once. |
| `oldSource` | mode=searchReplace or replaceAll | searchReplace: must match exactly once, at most 500 characters; replaceAll: every whole-word occurrence is replaced. |
| `mode` | optional | `searchReplace` (default; `append` with fromFqn), `replaceLines`, `insertLines`, `deleteLines`, `replaceMethod`, `insertBefore`, `insertAfter`, `deleteMethods`, `append`, `create`, `replaceAll`, `deleteModule`. |
| `methodName` | method-targeted modes | existing unambiguous method anchor; REQUIRED. |
| `startLine`, `endLine` | replaceLines, deleteLines | 1-based, inclusive, lines of the module as read. |
| `afterLine` | insertLines | the line the source goes after; 0 = the top. |
| `edits` | several edits of one module | array of 1..50 `{mode, ...}` items, each with only its mode's arguments; see Block edits. |
| `skipSyntaxCheck` | optional | default false; skips blocking block-balance and duplicate-name guards only. |
| `syntaxErrors` | optional | `new` (default), `all`, `none`: synchronous EDT parser report; independent of skipSyntaxCheck/awaitMarkers. |
| `normalizeInvalidCharacters` | optional | Code/comments only; default true. See Forbidden characters. |
| `expectedSource`, `overwrite` | deprecated `replace` | offered only while the whole-module overwrite is on (see Lost-update guards). |
| `expectedHash` | any mode | cheap lost-update guard; REQUIRED for edits, the line modes, replaceMethod, insertBefore, insertAfter, deleteMethods and deleteModule. |
| `awaitMarkers` | optional | default true: wait for EDT's validation and return the module's markers (see EDT markers of the written module); false returns at once without reading them. |
| `rejectOnNewMarkers` | optional | `none`, `errors`, `major`, `all`: undo the write when it adds markers of that severity or higher (see Rejecting writes that add markers). Default `none`, or the Preferences setting. Needs `awaitMarkers`. |
| `waitSeconds` | optional | default 20, 0..45: how long the call waits before it answers with a `jobId` (see Long writes). |

## Forbidden characters

`normalizeInvalidCharacters=true` replaces forbidden dashes/typographic minus with `-`, no-break space with
space, and drops soft hyphen. It changes only the `source` you supply:

| Text position | Default true | false |
|---|---|---|
| Code, preprocessor lines and annotations | Normalize | Keep as sent |
| `//` comments, including between multiline string parts | Normalize | Keep as sent |
| Double-quoted strings, including `\|` continuations and escaped `""` | Keep as sent | Keep as sent |
| Single-quoted date literals | Normalize | Keep as sent |
| `oldSource`, other module text, methods from `fromFqn` | Untouched; not reported | Untouched; not reported |

This is the only automatic character edit; it preserves string data. EDT markers are never fixed
automatically: call `apply_quick_fix` explicitly. The parameter's name, type and default remain unchanged.

- `normalizedCharacters`: counts of replacements, present only when something was replaced.
- `keptInvalidCharacters`: full counts of supplied forbidden characters kept in strings (or everywhere with
  `false`); `keptInvalidCharacterLines`: at most 20 resulting-module line numbers, ascending.
- A `warning` explains the retained data and lists its lines. Replace unintended no-break spaces yourself
  with `Chars.NBSp` / `Символы.НПП` where appropriate. With `false`, the warning names that opt-out.
- Every mode uses the resulting module's literal context, including existing text before an append/insert
  and a method's attached documentation/annotations. Removed soft hyphens are accounted for when recognizing
  comments and continuation pipes. Unclosed/uncertain strings are preserved through the supplied tail.
  `replaceAll` refuses a final contextual no-op; equal raw fragments are allowed when
  normalization changes code or comments. An unchanged code occurrence does not hide a changed string occurrence.
- These fields concern supplied text only, preserve `status: success`, and do not affect marker rejection
  or rollback. Line-ending normalization and the final newline follow Gotchas below.

## Forms, commands and nested owners

A form module is the `Module` of the form: `fqn=Document.MyDoc.Form.ItemForm` or `fqn=CommonForm.Login`. A command module is the `CommandModule` of the command: `Catalog.Goods.Command.Print` or `CommonCommand.Print`. A form of an external data source Table, Cube or DimensionTable is addressed the same way: `ExternalDataSource.E.Table.T.Form.F`, `ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.F` (Russian tokens too). A module is created only for a form that exists; for a missing form nothing is written. A form's `BaseForm` module has no address and cannot be written here.

## Modes

- `searchReplace` (default): finds `oldSource` and replaces it with `source`. `oldSource` is REQUIRED, at most 500 characters (`source` has no such cap), and must match EXACTLY ONE location — zero matches or multiple matches are rejected with a steer to read again / give a larger fragment. A larger block goes through `replaceLines`. The match runs on the raw file content (trailing newline preserved), so a fragment ending at EOF including its final newline is found. The file must already exist.
- `replaceLines` (`startLine`..`endLine` become `source`; an empty `source` removes them), `insertLines` (`source` goes after `afterLine`, 0 = top) and `deleteLines` (`startLine`..`endLine`, no `source`): 1-based lines of the module as `read_module_source` numbers them, so `expectedHash` is REQUIRED.
- `replaceAll`: replaces EVERY whole-word occurrence of `oldSource` with `source` (empty `source` deletes them).
  Matching is literal and case-sensitive on the same text as `searchReplace` and `search_in_code`;
  left to right, non-overlapping, and replacement text is never scanned again. At each identifier edge,
  no letter (any script), digit or `_` may touch the match: `OldName` matches `OldName.Run()`, `(OldName)`
  and `OldName;`, never `OldNameX`, `XOldName` or `Old_Name1`. `Old.Run(` checks only its identifier edge.
  Comments and string literals ARE replaced. BSL ignores case, so other-case whole-word spellings are
  REPORTED in `warning` and left unchanged; repeat the call with that spelling for the same identifier.
  `replacements` counts matches; `replacedLines` lists their lines BEFORE the write, ranges collapsed,
  at most 40 entries then `(+K more)` lines. No match is an error naming longer identifiers and other cases.
  Equal fragments are refused only when the final contextual result is unchanged
  (normalization and line endings included).
  Equal raw `oldSource` and `source` are allowed when normalization changes an occurrence in code or comments.
  `methodName`, `methodNames`, `fromFqn`, `expectedSource` and `overwrite` are refused.
  `expectedHash`, syntax and repeated-method-name checks apply as in every mode; creating a duplicate is refused.
  The file must exist; the normalized result, including written line delimiters, is bounded at 10,000,000 characters.
- `create`: writes `source` as a module that does not exist yet (parent folders created) or is blank. A module that holds code is refused: edit it in blocks.
- `replace` (deprecated): rewrites a whole module. Offered only while the whole-module overwrite is on (Preferences, Tools, write_module_source, or `EDT_MCP_WHOLE_MODULE_OVERWRITE=on`); off, it is not in the schema, still creates a missing or blank module like `create`, and is refused over code.
- `append`: adds `source` to the end of an existing file; a method in it is spaced as an insert is.
- `replaceMethod`: replaces the complete `methodName` definition. Its span includes the contiguous `//` documentation and `&...` annotations/directives immediately above the declaration. `source` must declare exactly one complete procedure/function with the same name AND the same kind; a rename is rejected, and so is turning a Function into a Procedure or back - callers of a Function consume its return value, and the block-balance check cannot see the difference.
- `insertBefore`: inserts the one complete method in `source` before the anchor's documentation/annotations, never between an annotation and its declaration - a blank line between them does not detach the directive.
- `insertAfter`: inserts the one complete method in `source` after the anchor's complete terminator.
- `deleteMethods`: deletes every method named in `methodNames`, each with its documentation/annotations; the blank lines at each seam collapse to one. `expectedHash` is REQUIRED; regions stay, even empty ones.

- `deleteModule`: remove an existing `ObjectModule` or `ManagerModule` file owned by a configuration or extension object. Pass only the module address (`fqn` + `moduleType`) and `expectedHash` from `read_module_source`. It accepts empty or whitespace-only files, including a UTF-8 BOM. It refuses comments, directives, code, adopted and external objects, and other module types (including forms). Close the module and its owning editor in EDT first. EDT's destructive-operation confirmation applies in the workbench. Success has `deletedFile: true`, not a new content hash.

Both insert modes keep exactly one blank line between the inserted method and each neighbour, including comments and preprocessor boundaries. Blank lines at the edges of `source` and at the insertion point are collapsed, with none at a module edge. Method bodies, attached documentation/annotations and preprocessor lines are kept. `replaceMethod` does not normalize spacing.

For all three method-targeted modes, `methodName` and `expectedHash` are REQUIRED. The anchor must resolve to exactly one declaration; duplicate declarations in preprocessor branches are rejected as ambiguous. For insert modes, the incoming method name must not already exist anywhere in the module, so a repeated insert is refused instead of duplicating it.

The method parser recognizes `Procedure`/`Function` and `Процедура`/`Функция`, with matching `EndProcedure`/`EndFunction` and `КонецПроцедуры`/`КонецФункции` terminators. A terminator must end on a keyword boundary: identifiers such as `EndProcedureResult` and `КонецПроцедурыРезультат` do not close a method, and a terminator must own its line - `EndProcedure; ModuleValue = Call();` is module-level code after the method, not a method end. An unterminated method is reported incomplete rather than borrowing the next method terminator. Some shapes cannot be addressed by a whole-line scanner at all. The module is REFUSED, naming the line and what to change, rather than edited around the shape: a declaration split across lines, or holding only the keyword with its name on the next line; a parameter list that does not close before the method ends (one WRAPPED onto continuation lines is ordinary formatting and is addressed normally); a method named after a block keyword; a terminator sharing its line with other code; a declaration written after something else on its line; a pragma sharing the declaration line; and a pragma whose arguments do not close on its own line. A whole method written on ONE line (declaration and terminator together) is refused for the same reason.

## Block edits

A text or line edit (`searchReplace`, `replaceLines`, `insertLines`, `deleteLines`) stays inside ONE method - with its documentation and annotations - or outside every method, and every method keeps its declaration and terminator where they were (a replaced terminator line stays the method's last line); otherwise it is refused, nothing written. Adding, removing or moving a method goes through `insertBefore`/`insertAfter`/`append`/`deleteMethods`, a whole method through `replaceMethod`. The rule uses the line scanner of the method modes over text whose string literals (multi-line `|` query texts included) and comments are masked, in both languages. In a module that scanner cannot judge (an unterminated method, a declaration it cannot address) the rule is skipped and the `warning` says why; with `skipSyntaxCheck=true` such a module can be repaired. `skipSyntaxCheck` never skips the rule itself.

`edits` carries several block edits of one module in one call: `searchReplace`, the line modes, `replaceMethod`, `insertBefore`, `insertAfter`, `deleteMethods`, `append`. Every position and anchor refers to the module as read, pinned by one `expectedHash`; the server applies them in module order itself, so their order does not matter. Two edits of one line are refused naming both indexes; insertions at one point go in call order. All or nothing: a failing edit is refused as `edits[i] (mode): ...` and nothing is written. One syntax check, one write, one marker wait; the frontmatter `edits` lists per edit the lines it changed and where they landed. Top-level `mode`, `source`, `oldSource`, `methodName`, `methodNames`, the line numbers and `fromFqn` are refused beside it. One module per call.

Routes for what used to be a rewrite: reorder methods - `deleteMethods` + `insertBefore`/`insertAfter` in one `edits`; the module header or module-level variables - `searchReplace` or the line modes outside methods; a `#Region`/`#EndRegion` around methods - two `insertLines`; an unparseable module - block edits with `skipSyntaxCheck=true`; empty a module - `deleteMethods` (all) + `deleteLines` (the module-level lines) in one `edits`, then `create`, or `deleteModule` for a blank object/manager module.

## Moving methods between modules

For exported methods between common modules in one project, use `move_methods` to preview and update callers in the same operation. After a manual transfer, use `move_methods` with `callersOnly=true`.

For other source and target pairs, transfer the text in two calls.
1. Copy into the target: `fqn` + `moduleType` = target, `fromFqn` + `fromModuleType` = source (same project, or the open project `fromProjectName`), `methodNames` = the methods, e.g. `{projectName:'ExtB', fqn:'Document.D', moduleType:'ManagerModule', fromProjectName:'ExtA', fromFqn:'Document.D', fromModuleType:'ManagerModule', methodNames:['Print']}`. The default mode is `append`; `insertBefore`/`insertAfter` take an anchor `methodName` and the target's `expectedHash`; `create` only writes a module that is missing or blank. The methods arrive in request order, one blank line apart, line for line as in the source (in the target's line delimiter, never character-normalized). The response carries `copiedMethods`, `fromFqn`, `fromModuleType` (+ `fromProjectName` when given), `fromContentHash` (the source's token for the text copied), the target's `contentHash`, and the call that finishes the move.
2. Delete from the source: `projectName` = its project, `fqn` + `moduleType` = source, `mode=deleteMethods`, the same `methodNames`, `expectedHash=<fromContentHash>`. If the source changed after the copy, the deletion is refused, so it removes exactly what was copied. The response carries `deletedMethods` and a `warning` when a deleted method is still called in the source (a text check of unqualified `Name(` calls outside comments and strings).

Both calls are all-or-nothing and refuse, before writing: a name not found, declared more than once (preprocessor branches) or without its terminator; a name given twice; `source` together with `fromFqn`; and, for a copy, the source module itself as the target, a name the target already declares (so a repeated copy is refused), a method inside or crossing an `#If` block (the copy would drop the condition) and a method with an interception annotation (`&Before`, `&After`, `&Around`, `&ChangeAndValidate`; it names a method of the extended module), except into the same module of another extension of the same configuration via `fromProjectName` - there a second interception of one base method that EDT reports as an error (the same kind twice, `&Around` with `&After`/`&Before`) is refused. Calls to the moved methods elsewhere are not rewritten: find them with `find_references`, qualify them (`NewModule.Method(`), then check `get_project_errors`.

## Lost-update guards
If an open editor has unsaved changes in the target module, the tool refuses the write. Save the editor and call `read_module_source` again before retrying.


Concurrent edits between your read and write are caught by:
- `expectedHash` (ANY mode; REQUIRED for edits, the line modes, method-targeted modes, deleteMethods and deleteModule): pass the opaque `contentHash` from your last `read_module_source` / `read_method_source` / `write_module_source`. If the module changed, the write is rejected. Cheapest (a fixed-size token, not the whole file). Omit it when creating a new module, because there is no existing content to match.
- `expectedSource` / `overwrite=true` (deprecated `replace` only): the content you last read, or a forced overwrite. A bare `replace` over code with none of these, or `expectedHash`, is rejected.
All comparisons are `\n`-normalized, so a CRLF/LF-only difference is not a spurious mismatch.

Every successful write of module text answers `contentHash` in its frontmatter: the token of the text it just wrote, equal to what `read_module_source` reports for the module right after. Chain the next guarded edit on it (`expectedHash`) without reading the module again; it goes stale as soon as anything else changes the module. An error with `mutationCommitted:true` carries it too, since that text is written.

## BSL syntax check

`syntaxCheck: passed` means only that the blocking block-balance and duplicate-method-name guards passed;
`syntaxCheckScope` states this in the response. `skipSyntaxCheck=true` skips those guards, not the parser report.

`syntaxErrors` selects synchronous EDT BSL parser diagnostics, without waiting for project markers:
- `new` (default): capture errors before writing, then parse the written text and return only added errors.
  Match by exact message + source-line text, ignoring line/column shifts, with occurrence counts: a second
  identical error is new; a fixed error disappears. Equal removed/added occurrences cancel each other.
- `all`: every parser error in the resulting module.
- `none`: do not invoke the parser; omit `syntaxErrors` and report `syntaxParser: notChecked` explicitly.

Successful markdown frontmatter carries `syntaxErrors: [{"line": 5, "column": 24, "message": "..."}]`
(a YAML list of objects; positions are 1-based), or `[]` when the selection is empty. Parser errors add a
`warning` but preserve the write and `status: success`. `syntaxParser: checked` confirms the report;
`unavailable` with a warning means it could not be collected, never a clean verdict. `deleteModule` has no report.
This is syntax only: unknown references, types and code-style checks are asynchronous and still require
`get_project_errors`. `awaitMarkers=false` skips marker observation, not this parser report. Explicit
`rejectOnNewMarkers` still independently may undo a write based on its marker report.

Before writing, the resulting content is checked for balanced block keywords (Procedure/EndProcedure, Function/EndFunction, If/EndIf, While/EndDo, For/EndDo, Try/EndTry). On error the write is BLOCKED and the errors are returned. Pass `skipSyntaxCheck=true` to force.

In every mode it is also checked for procedure and function NAMES: the 1C platform refuses to load a module that declares one name twice (any case, a Procedure and a Function alike) - every method of the module stops working - and EDT marks it `method-already-defined`. A write that CREATES such a duplicate is BLOCKED, nothing written; the error names the method and its lines. Rename the new method, or change the existing one with `replaceMethod`. Two declarations of one name are allowed in different branches of one `#If` block (`#If Server Then ... #Else ... #EndIf`) - written through the text modes; `insertBefore`/`insertAfter` and a copy refuse any name the module already declares, because the method-targeted modes address a method by its name. What does not block, but comes back in the `warning`: copies in separate `#If` blocks or under different compilation directives (`&AtClient` / `&AtServer`), which may or may not be compiled together; a duplicate the module already had before the write, so an unrelated edit of such a module still goes through; and, with `skipSyntaxCheck=true`, a duplicate written anyway.

## Bilingual (ru/en)

`fqn` (and `fromFqn`) resolves by the object's programmatic `Name`, NOT by its synonym. Only the TYPE token may be bilingual: the English `Document.MyDoc` and its Russian equivalent (the Cyrillic type token plus the SAME programmatic Name) resolve to the same module. Resolve by Name, never by synonym.

## Extension method interception (annotations)

In a configuration EXTENSION you intercept a base module METHOD by writing an annotated procedure. This is plain BSL, so `write_module_source` handles it directly - the annotation passes through verbatim (the syntax check only balances block keywords, it does not touch annotations). This is the METHOD counterpart of the form-EVENT interception that `create_metadata`'s `callType` produces; methods use annotations, events use `form:EventHandlerExtension`.

Annotation over the extending procedure, naming the BASE method in quotes:
- `&Before("BaseMethod")` - run before the base method.
- `&After("BaseMethod")` - run after the base method.
- `&Around("BaseMethod")` - run instead of / wrapping the base method (1C "Вместо"; can call `ПродолжитьВызов`).
- `&ChangeAndValidate("BaseMethod")` - 1C "ИзменениеИКонтроль".

The keywords serialize in ENGLISH on disk (`&Before`/`&After`/`&Around`/`&ChangeAndValidate`); the Russian `&Перед`/`&После`/`&Вместо`/`&ИзменениеИКонтроль` are editor display aliases for the same annotations. Note: the METHOD "Вместо" annotation is `&Around` (a method wrapper), which is distinct from the form-EVENT "Instead" call type (`create_metadata` `callType=Instead`, serialized as the `Override` call type) - methods and events use different mechanisms.

Preconditions for a clean `get_project_errors`:
1. The host extension module must EXIST - adopt the base object/form into the extension first (`adopt_metadata_object`), or create the extension common module via `create_metadata`. `write_module_source` does not adopt the object; writing the module of an adopted object also records that module's state `Extended` when it is `None` (see Modules of adopted objects). `mode=create` can create a missing file, `searchReplace`/`append` need it to exist.
2. The BASE method must exist in the parent configuration with a matching signature.
3. Run `get_project_errors` after writing to confirm the extension method resolved.

## Modules of adopted objects

In a configuration extension, an ADOPTED object's `.mdo` can record a state for each of its modules - `<module>` for a common module, `<objectModule>`, `<managerModule>`, `<recordSetModule>`, `<valueManagerModule>`, `<commandModule>`, `<sessionModule>` and so on for the others - and has that line only once the state is set. When code is added to an adopted module in EDT's UI, EDT records `Extended` there, e.g. `<module>Extended</module>`. EDT's own listener also switches the state from `None` to `Extended` after a module file is written, but only in its model, a few seconds later, and it never saves the `.mdo`.

This tool records the state at once: after writing such a module it switches the state from `None` to `Extended` with EDT's own call, exports the owner's `.mdo`, and reads that `.mdo` back until it carries the state line, for up to 60s counted from the export request - EDT's export queue drains even when EDT fails to write the file, so only the file confirms the export. The export request itself is EDT's own call, the one `create_metadata`, `modify_metadata` and `delete_metadata` make too: it counts toward the 60s but is not cut short, so while EDT keeps it waiting the call waits too. While an earlier `.mdo` read of the project is still running or waiting to run, no other starts - for up to 3 minutes, after which one more may - and the `.mdo` counts as not read back. The response's frontmatter then carries `moduleExtensionState`:
- `switchedToExtended` - the state was `None` and is now `Extended`; the body says so.
- `alreadyExtended` - the state already was `Extended` (EDT's listener may have set it first); the `.mdo` is exported again to match the model and read back the same way. Which of the two values a write reports is a race with that listener, so an export that is not confirmed fails the write either way (below).
- `keptChecked` or `keptNotify` - the state is `Checked` or `Notify`; like EDT's own listener, this tool switches only `None`, so it is left exactly as it is, and the body says so.
- `noExtensionBlock` - the adopted object has no extension block in its `.mdo` (for the extension root, `Configuration.mdo`), so the state cannot be recorded; the body names the object. A root created by EDT's own new-extension wizard, or by `create_project` (which adopts the base's root as that wizard does), has the block; a root made by an earlier version of `create_project` has none, and the body says how to get one.

Each of these is a success: the module text is written. The state is never switched back - emptying the module keeps `Extended`, as in EDT - `Checked` or `Notify` is never overwritten, and a missing extension block is never created. Modules of the extension's own objects and of a base configuration are untouched: their responses carry no key - except for the transient error below, while EDT's model of the extension is not available.

When the step cannot finish, the call returns an error with `mutationCommitted:true`: the module text IS written - do not re-send the original edit. The error names the cause and the fix: EDT's model of the extension was not available - a transient window in which an adopted object cannot be told from an own one, so this error can come for any module of the extension, its own objects included; the step failed; or the state is `Extended` in EDT's model - switched or already - but its `.mdo` export was not confirmed: the `.mdo`, read back, did not carry its line within 60s or could not be read back, or the export could not be scheduled and the `.mdo`, read once if time was left and no earlier read of the project's files was out, was not seen carrying it. The root's ordinary-application module is the exception: EDT does not list it among the properties an extension can extend, so none of these fails a write into it - the body notes it instead. To run the step again, call `write_module_source` on the same module with `mode=append` and an empty `source`: it rewrites the module's current text, line ends normalized (add `skipSyntaxCheck=true` if the module was written with it).

Not covered - these modules are written as text only, so set their state to `Extended` in EDT: the modules of an external data source's tables, cubes and dimension tables, and `Bot`, `IntegrationService` and `WebSocketClient` modules. A recalculation's record-set module has no extension state at all. A form module needs nothing: the form's own state (`<form>Extended</form>`) is set when the form is adopted.

## Examples

Surgical edit (default mode):
```
{ "projectName": "MyProj", "fqn": "CommonModule.MyModule",
  "oldSource": "Return 1;", "source": "Return 2;" }
```

Replace every whole-word occurrence of a name (comments and strings included):
```
{ "projectName": "MyProj", "fqn": "CommonModule.MyModule",
  "mode": "replaceAll", "oldSource": "OldName", "source": "NewName",
  "expectedHash": "<contentHash from read_module_source>" }
```

New form module:
```
{ "projectName": "MyProj", "fqn": "Document.MyDoc.Form.ItemForm",
  "mode": "create", "source": "..." }
```

Several edits of one module in one call (positions refer to the module as read):
```
{ "projectName": "MyProj", "fqn": "CommonModule.MyModule",
  "expectedHash": "<contentHash from read_module_source>",
  "edits": [
    { "mode": "replaceLines", "startLine": 12, "endLine": 14, "source": "\tTotal = Sum(Rows);" },
    { "mode": "insertLines", "afterLine": 2, "source": "Var Cache;" },
    { "mode": "deleteMethods", "methodNames": ["Obsolete"] } ] }
```

Extension method interception (append an annotated procedure to an adopted extension common module):
```
{ "projectName": "MyExt", "fqn": "CommonModule.Calc",
  "mode": "append",
  "source": "\n&After(\"Add\")\nProcedure ext_AddAfter(A, B, Result) Export\n\t// runs after CommonModule.Calc.Add\nEndProcedure\n" }
```

Replace one method using the revision token returned by a read:
```
{ "projectName": "MyProj", "fqn": "CommonModule.MyModule",
  "mode": "replaceMethod", "methodName": "Calculate",
  "expectedHash": "<contentHash from read_method_source>",
  "source": "Function Calculate() Export\n    Return 2;\nEndFunction\n" }
```

Insert a new method before an existing anchor:
```
{ "projectName": "MyProj", "fqn": "CommonModule.MyModule",
  "mode": "insertBefore", "methodName": "Calculate",
  "expectedHash": "<contentHash from read_module_source>",
  "source": "Procedure Prepare() Export\nEndProcedure\n" }
```

## Gotchas

- Every mode but `create` (and the deprecated `replace`) needs an EXISTING file.
- To rename an identifier across several modules: find the modules with `search_in_code`, then one `replaceAll` per module; each answer names its count and lines.
- New BSL files are written with a UTF-8 BOM; existing files keep their BOM state.
- `source` is `\r\n`->`\n` normalized and a module with code always ends with a newline; a module left with no lines (every method deleted) is written empty.
- In an extension, writing the module of an ADOPTED object also switches that module's state from `None` to `Extended` and exports the object's `.mdo`; `Checked`, `Notify` and a missing extension block are left as they are (see Modules of adopted objects).

## EDT markers of the written module

After a successful write (every mode except `deleteModule`) the call waits for EDT to validate the written module
and reports its markers. The wait is bounded: about 10 s in total for the workspace build and for all of the
project's derived data, plus at most one more bounded marker read. Before writing an existing module the
call also reads its markers (one bounded read) and first lets a build or validation that an earlier save left
behind finish (at most about 5 s more); none of it is done while the module file is locked for the write. The build
wait covers the whole workspace's automatic build, so on a busy workspace it can run out the budget. Pass
`awaitMarkers=false` to skip all of it: the call returns as soon as the write is done, nothing is read, and the
frontmatter carries `markersSkipped: true` instead of the keys below.

- Frontmatter: `markerCount` (all markers of the module after the write), `newMarkerCount` (markers the write added), `markersIncomplete` (`true` when EDT's validation was not confirmed finished) and, when incomplete, `markersIncompleteReason`: `validationPending` (not finished within the budget, the model was busy, or builds of other saves kept arriving while the markers were read), `validationUnobservable` (a build ended canceled or failed during the call, the module was saved again after the write, or the state could not be asked), `autoBuildDisabled` (Eclipse automatic build is off, so EDT has not seen the write yet), `checksDisabled` (EDT skips its checks: the project setting `Disable massive checks computation`, or `-DdisableProjectChecks`; new errors are unknown, so `newMarkerCount` is absent unless a new marker appeared, and `newMarkerCheck` is `undecided`), `readFailed`, `uiThread` (the call came in on EDT's UI thread through the in-process bridge, so nothing was awaited or read).
- Body: the sentence `EDT validation of the written module finished: N markers (M new).`, then a `New markers`
  table and a `Markers` table (Severity, Check, Line, Message; most severe first, at most 20 rows each). Counts are
  complete even when the tables are capped; use `get_project_errors` with `modules` for the full list.
- `New markers` are matched by `checkId` + `message` as a multiset against the module's markers read just before the write; the line number is not compared, because the edit shifts lines. Being a multiset, a marker the edit removed and a marker the edit added with the same `checkId` and `message` cancel each other: neither is reported. A marker the edit fixed is in neither table. A message that quotes a line or a name the edit changed reads as one fixed marker plus one new one.
- `newMarkerCount` is absent and the sentence says the new ones are unknown whenever the markers before the write are not known for certain: they could not be read, EDT had not finished validating an earlier save (or that save's build was canceled or failed), automatic build is off, the module file is out of sync with the disk, or - after that earlier build was waited for - the module changed or anything else in the workspace was saved or built before the write. `Markers` is still reported.
- `markersIncomplete: true` means an empty or short list is NOT clean: re-check with `get_project_errors` `modules`.
- The write is never blocked or rolled back by markers unless `rejectOnNewMarkers` asks for it. They are the module's own markers only; problems the edit causes in other modules or objects are not included.
- Three things cannot be told apart from this write, and `newMarkers` can then include markers that belong to another save: a build that was canceled or failed before the call began, a save still in progress at the moment of the write, and a save that lands while the call waits for the validation (Eclipse validates them all in one workspace build).

## Rejecting writes that add markers

`rejectOnNewMarkers` makes the write conditional on the markers it adds. After the write the call reads the module's markers as above; if the write added a marker at the chosen level or higher, the module is restored to the text it had before the call and the answer is an error. Levels: `errors` (ERRORS, BLOCKER, CRITICAL), `major` (those and MAJOR), `all` (any severity, including none); `none` never undoes. An explicit value of the call wins over the Preferences setting (Preferences, Tools, write_module_source), which is only a default; an explicit `none` turns a Preferences default off for one call. An explicit level other than `none` with `awaitMarkers=false` is refused before anything is written; a Preferences level with `awaitMarkers=false` writes and reports `newMarkerCheck: skipped`. `deleteModule` ignores the parameter.

- Kept: `status: success` as above, plus `rejectOnNewMarkers`, `rejectOnNewMarkersSource` (`parameter` or `preferences`) and `newMarkerCheck: passed` (no new marker at the level or above).
- Undecided: the write is KEPT, with `newMarkerCheck: undecided`, `newMarkerCheckReason` and a `warning` that says to check `get_project_errors` `modules` and fix or revert it yourself. It is never undone on a guess. Reasons: `markersIncomplete` (validation not confirmed finished - see `markersIncompleteReason`), `baselineUnknown` (the markers before the write are not known, so the new ones are not either), `rollbackUnavailable` (the text before the write could not be captured safely).
- Rejected: an error with `status: rejected`, `rollback: done`, `rejectingMarkerCount`, `newMarkerCount` and `newMarkers` (severity, checkId, line, message; most severe first, at most 20). Lines refer to the rejected text. `contentHash` is the hash of the restored text, the same as before the call (a new module has `newFile: true` and no hash: the file and the folders this call created are removed again). A rejected copy left the source module untouched and does not offer to delete its methods. Fix the code and write again, or pass `rejectOnNewMarkers=none` to write it anyway.
- Rollback refused or failed: an error with `mutationCommitted: true`, `rollback: refused` (`rollbackReason`: `moduleChanged` - saved again after the write, `outOfSync`, `moduleMissing`, `workspaceBusy` - not attempted) or `rollback: failed`. The rejected text may still be in the module: read it with `read_module_source` before the next write.
- The rollback restores exactly the bytes the write replaced, and only while the write is still the last revision of the file; it never overwrites text somebody else saved. The rejected text stays in EDT's local history. It does not wait for a new validation: EDT re-validates the restored text in the background, and the answer does not claim the markers are gone - check with `get_project_errors` `modules`.
- Only the module's own markers count. A marker that another save put on this module in the same build can reject your write: if a rejection names a marker unrelated to your edit, look at its check and line and, if it is not yours, repeat the write with `rejectOnNewMarkers=none`. For the module of an adopted object a rejected write does not export the owner's `.mdo`; EDT may still switch the extension state in its model, and the tool never switches it back.
- Between the write and the rollback (up to the wait for validation) the rejected text is visible to readers and the file on disk; do not write the module from another call meanwhile.

## Long writes

The write runs as a background job. Finished within `waitSeconds`, it answers as described here; otherwise the
answer is Markdown with `status: running` and a `jobId`: poll `get_job_status` for the same final answer, do not
repeat the write; `cancel_job` stops it only before the write starts. The write waits at most about 2 minutes for the
module's workspace lock (e.g. held by a build); then nothing is written and the error (`reason: workspaceBusy`,
`busyWith`) names what EDT is busy with. `deleteModule` and calls on EDT's UI thread are not jobs; they wait at most
30 s for the lock (`deleteModule` counted from its consent).

## Vendor support
A configuration on vendor support can lock objects. Writing a module is refused when the object that owns it (a common module, a catalog for its object module, a form for its form module; the configuration for its own modules) or the module itself is locked by its support rule. The file is not touched. The module must belong to `projectName`; another project's module is unreachable. The error names the object and says nothing was changed. The way out is a configuration extension (adopt the object with adopt_metadata_object and change the adopted copy) or the user allowing changes in EDT's support settings; this server never changes support settings. If EDT's support check cannot be answered, the write is refused too. A configuration extension and an external data processor/report project are never under vendor support (EDT applies it only to a configuration's own root).

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
