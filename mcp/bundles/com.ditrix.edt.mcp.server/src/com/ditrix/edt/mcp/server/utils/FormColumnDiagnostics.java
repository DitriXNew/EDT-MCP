/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormColumnSource.AdditionalColumnTable;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.PropertyInfo;
import com._1c.g5.v8.dt.form.util.PropertyInfoUtil;

/** Reports missing owners, unavailable EDT services and invalid column paths. */
final class FormColumnDiagnostics
{
    private FormColumnDiagnostics() {}

    static AdditionalColumnTable missingTable(PropertyInfo parent, String token, int i,
        String ownerName, List<String> canonical)
    {
        List<String> tables = new ArrayList<>();
        for (PropertyInfo child : parent.getPropertyInfos())
        {
            if (PropertyInfoUtil.isTable(child))
            {
                tables.add(child.getName());
            }
        }
        return refusal("No such table '" + token + (i == 0 //$NON-NLS-1$
            ? "' on form attribute '" + ownerName : "' under '" + String.join(".", canonical)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "'; available tables: " //$NON-NLS-1$
            + (tables.isEmpty() ? "(none)" : String.join(", ", tables)) + '.'); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static AdditionalColumnTable ownerProblem(EObject formModel, String ownerName)
    {
        if (!(formModel instanceof Form))
        {
            throw new IllegalStateException("the form model is not EDT's Form: " //$NON-NLS-1$
                + (formModel == null ? null : formModel.eClass().getName()));
        }
        EObject ownerAttribute = FormMemberLookup.findFormAttribute(formModel, ownerName);
        if (ownerAttribute == null)
        {
            return refusal("Form attribute not found: " + ownerName); //$NON-NLS-1$
        }
        if (FormTableBindingRules.valueTypeNames(ownerAttribute).isEmpty())
        {
            // An attribute with no declared type has no data tree below it, and never will: the
            // tree is derived from the type. Telling the caller to retry would loop forever.
            return refusal("Form attribute '" + ownerName + "' has no value type, so it shows no " //$NON-NLS-1$ //$NON-NLS-2$
                + "tabular section yet. Give the attribute an object type first (modify_metadata " //$NON-NLS-1$
                + "property 'type'), then add the column."); //$NON-NLS-1$
        }
        return null;
    }

    static AdditionalColumnTable refusal(String error)
    {
        return new AdditionalColumnTable(List.of(), List.of(), error);
    }

    static AdditionalColumnTable serviceUnavailable(String path, String service)
    {
        return refusal("Cannot resolve additional-column table '" + path + "': EDT's " + service //$NON-NLS-1$ //$NON-NLS-2$
            + " service is unavailable in this EDT, so retrying will not help; see the EDT log."); //$NON-NLS-1$
    }
}
