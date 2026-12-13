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
        // An Origin column is added only when at least one form is ADOPTED, i.e. this is an
        // extension's adopted object whose form(s) override the base. It marks which form is
        // overridden (core (adopted)) vs the extension's own (extension). A base configuration
        // never holds adopted forms, so its output is unchanged.
        boolean showOrigin = anyAdopted(forms);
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
     * True when the collection holds at least one ADOPTED metadata object — i.e. an extension's
     * adopted object whose members override the base. Used to add an Origin column only where it
     * is meaningful, leaving a base configuration's output unchanged.
     */
    static boolean anyAdopted(Collection<?> items)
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
     * for collections where {@link #anyAdopted(Collection)} is true.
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
        MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Group"); //$NON-NLS-1$ //$NON-NLS-2$

        for (Object item : commands)
        {
            if (item instanceof BasicCommand)
            {
                BasicCommand cmd = (BasicCommand) item;
                String group = formatCommandGroup(cmd.getGroup());
                MetadataTable.addTableRow(sb,
                    cmd.getName(),
                    MetadataScalarValues.getSynonym(cmd.getSynonym(), language),
                    group);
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
