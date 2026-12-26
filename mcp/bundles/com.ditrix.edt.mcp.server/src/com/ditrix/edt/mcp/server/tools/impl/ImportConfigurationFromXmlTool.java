/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.lifecycle.ProjectStartType;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.v8.dt.xml.IXmlVersionService;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectLocation;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.CliReflectionErrors;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.ImportJobAnswers;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

/**
 * Tool that wraps the EDT "Import &rarr; Configuration from XML Files" action.
 *
 * <p>Imports a configuration from a directory of XML source files into a new
 * EDT project in the workspace. The reverse of
 * {@link ExportConfigurationToXmlTool}.
 *
 * <p>Wraps {@code com._1c.g5.v8.dt.cli.api.workspace.IImportConfigurationFilesApi}
 * via reflection so this bundle has no build-time dependency on the API
 * package.
 *
 * <h2>Why the import alone does not produce a usable project (issue #647)</h2>
 *
 * <p>The CLI API creates and opens the {@link IProject}, then calls
 * {@code IDtProjectResourceLifecycleBootstrap.registerImport(project)}, which parks a MANUAL
 * start latch with {@code startAllowed = false} on it, and runs the import operation
 * synchronously. For a CONFIGURATION that operation is {@code ImportObjectsOperation} - the one
 * EDT import operation that never calls {@code permitImport}, and the CLI API does not call it
 * either. Nothing therefore releases the latch: the project's context is never started,
 * {@code IDtProjectManager.getDtProject(p)} stays {@code null} forever, {@code list_projects}
 * reports {@code not_available}, and - because a blocked latch also stops EDT's
 * {@code DefaultContextsStartJob} from being scheduled at all - context startup of every OTHER
 * project in the workspace stalls with it.
 *
 * <p>{@code setRefreshProject(false)}, which the CLI API also sets, is a SEPARATE and much
 * smaller thing: it skips only the platform's own {@code IProject.refreshLocal(DEPTH_INFINITE)}
 * after the import. It has nothing to do with DtProject registration - the javadoc that used to
 * blame it for the {@code not_available} state was wrong, and so was the close/open/refresh
 * sequence added on the strength of it: a close removes the latch, but the re-open only starts
 * the project when Eclipse emits a POST_CHANGE delta carrying the {@code OPEN} flag, which a
 * batched close+open does not produce.
 *
 * <p>So the project is started EXPLICITLY, exactly the way EDT's own headless command for this
 * API ({@code ImportConfigurationFilesCmd}) does it: refresh the workspace tree and - only when
 * the project is not already started - ask
 * {@link IWorkspaceOrchestrator#startWorkspaceProjects} for a {@link ProjectStartType#CLEAN_IMPORT}
 * start, then wait - within a bounded budget - until EDT reports the project started AND knows
 * its DtProject. The answer states what was
 * observed: {@code state: ready} when EDT started the project, {@code state: importing} when the
 * budget ran out first (a success, because the files ARE imported and the project name IS taken -
 * an error would push the caller into a re-import that can only fail).
 *
 * <p><b>{@code permitImport} is NOT part of that happy path</b>, and EDT's own command does not
 * call it either. Releasing the latch BEFORE the start request arms a second, competing start:
 * {@code manuallyLockedProjectsExist()} turns false, EDT's watchdog schedules
 * {@code DefaultContextsStartJob}, and that job issues its own {@code startWorkspaceProjects} for
 * the same project - which the {@code !isStarted} gate cannot see, because it has already
 * answered. It is therefore called only as a RECOVERY, when no start of ours is coming: after the
 * post-import step itself threw - the workspace refresh, or the start request (the
 * {@code isStarted} gate or {@code startWorkspaceProjects}) - or when the step is abandoned before
 * it started (the bounded job never entered it, or could not be scheduled at all). An abandoned
 * step is claimed by the caller through an ownership token the job body must claim first, so a
 * job that runs late does nothing and our own start cannot follow the release. The watchdog is
 * then the only remaining route to a started project, and the release also un-freezes context
 * startup for every OTHER project in the workspace.
 */
public class ImportConfigurationFromXmlTool implements IMcpTool
{
    private static final String IMPORT_2 = "Import"; //$NON-NLS-1$
    private static final String THE_XML_FILES_WERE_IMPORTED = "The XML files were imported into project '"; //$NON-NLS-1$
    private static final String THE_POST_IMPORT_START_OF = ": the post-import start of project '"; //$NON-NLS-1$

    public static final String NAME = "import_configuration_from_xml"; //$NON-NLS-1$

    /** Input param: path of the source directory of XML files. */
    private static final String KEY_IMPORT_PATH = "importPath"; //$NON-NLS-1$

    private static final String KEY_PLATFORM_VERSION = "platformVersion"; //$NON-NLS-1$
    private static final String KEY_BASE_PROJECT_NAME = "baseProjectName"; //$NON-NLS-1$
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** How long the call waits for the job before answering with its id. */
    static final int DEFAULT_WAIT_SECONDS = 20;

    /** The longest per-call wait, kept under common client request timeouts. */
    static final int MAX_WAIT_SECONDS = 45;

    /**
     * The job's registry budget. It covers the queue and the checks before the import is entered;
     * the registry never fails the job after that, because the import itself cannot be taken back.
     */
    static final long PRE_COMMIT_BUDGET_MS = TimeUnit.MINUTES.toMillis(10);

    /**
     * How long the post-import project start is waited for before the tool answers
     * {@code state: importing} (5 minutes).
     *
     * <p>EDT's own CLI command allows 10 minutes for the same wait; half of that is picked here
     * because an MCP call is answered synchronously and a caller that waits ten minutes on one
     * tool call has already lost. The budget is not a deadline on the IMPORT - that has returned
     * by then - only on how long this call watches EDT start the project; when it elapses the
     * start keeps running in EDT and the caller is told to poll {@code list_projects}.
     *
     * <p>Computed rather than written as a literal so it is NOT a compile-time constant: a
     * literal would be inlined into every class that reads it, and the test that holds this number
     * and the guide's number together could then pass against an inlined stale copy.
     */
    static final long PROJECT_START_BUDGET_MS = TimeUnit.SECONDS.toMillis(300);

    /** How often readiness ({@code isStarted} and the DtProject) is polled during the wait. */
    private static final long START_POLL_PERIOD_MS = 250L;

    /**
     * The sentence every error answer that released the import latch ends with: EDT's own
     * watchdog may start the project by itself now, stated as the secondary possibility it is,
     * not as the thing to wait for.
     */
    private static final String LATCH_RELEASED_HINT = "The import latch has been released, so EDT " //$NON-NLS-1$
        + "may also recover on its own - `list_projects` reporting the project `ready` would show " //$NON-NLS-1$
        + "that - but do not wait on it."; //$NON-NLS-1$

    /**
     * Imports running right now, keyed by the exact requested name. Folder-aware lookups,
     * insertion and exact-key release all use this map's monitor.
     *
     * <p>The "project already exists" guard runs BEFORE the CLI API creates the project, so two
     * calls for one name both pass it and then race inside EDT: the second one's
     * {@code setUpProject} fails with "resource already exists" and the FIRST call's rollback
     * deletes the project both of them were building. Observed in the field (issue #647) when a
     * client retried an import that was still running. A name claimed here is refused up front.
     */
    private static final Map<String, ImportClaim> IMPORTS_IN_FLIGHT = new HashMap<>();

    /** This tool's advice after an existing-project refusal, exact name or case variant. */
    private static final String IMPORT_REQUIRES_NEW_NAME = "Import requires a new project name."; //$NON-NLS-1$

