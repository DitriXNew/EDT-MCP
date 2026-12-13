/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsModelComparison.asEObject;
import static com.ditrix.edt.mcp.server.utils.DcsModelComparison.firstDifference;
import static com.ditrix.edt.mcp.server.utils.DcsModelDifference.difference;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

/** Ordered comparison of DCS attribute and reference values. */
final class DcsModelLists
{
    private DcsModelLists() { }

    static String listDifference(Object expected, Object actual, String path, boolean owned,
        EReference reference, Map<EObject, Set<EObject>> visited)
    {
        if (!(expected instanceof List<?>) || !(actual instanceof List<?>))
        {
            return difference(path, expected, actual);
        }
        List<?> expectedValues = (List<?>)expected;
        List<?> actualValues = (List<?>)actual;
        if (expectedValues.size() != actualValues.size())
        {
            return difference(path + "/@size", Integer.valueOf(expectedValues.size()), //$NON-NLS-1$
                Integer.valueOf(actualValues.size()));
        }
        for (int i = 0; i < expectedValues.size(); i++)
        {
            Object expectedValue = expectedValues.get(i);
            Object actualValue = actualValues.get(i);
            String itemPath = path + '/' + i;
            String itemDifference = compareItem(expectedValue, actualValue, itemPath,
                owned, reference, visited);
            if (itemDifference != null)
            {
                return itemDifference;
            }
        }
        return null;
    }

    private static String compareItem(Object expectedValue, Object actualValue, String itemPath,
        boolean owned, EReference reference, Map<EObject, Set<EObject>> visited)
    {
        if (reference == null)
        {
            return Objects.deepEquals(expectedValue, actualValue) ? null
                : difference(itemPath, expectedValue, actualValue);
        }
        else if (owned)
        {
            return firstDifference(asEObject(expectedValue), asEObject(actualValue),
                itemPath, visited);
        }
        else
        {
            return Objects.equals(expectedValue, actualValue) ? null
                : difference(itemPath, expectedValue, actualValue);
        }
    }
}
