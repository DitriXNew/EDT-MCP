/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.IImportLifecycle;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.ImportClaim;
import com.ditrix.edt.mcp.server.utils.ExistingProjectFolder;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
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
            + "Parameters and examples: get_tool_guide('import_existing_project')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(KEY_PATH,
                "Absolute path of the project folder that directly contains .project.", true) //$NON-NLS-1$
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
            ImportConfigurationFromXmlTool.PROJECT_START_BUDGET_MS);
    }

    /**
     * The whole tool with the workspace registration, the lifecycle and the budget supplied, so a
     * headless test can drive every refusal and the answer without starting an EDT project.
     *
     * @param params the raw tool arguments
     * @param registrar creates and opens the project (production: the workspace operation)
     * @param lifecycle the platform lifecycle to ask, or {@code null} to resolve the live EDT services
     * @param startBudgetMs how long to wait for the project start, in milliseconds
     * @return the MARKDOWN answer, or an error JSON
     */
    static String executeWith(Map<String, String> params, IProjectRegistrar registrar,
        IImportLifecycle lifecycle, long startBudgetMs)
    {
        String err = JsonUtils.requireArguments(params, KEY_PATH);
        if (err != null)
        {
            return err;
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
        boolean outsideWorkspace = WorkspacePaths.isOutsideWorkspace(folder);
        if (outsideWorkspace)
        {
            Activator.logWarning(NAME + ": path is OUTSIDE the EDT workspace: " + folder //$NON-NLS-1$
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

        ImportClaim running = ImportConfigurationFromXmlTool.tryClaimImport(name);
        if (running != null)
        {
            return ToolResult.error(ImportConfigurationFromXmlTool.importInProgressMessage(name, running)).toJson();
        }
        try
        {
            // Recheck while holding the claim: a concurrent import may have finished in between.
            refusal = workspaceRefusal(project, lifecycle);
            if (refusal != null)
            {
                return refusal;
            }
            IImportLifecycle effective = lifecycle;
            if (effective == null)
            {
                // Resolved BEFORE the project is created, not after.
                String missing = ImportConfigurationFromXmlTool.missingLifecycleServiceError();
                if (missing != null)
                {
                    return missing;
                }
                effective = ImportConfigurationFromXmlTool.platformLifecycle();
            }
            return register(project, registrar, effective, startBudgetMs, outsideWorkspace);
        }
        finally
        {
            ImportConfigurationFromXmlTool.releaseImport(name);
        }
    }

    private static String register(ExistingProjectFolder folder, IProjectRegistrar registrar,
        IImportLifecycle lifecycle, long startBudgetMs, boolean outsideWorkspace)
    {
        boolean reopened = isClosedProjectOf(folder);
        IProject imported;
        try
        {
            imported = registrar.register(folder);
        }
        catch (WorkspaceProjectImport.DescriptorChangedException e)
        {
            // Refused before anything was created or opened.
            return ToolResult.error(e.getStatus().getMessage()).toJson();
        }
        catch (CoreException | RuntimeException e)
        {
            Activator.logError(NAME + ": importing " + folder.path() + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
            String error = ToolResult.error("EDT could not import the project '" + folder.name() + "' from " //$NON-NLS-1$ //$NON-NLS-2$
                + folder.path() + ": " + PlatformFailures.describe(e) //$NON-NLS-1$
                + ". Check list_projects for a half-created project of that name before retrying.").toJson(); //$NON-NLS-1$
            IProject created = ProjectContext.of(folder.name()).project();
            if (reopened && created != null && created.exists() && !created.isOpen())
            {
                // The project existed closed before and still is: the failed open changed nothing.
                return ToolResult.error("EDT could not open the closed project '" + folder.name() //$NON-NLS-1$
                    + "' from " + folder.path() + ": " + PlatformFailures.describe(e) //$NON-NLS-1$ //$NON-NLS-2$
                    + ". The project is still closed; retry after fixing the cause.").toJson(); //$NON-NLS-1$
            }
            return created != null && created.exists() ? ToolResult.markErrorAfterMutation(error)
                : ToolResult.markErrorWithUnknownMutationOutcome(error);
        }

        boolean ready;
        try
        {
            try
            {
                ready = ImportConfigurationFromXmlTool.pollUntilReady(imported, lifecycle,
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(startBudgetMs), () -> false);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                ready = false;
            }
            // The project may have become ready in the last instant of the wait.
            ready |= lifecycle.isStarted(imported) && lifecycle.hasDtProject(imported);
        }
        catch (RuntimeException e)
        {
            // The project is already created and open: the caller must not retry the import.
            Activator.logError(NAME + ": readiness check of " + folder.name() + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.markErrorAfterMutation(ToolResult.error("The project '" + folder.name() //$NON-NLS-1$
                + "' is registered, but EDT failed while checking whether it has started: " //$NON-NLS-1$
                + PlatformFailures.describe(e) + ". The project is registered; check list_projects " //$NON-NLS-1$
                + "and do not repeat the import.").toJson()); //$NON-NLS-1$
        }
        return renderAnswer(folder, ready, startBudgetMs, outsideWorkspace, reopened);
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
                return ToolResult.error("Project '" + name + "' is already imported from " + folder.path() //$NON-NLS-1$ //$NON-NLS-2$
                    + " (" + stateOf(existing, lifecycle) + "). Nothing to do; do not import it again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String exact = "Project '" + name + "' already exists in the workspace" //$NON-NLS-1$ //$NON-NLS-2$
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
        String base = folder.baseProject();
        if (folder.kind() == ExistingProjectFolder.Kind.CONFIGURATION && base != null)
        {
            return ToolResult.error("The configuration '" + folder.name() + "' declares Base-Project '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "' in DT-INF/PROJECT.PMF, but a configuration depends on no other project. " //$NON-NLS-1$
                + "Remove Base-Project there, or fix the project kind in .project, then retry.").toJson(); //$NON-NLS-1$
        }
        if (folder.kind() == ExistingProjectFolder.Kind.EXTENSION && base == null)
        {
            return ToolResult.error("The extension '" + folder.name() + "' declares no Base-Project in " //$NON-NLS-1$ //$NON-NLS-2$
                + "DT-INF/PROJECT.PMF: an extension is linked to the configuration it extends. " //$NON-NLS-1$
                + "Add Base-Project there (use list_projects to find the configuration), then retry.").toJson(); //$NON-NLS-1$
        }
        if (base == null)
        {
            return null;
        }
        boolean present = WorkspacePaths.projectNameProblem(base) == null && ProjectContext.of(base).exists();
        if (!present)
        {
            return ToolResult.error("The " + folder.kind().label() + " '" + folder.name() //$NON-NLS-1$ //$NON-NLS-2$
                + "' declares Base-Project '" + base + "' (DT-INF/PROJECT.PMF), which is not in the workspace. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Import the base project '" + base + "' first (import_existing_project on its folder), " //$NON-NLS-1$ //$NON-NLS-2$
                + "then retry.").toJson(); //$NON-NLS-1$
        }
        String baseError = ProjectImportValidation.validateConfigurationBase(base, folder.kind().label(),
            new AtomicReference<>());
        return baseError == null ? null : ToolResult.error(baseError).toJson();
    }

    private static String stateOf(IProject project, IImportLifecycle lifecycle)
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
        FrontMatter fm = FrontMatter.create()
            .put("tool", NAME) //$NON-NLS-1$
            .put("status", "success") //$NON-NLS-1$ //$NON-NLS-2$
            .put(McpKeys.PROJECT, folder.name())
            .put(KEY_LOCATION, folder.path().toString())
            .put(KEY_KIND, folder.kind().label());
        if (folder.baseProject() != null)
        {
            fm.put(KEY_BASE_PROJECT, folder.baseProject());
        }
        fm.put("state", ready ? "ready" : "importing") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put("projectReady", ready); //$NON-NLS-1$
        if (!ready)
        {
            fm.put("startWaitSeconds", startBudgetMs / 1000L); //$NON-NLS-1$
        }
        if (outsideWorkspace)
        {
            fm.put(KEY_OUTSIDE_WORKSPACE, true);
        }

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
