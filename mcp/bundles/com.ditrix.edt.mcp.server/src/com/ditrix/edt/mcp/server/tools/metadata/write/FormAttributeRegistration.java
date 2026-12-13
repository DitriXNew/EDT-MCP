/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataRegistration.directChildren;
import static com.ditrix.edt.mcp.server.utils.MetadataRegistration.directChildText;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;

import org.w3c.dom.Element;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.SecureXml;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.RegistrationState;

/** Verifies a deleted form attribute or column against the persisted Form.form XML. */
public final class FormAttributeRegistration
{

    private FormAttributeRegistration() {}

    /** ABSENT when the Form.form bytes no longer declare the attribute (or column), PRESENT when they do. */
    public static RegistrationState formAttributeState(byte[] form, String attribute, String column)
    {
        return formAttributeState(form, attribute, column, null);
    }

    public static RegistrationState formAttributeState(byte[] form, String attribute, String column, String tablePath)
    {
        if (form == null || attribute == null)
        {
            return RegistrationState.UNVERIFIABLE;
        }
        try
        {
            Element root = SecureXml.documentBuilderFactory().newDocumentBuilder()
                .parse(new ByteArrayInputStream(form)).getDocumentElement();
            return declaresFormAttribute(root, attribute, column, tablePath) ? RegistrationState.PRESENT
                : RegistrationState.ABSENT;
        }
        catch (Exception e)
        {
            Log.error("delete_metadata: could not parse Form.form to confirm the attribute delete", e); //$NON-NLS-1$
            return RegistrationState.UNVERIFIABLE;
        }
    }

    static boolean declaresFormAttribute(Element root, String attribute, String column, String tablePath)
    {
        for (Element candidate : directChildren(root, "attributes")) //$NON-NLS-1$
        {
            if (!attribute.equalsIgnoreCase(directChildText(candidate, "name"))) //$NON-NLS-1$
            {
                continue;
            }
            if (column == null)
            {
                return true;
            }
            List<Element> containers = columnContainers(candidate, tablePath);
            for (Element container : containers)
            {
                for (Element columnElement : directChildren(container, "columns")) //$NON-NLS-1$
                {
                    if (column.equalsIgnoreCase(directChildText(columnElement, "name"))) //$NON-NLS-1$
                    {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static List<Element> columnContainers(Element candidate, String tablePath)
    {
        List<Element> containers = new ArrayList<>();
        if (tablePath == null)
        {
            containers.add(candidate);
        }
        else
        {
            for (Element entry : directChildren(candidate, "additionalColumns")) //$NON-NLS-1$
            {
                for (Element path : directChildren(entry, "tablePath")) //$NON-NLS-1$
                {
                    if (tablePath.equalsIgnoreCase(pathOf(path)))
                    {
                        containers.add(entry);
                    }
                }
            }
        }
        return containers;
    }

    private static String pathOf(Element path)
    {
        List<String> segments = new ArrayList<>();
        for (Element segment : directChildren(path, "segments")) //$NON-NLS-1$
        {
            segments.add(segment.getTextContent().trim());
        }
        return String.join(".", segments); //$NON-NLS-1$
    }
}
