/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/**
 * Tool to get detailed content of a specific 1C subsystem: properties, the list of
 * metadata objects included in the subsystem, and nested subsystems.
 */
public class GetSubsystemContentTool implements IMcpTool
{
    public static final String NAME = "get_subsystem_content"; //$NON-NLS-1$

    /** Input param: fully-qualified name of the subsystem to inspect. */
    private static final String KEY_SUBSYSTEM_FQN = "subsystemFqn"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Inspect which metadata objects and child subsystems belong to a 1C subsystem. Parameters and " //$NON-NLS-1$
            + "examples: get_tool_guide('get_subsystem_content')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_SUBSYSTEM_FQN,
                "Subsystem FQN (required), e.g. 'Subsystem.Sales.Subsystem.Orders'", //$NON-NLS-1$
                true)
            .booleanProperty("recursive", //$NON-NLS-1$
                "Also include objects from nested subsystems (default: false)") //$NON-NLS-1$
            .stringProperty("language", //$NON-NLS-1$
                "Synonym language code, e.g. 'en'/'ru' (default: configuration default)") //$NON-NLS-1$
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
        String fqn = JsonUtils.extractStringArgument(params, KEY_SUBSYSTEM_FQN);
        if (fqn != null && !fqn.isEmpty())
        {
            String safe = fqn.replace('.', '-').toLowerCase(Locale.ROOT);
            return "subsystem-" + safe + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "subsystem-content.md"; //$NON-NLS-1$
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
        String subsystemFqn = JsonUtils.extractStringArgument(params, KEY_SUBSYSTEM_FQN);
        String language = JsonUtils.extractStringArgument(params, "language"); //$NON-NLS-1$

        err = JsonUtils.requireArgument(params, KEY_SUBSYSTEM_FQN, " (e.g. 'Subsystem.Sales')"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }

        boolean recursive = JsonUtils.extractBooleanArgument(params, "recursive", false); //$NON-NLS-1$

        AtomicReference<String> resultRef = new AtomicReference<>();
        final String fqn = subsystemFqn;
        final boolean recursiveMode = recursive;
        final String lang = language;

        ReadToolExecution.dispatchOnCaller(() -> {
            try
            {
                resultRef.set(ReadToolExecution.readOnHost(projectName, NAME, () -> getSubsystemContentInternal(projectName, fqn, recursiveMode, lang)));
            }
            catch (Exception e)
            {
                Log.error("Error getting subsystem content", e); //$NON-NLS-1$
                resultRef.set(ToolResult.error(e.getMessage()).toJson());
            }
        });

        return resultRef.get();
    }

    private String getSubsystemContentInternal(String projectName, String subsystemFqn,
        boolean recursive, String language)
    {
        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveConfiguration(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        return renderContent(resolved.configuration(), subsystemFqn, recursive, language, resolved.project());
    }

    /**
     * Renders the subsystem {@code subsystemFqn} addresses in {@code config} - or, when it addresses
     * none (a missing subsystem, a malformed or non-subsystem FQN), the "subsystem not found"
     * {@code modify_metadata} gives for the same address ({@link SubsystemUtils#notFoundMessage}).
     * Package-visible for tests.
     *
     * @param config the project's configuration
     * @param subsystemFqn the requested address, as written
     * @param recursive whether to collect the content of nested subsystems too
     * @param language the requested synonym language, or {@code null}
     * @return the Markdown, or the error JSON
     */
    String renderContent(Configuration config, String subsystemFqn, boolean recursive, String language)
    {
        return renderContent(config, subsystemFqn, recursive, language, null);
    }

    private String renderContent(Configuration config, String subsystemFqn, boolean recursive, String language,
        org.eclipse.core.resources.IProject project)
    {
        Subsystem subsystem = SubsystemUtils.resolveByFqn(config, subsystemFqn);
        if (subsystem == null)
        {
            return ToolResult.error(SubsystemUtils.notFoundMessage(subsystemFqn)).toJson();
        }

        String effectiveLanguage = SubsystemUtils.resolveLanguage(language, config);

        List<MdObject> contentObjects = new ArrayList<>();
        if (recursive)
        {
            collectContentRecursive(subsystem, contentObjects, new HashSet<>());
        }
        else if (subsystem.getContent() != null)
        {
            contentObjects.addAll(subsystem.getContent());
        }

        String scope = ExtensionServices.isAdopted(subsystem)
            ? ExtensionOriginUtils.extensionScope("This extension's additions to the adopted subsystem",
                project == null ? null : ExtensionOriginUtils.baseProjectName(project)) : "";
        return OutputSizeGuard.cap(scope + formatOutput(subsystem, subsystemFqn, contentObjects, recursive, effectiveLanguage),
            OutputSizeGuard.MAX_CONTENT_CHARS, "use recursive:false and read each child by its own subsystemFqn.");
    }

    private void collectContentRecursive(Subsystem subsystem, List<MdObject> result,
        Set<MdObject> seen)
    {
        if (subsystem.getContent() != null)
        {
            for (MdObject obj : subsystem.getContent())
            {
                if (obj != null && seen.add(obj))
                {
                    result.add(obj);
                }
            }
        }
        if (subsystem.getSubsystems() != null)
        {
            for (Subsystem child : subsystem.getSubsystems())
            {
                collectContentRecursive(child, result, seen);
            }
        }
    }

    private String formatOutput(Subsystem subsystem, String fqn, List<MdObject> contentObjects,
        boolean recursive, String language)
    {
        StringBuilder sb = new StringBuilder();

        String synonym = SubsystemUtils.getSynonymForLanguage(subsystem.getSynonym(), language);
        sb.append("# Subsystem: ").append(subsystem.getName()); //$NON-NLS-1$
        if (!synonym.isEmpty())
        {
            sb.append(" (").append(synonym).append(")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("\n\n"); //$NON-NLS-1$

        appendProperties(sb, subsystem, fqn, synonym, language);
        appendContent(sb, contentObjects, recursive, language);
        appendChildren(sb, subsystem, fqn, language);

        return sb.toString();
    }

    private void appendProperties(StringBuilder sb, Subsystem subsystem, String fqn,
        String synonym, String language)
    {
        sb.append("## Properties\n\n"); //$NON-NLS-1$
        sb.append("| Property | Value |\n"); //$NON-NLS-1$
        sb.append("|----------|-------|\n"); //$NON-NLS-1$
        appendRow(sb, "FQN", fqn); //$NON-NLS-1$
        appendRow(sb, MdClassPackage.Literals.MD_OBJECT__NAME, subsystem.getName());
        appendRow(sb, MdClassPackage.Literals.MD_OBJECT__SYNONYM, synonym);

        String comment = subsystem.getComment();
        if (comment != null && !comment.isEmpty())
        {
            appendRow(sb, MdClassPackage.Literals.MD_OBJECT__COMMENT, comment);
        }

        appendRow(sb, MdClassPackage.Literals.SUBSYSTEM__INCLUDE_IN_COMMAND_INTERFACE,
            subsystem.isIncludeInCommandInterface() ? "Yes" : "No"); //$NON-NLS-1$ //$NON-NLS-2$
        appendRow(sb, MdClassPackage.Literals.SUBSYSTEM__INCLUDE_HELP_IN_CONTENTS,
            subsystem.isIncludeHelpInContents() ? "Yes" : "No"); //$NON-NLS-1$ //$NON-NLS-2$
        appendRow(sb, MdClassPackage.Literals.SUBSYSTEM__USE_ONE_COMMAND,
            subsystem.isUseOneCommand() ? "Yes" : "No"); //$NON-NLS-1$ //$NON-NLS-2$

        String explanation = SubsystemUtils.getSynonymForLanguage(subsystem.getExplanation(), language);
        if (!explanation.isEmpty())
        {
            appendRow(sb, MdClassPackage.Literals.SUBSYSTEM__EXPLANATION, explanation);
        }

        Subsystem parent = subsystem.getParentSubsystem();
        if (parent != null)
        {
            appendRow(sb, MdClassPackage.Literals.SUBSYSTEM__PARENT_SUBSYSTEM, parent.getName());
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    private void appendContent(StringBuilder sb, List<MdObject> contentObjects,
        boolean recursive, String language)
    {
        sb.append("## Content"); //$NON-NLS-1$
        if (recursive)
        {
            sb.append(" (recursive)"); //$NON-NLS-1$
        }
        sb.append(" — ").append(contentObjects.size()).append(" objects\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (contentObjects.isEmpty())
        {
            sb.append("*No objects in this subsystem.*\n\n"); //$NON-NLS-1$
            return;
        }

        List<MdObject> sorted = new ArrayList<>(contentObjects);
        sorted.sort(Comparator
            .comparing((MdObject o) -> o.eClass().getName())
            .thenComparing(o -> o.getName() != null ? o.getName() : "")); //$NON-NLS-1$

        sb.append("| Type | Name | Synonym | FQN |\n"); //$NON-NLS-1$
        sb.append("|------|------|---------|-----|\n"); //$NON-NLS-1$

        for (MdObject obj : sorted)
        {
            String type = obj.eClass().getName();
            String name = obj.getName() != null ? obj.getName() : ""; //$NON-NLS-1$
            String objSynonym = SubsystemUtils.getSynonymForLanguage(obj.getSynonym(), language);
            String objFqn = type + "." + name; //$NON-NLS-1$

            sb.append("| ").append(MarkdownUtils.escapeForTable(type)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(name)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(objSynonym)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(objFqn)); //$NON-NLS-1$
            sb.append(" |\n"); //$NON-NLS-1$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    private void appendChildren(StringBuilder sb, Subsystem subsystem, String parentFqn, String language)
    {
        List<Subsystem> children = subsystem.getSubsystems();
        if (children == null || children.isEmpty())
        {
            return;
        }
        sb.append("## Child Subsystems — ").append(children.size()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("| FQN | Synonym | Content | Children |\n"); //$NON-NLS-1$
        sb.append("|-----|---------|---------|----------|\n"); //$NON-NLS-1$

        for (Subsystem child : children)
        {
            String childFqn = parentFqn + ".Subsystem." + child.getName(); //$NON-NLS-1$
            String childSynonym = SubsystemUtils.getSynonymForLanguage(child.getSynonym(), language);
            int contentCount = child.getContent() != null ? child.getContent().size() : 0;
            int grandchildren = child.getSubsystems() != null ? child.getSubsystems().size() : 0;

            sb.append("| ").append(MarkdownUtils.escapeForTable(childFqn)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(childSynonym)); //$NON-NLS-1$
            sb.append(" | ").append(contentCount); //$NON-NLS-1$
            sb.append(" | ").append(grandchildren); //$NON-NLS-1$
            sb.append(" |\n"); //$NON-NLS-1$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** A model property, labelled by its feature name: the name modify_metadata addresses it by. */
    private void appendRow(StringBuilder sb, EStructuralFeature feature, String value)
    {
        appendRow(sb, feature.getName(), value);
    }

    private void appendRow(StringBuilder sb, String key, String value)
    {
        sb.append("| ").append(key); //$NON-NLS-1$
        sb.append(" | ").append(MarkdownUtils.escapeForTable(value != null ? value : "")); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(" |\n"); //$NON-NLS-1$
    }
}
