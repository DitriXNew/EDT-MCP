/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.LaunchExtensionProjects;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

import org.eclipse.core.resources.IProject;

public final class AdoptionProjects
{
    private AdoptionProjects() { }

    /** The extension project's model, or {@code null} when it is not available. */
    public static IBmModel extensionModel(IExtensionProject target)
    {
        try
        {
            BmModelResolver.Resolution model = BmModelResolver.resolve(target.getProject());
            return model.isAvailable() ? model.getModel() : null;
        }
        catch (RuntimeException e)
        {
            Log.info("adopt_metadata_object: the model of " + target.getProject().getName() //$NON-NLS-1$
                + " is not available: " + e); //$NON-NLS-1$
            return null;
        }
    }

    /** The extension's platform version - the one EDT's adopter adopts with - or {@code null}. */
    public static Version platformVersion(IExtensionProject target)
    {
        try
        {
            return target.getVersion();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * The refusal for a project nothing is adopted FROM: an external-objects project. An extension
     * extends only a configuration, so no extension adopts from such a project - and its scope holds
     * its own external objects only, so a base object's valid FQN would resolve to nothing there and
     * the caller would be told to fix the address instead of the project. Hence refused by its KIND,
     * before any address is resolved.
     *
     * @param scope the project's resolution root
     * @param projectName the project name as the caller passed it
     * @return the refusal message, or {@code null} for a configuration project
     */
    public static String projectKindRefusal(MetadataScope scope, String projectName)
    {
        if (scope == null || !scope.isExternalObjects())
        {
            return null;
        }
        return "Project '" + projectName + "' is an EXTERNAL-OBJECTS project, and an extension extends " //$NON-NLS-1$ //$NON-NLS-2$
            + "only a configuration: pass the BASE configuration as projectName (adopt_metadata_object " //$NON-NLS-1$
            + "adopts an object of that configuration into one of its extensions)."; //$NON-NLS-1$
    }

    /**
     * The refusal for an FQN that resolves to nothing. An address that starts with a subsystem token
     * also learns how subsystems are addressed, in the sentence the subsystem refusals share
     * ({@link SubsystemUtils#addressingHint()}): its bare {@code Subsystem.<Child>} names only a
     * top-level subsystem, so that spelling misses a nested one.
     *
     * @param normFqn the normalized FQN that resolved to nothing
     * @return the error message
     */
    public static String sourceNotFound(String normFqn)
    {
        String message = "Object not found: " + normFqn + ". " //$NON-NLS-1$ //$NON-NLS-2$
            + "Check the FQN: 'Type.Name' for a top object (e.g. 'Catalog.Products'), " //$NON-NLS-1$
            + "'Type.Name.Kind.Name' for a member (e.g. 'Catalog.Products.Attribute.Weight'), " //$NON-NLS-1$
            + "'Type.Name.Form.FormName' for a form (e.g. 'Catalog.Products.Form.ItemForm')."; //$NON-NLS-1$
        int dot = normFqn == null ? -1 : normFqn.indexOf('.');
        if (dot > 0 && SubsystemUtils.isSubsystemTypeToken(normFqn.substring(0, dot)))
        {
            message += " " + SubsystemUtils.addressingHint() + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return message;
    }

    /**
     * Tells whether the given string is non-{@code null} and non-empty. Behaviour-identical to the former
     * inline {@code s != null && !s.isEmpty()}.
     *
     * @param value the value to test
     * @return {@code true} when {@code value} is non-{@code null} and non-empty
     */
    private static boolean isNonEmpty(String value)
    {
        return value != null && !value.isEmpty();
    }

    /** The extension to adopt into, or the refusal to return instead. */
    public record TargetChoice(IExtensionProject target, String error)
    {
    }

    /**
     * Chooses the target among the open extension projects of {@code configuration}: the one
     * {@code extensionProjectName} names, or the only one when no name is given.
     */
    public static TargetChoice chooseTarget(Collection<IExtensionProject> extensions, IProject configuration,
        String projectName, String extensionProjectName)
    {
        List<IExtensionProject> candidates = extensions.stream()
            .filter(c -> LaunchExtensionProjects.matchingOpenExtensionProject(c, configuration) != null)
            .collect(Collectors.toList());
        if (isNonEmpty(extensionProjectName))
        {
            return candidates.stream()
                .filter(c -> extensionProjectName.equals(c.getProject().getName()))
                .findFirst()
                .map(c -> new TargetChoice(c, null))
                .orElseGet(() -> new TargetChoice(null, "'" + extensionProjectName //$NON-NLS-1$
                    + "' is not an open configuration extension of '" + projectName //$NON-NLS-1$
                    + "'. Available extensions: " + candidateNames(candidates) + ".")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (candidates.isEmpty())
        {
            return new TargetChoice(null, "No configuration extension found for '" + projectName //$NON-NLS-1$
                + "'. Open/create an extension project (V8ExtensionNature) that extends it first " //$NON-NLS-1$
                + "(and pass the BASE configuration as projectName, not an extension)."); //$NON-NLS-1$
        }
        if (candidates.size() > 1)
        {
            return new TargetChoice(null, "Several extensions extend '" + projectName + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + candidateNames(candidates) + ". Pass extensionProjectName to choose which to adopt into."); //$NON-NLS-1$
        }
        return new TargetChoice(candidates.get(0), null);
    }

    private static String candidateNames(List<IExtensionProject> candidates)
    {
        if (candidates.isEmpty())
        {
            return "(none)"; //$NON-NLS-1$
        }
        return candidates.stream().map(c -> c.getProject().getName()).collect(Collectors.joining(", ")); //$NON-NLS-1$
    }
}
