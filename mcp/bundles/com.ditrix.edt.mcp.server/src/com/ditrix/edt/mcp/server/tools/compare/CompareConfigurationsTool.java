/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.ComparisonArguments.namedArgumentsPresent;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonArguments.trimToNull;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonArguments.validateMergeRulesFile;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonArguments.validateScopeArgument;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonReport.revisionLabel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonTreeReport;
import com.ditrix.edt.mcp.server.utils.compare.PlatformAnswer;
import com.ditrix.edt.mcp.server.utils.compare.SlotClaim;
import com.ditrix.edt.mcp.server.utils.compare.SlotHandback.Ending;
import com.ditrix.edt.mcp.server.utils.compare.SlotHandback;

/**
 * Starts one three-way comparison — the project's working tree against two git revisions —
 * as a background job and reports the resulting tree.
 * <p>
 * Three measured constraints shape the whole design, and each one is answered here rather
 * than hidden:
 * <ul>
 * <li><b>One comparison per EDT instance.</b> The platform's comparison manager asserts that
 * no other comparison is running, so a second launch is REFUSED with the live comparison's id
 * and the way to stop it. It is never queued: a queued launch would look accepted and then sit
 * behind work the caller cannot see.</li>
 * <li><b>The call never waits for the comparison.</b> A real configuration takes minutes, far
 * past any transport-safe wait, so the call returns a {@code jobId} and the comparison keeps
 * running. Poll it with {@code get_job_status}; stop it with {@code cancel_job}.</li>
 * <li><b>Failure has no status of its own.</b> {@code ComparisonProcessStatus} has no FAILED
 * literal — a failed comparison keeps its last status forever — so the poll loop reads the
 * batch's failure cause on EVERY tick. Reading it only at the end would render a dead
 * comparison as "still running" until the job's budget expired.</li>
 * <li><b>A finished comparison stays live, and only this tool can end it.</b> Its session
 * is what {@code get_comparison_node} reads, so it outlives the job that produced the
 * report - and it keeps EDT's single slot with it. {@code cancel_job} cannot give that slot
 * back: the job registry answers a job that already published its result with
 * ALREADY_TERMINAL and never invokes the owning tool's handler at all. The ways back are
 * the {@code releaseComparisonId} form of this call and the registry's idle TTL.</li>
 * </ul>
 * <p>
 * This tool never merges and cannot: it holds no comparison manager, only the read-only
 * {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine} facade, and the merge starters are absent from the bundle
 * altogether.
 */
public class CompareConfigurationsTool implements IMcpTool
{
    /** MCP tool name. */
    public static final String NAME = "compare_configurations"; //$NON-NLS-1$

    /** Per-call wait used when the caller names none. */
    static final int DEFAULT_WAIT_SECONDS = 5;

    /**
     * Largest per-call wait. Well below the transport's own ceiling: this call is a START,
     * and a caller that wants the result polls the job instead of holding a request open.
     */
    static final int MAX_WAIT_SECONDS = 25;

    /**
     * Total budget for the background job. A full configuration comparison is measured in
     * minutes, and an unbounded job would hold one of the shared workers until EDT restarts.
     */
    static final long JOB_TIMEOUT_MS = TimeUnit.HOURS.toMillis(2);

    /** How often the job asks the engine for its status and failure cause. */
    static final long POLL_INTERVAL_MS = 500L;

    /** How often the job writes a progress line, in poll ticks. */
    static final int PROGRESS_EVERY_TICKS = 20;

    /**
     * How many CONSECUTIVE polls may answer "the status could not be read" before the comparison
     * is given up on.
     * <p>
     * At {@link #POLL_INTERVAL_MS} that is about three seconds, and it is deliberately short: a
     * comparison SERVICE that has gone away is already its own failure on the tick that sees it,
     * so what is ridden out here is the narrow window in which EDT still lists the handle but
     * cannot answer for its session. One such tick is evidence of nothing — failing on it ends a
     * healthy comparison — while a run of them is a comparison nobody can read, and sitting out
     * the two-hour job budget for that helps no one.
     */
    static final int MAX_UNREADABLE_TICKS = 6;

