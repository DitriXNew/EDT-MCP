/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.eclipse.core.runtime.preferences.IScopeContext;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BoundedRule;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.settings.WholeModuleOverwrite;
import com.ditrix.edt.mcp.server.utils.BslBlockEdits;
import com.ditrix.edt.mcp.server.utils.BslDuplicateMethods;
import com.ditrix.edt.mcp.server.utils.BslMethodTransfer;
import com.ditrix.edt.mcp.server.utils.BslMethodInsertion;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslSyntaxChecker;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics;
import com.ditrix.edt.mcp.server.utils.BslWholeWordReplace;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DedicatedJobRegistry;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.EmptyModuleRemoval;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.InvalidFileCharacters;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers;
import com.ditrix.edt.mcp.server.utils.ModuleRollback;
import com.ditrix.edt.mcp.server.utils.NewMarkerGate;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.RejectLevel;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tool to write BSL source code to 1C metadata object modules.
 * Supports content, whole-file, append, and method-targeted write modes.
 * Guards block balance and method names before writing; reports EDT parser diagnostics after writing.
 * Addresses the module by fqn + moduleType.
 */
public class WriteModuleSourceTool implements IMcpTool
{
    private static final String NOTHING_WRITTEN = ". Nothing was written."; //$NON-NLS-1$
    private static final String EDITS_PREFIX = "edits["; //$NON-NLS-1$
    private static final String MODE_PREFIX = "mode="; //$NON-NLS-1$
    private static final String OVERWRITE = "overwrite"; //$NON-NLS-1$
    private static final String EXPECTED_SOURCE = "expectedSource"; //$NON-NLS-1$
    private static final String STATUS = "status"; //$NON-NLS-1$
    private static final String ROLLBACK = "rollback"; //$NON-NLS-1$
    private static final String METHOD_NAME = "methodName '"; //$NON-NLS-1$

    public static final String NAME = "write_module_source"; //$NON-NLS-1$

    private static final String MODE_REPLACE = "replace"; //$NON-NLS-1$
    private static final String MODE_APPEND = "append"; //$NON-NLS-1$
    private static final String MODE_SEARCH_REPLACE = "searchReplace"; //$NON-NLS-1$
    private static final String MODE_REPLACE_METHOD = "replaceMethod"; //$NON-NLS-1$
    private static final String MODE_INSERT_BEFORE = "insertBefore"; //$NON-NLS-1$
    private static final String MODE_INSERT_AFTER = "insertAfter"; //$NON-NLS-1$
    /** Deletes the methods named in {@code methodNames} (#978). */
    private static final String MODE_DELETE_METHODS = "deleteMethods"; //$NON-NLS-1$
    private static final String MODE_DELETE_MODULE = "deleteModule"; //$NON-NLS-1$
    /** Replaces every whole-word occurrence of {@code oldSource} with {@code source} (#996). */
    private static final String MODE_REPLACE_ALL = "replaceAll"; //$NON-NLS-1$
    /** Writes a module that does not exist yet or is blank (#1430). */
    private static final String MODE_CREATE = "create"; //$NON-NLS-1$
    /** Line modes (#1430): 1-based lines of the module as read, guarded by expectedHash. */
    private static final String MODE_REPLACE_LINES = "replaceLines"; //$NON-NLS-1$
    private static final String MODE_INSERT_LINES = "insertLines"; //$NON-NLS-1$
    private static final String MODE_DELETE_LINES = "deleteLines"; //$NON-NLS-1$
    /** The answer's mode of a call that carries {@code edits} (#1430); never a value of the mode parameter. */
    private static final String MODE_EDITS = "edits"; //$NON-NLS-1$
    /** The modes an {@code edits} item may name: every block edit of one module. */
    private static final List<String> EDIT_MODES = List.of(MODE_SEARCH_REPLACE, MODE_REPLACE_LINES,
        MODE_INSERT_LINES, MODE_DELETE_LINES, MODE_REPLACE_METHOD, MODE_INSERT_BEFORE, MODE_INSERT_AFTER,
        MODE_DELETE_METHODS, MODE_APPEND);
    private static final String START_LINE = "startLine"; //$NON-NLS-1$
    private static final String END_LINE = "endLine"; //$NON-NLS-1$
    private static final String AFTER_LINE = "afterLine"; //$NON-NLS-1$
    private static final String EDITS = "edits"; //$NON-NLS-1$
    private static final String SOURCE = "source"; //$NON-NLS-1$
    private static final String OLD_SOURCE = "oldSource"; //$NON-NLS-1$
    private static final String MODE = "mode"; //$NON-NLS-1$
    private static final String METHOD_NAME_KEY = "methodName"; //$NON-NLS-1$

    private static final String PROJECT_NAME = "projectName"; //$NON-NLS-1$
    /** The open project holding the copy source; absent means {@code projectName} (#1400). */
    private static final String FROM_PROJECT_NAME = "fromProjectName"; //$NON-NLS-1$
    private static final String METHOD_NAMES = "methodNames"; //$NON-NLS-1$
    private static final String AWAIT_MARKERS = "awaitMarkers"; //$NON-NLS-1$
    private static final String SYNTAX_ERRORS = "syntaxErrors"; //$NON-NLS-1$
    /** Undo the write when it adds markers of this severity or higher (#1067). */
    private static final String REJECT_ON_NEW_MARKERS = "rejectOnNewMarkers"; //$NON-NLS-1$
    private static final String REJECT_SOURCE = "rejectOnNewMarkersSource"; //$NON-NLS-1$
    /** The revision token read_module_source reports; a write answers it for the text it wrote (#978). */
    private static final String CONTENT_HASH = "contentHash"; //$NON-NLS-1$

    private static final String MODULE_FILE_SUFFIX = '/' + BslModuleAddress.Kind.MODULE.fileName();

    /** Maximum source length to prevent accidental huge writes */
    private static final int MAX_SOURCE_LENGTH = 500_000;

    /** UTF-8 BOM bytes */
    private static final byte[] UTF8_BOM = { (byte)0xEF, (byte)0xBB, (byte)0xBF };

    /** The per-call wait of the job mode (#1341); its default and range are create_metadata's. */
    private static final String WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** The write job's budget before the write starts; it bounds the wait for the module's rule (#1341). */
    static final long JOB_BUDGET_MS = 120_000L;

    /** The part of {@link #JOB_BUDGET_MS} kept for the job's own "nothing was written" answer. */
    static final long ANSWER_RESERVE_MS = 5_000L;

    /** The bound of the rule wait of a call that does not run as a job: a write on the SWT thread, deleteModule. */
    static final long SYNC_RULE_WAIT_MS = 30_000L;

    /** The registry's own deadline answers, should it fire before the write's own refusal. */
    private static final TimeoutMessages JOB_TIMEOUT = new TimeoutMessages(
        ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, NAME,
            "the job budget of " + JOB_BUDGET_MS / 1000L + " s expired before the write") //$NON-NLS-1$ //$NON-NLS-2$
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(), //$NON-NLS-1$
        "The job budget of " + JOB_BUDGET_MS / 1000L + " s expired after the write started; the job reports its " //$NON-NLS-1$ //$NON-NLS-2$
            + "outcome when the write ends. Poll get_job_status; do not repeat the call."); //$NON-NLS-1$

    /** The platform calls of the marker observation (#1067); only a test replaces them. */
    private final ModuleMarkers.Environment markerEnvironment;

    /** The default of {@code rejectOnNewMarkers} when a call does not pass it (#1067): the Preferences, else none. */
    private final Supplier<RejectLevel> preferenceLevel;

    /** The registry the write jobs run in (#1341); only a test replaces it. */
    private final Supplier<BackgroundJobs> jobs;

    /** Whether the deprecated whole-module overwrite ({@code mode=replace}) is offered (#1430). */
    private final Supplier<Boolean> wholeModuleOverwrite;

    /** The tool over the live EDT. */
    public WriteModuleSourceTool()
    {
        this(ModuleMarkers.PLATFORM);
    }

    /**
     * The tool over any platform seam of the marker observation; package-visible so a test can see what a call
     * watches, and when.
     *
     * @param markerEnvironment the platform calls of the marker observation
     */
    WriteModuleSourceTool(ModuleMarkers.Environment markerEnvironment)
    {
        this(markerEnvironment, WriteModuleSourceTool::levelFromPreferences);
    }

    /**
     * The tool over the live EDT with a given whole-module-overwrite switch (#1430); package-visible for tests.
     *
     * @param wholeModuleOverwrite whether the deprecated {@code mode=replace} is offered
     */
    WriteModuleSourceTool(boolean wholeModuleOverwrite)
    {
        this(ModuleMarkers.PLATFORM, WriteModuleSourceTool::levelFromPreferences,
            DedicatedJobRegistry.MODULE_WRITES::shared, () -> wholeModuleOverwrite);
    }

    /**
     * The tool over any platform seam of the marker observation and of the Preferences default of
     * {@code rejectOnNewMarkers}; package-visible for tests.
     *
     * @param markerEnvironment the platform calls of the marker observation
     * @param preferenceLevel the level the Preferences name; read once per call
     */
    WriteModuleSourceTool(ModuleMarkers.Environment markerEnvironment, Supplier<RejectLevel> preferenceLevel)
    {
        this(markerEnvironment, preferenceLevel, DedicatedJobRegistry.MODULE_WRITES::shared);
    }

    /**
     * The tool over a given job registry too; package-visible for tests.
     *
     * @param jobs the registry the write jobs run in
     */
    WriteModuleSourceTool(ModuleMarkers.Environment markerEnvironment, Supplier<RejectLevel> preferenceLevel,
        Supplier<BackgroundJobs> jobs)
    {
        this(markerEnvironment, preferenceLevel, jobs, WholeModuleOverwrite::enabled);
    }

    /**
     * The tool over a given whole-module-overwrite switch too; package-visible for tests.
     *
     * @param wholeModuleOverwrite whether the deprecated {@code mode=replace} is offered; read per call
     */
    WriteModuleSourceTool(ModuleMarkers.Environment markerEnvironment, Supplier<RejectLevel> preferenceLevel,
        Supplier<BackgroundJobs> jobs, Supplier<Boolean> wholeModuleOverwrite)
    {
        this.markerEnvironment = markerEnvironment;
        this.preferenceLevel = preferenceLevel;
        this.jobs = jobs;
        this.wholeModuleOverwrite = wholeModuleOverwrite;
    }

    private static RejectLevel levelFromPreferences()
    {
        RejectLevel level = RejectLevel.fromWire(
            ToolParameterSettings.getInstance().getChoiceValue(NAME, REJECT_ON_NEW_MARKERS));
        return level == null ? RejectLevel.NONE : level;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Create or edit BSL source, or remove a blank object/manager module. Edit in blocks, not the whole " //$NON-NLS-1$
            + "module: searchReplace, line or method modes, several in one call with edits; create writes only a " //$NON-NLS-1$
            + "missing or blank module. Returns the module's EDT markers and newMarkers. " //$NON-NLS-1$
            + "Look for an existing method first: semantic_search when its index is ready, else search_in_code. " //$NON-NLS-1$
            + "Returns a jobId when not finished within waitSeconds; poll get_job_status, do not repeat the call. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('write_module_source')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        JsonSchemaBuilder schema = JsonSchemaBuilder.object()
            .stringProperty(PROJECT_NAME,
                "EDT project name (required)", true); //$NON-NLS-1$
        ModuleAddressSchema.addCopySource(ModuleAddressSchema.addModule(schema, true));
        boolean overwrite = wholeModuleOverwrite.get();
        List<String> modes = new ArrayList<>(List.of(MODE_SEARCH_REPLACE, MODE_REPLACE_LINES, MODE_INSERT_LINES,
            MODE_DELETE_LINES, MODE_REPLACE_METHOD, MODE_INSERT_BEFORE, MODE_INSERT_AFTER, MODE_DELETE_METHODS,
            MODE_APPEND, MODE_CREATE, MODE_REPLACE_ALL, MODE_DELETE_MODULE));
        if (overwrite)
        {
            modes.add(MODE_REPLACE);
        }
        schema
            .stringProperty(SOURCE,
                "BSL source to write: the new text for searchReplace and the line modes, text to add for append, " //$NON-NLS-1$
                + "exactly one complete method for a method mode, the module for create" //$NON-NLS-1$
                + (overwrite ? " or replace" : "") //$NON-NLS-1$ //$NON-NLS-2$
                + ". Required unless fromFqn, deleteMethods, deleteLines, deleteModule or edits.") //$NON-NLS-1$
            .stringProperty(FROM_PROJECT_NAME,
                "Another open project to read fromFqn from instead of projectName.") //$NON-NLS-1$
            .stringArrayProperty(METHOD_NAMES,
                "Methods to copy (with fromFqn: modes append (default), insertBefore, insertAfter, create of a " //$NON-NLS-1$
                + "missing or blank module) or delete (mode=deleteMethods), up to " //$NON-NLS-1$
                + BslMethodTransfer.MAX_METHOD_NAMES + ".") //$NON-NLS-1$
            .stringProperty(OLD_SOURCE,
                "Fragment to find and replace; required for searchReplace (must match exactly once, at most " //$NON-NLS-1$
                + BslBlockEdits.MAX_OLD_SOURCE_LENGTH + " characters: change a larger block with replaceLines) and " //$NON-NLS-1$
                + "replaceAll (every whole-word occurrence).") //$NON-NLS-1$
            .enumProperty(MODE,
                "Write mode (default searchReplace). replaceLines/deleteLines take startLine..endLine, insertLines " //$NON-NLS-1$
                + "takes afterLine (0 = top): 1-based lines of the module as read. A text or line edit stays inside " //$NON-NLS-1$
                + "one method or outside all; add, remove or replace whole methods with the method modes. create " //$NON-NLS-1$
                + "writes a missing or blank module." //$NON-NLS-1$
                + (overwrite ? " replace (deprecated) rewrites a whole module." : ""), //$NON-NLS-1$ //$NON-NLS-2$
                modes.toArray(new String[0]))
            .stringProperty(METHOD_NAME_KEY,
                "Existing anchor method; required for replaceMethod, insertBefore, and insertAfter.") //$NON-NLS-1$
            .integerProperty(START_LINE,
                "First line (1-based) for replaceLines and deleteLines.", 1, Integer.MAX_VALUE) //$NON-NLS-1$
            .integerProperty(END_LINE,
                "Last line (1-based, inclusive) for replaceLines and deleteLines.", 1, Integer.MAX_VALUE) //$NON-NLS-1$
            .integerProperty(AFTER_LINE,
                "insertLines: the line the source goes after, 0 for the top.", 0, Integer.MAX_VALUE) //$NON-NLS-1$
            .objectArrayProperty(EDITS,
                "Several block edits of this module in one call, 1.." + BslBlockEdits.MAX_EDITS //$NON-NLS-1$
                + ": each {mode, ...its own arguments}; every position refers to the module as read, all or " //$NON-NLS-1$
                + "nothing, with expectedHash. Without a top-level mode or edit arguments."); //$NON-NLS-1$
        schema
            .booleanProperty("skipSyntaxCheck", //$NON-NLS-1$
                "Skip blocking block-balance and duplicate-method-name checks (default false).") //$NON-NLS-1$
            .enumProperty(SYNTAX_ERRORS,
                "EDT parser errors after writing: new (default), all, none (parser not checked). " //$NON-NLS-1$
                    + "Independent of skipSyntaxCheck and awaitMarkers; " //$NON-NLS-1$
                    + "semantic checks use get_project_errors.", //$NON-NLS-1$
                "new", "all", "none") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .booleanProperty("normalizeInvalidCharacters", //$NON-NLS-1$
                "Replace forbidden dashes/minus with '-', no-break space with space and drop soft hyphen " //$NON-NLS-1$
                + "in supplied code/comments (default true). String literals are never changed; retained " //$NON-NLS-1$
                + "characters are reported in keptInvalidCharacters. false writes source as sent."); //$NON-NLS-1$
        if (overwrite)
        {
            schema
                .stringProperty(EXPECTED_SOURCE,
                    "Lost-update guard for mode=replace: the module content you last read; mismatch rejects.") //$NON-NLS-1$
                .booleanProperty(OVERWRITE,
                    "Force mode=replace over an existing module without an expectedSource check (default false)."); //$NON-NLS-1$
        }
        String built = schema
            .stringProperty("expectedHash", //$NON-NLS-1$
                "Lost-update guard: the hash from the read that produced your edit; a module changed since " //$NON-NLS-1$
                + "is refused. Required for edits, the line modes, replaceMethod, insertBefore, insertAfter, " //$NON-NLS-1$
                + "deleteMethods, deleteModule.") //$NON-NLS-1$
            .booleanProperty(AWAIT_MARKERS,
                "Wait for EDT's validation and return the module's markers (default true); false returns at once.") //$NON-NLS-1$
            .enumProperty(REJECT_ON_NEW_MARKERS,
                "Undo the write when it adds EDT markers of this severity or higher to the module: errors " //$NON-NLS-1$
                    + "(ERRORS/BLOCKER/CRITICAL), major (+MAJOR), all. Default none, or the Preferences " //$NON-NLS-1$
                    + "setting. Needs awaitMarkers.", //$NON-NLS-1$
                RejectLevel.wires().toArray(new String[0]))
            .integerProperty(WAIT_SECONDS,
                "Per-call wait before a jobId is returned, default " + WriteReadinessWait.DEFAULT_WAIT_SECONDS //$NON-NLS-1$
                    + ", 0 to " + WriteReadinessWait.MAX_WAIT_SECONDS + ".", 0, WriteReadinessWait.MAX_WAIT_SECONDS) //$NON-NLS-1$ //$NON-NLS-2$
            .build();
        return withEditItems(built);
    }

