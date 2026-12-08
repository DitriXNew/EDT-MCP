/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.tools.base.WriteExportBarrier;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.FormHandlerHints;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers;
import com.ditrix.edt.mcp.server.utils.ProjectMarkerDiff;
import com.ditrix.edt.mcp.server.utils.RenamedModulePaths;
import com.ditrix.edt.mcp.server.preferences.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.rename.DisableRequest;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService;
import com.ditrix.edt.mcp.server.tools.rename.RenameProgress;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.Runnables;
import com.ditrix.edt.mcp.server.utils.SharedRelease;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.google.gson.JsonParser;

/**
 * Tool to rename a metadata object, one of its members, or a managed-form element, with
 * full refactoring support.
 *
 * Two-phase workflow:
 * 1. Preview mode (confirm=false, default): Returns list of affected refactoring items and problems.
 * 2. Execute mode (confirm=true): Performs the rename with all cascading code updates.
 * <p>
 * A form-element FQN ({@code Type.Object.Form.FormName.<Kind>.Name}, or its
 * {@code CommonForm.FormName.<Kind>.Name} variant) is dispatched to its own branch in the
 * service and renamed through EDT's own form refactoring; every other FQN takes the mdclass
 * path. Both branches produce the same preview / apply contract, so nothing in this adapter
 * distinguishes them - see {@link MetadataRenameService} for what each cascade covers and
 * which form shapes it refuses.
 * <p>
 * Thin adapter: parameter parsing, the required-argument guards, the thread boundary and the
 * deadline that keeps a wedged cascade from holding the MCP call open forever live here; all domain
 * logic lives in {@link MetadataRenameService}. The thread boundary follows EDT's own rename (issue
 * #975): a preview is computed on a background job thread, as EDT's rename computes its refactoring
 * on a forked worker, so EDT's UI thread stays free and the deadline can cancel the passes that poll
 * their monitor; a confirm still applies on the UI thread, where EDT's wizard performs it.
 */
public class RenameMetadataObjectTool implements IMcpTool
{
    /**
     * How long the pre-flight waits for the derived-data pipeline to drain before refusing.
     * <p>
     * Sized against what the alternative costs: entering the cascade with the pipeline still busy
     * makes EDT wait for it from INSIDE its own batch session, which took 301 SECONDS on CI. Waiting
     * here is the same wall-clock in the worst case, but it is OUR wait - bounded, logged, and
     * ending in an actionable error instead of a silent block on the wire.
     */
    private static final long SETTLE_TIMEOUT_MS = MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS;

    public static final String NAME = "rename_metadata_object"; //$NON-NLS-1$

    /** Input param: FQN of the metadata object to rename. */
    private static final String KEY_OBJECT_FQN = "objectFqn"; //$NON-NLS-1$

    /** Input param: new programmatic Name for the object. */
    private static final String KEY_NEW_NAME = "newName"; //$NON-NLS-1$
    private static final String KEY_AWAIT_MARKERS = "awaitMarkers"; //$NON-NLS-1$

    /** Input key: bound on the cascade itself, in seconds. */
    static final String KEY_TIMEOUT = "timeout"; //$NON-NLS-1$

    /**
     * Default bound on the cascade, excluding the separate consent allowance.
     * <p>
     * Sized ABOVE the worst LEGITIMATE case rather than above the healthy one, because a bound that
     * expires on a rename which would have succeeded is the dangerous direction: the work is not
     * stopped by the deadline, so we would report failure and the rename would land anyway. The
     * measured pathological-but-completing case is #320's 301 SECONDS - EDT waiting out its own
     * five-minute derived-data timeout from inside the refactoring's batch session - against 6-8
     * seconds for a healthy rename in the same run. The shared budget clears that case while
     * reserving preflight, consent and transport margins, so a wedged rename answers the client.
     */
    static final int DEFAULT_RENAME_TIMEOUT_SECONDS = MetadataCascadeBudget.DEFAULT_RENAME_TIMEOUT_SECONDS;

    /**
     * Smallest accepted cascade bound, in seconds. Deliberately far above {@code clean_project}'s
     * 10s floor: a value that cuts a healthy cascade off mid-flight would MANUFACTURE the
     * half-renamed configuration this bound exists to report on.
     */
    private static final int MIN_RENAME_TIMEOUT_SECONDS = 60;

    /** Largest accepted cascade bound, in seconds. */
    private static final int MAX_RENAME_TIMEOUT_SECONDS = MetadataCascadeBudget.MAX_TIMEOUT_SECONDS;

    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$
    private static final String KEY_TEXT_OCCURRENCES = "textOccurrences"; //$NON-NLS-1$
    /**
     * Default preview wait: the transport-safe maximum the other job tools use. A preview that
     * finishes within it is answered inline exactly as before the job path existed, so existing
     * callers that read the preview from the answer keep working on a slow machine.
     */
    private static final int DEFAULT_WAIT_SECONDS = 45;
    private static final int MAX_WAIT_SECONDS = MetadataCascadeBudget.RENAME_PREVIEW_WAIT_SECONDS;
    /** Rename previews running at once; counted among rename previews only, not other tools' jobs. */
    private static final int MAX_RUNNING_PREVIEWS = 2;
    /**
     * Slack between the preview's own stage bounds and the registry deadline, so the stage-named
     * timeout error is what a caller sees, never the registry's generic budget text.
     */
    static final long PREVIEW_JOB_MARGIN_MS = 30_000L;
    /** Smallest bound handed to the bounded preview work when the settle used up the budget. */
    private static final long MIN_PREVIEW_RENAME_BOUND_MS = 1_000L;
    private static final Object PREVIEW_JOBS_LOCK = new Object();
    private static final Map<String, PreviewSubmission> SUBMISSION_JOBS = new ConcurrentHashMap<>();

    private final BackgroundJobs jobs;

    /** The platform calls of the marker report that follows a confirm. */
    private final ModuleMarkers.Environment markerEnvironment;

    /** Names the handlers of a renamed form element that still carry the old name; empty for none. */
    private final HandlerNote handlerNote;

    /** Seam for the "Handlers named after the old name" section. */
    @FunctionalInterface
    interface HandlerNote
    {
        String of(String projectName, String objectFqn, String newName);
    }

    /**
     * One rename preview's place among the {@value #MAX_RUNNING_PREVIEWS}, and its attach entry.
     * <p>
     * The place is held until BOTH the registry job has left RUNNING and every hand-off of the
     * preview work it started has actually ended. A timeout or a {@code cancel_job} cancels the
     * work's monitor, and our own passes stop at their next check, but EDT's own refactoring pass
     * takes no monitor and runs to its end; freeing the place together with the FAILED job would
     * let retries stack new previews on top of a pass EDT is still running, so the place comes back
     * when that pass returns. There is no time cap on that hold: a pass that never ends means EDT
     * is wedged, and a new preview would only queue behind it, so refusing it until EDT is
     * restarted is the honest answer. Options are retained so
     * attaching cannot silently return another requested plan or slice; the target (the key
     * without the timeout) is retained so such a still-building preview refuses a new preview of
     * the same rename whatever its timeout.
     */
    static final class PreviewSubmission
    {
        private final BackgroundJobs owner;
        private final String target;
        private final boolean excludeText;
        private final int maxResults;
        private String jobId; // guarded by PREVIEW_JOBS_LOCK; set right after the job is admitted
        private int handOffsInFlight; // guarded by this
        private boolean released; // guarded by this

        PreviewSubmission(BackgroundJobs owner, String target, boolean excludeText, int maxResults)
        {
            this.owner = owner;
            this.target = target;
            this.excludeText = excludeText;
            this.maxResults = maxResults;
        }

        /**
         * Starts a hand-off only while the job is still RUNNING in its registry, and commits the
         * job in the same step. The released flag alone is not enough: the registry deadline or
         * {@link BackgroundJobs#close()} can end the job while nobody calls
         * {@link #releaseIfIdle()}, and a hand-off begun then would build a preview after its
         * FAILED outcome was already published. The status is read under
         * {@link #PREVIEW_JOBS_LOCK} and this submission's monitor - the locks the release takes,
         * in the same order - so the check and the count are one step against the release, and
         * {@link #jobId} (set under that lock right after admission) is visible.
         * <p>
         * A preview mutates nothing and its work polls a monitor, so the job never takes the
         * registry's commit handshake: a {@code cancel_job} stays a real stop for the whole run -
         * before this point it keeps the work from starting, after it it cancels the work's
         * monitor (issue #975). A cancellation that already won is checked here without
         * committing, so a cancelled job never starts the work.
         *
         * @param progress the job's reporter, asked whether a cancellation already won
         * @return {@code false} when the job already left RUNNING, the place was given back, or a
         *     cancellation was accepted, so no hand-off may start
         */
        boolean beginHandOff(BackgroundJobs.ProgressReporter progress)
        {
            synchronized (PREVIEW_JOBS_LOCK)
            {
                synchronized (this)
                {
                    if (released || !jobRunning() || progress.isCancellationRequested())
                    {
                        return false;
                    }
                    handOffsInFlight++;
                    return true;
                }
            }
        }

        /** Called exactly once per begun hand-off, when its work has actually ended. */
        synchronized void endHandOff()
        {
            handOffsInFlight--;
        }

