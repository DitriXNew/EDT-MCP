/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormColumnSource.AdditionalColumnTable;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

/** Writes direct collection columns and additional columns under canonical table paths. */
public final class FormColumnWriter
{
    private static final String FORM_ATTRIBUTE_NOT_FOUND = "Form attribute not found: "; //$NON-NLS-1$
    private static final String FORM_ATTRIBUTE = "Form attribute '"; //$NON-NLS-1$

    private FormColumnWriter()
    {
    }

    /**
     * Creates a COLUMN on a collection-typed form attribute ({@code ValueTable} / {@code ValueTree}),
     * fully reflectively. The column is a {@code FormAttributeColumn}: it has no own features, only the
     * {@code AbstractFormAttribute} ones (name / id / valueType / title), so this mirrors
     * {@link FormAttributeWriter#createAttribute} except that it instantiates from the OWNER's {@code columns} feature and
     * allocates the id from the FORM-WIDE attribute id space attributes and columns share. Its type is
     * then set with {@code modify_metadata}, like an attribute's. Issue #295.
     *
     * @param formModel the tx-bound form model
     * @param name the new column's programmatic name
     * @param ownerAttributeName the name of the form attribute the column belongs to
     * @param titleLanguage the language code for {@code title}, or {@code null}
     * @param title the optional column title
     * @param createdKind out-parameter: the created EClass name
     * @return {@code null} on success, or an actionable error
     */
    static String createColumn(EObject formModel, String name, String ownerAttributeName,
        String titleLanguage, String title, String[] createdKind)
    {
        if (ownerAttributeName == null || ownerAttributeName.isEmpty())
        {
            return "A column FQN must name its owning form attribute: " //$NON-NLS-1$
                + "'...Form.FormName.Attribute.AttrName.Column.ColumnName'."; //$NON-NLS-1$
        }
        EObject owner = FormMemberLookup.findFormAttribute(formModel, ownerAttributeName);
        if (owner == null)
        {
            return FORM_ATTRIBUTE_NOT_FOUND + ownerAttributeName
                + ". Create it first, then add its columns."; //$NON-NLS-1$
        }
        if (!FormTableBindingRules.hasCollectionValueType(owner))
        {
            return FORM_ATTRIBUTE + ownerAttributeName + "' is not a collection, so it cannot " //$NON-NLS-1$
                + "hold columns. Set its type first: modify_metadata with " //$NON-NLS-1$
                + "{name:'type', value:{types:[{kind:'ValueTable'}]}} (or ValueTree)."; //$NON-NLS-1$
        }
        if (FormItemLookup.findByName(FormModelAccess.referenceList(owner, FEATURE_COLUMNS), name) != null)
        {
            return "Form attribute column already exists: " + ownerAttributeName + '.' + name; //$NON-NLS-1$
        }
        return addAttributeColumn(formModel, owner, name, titleLanguage, title, createdKind);
    }

