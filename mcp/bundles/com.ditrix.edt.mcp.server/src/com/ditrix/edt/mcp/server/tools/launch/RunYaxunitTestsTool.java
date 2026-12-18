/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.RunRequest;

/**
 * Tool to run YAXUnit tests for a 1C:Enterprise project.
 *
 * Starts a named background job that launches the application with the
 * {@code RunUnitTests} startup parameter, waits for the launch to terminate, then parses the
 * JUnit XML report and retains its Markdown summary. The start call waits only for its clamped
 * transport-safe window; if the job is still running, it returns the job id for
 * {@code get_job_status}. The full Markdown report is also written to {@code report.md} next to
 * {@code junit.xml} so the user can read it directly from disk.
 */
public class RunYaxunitTestsTool implements IMcpTool
{
    public static final String NAME = "run_yaxunit_tests"; //$NON-NLS-1$

    /** Input/filter param: extension names to filter tests by extension. */
    static final String KEY_EXTENSIONS = "extensions"; //$NON-NLS-1$

    /** Input/filter param: module names to filter tests. */
    static final String KEY_MODULES = "modules"; //$NON-NLS-1$

    /** Input/filter param: test names in Module.Method format. */
    static final String KEY_TESTS = "tests"; //$NON-NLS-1$

    /**
     * Input/filter param: YAXUnit tags to select tests by.
     *
     * <p>Lands in {@code filter.tags} of the generated {@code xUnitParams.json}; the framework
     * ({@code ЮТФильтрацияСлужебный.УстановитьКонтекст}) reads that key and applies the filter
     * itself, so nothing here interprets a tag. Verified against YAXUnit v25.12:
     * <ul>
     *   <li>values are OR-ed with one another and AND-ed with the other filter families;</li>
     *   <li>a test is selected when its MODULE, its SUITE, or the test itself carries a listed
     *       tag — tags are inherited downwards;</li>
     *   <li>matching is case-INSENSITIVE (the framework lowercases both the filter and the
     *       declared tag before comparing);</li>
     *   <li>an EMPTY list is not a filter at all — the framework treats it as "no tag filter"
     *       and runs everything, which is why the empty case is left out of the JSON entirely;</li>
     *   <li>there is NO negation/exclusion syntax — a leading '-' is matched literally.</li>
     * </ul>
     */
    static final String KEY_TAGS = "tags"; //$NON-NLS-1$

    /** JUnit XML report file name written by the YAXUnit run. */
    static final String VAL_JUNIT_XML = "junit.xml"; //$NON-NLS-1$

    /**
     * Hard ceiling (seconds) on how long ONE start call may hold the MCP transport open, and the
     * default start-call wait window.
     *
     * <p>An MCP client cuts a call at its own transport timeout — around 60 seconds for the
     * clients this tool is driven by — while the pre-launch preparation of a real
     * configuration runs for minutes. A polling window above that ceiling is therefore not a
     * longer wait, it is a wait the caller never sees the end of: the call dies on the wire
     * with a bare "operation timed out", carrying neither the phase nor the reason (#357).
     * The start call is bounded by this ceiling so the answer always arrives while someone is
     * still listening — {@code Pending} with the job id and phase when the work is not done,
     * which is strictly more information than a transport error. The named job is not bounded by
     * this value and continues collecting the report.
     *
     * <p>A caller may ask for LESS (a short probe), never for more: a larger {@code timeout}
     * is clamped, and the schema says so rather than advertising a window the transport
     * cannot deliver.
     */
    static final int MAX_TIMEOUT_SECONDS = (int)(ServerTiming.CLIENT_ANSWER_BUDGET_MS / 1000L);

    private static final int DEFAULT_TIMEOUT = MAX_TIMEOUT_SECONDS;

