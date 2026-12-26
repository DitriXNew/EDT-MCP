/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.PathSpelling;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

/**
 * Lists the BSL modules of a project, of one metadata type or of one object (with its forms and commands), each
 * named by its address: {@code fqn} + {@code moduleType}, the pair the read and write tools take. The files are
 * found on disk and read as addresses by their spelling ({@link ModuleAddressAnswer}); only a named object is
 * resolved against the model.
 */
public class ListModulesTool implements IMcpTool
{
    public static final String NAME = "list_modules"; //$NON-NLS-1$

    private static final int MAX_RECURSION_DEPTH = 20;
    private static final String KEY_METADATA_TYPE = "metadataType"; //$NON-NLS-1$
    private static final String KEY_NAME_FILTER = "nameFilter"; //$NON-NLS-1$
    private static final String ALL = "all"; //$NON-NLS-1$

    /**
     * The {@code metadataType} values besides {@code all}: every metadata family whose {@code src/}
     * folder can hold BSL modules, in catalogue order. Shared with search_in_code through
     * {@link MetadataTypeUtils#getModuleTypeFamilies()}.
     */
    static final List<String> METADATA_TYPES = MetadataTypeUtils.getModuleTypeFamilies().stream()
        .map(MetadataTypeUtils.MetadataTypeInfo::getConfigReferenceName)
        .toList();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Discover BSL modules available in an EDT project. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('list_modules')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        List<String> types = new ArrayList<>();
        types.add(ALL);
        types.addAll(METADATA_TYPES);
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .enumProperty(KEY_METADATA_TYPE,
                "Type filter, default 'all' (case-insensitive).", //$NON-NLS-1$
                types.toArray(new String[0]))
            .stringProperty(McpKeys.FQN,
                "One object to list, with its forms and commands, e.g. 'Catalog.Products'.") //$NON-NLS-1$
            .stringProperty(KEY_NAME_FILTER,
                "Case-insensitive substring of a row's 'fqn moduleType'") //$NON-NLS-1$
            .integerProperty("offset", "Rows to skip after filtering (default 0)")
            .integerProperty(McpKeys.LIMIT,
                "Max rows, default 200 (clamped to 1000)") //$NON-NLS-1$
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
            return "modules-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "modules-list.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String metadataType = JsonUtils.extractStringArgument(params, KEY_METADATA_TYPE);
        String fqn = JsonUtils.extractStringArgument(params, McpKeys.FQN);
        String nameFilter = JsonUtils.extractStringArgument(params, KEY_NAME_FILTER);
        int offset = JsonUtils.extractIntArgument(params, "offset", 0);
        int limit = Pagination.clampLimit(JsonUtils.extractIntArgument(params, McpKeys.LIMIT, 200), Pagination.MAX_LIMIT);

        String type = metadataType == null || metadataType.isBlank() ? ALL : metadataType.trim();
        String typeFolder = ALL.equalsIgnoreCase(type) ? null : typeFolder(type);
        if (!ALL.equalsIgnoreCase(type) && typeFolder == null)
        {
            return ToolResult.error("Unknown metadata type: " + PathSpelling.display(type) + ". Supported: all, " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", METADATA_TYPES) + '.').toJson(); //$NON-NLS-1$
        }
        String owner = fqn == null || fqn.isBlank() ? null : fqn.trim();

        return ReadToolExecution.dispatchReadTool(projectName, "Error listing modules", //$NON-NLS-1$
            () -> list(projectName, type, typeFolder, owner, nameFilter, limit, offset),
            e -> ToolResult.error(e.getMessage()).toJson());
    }

    /** The {@code src} folder of a {@code metadataType} value, or {@code null} for an unknown one. */
    static String typeFolder(String metadataType)
    {
        for (String known : METADATA_TYPES)
        {
            if (known.equalsIgnoreCase(metadataType))
            {
                return MetadataTypeUtils.getDirectoryName(known);
            }
        }
        return null;
    }