    /** The production import: the reflective CLI API call this tool has always made. */
    private static final IImportRunner PLATFORM_IMPORT_RUNNER = new CliImportRunner();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Create an EDT project from exported 1C configuration XML files. Use platformVersion " //$NON-NLS-1$
            + "for the new project's runtime, derived from the dump by default " //$NON-NLS-1$
            + "(xmlVersion is a deprecated alias; conflicting values are refused). projectNature " //$NON-NLS-1$
            + "checks the dump kind and refuses mismatches. For extensions, pass baseProjectName; " //$NON-NLS-1$
            + "omit it for main configurations; optional for external objects. " //$NON-NLS-1$
            + "With a base, omit platformVersion and xmlVersion: the runtime is inherited. " //$NON-NLS-1$
            + "Runs in background: an unfinished call returns a jobId - poll get_job_status, do not " //$NON-NLS-1$
            + "call again. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('import_configuration_from_xml')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(KEY_IMPORT_PATH,
                AllowedRoots.describe("Source directory of XML files"), true) //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT_NAME,
                "Name of the NEW EDT project to create (must not already exist).", true) //$NON-NLS-1$
            .stringProperty(McpKeys.LOCATION, ProjectLocation.IMPORT_PARAM_DESCRIPTION)
            .stringProperty("projectNature", //$NON-NLS-1$
                "Check the dump's EDT nature ID, e.g. 'com._1c.g5.v8.dt.core.V8ConfigurationNature'; " //$NON-NLS-1$
                    + "mismatch is refused; empty = auto-detect.") //$NON-NLS-1$
            .stringProperty(KEY_PLATFORM_VERSION,
                "Runtime version of the NEW project, e.g. '8.3.24'; empty = derive from the XML dump; " //$NON-NLS-1$
                    + "refused with baseProjectName.") //$NON-NLS-1$
            .stringProperty(KEY_BASE_PROJECT_NAME,
                "Open configuration base: required for extensions, refused for main configurations, " //$NON-NLS-1$
                    + "optional for external objects; the runtime is inherited.") //$NON-NLS-1$
            .stringProperty("xmlVersion", //$NON-NLS-1$
                "Deprecated alias of platformVersion; omit it or pass the same value.") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "Seconds this call may wait before returning the job; defaults to " //$NON-NLS-1$
                    + DEFAULT_WAIT_SECONDS + ", accepts 0 to " + MAX_WAIT_SECONDS + ".", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$ //$NON-NLS-2$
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
        // Answers name a location by its Allowed root, never by the folder.
        return LocationScrubber.scrubAnswer(executeInRoots(params));
    }

    private String executeInRoots(Map<String, String> params)
    {
        return executeWith(params, PLATFORM_IMPORT_RUNNER, null, PROJECT_START_BUDGET_MS, BackgroundJobs.shared());
    }

    /**
     * The whole tool with the import, the project lifecycle and the start budget supplied rather
     * than resolved, so a headless test can drive it end to end - including the concurrency guard,
     * the ORDER of the post-import steps, and the two verdicts the answer can carry.
     *
     * @param params the raw tool arguments
     * @param runner the import to perform (production: the reflective CLI API call)
     * @param lifecycle the platform lifecycle to drive, or {@code null} to resolve the live EDT
     *     services - the production path, which also produces the "service not available" refusal
     * @param startBudgetMs how long to wait for the project start, in milliseconds
     * @param jobs the registry that runs the import as a background job
     * @return the MARKDOWN answer, the pending-job answer, or an error JSON
     */
    static String executeWith(Map<String, String> params, IImportRunner runner,
        IImportLifecycle lifecycle, long startBudgetMs, BackgroundJobs jobs)
    {
        return executeWith(params, runner, lifecycle, startBudgetMs, jobs, PRE_COMMIT_BUDGET_MS);
    }

    /**
     * {@link #executeWith(Map, IImportRunner, IImportLifecycle, long, BackgroundJobs)} with the
     * job's pre-commit budget supplied, so a test can let it expire.
     */
    static String executeWith(Map<String, String> params, IImportRunner runner,
        IImportLifecycle lifecycle, long startBudgetMs, BackgroundJobs jobs, long preCommitBudgetMs)
    {
        String err = JsonUtils.requireArguments(params, KEY_IMPORT_PATH, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        String importPathStr = JsonUtils.extractStringArgument(params, KEY_IMPORT_PATH);
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String projectNature = ProjectImportValidation.trimToNull(
            JsonUtils.extractStringArgument(params, "projectNature")); //$NON-NLS-1$
        String platformVersion = ProjectImportValidation.trimToNull(
            JsonUtils.extractStringArgument(params, KEY_PLATFORM_VERSION));
        String baseProjectName = ProjectImportValidation.trimToNull(
            JsonUtils.extractStringArgument(params, KEY_BASE_PROJECT_NAME));
        String xmlVersion = ProjectImportValidation.trimToNull(
            JsonUtils.extractStringArgument(params, "xmlVersion")); //$NON-NLS-1$
        String conflict = versionConflict(platformVersion, xmlVersion);
        if (conflict != null)
        {
            return conflict;
        }
        platformVersion = platformVersion != null ? platformVersion : xmlVersion;

        Path location;
        try
        {
            location = ProjectLocation.parse(JsonUtils.extractStringArgument(params, McpKeys.LOCATION));
            ProjectLocation.importProjectName(location, projectName);
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }

        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }

        // Set once a job exists: from then on the import may already have committed, so an
        // unexpected failure of this call must not read as "nothing happened".
        boolean jobStarted = false;
        try
        {
            // Resolve inside an Allowed root; reject a missing path or a file early,
            // so the agent gets a clear error instead of an opaque API exception.
            ImportPathCheck resolved = resolveImportPath(importPathStr);
            if (resolved.refusal() != null)
            {
                return resolved.refusal();
            }
            Path importPath = resolved.path();
            boolean outsideWorkspace = WorkspacePaths.isOutsideWorkspace(importPath);
            if (outsideWorkspace)
            {
                Log.warning("import_configuration_from_xml: importPath is OUTSIDE the EDT workspace: " //$NON-NLS-1$
                    + importPath + " (trusted-caller-only — see docs/security.md)."); //$NON-NLS-1$
            }
            String refusal = preflightRefusal(importPath, baseProjectName, platformVersion, projectName, location);
            if (refusal != null)
            {
                return refusal;
            }

            RuntimeResolution runtime = resolveRuntime(importPath, projectNature, baseProjectName, platformVersion,
                runner);
            if (runtime.refusal != null)
            {
                return runtime.refusal;
            }
            String runtimeVersion = runtime.version;

            // Claim only after all dump, base and runtime refusals have passed. The claim is taken
            // together with the job, so a duplicate is refused with the running job's id.
            ImportRequest request = new ImportRequest(importPath, projectName, location, runtimeVersion,
                baseProjectName, outsideWorkspace, new ImportDriver(runner, lifecycle, startBudgetMs));
            StartedImport started = startClaimedImport(projectName, location, jobs, () -> jobs.startWithTimeoutMessages(
                NAME, preCommitBudgetMs,
                "Queued: import " + importPath.getFileName() + " into new project " + projectName + ".", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                timeoutMessages(preCommitBudgetMs), progress -> runImportJob(request, progress)));
            if (started.running != null)
            {
                return ToolResult.error(importInProgressMessage(projectName, location, started.running)).toJson();
            }
            jobStarted = true;
            JobSnapshot latest = BackgroundJobPolling.await(jobs, started.job.getId(), waitSeconds.intValue());
            if (latest == null)
            {
                // The job may have committed the import before its record was evicted.
                return ImportJobAnswers.unknownOutcome("The import job '" + started.job.getId() //$NON-NLS-1$
                    + "' expired before this call could read it. Check list_projects for project '" //$NON-NLS-1$
                    + projectName + "' before importing again.").toJson(); //$NON-NLS-1$
            }
            return ImportJobAnswers.renderStart(NAME, latest);
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "the import", //$NON-NLS-1$
                "the background-job registry is full or stopping (" + PlatformFailures.describe(e) //$NON-NLS-1$
                    + "); poll existing jobs with get_job_status") + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE) //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        catch (Exception e)
        {
            return unexpectedFailure(e, jobStarted, projectName);
        }
    }

    /** importPath resolved inside an Allowed root, or the refusal when it is not. */
    private record ImportPathCheck(Path path, String refusal)
    {
    }

    private static ImportPathCheck resolveImportPath(String importPathStr)
    {
        try
        {
            return new ImportPathCheck(AllowedRoots.resolve(importPathStr, KEY_IMPORT_PATH).path(), null);
        }
        catch (IllegalArgumentException e)
        {
            return new ImportPathCheck(null, ToolResult.error(e.getMessage()).toJson());
        }
    }

    /** The refusal of a platformVersion that contradicts its deprecated alias xmlVersion, or {@code null}. */
    private static String versionConflict(String platformVersion, String xmlVersion)
    {
        if (platformVersion != null && xmlVersion != null && !platformVersion.equals(xmlVersion))
        {
            return ToolResult.error("platformVersion '" + platformVersion + "' conflicts with deprecated " //$NON-NLS-1$ //$NON-NLS-2$
                + "xmlVersion '" + xmlVersion + "'. Pass platformVersion only, or use matching values.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * The refusal of a missing dump folder, an unusable runtime version, or a destination that
     * {@link #destinationRefusal} refuses; {@code null} when the import may go on to the dump checks.
     */
    private static String preflightRefusal(Path importPath, String baseProjectName, String platformVersion,
        String projectName, Path location)
    {
        if (!Files.exists(importPath))
        {
            return ToolResult.error(
                "importPath does not exist: " + importPath).toJson(); //$NON-NLS-1$
        }
        if (!Files.isDirectory(importPath))
        {
            return ToolResult.error(
                "importPath is not a directory: " + importPath).toJson(); //$NON-NLS-1$
        }

        if (baseProjectName == null)
        {
            String versionError = ProjectImportValidation.validateRuntimeVersion(platformVersion);
            if (versionError != null)
            {
                return ToolResult.error(versionError).toJson();
            }
        }
        return destinationRefusal(projectName, location);
    }

    /** The refusal of an illegal name, a taken name or an unusable location, or {@code null}. */
    private static String destinationRefusal(String projectName, Path location)
    {
        // Preserve the existing-project refusal before dump/base validation. Repeat this
        // preflight check under the claim, because a project can be created during validation.
        if (location != null)
        {
            String nameProblem = WorkspacePaths.projectNameProblem(projectName);
            if (nameProblem != null)
            {
                return ToolResult.error("Invalid projectName '" + projectName + "'. " + nameProblem //$NON-NLS-1$ //$NON-NLS-2$
                    + " Choose a legal name and make the last folder of location match.").toJson(); //$NON-NLS-1$
            }
        }
        IProject existing = WorkspacePaths.existingProjectVariant(projectName);
        String existingProjectError = existingProjectError(projectName);
        if (existing != null)
        {
            // A running import creates its project early, so the project is already visible
            // while the claim is still held: that duplicate must name the running job.
            ImportClaim runningImport = importClaimedAt(projectName);
            if (runningImport != null)
            {
                return ToolResult.error(importInProgressMessage(projectName, location, runningImport)).toJson();
            }
            return ToolResult.error(existingProjectMessage(projectName, existing, existingProjectError,
                IMPORT_REQUIRES_NEW_NAME, location)).toJson();
        }
        if (location != null)
        {
            String locationProblem = ProjectLocation.validate(projectName, location);
            if (locationProblem != null)
            {
                return ToolResult.error(locationProblem).toJson();
            }
        }
        return null;
    }

    /** The runtime version the import runs with, or the refusal that stops it. */
    private static final class RuntimeResolution
    {
        final String version;
        final String refusal;

        RuntimeResolution(String version, String refusal)
        {
            this.version = version;
            this.refusal = refusal;
        }
    }

    /** Validates the dump and its base project, then settles the runtime version: inherited from the base, or given. */
    private static RuntimeResolution resolveRuntime(Path importPath, String projectNature, String baseProjectName,
        String platformVersion, IImportRunner runner)
    {
        AtomicReference<IProject> baseProject = new AtomicReference<>();
        var dump = BinaryToXmlConverter.inspectDump(importPath);
        String dumpError = ProjectImportValidation.validateXmlDump(importPath, projectNature,
            baseProjectName, baseProject, dump.kind());
        if (dumpError == null && baseProject.get() == null && platformVersion == null)
        {
            dumpError = ProjectImportValidation.derivedRuntimeError(importPath, dump, runner::runtimeVersions);
        }
        if (dumpError != null)
        {
            return new RuntimeResolution(null, ToolResult.error(dumpError).toJson());
        }

        if (baseProject.get() != null && platformVersion != null)
        {
            return new RuntimeResolution(null, ToolResult.error("platformVersion '" + platformVersion //$NON-NLS-1$
                + "' cannot be set with baseProjectName '" + baseProjectName //$NON-NLS-1$
                + "': the runtime version is inherited from the base project. " //$NON-NLS-1$
                + "Omit platformVersion and its deprecated alias xmlVersion.").toJson()); //$NON-NLS-1$
        }
        String runtimeVersion = baseProject.get() == null ? platformVersion
            : ProjectImportValidation.runtimeVersionOf(baseProject.get());

        if (baseProject.get() != null && runtimeVersion == null)
        {
            return new RuntimeResolution(null, ToolResult.error("Base project '" + baseProjectName //$NON-NLS-1$
                + "' is not ready: its runtime version cannot be read yet. " //$NON-NLS-1$
                + "Retry when list_projects shows it ready.").toJson()); //$NON-NLS-1$
        }
        return new RuntimeResolution(runtimeVersion, null);
    }

    /** The answer to an unexpected failure: once the job has started, the import may already have committed. */
    private static String unexpectedFailure(Exception e, boolean jobStarted, String projectName)
    {
        if (jobStarted)
        {
            return ImportJobAnswers.unknownOutcome(
                CliReflectionErrors.toErrorMessage(e, IMPORT_2, "CLI") //$NON-NLS-1$
                    + " The import job was started and may have committed: check list_projects for project '" //$NON-NLS-1$
                    + projectName + "' before importing again.").toJson(); //$NON-NLS-1$
        }
        return CliReflectionErrors.toErrorJson(e, IMPORT_2, "CLI"); //$NON-NLS-1$
    }

    /** Deadline wording for the job's pre-commit budget, owned by this tool. */
    private static TimeoutMessages timeoutMessages(long budgetMs)
    {
        long minutes = TimeUnit.MILLISECONDS.toMinutes(budgetMs);
        String budget = TimeUnit.MINUTES.toMillis(minutes) == budgetMs
            ? minutes + " minutes" //$NON-NLS-1$
            : Math.max(1L, TimeUnit.MILLISECONDS.toSeconds(budgetMs)) + " seconds"; //$NON-NLS-1$
        return new TimeoutMessages(
            String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "the import", //$NON-NLS-1$
                "the job did not reach the import within " + budget + ", so no project was created") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE, //$NON-NLS-1$
            "The import budget of " + budget + " ended after the import had started. The import " //$NON-NLS-1$ //$NON-NLS-2$
                + "continues in EDT: check list_projects before importing again."); //$NON-NLS-1$
    }

    /**
     * What performs the import and drives the project start afterwards.
     *
     * @param runner the import to perform
     * @param lifecycle the platform lifecycle to drive, or {@code null} to resolve the live EDT services
     * @param startBudgetMs how long to wait for the project start, in milliseconds
     */
    private record ImportDriver(IImportRunner runner, IImportLifecycle lifecycle, long startBudgetMs)
    {
    }

    /** What the job needs to run one validated import. */
    private static final class ImportRequest
    {
        final Path importPath;
        final String projectName;
        final Path location;
        final String runtimeVersion;
        final String baseProjectName;
        final boolean outsideWorkspace;
        final IImportRunner runner;
        final IImportLifecycle lifecycle;
        final long startBudgetMs;
        /** What the dump was found to be before the import, named in the answer; {@code null} when not known. */
        BinaryToXmlConverter.DumpKind kind;

        ImportRequest(Path importPath, String projectName, Path location, String runtimeVersion,
            String baseProjectName, boolean outsideWorkspace, ImportDriver driver)
        {
            this.importPath = importPath;
            this.projectName = projectName;
            this.location = location;
            this.runtimeVersion = runtimeVersion;
            this.baseProjectName = baseProjectName;
            this.outsideWorkspace = outsideWorkspace;
            this.runner = driver.runner();
            this.lifecycle = driver.lifecycle();
            this.startBudgetMs = driver.startBudgetMs();
        }
    }

    /**
     * The job. Holds the name claim until it ends, so the claim is gone before the job reads as
     * finished. A failure after the import was entered carries the marker the job could establish.
     *
     * @param request the validated request
     * @param progress the job's reporter
     * @return the Markdown answer
     * @throws Exception a {@link MarkedFailure} for every failure the job reports itself
     */
    private static Object runImportJob(ImportRequest request, ProgressReporter progress) throws Exception
    {
        AtomicReference<String> marker = new AtomicReference<>();
        try
        {
            return importAndStart(request, progress, marker);
        }
        catch (MarkedFailure e)
        {
            throw e;
        }
        catch (Exception e) // NOSONAR the CLI API is reached by reflection
        {
            if (marker.get() == null)
            {
                throw e;
            }
            throw new MarkedFailure(CliReflectionErrors.toErrorMessage(e, IMPORT_2, "CLI"), marker.get()); //$NON-NLS-1$
        }
        finally
        {
            releaseImport(request.projectName);
        }
    }

    /**
     * Re-checks the destination, resolves the services, commits, imports, starts, observes.
     *
     * @param request the validated request
     * @param progress the job's reporter
     * @param marker set to the error marker the failures from here on carry
     * @return the Markdown answer
     * @throws Exception a {@link MarkedFailure} for every expected failure
     */
    private static Object importAndStart(ImportRequest request, ProgressReporter progress,
        AtomicReference<String> marker) throws Exception
    {
        String projectName = request.projectName;
        Path location = request.location;
        progress.add("Checking the destination of project " + projectName + "."); //$NON-NLS-1$ //$NON-NLS-2$
        recheckDestination(projectName, location);

        Object api = request.runner.importApi();
        if (api == null)
        {
            throw new MarkedFailure("IImportConfigurationFilesApi is not available. " //$NON-NLS-1$
                + "Required EDT plugin com._1c.g5.v8.dt.cli.api is not installed.", null); //$NON-NLS-1$
        }

        IImportLifecycle effectiveLifecycle = request.lifecycle;
        if (effectiveLifecycle == null)
        {
            // Resolved BEFORE the import, not after: a missing lifecycle service would
            // otherwise be discovered with the project already created and unstartable.
            String missing = missingLifecycleServiceMessage();
            if (missing != null)
            {
                throw new MarkedFailure(missing, null);
            }
            effectiveLifecycle = platformLifecycle();
        }

        recheckSources(request);
        // Read in the job, right before the import: the folder may have been replaced while the job was queued.
        var dump = BinaryToXmlConverter.inspectDump(request.importPath);
        request.kind = dump.kind();
        String missingRoot = ProjectImportValidation.missingRootError(request.importPath, request.kind);
        if (missingRoot != null)
        {
            throw new MarkedFailure(missingRoot, null);
        }
        if (request.runtimeVersion == null)
        {
            String refusal = ProjectImportValidation.derivedRuntimeError(request.importPath, dump,
                request.runner::runtimeVersions);
            if (refusal != null)
            {
                throw new MarkedFailure(refusal, null);
            }
        }

        // Immediately before the import: a cancellation that won until now leaves no project.
        if (!progress.tryCommit())
        {
            throw new MarkedFailure("The job ended before the project was created. No project " //$NON-NLS-1$
                + "was created.", null); //$NON-NLS-1$
        }

        marker.set(ImportJobAnswers.MARKER_UNKNOWN);
        progress.add("Importing XML files into new project " + projectName + "."); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            request.runner.runImport(api, request.importPath, projectName, location, request.runtimeVersion,
                request.baseProjectName);
        }
        catch (Exception e) // NOSONAR the CLI API is reached by reflection
        {
            throw importFailure(e, projectName, location);
        }
        marker.set(ImportJobAnswers.MARKER_COMMITTED);

        IProject project = ProjectContext.of(projectName).project();
        if (!effectiveLifecycle.projectExists(project))
        {
            // The API returned normally, so something WAS done; there is simply no project to
            // report on. Staying silent here (as the old refresh helper did) told the caller
            // "success" about a project that does not exist.
            throw new MarkedFailure("The import of '" + projectName + "' from " + request.importPath //$NON-NLS-1$ //$NON-NLS-2$
                + (location == null ? "" : " into " + ProjectLocation.shown(location)) //$NON-NLS-1$ //$NON-NLS-2$
                + " returned without an error, but the workspace holds no project of that name, " //$NON-NLS-1$
                + "so there is nothing to start and nothing to report on. Check the EDT error " //$NON-NLS-1$
                + "log, then retry the import.", ImportJobAnswers.MARKER_COMMITTED); //$NON-NLS-1$
        }
        progress.add("Refreshing the workspace, starting project " + projectName //$NON-NLS-1$
            + " and waiting until EDT has started it."); //$NON-NLS-1$
        StartOutcome outcome = startImportedProject(project, projectName, effectiveLifecycle,
            request.startBudgetMs);
        String startFailure = startFailureMessage(projectName, outcome);
        if (startFailure != null)
        {
            throw new MarkedFailure(startFailure, ImportJobAnswers.MARKER_COMMITTED);
        }
        return renderImportAnswer(projectName, request.importPath, request.outsideWorkspace, outcome,
            request.startBudgetMs, ProjectLocation.actual(project), request.kind);
    }

    /** The {@code dumpKind} value of the answer, or {@code null} when the kind is not known. */
    static String dumpKindKey(BinaryToXmlConverter.DumpKind kind)
    {
        if (kind == null)
        {
            return null;
        }
        switch (kind)
        {
            case CONFIGURATION:
                return "configuration"; //$NON-NLS-1$
            case EXTENSION:
                return "extension"; //$NON-NLS-1$
            case EXTERNAL:
                return "externalObjects"; //$NON-NLS-1$
            default:
                return null;
        }
    }

    private static String dumpKindTitle(BinaryToXmlConverter.DumpKind kind)
    {
        if (kind == BinaryToXmlConverter.DumpKind.EXTENSION)
        {
            return "Extension"; //$NON-NLS-1$
        }
        return kind == BinaryToXmlConverter.DumpKind.EXTERNAL ? "External objects" : "Configuration"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Fails the job when, since the call was admitted, the name was taken or the location became unusable. */
    private static void recheckDestination(String projectName, Path location) throws MarkedFailure
    {
        // The name was free when the call came; the job may have waited in the queue since.
        IProject existing = WorkspacePaths.existingProjectVariant(projectName);
        if (existing != null)
        {
            throw new MarkedFailure(existingProjectMessage(projectName, existing,
                existingProjectError(projectName), IMPORT_REQUIRES_NEW_NAME, location), null);
        }
        if (location != null)
        {
            String locationProblem = ProjectLocation.validate(projectName, location);
            if (locationProblem != null)
            {
                throw new MarkedFailure(locationProblem, null);
            }
        }
    }

    /** Fails the job when the dump folder or the base project went away while the job was queued. */
    private static void recheckSources(ImportRequest request) throws MarkedFailure
    {
        // The job may have waited in the queue: the dump and the base project can have changed.
        if (!Files.isDirectory(request.importPath))
        {
            throw new MarkedFailure("importPath is no longer a directory: " + request.importPath //$NON-NLS-1$
                + ". No project was created.", null); //$NON-NLS-1$
        }
        if (request.baseProjectName != null)
        {
            IProject base = ProjectContext.of(request.baseProjectName).project();
            if (base == null || !base.exists() || !base.isOpen())
            {
                throw new MarkedFailure("Base project '" + request.baseProjectName //$NON-NLS-1$
                    + "' no longer exists or is closed. No project was created.", null); //$NON-NLS-1$
            }
        }
    }

    /** The job's failure for an import call that threw, marked by whether the project now exists. */
    private static MarkedFailure importFailure(Exception e, String projectName, Path location)
    {
        String message = CliReflectionErrors.toErrorMessage(e, IMPORT_2, "CLI"); //$NON-NLS-1$
        if (location != null)
        {
            message += " Check the destination folder '" + ProjectLocation.shown(location) + "' before retrying."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        IProject created = ProjectContext.of(projectName).project();
        // Derived from the workspace after the failure: the import may have created the project.
        return new MarkedFailure(message, created != null && created.exists()
            ? ImportJobAnswers.MARKER_COMMITTED : ImportJobAnswers.MARKER_UNKNOWN);
    }

    private static String existingProjectError(String projectName)
    {
        return "Project already exists in workspace: " + projectName + ". " + IMPORT_REQUIRES_NEW_NAME; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The name, requested location, start time and, once known, the job of an import. */
    static final class ImportClaim
    {
        final String projectName;
        final Path location;
        final long startedAt;
        private final AtomicReference<BackgroundJobs> jobs = new AtomicReference<>();
        private volatile String jobId;
        private volatile String owningTool;

        ImportClaim(String projectName, Path location, long startedAt)
        {
            this.projectName = projectName;
            this.location = location;
            this.startedAt = startedAt;
        }

        /** @return the id of the job that runs this import, or {@code null} when it has none */
        String jobId()
        {
            return jobId;
        }

        void attach(BackgroundJobs registry, JobSnapshot job)
        {
            jobs.set(registry);
            jobId = job.getId();
            owningTool = job.getOwningTool();
        }

        /** @return whether {@code create_project} holds this claim: it makes its projects under the same names */
        boolean isCreation()
        {
            return CreateProjectTool.NAME.equals(owningTool);
        }

        /**
         * A claim whose job no longer holds anything is a leftover: the work was cancelled while
         * it queued, so the {@code finally} that releases the claim never ran. Uses the registry's
         * own admission rule.
         */
        boolean isStale()
        {
            BackgroundJobs registry = jobs.get();
            String id = jobId;
            if (registry == null || id == null)
            {
                return false;
            }
            JobSnapshot job = registry.get(id);
            return job == null || !job.isClaimed() && !job.isSlotHeld();
        }
    }

    /** The outcome of {@link #startClaimedImport}: the import already running, or the started job. */
    static final class StartedImport
    {
        final ImportClaim running;
        final JobSnapshot job;

        StartedImport(ImportClaim running, JobSnapshot job)
        {
            this.running = running;
            this.job = job;
        }
    }

    /**
     * Claims the project name in the registry shared by both import tools.
     *
     * @param projectName the project the caller wants to create
     * @param location the explicit destination, or null for the default
     * @return the running import, or null when the claim was taken
     */
    static ImportClaim tryClaimImport(String projectName, Path location)
    {
        return tryClaimImport(projectName, location, WorkspacePaths.projectFoldersAreCaseSensitive());
    }

    static ImportClaim tryClaimImport(String projectName)
    {
        return tryClaimImport(projectName, null);
    }

    /** Deterministic case-rule seam; scanning and insertion must be one atomic operation. */
    static ImportClaim tryClaimImport(String projectName, Path location, boolean caseSensitive)
    {
        synchronized (IMPORTS_IN_FLIGHT)
        {
            ImportClaim running = findRunning(projectName, location, caseSensitive);
            if (running == null)
            {
                IMPORTS_IN_FLIGHT.put(projectName, new ImportClaim(projectName, location, System.currentTimeMillis()));
            }
            return running;
        }
    }

    /**
     * Claims the name and starts the import's job as ONE step under the registry monitor, so a
     * concurrent import of the same name is refused with this job's id and never sees a claim
     * without it.
     *
     * @param projectName the project the caller wants to create
     * @param location the explicit destination, or null for the default
     * @param jobs the registry the job runs in
     * @param starter starts the job; a failure releases the claim
     * @return the running import when the name is taken, otherwise the started job
     */
    static StartedImport startClaimedImport(String projectName, Path location, BackgroundJobs jobs,
        Supplier<JobSnapshot> starter)
    {
        synchronized (IMPORTS_IN_FLIGHT)
        {
            ImportClaim running = findRunning(projectName, location, WorkspacePaths.projectFoldersAreCaseSensitive());
            if (running != null)
            {
                return new StartedImport(running, null);
            }
            ImportClaim claim = new ImportClaim(projectName, location, System.currentTimeMillis());
            IMPORTS_IN_FLIGHT.put(projectName, claim);
            try
            {
                JobSnapshot job = starter.get();
                claim.attach(jobs, job);
                return new StartedImport(null, job);
            }
            catch (RuntimeException e)
            {
                IMPORTS_IN_FLIGHT.remove(projectName);
                throw e;
            }
        }
    }

    /** Called only while holding the registry monitor; drops leftover claims first. */
    private static ImportClaim findRunning(String projectName, Path location, boolean caseSensitive)
    {
        IMPORTS_IN_FLIGHT.values().removeIf(ImportClaim::isStale);
        // Eclipse names distinguish case, but the CLI's <root>/<name> folders may not.
        // Compare them with Eclipse's own rule while retaining the claimant's exact key.
        ImportClaim running = findImport(projectName, caseSensitive);
        return running != null ? running : findOverlappingImport(projectName, location);
    }

    /** Called only while holding the registry monitor. */
    private static ImportClaim findImport(String projectName, boolean caseSensitive)
    {
        for (ImportClaim claim : IMPORTS_IN_FLIGHT.values())
        {
            if (WorkspacePaths.sameProjectFolder(projectName, claim.projectName, caseSensitive))
            {
                return claim;
            }
        }
        return null;
    }

    /** An explicit destination must not contain or lie inside a running import's folder. Holds the registry monitor. */
    private static ImportClaim findOverlappingImport(String projectName, Path location)
    {
        Path folder = ProjectLocation.effectiveFolder(projectName, location);
        for (ImportClaim claim : IMPORTS_IN_FLIGHT.values())
        {
            Path running = ProjectLocation.effectiveFolder(claim.projectName, claim.location);
            if ((location != null || claim.location != null) && folder != null && running != null
                && WorkspacePaths.realOverlap(folder, running))
            {
                return claim;
            }
        }
        return null;
    }

    /**
     * @param projectName a project name
     * @return the running import with this folder identity, or {@code null} when none runs
     */
    static ImportClaim importClaimedAt(String projectName)
    {
        synchronized (IMPORTS_IN_FLIGHT)
        {
            IMPORTS_IN_FLIGHT.values().removeIf(ImportClaim::isStale);
            return findImport(projectName, WorkspacePaths.projectFoldersAreCaseSensitive());
        }
    }

    /** @param projectName the exact name claimed by {@link #tryClaimImport(String, Path)} */
    static void releaseImport(String projectName)
    {
        synchronized (IMPORTS_IN_FLIGHT)
        {
            IMPORTS_IN_FLIGHT.remove(projectName);
        }
    }

    /**
     * @param projectName the requested project name
     * @param claim the import already running into that folder
     * @return the refusal for a second import into the same folder
     */
    static String importInProgressMessage(String projectName, ImportClaim claim)
    {
        return importInProgressMessage(projectName, null, claim);
    }

    static String importInProgressMessage(String projectName, Path location, ImportClaim claim)
    {
        String message = importInProgressBase(projectName, location, claim);
        String jobId = claim.jobId();
        return jobId == null ? message : message + " It runs as background job `" + jobId //$NON-NLS-1$
            + "`: poll get_job_status with that jobId."; //$NON-NLS-1$
    }

    private static String importInProgressBase(String projectName, Path location, ImportClaim claim)
    {
        long seconds = Math.max(0L, (System.currentTimeMillis() - claim.startedAt) / 1000L);
        String running = (claim.isCreation() ? "The creation of project `" : "An import into project `") //$NON-NLS-1$ //$NON-NLS-2$
            + claim.projectName
            + "` is already in progress (started " + seconds //$NON-NLS-1$
            + (seconds == 1 ? " second ago)" : " seconds ago)"); //$NON-NLS-1$ //$NON-NLS-2$
        if (location != null || claim.location != null)
        {
            String conflict;
            if (WorkspacePaths.sameProjectFolder(projectName, claim.projectName))
            {
                conflict = "The name '" + projectName + "' is reserved. "; //$NON-NLS-1$ //$NON-NLS-2$
            }
            else
            {
                String overlapping = location != null ? "Your folder " + ProjectLocation.shown(location) //$NON-NLS-1$
                    : "The workspace folder of project '" + projectName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
                conflict = overlapping + " overlaps its folder. "; //$NON-NLS-1$
            }
            return running + ". " + conflict //$NON-NLS-1$
                + "Wait for it to finish, then check list_projects before retrying."; //$NON-NLS-1$
        }
        if (claim.isCreation())
        {
            return running + ". Wait for it to finish, then check list_projects before retrying."; //$NON-NLS-1$
        }
        if (projectName.equals(claim.projectName))
        {
            return running + ". Wait for it to finish, then poll `list_projects`; do not retry the import - a " //$NON-NLS-1$
                + "second import of the same name races the first and can destroy both."; //$NON-NLS-1$
        }
        return running + ", and `" + projectName + "` differs from it only by letter case: on this " //$NON-NLS-1$ //$NON-NLS-2$
            + "case-insensitive file system both would use the same workspace folder. " //$NON-NLS-1$
            + "Wait for it to finish, then poll `list_projects`; do not retry the import - a " //$NON-NLS-1$
            + "second import into that folder races the first and can destroy both."; //$NON-NLS-1$
    }

    /**
     * Both tools keep their existing exact-name refusal and share the case-variant explanation.
     *
     * <p>An existing project need not live in its default folder: one imported from a git clone
     * lives in the clone. Eclipse refuses the case variant anyway, because its CASE_VARIANT_EXISTS
     * check compares the resource tree, not locations. So the explanation states that rule, and
     * names the shared workspace folder only when the existing project really is there.
     *
     * @param projectName the requested project name
     * @param existing the existing project with the same name or a case variant of it
     * @param exactMessage the site's refusal when the names are equal
     * @param variantTail the site's own advice or fact, appended to the case-variant refusal
     * @return the refusal to return
     */
    static String existingProjectMessage(String projectName, IProject existing, String exactMessage, String variantTail)
    {
        return existingProjectMessage(projectName, existing, exactMessage, variantTail, null);
    }

    static String existingProjectMessage(String projectName, IProject existing, String exactMessage,
        String variantTail, Path location)
    {
        if (projectName.equals(existing.getName()))
        {
            return exactMessage;
        }
        return "Project `" + existing.getName() + "` already exists in workspace, and `" + projectName //$NON-NLS-1$ //$NON-NLS-2$
            + "` differs from it only by letter case: on this case-insensitive file system Eclipse treats " //$NON-NLS-1$
            + "project names that differ only by letter case as one resource and refuses to create the " //$NON-NLS-1$
            + "second one. " + existingLocationSentence(existing, location) + variantTail; //$NON-NLS-1$
    }

    /** Says whether both share the default folder, else where the existing one lies, without a location. */
    private static String existingLocationSentence(IProject existing, Path requestedLocation)
    {
        IPath location = existing.getLocation();
        if (location == null)
        {
            return ""; //$NON-NLS-1$
        }
        Path actual = location.toFile().toPath().normalize();
        Path requestedFolder = ProjectLocation.effectiveFolder(existing.getName(), requestedLocation);
        if (requestedLocation == null && requestedFolder != null && actual.equals(requestedFolder.normalize()))
        {
            return "Both would use the same workspace folder. "; //$NON-NLS-1$
        }
        return ProjectLocation.PLACEMENT_EXTERNAL.equals(ProjectLocation.placement(location))
            ? "The existing project is located outside the workspace folder. " //$NON-NLS-1$
            : "The existing project is located in the workspace folder. "; //$NON-NLS-1$
    }

    /**
     * @param projectName the imported project name
     * @param outcome what the post-import step observed
     * @return the failure for an outcome that left no start of ours running, otherwise {@code null}
     */
    static String startFailureMessage(String projectName, StartOutcome outcome)
    {
        if (outcome.phase == StartPhase.REFRESH_FAILED)
        {
            // No start request was ever issued, so "poll list_projects until ready" is not a
            // recovery here - only the manual close/reopen is. The latch WAS released on this
            // path (see refresh()), so EDT's own watchdog may still start the project, and that is
            // stated as the secondary possibility it is, not as the thing to wait for.
            return THE_XML_FILES_WERE_IMPORTED + projectName
                + "', but the workspace refresh failed before any start was requested: " //$NON-NLS-1$
                + PlatformFailures.describe(outcome.failure)
                + ". The project exists on disk and its name is taken, so do NOT re-import it; " //$NON-NLS-1$
                + "close and reopen the project in EDT to start it. " + LATCH_RELEASED_HINT; //$NON-NLS-1$
        }
        if (outcome.phase == StartPhase.FAILED)
        {
            return THE_XML_FILES_WERE_IMPORTED + projectName
                + "', but EDT could not be asked to start it: " //$NON-NLS-1$
                + PlatformFailures.describe(outcome.failure)
                + ". The project exists on disk and its name is taken, so do NOT re-run the " //$NON-NLS-1$
                + "import; poll `list_projects` until it reports `ready`, and if it never does, " //$NON-NLS-1$
                + "close and reopen the project in EDT."; //$NON-NLS-1$
        }
        if (outcome.phase == StartPhase.NOT_SCHEDULED)
        {
            // No start was ever requested here either, and the latch WAS released (see
            // abandonTheStep): the same shape as REFRESH_FAILED - the manual
            // recovery first, the watchdog as the secondary possibility.
            return THE_XML_FILES_WERE_IMPORTED + projectName
                + "', but the start could not be scheduled: EDT's job scheduler never ran it, so " //$NON-NLS-1$
                + "nothing has asked EDT to start the project. The project exists on disk and " //$NON-NLS-1$
                + "its name is taken, so do NOT re-import it; close and reopen the project in " //$NON-NLS-1$
                + "EDT to start it. " + LATCH_RELEASED_HINT; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Renders the answer for one observed post-import outcome.
     *
     * <p>Separate from the step that produces the outcome so every one of the seven
     * {@link StartPhase}s the step can end in is exercisable headless - including the three that a
     * live run only reaches by missing a five-minute deadline.
     *
     * @param projectName the imported project name
     * @param importPath the normalized source directory
     * @param outsideWorkspace whether {@code importPath} lies outside the EDT workspace
     * @param outcome what the post-import step observed
     * @param startBudgetMs the budget the wait was given, in milliseconds
     * @return the MARKDOWN answer, or an error JSON marked as "after mutation"
     */
    static String renderImportAnswer(String projectName, Path importPath, boolean outsideWorkspace,
        StartOutcome outcome, long startBudgetMs)
    {
        return renderImportAnswer(projectName, importPath, outsideWorkspace, outcome, startBudgetMs, null);
    }

    /** Package-visible for tests: the project folder is reported by placement only. */
    static String renderImportAnswer(String projectName, Path importPath, boolean outsideWorkspace,
        StartOutcome outcome, long startBudgetMs, IPath path)
    {
        return renderImportAnswer(projectName, importPath, outsideWorkspace, outcome, startBudgetMs, path, null);
    }

    /** The answer naming what the dump was: a main configuration, an extension or external objects. */
    static String renderImportAnswer(String projectName, Path importPath, boolean outsideWorkspace,
        StartOutcome outcome, long startBudgetMs, IPath path, BinaryToXmlConverter.DumpKind kind)
    {
        long budgetSeconds = startBudgetMs / 1000L;
        String failure = startFailureMessage(projectName, outcome);
        if (failure != null)
        {
            return MutationMarkers.markErrorAfterMutation(ToolResult.error(failure).toJson());
        }

        // Action result: status + the source path, the created project name and the state EDT
        // left it in. There is no round-trip ID, machine-structured position, declared
        // outputSchema, or UI-bound payload here, so MARKDOWN is the right format
        // (see the "Response format policy" in docs/output-formats.md / edt-mcp-tool-conventions).
        boolean ready = outcome.phase == StartPhase.STARTED;
        FrontMatter fm = FrontMatter.create()
            .put("tool", NAME) //$NON-NLS-1$
            .put("status", "success") //$NON-NLS-1$ //$NON-NLS-2$
            .put(McpKeys.PROJECT, projectName)
            .put(KEY_IMPORT_PATH, AllowedRoots.displayOr(importPath, String.valueOf(importPath.getFileName())))
            .put("state", ready ? "ready" : "importing") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put("projectReady", ready); //$NON-NLS-1$
        if (!ready)
        {
            fm.put("startWaitSeconds", budgetSeconds); //$NON-NLS-1$
        }
        if (outsideWorkspace)
        {
            fm.put("outsideWorkspace", true); //$NON-NLS-1$
        }
        String kindKey = dumpKindKey(kind);
        if (kindKey != null)
        {
            fm.put("dumpKind", kindKey); //$NON-NLS-1$
        }

        StringBuilder body = new StringBuilder();
        body.append("# ").append(dumpKindTitle(kind)).append(" imported from XML files\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        body.append("- Project: ").append(projectName).append('\n'); //$NON-NLS-1$
        if (path != null)
        {
            String placement = ProjectLocation.placement(path);
            fm.put(ProjectLocation.KEY_PLACEMENT, placement);
            body.append("- Placement: ").append(placement).append('\n'); //$NON-NLS-1$
            String advice = ProjectLocation.externalDeleteAdvice(path);
            if (!advice.isEmpty())
            {
                body.append("- ").append(advice).append('\n'); //$NON-NLS-1$
            }
        }
        body.append("- Import path: ").append(importPath).append('\n'); //$NON-NLS-1$
        if (ready)
        {
            body.append("- Project state: EDT has started this project. `list_projects` may " //$NON-NLS-1$
                + "still report it `building` for a short while, until EDT finishes computing " //$NON-NLS-1$
                + "its derived data.\n"); //$NON-NLS-1$
        }
        else if (outcome.phase == StartPhase.REFRESHING)
        {
            body.append("- Project state: after ").append(budgetSeconds) //$NON-NLS-1$
                .append(" seconds the workspace refresh of the imported files was STILL running, ") //$NON-NLS-1$
                .append("so the start request has not been issued yet. That refresh keeps running ") //$NON-NLS-1$
                .append("in the background and issues the start request when it finishes. Poll ") //$NON-NLS-1$
                .append("`list_projects` until this project reports `ready`; if it never does, ") //$NON-NLS-1$
                .append("close and reopen the project in EDT. Do not repeat the import.\n"); //$NON-NLS-1$
        }
        else if (outcome.phase == StartPhase.START_REQUESTED)
        {
            body.append("- Project state: the start request was handed to EDT after the workspace ") //$NON-NLS-1$
                .append("refresh finished, and EDT had still not returned from it after ") //$NON-NLS-1$
                .append(budgetSeconds).append(" seconds. The import itself is done and the files ") //$NON-NLS-1$
                .append("are on disk. Poll `list_projects` until this project reports `ready` ") //$NON-NLS-1$
                .append("before calling model tools on it, and do not repeat the import.\n"); //$NON-NLS-1$
        }
        else
        {
            // START_ISSUED: the request returned (or the project was already started) and the
            // wait for isStarted ran out.
            body.append("- Project state: the start request was issued and EDT is still starting ") //$NON-NLS-1$
                .append("this project - it had not finished after ").append(budgetSeconds) //$NON-NLS-1$
                .append(" seconds. The import itself is done and the files are on disk. Poll ") //$NON-NLS-1$
                .append("`list_projects` until this project reports `ready` before calling model ") //$NON-NLS-1$
                .append("tools on it, and do not repeat the import.\n"); //$NON-NLS-1$
        }
        if (outsideWorkspace)
        {
            body.append('\n')
                .append("> Note: importPath is outside the EDT workspace; ") //$NON-NLS-1$
                .append("ensure the caller is trusted.\n"); //$NON-NLS-1$
        }

        return fm.wrapContent(body.toString());
    }

    /**
     * The post-import lifecycle step on the production job scheduler.
     *
     * @param project the imported project
     * @param projectName the imported project name, for the job label
     * @param lifecycle the platform lifecycle to drive
     * @param budgetMs how long to wait for the start, in milliseconds
     * @return what was observed
     * @see #startImportedProject(IProject, String, IImportLifecycle, long, BoundedJob.IJobScheduler)
     */
    static StartOutcome startImportedProject(IProject project, String projectName,
        IImportLifecycle lifecycle, long budgetMs)
    {
        return startImportedProject(project, projectName, lifecycle, budgetMs, McpJobs::schedule);
    }

    /**
     * The post-import lifecycle step, with the platform injected so a headless test can drive it.
     *
     * <p>Order is load-bearing and is what the pins protect: the workspace refresh the CLI API
     * disabled happens FIRST, so the start sees the imported files rather than an empty tree; and
     * the start request is issued ONLY for a project EDT has not started, because
     * {@code startWorkspaceProjects} begins by STOPPING the contexts of dependent projects.
     * {@code permitImport} is deliberately absent from this path - see the class javadoc - and is
     * called only when no start of ours is coming: the refresh or the start request itself threw,
     * or the step was abandoned before it started ({@link #abandonTheStep}: the bounded job never
     * entered it, or scheduling it threw).
     *
     * <p>All of it runs inside a {@link BoundedJob}, because
     * {@code refreshLocal(DEPTH_INFINITE)} over a large configuration and
     * {@code startWorkspaceProjects} are both minutes of platform work that must never hold the
     * MCP dispatcher thread.
     *
     * <p><b>But the deadline must not CANCEL that work.</b> {@link BoundedJob} cancels the job on
     * expiry, which only sets its monitor's flag - the body keeps running - so a platform call
     * that polls the monitor would unwind with {@code OperationCanceledException} and the steps
     * behind it would never run at all. On a large dump the refresh alone can outlive the budget,
     * and cancelling it there would mean the start request is never issued while the answer still
     * tells the caller to wait for a project that will never start: issue #647, reinstated and
     * hidden. The platform calls therefore receive a monitor that never reports cancellation, and
     * ONLY the poll loop is bounded; the job runs the refresh and the start to completion in the
     * background. What the answer says is decided by how far the step had got
     * ({@link StartPhase}), not by how the wait ended - and the phase is advanced when a platform
     * call is ENTERED, not when it returns, because either call can be the one still running at
     * the deadline.
     *
     * <p>A failure the step raises AFTER the deadline has nowhere to go: the caller has already
     * been answered {@code state: importing} and told to poll, and {@link BoundedJob} never reads
     * its failure holder on that path. It is therefore logged from the job thread itself - with
     * the project and the step it failed in - and rethrown unchanged. Before the deadline nothing
     * is logged: the failure reaches the caller as the {@link StartPhase#FAILED} /
     * {@link StartPhase#REFRESH_FAILED} verdict, which is the caller's to act on.
     *
     * @param project the imported project
     * @param projectName the imported project name, for the job label
     * @param lifecycle the platform lifecycle to drive
     * @param budgetMs how long to wait for the start, in milliseconds
     * @param scheduler what hands the bounded job to the job manager; production passes
     *     {@code McpJobs::schedule}, a test may hold the job back to produce a start that never
     *     runs
     * @return what was observed
     */
    static StartOutcome startImportedProject(IProject project, String projectName,
        IImportLifecycle lifecycle, long budgetMs, BoundedJob.IJobScheduler scheduler)
    {
        AtomicReference<StartPhase> phase = new AtomicReference<>(StartPhase.REFRESHING);
        // Set the moment the refresh returned: a failure raised while it is still false came from
        // the refresh, so no start request was ever issued (see REFRESH_FAILED).
        AtomicBoolean refreshDone = new AtomicBoolean();
        // Who owns the post-import step: the job body, or the caller abandoning it. Claimed ONCE,
        // by whichever gets there first - see abandonTheStep.
        AtomicBoolean stepClaimed = new AtomicBoolean();
        // Set the moment this call stops waiting, however it stops: from then on a failure the
        // body raises reaches nobody unless the body logs it.
        AtomicBoolean callerStoppedWaiting = new AtomicBoolean();
        StepState state = new StepState(phase, refreshDone, stepClaimed, callerStoppedWaiting);
        BoundedJob.Result result;
        try
        {
            result = BoundedJob.run(NAME + ": start " + projectName, budgetMs, //$NON-NLS-1$
                monitor -> runTheStep(project, projectName, lifecycle, budgetMs, monitor, state),
                null, scheduler);
        }
        catch (RuntimeException e)
        {
            callerStoppedWaiting.set(true);
            // BoundedJob rethrows a scheduling failure without a Result. The import has already
            // happened, so leaving here would leave the latch blocked for the whole workspace.
            StartOutcome abandoned = abandonTheStep(project, projectName, lifecycle, stepClaimed);
            if (abandoned == null)
            {
                // The body claimed the step after all: it is running and owns the latch.
                throw e;
            }
            Log.error(NAME + THE_POST_IMPORT_START_OF + projectName
                + "' could not be scheduled; the step was abandoned and releasing the import " //$NON-NLS-1$
                + "latch was attempted.", e); //$NON-NLS-1$
            return abandoned;
        }
        callerStoppedWaiting.set(true);
        return concludeTheStep(project, projectName, lifecycle, result.getOutcome(),
            result.getFailure(), state);
    }

    /**
     * Decides what the post-import step observed once the bounded wait has ended: a step the
     * body may not have entered is abandoned if the caller can still claim it, and otherwise the
     * answer is how far the body got.
     *
     * <p>Separate from {@link #startImportedProject} so every wait outcome can be decided
     * headless. One of them has no deterministic route through the scheduler seam: a
     * {@code TIMED_OUT} whose cancelled job a worker held in {@code ABOUT_TO_RUN} past
     * {@link BoundedJob}'s grace, the body never entered. Holding a worker there takes a job
     * listener that blocks, and the platform answers one by logging a possible deadlock and
     * delivering job events unserialised for the rest of the JVM - so that case is pinned here,
     * at the decision, and not end to end.
     *
     * @param project the imported project
     * @param projectName the imported project name, for the log line
     * @param lifecycle the platform lifecycle to drive
     * @param runOutcome how the bounded wait ended
     * @param runFailure what the bounded run reported as its failure, or {@code null}
     * @param state the step's phase, refresh flag and ownership token, shared with the job body
     * @return what was observed
     */
    static StartOutcome concludeTheStep(IProject project, String projectName,
        IImportLifecycle lifecycle, BoundedJob.Outcome runOutcome, Throwable runFailure, StepState state)
    {
        if (mayNotHaveEnteredTheWork(runOutcome))
        {
            // Every outcome but COMPLETED may have left the body unentered - NOT_RUN from a
            // suspended job manager, TIMED_OUT_BEFORE_START, a TIMED_OUT whose cancelled job the
            // worker still held past BoundedJob's grace, an INTERRUPTED wait - and none of them
            // proves it will stay so. The claim decides: won, the body can never act and the
            // latch is released; lost, the body is running and owns the step.
            StartOutcome abandoned = abandonTheStep(project, projectName, lifecycle, state.stepClaimed());
            if (abandoned != null)
            {
                return abandoned;
            }
        }
        // Only a COMPLETED run hands over the body's own failure. An INTERRUPTED one carries the
        // interruption of THIS wait, not a failure of the step - which is still running and owns
        // the latch - so it must not be rendered as a failed refresh whose latch "was released".
        Throwable failure = runOutcome == BoundedJob.Outcome.COMPLETED ? runFailure : null;
        if (failure != null)
        {
            return new StartOutcome(
                state.refreshDone().get() ? StartPhase.FAILED : StartPhase.REFRESH_FAILED, failure);
        }
        // Asked again on the calling thread: whether the project is usable is a fact about EDT
        // now, not about how this wait ended.
        if (lifecycle.isStarted(project) && lifecycle.hasDtProject(project))
        {
            return new StartOutcome(StartPhase.STARTED, null);
        }
        return new StartOutcome(state.phase().get(), null);
    }

    /**
     * The body of the bounded post-import job: refresh, start request, poll.
     *
     * <p>The poll carries its OWN deadline, {@code budgetMs} from the moment the body began, as
     * well as the monitor: a body that runs late - queued behind a suspended job manager while
     * the caller gave up waiting, then claiming the step first on resume - has a monitor that
     * {@link BoundedJob} never cancels, and would otherwise poll for ever.
     *
     * @param project the imported project
     * @param projectName the imported project name, for the late-failure log line
     * @param lifecycle the platform lifecycle to drive
     * @param budgetMs the wait the caller was given; also the poll's own bound
     * @param monitor the job's own monitor, cancelled by {@link BoundedJob} at the deadline
     * @param state the step's phase and refresh flag, advanced here, the ownership token shared with
     *     the caller, and whether the caller has stopped waiting: a failure raised after that is
     *     logged here, because nobody else will ever see it
     * @throws Exception whatever the platform raised, rethrown unchanged
     */
    static void runTheStep(IProject project, String projectName, IImportLifecycle lifecycle,
        long budgetMs, IProgressMonitor monitor, StepState state)
        throws Exception
    {
        AtomicReference<StartPhase> phase = state.phase();
        AtomicBoolean refreshDone = state.refreshDone();
        if (!state.stepClaimed().compareAndSet(false, true))
        {
            // The caller gave up on this job before it ran and released the latch: a start
            // issued now would compete with the one EDT's watchdog may already be making.
            return;
        }
        long pollDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        try
        {
            IProgressMonitor platformMonitor = new UncancellableMonitor(monitor);
            refresh(project, lifecycle, platformMonitor);
            refreshDone.set(true);
            // Advanced BEFORE the start request is handed to EDT, not when it returns:
            // startWorkspaceProjects can outlive the budget on its own, and the answer
            // composed at the deadline must not then blame a refresh that has finished.
            phase.set(StartPhase.START_REQUESTED);
            issueStart(project, lifecycle, platformMonitor);
            phase.set(StartPhase.START_ISSUED);
            // Until the project is READY, not merely started: STARTED needs the DtProject too,
            // and a loop that stopped at isStarted would answer 'importing' milliseconds later
            // while claiming the whole budget ran out.
            pollUntilReady(project, lifecycle, pollDeadline, monitor::isCanceled);
        }
        catch (Throwable t) // NOSONAR rethrown unchanged; caught only to log the late case
        {
            // BoundedJob cancels the job's monitor exactly when the deadline elapses (or the
            // wait is interrupted); the caller marks when it stopped waiting, which also covers a
            // body that runs after a wait BoundedJob never cancelled. Either way, a failure
            // raised now is one the caller will never hear about otherwise.
            if (monitor.isCanceled() || state.callerStoppedWaiting().get())
            {
                Log.error(
                    lateFailureMessage(projectName, refreshDone.get(), phase.get(), budgetMs), t);
            }
            throw t;
        }
    }

    /**
     * Polls until EDT reports the project started AND knows its DtProject, the deadline passes,
     * or the caller cancels. Shared with {@code import_existing_project}, whose project needs no
     * start request of ours: opening it is what makes EDT start it.
     *
     * @param project the project to watch
     * @param lifecycle the platform lifecycle to ask
     * @param deadlineNanos the {@link System#nanoTime()} value at which to stop waiting
     * @param cancelled whether the wait has been cancelled
     * @return {@code true} when the project is ready, {@code false} when the wait ended first
     * @throws InterruptedException when the waiting thread is interrupted
     */
    static boolean pollUntilReady(IProject project, IImportLifecycle lifecycle, long deadlineNanos,
        BooleanSupplier cancelled) throws InterruptedException
    {
        while (!cancelled.getAsBoolean() && System.nanoTime() - deadlineNanos < 0)
        {
            if (lifecycle.isStarted(project) && lifecycle.hasDtProject(project))
            {
                return true;
            }
            Thread.sleep(START_POLL_PERIOD_MS);
        }
        return false;
    }

    /**
     * Abandons a post-import step that has not started: claims the step for the caller and, only
     * if that claim succeeds, releases the import latch.
     *
     * <p>Neither {@link BoundedJob.Outcome#NOT_RUN} nor a scheduling failure proves on its own
     * that the job body will never run: with a SUSPENDED job manager {@code join} on a queued job
     * returns at once, the outcome reads {@code NOT_RUN}, and the job still runs on resume. A
     * release made then, followed by our own refresh and start, is exactly the competing start
     * the latch exists to prevent. So the guarantee comes from the ownership token instead: the
     * body claims it as its first statement and does nothing without it, and this claim takes
     * it away. Whoever claims first owns the step; the loser does nothing.
     *
     * @param project the imported project
     * @param projectName the imported project name, for the log line
     * @param lifecycle the platform lifecycle to drive
     * @param stepClaimed the ownership token shared with the job body
     * @return {@link StartPhase#NOT_SCHEDULED} when the caller now owns the step (the body can
     *     never run it, and the latch has been released), or {@code null} when the body claimed
     *     it first - it is running, and the caller must treat the step as still in progress
     */
    static StartOutcome abandonTheStep(IProject project, String projectName,
        IImportLifecycle lifecycle, AtomicBoolean stepClaimed)
    {
        if (!stepClaimed.compareAndSet(false, true))
        {
            return null;
        }
        releaseLatchAfterAStartThatNeverRan(project, projectName, lifecycle);
        return new StartOutcome(StartPhase.NOT_SCHEDULED, null);
    }

    /**
     * Releases the import latch for a post-import step the caller has abandoned before it started.
     *
     * <p>Called only by {@link #abandonTheStep}, after the caller has claimed the step: the job
     * body then never runs its work - no refresh, no start request - and so never releases the
     * latch either, which only the two failure paths ({@link #refresh}, {@link #issueStart})
     * perform. That guarantee is the claim's, not {@link BoundedJob}'s: its {@code NOT_RUN} can
     * be reported for a job that is merely held by a suspended job manager and runs later, and a
     * scheduling failure carries no outcome at all. Left alone, the MANUAL latch the CLI import
     * parked would stand for the rest of the EDT session, and while it stands EDT's watchdog schedules
     * {@code DefaultContextsStartJob} for NO project in the workspace. So this is the third and
     * last release site, and the same class as the other two: no start of ours is coming, the
     * watchdog is the only route left, and the release cannot arm a start that competes with ours
     * because ours was never issued.
     *
     * <p>A release that itself throws does not change the verdict. The answer already sends the
     * caller to close and reopen the project in EDT, which drops the latch on close regardless;
     * the failure is logged so an operator can see why the watchdog did not recover by itself.
     *
     * @param project the imported project
     * @param projectName the imported project name, for the log line
     * @param lifecycle the platform lifecycle to drive
     */
    private static void releaseLatchAfterAStartThatNeverRan(IProject project, String projectName,
        IImportLifecycle lifecycle)
    {
        try
        {
            lifecycle.permitImport(project);
        }
        catch (RuntimeException e)
        {
            Log.error(NAME + THE_POST_IMPORT_START_OF + projectName
                + "' was never scheduled, and releasing the import latch afterwards failed too; " //$NON-NLS-1$
                + "the project stays unstarted - and EDT starts no other project either - until " //$NON-NLS-1$
                + "it is closed and reopened in EDT.", e); //$NON-NLS-1$
        }
    }

    /**
     * Performs the workspace refresh the CLI API disabled, releasing the import latch when it
     * throws.
     *
     * <p>A refresh that fails leaves the project with NO start request issued, and the caller is
     * told exactly that ({@link StartPhase#REFRESH_FAILED}). Releasing the latch here is the same
     * recovery as in {@link #issueStart} and {@link #abandonTheStep}: EDT's
     * own watchdog is then the only route to a started project, and it cannot take it while the
     * latch is blocked.
     *
     * @param project the imported project
     * @param lifecycle the platform lifecycle to drive
     * @param monitor the monitor handed to the platform call
     * @throws CoreException when the platform refuses the refresh
     */
    private static void refresh(IProject project, IImportLifecycle lifecycle,
        IProgressMonitor monitor) throws CoreException
    {
        try
        {
            lifecycle.refreshLocal(project, monitor);
        }
        catch (CoreException | RuntimeException e)
        {
            lifecycle.permitImport(project);
            throw e;
        }
    }

    /**
     * Issues the start request - only for a project EDT has not started yet - releasing the
     * import latch when the request throws.
     *
     * <p>The request is the {@code isStarted} gate AND {@code startWorkspaceProjects}, both inside
     * one guarded block: a gate that throws has issued no start either, so it is the same failure
     * as a start request that throws, and it must release the latch just the same.
     *
     * <p>{@code permitImport} here, in {@link #refresh}'s failure path and in
     * {@link #abandonTheStep} - the three cases in which no start of ours is
     * coming - and nowhere else: EDT's own watchdog is then the only remaining route to a started
     * project, and it cannot take that route while the latch the CLI import parked is still
     * blocked - which also keeps context startup frozen for every OTHER project in the workspace.
     * On the happy path, and on a wait that ran out while our start is still in EDT's hands, the
     * same call would arm a SECOND, competing start (see the class javadoc), so it must not be
     * made there; nor after a failure raised by the poll that FOLLOWS a returned request.
     *
     * @param project the imported project
     * @param lifecycle the platform lifecycle to drive
     * @param monitor the monitor handed to the platform call
     */
    private static void issueStart(IProject project, IImportLifecycle lifecycle,
        IProgressMonitor monitor)
    {
        try
        {
            if (!lifecycle.isStarted(project))
            {
                lifecycle.startWorkspaceProjects(
                    Collections.singletonList(new WorkspaceProjectStartRequest(project,
                        ProjectStartType.CLEAN_IMPORT)),
                    monitor);
            }
        }
        catch (RuntimeException e)
        {
            lifecycle.permitImport(project);
            throw e;
        }
    }

    /**
     * The log line for a post-import failure raised after the caller had already been answered.
     *
     * <p>Names the project and the step it failed in, because that is what an operator reading
     * the EDT log needs to match it to the {@code state: importing} answer the caller got.
     *
     * <p>{@link StartPhase#START_REQUESTED} with the refresh done is the START step - the request
     * itself was in EDT's hands - and shares its text with the instant before the phase advanced;
     * only {@link StartPhase#START_ISSUED} is the wait AFTER the request returned.
     *
     * @param projectName the imported project name
     * @param refreshDone whether the workspace refresh had returned when the failure was raised
     * @param phase how far the step had got
     * @param budgetMs the wait the caller was given, in milliseconds
     * @return the message
     */
    static String lateFailureMessage(String projectName, boolean refreshDone, StartPhase phase,
        long budgetMs)
    {
        String step;
        if (!refreshDone)
        {
            step = "while refreshing the workspace"; //$NON-NLS-1$
        }
        else if (phase == StartPhase.START_ISSUED)
        {
            step = "while waiting for EDT to start it"; //$NON-NLS-1$
        }
        else
        {
            step = "while asking EDT to start it"; //$NON-NLS-1$
        }
        return NAME + THE_POST_IMPORT_START_OF + projectName + "' failed " + step //$NON-NLS-1$
            + ", AFTER the " + (budgetMs / 1000L) + "-second wait had already answered the caller " //$NON-NLS-1$ //$NON-NLS-2$
            + "with 'state: importing'. That answer told the caller to poll list_projects for a " //$NON-NLS-1$
            + "project that may now never start; if it does not, close and reopen the project in " //$NON-NLS-1$
            + "EDT."; //$NON-NLS-1$
    }

    /**
     * Whether a bounded run may have ended with its work not entered - every outcome but
     * {@link BoundedJob.Outcome#COMPLETED}.
     *
     * <p>The gate for TRYING to abandon the step, not the proof that it is safe to. Besides the
     * two outcomes that name it ({@code NOT_RUN}, {@code TIMED_OUT_BEFORE_START}), a
     * {@code TIMED_OUT} can hide a cancelled job the worker still held past BoundedJob's grace,
     * and an {@code INTERRUPTED} wait says nothing about the job at all; conversely a
     * {@code NOT_RUN} job may still be queued behind a suspended job manager and run later. So
     * the answer is decided by the ownership claim in {@link #abandonTheStep}, which the body
     * also takes: only {@code COMPLETED} proves the body ran - and it cannot then be claimed.
     *
     * @param outcome how the bounded run ended
     * @return {@code true} for every outcome except {@code COMPLETED}
     */
    static boolean mayNotHaveEnteredTheWork(BoundedJob.Outcome outcome)
    {
        return outcome != BoundedJob.Outcome.COMPLETED;
    }

    /**
     * Names the platform lifecycle service EDT did not publish.
     *
     * @return {@code null} when every service the post-import start needs is available, otherwise
     *     the error JSON naming the missing one
     */
    static String missingLifecycleServiceError()
    {
        String message = missingLifecycleServiceMessage();
        return message == null ? null : ToolResult.error(message).toJson();
    }

    /**
     * @return {@code null} when every service the post-import start needs is available, otherwise
     *     the refusal naming the missing one
     */
    static String missingLifecycleServiceMessage()
    {
        EdtAccess.Projects activator = EdtAccess.projects();
        if (activator == null || activator.getWorkspaceOrchestrator() == null)
        {
            return unavailableServiceMessage("IWorkspaceOrchestrator"); //$NON-NLS-1$
        }
        if (activator.getDtProjectLifecycleBootstrap() == null)
        {
            return unavailableServiceMessage("IDtProjectResourceLifecycleBootstrap"); //$NON-NLS-1$
        }
        if (activator.getDtProjectManager() == null)
        {
            return unavailableServiceMessage("IDtProjectManager"); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Builds the refusal for a platform service EDT has not published.
     *
     * @param serviceName the missing service
     * @return the refusal text
     */
    private static String unavailableServiceMessage(String serviceName)
    {
        return serviceName + " is not available, so an imported project could " //$NON-NLS-1$
            + "not be started and would sit unusable in the workspace. Nothing was imported. " //$NON-NLS-1$
            + "Wait for EDT to finish starting up and retry."; //$NON-NLS-1$
    }

    /**
     * Binds the post-import step to the live EDT services.
     *
     * @return the lifecycle backed by {@code IWorkspaceOrchestrator},
     *     {@code IDtProjectResourceLifecycleBootstrap} and {@code IDtProjectManager}
     */
    static IImportLifecycle platformLifecycle()
    {
        EdtAccess.Projects activator = EdtAccess.projects();
        IWorkspaceOrchestrator orchestrator = activator.getWorkspaceOrchestrator();
        IDtProjectResourceLifecycleBootstrap bootstrap = activator.getDtProjectLifecycleBootstrap();
        IDtProjectManager dtProjectManager = activator.getDtProjectManager();
        return new IImportLifecycle()
        {
            @Override
            public boolean projectExists(IProject project)
            {
                return project != null && project.exists();
            }

            @Override
            public void refreshLocal(IProject project, IProgressMonitor monitor) throws CoreException
            {
                project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
            }

            @Override
            public void permitImport(IProject project)
            {
                bootstrap.permitImport(project);
            }

            @Override
            public boolean isStarted(IProject project)
            {
                return orchestrator.isStarted(project);
            }

            @Override
            public void startWorkspaceProjects(Collection<WorkspaceProjectStartRequest> requests,
                IProgressMonitor monitor)
            {
                orchestrator.startWorkspaceProjects(requests, monitor);
            }

            @Override
            public boolean hasDtProject(IProject project)
            {
                return dtProjectManager.getDtProject(project) != null;
            }
        };
    }

    /** How far the post-import step had got when the answer was composed. */
    enum StartPhase
    {
        /**
         * The workspace refresh of the imported files is still running, so the start request has
         * not been issued yet. The job keeps running and will issue it.
         */
        REFRESHING,

        /**
         * The workspace refresh has returned and the start request has been handed to EDT (the
         * {@code isStarted} gate, then {@code startWorkspaceProjects} for a project not started
         * yet) but has not returned yet. On a large configuration that call alone can outlive the
         * budget; it keeps running and the poll follows it.
         */
        START_REQUESTED,

        /**
         * The start request was issued (or the project was already started) and EDT has not
         * finished starting the project yet.
         */
        START_ISSUED,

        /** EDT reports the project started AND {@code IDtProjectManager} knows a DtProject. */
        STARTED,

        /**
         * The step raised AFTER the workspace refresh had returned - while asking EDT to start
         * the project, or while waiting for it; {@link StartOutcome#failure} carries what.
         */
        FAILED,

        /**
         * The workspace refresh itself raised, so no start request was ever issued;
         * {@link StartOutcome#failure} carries what. Kept apart from {@link #FAILED} because the
         * recovery differs: with no start requested there is nothing to poll for.
         */
        REFRESH_FAILED,

        /**
         * The step was abandoned before it started - the bounded job never entered its work, or
         * could not be scheduled - and the caller holds the ownership token, so the job body can
         * never run it later: nothing asked EDT to start anything, and nothing of ours will. The
         * one outcome that must not be reported as "still starting". The import latch is
         * released on this path ({@code abandonTheStep}), exactly as after a failed refresh: with
         * no start of ours coming, the watchdog is the only route left.
         */
        NOT_SCHEDULED
    }

    /**
     * The state the post-import step shares between its job body and the caller waiting for it.
     *
     * @param phase how far the step has got, as the job body advanced it
     * @param refreshDone set once the workspace refresh has returned
     * @param stepClaimed the ownership token: whoever claims it first owns the step
     * @param callerStoppedWaiting set once the caller has stopped waiting: a failure the body raises
     *     after that is logged by the body, because nobody else will ever see it
     */
    record StepState(AtomicReference<StartPhase> phase, AtomicBoolean refreshDone, AtomicBoolean stepClaimed,
        AtomicBoolean callerStoppedWaiting)
    {
    }

    /** What the post-import start observed. */
    static final class StartOutcome
    {
        /** How far the step had got. */
        final StartPhase phase;

        /** The failure the step raised, or {@code null} when it raised none. */
        final Throwable failure;

        StartOutcome(StartPhase phase, Throwable failure)
        {
            this.phase = phase;
            this.failure = failure;
        }
    }

    /**
     * A monitor that forwards progress but never reports cancellation.
     *
     * <p>Handed to the platform calls of the post-import step so the bounded wait's deadline
     * cannot abort them. {@link BoundedJob}'s expiry cancels the job, which only flags its
     * monitor; a platform call that polls the flag would unwind and leave the remaining steps
     * undone, while the answer still told the caller to wait. The bound belongs on how long this
     * CALL waits, not on whether EDT finishes the work.
     */
    private static final class UncancellableMonitor implements IProgressMonitor
    {
        private final IProgressMonitor delegate;

        UncancellableMonitor(IProgressMonitor delegate)
        {
            this.delegate = delegate;
        }

        @Override
        public void beginTask(String name, int totalWork)
        {
            delegate.beginTask(name, totalWork);
        }

        @Override
        public void done()
        {
            delegate.done();
        }

        @Override
        public void internalWorked(double work)
        {
            delegate.internalWorked(work);
        }

        @Override
        public boolean isCanceled()
        {
            return false;
        }

        @Override
        public void setCanceled(boolean canceled)
        {
            // Deliberately dropped: the only cancellation this monitor can receive is the
            // deadline's, and honouring it is exactly the defect this class exists to prevent.
        }

        @Override
        public void setTaskName(String name)
        {
            delegate.setTaskName(name);
        }

        @Override
        public void subTask(String name)
        {
            delegate.subTask(name);
        }

        @Override
        public void worked(int work)
        {
            delegate.worked(work);
        }
    }

    /**
     * The import itself, injected so the whole tool - guard, import, post-import contract - can be
     * exercised without an EDT CLI API and without importing anything.
     */
    interface IImportRunner
    {
        /**
         * Resolves the CLI import API.
         *
         * @return the API, or {@code null} when the EDT plugin that provides it is not installed
         */
        Object importApi();

        /** The XML format mapping used by EDT's CLI import. */
        default List<Version> runtimeVersions(String format)
        {
            return ServiceAccess.get(IXmlVersionService.class).getRuntimeVersions(format);
        }

        /**
         * Runs the import. Entering this method is what makes the workspace possibly mutated.
         *
         * @param api the API returned by {@link #importApi()}
         * @param importPath the normalized source directory of XML files
         * @param projectName the project to create
         * @param platformVersion the platform version, or {@code null} to derive it from the XML
         * @param baseProjectName the configuration project extended by the dump, or {@code null}
         * @throws Exception whatever the CLI API or the reflection raises
         */
        void runImport(Object api, Path importPath, String projectName, Path location, String platformVersion,
            String baseProjectName) throws Exception; // NOSONAR the CLI API is reached by reflection
    }

    /**
     * The platform lifecycle operations the post-import step performs on the imported project,
     * injected so a headless test can drive the step and its ORDER.
     */
    interface IImportLifecycle
    {
        /**
         * Whether the workspace really holds the project the import claimed to create.
         *
         * @param project the project handle
         * @return {@code true} when the project exists
         */
        boolean projectExists(IProject project);

        /**
         * Performs the workspace refresh the CLI API disabled with {@code setRefreshProject(false)}.
         *
         * @param project the project to refresh
         * @param monitor the bounded job's monitor
         * @throws CoreException when the platform refuses the refresh
         */
        void refreshLocal(IProject project, IProgressMonitor monitor) throws CoreException;

        /**
         * Releases the MANUAL start latch {@code registerImport} parked on the project.
         *
         * @param project the imported project
         */
        void permitImport(IProject project);

        /**
         * Whether EDT has started the project's context.
         *
         * @param project the imported project
         * @return {@code true} when the context is started
         */
        boolean isStarted(IProject project);

        /**
         * Asks EDT to start the projects the requests name.
         *
         * @param requests the start requests
         * @param monitor the bounded job's monitor
         */
        void startWorkspaceProjects(Collection<WorkspaceProjectStartRequest> requests,
            IProgressMonitor monitor);

        /**
         * Whether {@code IDtProjectManager} now knows a DtProject for the project - the fact
         * {@code list_projects} reports as a state other than {@code not_available}.
         *
         * @param project the imported project
         * @return {@code true} when a DtProject exists
         */
        boolean hasDtProject(IProject project);
    }

    /** The production import: {@code IImportConfigurationFilesApi.importProject} by reflection. */
    private static final class CliImportRunner implements IImportRunner
    {
        @Override
        public Object importApi()
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            return activator == null ? null : activator.getImportConfigurationFilesApi();
        }

        @Override
        public void runImport(Object api, Path importPath, String projectName, Path location, String platformVersion,
            String baseProjectName) throws Exception // NOSONAR the CLI API is reached by reflection
        {
            ProjectLocation.importXml(api, importPath, projectName, location, platformVersion, baseProjectName);
        }
    }
}
