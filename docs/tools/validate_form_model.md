# validate_form_model

Check ONE managed form for structural defects: duplicate names or ids, a data path that names no attribute, a button with no command, a handler with no procedure or no event, a missing type-specific extInfo, more than one main attribute. Computed from the model NOW, so it is current right after an edit - unlike get_project_errors, which reports what EDT validated earlier. Also re-reads its Form.form and reports what EDT silently dropped on load, such as an unknown enum literal. Changes nothing. Full parameters and examples: call get_tool_guide('validate_form_model').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required). |
| formFqn | yes | string | FQN of the form to validate (required), as 'Type.Object.Form.FormName' (e.g. 'Catalog.Goods.Form.ItemForm') or 'CommonForm.Name'. |

## Guide
Structural check of ONE managed form, computed from the model as it stands right now, plus a re-read
of its `Form.form` for what EDT dropped while loading it. It changes nothing: no repair, no export,
no write transaction.

### When to use it

After creating or modifying a form, and before handing the form back to a human. A form can be
saved successfully and still be structurally broken — a field whose data path names an attribute
that was renamed, a button whose command was deleted, a handler with no procedure. Those surface
later, when someone opens the form.

The short loop this is built for:

```
modify_metadata … → validate_form_model → read findings → fix → validate again
```

### Parameter details

- `projectName` — the EDT project. Works on a configuration, on an extension and on an
  external-objects project.
- `formFqn` — `Type.Object.Form.FormName` (for example `Catalog.Goods.Form.ItemForm`) or
  `CommonForm.Name`. Bilingual: `Справочник.Товары.Форма.ФормаЭлемента` resolves to the same form.

### What it checks

| code | severity | what it means |
|---|---|---|
| `unnamed-member` | error | A member has no name, so nothing can address it and a second unnamed one is indistinguishable from it. |
| `missing-id` | error | An element has no id; it serializes without an `<id>` and EDT then refuses the form. |
| `multiple-main-attributes` | error | Two or more attributes are flagged `main`; a form carries one or none. |
| `orphan-form-ext-info` | warning | The form root has an ext-info but no main attribute, so it advertises events nothing backs. |
| `missing-auto-command-bar` | error | The form has no root auto command bar. |
| `invalid-auto-command-bar-id` | error | Its id is neither the `-1` sentinel nor a positive id. |
| `duplicate-name` | error | Two members of ONE namespace share a name, so the name addresses neither. |
| `duplicate-id` | error | Two members of one id space share an id. |
| `missing-data-path` / `empty-data-path` | error | A field or table displays nothing. |
| `unresolved-data-path` | error | The path starts with a name that is not a form attribute. |
| `missing-command-reference` | error | A button runs no command. |
| `unresolved-command-reference` | error | Its command is no longer in the model. |
| `invalid-extension-call-type` | error | An extension handler uses `ChangeAndValidate`, which intercepts a method rather than a form event. |
| `invalid-extended-tooltip-type` | error | An extended tooltip is typed anything but `Label`, which the platform rejects outright. |
| `missing-ext-info` / `stale-ext-info` | error | A form root, attribute, or element lacks required ext-info or carries a node that does not match its main-attribute, value-type, or kind pairing. |
| `non-positive-ext-info-size` | error | A field's ext-info holds a size or step of zero where EDT requires a value greater than zero (HTML, spreadsheet, text, formatted or PDF document, chart, Gantt, dendrogram, flowchart, geographical map, calendar, progress bar and track bar fields); the message names the element and the property (`width`, `height`, `step`, ...). EDT reports it unnamed as `form-legacy-emf-check` "The value must be greater than zero". |
| `missing-presentation-flag` | error | A form attribute or attribute column lacks its required `view` or `edit` AdjustableBoolean holder. |
| `empty-command-action` | error | A command has an action but names no BSL procedure to run. |
| `extension-handler-without-call-type` | error | An extension handler does not say how it intercepts the base event. |
| `duplicate-handler-binding` | error | One event is bound twice (with the same call type), so the platform cannot say which to call. |
| `empty-handler-name` | error | A binding - an event handler, or one entry of a command action - names no BSL procedure. |
| `unresolved-event-reference` | error | A binding carries no event reference, or one that does not resolve. |
| `foreign-event-reference` | error | A binding names an event published by another platform type, not by this element. |
| `invalid-form-value-type` | error | A parameter or attribute contains a type EDT's type picker does not offer. For arrays or structures, declare the member without a type (arbitrary, `<valueType/>`). |
| `unavailable-form-value-types` | error | EDT's type picker could not be consulted. Wait for indexing and retry; restart EDT if it persists. |
| `invalid-source-value` | error | `Form.form` holds a value EDT's parser rejects, such as an unknown enum literal; the message names it and the allowed literals. |
| `unreadable-source-content` | error | Another part of `Form.form` EDT could not load (an unknown element, broken XML). |
| `source-load-warning` | warning | EDT's parser warned while loading `Form.form`. |
| `source-not-checked` | warning | `Form.form` could not be re-read (missing or unreadable), so dropped values cannot be reported. |

### The source file

The four `source` codes come from re-reading `Form.form` with EDT's own `.form` parser and the
load options its importer uses, including the project's platform version. EDT's import records these
problems and then discards them: the form loads, and a rejected value silently becomes the default.
The model therefore cannot show them - `get_metadata_details` reports such a property at its default,
exactly like one the file never set. A re-save (`resync_to_disk` with `objects` or `fullExport`, or
any form edit) writes the model back and loses the value for good, so fix the file first. Their
`path` is a file location, `<file>:<line>:<column>`.

### What it deliberately does NOT check

- **Data path segments past the first.** The first segment must name a form attribute (nothing
  binds to a form parameter by data path);
  the rest walk that attribute's own type, and a wrong answer there would be worse than no answer.
- **The `-1` id on the root auto command bar.** That sentinel is what the platform wants: a `0` id
  serializes without an `<id>` element and EDT then flags the form itself.
- **Computed model objects.** The walk is over PERSISTED contents only. A form root also answers
  three computed containments — the whole BSL context, the 22 inferred standard commands and a
  global-command-source marker — none of which anyone authored; judging them would produce a list
  of defects nobody can fix.

### Reading the result

`valid` is true when no finding has severity `error`; warnings do not make a form invalid. Each finding carries a `path` in the same address vocabulary the other form tools use
(`Field.Description`, `Attribute.Object`, `(form)` for the root), and most of them paste straight
into `get_metadata_details` or `modify_metadata`.

Three kinds of finding carry a LOCATION rather than an address, and that is inherent: a table
addition and an additional column have no address in that vocabulary at all, and a duplicate name is
ambiguous by definition — which is exactly what the finding reports. The source-file findings point
into the file instead (see above).

### Not the same tool as `get_project_errors`

`get_project_errors` reports the markers EDT computed earlier, over the whole project, including
BSL. This one computes form structure on demand, for one form, and is therefore current right after
an edit. Use both: they disagree by design.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
