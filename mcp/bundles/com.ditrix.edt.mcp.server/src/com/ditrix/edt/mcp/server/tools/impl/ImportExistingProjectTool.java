/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.IImportLifecycle;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.StartedImport;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationCapability;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CommittedCancellation;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.ExistingProjectFolder;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.ImportJobAnswers;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.utils.WorkspaceProjectImport;

/**
 * Tool that adds an EXISTING EDT project folder to the workspace in place - the equivalent of
 * "File &rarr; Import &rarr; Existing Projects into Workspace".
 *
 * <p>It is the way to open the projects of a git clone: the project keeps living in the clone,
 * nothing is copied, moved or deleted, and git is not touched. The mechanics are
 * {@link WorkspaceProjectImport}, the same code that imports {@code EDT_MCP_IMPORT_PROJECTS} at
 * startup; opening the project is what makes EDT start it, so this tool only waits - within the
 * bounded budget of {@link ImportConfigurationFromXmlTool} - for EDT to report it started.
 *
 * <p>The registration and that wait run as a background job under the import claim both import
 * tools share: a call answers within {@code waitSeconds}, otherwise with the {@code jobId}. A cancel
 * before the registration leaves nothing behind; after it, a cancel stops only the wait and the
 * project stays registered.
 *
 * <p>Every refusal is decided BEFORE the project is created. The name always comes from
 * {@code .project}: renaming is deliberately unsupported because {@code Base-Project} and
 * {@code PROJECT.PMF} of dependent projects refer to it.
 */
public class ImportExistingProjectTool implements IMcpTool
{
    public static final String NAME = "import_existing_project"; //$NON-NLS-1$

    /** Input param: absolute path of the project folder that holds {@code .project}. */
    static final String KEY_PATH = "path"; //$NON-NLS-1$

    private static final String KEY_LOCATION = "location"; //$NON-NLS-1$
    private static final String KEY_KIND = "kind"; //$NON-NLS-1$
    private static final String KEY_BASE_PROJECT = "baseProject"; //$NON-NLS-1$
    private static final String KEY_OUTSIDE_WORKSPACE = "outsideWorkspace"; //$NON-NLS-1$

    /** Input key: how long this call waits for the job before answering with its id. */
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    static final int DEFAULT_WAIT_SECONDS = 20;

    static final int MAX_WAIT_SECONDS = 45;

    private static final String KEY_STATUS = "status"; //$NON-NLS-1$
    private static final String KEY_PROJECT_REGISTERED = "projectRegistered"; //$NON-NLS-1$

    /** Opening of the answers that name the project. */
    private static final String PROJECT_QUOTE = "Project '"; //$NON-NLS-1$

    /** What cancel_job does to this tool's job, shown in its preview. */
    static final String CANCEL_PREVIEW = "Cancelling before the project is registered leaves the workspace " //$NON-NLS-1$
        + "unchanged. Once it is registered, cancel_job stops only this job's wait for EDT to start it: the " //$NON-NLS-1$
        + "project stays registered and EDT keeps starting it; list_projects shows when it is ready."; //$NON-NLS-1$

    /** A manifest runtime: three numeric parts, optionally followed by a numeric build, e.g. {@code 8.3.27.1859}. */
    private static final Pattern RUNTIME_PREFIX = Pattern.compile("^(\\d+\\.\\d+\\.\\d+)(?:\\.\\d+)?$"); //$NON-NLS-1$

    /** This tool's advice after a name collision. */
    private static final String NO_RENAME_ADVICE = "This tool does not rename: the name comes from the " //$NON-NLS-1$
        + "folder's .project, and Base-Project and PROJECT.PMF of dependent projects refer to it. To import this " //$NON-NLS-1$
        + "folder, change <name> in its .project to a free name, or remove the existing project first " //$NON-NLS-1$
        + "(delete_project with deleteContent=false keeps its files)."; //$NON-NLS-1$