    /**
     * How many CONSECUTIVE polls may find the comparison still waiting to be STARTED before it is
     * given up on.
     * <p>
     * A separate budget from {@link #MAX_UNREADABLE_TICKS}, and much longer, because it counts a
     * different thing. {@code startComparison} SCHEDULES the launch: until Eclipse runs it, EDT
     * lists no handle and answers no status, and those readings are indistinguishable from an
     * unreadable comparison unless the session's own "EDT has listed this at least once" latch is
     * consulted. Spending the three-second unreadable budget on them meant that a scheduler busy
     * with a build or an index for a few seconds got a correctly queued comparison CANCELLED, and
     * the caller told it could not be read. At {@link #POLL_INTERVAL_MS} this is one minute -
     * long enough for a loaded workbench to get to the job, short enough that a launch the
     * platform silently dropped is not waited out for the whole two-hour job budget.
     */
    static final int MAX_STARTING_TICKS = 120;

    private static final String KEY_PROJECT_NAME = "projectName"; //$NON-NLS-1$
    private static final String KEY_OTHER_REVISION = "otherRevision"; //$NON-NLS-1$
    private static final String KEY_ANCESTOR_REVISION = "ancestorRevision"; //$NON-NLS-1$
    static final String KEY_SCOPE = "scope"; //$NON-NLS-1$
    static final String KEY_MERGE_RULES_FILE = "mergeRulesFile"; //$NON-NLS-1$
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$
    private static final String KEY_LIMIT = "limit"; //$NON-NLS-1$
    private static final String KEY_CHANGED_ONLY = "changedOnly"; //$NON-NLS-1$
    private static final String KEY_RELEASE_COMPARISON_ID = "releaseComparisonId"; //$NON-NLS-1$

    private final Backend backend;
    private final ComparisonJob job;

    /** Production wiring: the read-only engine facade and the shared job registry. */
    public CompareConfigurationsTool()
    {
        this(new EngineBackend(), BackgroundJobs.shared());
    }

    /**
     * @param backend the comparison backend (a stub in tests)
     * @param jobs the background-job registry
     */
    CompareConfigurationsTool(Backend backend, BackgroundJobs jobs)
    {
        this(backend, jobs, POLL_INTERVAL_MS);
    }

    /**
     * The same seam {@code ComparisonSessionRegistry} takes for its own pause, and for the same
     * reason: {@link #MAX_STARTING_TICKS} is a minute at the production interval, so the ending it
     * governs could otherwise only be reached by a test that slept for one.
     * <p>
     * It shortens the WAIT and nothing else - the tick counts, the endings and the sentences are
     * the production ones - and the interval is what the reported budget is computed from, so a
     * shortened run reports the budget it actually spent rather than the one it did not.
     *
     * @param backend the comparison backend (a stub in tests)
     * @param jobs the background-job registry
     * @param pollIntervalMs how long the poll loop sleeps between two ticks
     */
    CompareConfigurationsTool(Backend backend, BackgroundJobs jobs, long pollIntervalMs)
    {
        this.backend = backend;
        this.job = new ComparisonJob(backend, jobs, pollIntervalMs);
    }