        /** Gives the place back once the job is no longer running and no hand-off is in flight. */
        synchronized boolean releaseIfIdle()
        {
            if (!released && !jobRunning() && handOffsInFlight == 0)
            {
                released = true;
            }
            return released;
        }

        /** @return whether the job already ended but a hand-off it started is still running */
        synchronized boolean isOrphaned()
        {
            return !released && handOffsInFlight > 0 && !jobRunning();
        }

        private boolean jobRunning()
        {
            JobSnapshot job = jobId == null ? null : owner.get(jobId);
            return job != null && job.getStatus() == BackgroundJobs.Status.RUNNING;
        }
    }

    /** Derived-data settle seam, used inside a preview job and synchronously for confirm. */
    @FunctionalInterface
    interface CascadeSettler
    {
        String settle(String projectName, long timeoutMs);
    }

    /** Bounded wait for the workspace build; the seam {@link #indexedThenSettled} composes. */
    @FunctionalInterface
    interface BuildWaiter
    {
        BuildUtils.BuildWait await(long timeoutMs);
    }

    private final CascadeSettler cascadeSettler;

    /** Production instance: settle through the live EDT-backed project-state checker. */
    public RenameMetadataObjectTool()
    {
        this(productionSettler());
    }

    /**
     * The settle the production tool runs before every preview and confirm: the workspace build
     * first, then the derived-data and BM-model settle. Package-visible so a test can prove the
     * production wiring waits for a pending build.
     */
    static CascadeSettler productionSettler()
    {
        return lifecycleFirst(projectName -> ProjectLifecycle.writeRefusalOrNull(projectName, NAME),
            indexedThenSettled(BuildUtils::awaitWorkspaceBuild,
                (projectName, timeoutMs) -> ProjectStateChecker.settleBeforeCascadeOrError(projectName,
                    timeoutMs, NAME, "Nothing was renamed."))); //$NON-NLS-1$
    }

    /**
     * Puts the lifecycle pre-gate (#1106) in front of a settle: a project EDT is known to be restarting or
     * starting is refused at once, without the build wait and the cascade settle that would otherwise spend
     * the whole pre-flight budget on it.
     *
     * @param lifecycle the refusal for a project, or {@code null} to go on
     * @param next the settle to run otherwise
     * @return the composed settler
     */
    static CascadeSettler lifecycleFirst(java.util.function.Function<String, String> lifecycle, CascadeSettler next)
    {
        return (projectName, timeoutMs) -> {
            String refusal = lifecycle.apply(projectName);
            return refusal != null ? refusal : next.settle(projectName, timeoutMs);
        };
    }

    /**
     * Composes the pre-flight of a rename (#935): wait for the workspace build, then run
     * {@code cascade} with what is left of the SAME budget.
     * <p>
     * The build comes first because it is what makes a just-written module visible to the rename at
     * all: {@code write_module_source} answers once the file is written, the workspace build that
     * indexes it starts up to a second later, and the reference finder of EDT's rename reads that
     * index. Without this wait a rename issued right after the write collected its change points
     * from the index of the OLD module text and answered {@code executed} with the new reference
     * still naming the old element. The derived-data settle cannot see that window: the pipeline is
     * idle until the build has run, so it is asked only afterwards. A build that is still pending,
     * cannot start, or ended canceled or failed refuses the rename - running it could leave
     * references behind.
     *
     * @param build the bounded build wait
     * @param cascade the derived-data / BM-model settle run after it
     * @return the composed settler
     */
    static CascadeSettler indexedThenSettled(BuildWaiter build, CascadeSettler cascade)
    {
        return (projectName, timeoutMs) -> {
            long start = System.nanoTime();
            BuildUtils.BuildWait outcome = build.await(timeoutMs);
            if (outcome != BuildUtils.BuildWait.DRAINED)
            {
                return buildRefusal(outcome, timeoutMs);
            }
            long spent = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            return cascade.settle(projectName, Math.max(0L, timeoutMs - spent));
        };
    }

    /** The retryable refusal for a workspace build that did not leave the BSL index current. */
    static String buildRefusal(BuildUtils.BuildWait outcome, long timeoutMs)
    {
        String why;
        String advice = "Please wait and retry."; //$NON-NLS-1$
        switch (outcome)
        {
        case SUSPENDED:
            why = "is pending, but EDT's job manager is suspended (EDT is still starting), so it " //$NON-NLS-1$
                + "cannot run"; //$NON-NLS-1$
            break;
        case FAILED:
            why = "ended canceled or with an error"; //$NON-NLS-1$
            advice = "Build the project (Project > Build Project, or clean_project), then retry."; //$NON-NLS-1$
            break;
        case INTERRUPTED:
            why = "could not be waited for: the call was interrupted"; //$NON-NLS-1$
            break;
        default:
            why = "did not finish within " + (timeoutMs / 1000) + "s"; //$NON-NLS-1$ //$NON-NLS-2$
            break;
        }
        return "Project is building: the workspace build that indexes the BSL modules " + why //$NON-NLS-1$
            + ", so references written since the last build (for example by write_module_source) " //$NON-NLS-1$
            + "would be missed by the rename. Nothing was renamed. " + advice; //$NON-NLS-1$
    }

    /**
     * Appends the automatic-build note to a rename's Markdown result (#935). With Eclipse's
     * "Build Automatically" off, a module write schedules no build, so the rename reads the index
     * of the user's LAST build: nothing pending can be waited for, and refusing would refuse every
     * rename of a user who builds by hand, whether or not anything changed since. EDT's own rename
     * reads the same index. The honest answer is to say so. A JSON error payload is left as it is.
     *
     * @param result the rename's result
     * @param autoBuilding whether the workspace builds automatically
     * @return the result, with the note when automatic building is off
     */
    static String withAutoBuildNote(String result, boolean autoBuilding)
    {
        if (autoBuilding || result == null || result.startsWith("{")) //$NON-NLS-1$
        {
            return result;
        }
        return result + "\n\n> **Note:** automatic building is off in this workspace, so the rename " //$NON-NLS-1$
            + "searched the BSL index of the last build. A reference written since then (for example by " //$NON-NLS-1$
            + "write_module_source) may be missing from the change points. Build the project and check " //$NON-NLS-1$
            + "the modules you changed.\n"; //$NON-NLS-1$
    }

    /** Package-visible test seam for settling before the rename work starts. */
    RenameMetadataObjectTool(CascadeSettler cascadeSettler)
    {
        this(cascadeSettler, BackgroundJobs.shared());
    }

    /** Isolated registry seam for headless job lifecycle tests. */
    RenameMetadataObjectTool(CascadeSettler cascadeSettler, BackgroundJobs jobs)
    {
        this(cascadeSettler, jobs, ModuleMarkers.PLATFORM, FormHandlerHints::forFormMember);
    }