    /** The production registration: the workspace operation shared with the startup importer. */
    private static final IProjectRegistrar WORKSPACE_REGISTRAR = folder -> WorkspaceProjectImport.registerInWorkspace(folder).project();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Add an EXISTING EDT project folder (.project, DT-INF/PROJECT.PMF, src) to the workspace in place, " //$NON-NLS-1$
            + "like Import > Existing Projects into Workspace; nothing is copied. For projects of a git clone. " //$NON-NLS-1$
            + "The name comes from .project; an extension needs its base project imported first. " //$NON-NLS-1$
            + "Runs in background: an unfinished call returns a jobId - poll get_job_status, do not import " //$NON-NLS-1$
            + "again. Parameters and examples: get_tool_guide('import_existing_project')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(KEY_PATH,
                "Absolute path of the project folder that directly contains .project.", true) //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS, "Seconds this call waits before returning the job; default " //$NON-NLS-1$
                + DEFAULT_WAIT_SECONDS + ", integer 0.." + MAX_WAIT_SECONDS //$NON-NLS-1$
                + "; expiry does not cancel the import", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        return executeWith(params, WORKSPACE_REGISTRAR, null,
            ImportConfigurationFromXmlTool.PROJECT_START_BUDGET_MS, BackgroundJobs.shared());
    }

    /**
     * {@link #executeWith(Map, IProjectRegistrar, IImportLifecycle, long, BackgroundJobs)} over the shared registry.
     */
    static String executeWith(Map<String, String> params, IProjectRegistrar registrar,
        IImportLifecycle lifecycle, long startBudgetMs)
    {
        return executeWith(params, registrar, lifecycle, startBudgetMs, BackgroundJobs.shared());
    }

    /**
     * The whole tool with the workspace registration, the lifecycle, the budget and the job registry supplied, so a
     * headless test can drive every refusal and the answer without starting an EDT project.
     *
     * @param params the raw tool arguments
     * @param registrar creates and opens the project (production: the workspace operation)
     * @param lifecycle the platform lifecycle to ask, or {@code null} to resolve the live EDT services
     * @param startBudgetMs how long to wait for the project start, in milliseconds
     * @param jobs the registry the registration and the start wait run in
     * @return the MARKDOWN answer, the pending answer naming the job, or an error JSON
     */
    static String executeWith(Map<String, String> params, IProjectRegistrar registrar,
        IImportLifecycle lifecycle, long startBudgetMs, BackgroundJobs jobs)
    {
        return executeWith(params, registrar, lifecycle, startBudgetMs, jobs, BackgroundJobPolling::await);
    }

    /** The call's wait for its job, as {@link BackgroundJobPolling#await}; a test seam. */
    interface JobWait
    {
        JobSnapshot await(BackgroundJobs jobs, String jobId, int waitSeconds);
    }

    /** {@link #executeWith(Map, IProjectRegistrar, IImportLifecycle, long, BackgroundJobs)} with the wait supplied. */
    static String executeWith(Map<String, String> params, IProjectRegistrar registrar,
        IImportLifecycle lifecycle, long startBudgetMs, BackgroundJobs jobs, JobWait jobWait)
    {
        String err = JsonUtils.requireArguments(params, KEY_PATH);
        if (err != null)
        {
            return err;
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_WAIT_SECONDS,
            MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String rawPath = JsonUtils.extractStringArgument(params, KEY_PATH).trim();
        Path folder;
        try
        {
            folder = Paths.get(rawPath);
        }
        catch (InvalidPathException e)
        {
            return ToolResult.error("path is not a valid file system path: " + rawPath).toJson(); //$NON-NLS-1$
        }
        if (!folder.isAbsolute())
        {
            return ToolResult.error("path must be absolute, got: " + rawPath //$NON-NLS-1$
                + ". Pass the full path of the project folder.").toJson(); //$NON-NLS-1$
        }
        folder = folder.normalize();
        String pathProblem = WorkspacePaths.allowedRootProblem(folder, KEY_PATH);
        if (pathProblem != null)
        {
            return ToolResult.error(pathProblem).toJson();
        }
        boolean outsideWorkspace = WorkspacePaths.isOutsideWorkspace(folder);
        if (outsideWorkspace)
        {
            Log.warning(NAME + ": path is OUTSIDE the EDT workspace: " + folder //$NON-NLS-1$
                + " (trusted-caller-only - see docs/security.md)."); //$NON-NLS-1$
        }

        ExistingProjectFolder.Inspection inspection = ExistingProjectFolder.inspect(folder);
        if (inspection.error() != null)
        {
            return ToolResult.error(inspection.error()).toJson();
        }
        ExistingProjectFolder project = inspection.folder();
        String name = project.name();

        String nameProblem = WorkspacePaths.projectNameProblem(name);
        if (nameProblem != null)
        {
            return ToolResult.error("The project name '" + name + "' in " + folder.resolve(".project") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " is not legal in a workspace (" + nameProblem + "). Fix <name> in .project, then retry.") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }

        String refusal = workspaceRefusal(project, lifecycle);
        if (refusal != null)
        {
            return refusal;
        }
        refusal = baseProjectRefusal(project);
        if (refusal != null)
        {
            return refusal;
        }
        refusal = runtimeRefusal(project);
        if (refusal != null)
        {
            return refusal;
        }
        return start(new Request(project, registrar, lifecycle, startBudgetMs, outsideWorkspace), jobs,
            waitSeconds.intValue(), jobWait);
    }

    /** Claims the name and starts the job as one step, then waits up to {@code waitSeconds} for it. */
    private static String start(Request request, BackgroundJobs jobs, int waitSeconds, JobWait jobWait)
    {
        String name = request.folder.name();
        StartedImport started;
        try
        {
            started = ImportConfigurationFromXmlTool.startClaimedImport(name, null, jobs,
                () -> jobs.startWithTimeoutMessages(NAME, ImportConfigurationFromXmlTool.PRE_COMMIT_BUDGET_MS,
                    "Queued: register project " + name + " from " + request.folder.path() + ".", //$NON-NLS-1$ //$NON-NLS-2$
                    CancellationCapability.of(CANCEL_PREVIEW, request.wait::cancel),
                    timeoutMessages(name), progress -> runJob(request, progress)));
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                "the registration of project '" + name + "'", //$NON-NLS-1$ //$NON-NLS-2$
                "the background-job registry is full or stopping (" + PlatformFailures.describe(e) + ")") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
        }
        if (started.running != null)
        {
            return ToolResult.error(ImportConfigurationFromXmlTool.importInProgressMessage(name, started.running))
                .toJson();
        }
        String jobId = started.job.getId();
        JobSnapshot latest = jobWait.await(jobs, jobId, waitSeconds);
        if (latest == null)
        {
            return ImportJobAnswers.unknownOutcome("The job " + jobId + " of project '" + name //$NON-NLS-1$ //$NON-NLS-2$
                + "' expired before this call could read it. Check list_projects for that project before " //$NON-NLS-1$
                + "importing again.").toJson(); //$NON-NLS-1$
        }
        return render(latest, request);
    }

    /**
     * The answer for one snapshot of the job: its own answer once it ended, otherwise the pending answer that says
     * whether the project is registered yet.
     */
    static String render(JobSnapshot job, Request request)
    {
        if (job.getStatus() == Status.FAILED && ToolResult.isErrorPayload(job.getErrorMessage()))
        {
            // The job's own error answer, as the inline tool gave it; its marker is in it.
            return job.getErrorMessage();
        }
        if (job.getStatus() != Status.RUNNING)
        {
            return ImportJobAnswers.renderStart(NAME, job);
        }
        boolean registered = request.wait.registered();
        String folder = request.folder.path().toString();
        String body = registered
            ? "Project `" + request.folder.name() + "` IS registered, in place at " + folder //$NON-NLS-1$ //$NON-NLS-2$
                + ", and stays registered. EDT is still starting it. Poll `get_job_status` with this jobId for " //$NON-NLS-1$
                + "the final answer, or `list_projects` until it reports `ready`; do not import it again. " //$NON-NLS-1$
                + "`cancel_job` stops only this wait.\n\n" //$NON-NLS-1$
            : "Project `" + request.folder.name() + "` from " + folder //$NON-NLS-1$ //$NON-NLS-2$
                + " was not registered yet when this answer was made. Poll `get_job_status` with this jobId for " //$NON-NLS-1$
                + "the final answer; do not import the folder again while the job runs. `cancel_job` before the " //$NON-NLS-1$
                + "registration leaves the workspace unchanged.\n\n"; //$NON-NLS-1$
        return FrontMatter.create().put("tool", NAME).put(KEY_STATUS, "running") //$NON-NLS-1$ //$NON-NLS-2$
            .put(BackgroundJobPolling.KEY_JOB_ID, job.getId()).put(McpKeys.PROJECT, request.folder.name())
            .put(KEY_LOCATION, folder).put(KEY_PROJECT_REGISTERED, registered)
            .wrapContent(body + BackgroundJobRenderer.render(job));
    }

    private static TimeoutMessages timeoutMessages(String name)
    {
        long minutes = TimeUnit.MILLISECONDS.toMinutes(ImportConfigurationFromXmlTool.PRE_COMMIT_BUDGET_MS);
        return new TimeoutMessages(
            ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                "the registration of project '" + name + "'", //$NON-NLS-1$ //$NON-NLS-2$
                "the job waited " + minutes + " minutes in the queue, so the workspace is unchanged") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(), //$NON-NLS-1$
            "The job budget of " + minutes + " minutes ended after project '" + name + "' was registered. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "The project stays registered: poll list_projects until it reports ready; do not import it again."); //$NON-NLS-1$
    }

    /**
     * The job: re-checks the workspace under the claim, resolves the lifecycle, commits, registers and waits for the
     * start. Holds the name claim until it ends.
     */
    private static Object runJob(Request request, ProgressReporter progress) throws MarkedFailure
    {
        ExistingProjectFolder project = request.folder;
        try
        {
            progress.add("Checking the workspace for project " + project.name() + "."); //$NON-NLS-1$ //$NON-NLS-2$
            // Recheck while holding the claim: a concurrent import may have finished in between.
            String refusal = workspaceRefusal(project, request.lifecycle);
            if (refusal != null)
            {
                throw new MarkedFailure(refusal, null);
            }
            IImportLifecycle effective = request.lifecycle;
            if (effective == null)
            {
                // Resolved BEFORE the project is created, not after.
                String missing = ImportConfigurationFromXmlTool.missingLifecycleServiceError();
                if (missing != null)
                {
                    throw new MarkedFailure(missing, null);
                }
                effective = ImportConfigurationFromXmlTool.platformLifecycle();
            }
            // Immediately before the registration: a cancellation or deadline that won leaves the workspace unchanged.
            if (!progress.tryCommit())
            {
                return null;
            }
            return register(request, effective, progress);
        }
        finally
        {
            ImportConfigurationFromXmlTool.releaseImport(project.name());
        }
    }

    private static String register(Request request, IImportLifecycle lifecycle, ProgressReporter progress)
        throws MarkedFailure
    {
        ExistingProjectFolder folder = request.folder;
        boolean reopened = isClosedProjectOf(folder);
        IProject imported;
        progress.add("Registering project " + folder.name() + " in place at " + folder.path() + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        try
        {
            imported = request.registrar.register(folder);
        }
        catch (WorkspaceProjectImport.DescriptorChangedException e)
        {
            // Refused before anything was created or opened.
            throw new MarkedFailure(ToolResult.error(e.getStatus().getMessage()).toJson(), null);
        }
        catch (WorkspaceProjectImport.WorkspaceBusyException e)
        {
            // The root rule was not granted in time; the registration never runs.
            throw new MarkedFailure(e.answer(), null);
        }
        catch (CoreException | RuntimeException e)
        {
            throw registrationFailure(folder, reopened, e);
        }
        request.wait.registered(reopened);
        progress.add("Project " + folder.name() + " is registered and stays registered; waiting up to " //$NON-NLS-1$ //$NON-NLS-2$
            + request.startBudgetMs / 1000L + " s for EDT to start it."); //$NON-NLS-1$

        boolean ready;
        try
        {
            ready = waitForStart(imported, lifecycle, request.startBudgetMs, request.wait::stopRequested);
            if (!request.wait.finish())
            {
                // cancel_job won: the job already carries the cancelled wait's answer.
                return request.wait.stoppedAnswer();
            }
            // The project may have become ready in the last instant of the wait.
            ready |= lifecycle.isStarted(imported) && lifecycle.hasDtProject(imported);
        }
        catch (RuntimeException e)
        {
            if (!request.wait.finish() && request.wait.stopRequested())
            {
                return request.wait.stoppedAnswer();
            }
            // The project is already created and open: the caller must not retry the import.
            Log.error(NAME + ": readiness check of " + folder.name() + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
            throw new MarkedFailure(MutationMarkers.markErrorAfterMutation(ToolResult.error("The project '" //$NON-NLS-1$
                + folder.name() + "' is registered, but EDT failed while checking whether it has started: " //$NON-NLS-1$
                + PlatformFailures.describe(e) + ". The project is registered; check list_projects " //$NON-NLS-1$
                + "and do not repeat the import.").toJson()), ImportJobAnswers.MARKER_COMMITTED); //$NON-NLS-1$
        }
        return renderAnswer(folder, ready, request.startBudgetMs, request.outsideWorkspace, reopened);
    }

    /** The failure of a registration that threw: what exists afterwards decides its marker. */
    private static MarkedFailure registrationFailure(ExistingProjectFolder folder, boolean reopened, Exception e)
    {
        Log.error(NAME + ": importing " + folder.path() + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
        String error = ToolResult.error("EDT could not import the project '" + folder.name() + "' from " //$NON-NLS-1$ //$NON-NLS-2$
            + folder.path() + ": " + PlatformFailures.describe(e) //$NON-NLS-1$
            + ". Check list_projects for a half-created project of that name before retrying.").toJson(); //$NON-NLS-1$
        IProject created = ProjectContext.of(folder.name()).project();
        if (reopened && created != null && created.exists() && !created.isOpen())
        {
            // The project existed closed before and still is: the failed open changed nothing.
            return new MarkedFailure(ToolResult.error("EDT could not open the closed project '" + folder.name() //$NON-NLS-1$
                + "' from " + folder.path() + ": " + PlatformFailures.describe(e) //$NON-NLS-1$ //$NON-NLS-2$
                + ". The project is still closed; retry after fixing the cause.").toJson(), null); //$NON-NLS-1$
        }
        return created != null && created.exists()
            ? new MarkedFailure(MutationMarkers.markErrorAfterMutation(error), ImportJobAnswers.MARKER_COMMITTED)
            : new MarkedFailure(MutationMarkers.markErrorWithUnknownMutationOutcome(error),
                ImportJobAnswers.MARKER_UNKNOWN);
    }

    /**
     * Waits up to the start budget for the imported project to start.
     *
     * @return whether it started in time; {@code false} when the wait was stopped or interrupted, with the
     *         thread's interrupt flag restored
     */
    private static boolean waitForStart(IProject imported, IImportLifecycle lifecycle, long startBudgetMs,
        java.util.function.BooleanSupplier stopped)
    {
        try
        {
            return ImportConfigurationFromXmlTool.pollUntilReady(imported, lifecycle,
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(startBudgetMs), stopped);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** One validated request: what the job needs, and the state its cancellation shares with it. */
    static final class Request
    {
        final ExistingProjectFolder folder;
        final IProjectRegistrar registrar;
        final IImportLifecycle lifecycle;
        final long startBudgetMs;
        final boolean outsideWorkspace;
        final StartWait wait;

        Request(ExistingProjectFolder folder, IProjectRegistrar registrar, IImportLifecycle lifecycle,
            long startBudgetMs, boolean outsideWorkspace)
        {
            this.folder = folder;
            this.registrar = registrar;
            this.lifecycle = lifecycle;
            this.startBudgetMs = startBudgetMs;
            this.outsideWorkspace = outsideWorkspace;
            this.wait = new StartWait(this);
        }
    }

    /**
     * The wait for EDT to start a registered project, and its one stop: the job ending the wait and cancel_job
     * stopping it race through one compare-and-set, so exactly one of them answers.
     */
    static final class StartWait
    {
        private static final int BEFORE_REGISTRATION = 0;
        private static final int WAITING = 1;
        private static final int ENDED = 2;
        private static final int STOPPED = 3;

        private final AtomicInteger state = new AtomicInteger(BEFORE_REGISTRATION);
        private final Request request;
        private volatile boolean reopened;

        StartWait(Request request)
        {
            this.request = request;
        }

        /** The job registered the project and starts waiting. */
        void registered(boolean wasReopened)
        {
            reopened = wasReopened;
            state.compareAndSet(BEFORE_REGISTRATION, WAITING);
        }

        /** @return whether the project has been registered by this job */
        boolean registered()
        {
            return state.get() != BEFORE_REGISTRATION;
        }

        boolean stopRequested()
        {
            return state.get() == STOPPED;
        }

        /** @return {@code true} when the job ended the wait itself; {@code false} when cancel_job stopped it first */
        boolean finish()
        {
            return state.compareAndSet(WAITING, ENDED);
        }

        /** cancel_job after the commit: stops the wait when it runs; the registration is never undone. */
        CommittedCancellation cancel()
        {
            if (state.compareAndSet(WAITING, STOPPED))
            {
                return CommittedCancellation.stopped("The wait for EDT to start project '" //$NON-NLS-1$
                    + request.folder.name() + "' was stopped; the project stays registered.", stoppedAnswer()); //$NON-NLS-1$
            }
            if (state.get() == BEFORE_REGISTRATION)
            {
                return CommittedCancellation.notStopped(PROJECT_QUOTE + request.folder.name()
                    + "' is being registered right now, which cannot be recalled. Poll get_job_status; once it " //$NON-NLS-1$
                    + "reports the project registered, cancel_job stops the wait for its start."); //$NON-NLS-1$
            }
            return CommittedCancellation.notStopped("The wait for EDT to start project '" + request.folder.name() //$NON-NLS-1$
                + "' had already ended; the job's own result says where the project stands."); //$NON-NLS-1$
        }

        /** @return the answer of a wait that cancel_job stopped */
        String stoppedAnswer()
        {
            return renderAnswer(request.folder, false, request.startBudgetMs, request.outsideWorkspace, reopened,
                true);
        }
    }

    /**
     * Refusals that depend on the workspace: the name is taken, or the folder is already a project.
     *
     * @return the error JSON, or {@code null} when the workspace has no conflict
     */
    private static String workspaceRefusal(ExistingProjectFolder folder, IImportLifecycle lifecycle)
    {
        String name = folder.name();
        IProject existing = WorkspacePaths.existingProjectVariant(name);
        if (existing != null)
        {
            if (name.equals(existing.getName()) && WorkspaceProjectImport.isLocatedAt(existing, folder.path()))
            {
                if (!existing.isOpen())
                {
                    return null; // the same project, closed: registering it again just opens it
                }
                return ToolResult.error(PROJECT_QUOTE + name + "' is already imported from " + folder.path() //$NON-NLS-1$
                    + " (" + stateOf(existing, lifecycle) + "). Nothing to do; do not import it again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String exact = PROJECT_QUOTE + name + "' already exists in the workspace" //$NON-NLS-1$
                + (existing.getLocation() == null ? "" : ", located at " + existing.getLocation().toOSString()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ", so " + folder.path() + " cannot be imported under the same name. " + NO_RENAME_ADVICE; //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.error(ImportConfigurationFromXmlTool.existingProjectMessage(name, existing, exact,
                NO_RENAME_ADVICE)).toJson();
        }
        IProject owner = WorkspaceProjectImport.projectAt(folder.path());
        if (owner != null)
        {
            return ToolResult.error("The folder " + folder.path() + " is already the workspace project '" //$NON-NLS-1$ //$NON-NLS-2$
                + owner.getName() + "', while its .project says '" + name //$NON-NLS-1$
                + "'. Importing it again would give EDT two projects over one folder. " + NO_RENAME_ADVICE) //$NON-NLS-1$
                .toJson();
        }
        String locationProblem = WorkspaceProjectImport.locationProblem(name, folder.path());
        return locationProblem == null ? null : ToolResult.error(locationProblem).toJson();
    }

    /** @return whether the workspace already holds the closed project this folder describes */
    private static boolean isClosedProjectOf(ExistingProjectFolder folder)
    {
        IProject existing = WorkspacePaths.existingProjectVariant(folder.name());
        return existing != null && folder.name().equals(existing.getName()) && !existing.isOpen()
            && WorkspaceProjectImport.isLocatedAt(existing, folder.path());
    }

    /**
     * A project without a base (a configuration or standalone external objects) is opened with the
     * runtime its own manifest declares, so an unsupported one is refused before the project is created.
     */
    private static String runtimeRefusal(ExistingProjectFolder folder)
    {
        if (folder.baseProject() != null)
        {
            return null;
        }
        String declared = folder.runtimeVersion();
        if (declared.isEmpty())
        {
            return null;
        }
        Matcher matcher = RUNTIME_PREFIX.matcher(declared);
        if (!matcher.matches())
        {
            return ToolResult.error("The project '" + folder.name() + "' has an invalid Runtime-Version '" //$NON-NLS-1$ //$NON-NLS-2$
                + declared + "' in DT-INF/PROJECT.PMF. Expected three numeric parts such as '8.3.27' " //$NON-NLS-1$
                + "(optionally followed by a numeric build). Fix it there, then retry.").toJson(); //$NON-NLS-1$
        }
        String problem = ProjectImportValidation.validateRuntimeVersion(matcher.group(1), "Runtime-Version", //$NON-NLS-1$
            "DT-INF/PROJECT.PMF of the project declares it: use an EDT that supports this runtime, " //$NON-NLS-1$
                + "or change Runtime-Version there to a supported one."); //$NON-NLS-1$
        return problem == null ? null : ToolResult.error(problem).toJson();
    }

    /**
     * A project that declares a base must find that base open in the workspace: EDT cannot start
     * a dependent project without it, and a base imported later does not repair the link.
     */
    private static String baseProjectRefusal(ExistingProjectFolder folder)
    {
        String problem = WorkspaceProjectImport.baseProjectProblem(folder);
        return problem == null ? null : ToolResult.error(problem).toJson();
    }

    private static String stateOf(IProject project, IImportLifecycle lifecycle)
    {
        try
        {
            IImportLifecycle effective = lifecycle;
            if (effective == null && ImportConfigurationFromXmlTool.missingLifecycleServiceError() == null)
            {
                effective = ImportConfigurationFromXmlTool.platformLifecycle();
            }
            if (effective == null)
            {
                return "state unknown"; //$NON-NLS-1$
            }
            return effective.isStarted(project) && effective.hasDtProject(project) ? "state: ready" //$NON-NLS-1$
                : "state: not started yet - poll list_projects"; //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            // A lifecycle service failing during shutdown or restart must not hide the refusal.
            return "state unknown"; //$NON-NLS-1$
        }
    }

    /**
     * Renders the answer for the observed outcome.
     *
     * @param folder the imported folder
     * @param ready whether EDT reported the project started before the budget ran out
     * @param startBudgetMs the budget the wait was given, in milliseconds
     * @param outsideWorkspace whether the folder lies outside the EDT workspace
     * @param reopened whether the project was already in the workspace, closed, and only had to be opened
     * @return the MARKDOWN answer
     */
    static String renderAnswer(ExistingProjectFolder folder, boolean ready, long startBudgetMs,
        boolean outsideWorkspace, boolean reopened)
    {
        return renderAnswer(folder, ready, startBudgetMs, outsideWorkspace, reopened, false);
    }

    /**
     * {@link #renderAnswer(ExistingProjectFolder, boolean, long, boolean, boolean)}, also for a wait that cancel_job
     * stopped ({@code waitStopped}): the project is registered all the same.
     */
    static String renderAnswer(ExistingProjectFolder folder, boolean ready, long startBudgetMs,
        boolean outsideWorkspace, boolean reopened, boolean waitStopped)
    {
        FrontMatter fm = FrontMatter.create()
            .put("tool", NAME) //$NON-NLS-1$
            .put(KEY_STATUS, "success") //$NON-NLS-1$
            .put(McpKeys.PROJECT, folder.name())
            .put(KEY_LOCATION, folder.path().toString())
            .put(KEY_KIND, folder.kind().label());
        if (folder.baseProject() != null)
        {
            fm.put(KEY_BASE_PROJECT, folder.baseProject());
        }
        fm.put("state", ready ? "ready" : "importing") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put("projectReady", ready); //$NON-NLS-1$
        if (waitStopped)
        {
            fm.put("startWaitCancelled", true); //$NON-NLS-1$
        }
        else if (!ready)
        {
            fm.put("startWaitSeconds", startBudgetMs / 1000L); //$NON-NLS-1$
        }
        if (outsideWorkspace)
        {
            fm.put(KEY_OUTSIDE_WORKSPACE, true);
        }

        return formatSearchResults(folder, ready, startBudgetMs, outsideWorkspace, reopened, waitStopped, fm);
    }

    private static String formatSearchResults(ExistingProjectFolder folder, boolean ready, long startBudgetMs,
        boolean outsideWorkspace, boolean reopened, boolean waitStopped, FrontMatter fm)
    {
        StringBuilder body = new StringBuilder();
        body.append(reopened ? "# Existing project opened\n\n" : "# Existing project imported\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        body.append("- Project: ").append(folder.name()).append(" (").append(folder.kind().label()).append(")\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        body.append("- Location: ").append(folder.path()).append(" (in place, nothing copied)\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (folder.baseProject() != null)
        {
            body.append("- Base project: ").append(folder.baseProject()).append('\n'); //$NON-NLS-1$
        }
        if (ready)
        {
            body.append("- Project state: EDT has started this project. `list_projects` may still report it " //$NON-NLS-1$
                + "`building` for a short while, until EDT finishes computing its derived data.\n"); //$NON-NLS-1$
        }
        else if (waitStopped)
        {
            body.append("- Project state: the project is registered and open; cancel_job stopped only this tool's " //$NON-NLS-1$
                + "wait for EDT to start it, and the registration stays. Poll `list_projects` until it reports " //$NON-NLS-1$
                + "`ready` before calling model tools on it, and do not repeat the import.\n"); //$NON-NLS-1$
        }
        else
        {
            body.append("- Project state: the project is registered and open, but EDT had not finished starting it " //$NON-NLS-1$
                + "after ").append(startBudgetMs / 1000L) //$NON-NLS-1$
                .append(" seconds. Poll `list_projects` until it reports `ready` before calling model tools " //$NON-NLS-1$
                    + "on it, and do not repeat the import.\n"); //$NON-NLS-1$
        }
        if (reopened)
        {
            body.append("- The project was already in the workspace, closed: it has been opened, nothing else " //$NON-NLS-1$
                + "changed.\n"); //$NON-NLS-1$
        }
        body.append("- To unregister it again without touching the files: `delete_project` with " //$NON-NLS-1$
            + "deleteContent=false.\n"); //$NON-NLS-1$
        if (outsideWorkspace)
        {
            body.append("\n> Note: the folder is outside the EDT workspace; ensure the caller is trusted.\n"); //$NON-NLS-1$
        }
        return fm.wrapContent(body.toString());
    }

    /** Creates and opens the project; injected so a headless test needs no EDT project start. */
    interface IProjectRegistrar
    {
        /**
         * @param folder the inspected and validated project folder; its metadata must be unchanged
         * @return the registered, open project
         * @throws CoreException when the platform refuses or the project metadata changed
         */
        IProject register(ExistingProjectFolder folder) throws CoreException;
    }
}