    ComparisonJob job()
    {
        return job;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        // The load-bearing facts live HERE, not in the parameter prose: InputSchemaCompactor
        // strips parameter descriptions that are not on its allowlist, so a fact stated only
        // there would not reach the client at all.
        return "Compare a project's working tree against two git revisions (three-way) and report which top objects " //$NON-NLS-1$
            + "differ. Read-only: never merges, never writes the project. Returns a jobId immediately: poll " //$NON-NLS-1$
            + "get_job_status, stop with cancel_job. EDT runs ONE comparison at a time; a second call while one is " //$NON-NLS-1$
            + "live is refused and names it. A FINISHED comparison keeps the slot: free it by calling this tool " //$NON-NLS-1$
            + "with releaseComparisonId alone. Omitting scope compares the WHOLE configuration. Expand one object " //$NON-NLS-1$
            + "with get_comparison_node. Full parameters and examples: call " //$NON-NLS-1$
            + "get_tool_guide('compare_configurations')."; //$NON-NLS-1$
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public ToolAnnotations getAnnotations()
    {
        // readOnlyHint is FALSE and that is not a hedge: the call changes EDT's own state by
        // taking the single comparison slot and creating the comparison's temporary workspace.
        // Nothing in the caller's project is touched, hence destructiveHint FALSE.
        return new ToolAnnotations(null, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE,
            Boolean.FALSE);
    }

    @Override
    public String getInputSchema()
    {
        // The three launch parameters are NOT in 'required', and that is the contract rather
        // than an omission: this tool answers a second call shape - releaseComparisonId alone -
        // which reads none of them, and a schema-validating client obeying a required list that
        // shape cannot satisfy could never make the one call that gives a finished comparison's
        // session back. The runtime demand is unchanged: a launch without them is refused by
        // JsonUtils.requireArguments with "projectName is required".
        return JsonSchemaBuilder.object()
            .stringProperty(KEY_PROJECT_NAME,
                "Open EDT project whose working tree is the main side. Required unless " //$NON-NLS-1$
                    + "releaseComparisonId is given.") //$NON-NLS-1$
            .stringProperty(KEY_OTHER_REVISION,
                "Git revision compared against, e.g. a branch, tag or commit id. Required " //$NON-NLS-1$
                    + "unless releaseComparisonId is given.") //$NON-NLS-1$
            .stringProperty(KEY_ANCESTOR_REVISION,
                "Git revision used as the common ancestor of the other two sides. Required " //$NON-NLS-1$
                    + "unless releaseComparisonId is given.") //$NON-NLS-1$
            .stringArrayProperty(KEY_SCOPE,
                "Qualified names to compare, e.g. Catalog.Products. Omit for everything.") //$NON-NLS-1$
            .stringProperty(KEY_MERGE_RULES_FILE,
                AllowedRoots.describe("Merge-rules file to apply to the comparison before it starts")) //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "Seconds this start call may wait before returning its job snapshot; " //$NON-NLS-1$
                    + "defaults to " + DEFAULT_WAIT_SECONDS + ", accepts 0 to " //$NON-NLS-1$ //$NON-NLS-2$
                    + MAX_WAIT_SECONDS + ".", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$
            .integerProperty(KEY_LIMIT,
                "Largest number of top objects listed in the report; counts stay whole.") //$NON-NLS-1$
            .booleanProperty(KEY_CHANGED_ONLY,
                "List only top objects that differ. Defaults to true.") //$NON-NLS-1$
            .stringProperty(KEY_RELEASE_COMPARISON_ID,
                "Close a finished comparison and free EDT's single slot instead of " //$NON-NLS-1$
                    + "starting one. Pass the comparisonId from its report; projectName, " //$NON-NLS-1$
                    + "otherRevision and ancestorRevision are neither required nor read in " //$NON-NLS-1$
                    + "this form.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // Answers name a location by its Allowed root, never by the folder.
        return LocationScrubber.scrubAnswer(executeInRoots(params));
    }

    private String executeInRoots(Map<String, String> params)
    {
        // Answered FIRST, before any launch argument is demanded: this form starts nothing,
        // and a caller whose only business is giving EDT's comparison slot back should not
        // have to invent a project and two revisions to do it.
        //
        // WHICH FORM WAS ASKED FOR is read from the KEY's presence, not from its value. Deciding it
        // by the trimmed value folded a blank id into an omission, and an omission is the OTHER call
        // shape: a caller who sent a variable that resolved to empty had their release read as a
        // launch, sailed past the mixed-intent refusal below, and took EDT's single slot with a
        // comparison they never asked to start - the exact opposite of the request.
        //
        // "Presence" is presence in THIS map, which is not raw presence in the caller's JSON, and
        // the difference is deliberate rather than overlooked. ToolInvocation.extractToolParams
        // builds the map by skipping every argument whose JSON value is null, so
        // 'releaseComparisonId: null' arrives as no key at all and is read here as an omission - it
        // starts a comparison. That is the reading this tool wants: an explicit null for an optional
        // argument is conventionally its absence, and the schema types this parameter as a string,
        // so null is not a value it accepts in the first place - refusing such a call would refuse
        // one that every schema-conforming client is entitled to make. Making it distinguishable
        // would mean changing how arguments reach EVERY tool, to separate two shapes that mean the
        // same thing. The blank STRING below is the case actually worth catching, because it is the
        // one a caller can send while believing they sent an id.
        boolean releaseAsked = params != null && params.containsKey(KEY_RELEASE_COMPARISON_ID);
        String releaseId =
            trimToNull(JsonUtils.extractStringArgument(params, KEY_RELEASE_COMPARISON_ID));
        if (releaseAsked && releaseId == null)
        {
            return ToolResult
                .error("Nothing was released and nothing was started: '" //$NON-NLS-1$
                    + KEY_RELEASE_COMPARISON_ID + "' was sent blank, and a blank id names no " //$NON-NLS-1$
                    + "comparison. Pass the comparisonId printed in the comparison's own report, " //$NON-NLS-1$
                    + "or omit the parameter entirely to start a comparison instead.") //$NON-NLS-1$
                .toJson();
        }
        if (releaseId != null)
        {
            // ...but a call that carries BOTH intents is refused rather than half-served. Answering
            // the release and dropping the launch would report a freed slot and leave the caller to
            // discover on their own that nothing was started. The sibling tools of this change
            // already refuse the same shape: get_comparison_node will not guess between objectFqn
            // and nodeId, and merge_rules refuses write-only parameters in read mode.
            String conflicting = namedArgumentsPresent(params, KEY_PROJECT_NAME, KEY_OTHER_REVISION,
                KEY_ANCESTOR_REVISION, KEY_SCOPE, KEY_MERGE_RULES_FILE, KEY_CHANGED_ONLY);
            if (conflicting != null)
            {
                return ToolResult
                    .error("Nothing was released and nothing was started: this call carries both " //$NON-NLS-1$
                        + "'" + KEY_RELEASE_COMPARISON_ID + "' and launch parameters (" + conflicting //$NON-NLS-1$ //$NON-NLS-2$
                        + "), and the tool will not guess which one you meant. Send them as two " //$NON-NLS-1$
                        + "calls: release the finished comparison first, then start the new one.") //$NON-NLS-1$
                    .toJson();
            }
            return release(releaseId);
        }

        return launch(params);
    }

    private String launch(Map<String, String> params)
    {
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS,
                params != null ? params.get(KEY_WAIT_SECONDS) : null, DEFAULT_WAIT_SECONDS,
                MAX_WAIT_SECONDS);
        }

        String missing = JsonUtils.requireArguments(params, KEY_PROJECT_NAME, KEY_OTHER_REVISION,
            KEY_ANCESTOR_REVISION);
        if (missing != null)
        {
            return missing;
        }

        String projectName = trimToNull(JsonUtils.extractStringArgument(params, KEY_PROJECT_NAME));
        String otherRevision =
            trimToNull(JsonUtils.extractStringArgument(params, KEY_OTHER_REVISION));
        String ancestorRevision =
            trimToNull(JsonUtils.extractStringArgument(params, KEY_ANCESTOR_REVISION));
        if (projectName == null || otherRevision == null || ancestorRevision == null)
        {
            return ToolResult.error(
                "projectName, otherRevision and ancestorRevision must all be non-blank. Use " //$NON-NLS-1$
                    + "list_projects for the project and list_git_branches for the revisions.") //$NON-NLS-1$
                .toJson();
        }

        return configure(params, projectName, otherRevision, ancestorRevision, waitSeconds.intValue());
    }

