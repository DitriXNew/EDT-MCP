/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;

/** Looks up columns within the attribute or its additional table. */
public final class FormColumnLookup
{
    private FormColumnLookup() {}

    /**
     * Finds a COLUMN of a collection-typed form attribute by programmatic name, or {@code null}.
     * A column lives in its owner's own {@code columns} namespace - not the form-wide item tree - so
     * a name check for a column has to be made here rather than against the items (issue #381).
     *
     * @param attribute the OWNING form attribute, tx-bound
     * @param name the column's programmatic name
     * @return the column, or {@code null} when the attribute has no such column
     */
    public static EObject findColumn(EObject attribute, String name)
    {
        return FormItemLookup.findByName(FormModelAccess.referenceList(attribute, FEATURE_COLUMNS), name);
    }

    static EObject additionalColumnEntry(EObject owner, List<String> segments)
    {
        for (EObject entry : FormModelAccess.referenceList(owner, FEATURE_ADDITIONAL_COLUMNS))
        {
            if (FormDataPathWriter.sameDataPath(FormModelAccess.singleReference(entry, FEATURE_TABLE_PATH), segments))
            {
                return entry;
            }
        }
        return null;
    }

    /** Finds a name in the addressed direct/additional column namespace. */
    public static EObject findColumn(EObject formModel, FormMemberRef ref, String name)
    {
        return FormItemLookup.findByName(columnSiblingsOf(formModel, ref), name);
    }

    /** The addressed column namespace, empty when the owner or additional-column entry is absent. */
    public static EList<EObject> columnSiblingsOf(EObject formModel, FormMemberRef ref)
    {
        EObject owner = FormMemberLookup.findFormAttribute(formModel, ref.ownerAttributeName);
        EObject container = ref.isAdditionalColumn()
            ? additionalColumnEntry(owner, ref.additionalTablePath()) : owner;
        return FormModelAccess.referenceList(container, FEATURE_COLUMNS);
    }

    /** Advice for an additional-column miss, read while the form is tx-bound. */
    public static String additionalColumnAdvice(EObject formModel, FormMemberRef ref)
    {
        EObject owner = FormMemberLookup.findFormAttribute(formModel, ref.ownerAttributeName);
        if (owner == null)
        {
            return ": form attribute '" + ref.ownerAttributeName + "' does not exist"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (FormTableBindingRules.hasCollectionValueType(owner))
        {
            return ": attribute '" + FormModelValues.stringFeature(owner, FEATURE_NAME) + "' is an in-memory collection (" //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", FormTableBindingRules.valueTypeNames(owner)) + "); its columns are addressed as '...Attribute." //$NON-NLS-1$ //$NON-NLS-2$
                + FormModelValues.stringFeature(owner, FEATURE_NAME) + ".Column.<Name>'"; //$NON-NLS-1$
        }
        List<String> paths = new ArrayList<>();
        for (EObject entry : FormModelAccess.referenceList(owner, FEATURE_ADDITIONAL_COLUMNS))
        {
            paths.add(Objects.toString(FormColumnWriter.tablePathOfEntry(entry), "")); //$NON-NLS-1$
        }
        return ": attribute '" + FormModelValues.stringFeature(owner, FEATURE_NAME) + "' has no additional column '" + ref.name //$NON-NLS-1$ //$NON-NLS-2$
            + "' under '" + FormModelValues.stringFeature(owner, FEATURE_NAME) + '.' + String.join(".", ref.tablePathSegments) //$NON-NLS-1$ //$NON-NLS-2$
            + "'; its additional-column paths are: " + (paths.isEmpty() ? "(none)" : String.join(", ", paths)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