    private static String addAttributeColumn(EObject formModel, EObject container, String name,
        String titleLanguage, String title, String[] createdKind)
    {
        EObject column = FormModelAccess.createFromFeatureType(container, FEATURE_COLUMNS);
        if (column == null)
        {
            throw FormModelAccess.modelLacks("Cannot create an attribute column for this form model."); //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(column, FEATURE_NAME, name);
        FormModelValues.setIntFeature(column, FEATURE_ID, FormIdAllocation.nextAttributeId(formModel));
        FormAttributeWriter.setDefaultValueType(column);
        FormAttributeWriter.applyFormAttributeDefaults(column);
        FormModelValues.applyTitle(column, titleLanguage, title);
        FormModelAccess.addToList(container, FEATURE_COLUMNS, column);
        FormModelValues.recordKind(column, createdKind);
        return null;
    }

    static String createAdditionalColumn(EObject formModel, String name, String ownerName, // NOSONAR mirrors createMember
        String tableToken, String titleLanguage, String title, String[] createdKind, String[] createdTablePath)
    {
        EObject owner = FormMemberLookup.findFormAttribute(formModel, ownerName);
        if (owner == null)
        {
            return FORM_ATTRIBUTE_NOT_FOUND + ownerName + ". Create it first, then add its columns."; //$NON-NLS-1$
        }
        String invalid = additionalColumnOwnerError(owner, ownerName);
        if (invalid != null)
        {
            return invalid;
        }
        AdditionalColumnTable table = FormColumnSource.resolveAdditionalColumnTable(formModel, FormModelValues.stringFeature(owner, FEATURE_NAME),
            List.of(tableToken));
        if (table.error != null)
        {
            return table.error;
        }
        EObject entry = FormColumnLookup.additionalColumnEntry(owner, table.segments);
        if (FormItemLookup.findByName(FormModelAccess.referenceList(entry, FEATURE_COLUMNS), name) != null || containsName(table.childNames, name))
        {
            return additionalColumnClash(name, table.segments);
        }
        if (entry == null)
        {
            entry = newEntry(formModel, owner, table);
        }
        String error = addAttributeColumn(formModel, entry, name, titleLanguage, title, createdKind);
        if (error == null && createdTablePath != null)
        {
            createdTablePath[0] = tablePathOfEntry(entry);
        }
        return error;
    }

    private static EObject newEntry(EObject formModel, EObject owner, AdditionalColumnTable table)
    {
        EObject entry = FormModelAccess.createFromFeatureType(owner, FEATURE_ADDITIONAL_COLUMNS);
        if (entry == null)
        {
            throw FormModelAccess.modelLacks("Cannot create additional columns for this form model."); //$NON-NLS-1$
        }
        // A NEW entry takes EDT's canonical spelling. A reused entry, even a case variant, keeps its
        // stored path: its bound items' dataPaths are keyed on it, EDT compares PathKey exactly, and a
        // rewrite here would detach them without rewriting their paths (issue #737 review).
        entry.eSet(entry.eClass().getEStructuralFeature(FEATURE_TABLE_PATH), FormDataPathWriter.newDataPath(formModel, table.segments));
        FormModelAccess.addToList(owner, FEATURE_ADDITIONAL_COLUMNS, entry);
        return entry;
    }

    private static String additionalColumnOwnerError(EObject owner, String ownerName)
    {
        if (FormTableBindingRules.hasCollectionValueType(owner))
        {
            return FORM_ATTRIBUTE + ownerName + "' is an in-memory collection (" //$NON-NLS-1$
                + String.join(", ", FormTableBindingRules.valueTypeNames(owner)) + "); its columns are addressed as '...Attribute." //$NON-NLS-1$ //$NON-NLS-2$
                + ownerName + ".Column.<Name>'."; //$NON-NLS-1$
        }
        if (FormDynamicListWriter.isDynamicListAttribute(owner))
        {
            return FORM_ATTRIBUTE + ownerName + "' is a dynamic list; its columns come from the query."; //$NON-NLS-1$
        }
        return null;
    }

    static boolean containsName(List<String> names, String name)
    {
        return names.stream().anyMatch(candidate -> candidate != null && candidate.equalsIgnoreCase(name));
    }

    private static String additionalColumnClash(String name, List<String> path)
    {
        return "Form attribute column already exists or conflicts with a table property: '" + name //$NON-NLS-1$
            + "' under '" + String.join(".", path) + "'. Pick a different name."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Canonical stored table path of an already-resolved additional column, copied out of the model;
     * {@code null} when the column is null or does not sit in an additional-column entry.
     */
    public static String tablePathOfAdditionalColumn(EObject column)
    {
        return column == null || column.eContainer() == null ? null : tablePathOfEntry(column.eContainer());
    }

    static String tablePathOfEntry(EObject entry)
    {
        EObject tablePath = FormModelAccess.singleReference(entry, FEATURE_TABLE_PATH);
        return tablePath == null ? null : String.join(".", FormDataPathWriter.segmentsOf(tablePath)); //$NON-NLS-1$
    }

    /** The same EDT table-child name check used by creation and form rename. */
    public static String additionalColumnNameError(EObject formModel, FormMemberRef ref, String newName)
    {
        if (!ref.isAdditionalColumn() || ref.name.equalsIgnoreCase(newName))
        {
            return null;
        }
        EObject owner = FormMemberLookup.findFormAttribute(formModel, ref.ownerAttributeName);
        if (owner == null)
        {
            return FORM_ATTRIBUTE_NOT_FOUND + ref.ownerAttributeName;
        }
        AdditionalColumnTable table = FormColumnSource.resolveAdditionalColumnTable(formModel, FormModelValues.stringFeature(owner, FEATURE_NAME),
            ref.tablePathSegments);
        if (table.error != null)
        {
            return table.error;
        }
        return containsName(table.childNames, newName) ? additionalColumnClash(newName, table.segments) : null;
    }
}
