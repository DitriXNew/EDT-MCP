/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

public final class BslSourceLocations
{
    private BslSourceLocations()
    {
    }

    /**
     * Gets the start line number of an EObject via NodeModelUtils.
     *
     * @param eObject the EObject
     * @return 1-based start line, or 0 if not found
     */
    public static int getStartLine(EObject eObject)
    {
        if (eObject == null)
        {
            return 0;
        }

        INode node = NodeModelUtils.findActualNodeFor(eObject);
        if (node != null)
        {
            return node.getStartLine();
        }

        return 0;
    }

    /**
     * Gets the end line number of an EObject via NodeModelUtils.
     *
     * @param eObject the EObject
     * @return 1-based end line, or 0 if not found
     */
    public static int getEndLine(EObject eObject)
    {
        if (eObject == null)
        {
            return 0;
        }

        INode node = NodeModelUtils.findActualNodeFor(eObject);
        if (node != null)
        {
            return node.getEndLine();
        }

        return 0;
    }

    /**
     * Gets the source text of an EObject via NodeModelUtils.
     *
     * @param eObject the EObject
     * @return source text or null if not found
     */
    public static String getSourceText(EObject eObject)
    {
        if (eObject == null)
        {
            return null;
        }

        INode node = NodeModelUtils.findActualNodeFor(eObject);
        if (node != null)
        {
            return node.getText();
        }

        return null;
    }
}