    private String configure(Map<String, String> params, String projectName,
        String otherRevision, String ancestorRevision, int waitSeconds)
    {
        // Presence, then value - the same order, and for the same reason, as the release form
        // above: a blank scope is not the omitted scope it renders as. See validateScopeArgument.
        String scopeError = validateScopeArgument(params != null && params.containsKey(KEY_SCOPE),
            params == null ? null : params.get(KEY_SCOPE));
        if (scopeError != null)
        {
            return scopeError;
        }
        // Presence, then value, a third time - and for the third parameter the same trap is set
        // the same way. trimToNull folds a blank into an omission, and the omission is the OTHER
        // call: "compare without pre-set rules". A caller whose variable resolved to empty got a
        // comparison with none of their decisions applied, took EDT's single slot for it, and was
        // told nothing. Asked BEFORE validateMergeRulesFile and before the precheck, so a blank
        // costs neither a filesystem question nor the slot.
        boolean rulesSupplied = params != null && params.containsKey(KEY_MERGE_RULES_FILE);
        List<String> scope = JsonArrayArguments.extractArrayArgument(params, KEY_SCOPE);
        String mergeRulesFile =
            trimToNull(JsonUtils.extractStringArgument(params, KEY_MERGE_RULES_FILE));
        if (rulesSupplied && mergeRulesFile == null)
        {
            return ToolResult.error("Nothing was started: '" + KEY_MERGE_RULES_FILE //$NON-NLS-1$
                + "' was sent blank, and a blank path names no file. Pass the '<root>/<path>' of a " //$NON-NLS-1$
                + "merge-rules file to apply its decisions before the comparison starts, or omit " //$NON-NLS-1$
                + "the parameter entirely to compare without pre-set rules.").toJson(); //$NON-NLS-1$
        }
        String rulesError = validateMergeRulesFile(mergeRulesFile);
        if (rulesError != null)
        {
            return rulesError;
        }
        int limit = JsonUtils.extractIntArgument(params, KEY_LIMIT,
            ComparisonTreeReport.DEFAULT_LIMIT);
        boolean changedOnly = JsonUtils.extractBooleanArgument(params, KEY_CHANGED_ONLY, true);

        String rulesLocation = ComparisonArguments.mergeRulesLocation(mergeRulesFile);
        LaunchRequest request = new LaunchRequest(projectName, otherRevision, ancestorRevision,
            scope, rulesLocation, limit, changedOnly);
        // Answered here rather than inside the job: a caller who mistyped a project name gets
        // the same structured "project not found" every other tool gives, instead of a job
        // that took EDT's single comparison slot only to fail on it.
        String precheck = backend.precheck(request);
        if (precheck != null)
        {
            return ToolResult.error(precheck).toJson();
        }

        String liveComparison = backend.activeComparisonId();
        if (liveComparison != null)
        {
            return ComparisonFailures.alreadyRunning(liveComparison).toJson();
        }
        return job.start(request, waitSeconds);
    }

