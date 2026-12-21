/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.MAX_OBJECTS;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com._1c.g5.v8.dt.common.StringUtils;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

public final class CloneSetValidation
{
    private CloneSetValidation() { }

    /**
     * The rename prefixes as the request passed them: whether each argument is present, and its value.
     *
     * @param fromPresent whether fromPrefix was passed
     * @param from the fromPrefix value
     * @param toPresent whether toPrefix was passed
     * @param to the toPrefix value
     */
    public record RequestedPrefixes(boolean fromPresent, String from, boolean toPresent, String to)
    {
    }

    /** The refusal text of a malformed request, {@code null} when it may go on. */
    public static String requestError(String projectName, String target, List<String> fqns,
        RequestedPrefixes prefixes, boolean confirm, String expectedHash)
    {
        if (target == null || target.isBlank())
        {
            return "targetProjectName is blank. Pass the destination project from list_projects.";
        }
        if (target.equals(projectName))
        {
            return "targetProjectName equals projectName '" + projectName + "'. clone_metadata_set copies between two "
                + "projects; clone inside one project with clone_metadata_object.";
        }
        String error = validateMembers(fqns);
        if (error != null) return error;
        if (prefixes.fromPresent() && CloneTemplateSet.address(fqns.get(0)))
        {
            return "fromPrefix and toPrefix rename top objects; an owned template keeps its name. Omit both.";
        }
        error = validatePrefixes(prefixes.fromPresent(), prefixes.from(), prefixes.toPresent(), prefixes.to());
        if (error != null) return error;
        if (confirm && (expectedHash == null || expectedHash.isBlank()))
        {
            return "confirm=true requires expectedHash. Preview first and pass its contentHash.";
        }
        return null;
    }

    private static String validateMembers(List<String> fqns)
    {
        if (fqns == null || fqns.isEmpty())
        {
            return "fqns is empty. Pass 1.." + MAX_OBJECTS + " top object FQNs such as Catalog.Name.";
        }
        if (fqns.size() > MAX_OBJECTS)
        {
            return "fqns holds " + fqns.size() + " objects; the limit is " + MAX_OBJECTS + ". Clone the set in "
                + "several calls, adopting or cloning the objects that others reference first.";
        }
        long templates = fqns.stream().filter(CloneTemplateSet::address).count();
        if (templates > 0 && templates < fqns.size())
        {
            return "fqns mixes owned templates (Type.Owner.Template.Name) with top objects. Clone them in two calls: "
                + "the top objects first, then the templates into their owners.";
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String fqn : fqns)
        {
            String error = templates > 0 ? null : MetadataClonePlan.requestError(fqn, null, false, null, null);
            if (error != null)
            {
                return error;
            }
            if (!seen.add(MetadataTypeUtils.normalizeFqn(fqn).toLowerCase(Locale.ROOT)))
            {
                return "fqns lists '" + fqn + "' more than once. Pass each object once.";
            }
        }
        return null;
    }

    private static String validatePrefixes(boolean fromPresent, String from, boolean toPresent, String to)
    {
        if (fromPresent != toPresent)
        {
            return "Pass fromPrefix and toPrefix together, or neither to clone without renaming.";
        }
        if (fromPresent)
        {
            return validateSwap(from, to);
        }
        return null;
    }

    private static String validateSwap(String from, String to)
    {
        for (String prefix : new String[] {from, to})
        {
            if (prefix == null || prefix.isBlank() || !StringUtils.isValidName(prefix))
            {
                return "Invalid prefix '" + prefix + "'. Pass 1C identifier text: letters, digits and "
                    + "underscores, not starting with a digit.";
            }
        }
        if (from.equalsIgnoreCase(to))
        {
            return "fromPrefix and toPrefix are the same '" + from + "'. Omit both to clone without renaming.";
        }
        return null;
    }
}
