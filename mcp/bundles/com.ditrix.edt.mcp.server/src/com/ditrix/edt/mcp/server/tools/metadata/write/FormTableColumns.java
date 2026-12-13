/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.MetadataScope;

/** Resolves the default columns for a form table bound to a tabular section. */
final class FormTableColumns
{
    private FormTableColumns() {}

    /**
     * Resolves the attribute names of the tabular section a table's {@code dataPath} addresses, so the
     * table can auto-generate one column per attribute - the way the designer does on a TS drop. Reads
     * the form owner (parsed from {@code formPath} = {@code Type.Object.forms.FormName}) and its tabular
     * section named by the {@code dataPath} tail ({@code Object.<TS>}). Best-effort: returns an empty
     * list when the owner / tabular section cannot be resolved (the table is still created, with just
     * the standard LineNumber column).
     */
    static List<String> resolve(MetadataScope scope, String formPath,
        String dataPath)
    {
        List<String> columns = new java.util.ArrayList<>();
        if (dataPath == null || dataPath.isEmpty() || formPath == null)
        {
            return columns;
        }
        String[] seg = formPath.split("\\."); //$NON-NLS-1$
        FormAddress address = FormAddress.ofPath(formPath);
        if (seg.length < 2 || (address != null && address.isNested()))
        {
            // Tables of an external data source have no tabular sections to take columns from.
            return columns;
        }
        MdObject owner = scope.findObject(seg[0], seg[1]);
        if (!(owner instanceof EObject))
        {
            return columns;
        }
        return tabularSectionColumns(owner, dataPath, columns);
    }

    private static List<String> tabularSectionColumns(MdObject owner, String dataPath, List<String> columns)
    {
        int dot = dataPath.indexOf('.');
        String tsName = dot >= 0 ? dataPath.substring(dot + 1) : dataPath;
        EStructuralFeature tsFeat = ((EObject)owner).eClass().getEStructuralFeature("tabularSections"); //$NON-NLS-1$
        if (tsFeat == null || !(((EObject)owner).eGet(tsFeat) instanceof List<?>))
        {
            return columns;
        }
        for (Object ts : (List<?>)((EObject)owner).eGet(tsFeat))
        {
            if (ts instanceof MdObject && tsName.equalsIgnoreCase(((MdObject)ts).getName()))
            {
                collectAttributeNames((EObject)ts, columns);
                break;
            }
        }
        return columns;
    }

    /** Appends the names of {@code ts}'s {@code attributes} to {@code out} (reflective, best-effort). */
    private static void collectAttributeNames(EObject ts, List<String> out)
    {
        EStructuralFeature attrFeat = ts.eClass().getEStructuralFeature("attributes"); //$NON-NLS-1$
        if (attrFeat != null && ts.eGet(attrFeat) instanceof List<?>)
        {
            for (Object attr : (List<?>)ts.eGet(attrFeat))
            {
                if (attr instanceof MdObject)
                {
                    out.add(((MdObject)attr).getName());
                }
            }
        }
    }
}
