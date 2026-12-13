/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;

/** Bounded diagnostic text for differences between DCS model nodes. */
final class DcsModelDifference
{
    private DcsModelDifference() { }

    private static final int MAX_VALUE_CHARS = 160;

    static String difference(String path, Object expected, Object actual)
    {
        return path + ": expected " + canonicalValue(expected) //$NON-NLS-1$
            + ", actual " + canonicalValue(actual); //$NON-NLS-1$
    }

    private static String canonicalValue(Object value)
    {
        String result;
        if (value == null)
        {
            result = "<null>"; //$NON-NLS-1$
        }
        else if (value instanceof EObject)
        {
            result = ((EObject)value).eClass().getName();
        }
        else
        {
            result = value.toString();
        }
        if (result.length() <= MAX_VALUE_CHARS)
        {
            return result;
        }
        return result.substring(0, MAX_VALUE_CHARS - 1) + '\u2026';
    }
}