    /** The {@code edits} items: one block edit each, with only the arguments its mode reads. */
    private static String withEditItems(String schema)
    {
        JsonObject object = JsonParser.parseString(schema).getAsJsonObject();
        JsonObject edits = object.getAsJsonObject("properties").getAsJsonObject(EDITS); //$NON-NLS-1$
        edits.addProperty("minItems", 1); //$NON-NLS-1$
        edits.addProperty("maxItems", BslBlockEdits.MAX_EDITS); //$NON-NLS-1$
        JsonObject item = JsonParser.parseString(JsonSchemaBuilder.object()
            .enumProperty(MODE, "The block edit", true, EDIT_MODES.toArray(new String[0])) //$NON-NLS-1$
            .stringProperty(SOURCE, "As the top-level source") //$NON-NLS-1$
            .stringProperty(OLD_SOURCE, "searchReplace: the fragment") //$NON-NLS-1$
            .stringProperty(METHOD_NAME_KEY, "replaceMethod, insertBefore, insertAfter: the anchor") //$NON-NLS-1$
            .stringArrayProperty(METHOD_NAMES, "deleteMethods: the methods") //$NON-NLS-1$
            .integerProperty(START_LINE, "replaceLines, deleteLines: first line", 1, Integer.MAX_VALUE) //$NON-NLS-1$
            .integerProperty(END_LINE, "replaceLines, deleteLines: last line", 1, Integer.MAX_VALUE) //$NON-NLS-1$
            .integerProperty(AFTER_LINE, "insertLines: the line it goes after, 0 = top", 0, Integer.MAX_VALUE) //$NON-NLS-1$
            .build()).getAsJsonObject();
        item.addProperty("additionalProperties", false); //$NON-NLS-1$
        edits.add("items", item); //$NON-NLS-1$
        return GsonProvider.toJson(object);
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String stem = ModuleAddressArguments.resultFileStem(params);
        return stem == null ? "write-module-source.md" : "write-" + stem + ".md"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, WAIT_SECONDS,
            WriteReadinessWait.DEFAULT_WAIT_SECONDS, WriteReadinessWait.MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(WAIT_SECONDS, params.get(WAIT_SECONDS),
                WriteReadinessWait.DEFAULT_WAIT_SECONDS, WriteReadinessWait.MAX_WAIT_SECONDS);
        }
        // The SWT thread never waits for a job, and deleteModule asks for consent on the caller's thread: both run
        // here and observe no markers. A write is bounded by this gate; deleteModule bounds its removal after consent.
        if (onUiThread() || MODE_DELETE_MODULE.equals(JsonUtils.extractStringArgument(params, "mode"))) //$NON-NLS-1$
        {
            return executeObserved(params, WriteRequest.from(params), ModuleMarkers.Observation.unobserved(),
                WriteStartGate.within(SYNC_RULE_WAIT_MS));
        }
        // The worker reads its own copy: the caller's map is not shared with a job that outlives the call.
        Map<String, String> copy = new LinkedHashMap<>(params);
        return runAsJob(jobs.get(), waitSeconds.intValue(), gate -> observeAndExecute(copy, gate));
    }

    /** The write inside its job: the marker watch opens first, then every step to the response. */
    private String observeAndExecute(Map<String, String> params, WriteStartGate gate)
    {
        // The module's markers (#1067) come from ONE observation of the workspace build, and its build watch is
        // opened HERE - before the request is even parsed (a large methodNames array takes time), the arguments
        // checked, the project resolved, the module read or the write planned. A save whose build is scheduled and
        // ends canceled or failed while those run has left the queue by the time the markers before the write are
        // read; only a watch that was already listening has it on record. Only the one flag that decides whether
        // to observe at all is read first. Opening only starts to listen: nothing is waited for or read until the
        // refusals have passed.
        boolean observe = observesMarkers(JsonUtils.extractBooleanArgument(params, AWAIT_MARKERS, true), false,
            onUiThread());
        ModuleMarkers.Observation markers = observe
            ? ModuleMarkers.Observation.open(markerEnvironment)
            : ModuleMarkers.Observation.unobserved();
        try
        {
            return executeObserved(params, WriteRequest.from(params), markers, gate);
        }
        finally
        {
            // The report closes the observation itself; a refusal at any step, a failed write and a failed
            // adopted-module step never reach it and end here.
            markers.close();
        }
    }

    /**
     * Runs the write as a background job and waits up to {@code waitSeconds} for it (#1341). A write that ends in
     * time answers exactly as before; otherwise the answer is the {@code jobId}, and {@code get_job_status} later
     * delivers the same answer. The job's budget bounds the wait for the module's rule: before the write starts,
     * its expiry or {@code cancel_job} wins and nothing is written; after it, the write's real outcome is reported.
     * Package-visible for tests.
     *
     * @param jobs the job registry
     * @param waitSeconds the validated per-call wait
     * @param write the write, given the gate its job admits it through; returns the tool's answer
     * @return the answer, or the pending Markdown with the {@code jobId}
     */
    static String runAsJob(BackgroundJobs jobs, int waitSeconds, Function<WriteStartGate, String> write)
    {
        if (jobs == null || jobs.isClosed())
        {
            return ToolResult.error(McpConstants.HOST_SHUTTING_DOWN + ' ' + McpConstants.NOTHING_RAN).toJson();
        }
        JobSnapshot started;
        try
        {
            started = jobs.startWithTimeoutMessages(NAME, JOB_BUDGET_MS, "Writing the module", JOB_TIMEOUT, //$NON-NLS-1$
                progress -> writeInJob(write, WriteStartGate.forJob(progress, JOB_BUDGET_MS, ANSWER_RESERVE_MS)));
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, NAME,
                PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
        }
        String jobId = started.getId();
        JobSnapshot latest = BackgroundJobPolling.await(jobs, jobId, waitSeconds);
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome(NAME + " job " + jobId + " is no longer available. " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Read the module with read_module_source before retrying.") //$NON-NLS-1$
                .put(BackgroundJobPolling.KEY_JOB_ID, jobId).toJson();
        }
        String answer;
        switch (latest.getStatus())
        {
        case RUNNING:
            return FrontMatter.create().put("tool", NAME).put(STATUS, "running") //$NON-NLS-1$ //$NON-NLS-2$
                .put(BackgroundJobPolling.KEY_JOB_ID, jobId)
                .wrapContent("Not finished yet; the outcome is known when the job ends. Poll get_job_status with " //$NON-NLS-1$
                    + "this jobId for the final answer; do not repeat the call while it runs. cancel_job stops it " //$NON-NLS-1$
                    + "only before the write starts.\n\n" + BackgroundJobRenderer.render(latest)); //$NON-NLS-1$
        case DONE:
            answer = String.valueOf(latest.getResult());
            break;
        case FAILED:
            answer = BackgroundJobPolling.failedAnswer(latest);
            break;
        default:
            answer = ToolResult.error(NAME + " job was cancelled before the write. " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put(BackgroundJobPolling.KEY_JOB_ID, jobId).toJson();
            break;
        }
        // Answered inline: the record is not left behind to evict another owner's unread result.
        BackgroundJobPolling.discardAnswered(jobs, jobId);
        return answer;
    }

    /**
     * The job's work. A failure that escapes the write is published as an error answer: before the write as one
     * that changed nothing, after it as one of unknown outcome.
     */
    private static Object writeInJob(Function<WriteStartGate, String> write, WriteStartGate gate)
        throws BackgroundJobs.MarkedFailure
    {
        try
        {
            return write.apply(gate);
        }
        catch (RuntimeException | Error e) // NOSONAR a VirtualMachineError before the write is rethrown; any failure after it is an unknown-outcome answer
        {
            if (!gate.entered())
            {
                if (e instanceof VirtualMachineError)
                {
                    throw (VirtualMachineError)e;
                }
                throw new BackgroundJobs.MarkedFailure(ToolResult.error(NAME + " failed before the write: " //$NON-NLS-1$
                    + PlatformFailures.describe(e) + ". " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(), null); //$NON-NLS-1$
            }
            Log.error(NAME + " job failed after the write started", e); //$NON-NLS-1$
            throw new BackgroundJobs.MarkedFailure(ToolResult.errorWithUnknownMutationOutcome(NAME
                + " failed after the write started: " + PlatformFailures.describe(e) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Read the module with read_module_source before retrying.") //$NON-NLS-1$
                .toJson(), ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
        }
    }

    /**
     * Whether a call observes the workspace build for its marker report: not with {@code awaitMarkers=false}, not
     * for {@code deleteModule} (it reports no markers) and not on the SWT thread (nothing may wait there).
     */
    static boolean observesMarkers(boolean awaitMarkers, boolean deleteModule, boolean uiThread)
    {
        return awaitMarkers && !deleteModule && !uiThread;
    }

    /**
     * {@link #execute} once the marker observation is open: every step from the argument checks to the response.
     *
     * @param markers the open marker observation, or the unobserved one; the caller closes it
     * @param gate bounds the wait for the module's rule and admits the write (#1341)
     */
    private String executeObserved(Map<String, String> params, WriteRequest req, ModuleMarkers.Observation markers,
        WriteStartGate gate)
    {
        req.startGate = gate;
        req.overwriteEnabled = wholeModuleOverwrite.get();
        String argumentError = argumentsError(params, req);
        if (argumentError != null)
        {
            return argumentError;
        }

        // 4. Validate project
        ProjectContext ctx = ProjectContext.of(req.projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(req.projectName)).toJson();
        }
        IProject project = ctx.project();
        // A project this server just switched still holds the previous branch's model; the write of an adopted
        // module exports its owner's .mdo from that model over the checked-out file (#922).
        String reload = ProjectStateChecker.checkoutReloadErrorOrNull(project);
        if (reload != null)
        {
            return ToolResult.error(reload).toJson();
        }

        AtomicBoolean mutationEntered = new AtomicBoolean();
        AtomicBoolean mutationCommitted = new AtomicBoolean();
        // The contentHash of the text this call wrote, set together with mutationCommitted (#978).
        AtomicReference<String> writtenHash = new AtomicReference<>();
        try
        {
            // 5. Resolve the module address; a missing file is created by mode=create (or replace) only.
            ModuleAddressArguments.Outcome target =
                ModuleAddressArguments.read(params, ctx, ModuleAddressArguments.Need.FILE_MAY_BE_MISSING);
            if (!target.ok())
            {
                return target.errorJson();
            }
            IFile file = target.module().file();
            req.address = target.module().address();
            req.modulePath = BslModuleFiles.sourceRelativePath(file);
            boolean fileExists = target.module().fileExists();

            // A form module of an external data source table / cube / dimension table is created only
            // beside an existing Form.form: otherwise the write would leave an orphan folder (#1149).
            String orphan = missingNestedFormError(file, fileExists);
            if (orphan != null)
            {
                return orphan;
            }

            // Only create (and the deprecated replace) writes a module that does not exist yet.
            if (!fileExists && !req.isWhole())
            {
                return ToolResult.error(ModuleAddressArguments.missingFileMessage(req.address)).toJson();
            }

            // 6. The metadata root, resolved ONCE and here - where the vendor guard always resolved it, so
            // the order of the refusals is unchanged - for the guard and for the adopted-module step after
            // the write (#711). Then vendor support: the module and the object that owns it must be
            // editable (#642).
            ProjectContext.ConfigurationResult root = ctx.resolveMetadataRoot();
            if (!root.ok())
            {
                return root.errorJson();
            }
            String locked = ReadToolExecution.dispatchReadToolOnCaller(project.getName(),
                NAME + ": vendor-support check", () -> vendorSupportError(req, ctx, root, file), //$NON-NLS-1$
                e -> writeFailure(e, mutationEntered, mutationCommitted, writtenHash));
            if (locked != null)
            {
                return locked;
            }
            if (req.isDeleteModule())
            {
                return deleteModule(req, file, root.scope(), mutationEntered, mutationCommitted);
            }
            // 7. A copy (#978): the methods' text is cut from the source module here, server-side; the source
            // is only read, so it needs no vendor guard and no adopted-module step of its own.
            if (req.isCopy())
            {
                String copyError = prepareCopy(params, req, project, file, fileExists);
                if (copyError != null)
                {
                    return copyError;
                }
            }

            return writeModule(req, file, fileExists, root.scope(), mutationEntered, mutationCommitted,
                writtenHash, markers);
        }
        catch (Exception e)
        {
            return writeFailure(e, mutationEntered, mutationCommitted, writtenHash);
        }
    }

    /**
     * Steps 2 and 3 of {@link #executeObserved}: the arguments, the reject setting (stored on the request) and the
     * address syntax, in that order.
     *
     * @return the refusal, or {@code null} when the call may look at the project
     */
    private String argumentsError(Map<String, String> params, WriteRequest req)
    {
        // 2. Validate required parameters
        String argError = validateWriteArguments(params, req);
        if (argError != null)
        {
            return argError;
        }

        RejectSetting reject = resolveRejectSetting(req.rejectOnNewMarkers, req.awaitMarkers, req.isDeleteModule(),
            preferenceLevel);
        if (reject.error != null)
        {
            return reject.error;
        }
        req.rejectLevel = reject.level;
        req.rejectFromPreferences = reject.fromPreferences;

        // 3. A malformed address is refused before the project is looked at.
        return ModuleAddressArguments.refusalWithoutModel(params);
    }

    /** The vendor-support refusal of the write: of a module deletion, or of the module and its owner. */
    private static String vendorSupportError(WriteRequest req, ProjectContext ctx,
        ProjectContext.ConfigurationResult root, IFile file)
    {
        return req.isDeleteModule()
            ? deletionVendorSupportError(root.scope(), file)
            : vendorSupportRefusal(ctx, root, file);
    }

    /**
     * The error JSON of a write that failed with {@code e}: a refusal before the mutation as it is, any other
     * failure as a write or preparation failure, marked by how far the mutation got.
     */
    private static String writeFailure(Exception e, AtomicBoolean mutationEntered, AtomicBoolean mutationCommitted,
        AtomicReference<String> writtenHash)
    {
        String refusal = Refusals.messageOf(e);
        String message;
        if (refusal != null && !mutationEntered.get())
        {
            message = refusal;
        }
        else
        {
            message = (mutationEntered.get() ? "Failed to write file: " : "Failed to prepare module write: ") //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage();
        }
        ToolResult error;
        if (mutationCommitted.get())
        {
            error = withWrittenHash(ToolResult.errorAfterMutation(message), writtenHash.get());
        }
        else if (mutationEntered.get())
        {
            error = ToolResult.errorWithUnknownMutationOutcome(message);
        }
        else
        {
            error = ToolResult.error(message);
        }
        return error.toJson();
    }

    /**
     * The vendor-support refusal for writing {@code file}, as ready JSON: the module (when it
     * exists) and the object that owns it must be editable. The caller has already refused a
     * project whose metadata root cannot be read (fail closed).
     *
     * @param ctx the resolved project
     * @param root the project's resolved metadata root
     * @param file the module file
     * @return the error JSON, or {@code null} when the write may proceed
     */
    private static String vendorSupportRefusal(ProjectContext ctx, ProjectContext.ConfigurationResult root,
        IFile file)
    {
        String refusal = VendorSupportGuard.refusalForModuleFile(ctx.project(), root.scope(), file);
        return refusal == null ? null : ToolResult.error(refusal).toJson();
    }

    private static String deletionVendorSupportError(MetadataScope scope, IFile file)
    {
        String refusal = VendorSupportGuard.refusalForSourceRelativeModuleFile(file.getProject(), scope, file);
        return refusal == null ? null : ToolResult.error(refusal).toJson();
    }

    /**
     * Resolves and reads the source module of a copy and cuts the named methods out of it (#978), setting
     * {@link WriteRequest#copy}. The source is addressed by fromFqn + fromModuleType in the project
     * {@link #copySourceProject} names; it must exist and differ from the target. The text is decoded strictly - a
     * malformed byte would otherwise be copied as a replacement character - and the token answered as
     * {@code fromContentHash} is taken over that very text.
     *
     * @return the error JSON, or {@code null} when the copy is ready
     */
    private static String prepareCopy(Map<String, String> params, WriteRequest req, IProject project, IFile target,
        boolean targetExists) throws Exception
    {
        // A copy never overwrites: create (or replace) only writes a module that is missing or blank (#1430).
        if (req.isWhole() && targetExists && !BslModuleText.readFileText(target).isBlank())
        {
            return copyOverCodeRefusal(req);
        }
        IProject sourceProject = copySourceProject(req.fromProjectName, project);
        ModuleAddressArguments.Outcome from =
            ModuleAddressArguments.readCopySource(params, ProjectContext.of(sourceProject.getName()));
        if (!from.ok())
        {
            return from.errorJson();
        }
        BslModuleAddress source = from.module().address();
        return readCopySource(req, target, source, from.module().file(),
            interceptionVeto(sourceProject, project, source, req.address));
    }

    /** A copy with create or replace into a module that holds code: refused, naming the inserting modes. */
    private static String copyOverCodeRefusal(WriteRequest req)
    {
        return ToolResult.error("fromFqn with mode=" + req.mode + " creates a new module, but '" //$NON-NLS-1$ //$NON-NLS-2$
            + req.address.describe() + "' already exists. Nothing was written. Copy into it with mode=append, " //$NON-NLS-1$
            + "insertBefore or insertAfter.").toJson(); //$NON-NLS-1$
    }

    /**
     * #1400: why the copy may NOT carry an interception method, or {@code null} when it may. An interception
     * annotation names a method of the extended module, so it keeps its meaning only in the same module (equal
     * module addresses, case ignored) of another extension of the same base configuration. A base that cannot be
     * resolved is never assumed equal.
     */
    static String interceptionVeto(IProject sourceProject, IProject targetProject, BslModuleAddress source,
        BslModuleAddress target)
    {
        if (sourceProject.equals(targetProject))
        {
            return "the copy stays in one project"; //$NON-NLS-1$
        }
        if (!source.describe().equalsIgnoreCase(target.describe()))
        {
            return "'" + target.describe() + "' is another module than '" + source.describe() + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        for (IProject project : List.of(targetProject, sourceProject))
        {
            if (!ExtensionOriginUtils.isExtensionProject(project))
            {
                return "project '" + project.getName() + "' is not a configuration extension"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        IProject targetBase = ExtensionOriginUtils.resolveBaseProject(targetProject);
        IProject sourceBase = ExtensionOriginUtils.resolveBaseProject(sourceProject);
        if (targetBase == null || sourceBase == null)
        {
            return "the base configuration of extension '" //$NON-NLS-1$
                + (targetBase == null ? targetProject : sourceProject).getName() + "' cannot be resolved"; //$NON-NLS-1$
        }
        if (!targetBase.equals(sourceBase))
        {
            return "'" + sourceProject.getName() + "' extends '" + sourceBase.getName() + "' but '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + targetProject.getName() + "' extends '" + targetBase.getName() + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * The project a copy reads {@code fromFqn} from: the open project {@code fromProjectName} names
     * (#1400), else the target's own. The one place that answers where a copy's source lives.
     *
     * @throws IllegalArgumentException the refusal of a missing or closed {@code fromProjectName}
     */
    static IProject copySourceProject(String fromProjectName, IProject target)
    {
        if (fromProjectName == null)
        {
            return target;
        }
        ProjectContext source = ProjectContext.of(fromProjectName);
        if (!source.exists())
        {
            throw Refusals.argument(ProjectContext.notFoundMessage(fromProjectName) + " Nothing was written."); //$NON-NLS-1$
        }
        if (!source.isOpen())
        {
            throw Refusals.argument("Project is closed: " + fromProjectName //$NON-NLS-1$
                + ". Open it in EDT before copying from it. Nothing was written."); //$NON-NLS-1$
        }
        return source.project();
    }

    private static String readCopySource(WriteRequest req, IFile target, BslModuleAddress from, IFile source,
        String interceptionVeto) throws Exception
    {
        String sourceLabel = from.describe();
        if (source.equals(target) || source.getFullPath().equals(target.getFullPath()))
        {
            return ToolResult.error("Copy source '" + sourceLabel + "' is the target module itself. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Copy between two different modules.").toJson(); //$NON-NLS-1$
        }
        String text;
        try
        {
            text = BslModuleText.readFileText(source, true);
        }
        catch (java.nio.charset.CharacterCodingException e)
        {
            return ToolResult.error("Copy source '" + sourceLabel + "' is not valid text in its encoding, so " //$NON-NLS-1$ //$NON-NLS-2$
                + "its methods cannot be copied byte for byte. Nothing was written.").toJson(); //$NON-NLS-1$
        }
        BslMethodTransfer.Result extracted =
            BslMethodTransfer.extract(splitSourceLines(text), req.methodNames, sourceLabel, interceptionVeto);
        if (extracted.failed())
        {
            return ToolResult.error(extracted.error).toJson();
        }
        req.copy = new Copy(extracted.lines, extracted.methods, ModuleAddressAnswer.of(from), ContentHash.of(text),
            req.fromProjectName);
        return null;
    }

    /**
     * Parsed and defaulted {@code write_module_source} request inputs, bundled into one
     * holder so the write helpers take a single seam instead of a long parameter list
     * (avoids the &gt;7-parameter smell on {@link #computeNewLines}). {@code mode} is
     * defaulted to {@link #MODE_SEARCH_REPLACE} at construction exactly as the inline flow
     * did; {@code address} and {@code modulePath} are set once the module is resolved.
     */
    private static final class WriteRequest
    {
        final String projectName;
        /** The resolved module, set by {@link #executeObserved}. */
        BslModuleAddress address;
        /** The resolved module file relative to {@code src/}, for the platform seams; never answered. */
        String modulePath;
        String source;
        final String oldSource;
        final String mode;
        final String methodName;
        final boolean skipSyntaxCheck;
        final String syntaxErrors;
        final boolean normalizeInvalidCharacters;
        final String expectedSource;
        final boolean overwrite;
        final String expectedHash;
        /** Whether to wait for EDT's validation and report the module's markers (#1067). */
        final boolean awaitMarkers;
        /**
         * The {@code rejectOnNewMarkers} the caller sent, {@code null} only when it sent none (#1067): an empty
         * value is a supplied one, refused as an unknown level and never replaced by the Preferences.
         */
        final String rejectOnNewMarkers;
        /** The effective level, set by {@link #executeObserved} once the arguments passed. */
        RejectLevel rejectLevel = RejectLevel.NONE;
        /** Whether {@link #rejectLevel} comes from the Preferences and not from the call. */
        boolean rejectFromPreferences;
        /** Bounds the wait for the module's rule and admits the write (#1341); set by {@link #executeObserved}. */
        WriteStartGate startGate;
        /** Whether fromFqn or fromModuleType was sent: the methods are copied from another module (#978). */
        final boolean copyRequested;
        /** The project of the copy source when it is not {@link #projectName}, or {@code null} (#1400). */
        final String fromProjectName;
        /** The names sent in {@code methodNames}, trimmed (blank entries kept, to be refused), or {@code null}. */
        final List<String> methodNames;
        /** The copy (fromFqn) of a validated request: the methods' lines, declared names and source token. */
        Copy copy;
        /** The line arguments of a line mode, {@code null} when not sent (#1430). */
        final Integer startLine;
        final Integer endLine;
        final Integer afterLine;
        /** Why a line argument or {@code edits} cannot be read, or {@code null}. */
        final String argumentError;
        /** The {@code edits} of the call, or {@code null} when it sent none (#1430). */
        final List<BlockEdit> edits;
        /** Whether the deprecated whole-module overwrite is on for this call; set by {@link #executeObserved}. */
        boolean overwriteEnabled;
        /** Whether the call sent a mode at all. */
        final boolean modeSent;

        private WriteRequest(Map<String, String> params)
        {
            this.projectName = JsonUtils.extractStringArgument(params, PROJECT_NAME);
            this.copyRequested = isSent(params, McpKeys.FROM_FQN) || isSent(params, McpKeys.FROM_MODULE_TYPE);
            String fromProject = JsonUtils.extractStringArgument(params, FROM_PROJECT_NAME);
            // An explicitly blank one is kept, so it is refused rather than read as "the same project".
            this.fromProjectName = fromProject;
            this.methodNames = trimmed(JsonArrayArguments.extractArrayArgument(params, METHOD_NAMES));
            // Kept RAW here (NOT \r\n-normalized) so validateWriteArguments measures the
            // exact same length the inline flow did; the \r\n->\n normalization happens in
            // writeModule, just like the original try block did, before any content compute.
            this.source = JsonUtils.extractStringArgument(params, SOURCE);
            this.oldSource = JsonUtils.extractStringArgument(params, OLD_SOURCE);
            String rawMode = JsonUtils.extractStringArgument(params, "mode"); //$NON-NLS-1$
            String rawEdits = JsonUtils.extractStringArgument(params, MODE_EDITS);
            // A copy appends by default: its methods are not a fragment to search for.
            String defaultMode = this.copyRequested ? MODE_APPEND : MODE_SEARCH_REPLACE;
            if (rawEdits != null)
            {
                this.mode = MODE_EDITS;
            }
            else
            {
                this.mode = rawMode == null || rawMode.isEmpty() ? defaultMode : rawMode;
            }
            this.modeSent = rawMode != null;
            List<String> errors = new ArrayList<>();
            this.startLine = lineArgument(JsonUtils.extractStringArgument(params, START_LINE), START_LINE, errors);
            this.endLine = lineArgument(JsonUtils.extractStringArgument(params, END_LINE), END_LINE, errors);
            this.afterLine = lineArgument(JsonUtils.extractStringArgument(params, AFTER_LINE), AFTER_LINE, errors);
            this.edits = rawEdits == null ? null : BlockEdit.parseAll(rawEdits, errors);
            this.argumentError = errors.isEmpty() ? null : errors.get(0);
            this.methodName = JsonUtils.extractStringArgument(params, METHOD_NAME_KEY);
            this.skipSyntaxCheck = JsonUtils.extractBooleanArgument(params, "skipSyntaxCheck", false); //$NON-NLS-1$
            this.syntaxErrors = JsonUtils.extractStringArgument(params, SYNTAX_ERRORS);
            this.normalizeInvalidCharacters =
                JsonUtils.extractBooleanArgument(params, "normalizeInvalidCharacters", true); //$NON-NLS-1$
            this.expectedSource = JsonUtils.extractStringArgument(params, EXPECTED_SOURCE);
            this.overwrite = JsonUtils.extractBooleanArgument(params, OVERWRITE, false);
            this.expectedHash = JsonUtils.extractStringArgument(params, "expectedHash"); //$NON-NLS-1$
            this.awaitMarkers = JsonUtils.extractBooleanArgument(params, AWAIT_MARKERS, true);
            this.rejectOnNewMarkers = suppliedRejectLevel(params);
        }

        static WriteRequest from(Map<String, String> params)
        {
            return new WriteRequest(params);
        }

        private static boolean isSent(Map<String, String> params, String key)
        {
            String value = JsonUtils.extractStringArgument(params, key);
            return value != null && !value.isEmpty();
        }

        private static List<String> trimmed(List<String> raw)
        {
            if (raw == null)
            {
                return null; // NOSONAR absent, not empty: methodNames was not sent
            }
            List<String> names = new ArrayList<>(raw.size());
            for (String name : raw)
            {
                names.add(name == null ? "" : name.trim()); //$NON-NLS-1$
            }
            return names;
        }

        boolean isCopy()
        {
            return copyRequested;
        }

        boolean isDelete()
        {
            return MODE_DELETE_METHODS.equals(mode);
        }

        boolean isDeleteModule()
        {
            return MODE_DELETE_MODULE.equals(mode);
        }

        boolean isReplaceAll()
        {
            return MODE_REPLACE_ALL.equals(mode);
        }

        boolean isEdits()
        {
            return MODE_EDITS.equals(mode);
        }

        /** Whether the module is written whole: create, or the deprecated replace. */
        boolean isWhole()
        {
            return MODE_CREATE.equals(mode) || MODE_REPLACE.equals(mode);
        }

        /** The block edits of the call: its {@code edits}, or its single block edit; empty for any other mode. */
        List<BlockEdit> blockEdits()
        {
            if (edits != null)
            {
                return edits;
            }
            if (!EDIT_MODES.contains(mode))
            {
                return List.of();
            }
            return List.of(new BlockEdit(-1, mode, source, oldSource, methodName, methodNames, startLine, endLine,
                afterLine));
        }

        private static Integer lineArgument(String raw, String name, List<String> errors)
        {
            if (raw == null)
            {
                return null;
            }
            Integer value = JsonNumbers.parseIntegralInt(raw);
            if (value == null)
            {
                errors.add(name + " must be a whole number, got '" + raw + "'. Nothing was written."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return value;
        }
    }

    /**
     * One block edit (#1430): a single-edit call's own arguments, or one item of {@code edits}. Positions refer to
     * the module as read.
     */
    static final class BlockEdit
    {
        private static final List<String> KEYS = List.of(MODE, SOURCE, OLD_SOURCE, METHOD_NAME_KEY, METHOD_NAMES,
            START_LINE, END_LINE, AFTER_LINE);

        /** The item's index in {@code edits}, or -1 for a single-edit call. */
        final int index;
        final String mode;
        /** The new text, CRLF already turned into LF by {@link #normalized}. */
        String source;
        final String oldSource;
        final String methodName;
        final List<String> methodNames;
        final Integer startLine;
        final Integer endLine;
        final Integer afterLine;

        BlockEdit(int index, String mode, String source, String oldSource, String methodName, // NOSONAR one edit's arguments
            List<String> methodNames, Integer startLine, Integer endLine, Integer afterLine)
        {
            this.index = index;
            this.mode = mode;
            this.source = source;
            this.oldSource = oldSource;
            this.methodName = methodName;
            this.methodNames = methodNames;
            this.startLine = startLine;
            this.endLine = endLine;
            this.afterLine = afterLine;
        }

        /** How a message names this edit. */
        String label()
        {
            return index < 0 ? MODE_PREFIX + mode : EDITS_PREFIX + index + "] (" + mode + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** The index a splice carries: 0 for a single-edit call. */
        int spliceIndex()
        {
            return Math.max(index, 0);
        }

        boolean isLineMode()
        {
            return MODE_REPLACE_LINES.equals(mode) || MODE_INSERT_LINES.equals(mode) || MODE_DELETE_LINES.equals(mode);
        }

        /** Whether the boundary rule judges this edit: a text or line edit. */
        boolean isTextEdit()
        {
            return MODE_SEARCH_REPLACE.equals(mode) || isLineMode();
        }

        static List<BlockEdit> parseAll(String raw, List<String> errors)
        {
            JsonElement parsed;
            try
            {
                parsed = JsonParser.parseString(raw);
            }
            catch (RuntimeException e)
            {
                errors.add("edits must be a JSON array of objects. Nothing was written."); //$NON-NLS-1$
                return List.of();
            }
            if (!parsed.isJsonArray())
            {
                errors.add("edits must be a JSON array of objects. Nothing was written."); //$NON-NLS-1$
                return List.of();
            }
            List<BlockEdit> edits = new ArrayList<>();
            int index = 0;
            for (JsonElement element : parsed.getAsJsonArray())
            {
                BlockEdit edit = element.isJsonObject() ? parse(index, element.getAsJsonObject(), errors) : null;
                if (edit == null)
                {
                    if (!element.isJsonObject())
                    {
                        errors.add(EDITS_PREFIX + index + "] must be an object {mode, ...}. Nothing was written."); //$NON-NLS-1$
                    }
                    return List.of();
                }
                edits.add(edit);
                index++;
            }
            return edits;
        }

        private static BlockEdit parse(int index, JsonObject item, List<String> errors)
        {
            String where = EDITS_PREFIX + index + "]"; //$NON-NLS-1$
            for (String key : item.keySet())
            {
                if (!KEYS.contains(key))
                {
                    errors.add(where + " has unknown key '" + key + "'. An item takes " + String.join(", ", KEYS) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + NOTHING_WRITTEN);
                    return null;
                }
            }
            try
            {
                List<String> names = null;
                if (item.has(METHOD_NAMES))
                {
                    names = new ArrayList<>();
                    for (JsonElement name : item.getAsJsonArray(METHOD_NAMES))
                    {
                        names.add(name.isJsonNull() ? "" : name.getAsString().trim()); //$NON-NLS-1$
                    }
                }
                return new BlockEdit(index, text(item, MODE), text(item, SOURCE), text(item, OLD_SOURCE),
                    text(item, METHOD_NAME_KEY), names, number(item, START_LINE), number(item, END_LINE),
                    number(item, AFTER_LINE));
            }
            catch (RuntimeException e)
            {
                errors.add(where + " has a value of the wrong type: strings for mode, source, oldSource and " //$NON-NLS-1$
                    + "methodName, an array of strings for methodNames, whole numbers for the lines. " //$NON-NLS-1$
                    + "Nothing was written."); //$NON-NLS-1$
                return null;
            }
        }

        private static String text(JsonObject item, String key)
        {
            JsonElement value = item.get(key);
            if (value == null || value.isJsonNull())
            {
                return null;
            }
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            {
                throw new IllegalArgumentException(key);
            }
            return value.getAsString();
        }

        private static Integer number(JsonObject item, String key)
        {
            JsonElement value = item.get(key);
            if (value == null || value.isJsonNull())
            {
                return null;
            }
            Integer number = value.isJsonPrimitive() ? JsonNumbers.parseIntegralInt(value.getAsString()) : null;
            if (number == null)
            {
                throw new IllegalArgumentException(key);
            }
            return number;
        }

        /** This edit with CRLF in its text turned into LF, as the single-edit flow does. */
        void normalized()
        {
            if (source != null)
            {
                source = source.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /**
     * What a copy (fromFqn) takes from its source module (#978): the lines of the named methods, their
     * names as declared, the source's address and the {@code contentHash} of the very text the lines were
     * cut from - the token a later {@code mode=deleteMethods} on the source carries as {@code expectedHash}, so
     * it deletes exactly what was copied.
     */
    static final class Copy
    {
        final List<String> lines;
        final List<String> methods;
        final ModuleAddressAnswer from;
        final String fromContentHash;
        /** The source's project when it is not the target's, or {@code null} (#1400). */
        final String fromProjectName;

        Copy(List<String> lines, List<String> methods, ModuleAddressAnswer from, String fromContentHash,
            String fromProjectName)
        {
            this.lines = lines;
            this.methods = methods;
            this.from = from;
            this.fromContentHash = fromContentHash;
            this.fromProjectName = fromProjectName;
        }
    }

    /**
     * The body of {@link #execute} that runs once the project/file is resolved: reads the
     * current content, applies the optimistic-lock + syntax guards, then WRITES the module
     * and builds the success response. Kept under {@link #execute}'s {@code try} so any
     * {@link Exception} reaches the SAME {@code catch} as before; declares
     * {@code throws Exception} because {@link #computeNewLines}/{@link #writeFile} do.
     *
     * @param req the parsed request (its {@code modulePath} is already resolved)
     * @param file the resolved module file
     * @param fileExists whether {@code file} already exists on disk
     * @param scope the project's metadata root, for the adopted-module step after the write
     * @param markers the marker observation, open since the call began, or the unobserved one
     * @return the success response, or a ready {@link ToolResult#error} JSON payload from a
     *         guard (returned verbatim) — the same value in the same case as the inline flow; once
     *         the text is written, a failed adopted-module step answers instead with a
     *         {@link ToolResult#errorAfterMutation} payload ({@code mutationCommitted:true}), see
     *         {@link #finishWrite}
     */
    private String writeModule(WriteRequest req, IFile file, boolean fileExists, MetadataScope scope, // NOSONAR the facts of execute, passed on unchanged
        AtomicBoolean mutationEntered, AtomicBoolean mutationCommitted, AtomicReference<String> writtenHash,
        ModuleMarkers.Observation markers) throws Exception
    {
        // Normalize source: \r\n -> \n (same point and order as the inline try block,
        // i.e. AFTER validateWriteArguments measured the raw length).
        // A copy or a deletion (#978) carries no source: copied methods are existing code moved as it is, never
        // normalized, so the deletion that finishes a move removes exactly the text that was copied.
        if (req.source == null)
        {
            req.source = ""; //$NON-NLS-1$
        }
        req.source = req.source.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (req.edits != null)
        {
            req.edits.forEach(BlockEdit::normalized);
        }

        // Character normalization is part of planning: fragment context depends on the module revision.
        // Read the module, check the guards and compute the new lines. For a guarded write this is done once
        // more under the file's modify rule below; this first pass answers every refusal before any lock is taken.
        WritePlan plan = planWrite(req, file, fileExists);
        if (plan.error != null)
        {
            return plan.error;
        }

        // The refusals have passed, so the marker observation - listening since the call began - takes its
        // baseline now. Everything that can wait is done here, before any rule is taken: a build or validation an
        // earlier save left behind is waited for - bounded, the build needs the workspace lock - and the markers
        // before the write, the base of newMarkers, are read (bounded, on a job of its own). Under the modify rule
        // the baseline is only CONFIRMED, without waiting: when the module or the workspace moved since the read
        // it is unknown and newMarkers is not offered. On the SWT thread, and with awaitMarkers=false, nothing is
        // watched, read or waited for at all.
        markers.takeBaseline(req.projectName, req.modulePath, fileExists, () -> synchronizedStamp(file));
        return writePlanned(req, file, fileExists, scope, mutationEntered, mutationCommitted, writtenHash, plan,
            markers);
    }

    /**
     * The rest of {@link #writeModule} once the first plan has passed and the marker baseline is taken: the
     * write itself - for an existing module a compare-and-write under the file's modify rule - and the response.
     *
     * @param firstPlan the plan computed before any lock was taken
     * @param markers the open marker observation with its baseline taken, or the unobserved one
     * @return what {@link #writeModule} returns
     */
    private String writePlanned(WriteRequest req, IFile file, boolean fileExists, MetadataScope scope, // NOSONAR the facts of writeModule, passed on unchanged
        AtomicBoolean mutationEntered, AtomicBoolean mutationCommitted, AtomicReference<String> writtenHash,
        WritePlan firstPlan, ModuleMarkers.Observation markers) throws Exception // NOSONAR passes on the Exception that writeExisting and writeNew declare
    {
        boolean guarded = req.rejectLevel != RejectLevel.NONE;
        // The folders THIS call makes for a new module, deepest first (collected for a guarded creation only): all
        // a rollback may remove besides the file.
        List<IFolder> createdFolders = new ArrayList<>();
        // An existing module is planned once more and written inside ONE workspace operation; a new one is created
        // from the plan above. Either way the write is over when this returns.
        WriteProgress progress = new WriteProgress(mutationEntered, mutationCommitted, writtenHash);
        Landed landed = fileExists
            ? writeExisting(file, guarded, () -> planWrite(req, file, true).withSyntaxCheck(req.syntaxErrors),
                markers::confirmBaseline, req.startGate, progress)
            : writeNew(file, firstPlan.withSyntaxCheck(req.syntaxErrors), guarded, createdFolders, req.startGate,
                progress);
        if (landed.plan.error != null)
        {
            return landed.plan.error;
        }
        // The plan the write ran on - the one computed under the modify rule for an existing module.
        WritePlan plan = landed.plan;
        BslSyntaxDiagnostics.Report syntax = plan.syntaxCheck.finish(fileContent(plan.newLines, plan.lineDelimiter));
        // What a rollback is checked against (#1067); null when none may be offered.
        ModuleRollback.Snapshot rollback = landed.rollback;
        List<String> newLines = plan.newLines;
        int totalOriginal = plan.totalOriginal;
        List<String> stillCalled = plan.stillCalled;
        List<String> deletedMethods = plan.deletedMethods;
        String duplicateWarning = plan.duplicateWarning;
        BslWholeWordReplace.Result replaceAll = plan.replaceAll;

        // The module of an object ADOPTED into an extension gets the state EDT's UI records in the owner's
        // .mdo when code is added to an adopted module - Extended - recorded at once (#711): EDT's own
        // listener sets it only in the model and never saves the .mdo. Every other module is untouched and
        // answers as before. A dry run (#465) must skip this step - it changes the model and exports the
        // owner's .mdo.
        String contentHash = writtenHash.get();
        RejectSetting setting = new RejectSetting(req.rejectLevel, req.rejectFromPreferences, null);
        // The wait for EDT's validation runs in the report: after the write, outside the modify rule and every
        // transaction. The observation has been open across the adopted-module step too, so a build that failed
        // while an adopted module's .mdo was exported is on its record.
        Supplier<ModuleMarkers.Report> report = () -> markerReport(req.awaitMarkers, onUiThread(), req.modulePath,
            () -> markers.report(WrittenObjectMarkers.VALIDATION_BUDGET_MS,
                () -> moduleStillHolds(file, contentHash)));
        return finishGuardedWrite(setting.level, rollback != null, report,
            () -> ModuleRollback.restore(rollback, ModuleRollback.platform(file, createdFolders)),
            () -> AdoptedModuleState.ensureExtended(file.getProject(), scope, file.getProjectRelativePath().toString()),
            contentHash, new GuardedResponses()
            {
                @Override
                public String success(AdoptedModuleState.Result moduleState, ModuleMarkers.Report markerReport,
                    NewMarkerGate.Decision decision)
                {
                    return buildSuccessResponse(new ModuleWrite(req.projectName, req.modulePath, req.mode,
                        req.skipSyntaxCheck, newLines, fileExists, totalOriginal),
                        new TextReport(contentHash, plan.characters == null ? null : plan.characters.summary(),
                            plan.characters, syntax),
                        moduleState,
                        withBlock(methodFacts(req, deletedMethods, stillCalled, duplicateWarning, replaceAll),
                            plan.editReport, plan.structureWarning),
                        markerReport,
                        setting.level == RejectLevel.NONE ? null : new Guard(setting, decision, req.modulePath));
                }

                @Override
                public String rejected(ModuleMarkers.Report markerReport, NewMarkerGate.Decision decision,
                    ModuleRollback.Outcome outcome)
                {
                    return rejectedResponse(req.projectName, req.modulePath, req.mode, req.isCopy(), setting,
                        markerReport, decision, outcome, rollback.beforeHash());
                }
            });
    }

    /**
     * What a write left: the plan it ran on - or the refusal that stopped it before anything was written - and what
     * a rollback of it is checked against. Package-visible for tests.
     */
    static final class Landed
    {
        /** The plan the write ran on; with an {@code error}, the answer of a write that did not happen. */
        final WritePlan plan;
        /** What a rollback of this write is checked against (#1067); {@code null} when none may be offered. */
        final ModuleRollback.Snapshot rollback;

        Landed(WritePlan plan, ModuleRollback.Snapshot rollback)
        {
            this.plan = plan;
            this.rollback = rollback;
        }

        static Landed refused(String error)
        {
            return new Landed(WritePlan.refused(error), null);
        }
    }

    /**
     * How far a write got, for the answer to a failure after it: whether the mutation was entered, whether it was
     * committed, and the {@code contentHash} of the text written (set together with {@code committed}).
     * Package-visible for tests.
     */
    record WriteProgress(AtomicBoolean entered, AtomicBoolean committed, AtomicReference<String> writtenHash)
    {
    }

    /**
     * The write of an EXISTING module: a compare-and-write inside ONE workspace operation that holds
     * {@link #guardedWriteRule}. Package-visible for tests.
     * <p>
     * Method-targeted writes always carry a hash and build a whole replacement module in memory, so a concurrent
     * change must not be overwritten. Re-reading the hash and then writing as two operations leaves a window
     * between them; the two run inside one operation holding the file's modify rule, which is what actually
     * excludes another workspace writer (an editor save, another tool) for the whole compare-and-write. A process
     * writing the file outside Eclipse is not covered - {@code IFile.setContents(FORCE)} has no compare-and-swap -
     * but it IS seen by the guard's own read. A deletion (expectedHash required) and a copy into an existing
     * module splice whole methods the same way, so they take the same compare-and-write (#978), and so do the text
     * modes - searchReplace, append, replace (#987). Under the rule the module is READ AGAIN and the plan recomputed
     * from that text ({@code planner}): an edit saved after the first read is neither overwritten nor left out of
     * the duplicate check, and a name that appeared meanwhile refuses a copy.
     * <p>
     * The steps, in this order:
     * <ol>
     * <li>guarded only: a module that is out of sync with the disk is refreshed. A guarded write does not FORCE
     * (#1067), so without this a module that something saved outside the resource API would be refused on every
     * retry; after it the plan is built from the text the disk holds, and only a save landing later is refused;</li>
     * <li>the plan, from the text the module holds now; a refused plan ends the write;</li>
     * <li>replaceAll only: the text the plan edited is compared with the file once more;</li>
     * <li>guarded only: the raw bytes the write replaces are read (without force) and kept only when they decode
     * to the text the plan was built from; otherwise no rollback is offered;</li>
     * <li>the marker baseline is confirmed - a non-blocking probe: no wait, no job and no marker read under the
     * rule;</li>
     * <li>the write - guarded without FORCE, so the platform refuses a module that changed on disk after step 1,
     * and that is answered as a stale module: nothing was written;</li>
     * <li>guarded only: the rollback snapshot, holding the digest of the exact bytes written.</li>
     * </ol>
     *
     * @param guarded whether the call asks for a marker check ({@code rejectOnNewMarkers} above {@code none})
     * @param planner computes the plan from the text the module holds at the moment it is called
     * @param confirmBaseline confirms the marker baseline right before the write
     * @param gate bounds the wait for the rule and admits the write right before it (#1341)
     * @return the plan the write ran on with its rollback snapshot, or the refusal of a write that did not happen
     */
    static Landed writeExisting(IFile file, boolean guarded, Callable<WritePlan> planner, Runnable confirmBaseline,
        WriteStartGate gate, WriteProgress progress) throws Exception
    {
        // The workspace comes from the resource itself - tools/impl must not add another
        // ResourcesPlugin.getWorkspace() copy (rule #4, enforced by ProjectContextAdoptionRatchetTest).
        IWorkspace workspace = file.getWorkspace();
        return runUnderRule(file, guardedWriteRule(workspace.getRuleFactory(), file, guarded), gate,
            () -> writeUnderRule(file, guarded, planner, confirmBaseline, gate, progress));
    }

    /**
     * Runs {@code body} inside ONE workspace operation holding {@code rule}. The wait for the rule is bounded by the
     * gate (#1341): when it gives up before the operation runs, the operation never runs and the answer is the
     * gate's refusal - nothing was written.
     */
    private static Landed runUnderRule(IFile file, ISchedulingRule rule, WriteStartGate gate, Callable<Landed> body)
        throws Exception
    {
        Landed[] landed = new Landed[1];
        Exception[] failure = new Exception[1];
        ICoreRunnable operation = monitor -> {
            try
            {
                landed[0] = body.call();
            }
            catch (Exception e)
            {
                failure[0] = e;
            }
        };
        if (!BoundedRule.run(file.getWorkspace(), rule, gate, operation) && landed[0] == null && failure[0] == null)
        {
            return Landed.refused(gate.refusal(NAME, String.valueOf(file.getFullPath()), rule));
        }
        if (failure[0] != null)
        {
            throw failure[0];
        }
        if (landed[0] == null)
        {
            throw new IllegalStateException("the workspace did not run the write"); //$NON-NLS-1$
        }
        return landed[0];
    }

    /** The body of {@link #writeExisting}: runs inside the workspace operation, under the rule. */
    private static Landed writeUnderRule(IFile file, boolean guarded, Callable<WritePlan> planner,
        Runnable confirmBaseline, WriteStartGate gate, WriteProgress progress) throws Exception
    {
        // Take the disk state first, under this very rule; the plan below is then built from the text the file
        // holds, and only a save landing after this point is refused.
        if (guarded && !file.isSynchronized(IResource.DEPTH_ZERO))
        {
            file.refreshLocal(IResource.DEPTH_ZERO, null);
        }
        WritePlan current = planner.call();
        if (current.error != null)
        {
            return new Landed(current, null);
        }
        // A replaceAll edits the text its plan read: checked once more right before the write, so a save from
        // outside Eclipse (the modify rule does not exclude it) landing after that read is refused, not overwritten
        // (local review of #999). The window between this read and the write remains: IFile has no
        // compare-and-swap.
        if (current.snapshot != null && !current.snapshot.equals(BslModuleText.readFileText(file)))
        {
            return Landed.refused(ToolResult.error("The module changed while replaceAll was " //$NON-NLS-1$
                + "planning its edit (saved from outside EDT). Nothing was written. Read it again with " //$NON-NLS-1$
                + "read_module_source and repeat the call.").toJson()); //$NON-NLS-1$
        }
        // The rule excludes workspace writers, but saves outside Eclipse can still land before setContents.
        byte[] before = guarded ? readBeforeBytes(file, current.readHash) : null;
        confirmBaseline.run();
        // The one decision between the deadline and the write (#1341): refused here, the write never happens.
        if (!gate.enter())
        {
            return Landed.refused(gate.refusal(NAME, String.valueOf(file.getFullPath()), null));
        }
        progress.entered().set(true);
        Written written;
        try
        {
            written = writeFile(file, moduleBytes(current.newLines, current.hasBom, current.lineDelimiter), true,
                guarded, null, current.syntaxCheck);
        }
        catch (Exception e)
        {
            if (guarded && isStaleModuleRefusal(e))
            {
                return Landed.refused(staleModuleError());
            }
            throw e;
        }
        // IFile.setContents has returned: any later exception is response work after the workspace mutation, not a
        // refusal that left the module untouched.
        progress.writtenHash().set(written.contentHash);
        progress.committed().set(true);
        return new Landed(current, before == null ? null
            : ModuleRollback.Snapshot.existing(before, current.readHash, written.bytes));
    }

    /**
     * The creation of a NEW module from its plan, with the parent folders it lacks. Package-visible for tests.
     * <p>
     * Guarded ({@code rejectOnNewMarkers} above {@code none}), in this order:
     * <ol>
     * <li>a file that is already on disk at this path while the workspace does not know it (it was made outside
     * EDT) is refused before anything is made: creating without force is refused by the platform, on every retry.
     * The disk state is taken, so the repeated call sees the module and answers by its overwrite guard;</li>
     * <li>the folders and the file are created without force; only the folders THIS call makes are collected in
     * {@code createdFolders}, deepest first;</li>
     * <li>when the file is then not created - a folder or the file itself failed - the folders collected so far
     * are removed again, only when empty, before the failure is answered: a file that appeared meanwhile as a
     * stale module (nothing was written), anything else as the failure it is;</li>
     * <li>the rollback snapshot, holding the digest of the exact bytes written.</li>
     * </ol>
     * Unguarded, nothing is collected or removed. Either way a creation never overwrites (#1430): a file the
     * workspace does not know yet is refreshed and refused, and the file is created without force. Every step runs
     * inside ONE workspace operation holding {@link #creationRule}, whose wait the gate bounds (#1341).
     *
     * @param plan the plan of the write, computed for a module that does not exist
     * @param guarded whether the call asks for a marker check
     * @param createdFolders receives the folders a guarded creation makes, deepest first
     * @param gate bounds the wait for the rule and admits the write right before it
     * @return the plan with its rollback snapshot, or the refusal of a write that did not happen
     */
    static Landed writeNew(IFile file, WritePlan plan, boolean guarded, List<IFolder> createdFolders,
        WriteStartGate gate, WriteProgress progress) throws Exception
    {
        return runUnderRule(file, creationRule(file.getWorkspace().getRuleFactory(), file, guarded), gate,
            () -> createUnderRule(file, plan, guarded, createdFolders, gate, progress));
    }

    /**
     * The rule of the creation of a new module: the create and the refresh rule of the file (an out-of-sync file is
     * refreshed), the create rule of every folder it lacks, plus, guarded, the folders' delete rules (the folders
     * of a creation that failed are removed). Package-visible for tests.
     */
    static ISchedulingRule creationRule(IResourceRuleFactory rules, IFile file, boolean guarded)
    {
        List<ISchedulingRule> parts = new ArrayList<>();
        parts.add(rules.createRule(file));
        parts.add(rules.refreshRule(file));
        for (IContainer folder = file.getParent(); folder instanceof IFolder && !folder.exists();
            folder = folder.getParent())
        {
            parts.add(rules.createRule(folder));
            if (guarded)
            {
                parts.add(rules.deleteRule(folder));
            }
        }
        parts.removeIf(java.util.Objects::isNull);
        return MultiRule.combine(parts.toArray(new ISchedulingRule[0]));
    }

    /** The body of {@link #writeNew}: runs inside the workspace operation, under the rule. */
    private static Landed createUnderRule(IFile file, WritePlan plan, boolean guarded, List<IFolder> createdFolders,
        WriteStartGate gate, WriteProgress progress) throws Exception
    {
        // A module saved since the plan - on disk only, or already known - is never overwritten by a creation.
        if (file.exists() || !file.isSynchronized(IResource.DEPTH_ZERO))
        {
            file.refreshLocal(IResource.DEPTH_ZERO, null);
            return Landed.refused(staleModuleError());
        }
        if (!gate.enter())
        {
            return Landed.refused(gate.refusal(NAME, String.valueOf(file.getFullPath()), null));
        }
        progress.entered().set(true);
        Written written;
        try
        {
            written = writeFile(file, moduleBytes(plan.newLines, plan.hasBom, plan.lineDelimiter), false, guarded,
                guarded ? createdFolders : null, null);
        }
        catch (Exception e)
        {
            if (guarded)
            {
                // The file was not created: the folders this call made for it must not stay behind.
                removeEmptyFolders(createdFolders);
            }
            if (isStaleModuleRefusal(e))
            {
                return Landed.refused(staleModuleError());
            }
            throw e;
        }
        // IFile.create has returned: any later exception is response work after the workspace mutation, not a
        // refusal that left the module untouched.
        progress.writtenHash().set(written.contentHash);
        progress.committed().set(true);
        return new Landed(plan, guarded ? ModuleRollback.Snapshot.created(written.bytes) : null);
    }

    /** What {@code rejectOnNewMarkers} found for a write it KEPT (#1067). */
    static final class Guard
    {
        private final RejectSetting setting;
        private final NewMarkerGate.Decision decision;
        private final String modulePath;

        Guard(RejectSetting setting, NewMarkerGate.Decision decision, String modulePath)
        {
            this.setting = setting;
            this.decision = decision;
            this.modulePath = modulePath;
        }

        private String check()
        {
            switch (decision.kind())
            {
            case PASSED:
                return "passed"; //$NON-NLS-1$
            case SKIPPED:
                return "skipped"; //$NON-NLS-1$
            default:
                return "undecided"; //$NON-NLS-1$
            }
        }

        void putFrontMatter(FrontMatter fm)
        {
            fm.put(REJECT_ON_NEW_MARKERS, setting.level.wire())
                .put(REJECT_SOURCE, setting.fromPreferences ? "preferences" : "parameter") //$NON-NLS-1$ //$NON-NLS-2$
                .put("newMarkerCheck", check()); //$NON-NLS-1$
            if (decision.kind() == NewMarkerGate.Kind.UNDECIDED)
            {
                fm.put("newMarkerCheckReason", decision.reason().wire()); //$NON-NLS-1$
            }
        }

        /** @return the sentence that says the check did not decide and the write was kept, or {@code null} */
        String warning()
        {
            String level = REJECT_ON_NEW_MARKERS + "=" + setting.level.wire(); //$NON-NLS-1$
            if (decision.kind() == NewMarkerGate.Kind.SKIPPED)
            {
                return "The " + (setting.fromPreferences ? "Preferences default " : "") + level //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " was not applied: " + AWAIT_MARKERS + "=false. The write was KEPT."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (decision.kind() != NewMarkerGate.Kind.UNDECIDED)
            {
                return null;
            }
            String why;
            switch (decision.reason())
            {
            case BASELINE_UNKNOWN:
                why = "the module's markers before the write are not known, so the new ones are not either"; //$NON-NLS-1$
                break;
            case ROLLBACK_UNAVAILABLE:
                why = "the text before the write could not be captured safely, so it cannot be restored"; //$NON-NLS-1$
                break;
            case MARKERS_INCOMPLETE:
            default:
                why = "EDT's validation of the module was not confirmed finished"; //$NON-NLS-1$
                break;
            }
            return level + " was not applied: " + why + ". The write was KEPT. Check " //$NON-NLS-1$ //$NON-NLS-2$
                + ModuleMarkers.recheckCall(modulePath) + " and fix or revert it yourself."; //$NON-NLS-1$
        }
    }

    /**
     * The answer to a write that {@code rejectOnNewMarkers} undid, or tried to (#1067). A rollback that is DONE
     * proved the module back to its text before the call (read back under the rule), so it is a plain refusal
     * ({@code status:"rejected"}); one that was refused or failed leaves the module in a state the caller must read
     * first, so it carries {@code mutationCommitted:true}.
     *
     * @param beforeHash the {@code contentHash} of the text before the write; {@code null} for a new module
     */
    static String rejectedResponse(String projectName, String modulePath, String mode, boolean copy, // NOSONAR the response's facts
        RejectSetting setting, ModuleMarkers.Report report, NewMarkerGate.Decision decision,
        ModuleRollback.Outcome outcome, String beforeHash)
    {
        int rejecting = decision.rejecting().size();
        String found = rejecting + " new marker(s) at " + REJECT_ON_NEW_MARKERS + "=" + setting.level.wire() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " or above (" + NewMarkerGate.describe(decision, 3) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        boolean newModule = beforeHash == null;
        ToolResult result;
        switch (outcome.kind())
        {
        case DONE:
            result = ToolResult.error("Rejected: the write added " + found + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + (newModule ? "The new module was removed again" //$NON-NLS-1$
                    : "The module was restored to the text it had before this call (contentHash " + beforeHash //$NON-NLS-1$
                        + ")") //$NON-NLS-1$
                + "; nothing of this write remains. " //$NON-NLS-1$
                + (copy ? "The methods were not copied; the source module was not touched. " : "") //$NON-NLS-1$ //$NON-NLS-2$
                + "Lines refer to the rejected text. Fix the code and write again, or pass " //$NON-NLS-1$
                + REJECT_ON_NEW_MARKERS + "=none to write it anyway. EDT re-validates the restored text in the " //$NON-NLS-1$
                + "background; its markers were not read after the rollback.") //$NON-NLS-1$
                .put(STATUS, "rejected") //$NON-NLS-1$
                .put(ROLLBACK, "done"); //$NON-NLS-1$
            if (newModule)
            {
                result.put("newFile", true); //$NON-NLS-1$
            }
            else
            {
                result.put(CONTENT_HASH, beforeHash);
            }
            if (!outcome.leftFolders().isEmpty())
            {
                result.put("warning", "The folders this call created could not be removed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(", ", outcome.leftFolders()) + "."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            break;
        case REFUSED:
            result = ToolResult.errorAfterMutation("The write added " + found + ", but it was NOT rolled back: " //$NON-NLS-1$ //$NON-NLS-2$
                + (outcome.reason() == ModuleRollback.Reason.WORKSPACE_BUSY
                    ? outcome.detail() + ". The rollback was not attempted and will not run later. The module holds " //$NON-NLS-1$
                        + "the rejected text unless something saved it since. " //$NON-NLS-1$
                    : "the module was saved again after it, or is out of sync or gone. The rejected text may still be " //$NON-NLS-1$
                        + "in the module. ") //$NON-NLS-1$
                + "Read it with read_module_source before the next write.") //$NON-NLS-1$
                .put(ROLLBACK, "refused") //$NON-NLS-1$
                .put("rollbackReason", outcome.reason().wire()); //$NON-NLS-1$
            break;
        case FAILED:
        default:
            result = ToolResult.errorAfterMutation("The write added " + found + ", but rolling it back failed: " //$NON-NLS-1$ //$NON-NLS-2$
                + outcome.detail() + ". The module's content is unknown - read it back with read_module_source " //$NON-NLS-1$
                + "before any other write. The text before this call is in EDT's local history.") //$NON-NLS-1$
                .put(ROLLBACK, "failed") //$NON-NLS-1$
                .put("rollbackReason", ModuleRollback.Reason.FAILED.wire()); //$NON-NLS-1$
            break;
        }
        result.put(PROJECT_NAME, projectName);
        ModuleAddressAnswer.ofSourcePath(modulePath).toMap().forEach(result::put);
        return result.put("mode", mode) //$NON-NLS-1$
            .put(REJECT_ON_NEW_MARKERS, setting.level.wire())
            .put(REJECT_SOURCE, setting.fromPreferences ? "preferences" : "parameter") //$NON-NLS-1$ //$NON-NLS-2$
            .put("newMarkerCount", report.newMarkerCount()) //$NON-NLS-1$
            .put("rejectingMarkerCount", rejecting) //$NON-NLS-1$
            .put("newMarkers", NewMarkerGate.rows(report)) //$NON-NLS-1$
            .toJson();
    }

    /** The two answers of a guarded write: the kept one and the one after a rejection. */
    interface GuardedResponses
    {
        /**
         * @param moduleState the adopted-module step's result
         * @param report the module's marker report
         * @param decision what the gate decided (never {@code REJECT}); {@code null} at level {@code none}
         * @return the success response
         */
        String success(AdoptedModuleState.Result moduleState, ModuleMarkers.Report report,
            NewMarkerGate.Decision decision);

        /**
         * @param report the module's marker report
         * @param decision the {@code REJECT} decision
         * @param outcome how the rollback ended
         * @return the error response
         */
        String rejected(ModuleMarkers.Report report, NewMarkerGate.Decision decision,
            ModuleRollback.Outcome outcome);
    }

    /**
     * The end of a write whose text has landed, with {@code rejectOnNewMarkers} (#1067). With level {@code none}
     * it is {@link #finishWrite}: the adopted-module step, then the report, the answer byte for byte as before. With
     * a level the order is write, REPORT, decide, and then either the rollback (the adopted-module step is NOT
     * run: a rejected write must not export the owner's .mdo) or the step and the success response. The write is
     * rolled back only on a decided answer; an undecided one keeps it. Package-visible for tests.
     *
     * @param level the effective level
     * @param rollbackAvailable whether the bytes before the write were captured
     * @param report the marker report; called once, after the write
     * @param rollback the rollback; called only for a rejection
     * @param step the adopted-module step; run exactly once, unless the write is rejected
     * @param contentHash the {@code contentHash} of the written text
     * @param responses the answers
     * @return the response
     */
    static String finishGuardedWrite(RejectLevel level, boolean rollbackAvailable,
        Supplier<ModuleMarkers.Report> report, Supplier<ModuleRollback.Outcome> rollback,
        Supplier<AdoptedModuleState.Result> step, String contentHash, GuardedResponses responses)
    {
        if (level == RejectLevel.NONE)
        {
            return finishWrite(contentHash, step, moduleState -> responses.success(moduleState, report.get(), null));
        }
        ModuleMarkers.Report markerReport = report.get();
        NewMarkerGate.Decision decision = NewMarkerGate.decide(level, markerReport, rollbackAvailable);
        if (decision.kind() == NewMarkerGate.Kind.REJECT)
        {
            return responses.rejected(markerReport, decision, rollback.get());
        }
        return finishWrite(contentHash, step, moduleState -> responses.success(moduleState, markerReport, decision));
    }

    /**
     * The rule of the write of an existing module: its modify rule, plus its refresh rule for a guarded write, which
     * refreshes an out-of-sync module before planning (#1067). Package-visible for tests.
     *
     * @param rules the workspace rule factory
     * @param file the module file
     * @param guarded whether the call asks for a marker check
     * @return the rule
     */
    static ISchedulingRule guardedWriteRule(IResourceRuleFactory rules, IFile file, boolean guarded)
    {
        ISchedulingRule modify = rules.modifyRule(file);
        return guarded ? MultiRule.combine(modify, rules.refreshRule(file)) : modify;
    }

    /**
     * The module's raw bytes right now, for a rollback: read WITHOUT force (an out-of-sync file refuses) and kept
     * only when they decode to the text the write's plan was built from.
     *
     * @return the bytes, or {@code null} when no rollback may be offered
     */
    private static byte[] readBeforeBytes(IFile file, String planReadHash)
    {
        try (InputStream in = file.getContents(false))
        {
            return ModuleRollback.verifiedBefore(in.readAllBytes(), planReadHash,
                raw -> BslModuleText.decodeWrittenText(file, raw));
        }
        catch (Exception e)
        {
            return null; // NOSONAR null = no rollback offered, distinct from an empty file
        }
    }

    /**
     * The answer to a guarded write the platform refused because the module is no longer what this call read: a
     * save landed after the call's snapshot (the file is out of sync, or it appeared or vanished). Nothing was
     * written, so the answer is a plain error, not an error after a mutation.
     */
    static String staleModuleError()
    {
        return ToolResult.error("The module changed on disk after this call read it (a concurrent save), so the " //$NON-NLS-1$
            + "guarded write was refused to keep that save. Nothing was written. Read the module again with " //$NON-NLS-1$
            + "read_module_source and repeat the call.").toJson(); //$NON-NLS-1$
    }

    /**
     * Whether a failed write is the platform's refusal of a stale module: out of sync with the disk, already there
     * on disk or in the workspace for a create, or gone for a set. The platform touched nothing.
     *
     * @param failure what {@code setContents} or {@code create} threw
     * @return whether it is such a refusal
     */
    static boolean isStaleModuleRefusal(Exception failure)
    {
        return failure instanceof CoreException && staleStatus(((CoreException) failure).getStatus());
    }

    private static boolean staleStatus(IStatus status)
    {
        if (status == null)
        {
            return false;
        }
        int code = status.getCode();
        if (code == IResourceStatus.OUT_OF_SYNC_LOCAL || code == IResourceStatus.EXISTS_LOCAL
            || code == IResourceStatus.RESOURCE_EXISTS || code == IResourceStatus.RESOURCE_NOT_FOUND)
        {
            return true;
        }
        for (IStatus child : status.getChildren())
        {
            if (staleStatus(child))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes the folders this call created for a file that was then not created, only those that are empty,
     * deepest first. Best effort: a folder that cannot be removed stays.
     *
     * @param created the folders this call created, deepest first
     */
    static void removeEmptyFolders(List<IFolder> created)
    {
        for (IFolder folder : created)
        {
            try
            {
                if (folder.exists() && folder.members().length == 0)
                {
                    folder.delete(IResource.KEEP_HISTORY, null);
                }
            }
            catch (CoreException e)
            {
                // left behind: it is empty and the call's own
            }
        }
    }

    /** Whether the module still holds the revision this call wrote (nobody saved it since). */
    private static boolean moduleStillHolds(IFile file, String writtenHash)
    {
        try
        {
            return writtenHash != null && writtenHash.equals(ContentHash.of(BslModuleText.readFileText(file)));
        }
        catch (Exception e)
        {
            return false;
        }
    }

    /**
     * The module file's revision as the workspace knows it, for the marker baseline: its modification stamp, or
     * {@link IResource#NULL_STAMP} (negative) when the file is out of sync with the disk - EDT then validated a
     * text other than the one the write starts from. One file stat; never waits.
     */
    private static long synchronizedStamp(IFile file)
    {
        return file.isSynchronized(IResource.DEPTH_ZERO) ? file.getModificationStamp() : IResource.NULL_STAMP;
    }

    /** Whether the calling thread is the SWT thread (the in-process bridge runs on its caller's thread). */
    private static boolean onUiThread()
    {
        return Display.getCurrent() != null;
    }

    /**
     * The marker report of a write: skipped for {@code awaitMarkers=false}, "not read" on the SWT thread (waiting
     * there could stall EDT), else the bounded wait and read.
     */
    static ModuleMarkers.Report markerReport(boolean awaitMarkers, boolean uiThread, String modulePath,
        Supplier<ModuleMarkers.Report> collect)
    {
        if (!awaitMarkers)
        {
            return ModuleMarkers.Report.skipped(modulePath);
        }
        return uiThread ? ModuleMarkers.Report.uiThread(modulePath) : collect.get();
    }

    private static String deleteModule(WriteRequest req, IFile file, MetadataScope scope,
        AtomicBoolean mutationEntered, AtomicBoolean mutationCommitted) throws Exception
    {
        EmptyModuleRemoval.Owner owner = EmptyModuleRemoval.resolveOwner(file, scope);
        EmptyModuleRemoval.validateSource(file, req.expectedHash);
        ConsentPreview preview = new ConsentPreview("Delete blank BSL module", //$NON-NLS-1$
            "Remove this empty module file; the metadata object and its other modules are kept.", //$NON-NLS-1$
            1, List.of(req.address.describe()));
        var decision = DestructiveConsentGate.getInstance().requireConsent(NAME, preview);
        if (decision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        // The project/owner may have changed while consent was open.
        String reload = ProjectStateChecker.checkoutReloadErrorOrNull(file.getProject());
        if (reload != null)
        {
            return ToolResult.error(reload).toJson();
        }
        if (!owner.equals(EmptyModuleRemoval.resolveOwner(file, scope)))
        {
            return ToolResult.error("The module owner changed after consent. Nothing was deleted.").toJson(); //$NON-NLS-1$
        }
        String locked = deletionVendorSupportError(scope, file);
        if (locked != null)
        {
            return locked;
        }
        // Bounded only from here, after the consent: the user may take any time to answer it.
        EmptyModuleRemoval.remove(file, owner, req.expectedHash,
            () -> mutationEntered.set(true), () -> mutationCommitted.set(true),
            WriteStartGate.within(SYNC_RULE_WAIT_MS));
        return FrontMatter.create()
            .put("tool", NAME) //$NON-NLS-1$
            .put(PROJECT_NAME, req.projectName)
            .putModule(ModuleAddressAnswer.of(req.address))
            .put("mode", MODE_DELETE_MODULE) //$NON-NLS-1$
            .put(STATUS, "success") //$NON-NLS-1$
            .put("deletedFile", true) //$NON-NLS-1$
            .wrapContent("Deleted blank module file. The owning metadata object was not changed."); //$NON-NLS-1$
    }

    /**
     * What {@link #planWrite} found: a ready refusal, or the lines to write and how to write them. Package-visible
     * for the tests of {@link #writeExisting} and {@link #writeNew}.
     */
    static final class WritePlan
    {
        final String error;
        final List<String> newLines;
        final boolean hasBom;
        final String lineDelimiter;
        final int totalOriginal;
        final List<String> stillCalled;
        final List<String> deletedMethods;
        /** What the write does to repeated method names that does not block it (#987), or {@code null}. */
        private String duplicateWarning;
        /** mode=replaceAll: the count, lines and other-case spellings of the text this plan rewrites (#996). */
        private BslWholeWordReplace.Result replaceAll;
        /** mode=replaceAll: the exact text this plan read and edited, checked again before the write; else null. */
        private String snapshot;
        /** The {@code contentHash} of the text this plan was built from (an existing module), else {@code null}. */
        private String readHash;
        /** Character report computed for exactly the module revision this plan writes. */
        private InvalidFileCharacters.Result characters;
        /** Planning text; the syntax baseline is refreshed at the final pre-write point. */
        private String originalText;
        /** Block edits (#1430): the skipped boundary check's warning, and the per-edit report of edits. */
        private String structureWarning;
        private List<String> editReport;
        private BslSyntaxDiagnostics.Check syntaxCheck;

        WritePlan(String error, List<String> newLines, boolean hasBom, String lineDelimiter, int totalOriginal,
            List<String> stillCalled, List<String> deletedMethods)
        {
            this.error = error;
            this.newLines = newLines;
            this.hasBom = hasBom;
            this.lineDelimiter = lineDelimiter;
            this.totalOriginal = totalOriginal;
            this.stillCalled = stillCalled;
            this.deletedMethods = deletedMethods;
        }

        /** Attaches the repeated-method-name warning of the write (#987) and returns this plan. */
        WritePlan withDuplicateWarning(String warning)
        {
            this.duplicateWarning = warning;
            return this;
        }

        /** Attaches what a replaceAll found in the text it rewrites (#996) and returns this plan. */
        WritePlan withReplaceAll(BslWholeWordReplace.Result replaced)
        {
            this.replaceAll = replaced;
            return this;
        }

        /** Attaches the text a replaceAll edited, to be checked again before the write, and returns this plan. */
        WritePlan withSnapshot(String text)
        {
            this.snapshot = text;
            return this;
        }

        /** Attaches the token of the text the plan was built from and returns this plan. */
        WritePlan withReadHash(String hash)
        {
            this.readHash = hash;
            return this;
        }

        /** Retain text from the final plan; refresh it before writing and parse only after the write. */
        WritePlan withSyntaxCheck(String mode)
        {
            if (error == null)
            {
                syntaxCheck = BslSyntaxDiagnostics.start(BslSyntaxDiagnostics.Mode.fromWire(mode),
                    originalText == null ? "" : originalText); //$NON-NLS-1$
            }
            return this;
        }

        static WritePlan refused(String error)
        {
            return new WritePlan(error, null, false, null, 0, null, null);
        }
    }

    /**
     * Reads the module as it is now, applies the {@code expectedHash} guard, computes the new lines for the
     * request's mode and runs the BSL syntax check - everything a write decides before it writes, with no write.
     * Called once before the locked write and once more under the file's modify rule (see {@link #writeModule}).
     */
    private WritePlan planWrite(WriteRequest req, IFile file, boolean fileExists) throws Exception
    {
        // Read current content (if file exists)
        List<String> originalLines;
        boolean hasBom;
        String lineDelimiter;
        String currentText = null;
        if (fileExists)
        {
            originalLines = BslModuleText.readFileLines(file);
            hasBom = detectBom(file);
            // Preserve the module's OWN line separator (issue #305): EDT writes BSL modules with CRLF,
            // and the raw \n write flipped every line to LF, marking the whole module changed. Detect
            // from the raw text (readFileText keeps the original separators; readFileLines strips them).
            currentText = BslModuleText.readFileText(file);
            lineDelimiter = resolveLineDelimiter(file.getProject(), currentText);
        }
        else
        {
            originalLines = new ArrayList<>();
            hasBom = true; // New BSL files should have BOM
            lineDelimiter = resolveLineDelimiter(file.getProject(), null);
        }

        // A replaceAll edits the text this plan read, so its guard vouches for that very text; every other mode reads
        // the module again for the guard, as before (local review of #999).
        // So do block edits (#1430): their line numbers and anchors mean the very text this plan read.
        String hashError = checkExpectedHashGuard(req, file, fileExists, guardedText(req, currentText));
        if (hashError != null)
        {
            return WritePlan.refused(hashError);
        }

        // Compute new content based on mode
        int totalOriginal = originalLines.size();
        NewLinesResult computed = computeNewLines(req, file, fileExists, originalLines, currentText);
        if (computed.error != null)
        {
            return WritePlan.refused(computed.error);
        }
        List<String> newLines = computed.newLines;
        String tooLarge = replaceAllSizeRefusal(computed.replaceAll, newLines, lineDelimiter);
        if (tooLarge != null)
        {
            return WritePlan.refused(tooLarge);
        }
        String unchanged = replaceAllNoChangeRefusal(computed.replaceAll, newLines, lineDelimiter, currentText);
        if (unchanged != null)
        {
            return WritePlan.refused(unchanged);
        }
        List<String> stillCalled = computed.stillCalled;
        List<String> deletedMethods = computed.deletedMethods;

        // BSL syntax check
        if (!req.skipSyntaxCheck)
        {
            String syntaxError = runSyntaxCheck(newLines);
            if (syntaxError != null)
            {
                return WritePlan.refused(syntaxError);
            }
        }
        String unreadable = readabilityRefusal(req, originalLines, newLines);
        if (unreadable != null)
        {
            return WritePlan.refused(ToolResult.error(unreadable).toJson());
        }
        // Method names (#987): the block-balance check cannot see a second procedure or function of one name,
        // and the platform then refuses to load the whole module. Judged on the text this write produces
        // against the text it replaces, in every mode - and again under the modify rule, with the rest of the plan.
        DuplicateCheck duplicates = checkDuplicateMethods(originalLines, newLines, req.skipSyntaxCheck);
        if (duplicates.error != null)
        {
            return WritePlan.refused(duplicates.error);
        }
        WritePlan plan =
            new WritePlan(null, newLines, hasBom, lineDelimiter, totalOriginal, stillCalled, deletedMethods)
            .withDuplicateWarning(duplicates.warning).withReplaceAll(computed.replaceAll)
            .withSnapshot(computed.replaceAll == null ? null : currentText)
            .withReadHash(currentText == null ? null : ContentHash.of(currentText));
        plan.characters = computed.characters;
        plan.originalText = currentText;
        plan.structureWarning = computed.structureWarning;
        plan.editReport = computed.editReport;
        return plan;
    }

    /** The text the expectedHash guard vouches for: the text the plan read for a mode that edits it, else {@code null}. */
    private static String guardedText(WriteRequest req, String currentText)
    {
        return req.isReplaceAll() || req.isEdits() || MODE_REPLACE_LINES.equals(req.mode)
            || MODE_INSERT_LINES.equals(req.mode) || MODE_DELETE_LINES.equals(req.mode) ? currentText : null;
    }

    /**
     * Every mode (#1430): a module with code the method scan reads stays readable, so the next line edit is still
     * judged. Only the deprecated whole-module overwrite opt-in may write anything.
     *
     * @return the refusal text, or {@code null}
     */
    private static String readabilityRefusal(WriteRequest req, List<String> originalLines, List<String> newLines)
    {
        if (MODE_REPLACE.equals(req.mode) && req.overwriteEnabled)
        {
            return null;
        }
        return BslBlockEdits.judgeabilityLost(originalLines, newLines,
            req.isEdits() ? EDITS : MODE_PREFIX + req.mode);
    }

    /**
     * The bound of a replaceAll (#996) on the text it WRITES (#999 review): the rule measured the {@code \n}-normalized
     * text, and a module written with {@code \r\n} is one character longer per line.
     *
     * @return the refusal JSON, or {@code null} when the request is not a replaceAll or the text fits
     */
    private static String replaceAllSizeRefusal(BslWholeWordReplace.Result replaceAll, List<String> newLines,
        String lineDelimiter)
    {
        if (replaceAll == null)
        {
            return null;
        }
        long written = fileContentLength(newLines, lineDelimiter);
        if (written <= BslWholeWordReplace.MAX_RESULT_LENGTH)
        {
            return null;
        }
        return ToolResult.error("replaceAll would write a module of " + written //$NON-NLS-1$
            + " characters (its line delimiters included), more than the " + BslWholeWordReplace.MAX_RESULT_LENGTH //$NON-NLS-1$
            + " allowed. Nothing was written.").toJson(); //$NON-NLS-1$
    }

    /**
     * A replaceAll whose write would put back exactly the text the module holds (#999 review): the write re-applies
     * the module's own line delimiter and final line break and drops a blank last line, so replacements that only
     * touch those are erased by the write itself. Judged on the text the write produces against the text the module
     * holds - the bytes that change - not on the request's strings or the line lists - and without building it.
     *
     * @return the refusal JSON, or {@code null} when the request is not a replaceAll or the write changes the module
     */
    private static String replaceAllNoChangeRefusal(BslWholeWordReplace.Result replaceAll, List<String> newLines,
        String lineDelimiter, String currentText)
    {
        if (replaceAll == null || currentText == null || !writesExactly(newLines, lineDelimiter, currentText))
        {
            return null;
        }
        return ToolResult.error("replaceAll would write the module exactly as it is: the " //$NON-NLS-1$
            + replaceAll.replacements() + " replacement(s) only touch line breaks the write puts back as they were " //$NON-NLS-1$
            + "(the module's own line delimiter, its final line break). Nothing was written. Every write keeps them: " //$NON-NLS-1$
            + "to change a line break, change the lines around it (join or split them).").toJson(); //$NON-NLS-1$
    }

    /** The outcome of {@link #checkDuplicateMethods}: a ready refusal, or a warning for the response, or neither. */
    static final class DuplicateCheck
    {
        final String error;
        final String warning;

        DuplicateCheck(String error, String warning)
        {
            this.error = error;
            this.warning = warning;
        }
    }

    /**
     * The repeated-method-name rule of a write (#987): a write that CREATES a certain duplicate - a name declared
     * twice in one preprocessor context, or once more than before - is refused, nothing written; with the syntax
     * check skipped it is written and the response warns instead. A possible duplicate (separate {@code #If}
     * blocks, different compilation directives) and a duplicate the module already had are reported as a warning
     * and never block, so a legacy module stays editable. Pure: no I/O. Package-visible for tests.
     *
     * @param originalLines the module before the write (empty for a new module)
     * @param newLines the lines the write would produce
     * @param skipSyntaxCheck whether the caller skipped the syntax check
     * @return the refusal JSON or the warning text
     */
    static DuplicateCheck checkDuplicateMethods(List<String> originalLines, List<String> newLines,
        boolean skipSyntaxCheck)
    {
        BslDuplicateMethods.WriteVerdict verdict = BslDuplicateMethods.judgeWrite(originalLines, newLines);
        String refusal = verdict.refusal();
        if (refusal != null && !skipSyntaxCheck)
        {
            return new DuplicateCheck(ToolResult.error("BSL duplicate method check failed. " + refusal).toJson(), //$NON-NLS-1$
                null);
        }
        return new DuplicateCheck(null, verdict.warning(skipSyntaxCheck));
    }

    /**
     * The facts a copy or a deletion (#978) and a repeated method name (#987) add to the success response, or
     * {@code null} when there are none.
     */
    private static MethodFacts methodFacts(WriteRequest req, List<String> deletedMethods, List<String> stillCalled,
        String duplicateWarning, BslWholeWordReplace.Result replaceAll)
    {
        MethodFacts facts = null;
        if (req.copy != null)
        {
            facts = MethodFacts.copied(req.copy.methods, req.copy.from, req.copy.fromContentHash)
                .fromProject(req.copy.fromProjectName);
        }
        else if (deletedMethods != null)
        {
            facts = MethodFacts.deleted(deletedMethods, stillCalled);
        }
        else if (replaceAll != null)
        {
            facts = MethodFacts.replacedAll(replaceAll);
        }
        if (duplicateWarning == null)
        {
            return facts;
        }
        return (facts == null ? MethodFacts.none() : facts).withDuplicateWarning(duplicateWarning);
    }

    /** The facts plus what block edits report (#1430): the edits list and a skipped boundary check. */
    static MethodFacts withBlock(MethodFacts facts, List<String> edits, String structureWarning)
    {
        if (edits == null && structureWarning == null)
        {
            return facts;
        }
        MethodFacts block = facts == null ? MethodFacts.none() : facts;
        block.edits = edits;
        block.structureWarning = structureWarning;
        return block;
    }

    /**
     * What a copy ({@code copiedMethods}, {@code fromFqn}, {@code fromContentHash}) or a deletion
     * ({@code deletedMethods} and the calls left behind) reports in the success frontmatter (#978), and the
     * repeated-method-name warning of the write (#987).
     */
    static final class MethodFacts
    {
        final List<String> copiedMethods;
        /** The copy source's address, or {@code null}. */
        final ModuleAddressAnswer from;
        final String fromContentHash;
        final List<String> deletedMethods;
        final List<String> stillCalled;
        /** What the write does to repeated method names that does not block it (#987), or {@code null}. */
        final String duplicateWarning;
        /** mode=replaceAll: the occurrences replaced and the other-case spellings left (#996), or {@code null}. */
        final BslWholeWordReplace.Result replaceAll;
        /** A copy's source project when it is not the target's (#1400), or {@code null}. */
        String fromProjectName;
        /** edits (#1430): one line per edit, or {@code null}. */
        List<String> edits;
        /** A block edit whose boundary check was skipped (#1430), or {@code null}. */
        String structureWarning;

        private MethodFacts(List<String> copiedMethods, ModuleAddressAnswer from, String fromContentHash,
            List<String> deletedMethods, List<String> stillCalled, String duplicateWarning,
            BslWholeWordReplace.Result replaceAll)
        {
            this.copiedMethods = copiedMethods;
            this.from = from;
            this.fromContentHash = fromContentHash;
            this.deletedMethods = deletedMethods;
            this.stillCalled = stillCalled;
            this.duplicateWarning = duplicateWarning;
            this.replaceAll = replaceAll;
        }

        static MethodFacts copied(List<String> methods, ModuleAddressAnswer from, String fromContentHash)
        {
            return new MethodFacts(methods, from, fromContentHash, null, List.of(), null, null);
        }

        static MethodFacts deleted(List<String> methods, List<String> stillCalled)
        {
            return new MethodFacts(null, null, null, methods, stillCalled == null ? List.of() : stillCalled, null,
                null);
        }

        /** A replaceAll (#996): the count and lines of the replaced occurrences, the other-case spellings left. */
        static MethodFacts replacedAll(BslWholeWordReplace.Result replaced)
        {
            return new MethodFacts(null, null, null, null, List.of(), null, replaced);
        }

        /** No copy and no deletion: only the warning a later {@link #withDuplicateWarning} attaches. */
        static MethodFacts none()
        {
            return new MethodFacts(null, null, null, null, List.of(), null, null);
        }

        /** These facts plus the repeated-method-name warning of the write (#987). */
        MethodFacts withDuplicateWarning(String warning)
        {
            MethodFacts copy = new MethodFacts(copiedMethods, from, fromContentHash, deletedMethods, stillCalled,
                warning, replaceAll).fromProject(fromProjectName);
            copy.edits = edits;
            copy.structureWarning = structureWarning;
            return copy;
        }

        /** These facts with the copy's source project, {@code null} for the target's own (#1400). */
        MethodFacts fromProject(String sourceProject)
        {
            this.fromProjectName = sourceProject;
            return this;
        }
    }

    /**
     * The end of a write whose text has landed: runs the adopted-module step, then answers with the
     * success response - or, when the step failed, with an error that says the text IS written
     * ({@code mutationCommitted:true}), so neither the caller nor a harness takes it for a refusal and
     * re-sends the edit. The step is run HERE, not handed in as a result, so a write cannot run it and
     * answer past its failure: leaving this call out leaves the step out with it. Package-visible for tests.
     *
     * @param contentHash the {@code contentHash} of the text the write produced; the error carries it too, since
     *     the text IS on disk (#978); {@code null} leaves it out
     * @param step the adopted-module step; run exactly once
     * @param successResponse builds the success response from the step's result; not called when it failed
     * @return the response
     */
    static String finishWrite(String contentHash, Supplier<AdoptedModuleState.Result> step,
        Function<AdoptedModuleState.Result, String> successResponse)
    {
        AdoptedModuleState.Result moduleState = step.get();
        if (moduleState.failed())
        {
            return withWrittenHash(ToolResult.errorAfterMutation(moduleState.failureMessage()), contentHash).toJson();
        }
        return successResponse.apply(moduleState);
    }

    /**
     * Adds the {@code contentHash} of the written text to an error that follows a committed write (#978): the
     * module holds exactly that text, so the token is as true as after a success, and a caller can chain its
     * next guarded edit on it.
     *
     * @param error the {@code errorAfterMutation} result
     * @param contentHash the token of the written text, or {@code null} when it is not known
     * @return {@code error}
     */
    private static ToolResult withWrittenHash(ToolResult error, String contentHash)
    {
        return contentHash == null ? error : error.put(CONTENT_HASH, contentHash);
    }

    /**
     * Optimistic-lock guard (any mode): when the caller carried an {@code expectedHash} from
     * its last read, reject if the module changed since — a cheap lost-update check that
     * complements searchReplace's {@code oldSource} match and replace's {@code expectedSource}.
     * Reads the canonical text the same way those guards do (readFileText, {@code \n}-normalized)
     * so the hashes always agree; skipped entirely when no {@code expectedHash} is given.
     *
     * @return a ready {@link ToolResult#error} JSON payload to return verbatim, or {@code null}
     *         when the guard passes (or is disabled)
     */
    private static String checkExpectedHashGuard(WriteRequest req, IFile file, boolean fileExists, String currentText)
        throws Exception
    {
        // The text the plan already read, when given (replaceAll, local review of #999): the guard then vouches for the
        // very text that is edited, not for a later read another writer could have changed in between.
        String currentTextForHash = null;
        if (req.expectedHash != null && !req.expectedHash.isEmpty() && fileExists)
        {
            String text = currentText != null ? currentText : BslModuleText.readFileText(file);
            currentTextForHash = text.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return evaluateExpectedHash(currentTextForHash, req.expectedHash, fileExists);
    }

    /**
     * @param params the call's arguments
     * @return the {@code rejectOnNewMarkers} the call sent, exactly as sent ({@code ""} included), or {@code null}
     *         when it sent none: an empty value is a supplied one and must reach {@link #resolveRejectSetting}
     */
    static String suppliedRejectLevel(Map<String, String> params)
    {
        return JsonUtils.extractStringArgument(params, REJECT_ON_NEW_MARKERS);
    }

    /** The effective {@code rejectOnNewMarkers} of a call (#1067), or the refusal that stops it. */
    static final class RejectSetting
    {
        /** The effective level. */
        final RejectLevel level;
        /** Whether {@link #level} comes from the Preferences and not from the call. */
        final boolean fromPreferences;
        /** The error JSON to return before anything is written, or {@code null}. */
        final String error;

        RejectSetting(RejectLevel level, boolean fromPreferences, String error)
        {
            this.level = level;
            this.fromPreferences = fromPreferences;
            this.error = error;
        }

        static RejectSetting none()
        {
            return new RejectSetting(RejectLevel.NONE, false, null);
        }
    }

    /**
     * Resolves the effective {@code rejectOnNewMarkers} (#1067): the call's own value, else the Preferences
     * default, else none; an explicit value, {@code none} included, overrides the Preferences. {@code deleteModule}
     * reports no markers and ignores the parameter. An explicit level above {@code none} with
     * {@code awaitMarkers=false} is refused (the write is judged by the markers); a Preferences level with it is
     * kept and reported as skipped.
     *
     * @param requested the value the call sent, or {@code null}
     * @param awaitMarkers the call's {@code awaitMarkers}
     * @param deleteModule whether the call is {@code mode=deleteModule}
     * @param preferences the Preferences default, read only when the call does not name a level
     * @return the setting
     */
    static RejectSetting resolveRejectSetting(String requested, boolean awaitMarkers, boolean deleteModule,
        Supplier<RejectLevel> preferences)
    {
        if (deleteModule)
        {
            return RejectSetting.none();
        }
        if (requested != null)
        {
            RejectLevel explicit = RejectLevel.fromWire(requested);
            if (explicit == null)
            {
                return new RejectSetting(RejectLevel.NONE, false, ToolResult.error("invalid " + REJECT_ON_NEW_MARKERS //$NON-NLS-1$
                    + " '" + requested + "'. Allowed: " + String.join(", ", RejectLevel.wires()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + NOTHING_WRITTEN).toJson());
            }
            if (explicit != RejectLevel.NONE && !awaitMarkers)
            {
                return new RejectSetting(RejectLevel.NONE, false, ToolResult.error(REJECT_ON_NEW_MARKERS + "=" //$NON-NLS-1$
                    + explicit.wire() + " needs " + AWAIT_MARKERS + "=true: the write is judged by the markers " //$NON-NLS-1$ //$NON-NLS-2$
                    + "EDT reports for it. Nothing was written.").toJson()); //$NON-NLS-1$
            }
            return new RejectSetting(explicit, false, null);
        }
        RejectLevel fromPreferences = preferences.get();
        return fromPreferences == null || fromPreferences == RejectLevel.NONE ? RejectSetting.none()
            : new RejectSetting(fromPreferences, true, null);
    }

    /**
     * Validates the required and scalar write arguments in the SAME order the inline
     * flow did: projectName presence, source presence + length, mode validity, and the
     * oldSource requirement for searchReplace. {@code mode} is expected to have already
     * been defaulted by the caller.
     *
     * @return a ready {@link ToolResult#error} JSON payload (or the {@code requireArgument}
     *         error) to return verbatim, or {@code null} when all arguments are valid
     */
    private static String validateWriteArguments(Map<String, String> params, WriteRequest req)
    {
        String err = validateCallArguments(params, req);
        if (err != null)
        {
            return err;
        }
        if (req.isDeleteModule())
        {
            return validateDeleteModuleArguments(req);
        }
        if (req.isEdits())
        {
            String editsError = validateEditsArguments(req);
            return editsError == null ? null : ToolResult.error(editsError).toJson();
        }
        String sourceError = validateSourceArguments(req);
        if (sourceError != null)
        {
            return sourceError;
        }
        return validateModeArguments(req);
    }

    /** The arguments every call checks first: projectName, syntaxErrors, fromProjectName and a parse error. */
    private static String validateCallArguments(Map<String, String> params, WriteRequest req)
    {
        String err = JsonUtils.requireArgument(params, PROJECT_NAME);
        if (err != null)
        {
            return err;
        }
        if (BslSyntaxDiagnostics.Mode.fromWire(req.syntaxErrors) == null)
        {
            return ToolResult.error("Invalid syntaxErrors '" + req.syntaxErrors //$NON-NLS-1$
                + "'. Use new, all or none.").toJson(); //$NON-NLS-1$
        }
        if (req.fromProjectName != null && req.fromProjectName.isBlank())
        {
            return ToolResult.error("fromProjectName is empty: name the open project to read fromFqn from, or " //$NON-NLS-1$
                + "leave it out to read from projectName. Nothing was written.").toJson(); //$NON-NLS-1$
        }
        if (req.fromProjectName != null && !req.isCopy())
        {
            return ToolResult.error("fromProjectName names the project fromFqn is read from; pass it with " //$NON-NLS-1$
                + "fromFqn and methodNames, or drop it. Nothing was written.").toJson(); //$NON-NLS-1$
        }
        if (req.argumentError != null)
        {
            return ToolResult.error(req.argumentError).toJson();
        }
        return null;
    }

    /** A single edit's methods, source, mode and line arguments, and deleteMethods' expectedHash. */
    private static String validateSourceArguments(WriteRequest req)
    {
        String methodsError = validateMethodsArguments(req);
        if (methodsError != null)
        {
            return ToolResult.error(methodsError).toJson();
        }
        if (req.source == null && !req.isCopy() && !req.isDelete() && !MODE_DELETE_LINES.equals(req.mode))
        {
            return ToolResult.error("source is required (or fromFqn + methodNames to copy methods, " //$NON-NLS-1$
                + "or mode=deleteMethods + methodNames to delete them)").toJson(); //$NON-NLS-1$
        }
        if (req.source != null && req.source.length() > MAX_SOURCE_LENGTH)
        {
            return ToolResult.error("source exceeds maximum allowed length (" + MAX_SOURCE_LENGTH + " characters)").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // Validate mode
        if (!EDIT_MODES.contains(req.mode) && !req.isWhole() && !req.isReplaceAll())
        {
            return ToolResult.error("invalid mode '" + req.mode + "'. " + //$NON-NLS-1$ //$NON-NLS-2$
                "Allowed: " + String.join(", ", EDIT_MODES) + ", create, replaceAll, deleteModule" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (req.overwriteEnabled ? ", replace" : "")).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String lineError = validateLineArguments(req);
        if (lineError != null)
        {
            return ToolResult.error(lineError).toJson();
        }
        if (req.isDelete() && (req.expectedHash == null || req.expectedHash.trim().isEmpty()))
        {
            return ToolResult.error("expectedHash is required for mode=deleteMethods. Read the module with " //$NON-NLS-1$
                + "read_module_source and pass its contentHash - or, to finish a move, the fromContentHash " //$NON-NLS-1$
                + "the copy answered.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /** The arguments of the mode: searchReplace's oldSource, replaceAll's and a method-targeted mode's. */
    private static String validateModeArguments(WriteRequest req)
    {
        // Validate oldSource for searchReplace mode
        if (MODE_SEARCH_REPLACE.equals(req.mode)
            && (req.oldSource == null || req.oldSource.isEmpty()))
        {
            return ToolResult.error("oldSource is required for searchReplace mode").toJson(); //$NON-NLS-1$
        }
        if (MODE_SEARCH_REPLACE.equals(req.mode))
        {
            String tooLong = oldSourceTooLong(req.oldSource, "mode=searchReplace"); //$NON-NLS-1$
            if (tooLong != null)
            {
                return ToolResult.error(tooLong).toJson();
            }
        }
        if (req.isReplaceAll())
        {
            String replaceAllError = validateReplaceAllArguments(req);
            if (replaceAllError != null)
            {
                return ToolResult.error(replaceAllError).toJson();
            }
        }
        return validateMethodTargetArguments(req);
    }

    /** A method-targeted mode's methodName and expectedHash. */
    private static String validateMethodTargetArguments(WriteRequest req)
    {
        if (!isMethodTargetedMode(req.mode))
        {
            return null;
        }
        if (req.methodName == null || req.methodName.trim().isEmpty())
        {
            return ToolResult.error("methodName is required for mode=" + req.mode).toJson(); //$NON-NLS-1$
        }
        if (req.expectedHash == null || req.expectedHash.trim().isEmpty())
        {
            return ToolResult.error("expectedHash is required for mode=" + req.mode + //$NON-NLS-1$
                ". Read the module with read_module_source or read_method_source and pass " + //$NON-NLS-1$
                "its contentHash.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /** The refusal of a searchReplace whose oldSource is over the cap, naming the line mode instead. */
    static String oldSourceTooLong(String oldSource, String label)
    {
        int length = oldSource == null ? 0 : oldSource.replace("\r\n", "\n").length(); //$NON-NLS-1$ //$NON-NLS-2$
        if (length <= BslBlockEdits.MAX_OLD_SOURCE_LENGTH)
        {
            return null;
        }
        return label + ": oldSource has " + length + " characters, more than the " //$NON-NLS-1$ //$NON-NLS-2$
            + BslBlockEdits.MAX_OLD_SOURCE_LENGTH + " allowed. Nothing was written. Change a larger block with " //$NON-NLS-1$
            + "mode=replaceLines (startLine, endLine and expectedHash from read_module_source), a whole method " //$NON-NLS-1$
            + "with mode=replaceMethod."; //$NON-NLS-1$
    }

    /** The single-edit call's line arguments: only for a line mode, which takes all of its own. */
    private static String validateLineArguments(WriteRequest req)
    {
        BlockEdit edit = new BlockEdit(-1, req.mode, req.source, null, null, null, req.startLine, req.endLine,
            req.afterLine);
        if (!edit.isLineMode())
        {
            return req.startLine != null || req.endLine != null || req.afterLine != null
                ? "startLine, endLine and afterLine apply only to replaceLines, insertLines and deleteLines; mode=" //$NON-NLS-1$
                    + req.mode + " does not read them. Nothing was written." //$NON-NLS-1$
                : null;
        }
        if (req.isCopy())
        {
            return "fromFqn does not combine with mode=" + req.mode + NOTHING_WRITTEN; //$NON-NLS-1$
        }
        if (req.methodName != null || req.oldSource != null)
        {
            return MODE_PREFIX + req.mode + " takes line numbers, not methodName or oldSource. Nothing was written."; //$NON-NLS-1$
        }
        if (MODE_DELETE_LINES.equals(req.mode) && req.source != null)
        {
            return "mode=deleteLines takes no source: it deletes startLine..endLine. To put text in their place use " //$NON-NLS-1$
                + "mode=replaceLines. Nothing was written."; //$NON-NLS-1$
        }
        String own = validateBlockEdit(edit);
        if (own != null)
        {
            return own;
        }
        if (req.expectedHash == null || req.expectedHash.isBlank())
        {
            return "expectedHash is required for mode=" + req.mode + ": line numbers mean the module as read. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Read it with read_module_source and pass its contentHash."; //$NON-NLS-1$
        }
        return null;
    }

    /** The rules of {@code edits} (#1430): the items carry every edit argument, one expectedHash guards them all. */
    private static String validateEditsArguments(WriteRequest req)
    {
        if (req.modeSent)
        {
            return "edits carries each edit's mode: drop the top-level mode. Nothing was written."; //$NON-NLS-1$
        }
        List<String> sent = new ArrayList<>();
        addIfSent(sent, SOURCE, req.source);
        addIfSent(sent, OLD_SOURCE, req.oldSource);
        addIfSent(sent, METHOD_NAME_KEY, req.methodName);
        addIfSent(sent, METHOD_NAMES, req.methodNames);
        addIfSent(sent, START_LINE, req.startLine);
        addIfSent(sent, END_LINE, req.endLine);
        addIfSent(sent, AFTER_LINE, req.afterLine);
        addIfSent(sent, EXPECTED_SOURCE, req.expectedSource);
        if (req.overwrite)
        {
            sent.add(OVERWRITE);
        }
        if (req.isCopy())
        {
            sent.add(McpKeys.FROM_FQN);
        }
        if (!sent.isEmpty())
        {
            return "edits carries the edit arguments: drop the top-level " + String.join(", ", sent) //$NON-NLS-1$ //$NON-NLS-2$
                + " or put them in an item. fromFqn copies are single calls. Nothing was written."; //$NON-NLS-1$
        }
        if (req.expectedHash == null || req.expectedHash.isBlank())
        {
            return "expectedHash is required with edits: every position refers to the module as read. Read it " //$NON-NLS-1$
                + "with read_module_source and pass its contentHash."; //$NON-NLS-1$
        }
        if (req.edits.isEmpty() || req.edits.size() > BslBlockEdits.MAX_EDITS)
        {
            return "edits takes 1 to " + BslBlockEdits.MAX_EDITS + " items, got " + req.edits.size() //$NON-NLS-1$ //$NON-NLS-2$
                + NOTHING_WRITTEN;
        }
        long total = 0;
        for (BlockEdit edit : req.edits)
        {
            String error = validateBlockEdit(edit);
            if (error != null)
            {
                return error;
            }
            total += edit.source == null ? 0 : edit.source.length();
        }
        if (total > MAX_SOURCE_LENGTH)
        {
            return "the sources of edits have " + total + " characters together, more than the " //$NON-NLS-1$ //$NON-NLS-2$
                + MAX_SOURCE_LENGTH + " allowed. Nothing was written."; //$NON-NLS-1$
        }
        return null;
    }

    private static void addIfSent(List<String> sent, String key, Object value)
    {
        if (value != null)
        {
            sent.add(key);
        }
    }

    /**
     * One block edit's own arguments: its mode is a block edit, it has every argument the mode reads and, in
     * {@code edits}, nothing else.
     *
     * @return the refusal, or {@code null}
     */
    static String validateBlockEdit(BlockEdit edit)
    {
        String label = edit.label();
        if (edit.mode == null || !EDIT_MODES.contains(edit.mode))
        {
            return notBlockEditMessage(edit);
        }
        List<String> takes = takenArguments(edit.mode);
        String extra = extraArgumentsError(edit, takes, label);
        if (extra != null)
        {
            return extra;
        }
        String missing = missingArgumentsError(edit, takes, label);
        if (missing != null)
        {
            return missing;
        }
        return modeArgumentError(edit, label);
    }

    /** The refusal of an edit whose mode is not a block edit. */
    private static String notBlockEditMessage(BlockEdit edit)
    {
        return (edit.index < 0 ? "mode '" + edit.mode + "'" : EDITS_PREFIX + edit.index + "] mode '" + edit.mode + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + " is not a block edit: use one of " + String.join(", ", EDIT_MODES) //$NON-NLS-1$ //$NON-NLS-2$
            + ". create, replaceAll and deleteModule are calls of their own. Nothing was written."; //$NON-NLS-1$
    }

    /** In {@code edits}: the refusal of the arguments an item sends that its mode does not read, or {@code null}. */
    private static String extraArgumentsError(BlockEdit edit, List<String> takes, String label)
    {
        if (edit.index < 0)
        {
            return null;
        }
        List<String> extra = new ArrayList<>();
        addIfSent(extra, SOURCE, takes.contains(SOURCE) ? null : edit.source);
        addIfSent(extra, OLD_SOURCE, takes.contains(OLD_SOURCE) ? null : edit.oldSource);
        addIfSent(extra, METHOD_NAME_KEY, takes.contains(METHOD_NAME_KEY) ? null : edit.methodName);
        addIfSent(extra, METHOD_NAMES, takes.contains(METHOD_NAMES) ? null : edit.methodNames);
        addIfSent(extra, START_LINE, takes.contains(START_LINE) ? null : edit.startLine);
        addIfSent(extra, END_LINE, takes.contains(END_LINE) ? null : edit.endLine);
        addIfSent(extra, AFTER_LINE, takes.contains(AFTER_LINE) ? null : edit.afterLine);
        if (!extra.isEmpty())
        {
            return label + " takes " + String.join(", ", takes) + ", not " + String.join(", ", extra) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + NOTHING_WRITTEN;
        }
        return null;
    }

    /** The refusal of the arguments the mode reads that the edit lacks, or {@code null}. */
    private static String missingArgumentsError(BlockEdit edit, List<String> takes, String label)
    {
        List<String> missing = new ArrayList<>();
        for (String key : takes)
        {
            if (argument(edit, key) == null)
            {
                missing.add(key);
            }
        }
        if (!missing.isEmpty())
        {
            return label + " needs " + String.join(", ", missing) + NOTHING_WRITTEN; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /** The mode's own rules on the values of an edit that has every argument it reads. */
    private static String modeArgumentError(BlockEdit edit, String label)
    {
        if (MODE_SEARCH_REPLACE.equals(edit.mode) && edit.oldSource.isEmpty())
        {
            return label + " needs a non-empty oldSource. Nothing was written."; //$NON-NLS-1$
        }
        if (MODE_SEARCH_REPLACE.equals(edit.mode))
        {
            return oldSourceTooLong(edit.oldSource, label);
        }
        if (MODE_INSERT_LINES.equals(edit.mode) && edit.source.isEmpty())
        {
            return label + " needs a non-empty source: the lines to insert. Nothing was written."; //$NON-NLS-1$
        }
        if (MODE_DELETE_METHODS.equals(edit.mode))
        {
            String names = BslMethodTransfer.validateNames(edit.methodNames);
            return names == null ? null : label + ": " + names; //$NON-NLS-1$
        }
        if (isMethodTargetedMode(edit.mode) && edit.methodName.isBlank())
        {
            return label + " needs a methodName. Nothing was written."; //$NON-NLS-1$
        }
        return null;
    }

    private static List<String> takenArguments(String mode)
    {
        switch (mode)
        {
            case MODE_SEARCH_REPLACE:
                return List.of(OLD_SOURCE, SOURCE);
            case MODE_REPLACE_LINES:
                return List.of(START_LINE, END_LINE, SOURCE);
            case MODE_INSERT_LINES:
                return List.of(AFTER_LINE, SOURCE);
            case MODE_DELETE_LINES:
                return List.of(START_LINE, END_LINE);
            case MODE_DELETE_METHODS:
                return List.of(METHOD_NAMES);
            case MODE_APPEND:
                return List.of(SOURCE);
            default:
                return List.of(METHOD_NAME_KEY, SOURCE);
        }
    }

    private static Object argument(BlockEdit edit, String key)
    {
        switch (key)
        {
            case SOURCE:
                return edit.source;
            case OLD_SOURCE:
                return edit.oldSource;
            case METHOD_NAME_KEY:
                return edit.methodName;
            case METHOD_NAMES:
                return edit.methodNames;
            case START_LINE:
                return edit.startLine;
            case END_LINE:
                return edit.endLine;
            default:
                return edit.afterLine;
        }
    }

    private static String validateDeleteModuleArguments(WriteRequest req)
    {
        if (req.expectedHash == null || req.expectedHash.isBlank())
        {
            return ToolResult.error("expectedHash is required for mode=deleteModule. Read the module with " //$NON-NLS-1$
                + "read_module_source and pass its contentHash.").toJson(); //$NON-NLS-1$
        }
        if (req.source != null || req.oldSource != null || req.methodName != null || req.methodNames != null
            || req.isCopy() || req.expectedSource != null || req.overwrite || req.skipSyntaxCheck
            || !req.normalizeInvalidCharacters || req.startLine != null || req.endLine != null
            || req.afterLine != null)
        {
            return ToolResult.error("mode=deleteModule takes a module address and expectedHash only; " //$NON-NLS-1$
                + "it cannot force-delete a nonblank module.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The argument rules of a copy ({@code fromFqn}) and of {@code mode=deleteMethods} (#978): each takes
     * {@code methodNames} and no {@code source}; a copy runs only in a mode that adds methods; and
     * {@code methodNames} means nothing to any other call, so it is refused there rather than ignored.
     *
     * @param req the parsed request
     * @return the refusal message, or {@code null}
     */
    private static String validateMethodsArguments(WriteRequest req)
    {
        if (req.isCopy() && req.source != null)
        {
            return "source and fromFqn are alternatives: pass exactly one way to supply the methods."; //$NON-NLS-1$
        }
        if (req.isDelete() && req.source != null)
        {
            return "mode=deleteMethods takes no source: it deletes the methods named in methodNames."; //$NON-NLS-1$
        }
        return validateCopyMode(req);
    }

    private static String validateCopyMode(WriteRequest req)
    {
        if (req.isCopy() && !MODE_APPEND.equals(req.mode) && !MODE_INSERT_BEFORE.equals(req.mode)
            && !MODE_INSERT_AFTER.equals(req.mode) && !req.isWhole())
        {
            return "fromFqn supports mode append (the default), insertBefore, insertAfter, or create of " //$NON-NLS-1$
                + "a module that does not exist yet or is blank; got '" + req.mode + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!req.isCopy() && !req.isDelete())
        {
            return req.methodNames == null ? null
                : "methodNames applies only with fromFqn (to copy methods) or mode=deleteMethods; mode=" //$NON-NLS-1$
                    + req.mode + " takes source."; //$NON-NLS-1$
        }
        return BslMethodTransfer.validateNames(req.methodNames);
    }

    /**
     * The argument rules of {@code mode=replaceAll} (#996): it takes {@code oldSource} and {@code source} (an empty
     * {@code source} deletes the occurrences) and none of the arguments that address a method or guard a whole-file
     * replace - they would be silently ignored otherwise. {@code methodNames} and {@code fromFqn} are refused
     * by {@link #validateMethodsArguments} already.
     *
     * @param req the parsed request
     * @return the refusal message, or {@code null}
     */
    private static String validateReplaceAllArguments(WriteRequest req)
    {
        if (req.oldSource == null || req.oldSource.isEmpty())
        {
            return "oldSource is required for replaceAll mode: the fragment whose every whole-word occurrence is " //$NON-NLS-1$
                + "replaced with source."; //$NON-NLS-1$
        }
        if (req.methodName != null && !req.methodName.isEmpty())
        {
            return "methodName does not apply to mode=replaceAll: it replaces every whole-word occurrence of " //$NON-NLS-1$
                + "oldSource in the whole module. Drop methodName, or use mode=replaceMethod for one method."; //$NON-NLS-1$
        }
        return validateReplacementGuards(req);
    }

    private static String validateReplacementGuards(WriteRequest req)
    {
        if (req.expectedSource != null || req.overwrite)
        {
            return "expectedSource and overwrite apply only to mode=replace; mode=replaceAll is guarded by " //$NON-NLS-1$
                + "expectedHash (the contentHash of your last read)."; //$NON-NLS-1$
        }
        String oldText = req.oldSource.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String newText = req.source.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        boolean equalSource = oldText.equals(newText);
        if (equalSource && !(req.normalizeInvalidCharacters && InvalidFileCharacters.contains(req.source)))
        {
            return "oldSource and source are the same text: nothing to replace. Nothing was written."; //$NON-NLS-1$
        }
        return null;
    }

    private static boolean isMethodTargetedMode(String mode)
    {
        return MODE_REPLACE_METHOD.equals(mode) || MODE_INSERT_BEFORE.equals(mode)
            || MODE_INSERT_AFTER.equals(mode);
    }

    /**
     * Computed new module content produced by {@link #computeNewLines}: either a ready
     * {@link ToolResult#error} JSON payload in {@link #error} (the caller returns it
     * verbatim) or the {@link #newLines} to write.
     */
    private static final class NewLinesResult
    {
        final String error;
        final List<String> newLines;
        /** mode=deleteMethods: the deleted methods as declared, and those still called (#978). */
        final List<String> deletedMethods;
        final List<String> stillCalled;
        /** mode=replaceAll: how many occurrences were replaced, where, and what was left (#996). */
        final BslWholeWordReplace.Result replaceAll;
        private InvalidFileCharacters.Result characters;
        /** A block edit whose method-boundary check was skipped, and why (#1430); else null. */
        private String structureWarning;
        /** edits: one line per edit, what it changed and where it landed (#1430); else null. */
        private List<String> editReport;

        private NewLinesResult(String error, List<String> newLines)
        {
            this(error, newLines, null, null, null);
        }

        private NewLinesResult(String error, List<String> newLines, List<String> deletedMethods,
            List<String> stillCalled)
        {
            this(error, newLines, deletedMethods, stillCalled, null);
        }

        private NewLinesResult(String error, List<String> newLines, List<String> deletedMethods,
            List<String> stillCalled, BslWholeWordReplace.Result replaceAll)
        {
            this.error = error;
            this.newLines = newLines;
            this.deletedMethods = deletedMethods;
            this.stillCalled = stillCalled;
            this.replaceAll = replaceAll;
        }
    }

    /**
     * Computes the new module content for the request's mode (read-only — no file is
     * written; only the already-read {@code file}/{@code originalLines} content is
     * consulted). Mirrors the inline {@code switch} exactly, including the replace
     * lost-update precondition and the searchReplace not-found / multiple-match errors.
     * <p>
     * Declares {@code throws Exception} because {@link #checkReplacePrecondition} does,
     * so the same exceptions reach the SAME {@code catch (Exception)} in {@link #execute}
     * as before.
     *
     * @return a {@link NewLinesResult} whose {@link NewLinesResult#error} is non-{@code null}
     *         when the caller must return that JSON payload, otherwise the lines to write
     */
    private NewLinesResult computeNewLines(WriteRequest req, IFile file, boolean fileExists,
        List<String> originalLines, String currentText) throws Exception
    {
        if (req.copy != null)
        {
            return copyLines(req, fileExists, originalLines, currentText);
        }
        String source = req.source;
        switch (req.mode)
        {
            case MODE_CREATE:
            case MODE_REPLACE:
            {
                // create (and replace while the whole-module overwrite is off) writes only a missing or blank
                // module: a module that holds code is edited in blocks (#1430). Judged on the text this plan read.
                boolean holdsCode = holdsCode(fileExists, currentText);
                if (holdsCode && (MODE_CREATE.equals(req.mode) || !req.overwriteEnabled))
                {
                    return new NewLinesResult(holdsCodeRefusal(req), null);
                }
                if (needsReplacePrecondition(req, fileExists, holdsCode))
                {
                    String preconditionError =
                        checkReplacePrecondition(file, req.expectedSource, req.overwrite);
                    if (preconditionError != null)
                    {
                        return new NewLinesResult(preconditionError, null);
                    }
                }
                InvalidFileCharacters.Result characters =
                    InvalidFileCharacters.normalizeSource(source, req.normalizeInvalidCharacters);
                return sourceResult(splitSourceLines(characters.text()), characters, 0);
            }

            case MODE_REPLACE_ALL:
                return replaceAllLines(req, currentText);

            default:
                if (req.blockEdits().isEmpty())
                {
                    return new NewLinesResult(ToolResult.error("unsupported mode: " + req.mode).toJson(), null); //$NON-NLS-1$
                }
                return applyBlockEdits(req, originalLines, currentText);
        }
    }

    /** A copy's lines (#978), judged again on the text this plan read. */
    private static NewLinesResult copyLines(WriteRequest req, boolean fileExists, List<String> originalLines,
        String currentText)
    {
        // Judged again on the text this plan read: code saved into a blank target since prepareCopy is kept.
        if (req.isWhole() && fileExists && currentText != null && !currentText.isBlank())
        {
            return new NewLinesResult(copyOverCodeRefusal(req), null);
        }
        MethodEditResult copied = applyCopy(originalLines, req.mode, req.methodName, req.copy.lines,
            req.copy.methods);
        return new NewLinesResult(copied.error, copied.newLines);
    }

    /** Whether the module as read holds code: it exists and its text is not blank. */
    private static boolean holdsCode(boolean fileExists, String currentText)
    {
        return fileExists && currentText != null && !currentText.isBlank();
    }

    /**
     * Lost-update guard: overwriting an EXISTING module blindly clobbers any edit made since the agent last read it.
     * Creating a NEW module is unconditional (nothing to lose). A matching expectedHash is itself a valid lost-update
     * precondition (the whole-file token proves the agent saw the current state) and was ALREADY validated at step
     * 6b - so when one was supplied, the expectedSource/overwrite precondition is satisfied and skipped.
     */
    private static boolean needsReplacePrecondition(WriteRequest req, boolean fileExists, boolean holdsCode)
    {
        boolean hashGuardSatisfied = req.expectedHash != null && !req.expectedHash.isEmpty();
        return MODE_REPLACE.equals(req.mode) && fileExists && !hashGuardSatisfied
            && (holdsCode || req.expectedSource != null);
    }

    /** A replaceAll's lines (#996), on the text the plan read. */
    private static NewLinesResult replaceAllLines(WriteRequest req, String currentText)
    {
        // The text and normalization searchReplace matches against (#996), so the spelling search_in_code
        // finds is the spelling replaced. Under the modify rule this runs on the text the file holds then,
        // and the count it reports is the count of that text.
        String oldText = req.oldSource.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        // The text planWrite read (local review of #999): the match and the "nothing would change" verdict
        // are judged on ONE read, never on two reads another writer could save between.
        String currentContent = currentText.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        BslWholeWordReplace.Result replaced =
            BslWholeWordReplace.replaceNormalized(currentContent, oldText, req.source,
                req.normalizeInvalidCharacters);
        if (!replaced.replaced())
        {
            return new NewLinesResult(ToolResult.error(replaced.failureMessage()).toJson(), null);
        }
        NewLinesResult result =
            normalizedResult(replaced.characters(), replaced);
        if (currentContent.equals(result.characters.text()))
        {
            return new NewLinesResult(ToolResult.error("source equals oldSource once " //$NON-NLS-1$
                + "normalizeInvalidCharacters replaced forbidden characters in source: " //$NON-NLS-1$
                + "nothing to " //$NON-NLS-1$
                + "replace. Nothing was written. Pass normalizeInvalidCharacters=false to write " //$NON-NLS-1$
                + "the characters as sent.").toJson(), null); //$NON-NLS-1$
        }
        return result;
    }

    /** The refusal of a whole-module write over a module that holds code (#1430), naming the block edits. */
    private static String holdsCodeRefusal(WriteRequest req)
    {
        String why = MODE_CREATE.equals(req.mode)
            ? "mode=create writes only a module that is missing or blank" //$NON-NLS-1$
            : "mode=replace (the deprecated whole-module overwrite) is off in this server's settings"; //$NON-NLS-1$
        String module = req.address == null ? "The module" : "'" + req.address.describe() + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return ToolResult.error(module + " already holds code, and " + why //$NON-NLS-1$
            + ". Nothing was written. Edit it in blocks with expectedHash from read_module_source: searchReplace, " //$NON-NLS-1$
            + "replaceLines/insertLines/deleteLines, replaceMethod/insertBefore/insertAfter/deleteMethods/append, " //$NON-NLS-1$
            + "several at once in edits. To empty it, delete its methods and lines with edits.").toJson(); //$NON-NLS-1$
    }

    /**
     * One change of a block edit, resolved on the module as read (#1430): the lines it names and the lines it may
     * rewrite. deleteMethods gives one per method.
     */
    private static final class Planned
    {
        final BlockEdit edit;
        final BslBlockEdits.Claim claim;
        /** Lines {@code [at, end)} of the module as read the change names; {@code at == end} for an insertion. */
        final int at;
        final int end;
        /** It adds lines without replacing any, so it goes before a change that starts where it does. */
        final boolean insertion;
        /** A method change: the name of the method it replaces or deletes. */
        String method;
        /** searchReplace: the match - its line, column and text. */
        int line;
        int column;
        String oldText;

        Planned(BlockEdit edit, BslBlockEdits.Claim claim, int at, int end, boolean insertion)
        {
            this.edit = edit;
            this.claim = claim;
            this.at = at;
            this.end = end;
            this.insertion = insertion;
        }

        String asRead()
        {
            return at == end ? "inserted after line " + at : "lines " + (at + 1) + "-" + end; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /** One change applied: the module after it and its normalization report, or the refusal. */
    private static final class Step
    {
        final String error;
        final List<String> lines;
        final InvalidFileCharacters.Result characters;

        Step(String error, List<String> lines, InvalidFileCharacters.Result characters)
        {
            this.error = error;
            this.lines = lines;
            this.characters = characters;
        }

        static Step refused(String error)
        {
            return new Step(error, null, null);
        }
    }

    /**
     * The block edits of a call (#1430) - its single edit, or every item of {@code edits}. Each edit is resolved on
     * the module as read and two that rewrite one line are refused; then each is applied as an ordinary single
     * edit, in module order, to the text the edits above it produced, so its normalization reads the real literal
     * context and its place is the one it named, moved by the line counts above. A text or line edit is held to
     * the method boundaries, and no edit may leave a module the method scan cannot read. All or nothing.
     */
    private static NewLinesResult applyBlockEdits(WriteRequest req, List<String> original, String currentText)
    {
        List<BlockEdit> edits = req.blockEdits();
        boolean batch = req.isEdits();
        String unjudgeable = BslBlockEdits.unjudgeable(original);
        boolean trailingBreak = currentText != null && endsWithSeparator(currentText);
        String text = joined(original, trailingBreak);
        List<Planned> planned = new ArrayList<>();
        List<BslBlockEdits.Claim> claims = new ArrayList<>();
        List<String> deletedMethods = new ArrayList<>();
        String unresolved = resolveAll(edits, batch, original, text, planned, claims, deletedMethods);
        if (unresolved != null)
        {
            return new NewLinesResult(unresolved, null);
        }
        String overlap = BslBlockEdits.conflict(claims);
        if (overlap != null)
        {
            return new NewLinesResult(ToolResult.error(overlap).toJson(), null);
        }
        // null when no deleteMethods change was resolved: a resolved one always names its method.
        List<String> deleted = deletedMethods.isEmpty() ? null : deletedMethods;
        return applyOrdered(req, edits, original, planned, deleted, unjudgeable, trailingBreak);
    }

    /**
     * Resolves every edit on the module as read, in call order.
     *
     * @return the refusal of the first edit that does not resolve, or {@code null} with {@code planned}, their
     *     {@code claims} and the {@code deleted} method names filled
     */
    private static String resolveAll(List<BlockEdit> edits, boolean batch, List<String> original, String text,
        List<Planned> planned, List<BslBlockEdits.Claim> claims, List<String> deleted)
    {
        for (BlockEdit edit : edits)
        {
            List<Planned> own = new ArrayList<>();
            String error = resolve(edit, original, text, own);
            if (error != null)
            {
                return batch ? labelled(error, edit.label()) : error;
            }
            for (Planned change : own)
            {
                planned.add(change);
                claims.add(change.claim);
                if (change.method != null && MODE_DELETE_METHODS.equals(edit.mode))
                {
                    deleted.add(change.method);
                }
            }
        }
        return null;
    }

    /**
     * Applies the resolved changes in module order, each as a single edit to the text the changes above it
     * produced, and builds the result. All or nothing.
     */
    private static NewLinesResult applyOrdered(WriteRequest req, List<BlockEdit> edits, List<String> original,
        List<Planned> planned, List<String> deleted, String unjudgeable, boolean trailingBreak)
    {
        boolean batch = req.isEdits();
        List<Planned> ordered = new ArrayList<>(planned);
        ordered.sort(java.util.Comparator.<Planned> comparingInt(change -> change.claim.from)
            .thenComparing(change -> !change.insertion).thenComparingInt(change -> change.claim.index));
        // A batch may re-add a method it deletes (a move): the duplicate check then judges the module written.
        java.util.Set<String> freed = batch ? deletedNames(edits) : java.util.Set.of();
        List<String> current = original;
        List<int[]> done = new ArrayList<>();
        Map<Planned, String> placed = new java.util.IdentityHashMap<>();
        InvalidFileCharacters.Result characters = null;
        boolean textEdit = false;
        for (Planned change : ordered)
        {
            int shift = shiftAt(done, change.at);
            String label = change.edit.label();
            Step step = applyPlanned(change, current, shift, req.normalizeInvalidCharacters, freed, trailingBreak);
            if (step.error != null)
            {
                return new NewLinesResult(batch ? labelled(step.error, label) : step.error, null);
            }
            BslBlockEdits.Splice splice =
                BslBlockEdits.Splice.covering(current, step.lines, change.at + shift, change.end + shift);
            String refusal = stepRefusal(unjudgeable, change, current, splice, step.lines, shift, original);
            if (refusal != null)
            {
                return new NewLinesResult(ToolResult.error(refusal).toJson(), null);
            }
            textEdit |= change.edit.isTextEdit();
            placed.put(change, placement(splice));
            characters = combined(characters, step.characters);
            done.add(new int[] { change.claim.to, step.lines.size() - current.size() });
            current = step.lines;
        }
        NewLinesResult result = new NewLinesResult(null, current, deleted,
            deleted == null ? null : BslBlockEdits.stillCalled(current, deleted));
        result.characters = characters;
        if (textEdit && unjudgeable != null)
        {
            result.structureWarning = "The method-boundary check was skipped because " + unjudgeable //$NON-NLS-1$
                + ": check that the edit stayed where you meant it."; //$NON-NLS-1$
        }
        if (batch)
        {
            result.editReport = editReport(edits, planned, placed);
        }
        return result;
    }

    /** The line count the changes already applied add above {@code at}. */
    private static int shiftAt(List<int[]> done, int at)
    {
        int shift = 0;
        for (int[] earlier : done)
        {
            shift += earlier[0] <= at ? earlier[1] : 0;
        }
        return shift;
    }

    /**
     * The refusal of one applied change: a text edit that crossed a method boundary, else a result the method
     * scan cannot read.
     *
     * @return the refusal text, or {@code null}
     */
    private static String stepRefusal(String unjudgeable, Planned change, List<String> current,
        BslBlockEdits.Splice splice, List<String> lines, int shift, List<String> original)
    {
        String label = change.edit.label();
        // The boundary rule names the edit's own fault, so it answers before the readability of the result.
        String refusal = unjudgeable == null && change.edit.isTextEdit()
            ? BslBlockEdits.boundaryViolation(current, splice, lines, label, shift) : null;
        if (refusal == null)
        {
            refusal = BslBlockEdits.judgeabilityLost(original, lines, label);
        }
        return refusal;
    }

    /** Where a change landed: its 1-based line range, or {@code none} when it left no lines. */
    private static String placement(BslBlockEdits.Splice splice)
    {
        return splice.lines.isEmpty() ? "none" //$NON-NLS-1$
            : (splice.start + 1) + "-" + (splice.start + splice.lines.size()); //$NON-NLS-1$
    }

    /** The character report of the changes so far, joined with the next one's. */
    private static InvalidFileCharacters.Result combined(InvalidFileCharacters.Result characters,
        InvalidFileCharacters.Result next)
    {
        return characters == null ? next : characters.and(next);
    }

    /** The names (lower case) a batch deletes with deleteMethods. */
    private static java.util.Set<String> deletedNames(List<BlockEdit> edits)
    {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (BlockEdit edit : edits)
        {
            if (MODE_DELETE_METHODS.equals(edit.mode) && edit.methodNames != null)
            {
                for (String name : edit.methodNames)
                {
                    names.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        return names;
    }

    /** One line per edit for the answer: what it named in the module as read, and where it landed. */
    private static List<String> editReport(List<BlockEdit> edits, List<Planned> planned, Map<Planned, String> placed)
    {
        List<String> report = new ArrayList<>();
        for (int i = 0; i < edits.size(); i++)
        {
            List<String> before = new ArrayList<>();
            List<String> after = new ArrayList<>();
            for (Planned change : planned)
            {
                if (change.edit == edits.get(i))
                {
                    before.add(change.asRead());
                    if (!"none".equals(placed.get(change))) //$NON-NLS-1$
                    {
                        after.add(placed.get(change));
                    }
                }
            }
            report.add(i + " " + edits.get(i).mode + ": " + String.join(", ", before) + " -> " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + (after.isEmpty() ? "none" : String.join(", ", after))); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return report;
    }

    /** An edit's refusal, named by its index in {@code edits}. */
    private static String labelled(String errorJson, String label)
    {
        try
        {
            JsonElement error = JsonParser.parseString(errorJson).getAsJsonObject().get("error"); //$NON-NLS-1$
            if (error != null && error.isJsonPrimitive())
            {
                return ToolResult.error(label + ": " + error.getAsString()).toJson(); //$NON-NLS-1$
            }
        }
        catch (RuntimeException e)
        {
            // Not a JSON error: answered as it is.
        }
        return errorJson;
    }

    /** The module's lines as one LF text: the lines of the reader, so a line number means one line everywhere. */
    private static String joined(List<String> lines, boolean trailingBreak)
    {
        return String.join("\n", lines) + (trailingBreak && !lines.isEmpty() ? "\n" : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** The blank lines {@code [left, right)} around {@code line}: those a method insertion or deletion collapses. */
    private static int[] blankRun(List<String> lines, int line)
    {
        int left = line;
        while (left > 0 && lines.get(left - 1).isBlank())
        {
            left--;
        }
        int right = line;
        while (right < lines.size() && lines.get(right).isBlank())
        {
            right++;
        }
        return new int[] { left, right };
    }

    /** Resolves an edit on the module as read into its changes, or returns its refusal. */
    private static String resolve(BlockEdit edit, List<String> original, String text, List<Planned> into)
    {
        int index = edit.spliceIndex();
        switch (edit.mode)
        {
            case MODE_APPEND:
                into.add(new Planned(edit, new BslBlockEdits.Claim(index, original.size(), original.size(), false),
                    original.size(), original.size(), true));
                return null;

            case MODE_SEARCH_REPLACE:
                return resolveSearchReplace(edit, original, text, into);

            case MODE_INSERT_LINES:
            {
                String error = BslBlockEdits.afterLineError(edit.label(), edit.afterLine, original.size());
                if (error != null)
                {
                    return ToolResult.error(error).toJson();
                }
                into.add(new Planned(edit, new BslBlockEdits.Claim(index, edit.afterLine, edit.afterLine, false),
                    edit.afterLine, edit.afterLine, true));
                return null;
            }

            case MODE_REPLACE_LINES:
            case MODE_DELETE_LINES:
            {
                String error = BslBlockEdits.lineRangeError(edit.label(), edit.startLine, edit.endLine, original.size());
                if (error != null)
                {
                    return ToolResult.error(error).toJson();
                }
                into.add(new Planned(edit, new BslBlockEdits.Claim(index, edit.startLine - 1, edit.endLine, false),
                    edit.startLine - 1, edit.endLine, false));
                return null;
            }

            case MODE_DELETE_METHODS:
                return resolveDeleteMethods(edit, original, index, into);

            default:
                return resolveAnchored(edit, original, index, into);
        }
    }

    /** deleteMethods: one change per named method, each with the blank run around it. */
    private static String resolveDeleteMethods(BlockEdit edit, List<String> original, int index, List<Planned> into)
    {
        BslMethodTransfer.Result removed = BslMethodTransfer.remove(original, edit.methodNames);
        if (removed.failed())
        {
            return ToolResult.error(removed.error).toJson();
        }
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(original))
        {
            if (removed.methods.contains(span.name))
            {
                int[] run = { blankRun(original, span.startLine)[0], blankRun(original, span.endLine + 1)[1] };
                Planned change = new Planned(edit, new BslBlockEdits.Claim(index, run[0], run[1], true),
                    span.startLine, span.endLine + 1, false);
                change.method = span.name;
                into.add(change);
            }
        }
        return null;
    }

    /** replaceMethod, insertBefore and insertAfter: the change at the anchor method. */
    private static String resolveAnchored(BlockEdit edit, List<String> original, int index, List<Planned> into)
    {
        // No BSL model here on purpose. Loading it touches EMF/Xtext, which the sibling
        // read tools reach only through the UI thread, and this runs on the MCP dispatch
        // thread; marshalling it would add another unbounded wait on a thread a modal
        // dialog can hold. Nothing is lost: the span the model produced was accepted only
        // when it matched the text span line for line, so it could not change an outcome.
        Anchor anchor = findAnchor(original, edit.methodName);
        if (anchor.error != null)
        {
            return anchor.error;
        }
        BslModuleUtils.MethodSpan target = anchor.target;
        Planned change;
        if (MODE_REPLACE_METHOD.equals(edit.mode))
        {
            change = new Planned(edit, new BslBlockEdits.Claim(index, target.startLine, target.endLine + 1,
                false), target.startLine, target.endLine + 1, false);
            change.method = target.name;
        }
        else
        {
            // Anywhere in the blank run around the anchor is one place: the insertion collapses the run.
            int[] run = blankRun(original,
                MODE_INSERT_AFTER.equals(edit.mode) ? target.endLine + 1 : target.startLine);
            change = new Planned(edit, new BslBlockEdits.Claim(index, run[0], run[1], true), run[1], run[1],
                true);
        }
        into.add(change);
        return null;
    }

    /** searchReplace: the one match in the module as read and the lines its replacement changes. */
    private static String resolveSearchReplace(BlockEdit edit, List<String> original, String text, List<Planned> into)
    {
        String oldSource = edit.oldSource.replace("\r\n", "\n").replace('\r', '\n'); //$NON-NLS-1$ //$NON-NLS-2$
        SearchReplaceResult sr = applySearchReplace(text, oldSource, edit.source);
        if (sr.occurrences == 0)
        {
            return ToolResult.error("oldSource not found in current file content. " + //$NON-NLS-1$
                "The file may have changed since last read, or the oldSource text " + //$NON-NLS-1$
                "does not match exactly. Please read the file again with read_module_source.").toJson(); //$NON-NLS-1$
        }
        if (sr.occurrences > 1)
        {
            return ToolResult.error("oldSource found multiple times in the file (" + //$NON-NLS-1$
                sr.occurrences +
                " occurrences). Provide a larger, more specific oldSource fragment " + //$NON-NLS-1$
                "that matches exactly one location.").toJson(); //$NON-NLS-1$
        }
        int start = text.indexOf(oldSource);
        int line = 0;
        int lineStart = 0;
        for (int i = 0; i < start; i++)
        {
            if (text.charAt(i) == '\n')
            {
                line++;
                lineStart = i + 1;
            }
        }
        int last = line;
        for (int i = start; i < start + oldSource.length() - 1; i++)
        {
            last += text.charAt(i) == '\n' ? 1 : 0;
        }
        BslBlockEdits.Splice changed =
            BslBlockEdits.Splice.covering(original, splitSourceLines(sr.newContent), line, last + 1);
        Planned change = new Planned(edit, new BslBlockEdits.Claim(edit.spliceIndex(), changed.start, changed.end,
            false), changed.start, changed.end, false);
        change.line = line;
        change.column = start - lineStart;
        change.oldText = oldSource;
        into.add(change);
        return null;
    }

    /** The method of {@code lines} whose span starts at {@code line} and has {@code name}, or {@code null}. */
    private static BslModuleUtils.MethodSpan spanAt(List<String> lines, int line, String name)
    {
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(lines))
        {
            if (span.startLine == line && span.name.equalsIgnoreCase(name))
            {
                return span;
            }
        }
        return null;
    }

    /** A change applied as a single edit to {@code current}, its place moved by {@code shift} lines. */
    private static Step applyPlanned(Planned change, List<String> current, int shift, boolean normalize,
        java.util.Set<String> freed, boolean trailingBreak)
    {
        BlockEdit edit = change.edit;
        int at = change.at + shift;
        switch (edit.mode)
        {
            case MODE_APPEND:
            {
                SourceNormalization fragment =
                    normalizeSourceInModule(current, current.size(), current.size(), edit.source, normalize);
                List<String> added = splitSourceLines(fragment.source);
                if (!startsWithMethod(added))
                {
                    return new Step(null, appendLines(current, fragment.source), fragment.characters);
                }
                // A method keeps one blank line from the code above it, as insertBefore and insertAfter do.
                int left = blankRun(current, current.size())[0];
                int first = 0;
                while (first < added.size() && added.get(first).isBlank())
                {
                    first++;
                }
                int moved = left + (left > 0 ? 1 : 0) - first - current.size();
                return new Step(null, BslMethodInsertion.insertMethodLines(current, current.size(), added),
                    fragment.characters.shiftLines(moved));
            }

            case MODE_SEARCH_REPLACE:
                return applySearchReplaceAt(change, current, shift, normalize, trailingBreak);

            case MODE_REPLACE_LINES:
            case MODE_INSERT_LINES:
            case MODE_DELETE_LINES:
            {
                int end = change.end + shift;
                String source = MODE_DELETE_LINES.equals(edit.mode) || edit.source == null ? "" : edit.source; //$NON-NLS-1$
                SourceNormalization fragment = normalizeSourceInModule(current, at, end, source, normalize);
                List<String> lines = new ArrayList<>(current.subList(0, at));
                lines.addAll(splitSourceLines(fragment.source));
                lines.addAll(current.subList(end, current.size()));
                return new Step(null, lines, fragment.characters);
            }

            case MODE_DELETE_METHODS:
            {
                BslModuleUtils.MethodSpan span = spanAt(current, at, change.method);
                if (span == null)
                {
                    return Step.refused(movedMethod(change.method));
                }
                return new Step(null, BslMethodTransfer.removeSpans(current, List.of(span)),
                    InvalidFileCharacters.unchanged(null));
            }

            default:
                return applyAnchoredAt(change, current, at, normalize, freed);
        }
    }

    /** searchReplace: the match the module as read had, replaced where the changes above moved it. */
    private static Step applySearchReplaceAt(Planned change, List<String> current, int shift, boolean normalize,
        boolean trailingBreak)
    {
        BlockEdit edit = change.edit;
        String text = joined(current, trailingBreak);
        int offset = 0;
        for (int line = 0; line < change.line + shift; line++)
        {
            offset = text.indexOf('\n', offset) + 1;
        }
        offset += change.column;
        if (!text.startsWith(change.oldText, offset))
        {
            return Step.refused(ToolResult.error("oldSource is no longer where the module as read had it. " //$NON-NLS-1$
                + "Nothing was written. Make the edits touch different lines.").toJson()); //$NON-NLS-1$
        }
        String replaced = text.substring(0, offset) + edit.source
            + text.substring(offset + change.oldText.length());
        BitSet supplied = new BitSet();
        supplied.set(offset, offset + edit.source.length());
        InvalidFileCharacters.Result characters =
            InvalidFileCharacters.normalizeSupplied(replaced, supplied, normalize);
        return new Step(null, splitSourceLines(characters.text()), characters);
    }

    /** replaceMethod, insertBefore and insertAfter at {@code at}, the anchor's place after the changes above. */
    private static Step applyAnchoredAt(Planned change, List<String> current, int at, boolean normalize,
        java.util.Set<String> freed)
    {
        BlockEdit edit = change.edit;
        BslModuleUtils.MethodSpan target = null;
        int end = at;
        if (MODE_REPLACE_METHOD.equals(edit.mode))
        {
            target = spanAt(current, at, change.method);
            if (target == null)
            {
                return Step.refused(movedMethod(change.method));
            }
            end = target.endLine + 1;
        }
        SourceNormalization fragment = normalizeSourceInModule(current, at, end, edit.source, normalize);
        List<BslModuleUtils.MethodSpan> taken = new ArrayList<>(BslModuleUtils.findMethodSpansViaText(current));
        taken.removeIf(span -> freed.contains(span.name.toLowerCase(Locale.ROOT)));
        MethodEditResult applied =
            applyToAnchor(current, edit.mode, edit.methodName, fragment.source, taken, target, at);
        return applied.error != null ? Step.refused(applied.error)
            : new Step(null, applied.newLines, fragment.characters.shiftLines(applied.sourceLineShift - at));
    }

    /** A method an earlier edit of the batch moved out of the place this one named. */
    private static String movedMethod(String name)
    {
        return ToolResult.error("method '" + name + "' is no longer where the module as read had it. Nothing was " //$NON-NLS-1$ //$NON-NLS-2$
            + "written. Make the edits touch different methods.").toJson(); //$NON-NLS-1$
    }

    /** The payload normalized with the module's incoming literal state and untouched surrounding text. */
    private static final class SourceNormalization
    {
        final String source;
        final InvalidFileCharacters.Result characters;

        SourceNormalization(String source, InvalidFileCharacters.Result characters)
        {
            this.source = source;
            this.characters = characters;
        }
    }

    /**
     * Splice raw source before classifying it, including its documentation/annotations. Keep raw separators
     * until normalization, since a removal may form CRLF. The method splice later collapses only blank edge
     * lines (which do not change literal context); its offset adjustment accounts for those removed lines.
     */
    private static SourceNormalization normalizeSourceInModule(List<String> original, int start, int end,
        String source, boolean enabled)
    {
        String prefix = start == 0 ? "" //$NON-NLS-1$
            : String.join("\n", original.subList(0, start)) + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        String suffix = end == original.size() ? "" : "\n" + String.join("\n", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            original.subList(end, original.size()));
        BitSet supplied = new BitSet();
        supplied.set(prefix.length(), prefix.length() + source.length());
        InvalidFileCharacters.Result characters =
            InvalidFileCharacters.normalizeSupplied(prefix + source + suffix, supplied, enabled);
        String normalized = characters.text();
        return new SourceNormalization(normalized.substring(prefix.length(), normalized.length() - suffix.length()),
            characters);
    }

    /** Attach the report, adjusting only for blank lines collapsed by the method splice. */
    private static NewLinesResult sourceResult(List<String> lines, InvalidFileCharacters.Result characters, int shift)
    {
        NewLinesResult result = new NewLinesResult(null, lines);
        result.characters = characters.shiftLines(shift);
        return result;
    }

    private static NewLinesResult normalizedResult(InvalidFileCharacters.Result characters,
        BslWholeWordReplace.Result replaceAll)
    {
        List<String> lines = splitSourceLines(characters.text());
        NewLinesResult result = new NewLinesResult(null, lines, null, null, replaceAll);
        result.characters = characters;
        return result;
    }

    /** Result of a pure method-targeted validation and splice. */
    static final class MethodEditResult
    {
        final String error;
        final List<String> newLines;
        /** Where the source's first line landed, less its own line: for the normalization report's lines. */
        int sourceLineShift;

        MethodEditResult(String error, List<String> newLines)
        {
            this.error = error;
            this.newLines = newLines;
        }
    }

    /**
     * Validates one complete incoming method, resolves one unambiguous anchor in
     * the current module, and performs the requested line splice without I/O.
     * The raw current lines are authoritative: the text span is what the splice uses, and no
     * BSL model is consulted (see the call site for why).
     */
    static MethodEditResult applyMethodTargetedEdit(List<String> originalLines, String mode,
        String methodName, String source)
    {
        Anchor anchor = findAnchor(originalLines, methodName);
        if (anchor.error != null)
        {
            return new MethodEditResult(anchor.error, null);
        }
        int at = MODE_INSERT_AFTER.equals(mode) ? anchor.target.endLine + 1 : anchor.target.startLine;
        return applyToAnchor(originalLines, mode, methodName, source, anchor.moduleSpans, anchor.target, at);
    }

    /**
     * The splice of a copy (#978): the copied methods' lines go into the target as one block - at the end
     * ({@code append}), next to an anchor ({@code insertBefore}/{@code insertAfter}, the anchor found by the
     * rules of the method-targeted modes) or as the whole of a new module ({@code replace}) - with one blank
     * line at each occupied junction. Refused when the target already declares a copied name.
     *
     * @param originalLines the target's lines (empty for a new module)
     * @param mode the copy's mode
     * @param methodName the anchor, for the insert modes
     * @param methodLines the copied methods' lines
     * @param methods the copied methods' declared names
     * @return the new lines or the refusal
     */
    static MethodEditResult applyCopy(List<String> originalLines, String mode, String methodName,
        List<String> methodLines, List<String> methods)
    {
        int insertionLine = originalLines.size();
        if (MODE_INSERT_BEFORE.equals(mode) || MODE_INSERT_AFTER.equals(mode))
        {
            Anchor anchor = findAnchor(originalLines, methodName);
            if (anchor.error != null)
            {
                return new MethodEditResult(anchor.error, null);
            }
            insertionLine = MODE_INSERT_BEFORE.equals(mode) ? anchor.target.startLine : anchor.target.endLine + 1;
        }
        String conflict = BslMethodTransfer.targetConflict(originalLines, methods);
        if (conflict == null)
        {
            conflict = BslMethodTransfer.interceptionConflict(originalLines, methodLines);
        }
        if (conflict != null)
        {
            return methodEditError(conflict);
        }
        if (MODE_REPLACE.equals(mode) || MODE_CREATE.equals(mode))
        {
            return new MethodEditResult(null, new ArrayList<>(methodLines));
        }
        return new MethodEditResult(null, BslMethodInsertion.insertMethodLines(originalLines, insertionLine, methodLines));
    }

    /** The anchor of a method-targeted write: the module's spans and the one span named by methodName. */
    private static final class Anchor
    {
        final String error;
        final List<BslModuleUtils.MethodSpan> moduleSpans;
        final BslModuleUtils.MethodSpan target;

        Anchor(String error, List<BslModuleUtils.MethodSpan> moduleSpans, BslModuleUtils.MethodSpan target)
        {
            this.error = error;
            this.moduleSpans = moduleSpans;
            this.target = target;
        }
    }

    private static Anchor anchorError(String message)
    {
        return new Anchor(ToolResult.error(message).toJson(), null, null);
    }

    /**
     * Finds the one complete declaration named {@code methodName} in an addressable module, or the refusal.
     */
    private static Anchor findAnchor(List<String> originalLines, String methodName)
    {
        // A declaration this line scanner cannot ADDRESS - the keyword alone on its line, or the
        // keyword and a name with the parenthesis on the next - makes every answer below unsafe
        // rather than merely incomplete: the method is invisible, so a span can run straight
        // through it and the duplicate-name check cannot see the name it declares. Naming the
        // line and refusing is the only honest outcome for a whole-line scanner.
        BslModuleUtils.Unaddressable hidden = BslModuleUtils.unaddressable(originalLines);
        if (hidden != null)
        {
            return anchorError("the module has " + hidden.what + " at line " //$NON-NLS-1$ //$NON-NLS-2$
                + (hidden.line + 1) + " ('" + originalLines.get(hidden.line).trim() //$NON-NLS-1$ //$NON-NLS-2$
                + "'), which method-targeted modes cannot address: " + hidden.fix //$NON-NLS-1$
                + ", or edit with mode 'searchReplace'."); //$NON-NLS-1$
        }
        // The mirror of the same blindness: a SECOND declaration written after the opener on
        // one line is invisible to every anchored rule here, so the scan counts one method
        // where two are declared and a span runs straight through the hidden one.
        int crowded = BslModuleUtils.secondDeclarationOnLine(originalLines);
        if (crowded >= 0)
        {
            return anchorError("the module declares two methods on line " + (crowded + 1) //$NON-NLS-1$
                + " ('" + originalLines.get(crowded).trim() //$NON-NLS-1$
                + "'), which method-targeted modes cannot address: one declaration per line. " //$NON-NLS-1$
                + "Split them, or edit with mode 'searchReplace'."); //$NON-NLS-1$
        }
        List<BslModuleUtils.MethodSpan> moduleSpans =
            BslModuleUtils.findMethodSpansViaText(originalLines);
        List<BslModuleUtils.MethodSpan> targets = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : moduleSpans)
        {
            if (span.name.equalsIgnoreCase(methodName))
            {
                targets.add(span);
            }
        }
        if (targets.isEmpty())
        {
            return anchorError(METHOD_NAME + methodName +
                "' was not found in the current module. Read it again with " + //$NON-NLS-1$
                "read_module_source or read_method_source and retry."); //$NON-NLS-1$
        }
        if (targets.size() > 1)
        {
            return anchorError(METHOD_NAME + methodName + "' is ambiguous: " + //$NON-NLS-1$
                targets.size() + " declarations exist in the current module. " + //$NON-NLS-1$
                "Method-targeted writes do not choose between preprocessor branches."); //$NON-NLS-1$
        }
        if (!targets.get(0).complete)
        {
            return anchorError(METHOD_NAME + methodName +
                "' has no matching method terminator in the current module. " + //$NON-NLS-1$
                "The target span is incomplete, so no write was performed."); //$NON-NLS-1$
        }
        return new Anchor(null, moduleSpans, targets.get(0));
    }

    /**
     * The method-targeted splice of {@code source} at line {@code at}: the replaced method's first line, or the
     * insertion point. {@code anchorSpan} is the replaced method; an insertion needs none.
     */
    private static MethodEditResult applyToAnchor(List<String> originalLines, String mode, String methodName, // NOSONAR one splice's facts
        String source, List<BslModuleUtils.MethodSpan> moduleSpans, BslModuleUtils.MethodSpan anchorSpan, int at)
    {

        List<String> sourceLines = splitSourceLines(source);
        // The same guard on the PAYLOAD: a declaration the scanner cannot address hides inside an
        // otherwise one-method source, and the outer method then borrows the hidden one's
        // terminator - the exactly-one-method contract would be satisfied by text that is not.
        BslModuleUtils.Unaddressable hiddenInSource = BslModuleUtils.unaddressable(sourceLines);
        if (hiddenInSource != null)
        {
            return methodEditError("source has " + hiddenInSource.what + " at line " //$NON-NLS-1$ //$NON-NLS-2$
                + (hiddenInSource.line + 1) + " ('" //$NON-NLS-1$
                + sourceLines.get(hiddenInSource.line).trim()
                + "'), which this mode cannot address: " + hiddenInSource.fix + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // And on the payload: "Procedure A() Function B()" reads as ONE method to the scan and
        // as balanced pairs to the syntax check, so without this it would be written as a
        // method nested inside a method - invalid BSL reported as a success.
        int crowdedInSource = BslModuleUtils.secondDeclarationOnLine(sourceLines);
        if (crowdedInSource >= 0)
        {
            return methodEditError("source declares two methods on line " //$NON-NLS-1$
                + (crowdedInSource + 1) + " ('" + sourceLines.get(crowdedInSource).trim() //$NON-NLS-1$ //$NON-NLS-2$
                + "'): this mode takes exactly one method, and a declaration after the opener " //$NON-NLS-1$
                + "on the same line is not one. Put one declaration per line."); //$NON-NLS-1$
        }
        List<BslModuleUtils.MethodSpan> sourceSpans =
            BslModuleUtils.findMethodSpansViaText(sourceLines);
        if (sourceSpans.size() != 1)
        {
            return methodEditError("source must contain exactly one complete Procedure/Function " + //$NON-NLS-1$
                "for mode=" + mode + "; found " + sourceSpans.size() + " declarations."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        BslModuleUtils.MethodSpan incoming = sourceSpans.get(0);
        if (!incoming.complete)
        {
            return methodEditError("source must contain exactly one complete Procedure/Function; " + //$NON-NLS-1$
                "declaration '" + incoming.name + "' has no matching method terminator."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hasNonBlankLinesOutside(sourceLines, incoming.startLine, incoming.endLine))
        {
            return methodEditError("source must consist of exactly one complete Procedure/Function " + //$NON-NLS-1$
                "plus its contiguous documentation and annotations; module-level code or " + //$NON-NLS-1$
                "detached text outside that method is not allowed."); //$NON-NLS-1$
        }

        if (MODE_REPLACE_METHOD.equals(mode)
            && !incoming.name.equalsIgnoreCase(methodName))
        {
            return methodEditError("source declares method '" + incoming.name + //$NON-NLS-1$
                "', but replaceMethod targets '" + methodName + "'. Rename is not supported; " + //$NON-NLS-1$ //$NON-NLS-2$
                "declare the targeted method in source."); //$NON-NLS-1$
        }
        if (!MODE_REPLACE_METHOD.equals(mode))
        {
            for (BslModuleUtils.MethodSpan existing : moduleSpans)
            {
                if (existing.name.equalsIgnoreCase(incoming.name))
                {
                    return methodEditError("cannot insert method '" + incoming.name + //$NON-NLS-1$
                        "': a declaration with that name already exists in the module. " + //$NON-NLS-1$
                        "Read the module again and choose a unique method name."); //$NON-NLS-1$
                }
            }
        }

        BslModuleUtils.MethodSpan target = anchorSpan;
        if (MODE_REPLACE_METHOD.equals(mode) && incoming.isFunction != target.isFunction)
        {
            // Refused for the same reason a rename is: matching the NAME is not the whole
            // contract. Turning a Function into a Procedure takes the return value away from
            // every expression that consumes Target(), and no check below can see it -
            // Function/EndFunction and Procedure/EndProcedure are each balanced on their own.
            return methodEditError("source declares " //$NON-NLS-1$
                + (incoming.isFunction ? "a Function" : "a Procedure") //$NON-NLS-1$ //$NON-NLS-2$
                + ", but '" + methodName + "' is " //$NON-NLS-1$ //$NON-NLS-2$
                + (target.isFunction ? "a Function" : "a Procedure") //$NON-NLS-1$ //$NON-NLS-2$
                + " in the module. replaceMethod does not change the kind of a method, because " //$NON-NLS-1$
                + "callers of a Function consume its return value; declare the same kind in " //$NON-NLS-1$
                + "source, or change the kind deliberately: delete the method with mode=deleteMethods, then add " //$NON-NLS-1$
                + "the new one with insertBefore, insertAfter or append."); //$NON-NLS-1$
        }
        List<String> result;
        if (MODE_REPLACE_METHOD.equals(mode))
        {
            result = new ArrayList<>(originalLines);
            result.subList(target.startLine, target.endLine + 1).clear();
            result.addAll(target.startLine, sourceLines);
        }
        else
        {
            result = BslMethodInsertion.insertMethodLines(originalLines, at, sourceLines);
        }
        MethodEditResult edit = new MethodEditResult(null, result);
        edit.sourceLineShift = at;
        if (!MODE_REPLACE_METHOD.equals(mode))
        {
            int left = at;
            while (left > 0 && originalLines.get(left - 1).isBlank())
            {
                left--;
            }
            int first = 0;
            while (first < sourceLines.size() && sourceLines.get(first).isBlank())
            {
                first++;
            }
            edit.sourceLineShift = left + (left > 0 ? 1 : 0) - first;
        }
        return edit;
    }

    private static MethodEditResult methodEditError(String message)
    {
        return new MethodEditResult(ToolResult.error(message).toJson(), null);
    }

    private static boolean hasNonBlankLinesOutside(List<String> lines, int startLine, int endLine)
    {
        for (int i = 0; i < lines.size(); i++)
        {
            if ((i < startLine || i > endLine) && !lines.get(i).trim().isEmpty())
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs the BSL syntax check (read-only) over the computed {@code newLines} and,
     * on failure, formats the blocking error message exactly as the inline check did.
     *
     * @return a ready {@link ToolResult#error} JSON payload to return verbatim, or
     *         {@code null} when the syntax check passes
     */
    private static String runSyntaxCheck(List<String> newLines)
    {
        BslSyntaxChecker.CheckResult checkResult = BslSyntaxChecker.check(newLines);
        if (checkResult.isValid())
        {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("BSL syntax check failed. Write blocked.\n\n"); //$NON-NLS-1$
        sb.append("Errors:\n"); //$NON-NLS-1$
        for (String error : checkResult.getErrors())
        {
            sb.append("- ").append(error).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("\nPass skipSyntaxCheck=true to force write."); //$NON-NLS-1$
        return ToolResult.error(sb.toString()).toJson();
    }

    /**
     * Builds the success frontmatter + content returned after the module is written
     * (pure string building — no side effects), preserving the exact keys and the
     * {@code linesBefore}/{@code newFile} branch the inline flow used. Package-visible for tests.
     *
     * @param contentHash the {@code contentHash} of the text the write produced, see {@link #writeFile}
     * @param moduleState the adopted-module step's result: a key and, when it has one, a paragraph
     *     for the module of an adopted object; nothing for any other module
     * @return the wrapped success response
     */
    static String buildSuccessResponse(String projectName, String modulePath, String mode, // NOSONAR the response's facts; a parameter object would only rename them
        boolean skipSyntaxCheck, List<String> newLines, boolean fileExists, int totalOriginal,
        String contentHash, String normalizedCharacters, AdoptedModuleState.Result moduleState)
    {
        return buildSuccessResponse(projectName, modulePath, mode, skipSyntaxCheck, newLines, fileExists,
            totalOriginal, contentHash, normalizedCharacters, moduleState, null);
    }

    /**
     * {@link #buildSuccessResponse(String, String, String, boolean, List, boolean, int, String, String,
     * AdoptedModuleState.Result)} with what a copy or a deletion of methods reports (#978): a copy names the
     * methods, its source and the source's token ({@code fromContentHash}), and says how to finish a move; a
     * deletion names the methods and warns about the calls left behind; a repeated method name that does not
     * block the write joins the frontmatter's {@code warning} (#987). Package-visible for tests.
     *
     * @param facts the copy's, deletion's or repeated-name facts, or {@code null} when there are none
     */
    static String buildSuccessResponse(String projectName, String modulePath, String mode, // NOSONAR the response's facts; a parameter object would only rename them
        boolean skipSyntaxCheck, List<String> newLines, boolean fileExists, int totalOriginal,
        String contentHash, String normalizedCharacters, AdoptedModuleState.Result moduleState, MethodFacts facts)
    {
        return buildSuccessResponse(projectName, modulePath, mode, skipSyntaxCheck, newLines, fileExists,
            totalOriginal, contentHash, normalizedCharacters, moduleState, facts, null);
    }

    /**
     * {@link #buildSuccessResponse(String, String, String, boolean, List, boolean, int, String, String,
     * AdoptedModuleState.Result, MethodFacts)} plus the EDT markers of the written module (#1067): the
     * frontmatter counts and the {@code Markers} / {@code New markers} tables. Package-visible for tests.
     *
     * @param markers the module's markers after the write, or {@code null} to leave them out
     */
    static String buildSuccessResponse(String projectName, String modulePath, String mode, // NOSONAR the response's facts; a parameter object would only rename them
        boolean skipSyntaxCheck, List<String> newLines, boolean fileExists, int totalOriginal,
        String contentHash, String normalizedCharacters, AdoptedModuleState.Result moduleState, MethodFacts facts,
        ModuleMarkers.Report markers)
    {
        return buildSuccessResponse(projectName, modulePath, mode, skipSyntaxCheck, newLines, fileExists,
            totalOriginal, contentHash, normalizedCharacters, moduleState, facts, markers, null);
    }

    /**
     * {@link #buildSuccessResponse(String, String, String, boolean, List, boolean, int, String, String,
     * AdoptedModuleState.Result, MethodFacts, ModuleMarkers.Report)} plus what {@code rejectOnNewMarkers} says about
     * a write it kept (#1067): the level and its source, {@code newMarkerCheck} and, when the answer was open, why
     * and what to do. Package-visible for tests.
     *
     * @param guard the check's outcome, or {@code null} at level {@code none}: the response is then unchanged
     */
    static String buildSuccessResponse(String projectName, String modulePath, String mode, // NOSONAR the response's facts; a parameter object would only rename them
        boolean skipSyntaxCheck, List<String> newLines, boolean fileExists, int totalOriginal,
        String contentHash, String normalizedCharacters, AdoptedModuleState.Result moduleState, MethodFacts facts,
        ModuleMarkers.Report markers, Guard guard)
    {
        return buildSuccessResponse(
            new ModuleWrite(projectName, modulePath, mode, skipSyntaxCheck, newLines, fileExists, totalOriginal),
            new TextReport(contentHash, normalizedCharacters, null, null), moduleState, facts, markers, guard);
    }

    /** The write a success response answers: the request's identity and the lines it left in the module. */
    record ModuleWrite(String projectName, String modulePath, String mode, boolean skipSyntaxCheck,
        List<String> newLines, boolean fileExists, int totalOriginal)
    {
    }

    /**
     * What a success response says about the text written: its {@code contentHash}, the characters normalized
     * ({@code null} when none), the character report of the plan actually written - after any replan under the
     * modify rule - and the synchronous parser report of the exact text written, independent of marker validation.
     */
    record TextReport(String contentHash, String normalizedCharacters, InvalidFileCharacters.Result characters,
        BslSyntaxDiagnostics.Report syntax)
    {
    }

    /**
     * {@link #buildSuccessResponse(String, String, String, boolean, List, boolean, int, String, String,
     * AdoptedModuleState.Result, MethodFacts, ModuleMarkers.Report, Guard)} plus the character and parser reports
     * of the text written. Package-visible for tests.
     */
    static String buildSuccessResponse(ModuleWrite write, TextReport text, AdoptedModuleState.Result moduleState,
        MethodFacts facts, ModuleMarkers.Report markers, Guard guard)
    {
        String projectName = write.projectName();
        String modulePath = write.modulePath();
        String mode = write.mode();
        boolean skipSyntaxCheck = write.skipSyntaxCheck();
        List<String> newLines = write.newLines();
        boolean fileExists = write.fileExists();
        int totalOriginal = write.totalOriginal();
        String contentHash = text.contentHash();
        String normalizedCharacters = text.normalizedCharacters();
        InvalidFileCharacters.Result characters = text.characters();
        BslSyntaxDiagnostics.Report syntax = text.syntax();
        FrontMatter fm = FrontMatter.create()
            .put("tool", NAME) //$NON-NLS-1$
            .put(PROJECT_NAME, projectName)
            .putModule(ModuleAddressAnswer.ofSourcePath(modulePath))
            .put("mode", mode) //$NON-NLS-1$
            .put(STATUS, "success") //$NON-NLS-1$
            .put("linesAfter", newLines.size()) //$NON-NLS-1$
            .put("syntaxCheck", skipSyntaxCheck ? "skipped" : "passed"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        if (fileExists)
        {
            fm.put("linesBefore", totalOriginal); //$NON-NLS-1$
        }
        else
        {
            fm.put("newFile", true); //$NON-NLS-1$
        }
        // The token of the text just written - the one read_module_source reports for it - so the next guarded
        // edit carries it as expectedHash without reading the module again (#978).
        if (contentHash != null)
        {
            fm.put(CONTENT_HASH, contentHash);
        }
        putFactsFrontMatter(fm, facts);
        List<String> warnings = new ArrayList<>();
        fm.put("syntaxCheckScope", "block balance and repeated method names only"); //$NON-NLS-1$ //$NON-NLS-2$
        putSyntaxReport(fm, warnings, syntax);
        addFactsWarnings(warnings, facts);

        // Only when something WAS replaced: a key that is always there would be noise on every
        // write, while a silent replacement would leave the caller believing it wrote what it
        // sent. Absent means the source went in untouched.
        if (normalizedCharacters != null)
        {
            fm.put("normalizedCharacters", normalizedCharacters); //$NON-NLS-1$
        }
        // Written as asked (the platform accepts it), but EDT's model will miss what follows.
        String overlap = BslSyntaxChecker.directiveOverlap(newLines);
        if (overlap != null)
        {
            warnings.add(0, overlap + ". The 1C platform accepts overlapping #Region and #If blocks, " //$NON-NLS-1$
                + "but EDT cannot parse them: EDT-based tools will not see the methods after this point. " //$NON-NLS-1$
                + "Nest the blocks inside each other."); //$NON-NLS-1$
        }
        String guardWarning = guard == null ? null : guard.warning();
        if (guardWarning != null)
        {
            warnings.add(guardWarning);
        }
        putKeptCharacters(fm, warnings, characters);
        if (!warnings.isEmpty())
        {
            fm.put("warning", String.join(" ", warnings)); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // The same rule: only for the module of an object adopted into an extension (#711) - every
        // other write answers byte for byte as before. The paragraph comes only with a switch, a state
        // left as it is, a missing extension block or a warning; on every write into an already-Extended
        // module the key alone says it.
        putStateFrontMatter(fm, moduleState, markers, guard);
        return fm.wrapContent(successBody(moduleState, facts, markers));
    }

    /** The frontmatter of what the write did to methods: a copy, deleted methods, block edits and a replaceAll. */
    private static void putFactsFrontMatter(FrontMatter fm, MethodFacts facts)
    {
        if (facts == null)
        {
            return;
        }
        if (facts.copiedMethods != null)
        {
            fm.putList("copiedMethods", facts.copiedMethods) //$NON-NLS-1$
                .put(McpKeys.FROM_FQN, facts.from.fqn())
                .put(McpKeys.FROM_MODULE_TYPE, facts.from.moduleType());
            if (facts.fromProjectName != null)
            {
                fm.put(FROM_PROJECT_NAME, facts.fromProjectName);
            }
            fm.put("fromContentHash", facts.fromContentHash); //$NON-NLS-1$
        }
        if (facts.deletedMethods != null)
        {
            fm.putList("deletedMethods", facts.deletedMethods); //$NON-NLS-1$
        }
        // edits (#1430): per edit, the lines it changed in the module as read and where they landed.
        if (facts.edits != null)
        {
            fm.putList(EDITS, facts.edits);
        }
        // A replaceAll (#996) names how many occurrences it replaced and on which lines of the text before it.
        if (facts.replaceAll != null)
        {
            fm.put("replacements", facts.replaceAll.replacements()) //$NON-NLS-1$
                .put("replacedLines", facts.replaceAll.replacedLinesText()); //$NON-NLS-1$
        }
    }

    /** The parser report of the text written, and its warning. */
    private static void putSyntaxReport(FrontMatter fm, List<String> warnings, BslSyntaxDiagnostics.Report syntax)
    {
        if (syntax != null)
        {
            syntax.putFrontMatter(fm);
            if (syntax.warning() != null)
            {
                warnings.add(syntax.warning());
            }
        }
    }

    /** The warnings of what the write did to methods: callers left, repeated names, structure and case variants. */
    private static void addFactsWarnings(List<String> warnings, MethodFacts facts)
    {
        if (facts == null)
        {
            return;
        }
        if (!facts.stillCalled.isEmpty())
        {
            warnings.add("Deleted methods are still called in this module (a text check of unqualified calls " //$NON-NLS-1$
                + "outside comments and strings): " + String.join(", ", facts.stillCalled) //$NON-NLS-1$ //$NON-NLS-2$
                + ". Qualify the calls with the new module's name or move the callers too."); //$NON-NLS-1$
        }
        if (facts.duplicateWarning != null)
        {
            warnings.add(facts.duplicateWarning);
        }
        if (facts.structureWarning != null)
        {
            warnings.add(facts.structureWarning);
        }
        String caseVariants = facts.replaceAll == null ? null : facts.replaceAll.caseVariantWarning();
        if (caseVariants != null)
        {
            warnings.add(caseVariants);
        }
    }

    /** The invalid characters the write kept as sent, and their warning. */
    private static void putKeptCharacters(FrontMatter fm, List<String> warnings,
        InvalidFileCharacters.Result characters)
    {
        if (characters != null && characters.keptSummary() != null)
        {
            fm.put("keptInvalidCharacters", characters.keptSummary()) //$NON-NLS-1$
                .putIntegerList("keptInvalidCharacterLines", characters.keptLines()); //$NON-NLS-1$
            warnings.add(characters.warning());
        }
    }

    /** The frontmatter of the adopted module's state, the markers and the write guard. */
    private static void putStateFrontMatter(FrontMatter fm, AdoptedModuleState.Result moduleState,
        ModuleMarkers.Report markers, Guard guard)
    {
        String extensionState = moduleState.frontMatterValue();
        if (extensionState != null)
        {
            fm.put(AdoptedModuleState.FRONT_MATTER_KEY, extensionState);
        }
        if (markers != null)
        {
            ModuleMarkers.putFrontMatter(fm, markers);
        }
        if (guard != null)
        {
            guard.putFrontMatter(fm);
        }
    }

    /** The Markdown body of a success: the sentence, the adopted module's note, a move's next step and the markers. */
    private static String successBody(AdoptedModuleState.Result moduleState, MethodFacts facts,
        ModuleMarkers.Report markers)
    {
        String note = moduleState.bodySentence();
        String body = note == null ? "File written successfully" //$NON-NLS-1$
            : "File written successfully\n\n" + note; //$NON-NLS-1$
        if (facts != null && facts.copiedMethods != null)
        {
            body += moveFinishHint(facts);
        }
        // awaitMarkers=false keeps the body of a write without markers: the frontmatter flag alone says it.
        if (markers != null && !markers.isSkipped())
        {
            body += "\n\n" + ModuleMarkers.markdown(markers); //$NON-NLS-1$
        }
        return body;
    }

    /** The body's sentence on finishing a move with deleteMethods after a copy. */
    private static String moveFinishHint(MethodFacts facts)
    {
        return "\n\nTo finish a move, call mode=deleteMethods with fqn=" + facts.from.fqn() //$NON-NLS-1$
            + " moduleType=" + facts.from.moduleType() //$NON-NLS-1$
            + (facts.fromProjectName == null ? "" : " and projectName=" + facts.fromProjectName) //$NON-NLS-1$ //$NON-NLS-2$
            + " with the same methodNames and expectedHash=" + facts.fromContentHash + "."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Counts the number of occurrences of a substring in a string.
     */
    private static int countOccurrences(String text, String search)
    {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(search, idx)) >= 0)
        {
            count++;
            idx++;
        }
        return count;
    }

    /**
     * Result of a pure content-based search/replace.
     * {@code occurrences}: 0 = oldSource absent, 1 = replaced ({@code newContent}
     * set), &gt;1 = ambiguous ({@code newContent} null).
     */
    static final class SearchReplaceResult
    {
        final int occurrences;
        final String newContent;

        SearchReplaceResult(int occurrences, String newContent)
        {
            this.occurrences = occurrences;
            this.newContent = newContent;
        }
    }

    /**
     * Pure content-based search/replace used by MODE_SEARCH_REPLACE. Operating on
     * the raw file content (which keeps the trailing newline) means an oldSource
     * fragment that ends at EOF, including the final newline, is found. Returns
     * occurrences=0 when absent and &gt;1 when ambiguous (newContent null in both),
     * or 1 with the replaced content.
     */
    static SearchReplaceResult applySearchReplace(String currentContent, String oldSource, String newSource)
    {
        int idx = currentContent.indexOf(oldSource);
        if (idx < 0)
        {
            return new SearchReplaceResult(0, null);
        }
        int secondIdx = currentContent.indexOf(oldSource, idx + 1);
        if (secondIdx >= 0)
        {
            return new SearchReplaceResult(countOccurrences(currentContent, oldSource), null);
        }
        String newContent = currentContent.substring(0, idx) + newSource
            + currentContent.substring(idx + oldSource.length());
        return new SearchReplaceResult(1, newContent);
    }

    /**
     * Lost-update precondition for {@code mode=replace} over an EXISTING module.
     * mode=searchReplace is already protected by its {@code oldSource} content match;
     * a full replace would otherwise blindly clobber whatever the module contains now,
     * losing a concurrent edit (or one made between the agent's read and write).
     * <p>
     * Resolution:
     * <ul>
     * <li>{@code expectedSource} provided — compare it to the current module content;
     *     on mismatch reject with a "read it again then retry" steer (mirrors the
     *     searchReplace not-found steer), on match proceed.</li>
     * <li>else {@code overwrite == true} — proceed (explicit force).</li>
     * <li>else — reject and point at expectedSource / overwrite / searchReplace.</li>
     * </ul>
     * Content is compared on {@code \n}-normalized text (same normalization
     * {@code source} and searchReplace use), so a CRLF/LF difference alone is not a
     * spurious mismatch.
     *
     * @return {@code null} to proceed, or a ready {@link ToolResult#error} JSON
     *     payload to return verbatim from {@link #execute}.
     */
    private static String checkReplacePrecondition(IFile file, String expectedSource,
        boolean overwrite) throws Exception
    {
        // Read the raw module content (same normalization searchReplace uses) ONLY
        // when an expectedSource has to be compared; otherwise the decision is purely
        // overwrite vs reject and no file access is needed.
        String currentContent = expectedSource == null
            ? null
            : BslModuleText.readFileText(file).replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        return evaluateReplacePrecondition(currentContent, expectedSource, overwrite);
    }

    /**
     * Pure decision for the {@code mode=replace}-over-existing lost-update guard,
     * split out so it is unit-testable without an Eclipse workspace (mirrors
     * {@link #applySearchReplace}). {@code currentContent} is the {@code \n}-normalized
     * current module content and may be {@code null} when {@code expectedSource} is
     * {@code null} (no content comparison is performed in that branch).
     *
     * @return {@code null} to proceed, or a ready {@link ToolResult#error} JSON
     *     payload to return verbatim from {@link #execute}.
     */
    static String evaluateReplacePrecondition(String currentContent, String expectedSource,
        boolean overwrite)
    {
        if (expectedSource != null)
        {
            String expectedNormalized = expectedSource.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
            if (currentContent == null || !currentContent.equals(expectedNormalized))
            {
                return ToolResult.error("expectedSource does not match the current module content. " + //$NON-NLS-1$
                    "The module changed since you read it (a concurrent edit), so a full replace " + //$NON-NLS-1$
                    "would lose that change. Please read the file again with read_module_source, " + //$NON-NLS-1$
                    "then retry with the up-to-date expectedSource.").toJson(); //$NON-NLS-1$
            }
            return null;
        }
        if (overwrite)
        {
            return null;
        }
        return ToolResult.error("module already exists; a full replace would overwrite it and " + //$NON-NLS-1$
            "could lose a concurrent edit. Pass expectedSource (the content you last read with " + //$NON-NLS-1$
            "read_module_source) to guard against a lost update, or overwrite=true to force, " + //$NON-NLS-1$
            "or use mode=searchReplace to change only a fragment.").toJson(); //$NON-NLS-1$
    }

    /**
     * Pure decision for the {@code expectedHash} optimistic-lock guard, split out so
     * it is unit-testable without an Eclipse workspace (mirrors
     * {@link #evaluateReplacePrecondition}). Applies to ANY write mode and is the cheap
     * counterpart to {@code expectedSource}: the caller round-trips the opaque
     * {@code contentHash} from a read tool, and a change since then is rejected with the
     * same "read it again then retry" steer.
     *
     * @param currentContent the {@code \n}-normalized current module content, or
     *     {@code null} when {@code expectedHash} is blank or the file does not exist
     *     (no content comparison is performed in those branches)
     * @param expectedHash the opaque token the caller carried over from its read; a
     *     blank value disables the guard (backward compatible)
     * @param fileExists whether the target module already exists on disk
     * @return {@code null} to proceed, or a ready {@link ToolResult#error} JSON payload
     *     to return verbatim from {@link #execute}
     */
    static String evaluateExpectedHash(String currentContent, String expectedHash, boolean fileExists)
    {
        if (expectedHash == null || expectedHash.isEmpty())
        {
            return null;
        }
        if (!fileExists)
        {
            return ToolResult.error("expectedHash was provided but this module does not exist yet, " + //$NON-NLS-1$
                "so there is nothing to match. To CREATE a new module omit expectedHash; otherwise the " + //$NON-NLS-1$
                "address is wrong or the module was deleted — re-check with read_module_source.").toJson(); //$NON-NLS-1$
        }
        if (!ContentHash.matches(currentContent, expectedHash))
        {
            return ToolResult.error("expectedHash does not match the current module content. " + //$NON-NLS-1$
                "The module changed since you read it (a concurrent edit), so writing now could lose " + //$NON-NLS-1$
                "that change. Please read the file again with read_module_source and retry with the " + //$NON-NLS-1$
                "up-to-date contentHash.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The refusal for a new {@code ExternalDataSources/.../Forms/<F>/Module.bsl} whose form does not exist
     * ({@code Form.form} missing beside it), or {@code null}.
     */
    static String missingNestedFormError(IFile file, boolean fileExists)
    {
        String path = file.getProjectRelativePath().toString();
        if (fileExists || !path.startsWith("src/ExternalDataSources/") || !path.contains("/Forms/") //$NON-NLS-1$ //$NON-NLS-2$
            || !path.endsWith(MODULE_FILE_SUFFIX) || !(file.getParent() instanceof IFolder))
        {
            return null;
        }
        if (((IFolder)file.getParent()).getFile("Form.form").exists()) //$NON-NLS-1$
        {
            return null;
        }
        return ToolResult.error("Form not found: the form of module '" + ModuleAddressAnswer.ofFile(file).label() //$NON-NLS-1$
            + "' does not exist. Create the form first with create_metadata; " //$NON-NLS-1$
            + "nothing was written.").toJson(); //$NON-NLS-1$
    }

    /**
     * Whether the text ends with a line separator in any of the three spellings.
     *
     * @param source the payload
     * @return whether it ends with a separator
     */
    private static boolean endsWithSeparator(String source)
    {
        return source.endsWith("\n") || source.endsWith("\r"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The module's lines after {@code mode=append}: the current lines, then the source's. An EMPTY
     * source appends nothing, so the write rewrites the module's current text - the no-op an adopted
     * module's step is re-run with (#711). Package-visible for tests.
     *
     * @param originalLines the module's current lines
     * @param source the appended text
     * @return the new lines
     */
    /**
     * The source opens with a method: its first line that is not blank, a comment or a directive declares one.
     * Code of the module body, a region or a lone comment is appended as it is.
     */
    static boolean startsWithMethod(List<String> lines)
    {
        for (String line : lines)
        {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("&")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                continue;
            }
            return BslModuleUtils.METHOD_START_PATTERN.matcher(line).find();
        }
        return false;
    }

    static List<String> appendLines(List<String> originalLines, String source)
    {
        List<String> appended = new ArrayList<>(originalLines);
        appended.addAll(splitSourceLines(source));
        return appended;
    }

    /**
     * Splits source code into lines, handling trailing newline artifact. An empty source is no line
     * at all, not one empty line.
     */
    static List<String> splitSourceLines(String source)
    {
        if (source.isEmpty())
        {
            return new ArrayList<>();
        }

        // All three separators, not just the newline: a payload written with bare carriage
        // returns would otherwise arrive as ONE element holding several physical lines, and
        // every rule here reasons about whole lines.
        String[] parts = source.split("\\r\\n|\\r|\\n", -1); //$NON-NLS-1$
        List<String> lines = new ArrayList<>(Arrays.asList(parts));

        // A trailing separator produces a trailing empty element; remove it to avoid adding an
        // extra blank line. ANY separator, not just the newline: the split above cuts on all
        // three, so a payload ending in a bare carriage return produces that element too - and
        // testing only for the newline left it in, splicing a blank line into the module.
        if (endsWithSeparator(source) && lines.size() > 1
            && lines.get(lines.size() - 1).isEmpty())
        {
            lines.remove(lines.size() - 1);
        }

        return lines;
    }

    /**
     * Detects if the file starts with UTF-8 BOM.
     */
    private boolean detectBom(IFile file)
    {
        try (InputStream is = file.getContents();
             BufferedInputStream bis = new BufferedInputStream(is))
        {
            byte[] bom = new byte[3];
            int read = bis.read(bom);
            return read == 3
                && (bom[0] & 0xFF) == 0xEF
                && (bom[1] & 0xFF) == 0xBB
                && (bom[2] & 0xFF) == 0xBF;
        }
        catch (Exception e)
        {
            // Default: assume BOM for BSL files
            return true;
        }
    }

    /**
     * The line delimiter to write the module with. An EXISTING module keeps its OWN dominant
     * delimiter (so an edit does not flip every line to LF and mark the whole module changed —
     * issue #305); a brand-new module (or an existing single-line one with no delimiter) uses the
     * project's configured line separator, falling back to the platform default.
     *
     * @param project the module's project (for the line-separator preference scope)
     * @param rawCurrentText the file's raw content WITH its original separators, or {@code null}
     *     for a new file
     * @return {@code "\r\n"} or {@code "\n"}
     */
    private static String resolveLineDelimiter(IProject project, String rawCurrentText)
    {
        String detected = detectDominantDelimiter(rawCurrentText);
        if (detected != null)
        {
            return detected;
        }
        String pref = Platform.getPreferencesService().getString(Platform.PI_RUNTIME,
            Platform.PREF_LINE_SEPARATOR, null,
            new IScopeContext[] { new ProjectScope(project), InstanceScope.INSTANCE });
        return (pref != null && !pref.isEmpty()) ? pref : System.lineSeparator();
    }

    /**
     * The dominant line delimiter of {@code text} ({@code "\r\n"} vs {@code "\n"}), or {@code null}
     * when the text is null/empty or has no line break at all (a single line, where the caller falls
     * back to the project default). A tie counts as CRLF (the EDT/1C convention for BSL modules).
     */
    static String detectDominantDelimiter(String text)
    {
        if (text == null || text.isEmpty())
        {
            return null;
        }
        int crlf = countOccurrences(text, "\r\n"); //$NON-NLS-1$
        int lf = countOccurrences(text, "\n") - crlf; // bare LF not part of a CRLF //$NON-NLS-1$
        if (crlf == 0 && lf == 0)
        {
            return null;
        }
        return crlf >= lf ? "\r\n" : "\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The text {@link #writeFile} writes for these lines: joined with the file's own delimiter and ending with it.
     * A module with no lines stays empty (#978: deleting every method): a lone delimiter would be one empty line to
     * every reader, against linesAfter=0. Package-visible for tests.
     */
    static String fileContent(List<String> lines, String lineDelimiter)
    {
        String content = String.join(lineDelimiter, lines);
        if (!lines.isEmpty() && !content.endsWith(lineDelimiter))
        {
            content += lineDelimiter;
        }
        return content;
    }

    /**
     * The length of {@link #fileContent} for these lines, computed from the line lengths without building the text
     * (#999 review): the size bound of a replaceAll runs in both planning passes. Package-visible for tests.
     */
    static long fileContentLength(List<String> lines, String lineDelimiter)
    {
        if (lines.isEmpty())
        {
            return 0;
        }
        long length = (long) lineDelimiter.length() * (lines.size() - 1);
        for (String line : lines)
        {
            length += line.length();
        }
        // The joined text ends with the delimiter exactly when its last delimiter.length() characters spell it; they
        // lie in the last line, or in the delimiter before it and the last line.
        String last = lines.get(lines.size() - 1);
        String tail = lines.size() > 1 && last.length() < lineDelimiter.length() ? lineDelimiter + last : last;
        return tail.endsWith(lineDelimiter) ? length : length + lineDelimiter.length();
    }

    /**
     * Whether {@link #fileContent} of these lines equals {@code text}, decided without building it (local review of
     * #999): the lengths first, then the lines and delimiters in place, stopping at the first difference.
     * Package-visible for tests.
     */
    static boolean writesExactly(List<String> lines, String lineDelimiter, String text)
    {
        if (fileContentLength(lines, lineDelimiter) != text.length())
        {
            return false;
        }
        int offset = 0;
        for (int index = 0; index < lines.size(); index++)
        {
            String line = lines.get(index);
            if (!text.startsWith(line, offset))
            {
                return false;
            }
            offset += line.length();
            if (index < lines.size() - 1)
            {
                if (!text.startsWith(lineDelimiter, offset))
                {
                    return false;
                }
                offset += lineDelimiter.length();
            }
        }
        // The lengths agree, so what is left is the final delimiter the writer adds, or nothing.
        return offset == text.length() || text.startsWith(lineDelimiter, offset);
    }

    /** What {@link #writeFile} put into the module file. */
    private static final class Written
    {
        /** The {@code contentHash} of the written text, as {@code read_module_source} reports it. */
        final String contentHash;
        /** The exact bytes handed to the workspace: what a rollback proves the file still holds (#1067). */
        final byte[] bytes;

        Written(String contentHash, byte[] bytes)
        {
            this.contentHash = contentHash;
            this.bytes = bytes;
        }
    }

    /**
     * The exact bytes a write of these lines puts into the module file: the BOM when the module has one, then
     * {@link #fileContent} in UTF-8. Package-visible for tests.
     */
    static byte[] moduleBytes(List<String> lines, boolean withBom, String lineDelimiter)
    {
        byte[] contentBytes = fileContent(lines, lineDelimiter).getBytes(StandardCharsets.UTF_8);
        if (!withBom)
        {
            return contentBytes;
        }
        byte[] output = new byte[UTF8_BOM.length + contentBytes.length];
        System.arraycopy(UTF8_BOM, 0, output, 0, UTF8_BOM.length);
        System.arraycopy(contentBytes, 0, output, UTF8_BOM.length, contentBytes.length);
        return output;
    }

    /**
     * Writes the module's bytes to the file.
     *
     * @param output the exact bytes of the module, from {@link #moduleBytes}: the BOM when the module has one, then
     *     its lines joined with the module's own separator (see {@link #resolveLineDelimiter})
     * @param guarded whether the write is a guarded one ({@code rejectOnNewMarkers} above {@code none}): then the
     *     platform must refuse a module that changed since it was read, so nothing is forced (see
     *     {@link #writeBytes})
     * @param createdFolders for a guarded creation: receives the folders this call creates, deepest first; else
     *     {@code null}
     * @param syntaxCheck existing-module syntax comparison, refreshed immediately before writing; else null
     * @return the bytes written and the {@code contentHash} of their text (#978): {@link ContentHash#of} over the
     *     written bytes decoded as read_module_source decodes the file ({@link BslModuleText#decodeWrittenText}).
     *     Both come from the bytes handed to the workspace, not from reading the file again: a re-read could vouch
     *     for a later write by someone else, which the next guarded edit - and a rollback - must refuse.
     */
    private static Written writeFile(IFile file, byte[] output, boolean fileExists, boolean guarded,
        List<IFolder> createdFolders, BslSyntaxDiagnostics.Check syntaxCheck) throws Exception
    {
        if (syntaxCheck != null)
        {
            // FORCE may overwrite an external save since planning. Compare syntax with the latest readable text,
            // without adding a refusal. No parser work here: it would widen the read-to-write window. IFile has
            // no compare-and-swap, so an external save after this final read still cannot be excluded.
            syntaxCheck.captureBaseline(() -> BslModuleText.readFileText(file));
        }
        writeBytes(file, output, fileExists, guarded, createdFolders);
        // The written bytes decoded the way read_module_source decodes the file (a leading EF BB BF is a BOM even
        // when the text itself began with U+FEFF; without a BOM the file's declared charset applies), so the token
        // is the one a read reports, whatever the charset - and still not taken from a second read of the file.
        return new Written(ContentHash.of(BslModuleText.decodeWrittenText(file, output)), output);
    }

    /**
     * The one place the module's bytes reach the workspace: {@code setContents} for an existing module, or the
     * creation of the file with its missing parent folders. Unguarded, an existing module is written with
     * {@code FORCE | KEEP_HISTORY}; a new file is never forced, so a file already on disk is not overwritten. Guarded,
     * nothing is forced: the
     * platform refuses a module that is out of sync (a save landed after the snapshot the rollback restores), so
     * that save is neither overwritten nor later rolled back to an older text.
     *
     * @param guarded whether the write is guarded
     * @param createdFolders receives the folders this call creates, deepest first; {@code null} when not collected
     */
    static void writeBytes(IFile file, byte[] output, boolean fileExists, boolean guarded,
        List<IFolder> createdFolders) throws Exception
    {
        InputStream stream = new ByteArrayInputStream(output);

        if (fileExists)
        {
            file.setContents(stream, setContentsFlags(guarded), null);
        }
        else
        {
            // Create parent directories if needed
            createParentFolders(file, createdFolders);
            file.create(stream, false, null);
        }
    }

    /** @return the {@code IFile.setContents} update flags: {@code KEEP_HISTORY}, plus {@code FORCE} unless guarded */
    static int setContentsFlags(boolean guarded)
    {
        return guarded ? IResource.KEEP_HISTORY : IResource.FORCE | IResource.KEEP_HISTORY;
    }

    /**
     * Recursively creates parent folders for the given file.
     *
     * @param created receives each folder this call creates, deepest first; {@code null} when not collected
     */
    private static void createParentFolders(IFile file, List<IFolder> created) throws Exception
    {
        IFolder parent = (IFolder)file.getParent();
        if (parent != null && !parent.exists())
        {
            createFolder(parent, created);
        }
    }

    /**
     * Recursively creates a folder and its parents. With a collector, only a folder this call actually creates is
     * recorded (a parent is made first, so inserting at the front keeps the list deepest first), and a folder that
     * somebody else created in the meantime is not recorded and not an error: the rollback may remove only what
     * this call made.
     */
    static void createFolder(IFolder folder, List<IFolder> created) throws CoreException
    {
        if (folder.exists())
        {
            return;
        }
        if (folder.getParent() instanceof IFolder)
        {
            IFolder parentFolder = (IFolder)folder.getParent();
            if (!parentFolder.exists())
            {
                createFolder(parentFolder, created);
            }
        }
        try
        {
            folder.create(true, true, null);
        }
        catch (CoreException e)
        {
            if (created != null && folder.exists())
            {
                return;
            }
            throw e;
        }
        if (created != null)
        {
            created.add(0, folder);
        }
    }
}