    private String list(String projectName, String type, String typeFolder, String owner, String nameFilter,
        int limit, int offset)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        IProject project = ctx.project();
        String folder = typeFolder;
        if (owner != null)
        {
            Folder resolved = ReadToolExecution.readModel(project, NAME, () -> ownerFolder(projectName, owner));
            if (resolved.errorJson != null)
            {
                return resolved.errorJson;
            }
            if (typeFolder != null && !resolved.folder.startsWith(typeFolder + '/'))
            {
                return ToolResult.error("'" + resolved.fqn + "' is not one of the " + type + ". Drop " //$NON-NLS-1$ //$NON-NLS-2$
                    + KEY_METADATA_TYPE + ", or pass an fqn of that type.").toJson(); //$NON-NLS-1$
            }
            folder = resolved.folder;
        }
        List<ModuleAddressAnswer> modules;
        try
        {
            modules = scan(project, folder, nameFilter);
        }
        catch (CoreException e)
        {
            // An unreadable tree is no empty listing.
            return ToolResult.error("Cannot read the modules of project '" + projectName + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e) + ". Refresh the project in EDT and retry.").toJson(); //$NON-NLS-1$
        }
        modules.sort(java.util.Comparator.comparing(ModuleAddressAnswer::label));
        return formatOutput(projectName, modules, limit, offset, type, ExtensionOriginUtils.moduleScope(project));
    }

    /** The folder of a resolved object, or the refusal. */
    private record Folder(String fqn, String folder, String errorJson)
    {
        static Folder refused(String message)
        {
            return new Folder(null, null, ToolResult.error(message).toJson());
        }
    }

    /**
     * Resolves the object by its programmatic Name (type and kind tokens in either language) and answers its
     * folder; call inside a read transaction.
     */
    private static Folder ownerFolder(String projectName, String fqn)
    {
        ProjectContext.ConfigurationResult root = ProjectContext.of(projectName).resolveMetadataRootInTransaction();
        if (!root.ok())
        {
            return new Folder(null, null, root.errorJson());
        }
        if (ConfigurationRoot.isAddress(fqn))
        {
            return new Folder(ConfigurationRoot.FQN, ConfigurationRoot.FQN, null);
        }
        String unknownType = MetadataTypeUtils.unknownTypeTokenReason(fqn);
        if (unknownType != null)
        {
            return Folder.refused(unknownType + '.');
        }
        MdObject object;
        try
        {
            object = MetadataNodeResolver.resolveUniqueAddress(root.scope(), MetadataTypeUtils.normalizeFqn(fqn), false);
        }
        catch (IllegalArgumentException e)
        {
            MetadataNodeResolver.AmbiguousAddressException ambiguous = MetadataNodeResolver.AmbiguousAddressException.in(e);
            String refusal = ambiguous != null ? ambiguous.getMessage() : Refusals.messageOf(e);
            if (refusal == null)
            {
                throw e;
            }
            return Folder.refused(refusal);
        }
        String canonical = object == null ? null : MetadataNodeResolver.addressOf(object);
        String folder = canonical == null ? null
            : MetadataPathResolver.objectFolder(Arrays.asList(canonical.split("\\."))); //$NON-NLS-1$
        if (folder == null)
        {
            return Folder.refused("No metadata object '" + PathSpelling.display(fqn) + "' in project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Names are programmatic Names, not synonyms; get_metadata_objects lists the objects."); //$NON-NLS-1$
        }
        return new Folder(canonical, folder, null);
    }

    // ========== Filesystem scan ==========

    /** Every {@code .bsl} file under {@code src/<folder>} (all of {@code src} for {@code null}), as answers. */
    private List<ModuleAddressAnswer> scan(IProject project, String folder, String nameFilter) throws CoreException
    {
        List<ModuleAddressAnswer> modules = new ArrayList<>();
        IContainer src = project.getFolder(new Path(BslModuleUtils.SOURCE_FOLDER));
        IContainer start = folder == null ? src : project.getFolder(new Path(BslModuleUtils.SOURCE_FOLDER).append(folder));
        if (!start.exists() || leavesProject(src) || leavesProject(start))
        {
            return modules;
        }
        String filter = nameFilter == null || nameFilter.isEmpty() ? null : nameFilter.toLowerCase(Locale.ROOT);
        scanRecursive(start, modules, filter, 0);
        return modules;
    }

    private static void scanRecursive(IContainer container, List<ModuleAddressAnswer> modules, String filter,
        int depth) throws CoreException
    {
        if (depth > MAX_RECURSION_DEPTH)
        {
            return;
        }
        for (IResource member : container.members())
        {
            if (member instanceof IFile file)
            {
                if (file.getName().endsWith(BslModuleAddress.BSL_EXTENSION))
                {
                    ModuleAddressAnswer module = ModuleAddressAnswer.ofFile(file);
                    if (filter == null || module.label().toLowerCase(Locale.ROOT).contains(filter))
                    {
                        modules.add(module);
                    }
                }
            }
            else if (member instanceof IContainer child && !leavesProject(child))
            {
                scanRecursive(child, modules, filter, depth + 1);
            }
        }
    }

    /** A folder that leads outside the project is not followed; the skip is logged with its path. */
    private static boolean leavesProject(IResource folder)
    {
        if (!WorkspacePaths.leavesProject(folder))
        {
            return false;
        }
        Log.warning("list_modules skipped '" + folder.getFullPath() + "': " + WorkspacePaths.LEAVES_PROJECT); //$NON-NLS-1$ //$NON-NLS-2$
        return true;
    }

    static String formatOutput(String projectName, List<ModuleAddressAnswer> modules, int limit, int offset,
        String metadataType, String scope)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## BSL Modules: ").append(projectName).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!ALL.equalsIgnoreCase(metadataType))
        {
            sb.append("**Filter:** ").append(metadataType).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        int total = modules.size();
        var page = Pagination.markdownPage(offset, limit, total,
            i -> MarkdownUtils.tableRow(modules.get(i).markdownCells()));
        sb.append("**Total:** ").append(total).append(" modules"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(page.notice(total));
        sb.append("\n\n"); //$NON-NLS-1$
        sb.append(scope);
        if (modules.isEmpty())
        {
            sb.append(scope.isEmpty() ? "No modules found.\n" : "No matching modules in this extension.\n"); //$NON-NLS-1$
            return sb.toString();
        }
        sb.append(MarkdownUtils.tableHeader(ModuleAddressAnswer.markdownHeaders()));
        sb.append(page.rows());
        return sb.toString();
    }
}
