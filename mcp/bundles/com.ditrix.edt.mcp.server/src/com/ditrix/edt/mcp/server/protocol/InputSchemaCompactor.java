/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Drops the prose from a tool's {@code inputSchema} parameters before it is serialized
 * into {@code tools/list}, keeping the SHAPE a call is built from — names, types,
 * {@code required}, {@code enum}, {@code default} — and keeping the handful of
 * descriptions that were measured to be load-bearing.
 * <p>
 * <b>Why this reverses a documented decision.</b> {@link OutputSchemaCompactor} states
 * that {@code inputSchema} is deliberately NOT compacted, because "a parameter's
 * description is what the model uses to build a correct call, and removing it produces
 * malformed calls". That was true as measured for #395: on Haiku, stripping parameter
 * prose made the model invent a {@code metadata} key for the role-rights {@code object}
 * key, invent a {@code type} value shape and invent a designer-era module path.
 * <p>
 * Re-measured on Sonnet 5 over 500 requests ({@code tests/tool-choice/}), the result
 * inverts: with the prose stripped and the shape intact, calls got MORE correct, not
 * less — 7 calls missing a required parameter out of 905, against 22 out of 882 with the
 * full prose. What the enum and the default carry is the call; the paragraph around them
 * is what costs tokens. So the decision is reversed for the parameter surface, on the
 * model bar the plugin actually targets, and the tool {@code description} stays in the
 * Java sources as before.
 * <p>
 * <b>What survives, and why it is an allowlist rather than a rule.</b> A few parameter
 * descriptions state a fact the schema cannot express, and dropping them measurably
 * breaks a request: {@code get_markers.markerKind} is the only place that says a
 * {@code task} marker means a To-do, Fix-me, XXX or HACK tag, and without it "find every Fix-me" stops
 * resolving to {@code get_markers} at all. Those are listed in {@link #KEEP}; every other
 * parameter description stops at this wire boundary and lives on in the sources and in
 * {@code get_tool_guide}. A tool added later is stripped by default, which is the
 * measured-correct default.
 * <p>
 * <b>The walk is structural, not textual</b> — see {@link OutputSchemaCompactor} for the
 * full reasoning: this plugin declares properties literally called {@code type} and
 * {@code items}, so property-map KEYS are never read as schema keywords.
 */
public final class InputSchemaCompactor
{
    private static final String OBJECT_FQNS = "objectFqns"; //$NON-NLS-1$
    private static final String OBJECTS = "objects"; //$NON-NLS-1$
    private static final String OFFSET = "offset"; //$NON-NLS-1$
    private static final String RESPONSE_FORMAT = "responseFormat"; //$NON-NLS-1$
    private static final String EXPECTED_HASH = "expectedHash"; //$NON-NLS-1$
    private static final String CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String NORMALIZE_YO = "normalizeYo"; //$NON-NLS-1$

    /** JSON Schema {@code "description"} key. */
    private static final String KEY_DESCRIPTION = "description"; //$NON-NLS-1$

    /** JSON Schema {@code "properties"} key — the top-level parameter map. */
    private static final String KEY_PROPERTIES = "properties"; //$NON-NLS-1$

    /** JSON Schema {@code "items"} keyword, as a VALUE. */
    private static final String KEY_ITEMS = "items"; //$NON-NLS-1$

    /**
     * Keywords whose value is a MAP of name -> subschema. The map's KEYS are names
     * (never keywords) and only its VALUES are recursed into.
     */
    private static final List<String> SCHEMA_MAP_KEYWORDS = Arrays.asList(KEY_PROPERTIES,
        "patternProperties", "$defs", "definitions", "dependentSchemas", "dependencies"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /**
     * Keywords whose value is a single subschema, or (for the applicator keywords) an
     * ARRAY of subschemas. Both shapes are handled.
     */
    private static final List<String> SCHEMA_VALUE_KEYWORDS = Arrays.asList(KEY_ITEMS,
        "additionalProperties", "contains", "not", "if", "then", "else", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "allOf", "anyOf", "oneOf", "prefixItems"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * Top-level parameters whose description states a fact the schema cannot express, per
     * tool. Keep this list short and justified: each entry is prose paid for on every
     * request of every session.
     */
    private static final Map<String, Set<String>> KEEP = buildKeepList();

    /**
     * Payload parameters whose member schemas are enforced by the server's argument check but not
     * published: on the wire they stay {@code object} / array of {@code object}, and their kept prose
     * states the members. Publishing the members would add about 4 KB to every tools/list for a
     * shape the prose already gives; the check refuses a wrong shape either way.
     */
    static final Map<String, Set<String>> MEMBERS_CHECKED_ON_SERVER = Map.of(
        "modify_metadata", asSet(KEY_PROPERTIES, "rights", "templates", "roleProperties", "content", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "commands"), //$NON-NLS-1$
        "template_content", asSet("template"), //$NON-NLS-1$ //$NON-NLS-2$
        "create_metadata", asSet(KEY_PROPERTIES), //$NON-NLS-1$
        "merge_rules", asSet("decisions"), //$NON-NLS-1$ //$NON-NLS-2$
        "business_process_route_map", asSet("points", "connections")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * Parameter names whose description survives in EVERY tool that declares them, because
     * the description carries the VALUE SHAPE and the schema has no way to express it.
     * <p>
     * {@code modulePath} is the measured case: a plain {@code string} whose only statement
     * of the expected form is the example {@code 'CommonModules/MyModule/Module.bsl'} in its
     * description, repeated across the 12 tools that take it. The 500-request sweep did not
     * catch its removal — there the model planned a {@code list_modules} lookup first, which
     * grades as correct planning — but a live run against a real server did: the agent
     * reported it could not tell whether the value was a file path or a {@code Type.Name}
     * token, and had to spend a discovery call to find out.
     */
    private static final Set<String> KEEP_IN_EVERY_TOOL = asSet("modulePath"); //$NON-NLS-1$

    /**
     * The module-address pairs: a tool declaring BOTH members keeps both descriptions. {@code fqn} is a bare
     * string whose only statement of the owner shape is its example, and the optional kind's description is the
     * only place that says when it may be left out. The pair, not {@code fqn} alone, so the metadata tools'
     * {@code fqn} stays as it is.
     */
    private static final List<List<String>> MODULE_ADDRESS_PAIRS = List.of(
        List.of(McpKeys.FQN, McpKeys.MODULE_TYPE), List.of(McpKeys.FROM_FQN, McpKeys.FROM_MODULE_TYPE));

    /**
     * The value shape that ends every location parameter's text ({@code AllowedRoots}): a bare string whose form is
     * stated nowhere else, so such a description is kept in every tool.
     */
    public static final String LOCATION_SHAPE = "As '<root>/<path>' (headless EDT: any path); root names: get_server_status."; //$NON-NLS-1$

    /** The conflict-policy parameter shared by the launch tools and {@code update_database}. */
    private static final String KEY_EXTERNAL_CHANGES = "externalInfobaseChanges"; //$NON-NLS-1$

    /**
     * The standalone-server port-conflict policy, shared by every tool that can START that
     * server. Same shape of risk as {@link #KEY_EXTERNAL_CHANGES}: a bare string with no enum,
     * so the legal values ({@code cancel} / {@code reassign}), the default and the fact that
     * {@code reassign} makes EDT REWRITE the server configuration live only in its prose.
     */
    private static final String KEY_PORT_CONFLICT = "standaloneServerPortConflict"; //$NON-NLS-1$

    /** JSON Schema {@code "type"} keyword, as a VALUE (never as a property name). */
    private static final String KEY_TYPE = "type"; //$NON-NLS-1$

    /** The {@code "object"} type token. */
    private static final String TYPE_OBJECT = "object"; //$NON-NLS-1$

    /** The {@code "array"} type token. */
    private static final String TYPE_ARRAY = "array"; //$NON-NLS-1$

    private InputSchemaCompactor()
    {
        // Utility class
    }

    private static Map<String, Set<String>> buildKeepList()
    {
        Map<String, Set<String>> keep = new HashMap<>();
        // Routing is required when the job belongs to a non-donor Multi-EDT backend.
        keep.put("get_job_status", asSet(McpKeys.PROJECT_NAME));
        keep.put("cancel_job", asSet(McpKeys.PROJECT_NAME));
        // Scope and defaults are not implied by the parameter types.
        keep.put("semantic_search", asSet("projects", "moduleKinds", "visibility", "includeDeprecated", "hybrid", "sources", "top", McpKeys.LIMIT));
        keep.put("semantic_index", asSet("action"));
        // Opt-in scope, regex exclusion, the parameter a regex requires and byte-limit incompleteness are not structural.
        keep.put("search_in_code", asSet("allOf", OFFSET, "includeTextTemplates", OBJECTS, OBJECT_FQNS, "moduleTypes", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "isRegex", "fullScan")); //$NON-NLS-1$ //$NON-NLS-2$
        // Loose versus exact object scope is not structural.
        keep.put("search_in_dcs", asSet(OBJECTS, OBJECT_FQNS)); //$NON-NLS-1$
        // This opt-in is conditionally required; a bare optional boolean cannot express that.
        keep.put("delete_project", asSet("deleteExternalContent")); //$NON-NLS-1$ //$NON-NLS-2$
        // Successful XML publication replaces the whole destination, including obsolete files.
        keep.put("export_configuration_to_xml", asSet("outputPath")); //$NON-NLS-1$ //$NON-NLS-2$
        // Mode-specific requirements, selection semantics and defaults are not structural in these schemas.
        keep.put("get_profiling_results", asSet("mode", "measurementId", "top", "minFrequency", McpKeys.LIMIT, OFFSET,
            "baseId", "comparedId", RESPONSE_FORMAT, "applicationId"));
        keep.put("manage_profiling_results", asSet("mode", "measurementId", "exportPath", "exportFormat", "importPath"));
        keep.put("manage_tech_log", asSet("mode", "location", "outputPath"));
        keep.put("stop_profiling", asSet("name"));
        // Conditional press arguments and exact-label semantics are absent from scalar schemas.
        keep.put("edt_dialog", asSet("dialogId", "button"));
        // XOR input modes and the method's conditional scope must survive schema compaction.
        keep.put("validate_query", asSet("queryText", "method"));
        // Level address shape and conditional mode semantics cannot be expressed by these scalar schemas.
        keep.put("sort_metadata", asSet("fqn", "mode", "recursive", "items", "direction", "positions")); // NOSONAR sort_metadata parameter name, not the KEY_ITEMS schema keyword
        // They page the CONTENT of an object, and nothing in the schema says they do not count objects.
        keep.put("get_metadata_details", asSet(McpKeys.LIMIT, OFFSET, "right")); //$NON-NLS-1$
        // The only statement anywhere that a 'task' marker means a To-do, Fix-me, XXX or HACK tag.
        // priority sub-filters the TASK family only - a bookmark has no priority, and the
        // combination is rejected. The enum lists high|normal|low with nothing saying that.
        // objects/objectFqns: mutually exclusive, and they differ in matching semantics.
        keep.put("get_markers", asSet("markerKind", "priority", OBJECTS, OBJECT_FQNS)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // Two filters that are mutually exclusive and differ in matching semantics; modules says when its
        // items may leave moduleType out, which the item schema cannot state.
        keep.put("get_project_errors", asSet(OBJECTS, OBJECT_FQNS, "modules")); //$NON-NLS-1$ //$NON-NLS-2$
        // Name-only compatibility filter vs Name-or-localized-Synonym discovery filter.
        keep.put("get_metadata_objects", asSet("nameFilter", "textFilter", "searchMembers", "includeFormItems")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // 'callers' vs 'callees' - the enum values alone do not say which way they point.
        // methodName is REQUIRED for callers/callees and optional only for the module-wide
        // 'outgoing' mode - a conditional the schema states nowhere. The committed
        // benchmark shows the failure: V3 and V4 both planned direction='callers' with a
        // module and no methodName, which the tool rejects before looking anything up.
        keep.put("get_method_call_hierarchy", //$NON-NLS-1$
            asSet("direction", "methodName")); //$NON-NLS-1$ //$NON-NLS-2$
        // Neither methodName nor methodNames is 'required', yet one of them must be passed -
        // a conditional the schema states nowhere - and the 50-name cap is refused, not clamped.
        keep.put("read_method_source", asSet("methodNames")); //$NON-NLS-1$ //$NON-NLS-2$
        // A scope limit that makes the tool inapplicable: FILE infobases only.
        // user carries a CROSS-FIELD rule as well as the credential fact: for a standalone
        // server the credentials are accepted only with mode='register' and rejected for a
        // newly created one, so a schema-valid create+credentials call fails before creating.
        keep.put("create_infobase", asSet("infobaseFile", "infobaseServer", "infobaseRef", "user")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        // The lost-update guard: what the hash is and where it comes from.
        // mode defaults to searchReplace, and THAT mode requires oldSource - so a call carrying
        // only the two declared required parameters looks schema-valid and fails at runtime.
        // methodName is required by all three method-targeted modes; expectedHash becomes
        // mandatory for the same modes instead of merely being an optional any-mode guard.
        // methodNames (#978): source is not 'required' any more, and only it says what replaces it, which modes a
        // copy (fromFqn) runs in, and that deleteMethods takes the names too.
        // mode carries the line modes' arguments and the method-boundary rule, oldSource its cap, edits that every
        // position refers to the module as read (#1430).
        keep.put("write_module_source", asSet(EXPECTED_HASH, "mode", "oldSource", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "methodName", "methodNames", "edits")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // The enum cannot express either fact: md is the default, and xml is legal only for
        // action=get + type=schema + a bare root. Without this one clause a schema-valid
        // format=xml call can select a fragment, dynamic-list type, or mutation and be refused.
        // body models insertPosition only; retain its action requirements and 1-based insertion contract.
        keep.put("dcs", asSet("format", "body")); //$NON-NLS-1$ //$NON-NLS-2$
        // Cross-field requirements are absent from the shape: replace needs both arrays,
        // even when empty, and a Condition source requires an explicit branch. points declares its
        // members, so it is no longer an opaque payload; its prose carries the size defaults.
        keep.put("business_process_route_map", asSet("action", "points", "connections")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // MUTATING DEFAULTS. Each of these defaults to true and, left out, performs a WRITE
        // the caller never asked for - the build stamps every object's Comment and flushes
        // the .mdo; the launch tools silently run a configuration->DB update; update_database
        // kills live clients; delete_infobase also deregisters. None of it is expressible in
        // the schema (the tools emit no JSON Schema `default` at all), so stripping the prose
        // leaves a bare {"type":"boolean"} and a client that cannot tell an inert call from a
        // mutating one. Same class of harm as a false two-phase clause.
        // objectName omitted = EVERY external object is selected, and recordBuildTime then
        // rewrites the Comment and .mdo of each one. Second case of the same shape as
        // clean_project.projectName: an "optional" parameter whose absence widens the blast.
        keep.put("build_external_objects", //$NON-NLS-1$
            asSet("recordBuildTime", "objectName")); //$NON-NLS-1$ //$NON-NLS-2$
        // deleteDatabaseFiles is the switch that makes the delete IRREVERSIBLE (it removes
        // the 1Cv8.1CD directory); overwriteDiskEdits is the REQUIRED gate for fullExport,
        // and the only place that says a force-export overwrites on-disk edits. Both were
        // caught by InputSchemaCompactorRiskTest, not by review.
        keep.put("delete_infobase", //$NON-NLS-1$
            asSet("deleteRegistration", "deleteDatabaseFiles", "registrationId")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // objects: its value shape (an FQN array, a form address) and its exclusion with the other
        // write modes are stated nowhere else, and it too needs overwriteDiskEdits.
        keep.put("resync_to_disk", asSet("overwriteDiskEdits", OBJECTS)); //$NON-NLS-1$ //$NON-NLS-2$
        // The one parameter of the three-way comparison family whose prose warns about an effect
        // of THAT parameter: in write mode the named file is REPLACED at the same path, and only when
        // 'basedOn' names that same file - any other write over an existing file is refused. A
        // caller that cannot see the condition either loses decisions it meant to keep or cannot
        // find the one call shape that updates a rules file at all.
        // Nothing else in that family is kept, deliberately: compare_configurations and
        // get_comparison_node state their load-bearing facts in the TOOL description (the single
        // comparison slot, that a FINISHED comparison is freed only by releaseComparisonId and not
        // by cancel_job, that omitting scope compares everything, that an unfinished subtree is
        // reported as unfinished), so a KEEP entry would pay twice for the same sentence.
        // decisions declares {path, rule}, so it is no longer an opaque payload; its prose carries
        // what a path addresses ([] = the whole configuration) and how an object key is spelled.
        keep.put("merge_rules", asSet("filePath", "decisions")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // debug=true also changes the return contract (a wait_for_break follow-up).
        // launchConfigurationName OR projectName+applicationId - the same target-selector
        // contract the grader models, and the arms produced project-only calls without it.
        keep.put("run_yaxunit_tests", asSet("debug", "updateBeforeLaunch", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            KEY_EXTERNAL_CHANGES, KEY_PORT_CONFLICT, McpKeys.PROJECT_NAME, McpKeys.APPLICATION_ID,
            "launchConfigurationName")); //$NON-NLS-1$
        // The conflict policy for an infobase changed OUTSIDE EDT. The schema declares a
        // bare string - no enum - so the legal values ('override' / 'import' / 'cancel')
        // live only here, and so does the fact that the DEFAULT, 'override', DISCARDS the
        // external work. A launch that looks routine silently overwrites someone's changes.
        // restartIfRunning=true TERMINATES the live session before relaunching, on a tool
        // whose destructiveHint is false - nothing else in the always-loaded contract says so.
        // screen carries the 1-based monitor index and the default non-primary selection.
        keep.put("launch", //$NON-NLS-1$
            asSet("mode", "updateBeforeLaunch", KEY_EXTERNAL_CHANGES, KEY_PORT_CONFLICT, //$NON-NLS-1$
                "restartIfRunning", "screen")); //$NON-NLS-1$
        // ignoreBranchBinding=true writes an infobase the current branch does not bind; the default
        // (false) lives only in the prose.
        keep.put("update_database", //$NON-NLS-1$
            asSet("terminateRunningClients", "checkInfobaseSessions", KEY_EXTERNAL_CHANGES, //$NON-NLS-1$ //$NON-NLS-2$
                KEY_PORT_CONFLICT, "ignoreBranchBinding")); //$NON-NLS-1$
        // Defaults and conditional selectors cannot be expressed by this schema builder. Keeping
        // them prevents a compacted terminate call from losing its target and confirmation rules.
        keep.put("infobase_sessions", //$NON-NLS-1$
            asSet(McpKeys.APPLICATION_ID, McpKeys.ACTION, "sessionId", "all", CONFIRM)); //$NON-NLS-1$ //$NON-NLS-2$
        // The default action, the default application, the preview-then-confirm rule and the
        // start-only port answer live only in this prose.
        keep.put("standalone_server", //$NON-NLS-1$
            asSet(McpKeys.APPLICATION_ID, McpKeys.ACTION, CONFIRM,
                KEY_PORT_CONFLICT));
        // includeBodies=true returns the recorded request/response JSON VERBATIM, and that
        // path is deliberately not redacted (the redactor only sees the outer tool). The
        // warning that those bodies can carry infobase and personal data is the only thing
        // standing between a diagnostic call and handing the model live data.
        keep.put("get_mcp_history", asSet("includeBodies")); //$NON-NLS-1$ //$NON-NLS-2$
        // An "optional" parameter that silently switches the tool between two MODES: omit it
        // and the call returns the variant inventory with NO image bytes at all. Measured, not
        // supposed - on the benchmark question asking for the picture's binary data, the arm
        // holding the full prose passed variant='best' and the arm without it passed nothing.
        keep.put("export_common_picture", asSet("variant")); //$NON-NLS-1$ //$NON-NLS-2$
        // checkout defaults to FALSE: the branch is created and the working tree stays on the
        // old branch. A caller who reads "start isolated work" and skips this parameter then
        // commits the isolated work to the branch it meant to leave.
        keep.put("create_git_branch", asSet("checkout")); //$NON-NLS-1$ //$NON-NLS-2$
        // Omitting projectName does not fail - it silently targets the FIRST configuration
        // project in the workspace, so a multi-configuration workspace answers about a
        // project the caller never named. Third case of clean_project.projectName's shape.
        keep.put("get_configuration_properties", asSet(McpKeys.PROJECT_NAME)); //$NON-NLS-1$
        // A PRECONDITION on the environment, not on the value: with no check-descriptions
        // folder configured in MCP preferences, EVERY call returns a configuration error
        // before it even looks the check up. This parameter's prose is the only place the
        // always-loaded contract says the tool must be set up before it can answer at all.
        keep.put("get_check_description", asSet("checkId")); //$NON-NLS-1$ //$NON-NLS-2$
        // Same late-completion trap as rename_metadata_object.timeout: on expiry the call
        // reports a timeout, but EDT keeps rebuilding - "failed" here does NOT mean the
        // project is untouched, and a retry lands on top of a clean still in flight.
        keep.put("clean_project", asSet(McpKeys.PROJECT_NAME, "timeout")); //$NON-NLS-1$ //$NON-NLS-2$
        // responseFormat defaults to 'concise', which condenses the answer down to headers
        // and member names - exactly the signatures, parameters and return types a caller
        // asking for an API usually wants. The default is the lossy mode, and only this
        // prose says so.
        keep.put("get_platform_documentation", asSet(RESPONSE_FORMAT)); //$NON-NLS-1$
        // Same lossy default, same consequence: concise drops the Parameters and
        // Description columns, so a caller asking for a module's API gets method names
        // and structure - and cannot tell that the signatures were dropped rather than
        // absent. includeComments=true does not bring them back.
        keep.put("get_module_structure", asSet(RESPONSE_FORMAT)); //$NON-NLS-1$
        // The module is resolved in projectName, so a breakpoint by coordinates is refused without it, and
        // remove_breakpoint cannot mark it required.
        keep.put("set_breakpoint", asSet(McpKeys.PROJECT_NAME));
        keep.put("remove_breakpoint", asSet(McpKeys.PROJECT_NAME));
        keepProjectAndMetadataParameters(keep);
        return Collections.unmodifiableMap(keep);
    }

    private static void keepProjectAndMetadataParameters(Map<String, Set<String>> keep)
    {
        // scriptVariant is REJECTED outright for an extension - it is always inherited
        // from the base configuration - and the enum alone cannot say "except for this
        // project kind". One put() per tool, or the
        // second call silently wins (the trap caught in rounds 16 and 18).
        // version joins scriptVariant: BOTH are rejected outright for an extension, which
        // inherits them from the base configuration. Same shape, same tool, one entry -
        // a second keep.put() for create_project would silently drop the first.
        // baseProjectName completes the projectKind story: for an extension it is REQUIRED
        // (validateExtensionBaseProject rejects a blank one), while `required` lists only
        // projectKind and name. This tool has several contracts that live in prose because one
        // schema serves three project kinds - the worst case for compaction.
        // externalObject is similarly conditional and its string schema cannot express either
        // the Type.Name shape or that omission deliberately creates an empty import target.
        // normalizeYo has the same silent-rewrite default as create_metadata below: without its
        // prose a caller cannot know that a requested root Name may be stored differently.
        // projectName beside the required name: only its prose says which is the EDT project and which
        // the Configuration's Name, and what location's default folder is named after.
        keep.put("create_project", asSet("scriptVariant", //$NON-NLS-1$ //$NON-NLS-2$
            "keepMappingToExtendedConfigurationObjectsByIDs", //$NON-NLS-1$
            "version", "baseProjectName", "externalObject", NORMALIZE_YO, McpKeys.LOCATION, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            McpKeys.PROJECT_NAME));
        // baseProjectName is REQUIRED for a .cfe, optional for .epf/.erf and refused for a .cf - a
        // requirement conditional on the file extension, which the schema cannot state.
        keep.put("import_project_from_file", asSet("baseProjectName", McpKeys.LOCATION)); //$NON-NLS-1$ //$NON-NLS-2$
        keep.put("import_configuration_from_xml", asSet(McpKeys.LOCATION)); //$NON-NLS-1$
        // The parameter is ACCEPTED and then discarded (execute() reads it only for schema
        // parity; the class doc reserves it for a future release). Stripped to a bare
        // boolean it reads as a working option, and the response says otherwise only after
        // the project has been created.

        // Default refresh=false may reuse the pre-existing render buffer, i.e. return the
        // form as it looked BEFORE the caller's edit. Only refresh=true guarantees a real
        // render or an explicit failure. A stale screenshot is indistinguishable from a
        // current one, so validating a UI change against it silently validates the old UI.
        // projectName stops being optional the moment fqn names a form - omitting BOTH
        // is what targets the active editor. Compacted, the two read as independent.
        // A form or template fqn's example is the only statement of its shape ('...Form.Name').
        keep.put("get_form_screenshot", //$NON-NLS-1$
            asSet("refresh", McpKeys.PROJECT_NAME, McpKeys.FQN)); //$NON-NLS-1$
        keep.put("get_form_layout_snapshot", asSet(McpKeys.PROJECT_NAME, McpKeys.FQN)); //$NON-NLS-1$
        keep.put("get_template_screenshot", asSet(McpKeys.FQN)); //$NON-NLS-1$
        keep.put("validate_form_model", asSet(McpKeys.FQN)); //$NON-NLS-1$
        // Two similarly named projects with opposite roles: projectName is the BASE
        // configuration (NOT the extension), extensionProjectName picks the destination and
        // is mandatory once several extensions exist. Stripped, the natural reading is wrong.
        // The picture option's form-only scope and opt-in default also require its prose.
        keep.put("adopt_metadata_object", //$NON-NLS-1$
            asSet(McpKeys.PROJECT_NAME, "extensionProjectName", "includeReferencedPictures")); //$NON-NLS-1$ //$NON-NLS-2$
        // fillUpType is a bare string whose legal values live only here, and FROM_PROVIDER
        // makes providerId mandatory - a conditional the schema states nowhere.
        keep.put("generate_translation_strings", //$NON-NLS-1$
            asSet("fillUpType", "providerId")); //$NON-NLS-1$ //$NON-NLS-2$
        // force=true escalates a polite stop to an OS-level process kill and can lose
        // unsaved 1C state - a second, harsher mode the tool description does not cover.
        // includeAttach defaults to TRUE, and an Attach target is only DISCONNECTED - the
        // remote 1C cluster keeps running. "Stopped" would then be believed of a server that
        // is still up; this parameter's prose is the only place that says so.
        keep.put("terminate_launch", asSet("force", "includeAttach")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // normalizeYo defaults to TRUE and rewrites the caller's own Russian text:
        // 'Всё' is stored as 'Все' in names, synonyms, comments and predefined-item
        // descriptions unless normalizeYo=false is passed explicitly. Silently altering
        // user-supplied content is exactly what a caller must be able to see coming.
        // The common-module modifiers are not independent: serverCall+privileged is
        // rejected, and returnValuesReuse='DuringRequest' is illegal for some kinds - both
        // combinations the compacted enums advertise as valid. Cross-field constraints are
        // the one thing a flat schema cannot state at all.
        // insertPosition carries its 1-based convention, bounds refusal and external-content scope.
        // The payload parameters below declare their members, so they are no longer opaque payloads;
        // their prose carries the conditional requirements and state-changing rules the schema cannot
        // express (which names a kind takes, defaults, re-add semantics, the hash guard).
        keep.put("create_metadata", asSet("insertPosition", NORMALIZE_YO, "commonModuleKind", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "serverCall", "privileged", "returnValuesReuse", KEY_PROPERTIES)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        keep.put("modify_metadata", asSet(NORMALIZE_YO, KEY_PROPERTIES, "rights", "templates", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "roleProperties", "content", "commands")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        keep.put("template_content", asSet("method", "fqn", "template", "areaName", OFFSET, McpKeys.LIMIT)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        // A CONDITIONAL protocol the schema cannot express: expectedHash carries the
        // preview's contentHash and becomes REQUIRED once confirm=true is paired with a
        // non-empty disableIndices. Without it the selective confirm is simply rejected.
        // timeout: on expiry the tool returns a timeout error, but the UI-thread refactoring
        // cannot be preempted and MAY STILL COMPLETE afterwards. Without this a caller reads
        // "failed" and retries - or starts editing - while the first rename is still mutating.
        // textOccurrences: the default mutates text; disableIndices: its value shape stands nowhere else;
        // maxResults and offset: without them a caller confirms on the first 20 rows.
        keep.put("rename_metadata_object", //$NON-NLS-1$
            asSet(EXPECTED_HASH, "timeout", "waitSeconds", "textOccurrences", "disableIndices", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "maxResults", OFFSET)); //$NON-NLS-1$
        // The common-module addresses, scope default, manual transfer mode and confirmation protocol.
        keep.put("move_methods", asSet("fromFqn", "toFqn", "methodNames", "scope", "callersOnly",
            EXPECTED_HASH, "disableIndices", OFFSET, "waitSeconds"));
        // Omitting this token authorizes the current form-attribute scope, not the earlier preview.
        // Omission covers the entire extension; confirmation requires the full-plan token.
        keep.put("set_extension_object_mapping", //$NON-NLS-1$
            asSet(OBJECT_FQNS, CONFIRM, EXPECTED_HASH,
                OFFSET, McpKeys.LIMIT));
        keep.put("delete_metadata", asSet(EXPECTED_HASH)); //$NON-NLS-1$
        // An OPTIONAL parameter whose omission widens the blast radius to the whole
        // workspace: without projectName, clean_project rebuilds EVERY EDT project and
        // discards unsaved in-memory edits in all of them. "Optional" reads as "safe to
        // leave out", and here it is the opposite.

        // The value is EVALUATED on the suspended target as a BSL expression, so it can
        // call application code - it is not an inert literal being stored.
        keep.put("set_variable", asSet("value")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Set<String> asSet(String... names)
    {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(names)));
    }

    /**
     * Returns a copy of {@code inputSchema} with parameter descriptions removed, except
     * the top-level parameters allowlisted for {@code toolName}.
     *
     * @param toolName the tool the schema belongs to, used to look up the allowlist; may
     *            be {@code null}, in which case nothing is kept
     * @param inputSchema the schema to compact; may be {@code null}
     * @return the compacted schema, or {@code null} when {@code inputSchema} is
     *         {@code null}
     */
    public static JsonElement compact(String toolName, JsonElement inputSchema)
    {
        if (inputSchema == null)
        {
            return null;
        }
        Set<String> keep = new HashSet<>(KEEP.getOrDefault(toolName, Collections.emptySet()));
        keep.addAll(KEEP_IN_EVERY_TOOL);
        keep.addAll(moduleAddressParameters(inputSchema));
        JsonElement copy = inputSchema.deepCopy();
        stripSchema(copy, keep);
        hideServerCheckedMembers(copy, MEMBERS_CHECKED_ON_SERVER.getOrDefault(toolName, Collections.emptySet()));
        return copy;
    }

    /**
     * The address parameters this schema declares: each {@link #MODULE_ADDRESS_PAIRS} pair declared whole, a
     * {@code modules} list whose items declare {@code fqn}, and every location whose text ends with
     * {@link #LOCATION_SHAPE}.
     */
    private static Set<String> moduleAddressParameters(JsonElement schema)
    {
        Set<String> kept = new HashSet<>();
        JsonElement properties = schema.isJsonObject() ? schema.getAsJsonObject().get(KEY_PROPERTIES) : null;
        if (properties == null || !properties.isJsonObject())
        {
            return kept;
        }
        JsonObject declared = properties.getAsJsonObject();
        addLocationParameters(declared, kept);
        for (List<String> pair : MODULE_ADDRESS_PAIRS)
        {
            if (declared.has(pair.get(0)) && declared.has(pair.get(1)))
            {
                kept.addAll(pair);
            }
        }
        if (declaresModuleList(declared))
        {
            kept.add(McpKeys.MODULES);
        }
        return kept;
    }

    /** Adds each parameter of {@code declared} whose text ends with {@link #LOCATION_SHAPE}. */
    private static void addLocationParameters(JsonObject declared, Set<String> kept)
    {
        for (String name : declared.keySet())
        {
            JsonElement param = declared.get(name);
            JsonElement text = param.isJsonObject() ? param.getAsJsonObject().get(KEY_DESCRIPTION) : null;
            if (text != null && text.isJsonPrimitive() && text.getAsString().endsWith(LOCATION_SHAPE))
            {
                kept.add(name);
            }
        }
    }

    /** Whether {@code declared} has a {@code modules} list whose items declare {@code fqn}. */
    private static boolean declaresModuleList(JsonObject declared)
    {
        JsonElement list = declared.get(McpKeys.MODULES);
        JsonElement items = list != null && list.isJsonObject() ? list.getAsJsonObject().get(KEY_ITEMS) : null;
        JsonElement members = items != null && items.isJsonObject() ? items.getAsJsonObject().get(KEY_PROPERTIES) : null;
        return members != null && members.isJsonObject() && members.getAsJsonObject().has(McpKeys.FQN);
    }

    /** Reduces each named parameter to its opaque form: {@code object}, or array of {@code object}. */
    private static void hideServerCheckedMembers(JsonElement schema, Set<String> names)
    {
        JsonElement properties = schema.isJsonObject() ? schema.getAsJsonObject().get(KEY_PROPERTIES) : null;
        if (names.isEmpty() || properties == null || !properties.isJsonObject())
        {
            return;
        }
        for (String name : names)
        {
            JsonElement param = properties.getAsJsonObject().get(name);
            if (param == null || !param.isJsonObject())
            {
                continue;
            }
            hideMembers(param.getAsJsonObject());
        }
    }

    private static void hideMembers(JsonObject target)
    {
        JsonElement items = target.get(KEY_ITEMS);
        if (items != null && items.isJsonObject())
        {
            target = items.getAsJsonObject();
        }
        for (String keyword : Arrays.asList(KEY_PROPERTIES, "required", "additionalProperties")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            target.remove(keyword);
        }
    }

    /**
     * Tells whether {@code param} is an OPAQUE payload: an {@code object}, or an array of
     * {@code object}, that declares no members of its own.
     * <p>
     * For such a parameter the description is not prose about the value — it IS the only
     * declaration of the value's shape, so stripping it leaves a caller with
     * {@code {"type":"array","items":{"type":"object"}}} and no way to build the call: a model
     * then invents member names, e.g. a {@code metadata} key for the role-rights {@code object} key.
     * <p>
     * This is a structural rule rather than another allowlist entry on purpose: it holds for
     * a tool added later, and it stops holding by itself the moment someone models the
     * members in JSON Schema. Prose that still carries rules the members cannot state then
     * needs a {@link #KEEP} entry.
     *
     * @param param the top-level parameter subschema; never {@code null}
     * @return {@code true} when the schema cannot express what the value must contain
     */
    private static boolean isOpaquePayload(JsonObject param)
    {
        JsonElement type = param.get(KEY_TYPE);
        if (type == null || !type.isJsonPrimitive())
        {
            return false;
        }
        String declared = type.getAsString();
        if (TYPE_OBJECT.equals(declared))
        {
            return !param.has(KEY_PROPERTIES);
        }
        if (!TYPE_ARRAY.equals(declared))
        {
            return false;
        }
        JsonElement items = param.get(KEY_ITEMS);
        if (items == null || !items.isJsonObject())
        {
            return false;
        }
        JsonObject element = items.getAsJsonObject();
        JsonElement itemType = element.get(KEY_TYPE);
        return itemType != null && itemType.isJsonPrimitive()
            && TYPE_OBJECT.equals(itemType.getAsString()) && !element.has(KEY_PROPERTIES);
    }

    /**
     * Removes the {@code description} keyword from {@code element} (treated as a schema)
     * and from every nested subschema, in place. The allowlist applies to the TOP-LEVEL
     * parameter map only: a nested field never keeps its prose, because the measurement
     * covers the parameters a call is built from, not the shapes inside them.
     *
     * @param element the schema node to strip; never {@code null}
     * @param keepTopLevel names of top-level parameters whose description survives
     */
    private static void stripSchema(JsonElement element, Set<String> keepTopLevel)
    {
        if (element.isJsonArray())
        {
            for (JsonElement item : element.getAsJsonArray())
            {
                stripSchema(item, Collections.emptySet());
            }
            return;
        }
        if (!element.isJsonObject())
        {
            return;
        }

        JsonObject schema = element.getAsJsonObject();
        // The schema's own top-level description (the object's, not a parameter's) is
        // not part of the parameter surface and goes with the rest.
        schema.remove(KEY_DESCRIPTION);

        for (String keyword : SCHEMA_MAP_KEYWORDS)
        {
            JsonElement map = schema.get(keyword);
            if (map == null || !map.isJsonObject())
            {
                continue;
            }
            stripEntries(map.getAsJsonObject(), keyword, keepTopLevel);
        }

        for (String keyword : SCHEMA_VALUE_KEYWORDS)
        {
            JsonElement value = schema.get(keyword);
            if (value != null)
            {
                stripSchema(value, Collections.emptySet());
            }
        }
    }

    private static void stripEntries(JsonObject entries, String keyword, Set<String> keepTopLevel)
    {
        // Only values are schemas. Property names may themselves look like keywords.
        for (String name : entries.keySet())
        {
            JsonElement child = entries.get(name);
            boolean preserve = KEY_PROPERTIES.equals(keyword) && child.isJsonObject()
                && (keepTopLevel.contains(name) || isOpaquePayload(child.getAsJsonObject()));
            JsonElement description = preserve ? child.getAsJsonObject().get(KEY_DESCRIPTION) : null;
            stripSchema(child, Collections.emptySet());
            if (description != null)
            {
                child.getAsJsonObject().add(KEY_DESCRIPTION, description);
            }
        }
    }
}
