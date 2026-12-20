/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.MarkerRows;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Need;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * The {@code modules} filter of the problems tools: the modules a call names by {@code fqn} + {@code moduleType},
 * resolved in the named project, as the source-folder-relative keys the marker scan compares
 * ({@link MarkerRows#modulePathKeys}). A module whose object has the kind but whose file was never written
 * cannot hold a marker; it is echoed back as such instead of reading like a clean module.
 */
public final class ProblemModules
{
    /** No module filter. */
    public static final ProblemModules NONE = new ProblemModules(List.of(), Set.of(), List.of(), List.of());

    private final List<String> paths;
    private final Set<String> objectIds;
    private final List<String> labels;
    private final List<String> withoutFile;

    private ProblemModules(List<String> paths, Set<String> objectIds, List<String> labels, List<String> withoutFile)
    {
        this.paths = paths;
        this.objectIds = objectIds;
        this.labels = labels;
        this.withoutFile = withoutFile;
    }

    /** The filter a call names, or the refusal to return. */
    public static final class Outcome
    {
        private final ProblemModules modules;
        private final String errorJson;

        private Outcome(ProblemModules modules, String errorJson)
        {
            this.modules = modules;
            this.errorJson = errorJson;
        }

        /** @return the filter; {@link ProblemModules#NONE} when the call names no module */
        public ProblemModules modules()
        {
            return modules;
        }

        /** @return the refusal, or {@code null} */
        public String errorJson()
        {
            return errorJson;
        }
    }

    /**
     * Reads the {@code modules} argument. A module is resolved in one project's model, so the list needs
     * {@code projectName}.
     *
     * @param params the tool's arguments
     * @param projectName the call's project, may be {@code null}
     * @return the filter or the refusal
     */
    public static Outcome read(Map<String, String> params, String projectName)
    {
        if (!isNamed(params))
        {
            return new Outcome(NONE, null);
        }
        if (projectName == null || projectName.isBlank())
        {
            return new Outcome(null, ToolResult.error("'" + McpKeys.MODULES + "' needs projectName: a module is " //$NON-NLS-1$ //$NON-NLS-2$
                + "resolved in one project. Add projectName, or drop " + McpKeys.MODULES + " to scan every module.") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson());
        }
        ModuleAddressArguments.Outcome outcome =
            ModuleAddressArguments.readList(params, ProjectContext.of(projectName), Need.FILE_MAY_BE_MISSING);
        return outcome.ok() ? new Outcome(of(outcome.modules()), null) : new Outcome(null, outcome.errorJson());
    }

    /**
     * Whether a call passes a non-empty {@code modules} argument, read without the model.
     *
     * @param params the tool's arguments
     * @return whether any module is named
     */
    public static boolean isNamed(Map<String, String> params)
    {
        String raw = params == null ? null : params.get(McpKeys.MODULES);
        String compact = raw == null ? "" : raw.replaceAll("\\s", ""); //$NON-NLS-1$ //$NON-NLS-2$
        return !compact.isEmpty() && !"null".equals(compact) && !"[]".equals(compact); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * @param modules resolved modules
     * @return their filter
     */
    public static ProblemModules of(List<ModuleAddressArguments.Module> modules)
    {
        if (modules.isEmpty())
        {
            return NONE;
        }
        List<String> paths = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        List<String> labels = new ArrayList<>();
        List<String> withoutFile = new ArrayList<>();
        boolean narrowable = true;
        for (ModuleAddressArguments.Module module : modules)
        {
            IFile file = module.file();
            String path = BslModuleFiles.sourceRelativePath(file);
            paths.add(path != null ? path : module.address().sourcePath());
            labels.add(module.address().describe());
            if (!module.fileExists())
            {
                withoutFile.add(module.address().describe());
            }
            // EDT indexes a module's markers by the file's workspace path; narrow only when every file is one.
            narrowable &= module.fileExists() && path != null
                && BslModuleUtils.SOURCE_FOLDER.equals(file.getProjectRelativePath().segment(0));
            ids.add(file.getFullPath().toString());
        }
        return new ProblemModules(List.copyOf(paths), narrowable ? Collections.unmodifiableSet(ids) : Set.of(),
            List.copyOf(labels), List.copyOf(withoutFile));
    }

    /** @return whether the call names no module */
    public boolean isEmpty()
    {
        return paths.isEmpty();
    }

    /** @return the source-folder-relative paths of the modules, for {@link MarkerRows#modulePathKeys} */
    public List<String> paths()
    {
        return paths;
    }

    /** @return the marker index values of the module files, or empty for no narrowing */
    public Set<String> objectIds()
    {
        return objectIds;
    }

    /** @return each module as {@code <fqn> <moduleType>}, in request order */
    public List<String> labels()
    {
        return labels;
    }

    /**
     * Appends the note for named modules that have no source file yet, so they matched nothing.
     *
     * @param md the Markdown builder
     */
    public void appendWithoutFileNote(StringBuilder md)
    {
        if (withoutFile.isEmpty())
        {
            return;
        }
        md.append("\n> ⚠️ ").append(McpKeys.MODULES).append(" without a source file: ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(String.join(", ", withoutFile)) //$NON-NLS-1$
            .append(" - the object has that module kind, but the module was never written, so it holds no problem."); //$NON-NLS-1$
    }
}