    /**
     * Closes a comparison the caller has finished reading, giving EDT's single slot back.
     * <p>
     * This entry point exists because {@code cancel_job} cannot do it. A comparison that
     * FINISHED has published its result, so its background job is terminal, and the registry
     * answers a terminal job with ALREADY_TERMINAL without ever invoking the owning tool's
     * cancellation handler. With no reachable release, the first successful comparison would
     * hold the slot - and its virtual project and private BM store - until the idle TTL
     * expired, or until EDT was restarted.
     *
     * @param comparisonId the comparison to close
     * @return the caller-facing text, or a structured error when nothing answers to that id
     */
    private String release(String comparisonId)
    {
        SlotHandback handback = backend.handBack(comparisonId, Ending.CLOSED);
        if (!handback.wasRegistered())
        {
            // Refused rather than reported as a release: "there was nothing to release" and
            // "the comparison you named is closed" are different facts, and a caller acting
            // on the second would believe a slot was freed that somebody else still holds.
            return ComparisonFailures.unknownComparison(comparisonId,
                backend.liveComparisonIds(), backend.edtHasActiveComparison()).toJson();
        }
        if (!handback.slotIsFree())
        {
            // The hand-back did not complete, or could not be attempted. Only what happened is
            // claimed - and the sentence is the hand-back's own, not a second wording of it. This
            // branch is where "the slot is free again" used to be printed over a stop that never
            // occurred, which is the one sentence a caller ACTS on.
            return "**Not released:** " + handback.sentence() //$NON-NLS-1$
                + " Comparison `" + comparisonId + "` is still registered here, so its nodeIds " //$NON-NLS-1$ //$NON-NLS-2$
                + "still resolve and this call can be repeated."; //$NON-NLS-1$
        }
        return "**Released:** " + handback.sentence() + " Its nodeIds no longer resolve; start a " //$NON-NLS-1$ //$NON-NLS-2$
            + "new comparison with " + NAME + " when you need one."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** One validated comparison request. */
    static final class LaunchRequest
    {
        private final String projectName;
        private final String otherRevision;
        private final String ancestorRevision;
        private final List<String> scope;
        private final String mergeRulesFile;
        private final int limit;
        private final boolean changedOnly;

        /**
         * The commit the other side actually resolved to, recorded by the launch.
         * <p>
         * Volatile because it is written on the worker that starts the comparison and read on
         * whichever thread renders the report; the two are the same worker today, and a field
         * whose safety depends on that staying true is a field that breaks silently when it stops.
         */
        private volatile String resolvedOtherCommitId;

        /** The commit the common-ancestor side actually resolved to. See above. */
        private volatile String resolvedAncestorCommitId;

        /**
         * @param projectName the project whose working tree is the main side
         * @param otherRevision the revision compared against
         * @param ancestorRevision the revision used as the common ancestor
         * @param scope qualified names to compare; empty means the whole configuration
         * @param mergeRulesFile a merge-rules file to apply first, or {@code null}
         * @param limit largest number of rows in the report
         * @param changedOnly whether identical top objects are left out
         */
        LaunchRequest(String projectName, String otherRevision, String ancestorRevision,
            List<String> scope, String mergeRulesFile, int limit, boolean changedOnly)
        {
            this.projectName = projectName;
            this.otherRevision = otherRevision;
            this.ancestorRevision = ancestorRevision;
            this.scope = Collections.unmodifiableList(
                scope == null ? new ArrayList<>() : new ArrayList<>(scope));
            this.mergeRulesFile = mergeRulesFile;
            this.limit = limit;
            this.changedOnly = changedOnly;
        }

        /** @return the project whose working tree is the main side */
        String getProjectName()
        {
            return projectName;
        }

        /** @return the revision compared against, exactly as the caller wrote it */
        String getOtherRevision()
        {
            return otherRevision;
        }

        /** @return the revision used as the common ancestor, exactly as the caller wrote it */
        String getAncestorRevision()
        {
            return ancestorRevision;
        }

        /**
         * Records what the two revision expressions resolved to, so the report can name it.
         *
         * @param otherCommitId the full commit id of the other side, or {@code null} when none
         *            was resolved
         * @param ancestorCommitId the full commit id of the common-ancestor side, or {@code null}
         */
        void recordResolvedRevisions(String otherCommitId, String ancestorCommitId)
        {
            this.resolvedOtherCommitId = otherCommitId;
            this.resolvedAncestorCommitId = ancestorCommitId;
        }

        /** @return the other side as the report must name it - see {@link ComparisonReport#revisionLabel} */
        String otherRevisionLabel()
        {
            return revisionLabel(otherRevision, resolvedOtherCommitId);
        }

        /** @return the common-ancestor side as the report must name it */
        String ancestorRevisionLabel()
        {
            return revisionLabel(ancestorRevision, resolvedAncestorCommitId);
        }

        /** @return qualified names to compare; empty means the whole configuration */
        List<String> getScope()
        {
            return scope;
        }

        /** @return a merge-rules file to apply first, or {@code null} */
        String getMergeRulesFile()
        {
            return mergeRulesFile;
        }

        /** @return largest number of rows in the report */
        int getLimit()
        {
            return limit;
        }

        /** @return whether identical top objects are left out */
        boolean isChangedOnly()
        {
            return changedOnly;
        }
    }

    /** One poll tick's answer: what the comparison is doing, and why it stopped. */
    static final class Progress
    {
        private final State state;
        private final String detail;

        private Progress(State state, String detail)
        {
            this.state = state;
            this.detail = detail;
        }

        /**
         * What a comparison can be doing. There is no FAILED status in the platform enum, and
         * three of these are not statuses at all: STARTING is the window before EDT has listed
         * the handle, UNKNOWN is a tick on which EDT reported nothing, and GONE is the session
         * no longer being registered here.
         */
        private enum State
        {
            /** EDT has accepted the batch but has not listed the handle yet. */
            STARTING,
            RUNNING,
            UNKNOWN,
            /**
             * The session is no longer registered, so nothing further can be read about the
             * comparison. Kept apart from {@link #CANCELLED}, which is EDT saying the comparison
             * was cancelled: a disappearance has several causes, and reporting it as EDT's own
             * cancellation attributes to the platform a verdict it never gave.
             */
            GONE,
            FINISHED,
            CANCELLED,
            FAILED
        }

        /**
         * @param detail the platform's own status text
         * @return a still-running answer
         */
        static Progress running(String detail)
        {
            return new Progress(State.RUNNING, detail);
        }

        /**
         * EDT accepted the batch and has not listed the handle yet, so it answers no status. Kept
         * apart from {@link #unknown} because it is a KNOWN state of a healthy launch rather than
         * a failure to read one, and the poll loop budgets the two differently.
         *
         * @param detail what WAS observed
         * @return an answer that says the launch has not surfaced yet
         */
        static Progress starting(String detail)
        {
            return new Progress(State.STARTING, detail);
        }

        /**
         * The session is no longer registered here, so nothing further can be read.
         *
         * @param detail what WAS observed, never a status literal
         * @return an answer that reports the disappearance as itself
         */
        static Progress gone(String detail)
        {
            return new Progress(State.GONE, detail);
        }

        /**
         * The tick answered nothing: the status read failed, or EDT no longer knows the handle.
         * Kept apart from {@link #running} and from {@link #failed} alike — it is neither a
         * reason to keep quoting a status nor, on its own, a reason to end the comparison.
         *
         * @param detail what WAS observed, never a status literal
         * @return an answer that carries an absence honestly
         */
        static Progress unknown(String detail)
        {
            return new Progress(State.UNKNOWN, detail);
        }

        /**
         * @param detail the platform's own status text
         * @return a finished answer
         */
        static Progress finished(String detail)
        {
            return new Progress(State.FINISHED, detail);
        }

        /**
         * @param detail why it stopped
         * @return a cancelled answer
         */
        static Progress cancelled(String detail)
        {
            return new Progress(State.CANCELLED, detail);
        }

        /**
         * @param detail the platform failure text
         * @return a failed answer, which the status enum alone can never express
         */
        static Progress failed(String detail)
        {
            return new Progress(State.FAILED, detail);
        }

        /** @return {@code true} when the comparison finished successfully */
        boolean isFinished()
        {
            return state == State.FINISHED;
        }

        /** @return {@code true} when EDT reported no status at all on this tick */
        boolean isUnknown()
        {
            return state == State.UNKNOWN;
        }

        /** @return {@code true} when EDT has not started the accepted comparison yet */
        boolean isStarting()
        {
            return state == State.STARTING;
        }

        /** @return {@code true} when the session is no longer registered here */
        boolean isGone()
        {
            return state == State.GONE;
        }

        /** @return {@code true} when the comparison was cancelled */
        boolean isCancelled()
        {
            return state == State.CANCELLED;
        }

        /** @return {@code true} when the batch carries a failure cause */
        boolean isFailed()
        {
            return state == State.FAILED;
        }

        /** @return the platform's own text for this tick */
        String getDetail()
        {
            return detail == null ? "no detail reported" : detail; //$NON-NLS-1$
        }
    }

    /** A comparison that could not be started, or that the platform failed. */
    static final class ComparisonException extends Exception
    {
        private static final long serialVersionUID = 1L;

        /**
         * @param message an actionable message; it becomes the job's error text verbatim
         */
        ComparisonException(String message)
        {
            super(message);
        }

        /**
         * @param message an actionable message; it becomes the job's error text verbatim
         * @param cause the platform failure
         */
        ComparisonException(String message, Throwable cause)
        {
            super(message, cause);
        }
    }

    /**
     * The slice of the comparison facade this tool uses.
     * <p>
     * A seam, not a second layer: the production implementation below is the only code in
     * this file that touches {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine}, and it exists so the tool's contract
     * (validation, refusal, job lifecycle, honest reporting) is testable with no EDT at all.
     * Nothing here hands a caller a comparison manager or a live session.
     */
    interface Backend
    {
        /**
         * Checks what can be checked without starting anything.
         *
         * @param request the validated request
         * @return an actionable message, or {@code null} when the request can be launched
         */
        String precheck(LaunchRequest request);

        /**
         * The comparison holding EDT's single slot, after reclaiming everything that expired.
         * <p>
         * Reclaiming is part of the question and not a chore beside it: this answer decides
         * whether a launch is refused, so a session nobody has touched past its TTL must be given
         * back before it is allowed to say "no".
         *
         * <p>
         * "Holding the slot" is OPEN, not RUNNING: a comparison that finished still owns its
         * virtual project and its private BM store until something releases it, and the ids in
         * the report the caller is reading resolve against it. See
         * {@link EngineBackend#resolveActiveComparisonId(String, boolean)}.
         *
         * @return the live comparison's id, {@code ""} when the slot is taken by a comparison this
         *     server cannot name, or {@code null} when nothing holds it
         */
        String activeComparisonId();

        /**
         * Claims EDT's single comparison slot for this launch, in ONE indivisible step.
         * <p>
         * Distinct from {@link #activeComparisonId()} because a reading is not a reservation: the
         * whole preparation of a launch runs between the two, and two launches that both read
         * "free" both used to prepare and both used to register. See
         * {@code ComparisonSessionRegistry.claimSlot}.
         *
         * @param request the validated request
         * @return a granted claim carrying the id to start under, or a refused one carrying the
         *     owner's own sentence about what holds the slot
         */
        SlotClaim claimSlot(LaunchRequest request);

        /**
         * Everything one launch needs to reach EDT, worked out without reaching it.
         *
         * <h2>Why a launch is TWO calls and not one</h2>
         * They used to be one, and the whole of it ran after the job had committed - the step
         * that tells {@code BackgroundJobs} to stop enforcing this job's deadline, because the
         * work is past the point where a retryable timeout could be published over it. But most
         * of a launch is not past that point at all: two git revision resolutions, a project
         * lookup, an optional merge-rules file. Those are reads of a filesystem that can stall,
         * and with the deadline already stood down a stalled one held a shared worker and this
         * server's single comparison slot with NO bound of any kind, while the tool advertised a
         * two-hour budget.
         * <p>
         * Splitting them puts the commit where the irreversibility actually starts. Preparation
         * is abandonable by construction: it hands nothing to the platform, so the deadline may
         * interrupt it and the claim is simply withdrawn.
         *
         * @param request the validated request
         * @param claim this launch's granted claim; the started comparison keeps its id
         * @return the batch and everything it will be started with
         * @throws ComparisonException when the launch cannot be prepared at all
         */
        Prepared prepare(LaunchRequest request, SlotClaim claim) throws ComparisonException;

        /**
         * One prepared launch, and the ONE irreversible step left in it.
         * <p>
         * The type exists so that ordering cannot be got wrong by editing: {@link #start()} is
         * reachable only through a value {@link Backend#prepare} produced, so no caller can hand
         * a batch to EDT without having prepared it first, and none can prepare under the commit
         * by accident either.
         */
        interface Prepared
        {
            /**
             * Hands the batch to EDT. From the moment this returns the platform owns the
             * comparison, which is why the job commits immediately before it and not sooner.
             *
             * @return this plugin's id for the started comparison
             * @throws ComparisonException when the comparison could not be started
             */
            String start() throws ComparisonException;
        }

        /**
         * Gives up a claim whose launch never reached the platform.
         * <p>
         * It touches the claim alone. A claim names no handle, so this can never drop the record
         * of a comparison that may be running - the case a hand-back keeps a record for - and once
         * the claim has been adopted it does nothing at all.
         *
         * @param claim the claim to give up
         */
        void withdrawClaim(SlotClaim claim);

        /**
         * @param comparisonId the started comparison
         * @return one tick's answer, reading the failure cause as well as the status
         */
        Progress poll(String comparisonId);

        /**
         * @param comparisonId the finished comparison
         * @param request the request, for the page size and the filter
         * @return the rendered Markdown report
         * @throws ComparisonException when the tree could not be read
         */
        String report(String comparisonId, LaunchRequest request) throws ComparisonException;

        /**
         * Ends the comparison, gives EDT's single slot back, and says what that achieved.
         *
         * <h2>One method where there were two</h2>
         * This used to be a {@code cancel} for a running comparison and a {@code release} for one
         * that had ended, and every caller picked between them from what it believed the state
         * to be. The two were the same operation - EDT's own {@code cancel} and {@code stop}
         * differ only in what they record, see {@link SlotHandback.Ending} - and picking wrongly
         * was invisible, because both answered "done". Now the platform's answer decides what
         * happened and the caller decides only what to call it.
         *
         * <h2>Why it answers a value and not nothing</h2>
         * Every caller publishes a sentence about EDT's single slot, and three of the five things
         * this can observe are not a freed slot at all: the service can be unregistered at that
         * moment, the hand-back can fail, and the id can name nothing. A {@code void} answer left
         * those indistinguishable from a stop, and the tool reported stops that had not happened.
         * The answer carries its own sentence so no caller has to word one.
         *
         * @param comparisonId the started comparison
         * @param ending why the comparison is ending; it selects EDT's verb and nothing else
         * @return what was observed; never {@code null}
         */
        SlotHandback handBack(String comparisonId, Ending ending);

        /**
         * {@link #handBack} that does not need the job: a stop EDT cannot take yet is delivered later without it.
         *
         * @param comparisonId the started comparison
         * @param ending why the comparison is ending
         * @param lastParty whether nobody can ask again after this, so a stop EDT failed to perform is kept too
         * @return what was observed now; never {@code null}
         */
        SlotHandback handBackWhenPossible(String comparisonId, Ending ending, boolean lastParty);

        /**
         * @param comparisonId the comparison
         * @return {@code true} while EDT is still starting it, so a hand-back would be withheld
         */
        boolean isStarting(String comparisonId);

        /** @return the comparison ids a caller may still quote, oldest first */
        List<String> liveComparisonIds();

        /**
         * Whether EDT itself reports something in its single comparison slot.
         * <p>
         * Asked only to keep a refusal honest: an empty local registry proves nothing about a
         * comparison launched from the workbench, which is never registered here.
         *
         * @return EDT's answer, or {@link PlatformAnswer#unavailable()} when the comparison
         *         service could not be asked - a third case, and not a "no"
         */
        PlatformAnswer<Boolean> edtHasActiveComparison();
    }
}