    /** Input param: the start call's wait, named as in every job-mode tool. */
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** Input param: the deprecated alias of {@link #KEY_WAIT_SECONDS}, accepted and clamped as before. */
    static final String KEY_TIMEOUT = "timeout"; //$NON-NLS-1$
    static final int POLL_INTERVAL_MS = 1000;

    /** Phase label while the launch configuration and its application are being resolved. */
    static final String PHASE_RESOLVE = "resolve"; //$NON-NLS-1$

    /** Phase label while the test launch is being spawned. */
    static final String PHASE_SPAWN = "spawn"; //$NON-NLS-1$

    /** Phase label while the spawned launch is running the tests. */
    static final String PHASE_RUN = "run"; //$NON-NLS-1$

    public RunYaxunitTestsTool()
    {
        this(BackgroundJobs.shared());
    }

    RunYaxunitTestsTool(BackgroundJobs jobs)
    {
        this.submission = new YaxunitJobSubmission(jobs);
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Run YAXUnit tests as a named background job and return a JUnit Markdown report. "  //$NON-NLS-1$
            + "The start call waits up to `waitSeconds` (default and maximum " + MAX_TIMEOUT_SECONDS  //$NON-NLS-1$
            + "s): a short run returns the report in that call, otherwise Pending returns a jobId "  //$NON-NLS-1$
            + "to poll with get_job_status. Address a known run by jobId, NOT by repeating the "  //$NON-NLS-1$
            + "arguments - a repeated start attaches only while that job is still running, and "  //$NON-NLS-1$
            + "otherwise launches a second run. Parameters and examples: "  //$NON-NLS-1$
            + "get_tool_guide('run_yaxunit_tests')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("launchConfigurationName", //$NON-NLS-1$
                "Exact runtime-client launch config name (preferred; from list_configurations).") //$NON-NLS-1$
            .stringProperty("projectName", "EDT project name (required if launchConfigurationName is omitted).") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("applicationId", //$NON-NLS-1$
                "Application ID from get_applications (required if launchConfigurationName is omitted).") //$NON-NLS-1$
            .stringArrayProperty(KEY_EXTENSIONS, "Extension names to filter tests (array; a comma-separated string is also accepted).") //$NON-NLS-1$
            .stringArrayProperty(KEY_MODULES, "Module names to filter tests (array; a comma-separated string is also accepted).") //$NON-NLS-1$
            .stringArrayProperty(KEY_TESTS, "Test names in Module.Method format (array; a comma-separated string is also accepted).") //$NON-NLS-1$
            .stringArrayProperty(KEY_TAGS, //$NON-NLS-1$
                "YAXUnit tags to select tests by (array; a comma-separated string is also accepted). " //$NON-NLS-1$
                    + "A test is selected when its module, its suite, or the test itself carries one " //$NON-NLS-1$
                    + "of these tags; several tags are OR-ed, and the tag filter is AND-ed with " //$NON-NLS-1$
                    + "extensions/modules/tests. Matching is case-insensitive. Exclusion is NOT " //$NON-NLS-1$
                    + "supported by YAXUnit — a leading '-' is matched literally, not negated. A tag " //$NON-NLS-1$
                    + "no test carries is not an error, just an empty selection.") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS, WAIT_SECONDS_DESCRIPTION, 0, MAX_TIMEOUT_SECONDS)
            .integerProperty(KEY_TIMEOUT, "Deprecated alias of waitSeconds; a value above " //$NON-NLS-1$
                + MAX_TIMEOUT_SECONDS + " is clamped to it. Pass waitSeconds instead.") //$NON-NLS-1$
            .booleanProperty("updateBeforeLaunch", //$NON-NLS-1$
                "Auto-chain (default: true): recompute only the projects whose sources changed " //$NON-NLS-1$
                    + "(the configuration is not exempt), terminate a live client and run a silent DB " //$NON-NLS-1$
                    + "update first, so a freshly edited extension runs " //$NON-NLS-1$
                    + "fresh (not stale), auto-answering the platform's update dialogs. This makes a " //$NON-NLS-1$
                    + "blocking dialog unlikely, NOT impossible: a dialog EDT raises outside the tool's " //$NON-NLS-1$
                    + "own windows still waits for a human, and the tool reports it as a Pending whose " //$NON-NLS-1$
                    + "phase stops changing. false: legacy delegate behaviour — no client sweep, no " //$NON-NLS-1$
                    + "auto-confirmed update dialog; platform dialogs may appear and block. Results are " //$NON-NLS-1$
                    + "retained by jobId until registry eviction, while a new start after completion " //$NON-NLS-1$
                    + "always executes a fresh run regardless of this flag.") //$NON-NLS-1$
            .stringProperty("updateScope", UPDATE_SCOPE_DESCRIPTION) //$NON-NLS-1$
            .stringProperty("externalInfobaseChanges", //$NON-NLS-1$
                ExternalInfobaseChangesPolicy.PARAMETER_DESCRIPTION) //$NON-NLS-1$
            .stringProperty("standaloneServerPortConflict", //$NON-NLS-1$
                StandaloneServerPortConflictPolicy.PARAMETER_DESCRIPTION)
            .booleanProperty("debug", //$NON-NLS-1$
                "true launches in DEBUG mode so breakpoints fire: a short start returns the "  //$NON-NLS-1$
                    + "launch handle and you call wait_for_break next, while Pending returns a "  //$NON-NLS-1$
                    + "jobId for get_job_status. Default false polls and returns the report.")  //$NON-NLS-1$
            .build();
    }

    /** Schema documentation for {@code waitSeconds}: states the transport ceiling instead of hiding it (#357). */
    private static final String WAIT_SECONDS_DESCRIPTION =
        "Seconds the start call waits for its background job: 0 to " + MAX_TIMEOUT_SECONDS //$NON-NLS-1$
            + ", default " + MAX_TIMEOUT_SECONDS + " (an MCP transport cuts the call at around 60s). " //$NON-NLS-1$ //$NON-NLS-2$
            + "A job that finishes in this " //$NON-NLS-1$
            + "window returns the same report in this call. Otherwise the call returns Pending " //$NON-NLS-1$
            + "with jobId; poll get_job_status with that id. This value never limits the job's " //$NON-NLS-1$
            + "server-side lifetime."; //$NON-NLS-1$

    static final String UPDATE_SCOPE_DESCRIPTION =
        "Which projects to rebuild+update before the run: 'all' (configuration + dependent " //$NON-NLS-1$
            + "extensions, default), 'configuration', or 'extension:<ProjectName>' " //$NON-NLS-1$
            + "(comma-separate several). Within that scope only the projects whose sources " //$NON-NLS-1$
            + "changed are recomputed, so a freshly edited extension's .cfe is regenerated and " //$NON-NLS-1$
            + "loaded into the infobase before the run. " //$NON-NLS-1$
            + "Unknown extension names fail the call (the error lists the available names). " //$NON-NLS-1$
            + "Only applies when updateBeforeLaunch=true."; //$NON-NLS-1$

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public boolean connectsToInfobase()
    {
        // The pre-launch recompute + the launch itself connect to the infobase, both
        // possibly running in the background prep Job (issue #270).
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String configName = JsonUtils.extractStringArgument(params, "launchConfigurationName"); //$NON-NLS-1$
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, "applicationId"); //$NON-NLS-1$
        // extensions/modules/tests/tags are declared as arrays but threaded internally as
        // comma-strings (run key, retry, buildParamsJson). extractArrayArgument accepts
        // BOTH a JSON array and a comma-separated string; re-join to the canonical comma
        // form so the downstream String plumbing is unchanged.
        String extensions = YaxunitParameters.joinList(JsonArrayArguments.extractArrayArgument(params, KEY_EXTENSIONS));
        String modules = YaxunitParameters.joinList(JsonArrayArguments.extractArrayArgument(params, KEY_MODULES));
        String tests = YaxunitParameters.joinList(JsonArrayArguments.extractArrayArgument(params, KEY_TESTS));
        String tags = YaxunitParameters.joinList(JsonArrayArguments.extractArrayArgument(params, KEY_TAGS));
        Integer timeout = waitSeconds(params);
        if (timeout == null)
        {
            return waitSecondsRefusal(params);
        }
        boolean updateBeforeLaunch = JsonUtils.extractBooleanArgument(params, //$NON-NLS-1$
            "updateBeforeLaunch", true); //$NON-NLS-1$
        String updateScope = JsonUtils.extractStringArgument(params, "updateScope"); //$NON-NLS-1$
        String rawPolicy = JsonUtils.extractStringArgument(params, "externalInfobaseChanges"); //$NON-NLS-1$
        ExternalInfobaseChangesPolicy externalChanges = ExternalInfobaseChangesPolicy.parse(rawPolicy);
        if (externalChanges == null)
        {
            return ToolResult.error("Unknown externalInfobaseChanges value: '" + rawPolicy //$NON-NLS-1$
                + "'. Accepted values: " + ExternalInfobaseChangesPolicy.acceptedValues()).toJson(); //$NON-NLS-1$
        }
        String rawPortPolicy =
            JsonUtils.extractStringArgument(params, "standaloneServerPortConflict"); //$NON-NLS-1$
        StandaloneServerPortConflictPolicy portConflict =
            StandaloneServerPortConflictPolicy.parse(rawPortPolicy);
        if (portConflict == null)
        {
            return ToolResult.error("Unknown standaloneServerPortConflict value: '" + rawPortPolicy //$NON-NLS-1$
                + "'. Accepted values: " //$NON-NLS-1$
                + StandaloneServerPortConflictPolicy.acceptedValues()).toJson();
        }
        boolean debug = JsonUtils.extractBooleanArgument(params, "debug", false); //$NON-NLS-1$ //$NON-NLS-2$

        boolean hasName = configName != null && !configName.isEmpty();
        if (!hasName)
        {
            if (projectName == null || projectName.isEmpty())
            {
                return ToolResult.error("projectName is required (or pass launchConfigurationName)").toJson(); //$NON-NLS-1$
            }
            if (applicationId == null || applicationId.isEmpty())
            {
                return ToolResult.error("applicationId is required (or pass launchConfigurationName). " //$NON-NLS-1$
                    + "Use get_applications or list_configurations.").toJson(); //$NON-NLS-1$
            }
        }

        YaxunitLaunchRegistry.ensureLaunchListenerRegistered();
        YaxunitLaunchRegistry.purgeTerminatedLaunches();

        RunRequest request = new RunRequest(configName, projectName, applicationId, extensions,
            modules, tests, tags, timeout.intValue(), updateBeforeLaunch, updateScope, externalChanges,
            portConflict, debug);
        return submission.startOrAttach(request);
    }

    /**
     * The start call's wait: {@code waitSeconds} validated like every job-mode tool, else the deprecated
     * {@code timeout} clamped as it always was, else the default.
     *
     * @return the seconds to wait, or {@code null} when {@code waitSeconds} is invalid or contradicts {@code timeout}
     */
    static Integer waitSeconds(Map<String, String> params)
    {
        boolean hasWait = params != null && params.containsKey(KEY_WAIT_SECONDS);
        boolean hasAlias = params != null && params.containsKey(KEY_TIMEOUT);
        if (!hasWait)
        {
            return clampTimeout(hasAlias ? JsonUtils.extractIntArgument(params, KEY_TIMEOUT, DEFAULT_TIMEOUT)
                : DEFAULT_TIMEOUT);
        }
        Integer wait = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_TIMEOUT,
            MAX_TIMEOUT_SECONDS);
        if (wait == null || !hasAlias)
        {
            return wait;
        }
        int alias = JsonUtils.extractIntArgument(params, KEY_TIMEOUT, Integer.MIN_VALUE);
        return alias == wait.intValue() ? wait : null;
    }

    /** The refusal of an invalid {@code waitSeconds}, or of one that contradicts {@code timeout}. */
    private static String waitSecondsRefusal(Map<String, String> params)
    {
        Integer wait = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_TIMEOUT,
            MAX_TIMEOUT_SECONDS);
        if (wait == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                DEFAULT_TIMEOUT, MAX_TIMEOUT_SECONDS);
        }
        return ToolResult.error("waitSeconds " + wait + " contradicts its deprecated alias timeout " //$NON-NLS-1$ //$NON-NLS-2$
            + BackgroundJobPolling.asSent(params.get(KEY_TIMEOUT)) + ". Pass waitSeconds only.").toJson(); //$NON-NLS-1$
    }

    /**
     * Clamps the caller's polling window into {@code [1, }{@link #MAX_TIMEOUT_SECONDS}{@code ]}.
     *
     * <p>Pure (test seam): the ceiling is the whole point of the parameter's contract, so it is
     * asserted directly rather than through a live launch.
     *
     * @param requested the raw {@code timeout} argument
     * @return the window this call will actually honour
     */
    static int clampTimeout(int requested)
    {
        if (requested < 1)
        {
            return 1;
        }
        return Math.min(requested, MAX_TIMEOUT_SECONDS);
    }

    private final YaxunitJobSubmission submission;
}
