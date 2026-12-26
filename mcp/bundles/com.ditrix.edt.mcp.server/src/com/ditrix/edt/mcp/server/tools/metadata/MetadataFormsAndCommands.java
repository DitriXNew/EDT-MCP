/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.BasicCommand;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceLabels;

/** Renders form and command lists with adoption and command group information. */
final class MetadataFormsAndCommands
{
    private MetadataFormsAndCommands()
    {
    }

    /**
     * Format a collection of forms.
     */
    static void formatFormsCollection(StringBuilder sb, String name, Collection<?> forms, String language)
    {
        MetadataTable.addSectionHeader(sb, name);
        // An Origin column is added only for an extension's adopted object - its owner or at least
        // one form is ADOPTED. It marks which form is overridden (core (adopted)) vs the extension's
        // own (extension). A base configuration never holds adopted objects, so its output is unchanged.
        boolean showOrigin = showOriginColumn(forms);
        if (showOrigin)
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Form Type", UniversalMetadataFormatter.ORIGIN_TOKEN); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Form Type"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        for (Object item : forms)
        {
            if (item instanceof BasicForm)
            {
                BasicForm form = (BasicForm) item;
                if (showOrigin)
                {
                    MetadataTable.addTableRow(sb,
                        form.getName(),
                        MetadataScalarValues.getSynonym(form.getSynonym(), language),
                        MetadataScalarValues.formatEnum(form.getFormType()),
                        originCell(form));
                }
                else
                {
                    MetadataTable.addTableRow(sb,
                        form.getName(),
                        MetadataScalarValues.getSynonym(form.getSynonym(), language),
                        MetadataScalarValues.formatEnum(form.getFormType()));
                }
            }
        }
    }

    /**
     * True when the members belong to an extension's adopted object: a member is ADOPTED, or the
     * object that holds them is. An adopted copy lists only what the extension adopted or added, so
     * even a table of the extension's own members needs the column to tell them from base ones.
     * A base configuration and an extension's own object keep their original columns.
     */
    static boolean showOriginColumn(Collection<?> items)
    {
        return anyAdopted(items) || ownerAdopted(items);
    }

    /**
     * True when an object holding the members - the owner, or for a tabular section's columns also
     * the object that holds the section - is ADOPTED. Members of one collection share their owner,
     * so the first member's chain answers; the configuration root is never treated as an owner.
     */
    private static boolean ownerAdopted(Collection<?> items)
    {
        for (Object item : items)
        {
            if (item instanceof EObject)
            {
                EObject container = ((EObject) item).eContainer();
                while (container instanceof MdObject && !(container instanceof Configuration))
                {
                    if (((MdObject) container).getObjectBelonging() == ObjectBelonging.ADOPTED)
                    {
                        return true;
                    }
                    container = container.eContainer();
                }
                return false;
            }
        }
        return false;
    }

    /**
     * True when the collection holds at least one ADOPTED metadata object — i.e. an extension's
     * adopted object whose members override the base.
     */
    private static boolean anyAdopted(Collection<?> items)
    {
        for (Object item : items)
        {
            if (item instanceof MdObject && ((MdObject) item).getObjectBelonging() == ObjectBelonging.ADOPTED)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The origin label for a member of an extension's adopted object: an ADOPTED member overrides
     * the base (core (adopted)); a NATIVE member is the extension's own (extension). Only called
     * for collections where {@link #showOriginColumn(Collection)} is true.
     */
    static String originCell(MdObject item)
    {
        return ExtensionOriginUtils.originLabel(item.getObjectBelonging(), true);
    }

    /**
     * Format a collection of commands.
     */
    static void formatCommandsCollection(StringBuilder sb, String name, Collection<?> commands, String language)
    {
        MetadataTable.addSectionHeader(sb, name);
        boolean origin = showOriginColumn(commands);
        if (origin)
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Group",
                UniversalMetadataFormatter.ORIGIN_TOKEN);
        }
        else
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Group");
        } //$NON-NLS-1$ //$NON-NLS-2$

        for (Object item : commands)
        {
            if (item instanceof BasicCommand)
            {
                BasicCommand cmd = (BasicCommand) item;
                String group = formatCommandGroup(cmd.getGroup());
                String synonym = MetadataScalarValues.getSynonym(cmd.getSynonym(), language);
                if (origin)
                {
                    MetadataTable.addTableRow(sb, cmd.getName(), synonym, group, originCell(cmd));
                }
                else
                {
                    MetadataTable.addTableRow(sb, cmd.getName(), synonym, group);
                }
            }
        }
    }

    /**
     * Format command group to a readable string: {@code CommandGroup.<Name>} for a configuration
     * group, the name of a standard group (see {@link MetadataReferenceLabels#commandGroupLabel}).
     */
    private static String formatCommandGroup(Object groupObj)
    {
        if (groupObj == null)
        {
            return AbstractMetadataFormatter.DASH;
        }

        if (groupObj instanceof EObject)
        {
            String label = MetadataReferenceLabels.commandGroupLabel((EObject) groupObj);
            // A group the platform names nothing (e.g. command-interface derived data) keeps the
            // generic primary-value rendering.
            return label != null ? label : EObjectPrimaryValue.getPrimaryValueAsString((EObject) groupObj);
        }

        return groupObj.toString();
    }
}
