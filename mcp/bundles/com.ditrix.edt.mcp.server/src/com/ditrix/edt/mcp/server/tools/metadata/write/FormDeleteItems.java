/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.ownNameOf;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.FormAttributeAdditionalColumns;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.FormModelValidator;

/** Formats the members, bindings and detached objects affected by a form deletion. */
final class FormDeleteItems
{
    private FormDeleteItems()
    {
    }

    /** The dotted table path of an additional-column entry, or {@code ""}. */
    static String tablePathOf(EObject entry)
    {
        return dottedOf(entry instanceof FormAttributeAdditionalColumns
            ? ((FormAttributeAdditionalColumns)entry).getTablePath() : null);
    }

    /** A data path's segments joined by dots, or {@code ""} for none. */
    static String dottedOf(AbstractDataPath path)
    {
        return path == null ? "" : String.join(".", path.getSegments()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** One {name, type[, dataPath][, contained][, unbound]} entry for a form member. */
    static Map<String, Object> itemEntry(EObject item, String dataPath, boolean contained,
        boolean unbound)
    {
        Map<String, Object> entry = FormObjectContent.formItem(ownNameOf(item), item.eClass().getName());
        if (dataPath != null && !dataPath.isEmpty())
        {
            entry.put(FormDeleteResult.KEY_DATA_PATH, dataPath);
        }
        if (contained)
        {
            entry.put(FormDeleteResult.KEY_CONTAINED, Boolean.TRUE);
        }
        if (unbound)
        {
            entry.put(FormDeleteResult.KEY_UNBOUND, Boolean.TRUE);
        }
        return entry;
    }

    /** One {name: feature, type, extInfo, detached} entry for an extInfo object EDT detaches. */
    static Map<String, Object> detachedEntry(FormAttributeDeletion.Detached detached)
    {
        Map<String, Object> entry = FormObjectContent.formItem(detached.feature, detached.object.eClass().getName());
        entry.put(FormDeleteResult.KEY_EXT_INFO, detached.extInfo);
        entry.put(FormDeleteResult.KEY_DETACHED, Boolean.TRUE);
        return entry;
    }

    /** " the attribute's DynamicListExtInfo.listSettings (DataCompositionSettings)" per entry, joined. */
    static String detachedNamesOf(List<Map<String, Object>> entries)
    {
        List<String> names = new ArrayList<>();
        for (Map<String, Object> entry : entries)
        {
            names.add(entry.get(FormDeleteResult.KEY_EXT_INFO) + "." + entry.get("name") + " (" + entry.get("type") + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        }
        return String.join(", ", names); //$NON-NLS-1$
    }

    /** The EClass name of the form root's extInfo, or {@code null} when it has none. */
    static String rootExtInfoKind(EObject formModel)
    {
        EStructuralFeature feature = formModel.eClass().getEStructuralFeature("extInfo"); //$NON-NLS-1$
        Object value = feature instanceof EReference && !feature.isMany() ? formModel.eGet(feature) : null;
        return value instanceof EObject ? ((EObject)value).eClass().getName() : null;
    }

    /** Splits removal entries into the directly removed ones and those only contained in them. */
    static List<Map<String, Object>> entriesWhere(List<Map<String, Object>> entries, boolean contained)
    {
        List<Map<String, Object>> picked = new ArrayList<>();
        for (Map<String, Object> entry : entries)
        {
            if (Boolean.TRUE.equals(entry.get(FormDeleteResult.KEY_CONTAINED)) == contained)
            {
                picked.add(entry);
            }
        }
        return picked;
    }

    /** " (A, B, C)" for the first listed entries, "" when there are none. */
    static String namesOf(List<Map<String, Object>> entries)
    {
        if (entries.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        List<String> names = new ArrayList<>();
        for (Map<String, Object> entry : entries.subList(0, Math.min(entries.size(), FormDeleteResult.MAX_LISTED_BOUND_ITEMS)))
        {
            names.add(String.valueOf(entry.get("name"))); //$NON-NLS-1$
        }
        return " (" + String.join(", ", names) //$NON-NLS-1$ //$NON-NLS-2$
            + (entries.size() > FormDeleteResult.MAX_LISTED_BOUND_ITEMS ? ", ..." : "") + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The note for deleting the form's MAIN attribute: the root extInfo and its handlers stay, as in
     * the designer, and validate_form_model reports the leftover.
     */
    static String mainNote(boolean main, String rootExtInfo, boolean done)
    {
        if (!main)
        {
            return ""; //$NON-NLS-1$
        }
        String verb = done ? " was" : " is"; //$NON-NLS-1$ //$NON-NLS-2$
        return " It" + verb + " the form's MAIN attribute" //$NON-NLS-1$ //$NON-NLS-2$
            + (rootExtInfo == null ? "." //$NON-NLS-1$
                : "; the form root's " + rootExtInfo + " and the event handlers inside it are kept, as " //$NON-NLS-1$ //$NON-NLS-2$
                    + "the designer keeps them - validate_form_model reports it as '" //$NON-NLS-1$
                    + FormModelValidator.CODE_ORPHAN_FORM_EXT_INFO + "'."); //$NON-NLS-1$
    }
}