    /** Seams for the report that follows a confirm: the marker platform and the handler note. */
    RenameMetadataObjectTool(CascadeSettler cascadeSettler, BackgroundJobs jobs,
        ModuleMarkers.Environment markerEnvironment, HandlerNote handlerNote)
    {
        this.cascadeSettler = cascadeSettler;
        this.jobs = jobs;
        this.markerEnvironment = markerEnvironment;
        this.handlerNote = handlerNote;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Rename a metadata object or member and rewrite the references EDT RESOLVES for it. " //$NON-NLS-1$
            + "CASCADES ACROSS THE WHOLE CONFIGURATION - BSL, forms, roles, subsystems - but a reference " //$NON-NLS-1$
            + "the refactoring cannot resolve (a dynamically built name) is left pointing at the old " //$NON-NLS-1$
            + "name. Two-phase: call once WITHOUT confirm to " //$NON-NLS-1$
            + "see the edit scope, then again with confirm=true to apply. A long preview continues " //$NON-NLS-1$
            + "as a background job - poll get_job_status. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('rename_metadata_object')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name.", true) //$NON-NLS-1$
            .stringProperty(KEY_OBJECT_FQN,
                "FQN of the rename target: an object ('Catalog.Products'), a member " + //$NON-NLS-1$
                "('Document.SalesOrder.Attribute.Amount', 'DataProcessor.Import.Command.Open', " + //$NON-NLS-1$
                "'Catalog.Products.Form.ItemForm'), a predefined item " + //$NON-NLS-1$
                "('Catalog.Units.Predefined.Piece'), or a managed-form element " + //$NON-NLS-1$
                "('Catalog.Products.Form.ItemForm.Field.Price', " + //$NON-NLS-1$
                "'CommonForm.Settings.Group.Main', " + //$NON-NLS-1$
                "'Catalog.Products.Form.ItemForm.Attribute.Rows.Column.Price'). Russian type " + //$NON-NLS-1$
                "and kind tokens are also accepted.", true) //$NON-NLS-1$
            .stringProperty(KEY_NEW_NAME,
                "New programmatic Name for the rename target (the object, member or " + //$NON-NLS-1$
                "form element addressed by objectFqn).", true) //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "true = apply the rename; default false = preview only.") //$NON-NLS-1$
            .booleanProperty(KEY_AWAIT_MARKERS,
                "Confirm only: wait for EDT's validation and report the markers that appeared in the " //$NON-NLS-1$
                + "project since the rename began, plus the note on handlers of a renamed form element " //$NON-NLS-1$
                + "(default true); false returns at once and skips both.") //$NON-NLS-1$
            .stringProperty("disableIndices", //$NON-NLS-1$
                "Comma-separated preview '#' indices of OPTIONAL change points to skip, e.g. '2,3,5'. " //$NON-NLS-1$
                + "Entries that cannot be an index at all - not whole numbers, or negative - are " //$NON-NLS-1$
                + "refused before anything runs; an index the current preview simply does not have " //$NON-NLS-1$
                + "is reported back as unknown instead.") //$NON-NLS-1$
            .stringProperty("expectedHash", //$NON-NLS-1$
                "Optimistic-lock token from the preview's contentHash; required when confirm=true " //$NON-NLS-1$
                + "and disableIndices is non-empty.") //$NON-NLS-1$
            .integerProperty("maxResults", //$NON-NLS-1$
                "Max change points shown in the preview (default 20; 0 = no limit).") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "Preview only: how long this call waits before returning a jobId (default " //$NON-NLS-1$
                + DEFAULT_WAIT_SECONDS + ", accepts 0.." + MAX_WAIT_SECONDS //$NON-NLS-1$
                + "; 0 returns immediately). Poll get_job_status for the preview and contentHash. " //$NON-NLS-1$
                + "Refused with confirm=true; confirm runs synchronously under timeout.") //$NON-NLS-1$
            .enumProperty(KEY_TEXT_OCCURRENCES,
                "include (default) keeps EDT's whole-word text matches enabled; exclude disables " //$NON-NLS-1$
                + "module-file text leaves in both preview and confirm. Use the same value for " //$NON-NLS-1$
                + "both calls so contentHash matches.", "include", "exclude") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .integerProperty(KEY_TIMEOUT,
                "Bounds the server-side computation, not the HTTP call (default " //$NON-NLS-1$
                + DEFAULT_RENAME_TIMEOUT_SECONDS + ", clamped to " + MIN_RENAME_TIMEOUT_SECONDS //$NON-NLS-1$
                + ".." + MAX_RENAME_TIMEOUT_SECONDS + " seconds); it cannot keep the call alive. " //$NON-NLS-1$ //$NON-NLS-2$
                + "waitSeconds bounds the preview call. A preview timeout produces a FAILED job " //$NON-NLS-1$
                + "naming the stage. Confirm stays synchronous and EDT may still finish the rename " //$NON-NLS-1$
                + "after its timeout; verify the model. The pre-flight index drain has a separate " //$NON-NLS-1$
                + "60s bound inside the preview job or before confirm; confirm reserves consent " //$NON-NLS-1$
                + "separately (prompt capped at 55s, plus its probe).") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (projectName != null && !projectName.isEmpty())
        {
            return "rename-refactoring-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "rename-refactoring.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String objectFqn = JsonUtils.extractStringArgument(params, KEY_OBJECT_FQN);
        String newName = JsonUtils.extractStringArgument(params, KEY_NEW_NAME);
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        boolean awaitMarkers = JsonUtils.extractBooleanArgument(params, KEY_AWAIT_MARKERS, true);
        String disableIndicesStr = JsonUtils.extractStringArgument(params, "disableIndices"); //$NON-NLS-1$
        String expectedHash = JsonUtils.extractStringArgument(params, "expectedHash"); //$NON-NLS-1$
        final int maxResults = Math.max(0, JsonUtils.extractIntArgument(params, "maxResults", 20)); //$NON-NLS-1$

        // Parse disable indices. An entry that is not an index is KEPT as a fact rather than thrown
        // away at the split, because the refusal below has to be able to count it: a value discarded
        // where it is parsed no longer exists to refuse over (#401).
        DisableRequest disableRequest = DisableRequest.parse(disableIndicesStr);

        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME,
            ". Usage: {projectName: 'MyProject', objectFqn: 'Catalog.Products', newName: 'Goods'}"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        err = JsonUtils.requireArgument(params, KEY_OBJECT_FQN,
            ". Examples: 'Catalog.Products', 'Document.SalesOrder.Attribute.Amount', " //$NON-NLS-1$
            + "'Catalog.Products.TabularSection.Prices', " //$NON-NLS-1$
            + "'Catalog.Products.Form.ItemForm.Field.Price'"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        err = JsonUtils.requireArgument(params, KEY_NEW_NAME,
            ". Usage: {projectName: 'MyProject', objectFqn: 'Catalog.Products', newName: 'Goods'}"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }

        String memberRefusal = ReferencedTopObjects.memberOperationRefusal(NAME, objectFqn);
        if (memberRefusal != null)
        {
            return ToolResult.error(memberRefusal).toJson();
        }

        // Whether the new name is even an identifier is decided HERE, among the other argument
        // guards - before the settle below. It costs nothing, depends on no project state, and the
        // answer cannot change by waiting; behind the settle it would either be delayed by up to a
        // minute or replaced entirely by a BUILDING refusal, sending the caller off to retry a call
        // that was malformed to begin with. The predicate is the service's, not a second copy.
        String badName = MetadataRenameService.invalidNewNameError(newName);
        if (badName != null)
        {
            return ToolResult.error(badName).toJson();
        }
        // The same holds for an address with an empty or padded segment: it can never resolve, so it is
        // refused here rather than behind the settle or in a preview job slot (the service checks too).
        String malformedAddress = MetadataRenameService.malformedAddressRefusal(MetadataTypeUtils.normalizeFqn(objectFqn));
        if (malformedAddress != null)
        {
            return ToolResult.error(malformedAddress).toJson();
        }

        // Same place and the same reason as the name check above: an entry that cannot be an index
        // under ANY tree is a defect of the REQUEST, and no amount of waiting or project state can
        // turn it into one. Refusing here keeps a configuration-wide cascade from running on a call
        // the caller demonstrably did not mean, and costs the caller only a corrected retry.
        String badIndices = disableRequest.validationError();
        if (badIndices != null)
        {
            return ToolResult.error(badIndices).toJson();
        }

        if (confirm && !disableRequest.isEmpty()
            && (expectedHash == null || expectedHash.isBlank()))
        {
            return ToolResult.error(MetadataRenameService.missingExpectedHashError()).toJson();
        }

        if (confirm && params.containsKey(KEY_WAIT_SECONDS))
        {
            return ToolResult.error("waitSeconds applies to the preview only; a confirm runs " //$NON-NLS-1$
                + "synchronously under timeout. Omit waitSeconds when confirm=true.").toJson(); //$NON-NLS-1$
        }
        Integer waitSeconds = confirm ? Integer.valueOf(0)
            : BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS,
                params.get(KEY_WAIT_SECONDS), DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String textOccurrences = params.containsKey(KEY_TEXT_OCCURRENCES)
            ? JsonUtils.extractStringArgument(params, KEY_TEXT_OCCURRENCES) : "include"; //$NON-NLS-1$
        if (!"include".equals(textOccurrences) && !"exclude".equals(textOccurrences)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error("textOccurrences must be 'include' or 'exclude' " //$NON-NLS-1$
                + "(default 'include'), but was '" + textOccurrences //$NON-NLS-1$
                + "'. Nothing was renamed.").toJson(); //$NON-NLS-1$ //$NON-NLS-1$
        }
        boolean excludeText = "exclude".equals(textOccurrences); //$NON-NLS-1$
        long timeoutMs = resolveRenameTimeoutMs(params);

        // Resolve the workbench only INSIDE the bounded action. Preview settling, the hand-off and
        // the unchanged EDT pipeline all belong to the registry worker, never the HTTP caller.
        RenameWork rename = (progress, monitor) -> new MetadataRenameService(excludeText).rename(projectName,
            objectFqn, newName, confirm, disableRequest, expectedHash, maxResults, progress, monitor);
        // #1106: the confirm's rename is dispatched to the UI thread and may wait there while a restart begins, so
        // the cheap UI-thread lifecycle re-check runs inside that body, right before the rename.
        AtomicBoolean registeredAtLateCheck = new AtomicBoolean();
        IRenameAction hosted = hostedAction(objectFqn, newName, confirm, ReadToolExecution::dispatch, !confirm ? rename
            : recheckedWork(() -> uiThreadLifecycleRefusalOrNull(projectName, registeredAtLateCheck.get()), rename));
        IRenameAction action = (progress, monitor) -> {
            String renamed = hosted.rename(progress, monitor);
            if (HostKind.current() == HostKind.HEADLESS && progress.getPhase() == RenameProgress.Phase.APPLIED)
            {
                // Native rename exports the object; explicitly export its registering root before answering.
                // An external-objects project has no Configuration: its root object is the top object.
                com.ditrix.edt.mcp.server.utils.MetadataScope externalRoot = externalObjectsScope(projectName);
                boolean externalObjects = externalRoot != null;
                String exportFqn = headlessExportFqn(objectFqn, newName, externalObjects,
                    top -> storedTopFqn(projectName, externalRoot, top));
                WriteScope scope = new WriteScope();
                AtomicBoolean queued = new AtomicBoolean();
                WriteScope.runWithScope(scope, () -> queued.set(BmTransactions.forceExportToDisk(
                    ProjectContext.of(projectName).project(), exportFqn)));
                WriteExportBarrier.Outcome export = queued.get()
                    ? WriteExportBarrier.await(scope, ToolWaitBudget.innerWaitMs(WriteExportBarrier.DEADLINE_MS),
                        WriteExportBarrier.PLATFORM)
                    : new WriteExportBarrier.Outcome(false, null);
                if (queued.get() && !export.drained())
                    return WriteExportBarrier.notConfirmedAfterMutation(projectName, export.pendingProject() != null
                        ? BuildUtils.DiskExportState.PENDING : BuildUtils.DiskExportState.UNOBSERVABLE);
                return withAutoBuildNote(finishHeadlessRename(projectName, objectFqn, newName, renamed,
                    queued.get(), export.drained(), externalObjects), BuildUtils.isAutoBuilding());
            }
            return withAutoBuildNote(renamed, BuildUtils.isAutoBuilding());
        };
        // #1106: a project EDT is known to be restarting or starting is refused here, before a preview job is
        // started (which would first answer "accepted") and before the confirm's build wait and settle. The
        // settler asks again inside the job/pre-flight, and the confirm once more right before the rename.
        String lifecycle = lifecycleRefusalOrNull(projectName);
        if (lifecycle != null)
        {
            return ToolResult.error(lifecycle).toJson();
        }
        if (!confirm)
        {
            return startOrAttachJob(projectName, objectFqn, newName, excludeText, maxResults,
                waitSeconds.intValue(), timeoutMs, action);
        }

        // Drain before confirm too: a busy reference index can produce an incomplete cascade.
        // This narrows the pre-flight window; EDT may queue fresh derived work while preparing.
        String building = ToolWaitBudget.call(NAME + " preflight", SETTLE_TIMEOUT_MS, //$NON-NLS-1$
            () -> cascadeSettler.settle(projectName, ToolWaitBudget.innerWaitMs(MetadataCascadeBudget.SETTLE_WAIT_MS)),
            false);
        if (building != null)
        {
            return ToolResult.isErrorPayload(building) ? building : ToolResult.error(building).toJson();
        }
        // Created only after the preflight phase returned: the two phases never share a deadline.
        ConsentOperationBudget budget = new ConsentOperationBudget(timeoutMs, HostKind.current());
        // The markers before the rename: taken by the rename worker after the settle, outside the UI thread
        // and any transaction. A report only - it never changes the rename or its outcome (#1067 part C).
        boolean uiThread = onUiThread();
        ProjectMarkerDiff.Observation markers = awaitMarkers && !uiThread
            ? ProjectMarkerDiff.Observation.of(markerEnvironment) : ProjectMarkerDiff.Observation.unobserved();
        // Not thread-safe and used by two bounded workers in turn: the LAST holder closes it, so a caller whose
        // wait expired never closes the build watch under a worker that still runs.
        SharedRelease observation = new SharedRelease(markers::close);
        try
        {
            IRenameAction withBaseline = (progress, monitor) -> {
                // After the settle, off the UI thread, right before the rename: a restart that began during the
                // pre-flight refuses here instead of running into the restarting project (#1106). Registration is
                // read first: one lost while the rename waits for the UI thread is refused there.
                registeredAtLateCheck.set(Boolean.TRUE.equals(registeredBeforeHandOffOrNull(projectName)));
                String late = lifecycleRefusalOrNull(projectName);
                if (late != null)
                {
                    return ToolResult.error(late).toJson();
                }
                try
                {
                    markers.takeBaseline(projectName, RenamedModulePaths.forRename(objectFqn, newName));
                }
                catch (RuntimeException e)
                {
                    Activator.logWarning("Could not take the marker baseline of the rename: " + e); //$NON-NLS-1$
                }
                return action.rename(progress, monitor);
            };
            String result = runRenameBounded(objectFqn, newName, true,
                timeoutMs, withBaseline, observation.hold(), budget);
            if (result == null || !result.startsWith(EXECUTED_PREFIX)) return result;
            String report = ToolWaitBudget.call(NAME + " report", //$NON-NLS-1$
                MetadataCascadeBudget.RENAME_REPORT_TIMEOUT_MS,
                () -> appendConfirmReports(result, projectName, objectFqn, newName, awaitMarkers, uiThread, markers,
                    ToolWaitBudget.innerWaitMs(MetadataCascadeBudget.RENAME_REPORT_WAIT_MS)),
                false, observation.hold());
            return ToolResult.isErrorPayload(report) ? result
                + "\nValidation report did not complete within its budget; inspect get_project_errors.\n" : report; //$NON-NLS-1$
        }
        finally
        {
            observation.creatorHold().run();
        }
    }

    /**
     * The lifecycle pre-gate (#1106), see {@link ProjectLifecycle#writeRefusalOrNull(String, String)}. Package-visible
     * test seam.
     *
     * @param projectName the project named in the call
     * @return the refusal, or {@code null} to go on
     */
    String lifecycleRefusalOrNull(String projectName)
    {
        return ProjectLifecycle.writeRefusalOrNull(projectName, NAME);
    }

    /** Whether EDT holds the project, read off the UI thread before the late re-check. Package-visible test seam. */
    Boolean registeredBeforeHandOffOrNull(String projectName)
    {
        return ProjectLifecycle.dtProjectRegisteredOrNull(projectName);
    }

    /**
     * The cheap lifecycle re-check made ON the UI thread right before the confirm's rename (#1106), the same one
     * the shared metadata writers make ({@link ProjectLifecycle#uiThreadWriteRefusalOrNull(String, String,
     * boolean)}). Package-visible test seam.
     */
    String uiThreadLifecycleRefusalOrNull(String projectName, boolean registeredBefore)
    {
        return ProjectLifecycle.uiThreadWriteRefusalOrNull(projectName, NAME, registeredBefore);
    }

    /**
     * {@code work} behind a refusal asked first, in the same thread: a refusal answers as error JSON and the work
     * never runs. Package-visible for tests.
     */
    static RenameWork recheckedWork(java.util.function.Supplier<String> refusal, RenameWork work)
    {
        return (progress, monitor) -> {
            String refused = refusal.get();
            return refused != null ? ToolResult.error(refused).toJson() : work.run(progress, monitor);
        };
    }

    /** Whether the calling thread is the SWT thread (the in-process bridge runs on its caller's thread). */
    private static boolean onUiThread()
    {
        return Display.getCurrent() != null;
    }

    /** What an executed rename's Markdown starts with. */
    private static final String EXECUTED_PREFIX = "---\naction: executed\n"; //$NON-NLS-1$

    /**
     * Appends what follows a rename that APPLIED: the handlers of a renamed form element that still carry the old
     * name, and the markers the rename added. After the bounded rename returned, so the waiting spends none of its
     * timeout; any failure of the report leaves the rename's answer as it is.
     */
    String appendConfirmReports(String result, String projectName, String objectFqn, String newName,
        boolean awaitMarkers, boolean uiThread, ProjectMarkerDiff.Observation markers)
    {
        return appendConfirmReports(result, projectName, objectFqn, newName, awaitMarkers, uiThread, markers,
            MetadataCascadeBudget.RENAME_REPORT_WAIT_MS);
    }

    /**
     * {@link #appendConfirmReports(String, String, String, String, boolean, boolean, ProjectMarkerDiff.Observation)}
     * with the time everything after the rename may add. ONE deadline for the steps together: the handler note
     * runs first and the marker report gets only what it left, so a stalled handler lookup cannot be followed by
     * a second full wait.
     *
     * @param budgetMs the time the handler note and the marker report may add together
     */
    String appendConfirmReports(String result, String projectName, String objectFqn, String newName,
        boolean awaitMarkers, boolean uiThread, ProjectMarkerDiff.Observation markers, long budgetMs)
    {
        if (result == null || !result.startsWith(EXECUTED_PREFIX))
        {
            return result;
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        String answer = result;
        try
        {
            // awaitMarkers=false promises an immediate answer: no handler lookup either.
            String note = awaitMarkers ? boundedHandlerNote(projectName, objectFqn, newName, uiThread,
                remainingMillis(deadlineNanos)) : null;
            if (note != null && !note.isEmpty())
            {
                answer = answer.stripTrailing() + "\n\n" + note + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Could not list the handlers of the renamed form element: " + e); //$NON-NLS-1$
        }
        try
        {
            ProjectMarkerDiff.Report report;
            if (!awaitMarkers)
            {
                report = ProjectMarkerDiff.Report.skipped(projectName);
            }
            else if (uiThread)
            {
                report = ProjectMarkerDiff.Report.uiThread(projectName);
            }
            else
            {
                // What the handler note left of the shared deadline; the sentence still names the whole budget.
                report = markers.report(remainingMillis(deadlineNanos), budgetMs);
            }
            answer = withMarkerReport(answer, report);
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Could not build the marker report of the rename: " + e); //$NON-NLS-1$
        }
        return answer;
    }

    /** Milliseconds left before a {@code nanoTime} deadline, never below zero. */
    private static long remainingMillis(long deadlineNanos)
    {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    /**
     * The handler note under a deadline. Skipped on the SWT thread (the lookup opens a model read there);
     * on a worker it runs as a bounded job, so a stalled read cannot hold back an already completed rename.
     * Not started when less than a useful slice ({@link ProjectMarkerDiff#MIN_USEFUL_WAIT_MS}) is left of the budget.
     *
     * @return the note, or {@code null} when it was skipped, did not finish in time or failed
     */
    String boundedHandlerNote(String projectName, String objectFqn, String newName, boolean uiThread,
        long budgetMs)
    {
        if (uiThread)
        {
            return null;
        }
        if (budgetMs < ProjectMarkerDiff.MIN_USEFUL_WAIT_MS)
        {
            Activator.logWarning("The handler note of the rename was not started: under a second left for it; " //$NON-NLS-1$
                + "the rename is reported without it"); //$NON-NLS-1$
            return null;
        }
        AtomicReference<String> note = new AtomicReference<>();
        BoundedJob.Result result = BoundedJob.run(NAME + ": handler note " + objectFqn, //$NON-NLS-1$
            budgetMs, monitor -> note.set(handlerNote.of(projectName, objectFqn, newName)));
        if (result.getOutcome() != BoundedJob.Outcome.COMPLETED || result.getFailure() != null)
        {
            Activator.logWarning("The handler note of the rename did not complete (" + result.getOutcome() //$NON-NLS-1$
                + (result.getFailure() != null ? ": " + result.getFailure() : "") + "); the rename is reported without it"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            return null;
        }
        return note.get();
    }

    /**
     * Adds the marker facts to an executed rename's answer: the frontmatter keys before its closing fence and the
     * {@code ## Validation} section at the end. Anything that is not an executed report (a JSON error, a payload
     * whose frontmatter is not recognised) gets only the section, or nothing.
     *
     * @param result the rename's answer
     * @param report the marker report
     * @return the answer with the report
     */
    static String withMarkerReport(String result, ProjectMarkerDiff.Report report)
    {
        if (result == null || !result.startsWith(EXECUTED_PREFIX))
        {
            return result;
        }
        String body = "\n\n## Validation\n\n" + ProjectMarkerDiff.markdown(report) + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        int close = result.indexOf("\n---\n", 3); //$NON-NLS-1$
        if (close < 0)
        {
            return result.stripTrailing() + body;
        }
        String front = result.substring(0, close + 1);
        String rest = result.substring(close + 1);
        return front + ProjectMarkerDiff.frontMatterLines(report) + rest.stripTrailing() + body;
    }

    /** The rename service call itself, with the monitor its preview passes poll. */
    @FunctionalInterface
    interface RenameWork
    {
        String run(RenameProgress progress, IProgressMonitor monitor) throws Exception; // NOSONAR arbitrary platform code
    }

    /**
     * Puts the rename on the thread it belongs to (issue #975).
     * <p>
     * A PREVIEW runs right here, on the bounded job's own thread, with that job's monitor: the same
     * shape as EDT's own rename, which builds its refactoring on a forked worker while the UI thread
     * keeps pumping, and as the headless host already did. EDT's UI thread is therefore free for the
     * whole preview - the platform code that needs it (an open editor's save or reconcile) dispatches
     * itself there and gets through - and the deadline's cancel reaches the passes that poll their
     * monitor. A preview stopped that way answers with an error saying so, not with a stack trace.
     * <p>
     * A CONFIRM goes through {@code uiExecutor}, EDT's UI thread on the windowed host, where EDT's
     * rename wizard applies a rename too, and with a never-cancelled monitor: what a confirm writes,
     * and when it stops, is exactly as before.
     *
     * @param objectFqn the rename target, for the stopped-preview message
     * @param newName the new name, for the stopped-preview message
     * @param confirm whether this is the apply call
     * @param uiExecutor runs the confirm on EDT's UI thread (inline on the headless host)
     * @param work the service call
     * @return the action the bounded job runs
     */
    static IRenameAction hostedAction(String objectFqn, String newName, boolean confirm,
        Consumer<Runnable> uiExecutor, RenameWork work)
    {
        return (progress, monitor) -> {
            AtomicReference<String> resultRef = new AtomicReference<>();
            IProgressMonitor serviceMonitor = confirm ? new NullProgressMonitor() : monitor;
            Runnable body = () -> {
                try
                {
                    resultRef.set(work.run(progress, serviceMonitor));
                }
                catch (Exception e)
                {
                    if (!confirm && (serviceMonitor.isCanceled() || isCancellation(e)))
                    {
                        resultRef.set(ToolResult.error(previewStoppedError(objectFqn, newName)).toJson());
                        return;
                    }
                    Activator.logError("Error in rename_metadata_object", e); //$NON-NLS-1$
                    resultRef.set(ToolResult.error(e.getMessage()).toJson());
                }
            };
            if (confirm)
            {
                uiExecutor.accept(ConsentOperationBudget.bindCurrent(body));
            }
            else
            {
                body.run();
            }
            return resultRef.get();
        };
    }

    /** Whether {@code failure} is, or was caused by, a cancelled monitor. */
    static boolean isCancellation(Throwable failure)
    {
        int depth = 0;
        for (Throwable current = failure; current != null && depth < 16; current = current.getCause(), depth++)
        {
            if (current instanceof OperationCanceledException)
            {
                return true;
            }
        }
        return false;
    }

    /** The answer of a preview whose monitor was cancelled before it finished. */
    static String previewStoppedError(String objectFqn, String newName)
    {
        return "The preview of '" + objectFqn + "' -> '" + newName + "' was stopped at its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "deadline or by cancel_job before EDT finished computing the change points. Nothing " //$NON-NLS-1$
            + "was renamed. Retry with a larger '" + KEY_TIMEOUT + "', or rename the object in EDT's " //$NON-NLS-1$ //$NON-NLS-2$
            + "metadata editor."; //$NON-NLS-1$
    }

    static String finishHeadlessRename(String projectName, String oldFqn, String newName, String result,
        boolean queued, boolean drained)
    {
        return finishHeadlessRename(projectName, oldFqn, newName, result, queued, drained, false);
    }

    /**
     * Whether {@code projectName} is an external data processors/reports project: it has no
     * {@code Configuration}, so a headless rename there exports and confirms its own root object instead.
     */
    static com.ditrix.edt.mcp.server.utils.MetadataScope externalObjectsScope(String projectName)
    {
        ProjectContext.ConfigurationResult root = ProjectContext.resolveMetadataRoot(projectName);
        return root.ok() && root.scope() != null && root.scope().isExternalObjects() ? root.scope() : null;
    }

    /**
     * The stored BM FQN of the external root {@code top} ({@code Type.Name}) names: the address resolves its
     * Name ignoring case, BM's top-object lookup does not, so the export must use the Name as stored.
     * Falls back to {@code top} when the root does not resolve.
     */
    private static String storedTopFqn(String projectName,
        com.ditrix.edt.mcp.server.utils.MetadataScope scope, String top)
    {
        String[] parts = top.split("\\.", 2); //$NON-NLS-1$
        if (parts.length != 2)
        {
            return top;
        }
        String stored = ReadToolExecution.readOnHost(ProjectContext.of(projectName).project(),
            "Resolve the renamed external root", () -> { //$NON-NLS-1$
                com._1c.g5.v8.dt.metadata.mdclass.MdObject root = scope.findObject(parts[0], parts[1]);
                return root instanceof com._1c.g5.v8.bm.core.IBmObject bm && bm.bmIsTop() ? bm.bmGetFqn() : null;
            });
        return stored == null ? top : stored;
    }

    /**
     * The top object a headless rename exports before answering: the {@code Configuration} that registers
     * a configuration's objects, or - in an external-objects project, which has none - the root object the
     * renamed target belongs to, under its NEW name when the root itself was renamed (issue #994).
     *
     * @param objectFqn the rename target as the caller addressed it
     * @param newName the new Name
     * @param externalObjects whether the project is an external-objects one
     * @param storedTop maps a member's root {@code Type.Name} as addressed to the root's stored FQN (the
     *     address matches the Name ignoring case, the BM lookup of the export does not)
     * @return the FQN of the top object to export
     */
    static String headlessExportFqn(String objectFqn, String newName, boolean externalObjects,
        java.util.function.UnaryOperator<String> storedTop)
    {
        if (!externalObjects)
        {
            return "Configuration"; //$NON-NLS-1$
        }
        String[] parts = MetadataTypeUtils.toCanonicalEnglishFqn(objectFqn).split("\\."); //$NON-NLS-1$
        // A renamed root carries the new Name exactly as given; a member's root keeps its stored Name.
        return parts.length == 2 ? parts[0] + "." + newName : storedTop.apply(parts[0] + "." + parts[1]); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * {@link #finishHeadlessRename(String, String, String, String, boolean, boolean)} for either kind of
     * project: in an external-objects project there is no {@code Configuration.mdo} registration to
     * confirm, so the drained export of the root object is the confirmation.
     */
    static String finishHeadlessRename(String projectName, String oldFqn, String newName, String result,
        boolean queued, boolean drained, boolean externalObjects)
    {
        if (externalObjects)
        {
            return queued && drained ? result
                : WriteExportBarrier.notConfirmedAfterMutation(projectName, BuildUtils.DiskExportState.UNOBSERVABLE);
        }
        if (queued && !drained)
            return WriteExportBarrier.notConfirmedAfterMutation(projectName, BuildUtils.DiskExportState.UNOBSERVABLE);
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(oldFqn);
        String[] parts = canonical.split("\\.");
        boolean registered = queued && drained && (parts.length != 2
            || MetadataRegistration.verifyRename(projectName, canonical,
                parts[0] + "." + newName));
        if (!queued || !drained || !registered)
        {
            return ToolResult.error("Rename changed the model, but Configuration.mdo does not confirm the registration change from " + oldFqn + " to " + newName + ". "
                + "Use resync_to_disk and inspect the files before retrying or committing.")
                .put("mutationCommitted", true).toJson();
        }
        return result;
    }

    /** Admission and attachment share a lock; terminal previews are retrieved only by jobId. */
    String startOrAttachJob(String projectName, String objectFqn, String newName, boolean excludeText,
        int maxResults, int waitSeconds, long timeoutMs, IRenameAction action)
    {
        String target = previewTarget(projectName, objectFqn, newName);
        String key = previewKey(projectName, objectFqn, newName, timeoutMs);
        JobSnapshot started;
        try
        {
            synchronized (PREVIEW_JOBS_LOCK)
            {
                // After this purge the map holds the rename previews that still hold a place: a
                // running job, or a finished one whose preview work EDT is still running.
                SUBMISSION_JOBS.entrySet().removeIf(entry -> entry.getValue().releaseIfIdle());
                PreviewSubmission submission = SUBMISSION_JOBS.get(key);
                if (submission != null && submission.owner != jobs)
                {
                    submission = null; // another registry's preview (a restarted registry, a test)
                }
                started = submission == null ? null : findRunningJob(submission.jobId);
                if (started != null && (submission.excludeText != excludeText
                    || submission.maxResults != maxResults))
                {
                    return ToolResult.error("A preview of this rename is already running with " //$NON-NLS-1$
                        + "different textOccurrences or maxResults in job '" + started.getId() //$NON-NLS-1$
                        + "'. Poll get_job_status with that jobId, then retry with the desired " //$NON-NLS-1$
                        + "options when it finishes.").toJson(); //$NON-NLS-1$
                }
                if (started == null)
                {
                    // Keyed WITHOUT the timeout: a retry with a larger timeout - what the timeout
                    // error suggests - would otherwise start a second build of the same preview
                    // beside the refactoring pass EDT is still running for the first.
                    PreviewSubmission orphan = orphanedPreviewOf(target);
                    if (orphan != null)
                    {
                        return ToolResult.error(orphanedPreviewRefusal(objectFqn, newName,
                            orphan.jobId)).toJson();
                    }
                    int held = 0;
                    int orphaned = 0;
                    for (PreviewSubmission other : SUBMISSION_JOBS.values())
                    {
                        if (other.owner == jobs)
                        {
                            held++;
                            orphaned += other.isOrphaned() ? 1 : 0;
                        }
                    }
                    if (held >= MAX_RUNNING_PREVIEWS)
                    {
                        return ToolResult.error(previewLimitRefusal(orphaned)).toJson();
                    }
                }
                if (started == null)
                {
                    PreviewSubmission placed = new PreviewSubmission(jobs, target, excludeText,
                        maxResults);
                    long jobBudgetMs = SETTLE_TIMEOUT_MS + timeoutMs + PREVIEW_JOB_MARGIN_MS;
                    long jobDeadlineNanos = System.nanoTime() + jobBudgetMs * 1_000_000L;
                    // Placed under the admission lock before start, so the limit count and the
                    // attach entry exist the moment the job can run; removed below if start
                    // refused it.
                    SUBMISSION_JOBS.put(key, placed);
                    try
                    {
                        // Capped at the worker count, not at the preview limit: other tools' jobs
                        // then never refuse a preview while a worker is free, and a preview is never
                        // admitted to wait in the queue while its registry deadline runs down.
                        started = jobs.start(NAME, jobBudgetMs, jobs.getWorkerThreads(),
                            "Accepted the rename preview for " //$NON-NLS-1$
                                + MetadataTypeUtils.normalizeFqn(objectFqn) // shared by attached calls
                                + " -> " + newName + ".", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                                    progress.add("Draining the derived-data pipeline"); //$NON-NLS-1$
                                    String building = cascadeSettler.settle(projectName, SETTLE_TIMEOUT_MS);
                                    if (building != null)
                                    {
                                        throw new BackgroundJobs.MarkedFailure(building, null);
                                    }
                                    if (!placed.beginHandOff(progress))
                                    {
                                        // The job already left RUNNING (its registry deadline, or
                                        // EDT-MCP stopping), whether or not a later request gave
                                        // its place back, or a cancel_job was accepted: building
                                        // the preview now would run after its FAILED or cancelled
                                        // outcome. That outcome stands, so this failure only stops
                                        // the work; its text is a fallback.
                                        throw new BackgroundJobs.MarkedFailure("The rename preview " //$NON-NLS-1$
                                            + "ended before its computation began. " //$NON-NLS-1$
                                            + "Nothing was renamed. Start a new preview.", null); //$NON-NLS-1$
                                    }
                                    progress.add("Computing the change points in the background; " //$NON-NLS-1$
                                        + "EDT's UI thread stays free"); //$NON-NLS-1$
                                    String result = runRenameBounded(objectFqn, newName, false,
                                        previewRenameBoundMs(jobDeadlineNanos, System.nanoTime(), timeoutMs),
                                        action, placed::endHandOff);
                                    if (ToolResult.isErrorPayload(result))
                                    {
                                        String errorText = JsonParser.parseString(result).getAsJsonObject()
                                            .get("error").getAsString(); //$NON-NLS-1$
                                        throw new BackgroundJobs.MarkedFailure(errorText, null);
                                    }
                                    return result;
                                });
                    }
                    finally
                    {
                        if (started == null)
                        {
                            SUBMISSION_JOBS.remove(key, placed);
                        }
                    }
                    if (started == null)
                    {
                        return ToolResult.error("All " + jobs.getWorkerThreads() //$NON-NLS-1$
                            + " background-job workers are busy with other jobs, so the rename " //$NON-NLS-1$
                            + "preview was not started. Nothing was renamed. Retry when one of " //$NON-NLS-1$
                            + "them finishes (get_job_status shows a job's state).").toJson(); //$NON-NLS-1$
                    }
                    placed.jobId = started.getId();
                }
            }
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error("Could not start the rename preview because the background-job " //$NON-NLS-1$
                + "registry is full or stopping: " + e.getMessage() //$NON-NLS-1$
                + ". Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
        JobSnapshot latest = BackgroundJobPolling.await(jobs, started.getId(), waitSeconds);
        if (latest == null)
        {
            return ToolResult.error("The rename preview job '" + started.getId() //$NON-NLS-1$
                + "' expired before this call could poll it. Start a new preview.").toJson(); //$NON-NLS-1$
        }
        return renderSnapshot(latest, objectFqn, newName);
    }

    /**
     * How many rename previews of this registry hold a place right now, after giving back the
     * places whose job and preview work have both ended.
     *
     * @return the number of held places
     */
    int heldPreviewPlaces()
    {
        synchronized (PREVIEW_JOBS_LOCK)
        {
            SUBMISSION_JOBS.entrySet().removeIf(entry -> entry.getValue().releaseIfIdle());
            int held = 0;
            for (PreviewSubmission submission : SUBMISSION_JOBS.values())
            {
                held += submission.owner == jobs ? 1 : 0;
            }
            return held;
        }
    }

    /**
     * A preview of the same rename (project, target, new name - any timeout) of this registry whose
     * job already ended while its preview work is still running. Called under
     * {@link #PREVIEW_JOBS_LOCK}.
     */
    private PreviewSubmission orphanedPreviewOf(String target)
    {
        for (PreviewSubmission other : SUBMISSION_JOBS.values())
        {
            if (other.owner == jobs && other.target.equals(target) && other.isOrphaned())
            {
                return other;
            }
        }
        return null;
    }

    private static String previewLimitRefusal(int orphaned)
    {
        String text = MAX_RUNNING_PREVIEWS + " other rename previews are already running, the limit " //$NON-NLS-1$
            + "for rename previews. "; //$NON-NLS-1$
        if (orphaned == 0)
        {
            return text + "Poll them with get_job_status and retry when one finishes."; //$NON-NLS-1$
        }
        return text + orphaned + " of them already ended (a timeout or cancel_job), but EDT's own " //$NON-NLS-1$
            + "refactoring pass for " + (orphaned == 1 ? "it" : "them") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " is still running in the background: our part stopped, EDT's pass cannot be " //$NON-NLS-1$
            + "interrupted, so such a place is freed only when that pass returns. Nothing was " //$NON-NLS-1$
            + "renamed. Retry shortly; get_job_status shows the state of the others."; //$NON-NLS-1$
    }

    private static String orphanedPreviewRefusal(String objectFqn, String newName, String jobId)
    {
        return "A previous preview of '" + objectFqn + "' -> '" + newName + "' (job '" + jobId //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "') already ended (a timeout or cancel_job), but EDT's own refactoring pass for it " //$NON-NLS-1$
            + "is still running in the background: our part stopped, EDT's pass cannot be " //$NON-NLS-1$
            + "interrupted. A new preview of the same rename is not started beside it, whatever its " //$NON-NLS-1$
            + "timeout. Nothing was renamed. Retry shortly; this refusal stops once that pass " //$NON-NLS-1$
            + "returns."; //$NON-NLS-1$
    }

    /**
     * The bound for the preview work inside a preview job: the caller's {@code timeout}, cut
     * down when the settle ran long so the stage-named timeout still fires
     * {@link #PREVIEW_JOB_MARGIN_MS} before the registry deadline would fail the job with its
     * generic budget text.
     *
     * @param jobDeadlineNanos the registry deadline of the job, on the {@code nanoTime} clock
     * @param nowNanos the current {@code nanoTime}
     * @param timeoutMs the caller's cascade bound
     * @return the bound in milliseconds, never below {@value #MIN_PREVIEW_RENAME_BOUND_MS}
     */
    static long previewRenameBoundMs(long jobDeadlineNanos, long nowNanos, long timeoutMs)
    {
        long remainingMs = (jobDeadlineNanos - nowNanos) / 1_000_000L - PREVIEW_JOB_MARGIN_MS;
        return Math.max(MIN_PREVIEW_RENAME_BOUND_MS, Math.min(timeoutMs, remainingMs));
    }

    /**
     * The attachment key: project, the target exactly as the preview echoes it, the new name and
     * the effective cascade bound.
     * <p>
     * The target is only {@link MetadataTypeUtils#normalizeFqn normalized} - the one normalization
     * the service applies before it echoes {@code objectFqn} - so an attached caller receives
     * exactly the answer its own call would have produced. Spellings the service echoes
     * differently (a form element written with Russian form or kind tokens) are different keys
     * and run their own previews. The bound is part of the key because an attached call would
     * otherwise run under another caller's {@code timeout}; it is NOT part of the
     * {@link #previewTarget target} the still-building refusal is keyed by.
     */
    static String previewKey(String projectName, String objectFqn, String newName, long timeoutMs)
    {
        return previewTarget(projectName, objectFqn, newName) + "|" + timeoutMs; //$NON-NLS-1$
    }

    /**
     * The rename a preview computes, whatever its bound: project, the target as the preview echoes
     * it and the new name. A preview whose job ended while EDT still builds it refuses every new
     * preview of the same target.
     */
    static String previewTarget(String projectName, String objectFqn, String newName)
    {
        return projectName + "|" + MetadataTypeUtils.normalizeFqn(objectFqn) + "|" + newName; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private JobSnapshot findRunningJob(String jobId)
    {
        JobSnapshot job = jobId == null ? null : jobs.get(jobId);
        return job != null && job.getStatus() == BackgroundJobs.Status.RUNNING ? job : null;
    }

    private static String renderSnapshot(JobSnapshot job, String objectFqn, String newName)
    {
        switch (job.getStatus())
        {
        case DONE:
            return (String)job.getResult();
        case FAILED:
            return ToolResult.error(job.getErrorMessage()).toJson();
        case RUNNING:
            return "**Pending:** the preview of '" + objectFqn + "' -> '" + newName //$NON-NLS-1$ //$NON-NLS-2$
                + "' continues in background job `" + job.getId() //$NON-NLS-1$
                + "`. Nothing was or will be renamed by it. Poll `get_job_status` with " //$NON-NLS-1$
                + "`jobId=\"" + job.getId() + "\"`; its Result is the preview - take contentHash " //$NON-NLS-1$ //$NON-NLS-2$
                + "and the '#' indices from there, then call rename_metadata_object again with " //$NON-NLS-1$
                + "confirm=true (a synchronous call bounded by timeout).\n\n" //$NON-NLS-1$
                + BackgroundJobRenderer.render(job);
        default:
            return BackgroundJobRenderer.render(job);
        }
    }

    /** Resolve the explicit or configured cascade timeout, clamped to the supported range. */
    static long resolveRenameTimeoutMs(Map<String, String> params)
    {
        int configuredDefault = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_TIMEOUT, DEFAULT_RENAME_TIMEOUT_SECONDS);
        int seconds = JsonUtils.extractIntArgument(params, KEY_TIMEOUT, configuredDefault);
        return clampTimeoutSeconds(seconds) * 1000L;
    }

    /**
     * Clamps a cascade bound to the accepted range.
     *
     * @param seconds the requested bound in seconds
     * @return the accepted bound in seconds
     */
    static int clampTimeoutSeconds(int seconds)
    {
        if (seconds < MIN_RENAME_TIMEOUT_SECONDS)
        {
            return MIN_RENAME_TIMEOUT_SECONDS;
        }
        return Math.min(seconds, MAX_RENAME_TIMEOUT_SECONDS);
    }

    /**
     * Runs the rename under a hard deadline and translates anything but a completed run into an
     * actionable error.
     *
     * <p>The work runs in a {@link BoundedJob}, so the caller stops waiting when the deadline
     * elapses whatever the work does. At the deadline the job's monitor - the one handed to the
     * action - is cancelled: a preview's own passes poll it and stop, but EDT's refactoring polls
     * nothing and WILL run to completion on its own, and a confirm is not cut short by it at all.
     * Atomic admission decides whether the model could have changed; {@link RenameProgress.Phase} selects
     * recovery advice and can record a completed apply. An unadmitted mutation cannot start after the answer.
     *
     * @param objectFqn the rename target, for the message
     * @param newName the requested new Name, for the message
     * @param confirm whether this call was allowed to apply anything at all - a preview cannot
     *     reach the apply path, so no phase it times out in may be reported as possibly-applied
     * @param timeoutMs the bound, in milliseconds
     * @param action the rename action (production: {@link #hostedAction}; tests substitute a
     *     controllable action to exercise the deadline without a workbench)
     * @return the action's own payload when it completed, otherwise the error JSON
     */
    static String runRenameBounded(String objectFqn, String newName, boolean confirm, long timeoutMs,
        IRenameAction action)
    {
        return runRenameBounded(objectFqn, newName, confirm, timeoutMs, action, null);
    }

    /**
     * {@link #runRenameBounded(String, String, boolean, long, IRenameAction)} that also reports when
     * the bounded work has ACTUALLY ended, which after a timeout or an interruption is later than
     * this method's return: the deadline stops the waiting and cancels the monitor, not EDT's own
     * refactoring work.
     *
     * @param workEnded run exactly once when the work has ended - at once after a conclusive
     *     outcome, else ONLY on the Job's terminal notification. There is no time cap: work that
     *     never ends means EDT is wedged, and its place stays held until EDT is restarted;
     *     {@code null} for none
     */
    static String runRenameBounded(String objectFqn, String newName, boolean confirm, long timeoutMs,
        IRenameAction action, Runnable workEnded)
    {
        return runRenameBounded(objectFqn, newName, confirm, timeoutMs, action, workEnded, null);
    }

    static String runRenameBounded(String objectFqn, String newName, boolean confirm, long timeoutMs,
        IRenameAction action, Runnable workEnded, ConsentOperationBudget budget)
    {
        // The headless action seam has the same admission contract as production, even without an injected budget.
        if (confirm && budget == null) budget = new ConsentOperationBudget(timeoutMs, HostKind.HEADLESS);
        RenameProgress progress = new RenameProgress();
        AtomicReference<String> resultRef = new AtomicReference<>();

        Runnables.Once ended = workEnded == null ? null : Runnables.onceAwaitable(workEnded);
        // The budget ConsentOperationBudget.run would make for a preview, kept here so the release wait uses its rest.
        ConsentOperationBudget effective = budget != null ? budget
            : new ConsentOperationBudget(timeoutMs, HostKind.HEADLESS);
        BoundedJob.Result result = null;
        try
        {
            // The Job manager delivers done() for every scheduled job once it ends - ran, raised,
            // or was cancelled before it started - and BoundedJob runs the callback itself when
            // scheduling raises. So the done notification is the release for every inconclusive
            // outcome; no timer stands in for it.
            // The job's own monitor goes to the action: BoundedJob cancels it at the deadline and
            // on an interruption (a cancel_job of the preview job), which is what stops a preview.
            result = ConsentOperationBudget.run(NAME + ": " + objectFqn, timeoutMs, effective, //$NON-NLS-1$
                monitor -> resultRef.set(action.rename(progress, monitor)), ended);
        }
        finally
        {
            // Released at once only when the work provably ended or never started: COMPLETED,
            // TIMED_OUT_BEFORE_START (our cancel kept it from starting), or run() raising - it
            // raises only before the job is scheduled, or from the scheduler after running the
            // callback itself. TIMED_OUT, INTERRUPTED and NOT_RUN (a suspended Job manager may
            // still run the job) wait for the done notification.
            boolean conclusive = result == null
                || result.getOutcome() == BoundedJob.Outcome.COMPLETED
                || result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START;
            if (ended != null && conclusive)
            {
                // The Job's done() may be running the same callback: wait for it, within what is left of the budget.
                ended.runAndAwait(effective.deadline().remainingMs());
            }
        }

        // I6: with a budget the rename is admitted to its apply phase only against the live deadline, and a wait that
        // ended closed that deadline - an unadmitted rename changed nothing and cannot start after this answer.
        boolean admitted = ConsentOperationBudget.mutationAdmitted(budget);
        switch (result.getOutcome())
        {
        case TIMED_OUT:
            return ToolWaitBudget.markAfterAdmission(budget,
                timeoutError(objectFqn, newName, confirm, timeoutMs, progress.getPhase(), admitted));
        case TIMED_OUT_BEFORE_START:
            return notStartedError(objectFqn, newName, timeoutMs);
        case INTERRUPTED:
            return ToolWaitBudget.markAfterAdmission(budget,
                ToolResult.error("The rename of '" + objectFqn + "' was interrupted while " //$NON-NLS-1$ //$NON-NLS-2$
                    + "waiting for it. " + stateAdvice(confirm, progress.getPhase(), //$NON-NLS-1$
                        inspectorFor(objectFqn), admitted)).toJson());
        case NOT_RUN:
            return ToolResult.error("The rename of '" + objectFqn + "' was cancelled before it " //$NON-NLS-1$ //$NON-NLS-2$
                + "started, so nothing was renamed. Retry; if it keeps happening, EDT is shutting " //$NON-NLS-1$
                + "down or another operation is cancelling background jobs.").toJson(); //$NON-NLS-1$
        case COMPLETED:
            break;
        default:
            // Fail CLOSED on an outcome added to BoundedJob later. The old 'default: break' fell
            // through and returned the (possibly null) payload below, which for a cascade rename
            // means answering an agent with silence about a model it may have changed.
            return ToolWaitBudget.markAfterAdmission(budget,
                ToolResult.error("The rename of '" + objectFqn + "' ended in an unrecognised " //$NON-NLS-1$ //$NON-NLS-2$
                    + "state (" + result.getOutcome() + "). " //$NON-NLS-1$ //$NON-NLS-2$
                    + stateAdvice(confirm, progress.getPhase(), inspectorFor(objectFqn), admitted)).toJson());
        }

        Throwable failure = result.getFailure();
        if (failure != null)
        {
            // The service catches its own exceptions; reaching here means the hand-off to the UI
            // thread itself failed (a disposed display, a workbench shutting down).
            Activator.logError("Error in rename_metadata_object", failure); //$NON-NLS-1$
            return ConsentOperationBudget.markAfterAdmission(budget,
                markCompletedMutationError(ToolResult.error(failure.getMessage()).toJson(),
                    confirm, progress.getPhase()));
        }
        String answer = resultRef.get();
        return ConsentOperationBudget.markAfterAdmission(budget,
            markCompletedMutationError(answer, confirm, progress.getPhase()));
    }

    /**
     * Builds the error for a rename the deadline caught while it was still QUEUED.
     *
     * <p>OUR cancel kept this work from starting. No inspection or mutation recovery is needed.
     *
     * @param objectFqn the rename target
     * @param newName the requested new Name
     * @param timeoutMs the bound that elapsed, in milliseconds
     * @return the error JSON
     */
    private static String notStartedError(String objectFqn, String newName, long timeoutMs)
    {
        long seconds = Math.max(1, Math.round(timeoutMs / 1000.0));
        return ToolResult.error("Renaming '" + objectFqn + "' to '" + newName + "' did not START " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "within " + seconds + (seconds == 1 ? " second" : " seconds") + ": the deadline " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "elapsed while the work was still queued, and cancelling it kept it from starting. " //$NON-NLS-1$
            + "NOTHING was renamed and the model is untouched - no check or cleanup is needed. " //$NON-NLS-1$
            + "EDT's job scheduler is saturated - retry when it is less busy, or pass a larger '" //$NON-NLS-1$
            + KEY_TIMEOUT + "' (seconds).").toJson(); //$NON-NLS-1$
    }

    /**
     * Builds the timeout error: what did not finish, how long we waited, what the model is in, and
     * the lever that raises the bound.
     *
     * @param objectFqn the rename target
     * @param newName the requested new Name
     * @param confirm whether this call was allowed to apply anything
     * @param timeoutMs the bound that elapsed, in milliseconds
     * @param phase the last phase the rename reported entering
     * @return the error JSON
     */
    private static String timeoutError(String objectFqn, String newName, boolean confirm,
        long timeoutMs, RenameProgress.Phase phase, boolean admitted)
    {
        long seconds = Math.max(1, Math.round(timeoutMs / 1000.0));
        // At the ceiling there is no larger value to suggest - advising one would be an
        // instruction the tool itself would reject.
        String lever = seconds >= MAX_RENAME_TIMEOUT_SECONDS
            ? "This is already the largest accepted '" + KEY_TIMEOUT + "', so mere slowness is an " //$NON-NLS-1$ //$NON-NLS-2$
                + "unlikely explanation - look for a stuck build or an EDT operation holding the " //$NON-NLS-1$
                + "workspace." //$NON-NLS-1$
            : "If this configuration legitimately needs longer, pass a larger '" + KEY_TIMEOUT //$NON-NLS-1$
                + "' (seconds, up to " + MAX_RENAME_TIMEOUT_SECONDS + ") or raise the default in " //$NON-NLS-1$ //$NON-NLS-2$
                + "Preferences > MCP Server > Tools > " + NAME + "."; //$NON-NLS-1$ //$NON-NLS-2$

        String message = "Renaming '" + objectFqn + "' to '" + newName + "' did not finish " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "within " + seconds + (seconds == 1 ? " second" : " seconds") + ". " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + stateAdvice(confirm, phase, inspectorFor(objectFqn), admitted) + " " + lever; //$NON-NLS-1$
        return markCompletedMutationError(ToolResult.error(message).toJson(), confirm, phase);
    }

    /** An observed completed apply is commit evidence; every other error is classified by admission. */
    private static String markCompletedMutationError(String answer, boolean confirm,
        RenameProgress.Phase phase)
    {
        if (!confirm)
        {
            return answer;
        }
        if (phase == RenameProgress.Phase.APPLIED)
        {
            return ToolResult.markErrorAfterMutation(answer);
        }
        return answer;
    }

    /**
     * How the caller should check, after a timeout, whether the old or the new name is the one that
     * now exists - phrased for what the FQN actually addresses.
     * <p>
     * It used to say {@code get_metadata_objects} for everything, and that is wrong for most of
     * this tool's targets: that tool enumerates top-level metadata COLLECTIONS, and it has
     * collectors for sixteen of them. A managed-form element is in none (it lives on the form's
     * content model), a MEMBER is not a collection entry either, and even a top object of an
     * unlisted type is invisible to it. At the one moment the caller most needs a straight answer -
     * after a cascade that may have half-applied - being sent to a listing that cannot contain the
     * target either way is what turns into a repeat of a destructive call.
     * <p>
     * {@code get_metadata_details} is the one that answers for every target, which is why both
     * branches name it; only WHERE to point it differs. The FORM/mdclass question is put to
     * {@link FormElementWriter#parse}, the same parser the service dispatches on, so the advice and
     * the branch that will actually run cannot disagree about what counts as a form address
     * (issue #381).
     *
     * @param objectFqn the rename target as the caller wrote it
     * @return the inspector phrase to embed in the advice
     */
    private static String inspectorFor(String objectFqn)
    {
        return FormElementWriter.parse(MetadataTypeUtils.normalizeFqn(objectFqn)) != null
            ? "get_metadata_details on its form" //$NON-NLS-1$
            : "get_metadata_details on it (on its owner for a member)"; //$NON-NLS-1$
    }

    /** Phase sampling selects recovery advice only; admission decides whether this call could change the model. */
    private static String stateAdvice(boolean confirm, RenameProgress.Phase phase, String inspector, boolean admitted)
    {
        if (!confirm)
        {
            return "This was a PREVIEW (confirm was not set): nothing was renamed and this call " //$NON-NLS-1$
                + "cannot rename anything. EDT did not finish computing the change points in " //$NON-NLS-1$
                + "time, so the preview was stopped: its own passes end at their next check, but " //$NON-NLS-1$
                + "EDT's refactoring pass cannot be interrupted and runs to its end in the " //$NON-NLS-1$
                + "background (EDT's UI thread stays free). A new preview of this rename, with any " //$NON-NLS-1$
                + "timeout, is refused until the stopped work has ended. Then retry with a larger " //$NON-NLS-1$
                + "bound, or rename the object in EDT's metadata editor."; //$NON-NLS-1$
        }
        if (!admitted)
        {
            return McpConstants.CHANGED_NOTHING + " The cascade had not started rewriting the model. " //$NON-NLS-1$
                + "Retry with a fresh preview when EDT is responsive; inspect with " + inspector + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        switch (phase)
        {
        case APPLYING:
            return "The rename had passed the consent gate into its apply phase, so the " //$NON-NLS-1$
                + "configuration may be PARTIALLY renamed - do not treat it as unchanged. Inspect " //$NON-NLS-1$
                + "it with " + inspector + " / get_project_errors, and use clean_project to " //$NON-NLS-1$ //$NON-NLS-2$
                + "reload the model from disk (or revert in version control) before renaming again."; //$NON-NLS-1$
        case APPLIED:
            return "The apply phase had finished, so the rename is in the model except for any " //$NON-NLS-1$
                + "change point that failed or was skipped - the report that would have listed " //$NON-NLS-1$
                + "those is what was lost. Confirm with " + inspector + " / get_project_errors " //$NON-NLS-1$ //$NON-NLS-2$
                + "rather than repeating the rename."; //$NON-NLS-1$
        default:
            return "The mutation was admitted; the last reported stage was " + phase //$NON-NLS-1$
                + ". Inspect the target with " + inspector + " / get_project_errors before retrying."; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * The rename action run under the deadline. Production runs a preview on the bounded job's own
     * thread and hands a confirm to the UI thread (see {@link #hostedAction}); tests substitute a
     * controllable action to exercise the deadline without a live workbench.
     */
    @FunctionalInterface
    interface IRenameAction
    {
        /**
         * Performs the rename.
         *
         * @param progress the sink the work publishes its phase to
         * @param monitor the bounded job's monitor, cancelled at the deadline and when the job is
         *     interrupted; work that polls it stops early
         * @return the tool's response payload
         * @throws Exception any failure - captured by {@link BoundedJob}, never propagated out of
         *     the job thread
         */
        String rename(RenameProgress progress, IProgressMonitor monitor) throws Exception; // NOSONAR the work is arbitrary platform code
    }
}
