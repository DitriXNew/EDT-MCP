/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Compares the data paths of attributes and columns, including localized spellings. */
public final class FormAttributePaths
{
    private FormAttributePaths() {}

    /**
     * The data-path PREFIX that addresses {@code member} itself: {@code [Rows]} for a form attribute,
     * {@code [Rows, Price]} for one of its columns. An item is bound "below" the member when its path
     * starts with this prefix and carries at least one more segment - matching on the leaf name alone
     * would never fire for a column, whose name sits at the second segment.
     *
     * @param member a form attribute or one of its columns
     * @return the prefix segments, empty when the member is unnamed
     */
    static List<String> ownDataPath(EObject member)
    {
        List<String> path = new ArrayList<>();
        String name = member == null ? null : FormModelValues.stringFeature(member, FEATURE_NAME);
        if (name == null || name.isEmpty())
        {
            return path;
        }
        EObject owner = member.eContainer();
        String ownerName = owner == null ? null : FormModelValues.stringFeature(owner, FEATURE_NAME);
        // A column's owner is the attribute that holds it in `columns`; a form root has no name.
        if (ownerName != null && !ownerName.isEmpty()
            && owner.eClass().getEStructuralFeature(FEATURE_COLUMNS) instanceof EReference)
        {
            path.add(ownerName);
        }
        path.add(name);
        return path;
    }

    /** Whether {@code segments} starts with {@code prefix}, compared the way {@code findByName} resolves. */
    static boolean startsWithIgnoreCase(String[] segments, List<String> prefix)
    {
        for (int i = 0; i < prefix.size(); i++)
        {
            if (!prefix.get(i).equalsIgnoreCase(segments[i]))
            {
                return false;
            }
        }
        return true;
    }

    /** Whether {@code names} holds {@code candidate}, compared the way {@code findByName} resolves. */
    static boolean containsIgnoreCase(List<String> names, String candidate)
    {
        for (String name : names)
        {
            if (name != null && name.equalsIgnoreCase(candidate))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The dot-split segments of an item's bound {@code dataPath}, or an empty array when unbound.
     * Reads the path through {@link FormDataPathWriter#segmentsOf} so the two callers that ask this question of an
     * ITEM and the ones that ask it of a {@code DataPath} cannot drift apart on what a segment is.
     */
    static String[] dataPathSegments(EObject item)
    {
        List<String> segments = FormDataPathWriter.segmentsOf(FormModelAccess.singleReference(item, "dataPath")); //$NON-NLS-1$
        return segments.toArray(new String[0]);
    }

    /**
     * Whether an ITEM's binding names one of {@code spellings}: a legacy multi-language path in every
     * language it stores, not only the active one; segments compare case-insensitively. A stored
     * use-always registration is read by its active language instead, as EDT reads it.
     *
     * @param dataPath the item's data path object, may be {@code null}
     * @param spellings the path's spellings
     * @return whether the binding names the path
     */
    @SuppressWarnings("unchecked")
    public static boolean bindsAnySpelling(EObject dataPath, List<List<String>> spellings)
    {
        if (dataPath == null)
        {
            return false;
        }
        EStructuralFeature languages = dataPath.eClass().getEStructuralFeature("paths"); //$NON-NLS-1$
        if (languages instanceof EReference && languages.isMany() && dataPath.eGet(languages) instanceof List<?>)
        {
            for (Object language : (List<Object>)dataPath.eGet(languages))
            {
                if (language instanceof EObject && bindsAnySpelling((EObject)language, spellings))
                {
                    return true;
                }
            }
            return false;
        }
        return matchesPath(dataPath, spellings);
    }

    private static boolean matchesPath(EObject dataPath, List<List<String>> spellings)
    {
        for (List<String> spelling : spellings)
        {
            if (FormDataPathWriter.sameDataPath(dataPath, spelling))
            {
                return true;
            }
        }
        return false;
    }
}
