/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.Activator;

/**
 * The "Handlers named after the old name" note of a form element rename (#1067 part C). EDT renames the element
 * but leaves its event bindings and the module procedures they name untouched (a handler {@code NameOnChange}
 * keeps pointing at the procedure {@code NameOnChange} of the module), so the handlers of the renamed element
 * whose procedure name still carries the old name are listed, with a hint. It is a report: nothing is renamed.
 */
public final class FormHandlerHints
{
    private FormHandlerHints()
    {
        // Utility class
    }

    /**
     * @param bound the element's bindings as {@code {event, procedure}} pairs
     * @param oldName the element's name before the rename
     * @return the bindings whose procedure name contains the old name, ignoring case
     */
    static List<String[]> namedAfter(List<String[]> bound, String oldName)
    {
        List<String[]> hits = new ArrayList<>();
        if (bound == null || oldName == null || oldName.isEmpty())
        {
            return hits;
        }
        String needle = oldName.toLowerCase(Locale.ROOT);
        for (String[] pair : bound)
        {
            if (pair.length == 2 && pair[1] != null && pair[1].toLowerCase(Locale.ROOT).contains(needle))
            {
                hits.add(pair);
            }
        }
        return hits;
    }

    /**
     * @param hits the bindings from {@link #namedAfter}
     * @param oldName the old element name
     * @param newName the new element name
     * @return the Markdown section, or an empty string when there is nothing to say
     */
    static String section(List<String[]> hits, String oldName, String newName)
    {
        if (hits == null || hits.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder md = new StringBuilder("## Handlers named after the old name\n\n"); //$NON-NLS-1$
        md.append("EDT does not rename event bindings or module procedures with the element. These handlers of `") //$NON-NLS-1$
            .append(newName).append("` still use a procedure whose name contains `").append(oldName) //$NON-NLS-1$
            .append("`; nothing was changed. Rename the procedure in the form module, then rebind the event " //$NON-NLS-1$
                + "with modify_metadata on the handler FQN.\n\n"); //$NON-NLS-1$
        md.append(MarkdownUtils.tableHeader("Event", "Procedure")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String[] pair : hits)
        {
            md.append(MarkdownUtils.tableRow(pair[0], pair[1]));
        }
        return md.toString().stripTrailing();
    }

    /**
     * Reads the renamed form element's bindings after the rename and builds the section. Never throws: a failure
     * means no section.
     *
     * @param projectName the project
     * @param objectFqn the rename target before the rename
     * @param newName the new name
     * @return the section, or an empty string when the target is not a form element, binds no such handler, or
     *         could not be read
     */
    public static String forFormMember(String projectName, String objectFqn, String newName)
    {
        try
        {
            String normalized = MetadataTypeUtils.normalizeFqn(objectFqn);
            FormElementWriter.FormMemberRef ref = FormElementWriter.parse(normalized);
            if (ref == null || ref.name == null || newName == null || newName.isEmpty())
            {
                return ""; //$NON-NLS-1$
            }
            int lastDot = normalized.lastIndexOf('.');
            FormElementWriter.FormMemberRef renamed = FormElementWriter.parse(normalized.substring(0, lastDot + 1)
                + newName);
            if (renamed == null)
            {
                return ""; //$NON-NLS-1$
            }
            ProjectContext.ConfigurationResult resolved = ProjectContext.resolveMetadataRoot(projectName);
            if (!resolved.ok())
            {
                return ""; //$NON-NLS-1$
            }
            IProject project = resolved.project();
            FormElementWriter.FormEditContext context = FormElementWriter.resolveForEditOrNull(project,
                resolved.scope(), renamed.formPath);
            if (context == null)
            {
                return ""; //$NON-NLS-1$
            }
            List<String[]> bound = FormElementWriter.readEditableForm(context, "Read handlers after form rename", //$NON-NLS-1$
                (formModel, tx) -> {
                    EObject member = FormElementWriter.resolveFormMember(formModel, renamed);
                    return member == null ? Collections.<String[]> emptyList() : FormElementWriter.boundHandlers(member);
                });
            return section(namedAfter(bound, ref.name), ref.name, newName);
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Could not read the handlers of the renamed form element: " + e); //$NON-NLS-1$
            return ""; //$NON-NLS-1$
        }
    }
}
