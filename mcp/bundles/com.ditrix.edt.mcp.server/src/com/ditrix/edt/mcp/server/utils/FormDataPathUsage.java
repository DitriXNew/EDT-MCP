/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/** Tracks references when removing an item or replacing a dynamic-list binding. */
public final class FormDataPathUsage
{
    private FormDataPathUsage()
    {
    }

    /**
     * Removes a resolved form member and prunes any dynamic-list UseAlways registrations that only
     * the removed item subtree referenced. This is the symmetric delete path for registrations made
     * by {@link FormDataPathWriter#buildDataPath}; paths still referenced by another authored item are retained.
     *
     * @param formModel the editable form content model
     * @param target the resolved member to remove
     */
    public static void removeFormMember(EObject formModel, EObject target)
    {
        List<List<String>> removedPaths = itemDataPaths(target);
        EcoreUtil.remove(target);
        for (List<String> path : removedPaths)
        {
            FormDataPathWriter.removeUnusedDynamicListUseAlwaysPath(formModel, path);
        }
    }

    /** Collects the bound paths on a target FormItem and every authored FormItem below it. */
    private static List<List<String>> itemDataPaths(EObject target)
    {
        EClassifier formItem = target != null && target.eClass().getEPackage() != null
            ? target.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM) : null;
        if (!(formItem instanceof EClass) || !((EClass)formItem).isInstance(target))
        {
            return Collections.emptyList();
        }
        List<List<String>> paths = new ArrayList<>();
        Deque<EObject> pending = new ArrayDeque<>();
        pending.push(target);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            List<String> path = FormDataPathWriter.segmentsOf(FormModelAccess.singleReference(item, "dataPath")); //$NON-NLS-1$
            if (path.size() >= 2 && !containsDataPath(paths, path))
            {
                paths.add(path);
            }
            FormItemLookup.pushFormItems(item, (EClass)formItem, pending);
        }
        return paths;
    }

    private static boolean containsDataPath(List<List<String>> paths, List<String> expected)
    {
        for (List<String> path : paths)
        {
            if (sameSegments(path, expected))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean sameSegments(List<String> actual, List<String> expected)
    {
        if (actual.size() != expected.size())
        {
            return false;
        }
        for (int i = 0; i < actual.size(); i++)
        {
            if (!actual.get(i).equalsIgnoreCase(expected.get(i)))
            {
                return false;
            }
        }
        return true;
    }

    /** Whether any remaining authored form item references the path. */
    static boolean formReferencesDataPath(EObject formModel, List<String> path)
    {
        return itemBoundTo(formModel, path) != null;
    }

    /**
     * The first authored form item bound to {@code path} in any language of its binding (see
     * {@link FormAttributePaths#bindsAnySpelling}).
     *
     * @param formModel the form content model
     * @param path the data path segments
     * @return the item, or {@code null} when no item is bound to the path
     */
    public static EObject itemBoundTo(EObject formModel, List<String> path)
    {
        List<List<String>> spellings = Collections.singletonList(path);
        return itemBoundTo(formModel, dataPath -> FormAttributePaths.bindsAnySpelling(dataPath, spellings));
    }

    /**
     * The first authored form item whose {@code dataPath} satisfies {@code boundTo}.
     *
     * @param formModel the form content model
     * @param boundTo tests an item's data path object (never {@code null})
     * @return the item, or {@code null} when no item's path qualifies
     */
    public static EObject itemBoundTo(EObject formModel, Predicate<EObject> boundTo)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            return null;
        }
        Deque<EObject> pending = new ArrayDeque<>();
        FormItemLookup.pushFormItems(formModel, (EClass)formItem, pending);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            EObject dataPath = FormModelAccess.singleReference(item, "dataPath"); //$NON-NLS-1$
            if (dataPath != null && boundTo.test(dataPath))
            {
                return item;
            }
            FormItemLookup.pushFormItems(item, (EClass)formItem, pending);
        }
        return null;
    }
}
