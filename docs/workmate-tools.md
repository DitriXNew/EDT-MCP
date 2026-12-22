# Workmate tools and this server

1C:Workmate, the AI assistant built into 1C:EDT, has its own set of tools. EDT-MCP can offer them to an MCP client as
an optional group. This page lists those tools, shows which of them duplicate the built-in tools, describes the
problems and risks we found, and explains what this server does about them.

- [The short version](#the-short-version)
- [The switch](#the-switch)
- [What Workmate has](#what-workmate-has)
- [Duplicates](#duplicates)
- [What only one side has](#what-only-one-side-has)
- [Problems found in Workmate](#problems-found-in-workmate)
- [Risks and what this server does](#risks-and-what-this-server-does)
- [Which set costs less](#which-set-costs-less)
- [Calling the tools](#calling-the-tools)

For questions to Workmate's chat (`ask_workmate`) and the bridge that lets Workmate call EDT-MCP, see
[Workmate bridge](workmate-bridge.md).

## The short version

- The group is **off by default**. It appears only on 1C:EDT 2027.1 or later with Workmate installed.
- One checkbox selects every Workmate tool and turns off the 39 built-in tools they replace, or does the reverse.
- Keep the built-in tools if you need checked arguments, protection of disk locations, and an answer that says whether
  a change has reached the disk. Workmate's tools do not give this.
- Turning both sets on is the most expensive choice for a client that sends the whole tool list with every request.
- Once on, the group is available to **every** client connected to this EDT.

### Versions

| Component | Version |
| --- | --- |
| 1C:EDT | 2027.1.0+609 |
| Workmate bundles `com.e1c.edt.ai*` | 1.1.0.v202612031343 |
| Previous Workmate, used for "new" marks | 1.0.7.v202609241153, shipped with 1C:EDT 2026.2.2 |

Everything about Workmate on this page comes from examining these versions and, where the page says so, from live runs.
A later Workmate may add tools or fix the problems listed here.

## The switch

Open **Window → Preferences → MCP Server → Tools**.

**Use Workmate tools instead of this server's duplicates** changes the other checkboxes on the page:

| Checkbox | Workmate tools | The 39 built-in duplicates | Other built-in tools |
| --- | --- | --- | --- |
| Checked | All on | All off | Not changed |
| Cleared | All off | All on | Not changed |
| Mixed | Any other combination, including both sets on or both off | | |

The checkbox has no setting of its own: it changes the group and the individual tools, and you can still change any of
them before you press **Apply**. Clicking a mixed checkbox selects Workmate. **Clearing the checkbox turns on all 39
built-in tools, including any you had turned off yourself.**

You can also check the **Workmate (files and metadata)** group alone. That adds all of Workmate's tools without turning
off the duplicates. To add one tool, expand the group and check only that tool.

**When the built-in tools stay on.** The choice in the **Tools** tab does not turn off built-in tools in a headless EDT,
or in an EDT started with the `all-tools` launch preset. There, both sets are available at once.

If Workmate is missing, too old or not ready yet, the group is empty and both controls are disabled with the reason.
`workmateStatus` in the answers of `get_server_status` and `list_toolsets` gives the reason only when the group is
turned on; before that it says that the group is disabled.

| Other ways to control the group | Effect |
| --- | --- |
| `EDT_MCP_WORKMATE_TOOLS=1` or `0` on the EDT process | Overrides the saved group switch. Individual exclusions still apply |
| Preference `mcpWorkmateTools` | The saved group switch |
| Preference `mcpDisabledTools` | Individual exclusions, for example `workmate_Glob` |
| A preset chosen in the **Tools** tab, except Custom | Turns the group off and forgets which tools you had excluded. If `EDT_MCP_WORKMATE_TOOLS=1` is set, check your exclusions again |
| A launch preset other than `all-tools` and `custom` | Keeps the group off |

With progressive disclosure on, call `enable_toolset({"toolsets":["workmate"]})` and read `tools/list` again. This only
shows the group; it cannot turn it on.

## What Workmate has

Workmate 1.1.0 registers 35 tools. EDT-MCP forwards 29 of them under the prefix `workmate_`, for example
`workmate_Read`. **New** marks a tool that 1.0.7 did not have.

| Workmate tool | What it does | Forwarded |
| --- | --- | --- |
| `1C_EditMetadata` | Reads and changes metadata through 137 [operations](#operations-of-1c_editmetadata) | Yes |
| `1C_Find` | Finds objects, attributes, forms and code by name | Yes |
| `1C_GetObject` | Returns an object by the id from `1C_Find` | Yes |
| `1c_debug` (new) | Launches applications, controls the debugger, creates and updates infobases; 19 commands | Yes |
| `GetCallHierarchy` (new) | Callers or callees of a BSL method | Yes |
| `GetProfilingHistory` (new) | Results of performance profiling | Yes |
| `GetProjects` | Workspace projects and the current editor | Yes |
| `ImportProjects` (new) | Finds projects in a folder, imports them or removes them from the workspace | Yes |
| `Read` | Reads a file | Yes |
| `Write` | Creates or replaces a project file | Yes |
| `Edit` | Replaces exact text in a file | Yes |
| `Delete` | Deletes a project file | Yes |
| `Glob` | Lists files and folders by pattern | Yes |
| `SearchText` | Searches file contents | Yes |
| `GetMarkers` | Errors, warnings, tasks and bookmarks | Yes |
| `SetMarkers`, `DeleteMarkers` | Create and remove markers | Yes |
| `LocalHistory`, `LocalChanges` | Revisions of a file in the IDE's local history and their differences | Yes |
| `NavigationHistory` | Places the user visited in editors | Yes |
| `GetVisualContext` | What is on the screen now: windows, editors, selection | Yes |
| `GetCommandCategories`, `GetCommands` | List IDE commands. They cannot be run from here | Yes |
| `Skills` (new) | Lists, reads and customizes Workmate's own skills | Yes |
| `Svg` | Checks, saves and previews an SVG picture | Yes |
| `ZipList`, `ZipRead`, `ZipExtract`, `ZipCreate` (new) | Work with ZIP archives | Yes |
| `Execute` | Starts an operating system process | **Never** |
| `Fetch` (new) | Sends HTTP requests from the EDT host | **Never** |
| `JShell`, `JShellSession`, `JShellManual` | Run Java code inside EDT | **Never** |
| `JGit` | Git commands | **Never** |

[Why some tools are never forwarded](#tools-that-are-never-forwarded).

### Operations of `1C_EditMetadata`

Workmate edits metadata with one tool: `operation` names the action, and the other parameters depend on it. Version 1.1.0
has 137 operations; 1.0.7 had 75 and none were removed. Several changes can go in one call as an `operations` array.
Almost all operations change EDT's model inside a transaction, not the text of the `.mdo` files; `createConfiguration` is
an exception (problem 4 below).

| Area | Operations |
| --- | --- |
| Help and inspection | `help`, `inspectObject`, `inspectTemplate`, `inspectForm`, `inspectObjectAccess`, `findUsages`, `listModules`, `recheckObject` |
| Objects | `createObject`, `removeObject`, `renameObject`, `copyObject`, `setObjectProperty`, `setObjectType`, `setScheduledJobSchedule`, `moveSubsystem`, `addObjectCommand`, `removeObjectCommand` |
| Configurations and XML | `createConfiguration`, `removeConfiguration`, `importConfigurationXml`, `exportConfigurationXml` |
| Extensions | `adoptObject`, `updateAdoptedObject`, `setAdoptedPropertyState`, `adoptFormElement` |
| Attributes and members | `addObjectAttribute`, `removeObjectAttribute`, `addTabularSection`, `removeTabularSection`, `addTabularSectionAttribute`, `removeTabularSectionAttribute`, `addEnumValue`, `removeEnumValue`, `addRegisterField`, `removeRegisterField`, `setChildProperty`, `setChildType`, `renameChild`, `setStandardAttributeProperty`, `setAttributeChoiceParameter`, `removeAttributeChoiceParameter` |
| References between objects | `addObjectReference`, `removeObjectReference`, `setContentItemProperty`, `addJournalColumnReference`, `removeJournalColumnReference`, `addDocumentRegister`, `removeDocumentRegister` |
| Subordinate objects and predefined data | `addSubordinateObject`, `removeSubordinateObject`, `addPredefinedItem`, `removePredefinedItem`, `movePredefinedItem` |
| Command interface | `inspectCommandInterface`, `setCommandInterfaceVisibility`, `setCommandInterfaceGroup`, `setCommandInterfaceOrder`, `setSubsystemInterfaceVisibility`, `setSubsystemInterfaceOrder` |
| Forms: structure | `createObjectForm`, `removeObjectForm`, `addFormAttribute`, `removeFormAttribute`, `setFormAttributeType`, `addFormParameter`, `removeFormParameter`, `addFormField`, `addFormGroup`, `addFormButton`, `addFormDecoration`, `addFormTable`, `addValueTableColumn`, `addFormCommand`, `removeFormCommand`, `removeFormItem`, `moveFormItem`, `renameFormElement` |
| Forms: behaviour and appearance | `setFormProperty`, `setFormItemProperty`, `setFormFieldChoiceList`, `setPageTitleDataPath`, `setFormStandardCommandVisibility`, `addFormEventHandler`, `removeFormEventHandler`, `setFormChoiceParameter`, `setFormChoiceParameterLink`, `removeFormChoiceParameter`, `setDynamicListQuery`, `setDynamicListMainTable`, `setFormConditionalAppearance`, `removeFormConditionalAppearance` |
| Templates and data composition schemas | `createObjectTemplate`, `removeObjectTemplate`, `setTemplateQuery`, `setTemplateParameter`, `removeTemplateParameter`, `addTemplateField`, `removeTemplateField`, `fillTemplateFields`, `removeTemplateDataSet`, `inspectTemplateAvailableFields`, `setTemplateTotalField`, `removeTemplateTotalField`, `setTemplateCalculatedField`, `removeTemplateCalculatedField`, `setTemplateDataSetLink`, `removeTemplateDataSetLink`, `setTemplateSettingsVariant`, `setTemplateVariantStructure`, `setTemplateVariantFilter`, `removeTemplateVariantFilter`, `setTemplateVariantAppearance`, `removeTemplateVariantAppearance`, `setTemplateVariantOutputParameter`, `setTemplateVariantOrder` |
| Spreadsheet templates | `addTemplateArea`, `setTemplateCellParameter`, `setTemplateCellText`, `setTemplateCellFormat`, `removeTemplateCellContent`, `mergeTemplateCells`, `setTemplateColumnWidth` |
| Roles | `setRoleRight`, `removeRoleRight`, `setRoleRightRestriction`, `removeRoleRightRestriction`, `setRoleRestrictionTemplate`, `removeRoleRestrictionTemplate` |
| External data sources | `addExternalDataSourceField`, `removeExternalDataSourceField`, `addExternalDataSourceDimension`, `removeExternalDataSourceDimension`, `addExternalDataSourceResource`, `removeExternalDataSourceResource`, `addExternalDataSourceFunction`, `removeExternalDataSourceFunction` |

`{"operation":"help","topic":"<operation>"}` returns the exact parameters of an operation in the installed version.

## Duplicates

A built-in tool counts as a duplicate when a Workmate tool can do its main job. The switch turns off these 39:

| Workmate | Built-in tools it replaces |
| --- | --- |
| `1C_EditMetadata` | `create_metadata`, `modify_metadata`, `delete_metadata`, `apply_metadata_changes`, `rename_metadata_object`, `adopt_metadata_object`, `clone_metadata_object` |
| `1c_debug` | `launch`, `debug_status`, `debug_pause`, `step`, `resume`, `wait_for_break`, `terminate_launch`, `get_variables`, `set_variable`, `evaluate_expression`, `set_breakpoint`, `set_error_breakpoint`, `list_breakpoints`, `remove_breakpoint`, `update_database`, `create_infobase`, `get_applications`, `list_configurations` |
| `Read`, `Write`, `Edit`, `SearchText`, `Glob`, `GetCallHierarchy` | `read_module_source`, `read_method_source`, `write_module_source`, `search_in_code`, `list_modules`, `get_method_call_hierarchy` |
| `1C_Find`, `1C_GetObject` | `get_metadata_objects`, `get_metadata_details` |
| `GetProjects`, `ImportProjects` | `list_projects`, `import_existing_project`, `delete_project` |
| `GetMarkers`, `GetProfilingHistory` | `get_project_errors`, `get_markers`, `get_profiling_results` |

A duplicate is not an exact copy. With the switch on you also lose what only the built-in tool does: for example, the
preview of `apply_metadata_changes` or the content hashes of `write_module_source`. Copying an object into another
project remains possible with `clone_metadata_set`.

**Overlapping tools that stay on**, because Workmate covers only a part of them:

| Built-in tool | What Workmate covers | What it does not |
| --- | --- | --- |
| `dcs` | Queries, fields, parameters, totals, settings variants | XML round-trip of a schema without losses, content hashes |
| `template_content` | Areas, cell text and parameters, format, merges, column widths | Row heights, removing a merge, renaming an area |
| `clone_metadata_set` | Copying one object | A set of objects, copying to another project |
| `find_references` | References between metadata objects | References in BSL code |
| `revalidate_objects` | One object | A list or the whole project |
| `create_project`, `import_configuration_from_xml`, `export_configuration_to_xml` | The basic operation | Explicit control of the dump kind, base project and external objects |
| `git`, `list_git_branches`, `switch_git_branch`, `create_git_branch` | Workmate's `JGit`, which is not forwarded | |

## What only one side has

**Only Workmate:**

- properties and choice parameters of standard attributes;
- the sections panel of the configuration: inspection, visibility and order of subsystems;
- moving a subsystem to another parent;
- adopting a single form element into an extension;
- choice lists of form fields, title data path of a form page;
- a list of roles that grant access to an object;
- the fields available in data composition settings;
- more kinds of generated forms, the `ChangeAndValidate` form event, integration service channels;
- italic, underline and font name in a spreadsheet cell;
- general file and archive tools, creating and removing markers, local and navigation history, SVG;
- copying any kind of top-level object: `clone_metadata_object` supports a fixed list of kinds;
- correcting some mistakes in arguments, and advice after repeated failures.

**Only EDT-MCP:**

- cloning into another project and cloning sets of objects;
- a batch of metadata changes with a preview and an explicit result for every step;
- planning of adopted property states, relinking adopted objects to the base objects with the same names;
- BSL-aware references, edits of one method protected by a content hash;
- form model validation, layout bounds, form and template screenshots;
- semantic search, query validation, quick fixes;
- starting and stopping profiling, infobase sessions, the standalone server;
- tools for three-way configuration comparison and translation, which Workmate 1.1.0 does not list among its own.

Workmate has no MCP server or MCP client of its own, so an MCP client can reach its tools only through a server such as
this one.

## Problems found in Workmate

Problems 10 and 11 were seen on a running Workmate. The others come from examining the installed version and have
not been reproduced, so treat them as things to check, not as proven defects.

| # | Problem | What it means for an agent | What to do |
| --- | --- | --- | --- |
| 1 | After a write, Workmate waits for the export to disk but ignores the result of the wait. It then checks only that the file exists | "Success" does not prove that the change is on disk: the file of an existing object is always there | Read the object again before relying on it, for example with `workmate_Read` or `git diff` |
| 2 | The changed object is not exported explicitly; saving is left to the background export | The file may change some time after the answer | Wait before committing or closing EDT |
| 3 | Validation errors can come together with `success: true`, and the change is kept | A broken object can look like a completed task | Check `marker_count.errors` and `required_next_step` in the answer |
| 4 | `createConfiguration` writes `Configuration.mdo` as text, although the tool says it never does | The usual checks of a model edit do not cover this step | Use `create_project` |
| 5 | `findUsages`, `inspectObjectAccess`, `inspectCommandInterface` and `exportConfigurationXml` are refused on a read-only project | You cannot inspect such a project with them | Use `find_references` for references and `export_configuration_to_xml` for the export. For the other two there is no full replacement |
| 6 | The descriptions of `addObjectCommand` and `setTemplateCalculatedField` mention a `type` parameter that the operations reject | A call written from the description fails | Read `help` for the operation and omit `type` |
| 7 | The check that a form opens waits without a time limit and depends on internal details of EDT | A stuck job can hold the call; an EDT update can turn the check off | Treat a long call as unfinished, inspect the form, do not repeat it |
| 8 | The structure check covers only the command interface of forms | Damage to other command interfaces is not reported | Run `revalidate_objects` (if it returns a `jobId`, wait with `get_job_status`), then read `get_problem_summary` |
| 9 | Repeated failures are counted without the project name | Failures on objects with the same name in two projects are counted together, and the advice may be wrong | Ignore such advice if the projects differ |
| 10 | `createObjectForm` answers with the error `No implementation for IConfigurationDataProvider was bound`, although the form is created. 18 of 18 calls that reached this step, on one computer | An agent repeats the call or reports a failure. In a batch, the later operations do not run | Check with `inspectForm` before repeating |
| 11 | `setTemplateCellFormat` with `bold` fails with `NoSuchMethodError`. 6 of 6 sessions | A cell cannot be made bold; earlier operations of the batch stay applied | Use `template_content` |

**Problems 1–3 matter most.** An answer that says "done" is not proof that the configuration on disk changed or that the
change is valid.

## Risks and what this server does

A forwarded call belongs to Workmate: this server passes on the arguments as they are and returns Workmate's text. That
removes protections which the built-in tools have.

| Risk | Built-in tools | Workmate tools | What this server does |
| --- | --- | --- | --- |
| Reading and writing files outside the project rules | Objects are addressed by project and name. In a windowed EDT, locations outside a project need Allowed roots, see [Security](security.md) | File tools accept absolute paths; Allowed roots are not checked | The group is off by default; every tool can be turned off separately |
| Disk locations, secrets or personal data in answers | Location fields and error messages do not show disk locations; selected infobase data can be masked by a setting. Source code and other project data are returned as they are and can contain paths or secrets | Returned as is, without either protection | The call history does not store the arguments and answers of these calls. The client still receives everything, and Workmate may keep its own logs |
| A change without the user knowing | Consent for destructive tools | The server cannot tell a read from a write | Every call goes through [consent](#consent), reads included |
| Starting programs, running Java, network access | Only through specific tools with their own rules, for example `launch`, `git`, debugging, `ask_workmate`, and semantic search with a remote provider | `Execute`, `JShell*`, `Fetch` do it without such rules | These three are never forwarded, whatever the settings |
| Very large answers | Text is limited to 100,000 characters | This limit does not apply; over stdio an answer is still limited to 16 MiB | Nothing; ask for less, for example with `first_line` and `lines_number` in `Read` |
| Wrong arguments | Checked against the schema before the call | Checked by Workmate | The schema is passed on in full, with all parameter descriptions |
| A write that did not reach the disk | The export is awaited and its result reported: check `persisted` or `persistenceState` | See problems 1–3 | The short description of `1C_EditMetadata` tells the agent to look at errors and at the next required step |
| New tools after a Workmate update | Reviewed before a release | Appear automatically while the group is on | Tools whose names start with `JShell` stay blocked. Other new tools are forwarded with their own descriptions |
| An error reported as success | One error format | Workmate's format | A result that Workmate marks as an error is returned as an error |

**Turn the group on only if you trust every client of this EDT with your files.** The group cannot be enabled for one
client only. Turning off one tool does not block the same action through another: `Write` and `ZipExtract` can both
create files.

### Consent

In a windowed EDT with the default policy, a dialog asks before a call. It shows the tool's name and the length of the
arguments, not what will change. **Allow** covers only this call. An approval for the session and a
saved approval cover the whole tool: for `workmate_1C_EditMetadata` that means all its operations, deletion included.
The **Allow all without asking** policy and `EDT_MCP_DESTRUCTIVE_CONSENT=allow` skip the dialog. A headless EDT always
allows the call.

To allow one tool without a question each time, choose **Ask, except allowed tools** in the **General** tab, select the
tool in the **Tools** tab and check **Allow this destructive operation without consent**.

### Tools that are never forwarded

`Execute`, `Fetch` and every tool whose name starts with `JShell` would give a client the rights and the network of the
machine where EDT runs. `JGit` is left out because this server has its own git tools with their own permission rules.
They are not listed, a call by the prefixed name is refused as an unknown tool, and no setting turns them on.

`ask_workmate` is separate: its direct calls can still run Workmate's own tools, including these. In a windowed EDT it is
off by default; keep it off, and do not use the `all-tools` launch preset, if clients must not have such access. A headless EDT ignores that setting and does not ask
for consent, so give it only to clients you fully trust. See [Security](security.md).

### Descriptions

Workmate's own descriptions take more than 80 KB. A client that sends the whole tool list with every request pays for
them each time. The tool list therefore
carries a short description of each tool this server knows. These descriptions also name the traps that agents fell into during the
test: which operations reject `language_code`, and checking for the form after a failed `createObjectForm`.

The full text is returned by `get_tool_guide({"toolName":"workmate_1C_EditMetadata"})`. A tool added by a later Workmate
keeps its own description.

## Which set costs less

The same tasks were given to the same model with different sets of tools. Success was checked against the project files,
not against the agent's report.

**Setup:** Claude Sonnet 5.6, a small test configuration, no shell and no file tools of its own. Input tokens add up
every request of a task; 89–97% of them came from the prompt cache. Failed calls do not include requests for tools that
do not exist and refusals while EDT was building the project.

**Ten simple tasks** (a catalog, a document, a register, a form with a command, a report, a rename and similar), 20 runs
per row:

| Tools | Solved | Calls per task | Failed calls, all runs | Tokens in the first request | Input tokens per task | Seconds per task |
| --- | --- | --- | --- | --- | --- | --- |
| EDT-MCP | 20 of 20 | 6.6 | 2 | 50k | 308k | 18 |
| Workmate, its own descriptions | 20 of 20 | 7.8 | 7 | 43k | 296k | 20 |
| Workmate, short descriptions | 20 of 20 | 11.5 | 11 | 17k | 238k | 29 |
| **The switch is on** (Workmate instead of the 39 duplicates) | 20 of 20 | 12.2 | 11 | 46k | 516k | 34 |

**Seven hard tasks** (row-level access restrictions, a report with two data sets, a form with a table, a print template,
finding a bug, a delete with references, an object under vendor support), 14 runs per row:

| Tools | Solved | Calls per task | Failed calls, all runs | Tokens in the first request | Input tokens per task | Seconds per task |
| --- | --- | --- | --- | --- | --- | --- |
| EDT-MCP | 14 of 14 | 8.1 | 4 | 50k | 388k | 20 |
| Workmate, its own descriptions | 12 of 14 | 10.6 | 13 | 43k | 321k | 24 |
| Workmate, short descriptions | 12 of 14 | 12.6 | 16 | 17k | 231k | 28 |
| **The switch is on** (Workmate instead of the 39 duplicates) | 14 of 14 | 12.3 | 11 | 46k | 499k | 28 |

- EDT-MCP's own tools need the fewest calls and fail least.
- Workmate's tools alone need fewer tokens, but could not finish the print template because of problem 11.
- With the switch on, the remaining EDT-MCP tools filled that gap: every task was solved.
- Short descriptions cut Workmate's input tokens by 19–28% and cost extra calls.
- Removing all parameter descriptions from EDT-MCP's own tools shortens the first request from 50k to 34k tokens, but
  failed calls grow from 2 to 22 on the simple tasks and from 4 to 9 on the hard ones. The descriptions stay.
- An earlier version of the switch turned off only 7 duplicates and kept Workmate's long descriptions. It needed 701k
  tokens per simple task and 756k per hard task, which is why the switch now covers all 39 duplicates.

**Limits of the test:** one model, a small configuration, two runs per task. Differences of a few percent mean nothing.
Three agents used the same EDT at once, so the seconds are approximate. The full tables are in the
[discussion](https://github.com/DitriXNew/EDT-MCP/discussions/1454).

## Calling the tools

The name is `workmate_` plus Workmate's exact name. Use the parameter names from the tool's schema; many are in
snake_case. Name the project whenever the operation accepts it: the forwarded call carries no chat history from which
Workmate could infer it. The answer comes as text, even when it contains JSON.

1. List the operations: `workmate_1C_EditMetadata` with `{"operation":"help"}`.
2. Read one of them: `{"operation":"help","topic":"createObject"}`.
3. Change something, for example in a disposable configuration:
   `{"operation":"createObject","project_name":"TestConfiguration","object_name":"Catalog.Demo"}`.
4. Look at `success`, `changed`, `target` and `marker_count` in the answer.
5. Confirm that the object exists: `get_metadata_details` when the built-in tools are on, or `{"operation":"inspectObject",...}`.

After consent, Workmate has 300 seconds for a call; your client may stop waiting earlier. Neither a timeout nor a
cancellation undoes work that has started, so inspect the project before repeating the call.

The tools run without Workmate's chat and without signing in to it; creating, renaming and removing a catalog was
checked this way. Some tools can still contact outside services by their own rules.
