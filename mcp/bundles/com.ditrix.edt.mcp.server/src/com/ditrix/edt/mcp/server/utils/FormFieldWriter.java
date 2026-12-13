/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.DataPathPlan;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;

/** Validates field paths and creates standalone fields and table columns. */
final class FormFieldWriter
{
    private FormFieldWriter()
    {
    }

    /** Form-local field rules, shared by the binding planner and therefore by create and modify. */
    static String fieldDataPathError(EObject formModel, String attrName)
    {
        // The field binds to a form attribute by name. A DOTTED path binds to a SUB-attribute of the
        // head form attribute, and WHICH head it is decides what the tail may name:
        //   - a COLLECTION attribute (ValueTable / ValueTree, e.g. "Rows.Price"): the tail must name // NOSONAR explanatory prose, not commented-out code
        //     one of ITS columns - the only sub-name such an attribute has, so it is checkable here, // NOSONAR explanatory prose, not commented-out code
        //     and so is what may follow that column (see NestedAddressing); // NOSONAR explanatory prose, not commented-out code
        //   - a dynamic-list attribute (e.g. "List.Number"): the tail is one of its query fields // NOSONAR explanatory prose, not commented-out code
        //     (auto-filled by EDT - not a model attribute), so it is NOT checkable here; // NOSONAR explanatory prose, not commented-out code
        //   - the form's MAIN object attribute (e.g. "Object.Number"): the tail is a sub-attribute of // NOSONAR explanatory prose, not commented-out code
        //     the object TYPE, likewise outside this model. // NOSONAR explanatory prose, not commented-out code
        // The collection case is decided FIRST and on its own: it used to hang off "neither a list nor
        // main", so a collection attribute that also carried main=true (a generated Object attribute
        // retyped to ValueTable) took the main shortcut and had its columns validated by nobody - any
        // tail was accepted and the field bound to nothing (issue #295 review).
        int dot = attrName.indexOf('.');
        String headAttr = dot > 0 ? attrName.substring(0, dot) : attrName;
        EObject boundAttribute = FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), headAttr);
        if (boundAttribute == null)
        {
            return "Form attribute '" + headAttr + "' not found - create it first, then bind the field " //$NON-NLS-1$ //$NON-NLS-2$
                + "to it (so the data path resolves)."; //$NON-NLS-1$
        }
        if (dot > 0)
        {
            return columnPathError(boundAttribute, attrName, headAttr, dot);
        }
        return null;
    }

    private static String columnPathError(EObject boundAttribute, String attrName, String headAttr, int dot)
    {
        // Only the FIRST tail segment is checked - it is the column. Anything deeper walks INTO
        // that column's own type ('Rows.Product.Description' through a reference column), which
        // this model cannot resolve; taking the whole tail as one column name refused those paths
        // outright (issue #295 review).
        String tail = attrName.substring(dot + 1);
        int nextDot = tail.indexOf('.');
        String columnName = nextDot > 0 ? tail.substring(0, nextDot) : tail;
        if (FormTableBindingRules.hasCollectionValueType(boundAttribute))
        {
            EObject column = FormItemLookup.findByName(FormModelAccess.referenceList(boundAttribute, FEATURE_COLUMNS), columnName);
            // A path that CONTINUES past the column ('Rows.Price.Amount') walks into the column's
            // own type, and what it may find there is THREE-valued, not two - which is why the
            // decision is delegated to NestedAddressing rather than to one predicate here:
            //   - the type carries no members at all (String, UUID, ...): nothing to resolve; // NOSONAR explanatory prose, not commented-out code
            //   - the type is an in-memory COLLECTION: its members would be columns, and the form // NOSONAR explanatory prose, not commented-out code
            //     metamodel gives a COLUMN no `columns` of its own, so they can never be declared; // NOSONAR explanatory prose, not commented-out code
            //   - anything else (a reference, a composite carrying one, a not-yet-typed column): // NOSONAR explanatory prose, not commented-out code
            //     its members live in metadata this writer cannot read, so the path is allowed. // NOSONAR explanatory prose, not commented-out code
            // Reading "not terminal" as "allowed" collapsed the middle case into the last one and
            // accepted 'Rows.Nested.Price' whenever the column existed (issue #295 review).
            if (column != null && nextDot > 0)
            {
                String nestedErr = FormTableBindingRules.nestedAddressingError(FormTableBindingRules.nestedAddressingOf(column), attrName,
                    headAttr, columnName);
                if (nestedErr != null)
                {
                    return nestedErr;
                }
            }
            if (column == null)
            {
                return "Form attribute '" + headAttr + "' has no column '" + columnName //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. Create it first with create_metadata on '...Attribute." + headAttr //$NON-NLS-1$
                    + ".Column." + columnName + "', then bind the field to it."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    /** A FormField bound to a form attribute via its dataPath (a generic InputField the user can refine). */
    static String createField(EObject formModel, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String attrName, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        DataPathPlan pathPlan = FormDataPathPlanner.planDataPath(formModel, Kind.FIELD, attrName);
        if (pathPlan.error != null)
        {
            return pathPlan.error;
        }
        attrName = pathPlan.path;
        if (FormItemLookup.findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = FormItemPlacement.containerFor(formModel, parentName);
        if (container == null)
        {
            return FormItemPlacement.parentNotFound(parentName);
        }
        EObject item = FormModelAccess.createFromClassifier(formModel, ECLASS_FORM_FIELD);
        if (item == null)
        {
            throw FormModelAccess.modelLacks("Cannot create a form field for this form model."); //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(item, FEATURE_NAME, name);
        FormItemChildren.applyVisibleDefaults(item);
        FormModelValues.setIntFeature(item, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        // dataPath: a contained DataPath whose segments are the DOT-SPLIT parts of attrName, so the
        // validator resolves it segment by segment - a plain attribute ("Price" -> ["Price"]) and a
        // dynamic-list column ("List.Number" -> ["List", "Number"]) alike. A single dotted segment
        // would be read as one object name and flagged form-data-path. (objects is transient - the
        // form's derived data recomputes it.)
        FormDataPathWriter.buildDataPath(formModel, item, attrName);
        // Pure-model default field type (InputField + a fresh InputFieldExtInfo), as the platform's
        // own factory does before the value type is known.
        FormEnumValues.setEnumFeature(item, FEATURE_TYPE, "InputField"); //$NON-NLS-1$
        FormItemExtInfo.setExtInfoClassifier(formModel, item, ECLASS_INPUT_FIELD_EXT_INFO);
        // The designer's new-field defaults (FormObjectFactory.newFormField / newInputFieldExtInfo); // NOSONAR explanatory comment, not commented-out code
        // the booleans default to false in the model, so without them a created field renders with
        // no table header/footer, no wrap and a read-only text box. 'Auto'-valued enums are the
        // model defaults (literal 0) and stay unset, like the XMI omits them.
        FormModelValues.setBooleanFeature(item, "showInHeader", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeature(item, "showInFooter", true); //$NON-NLS-1$
        FormEnumValues.setEnumFeature(item, "headerHorizontalAlign", "Left"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(item, FEATURE_EDIT_MODE, "Enter"); //$NON-NLS-1$
        EObject extInfo = FormModelAccess.singleReference(item, FEATURE_EXT_INFO);
        if (extInfo != null)
        {
            FormModelValues.setBooleanFeature(extInfo, KEY_AUTO_MAX_WIDTH, true);
            FormModelValues.setBooleanFeature(extInfo, KEY_AUTO_MAX_HEIGHT, true);
            FormModelValues.setBooleanFeature(extInfo, "wrap", true); //$NON-NLS-1$
            FormModelValues.setBooleanFeature(extInfo, "chooseType", true); //$NON-NLS-1$
            FormModelValues.setBooleanFeature(extInfo, "typeDomainEnabled", true); //$NON-NLS-1$
            FormModelValues.setBooleanFeature(extInfo, "textEdit", true); //$NON-NLS-1$
        }
        FormModelValues.applyTitle(item, titleLanguage, title);
        FormModelAccess.addToList(container, FEATURE_ITEMS, item);
        // A field carries both designer auto-children (context menu + extended tooltip).
        FormItemChildren.addAutoChildren(formModel, item, true, russianAutoNames);
        FormModelValues.recordKind(item, createdKind);
        return null;
    }

    /**
     * Builds one table column: an {@code InputField} {@code FormField} bound to {@code columnDataPath},
     * with the designer column defaults ({@code InputFieldExtInfo} + flags) and the auto-children, added
     * to the table. The designer makes every tabular-section column - including the row-number column -
     * an input field.
     */
    static void buildColumnField(EObject formModel, EObject table, String name,
        String columnDataPath, boolean russianAutoNames)
    {
        EObject column = FormModelAccess.createFromClassifier(formModel, ECLASS_FORM_FIELD);
        if (column == null)
        {
            return;
        }
        FormModelValues.setStringFeature(column, FEATURE_NAME, FormItemChildren.uniqueChildName(formModel, name, "")); //$NON-NLS-1$
        FormItemChildren.applyVisibleDefaults(column);
        FormModelValues.setIntFeature(column, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        FormDataPathWriter.buildDataPath(formModel, column, columnDataPath);
        FormEnumValues.setEnumFeature(column, FEATURE_TYPE, "InputField"); //$NON-NLS-1$
        FormModelValues.setBooleanFeature(column, "showInHeader", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeature(column, "showInFooter", true); //$NON-NLS-1$
        FormEnumValues.setEnumFeature(column, "headerHorizontalAlign", "Left"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(column, FEATURE_EDIT_MODE, "EnterOnInput"); //$NON-NLS-1$
        FormItemExtInfo.setExtInfoClassifier(formModel, column, ECLASS_INPUT_FIELD_EXT_INFO);
        EObject extInfo = FormModelAccess.singleReference(column, FEATURE_EXT_INFO);
        if (extInfo != null)
        {
            FormModelValues.setBooleanFeature(extInfo, KEY_AUTO_MAX_WIDTH, true);
            FormModelValues.setBooleanFeature(extInfo, KEY_AUTO_MAX_HEIGHT, true);
            FormModelValues.setBooleanFeature(extInfo, "wrap", true); //$NON-NLS-1$
            FormModelValues.setBooleanFeature(extInfo, "chooseType", true); //$NON-NLS-1$
            FormModelValues.setBooleanFeature(extInfo, "typeDomainEnabled", true); //$NON-NLS-1$
            FormModelValues.setBooleanFeature(extInfo, "textEdit", true); //$NON-NLS-1$
        }
        FormModelAccess.addToList(table, FEATURE_ITEMS, column);
        FormItemChildren.addAutoChildren(formModel, column, true, russianAutoNames);
    }
}
