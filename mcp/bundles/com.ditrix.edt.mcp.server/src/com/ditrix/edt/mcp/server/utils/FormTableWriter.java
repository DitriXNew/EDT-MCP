/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.DataPathPlan;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormTableBindingRules.TableBinding;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Creates a bound table and adds the columns and child controls appropriate to its source. */
public final class FormTableWriter
{
    private FormTableWriter()
    {
    }

    /** The standard tabular-section row-number attribute name, English / Russian script variant. */
    private static final String EN_LINE_NUMBER = "LineNumber"; //$NON-NLS-1$
    private static final String SUFFIX_SEARCH_CONTROL = "SearchControl"; //$NON-NLS-1$
    private static final String SUFFIX_VIEW_STATUS = "ViewStatus"; //$NON-NLS-1$
    // The three table additions: like the command bar and LineNumber, their auto-name suffix is
    // localized per script variant by the designer (verified against EDT's ru report_variant.form
    // template: СтрокаПоиска / СостояниеПросмотра / УправлениеПоиском).
    private static final String SUFFIX_SEARCH_STRING = "SearchString"; //$NON-NLS-1$
    private static final String SUFFIX_COMMAND_BAR = "CommandBar"; //$NON-NLS-1$
    private static final String FEATURE_SOURCE = "source"; //$NON-NLS-1$
    private static final String FEATURE_SEARCH_CONTROL_ADDITION = "searchControlAddition"; //$NON-NLS-1$
    private static final String FEATURE_VIEW_STATUS_ADDITION = "viewStatusAddition"; //$NON-NLS-1$
    private static final String FEATURE_SEARCH_STRING_ADDITION = "searchStringAddition"; //$NON-NLS-1$

    /**
     * Creates a {@code form:Table} bound to a tabular section, mirroring what the designer builds when
     * a tabular section is dropped on a form: the Table (dataPath {@code Object.<TabularSection>}), its
     * own command bar / context menu / extended tooltip, the table scalar defaults, and one column per
     * given tabular-section attribute (plus the standard {@code LineNumber} column). The column names
     * come from the metadata-aware caller (the form model alone cannot enumerate them); an empty list
     * yields a column-less table the caller can fill later.
     *
     * @param dataPath the tabular-section data path, e.g. {@code Object.Goods}
     * @param columnAttributeNames the tabular-section attribute names to materialize as input columns
     * @return {@code null} on success, or a human-readable error message
     */
    public static String createTable(EObject formModel, String name, String parentName, String dataPath, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        List<String> columnAttributeNames, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        DataPathPlan pathPlan = FormDataPathPlanner.planDataPath(formModel, Kind.TABLE, dataPath);
        if (pathPlan.error != null)
        {
            return pathPlan.error;
        }
        dataPath = pathPlan.path;
        TableBinding binding = pathPlan.tableBinding;
        if (FormItemLookup.findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = FormItemPlacement.containerFor(formModel, parentName);
        if (container == null)
        {
            return FormItemPlacement.parentNotFound(parentName);
        }
        EObject table = FormModelAccess.createFromClassifier(formModel, ECLASS_TABLE);
        if (table == null)
        {
            throw FormModelAccess.modelLacks("Cannot create a form table for this form model."); //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(table, FEATURE_NAME, name);
        FormItemChildren.applyVisibleDefaults(table);
        FormModelValues.setIntFeature(table, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        FormDataPathWriter.buildDataPath(formModel, table, dataPath);
        FormItemPairing.syncTableExtInfo(formModel, table);
        FormEnumValues.setEnumFeature(table, "titleLocation", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        applyTableDefaults(table);
        setUndefinedRowFilter(table);
        // The designer's table carries a title = its own name (hidden by titleLocation=None); use the
        // caller's explicit title when given, otherwise default to the table name. BOTH go under
        // titleLanguage: deriving the locale from the SCRIPT VARIANT instead ("ru"/"en") wrote the
        // generated title under a code the configuration may not declare - e.g. "en" in an en_CA-only
        // configuration - where nothing ever displays it (issue #298). The caller resolves that
        // locale from the configuration and passes it here even when it supplies no title.
        FormModelValues.applyTitle(table, titleLanguage, title != null && !title.isEmpty() ? title : name);
        FormModelAccess.addToList(container, FEATURE_ITEMS, table);
        addTableChildren(formModel, table, russianAutoNames);
        addColumns(formModel, table, name, dataPath, binding, russianAutoNames, columnAttributeNames);
        FormModelValues.recordKind(table, createdKind);
        return null;
    }

    private static void addTableChildren(EObject formModel, EObject table, boolean russianAutoNames)
    {
        // The table's own command bar carries a NORMAL id (only the form-root bar uses the -1 sentinel).
        addTableAutoCommandBar(formModel, table, russianAutoNames);
        // The designer auto-children every visual item carries: a context menu + an extended tooltip.
        FormItemChildren.addAutoChildren(formModel, table, true, russianAutoNames);
        // The three table "additions" the designer adds: a search string, a view status and a search
        // control (each with its own auto-children + extInfo, sourced from the table).
        addTableAddition(formModel, table, FEATURE_SEARCH_STRING_ADDITION,
            russianAutoNames ? RU_SUFFIX_SEARCH_STRING : SUFFIX_SEARCH_STRING, null,
            "SearchStringAdditionExtInfo", russianAutoNames); //$NON-NLS-1$
        addTableAddition(formModel, table, FEATURE_VIEW_STATUS_ADDITION,
            russianAutoNames ? RU_SUFFIX_VIEW_STATUS : SUFFIX_VIEW_STATUS,
            "ViewStatusAddition", "ViewStatusAdditionExtInfo", russianAutoNames); //$NON-NLS-1$ //$NON-NLS-2$
        addTableAddition(formModel, table, FEATURE_SEARCH_CONTROL_ADDITION,
            russianAutoNames ? RU_SUFFIX_SEARCH_CONTROL : SUFFIX_SEARCH_CONTROL,
            "SearchControlAddition", "SearchControlAdditionExtInfo", russianAutoNames); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void addSectionColumns(EObject formModel, EObject table, String name, String dataPath,
        boolean russianAutoNames, List<String> columnAttributeNames)
    {
        // The designer's tabular-section table: the standard LineNumber column, then one input
        // column per TS attribute the metadata-aware caller resolved.
        String lineNumber = russianAutoNames ? RU_LINE_NUMBER : EN_LINE_NUMBER;
        FormFieldWriter.buildColumnField(formModel, table, name + lineNumber, dataPath + "." + lineNumber, //$NON-NLS-1$
            russianAutoNames);
        if (columnAttributeNames != null)
        {
            for (String attr : columnAttributeNames)
            {
                FormFieldWriter.buildColumnField(formModel, table, name + attr, dataPath + "." + attr, //$NON-NLS-1$
                    russianAutoNames);
            }
        }
    }

    private static void addColumns(EObject formModel, EObject table, String name, String dataPath, TableBinding binding,
        boolean russianAutoNames, List<String> columnAttributeNames)
    {
        // Auto-columns, dispatched on the SAME named binding the refusal above used - every case is
        // handled, so none can inherit another's behaviour.
        switch (binding)
        {
            case COLLECTION_ATTRIBUTE:
                // The columns come from the ATTRIBUTE itself: the form model knows them and the
                // metadata-aware caller cannot, since no tabular section stands behind such a table.
                // No LineNumber either - an in-memory collection has no such field, so the path would
                // resolve to nothing (issue #295).
                for (EObject column : FormModelAccess.referenceList(
                    FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), dataPath), FEATURE_COLUMNS))
                {
                    String columnName = FormModelValues.stringFeature(column, FEATURE_NAME);
                    if (columnName != null && !columnName.isEmpty())
                    {
                        FormFieldWriter.buildColumnField(formModel, table, name + columnName,
                            dataPath + "." + columnName, russianAutoNames); //$NON-NLS-1$
                    }
                }
                break;
            case PLATFORM_COLLECTION:
                // EDT owns these columns; the caller adds each desired one as a Field under the table.
                break;
            case DYNAMIC_LIST_ATTRIBUTE:
                // A dynamic list's columns are its QUERY fields, which EDT auto-fills - the form model
                // knows none of them, and a list has no LineNumber field either. So the table is
                // created empty and the caller outputs the fields it wants with a dotted dataPath
                // ('List.Ref'). Generating a LineNumber here wrote a column addressing nothing.
                break;
            case TABULAR_SECTION:
            default:
                addSectionColumns(formModel, table, name, dataPath, russianAutoNames, columnAttributeNames);
                break;
        }
    }

    /** The table's own predefined command bar: a NORMAL id, autoFill, left align, script-variant named. */
    private static void addTableAutoCommandBar(EObject formModel, EObject table, boolean russianAutoNames)
    {
        EStructuralFeature barFeat = table.eClass().getEStructuralFeature(FEATURE_AUTO_COMMAND_BAR);
        EObject bar = FormModelAccess.createFromClassifier(formModel, ECLASS_AUTO_COMMAND_BAR);
        if (bar == null || !(barFeat instanceof EReference) || barFeat.isMany())
        {
            return;
        }
        FormModelValues.setStringFeature(bar, FEATURE_NAME, FormItemChildren.uniqueChildName(formModel, FormModelValues.stringFeature(table, FEATURE_NAME),
            russianAutoNames ? RU_SUFFIX_COMMAND_BAR : SUFFIX_COMMAND_BAR));
        FormModelValues.setBooleanFeature(bar, FEATURE_AUTO_FILL, true);
        FormEnumValues.setEnumFeature(bar, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
        table.eSet(barFeat, bar);
        FormModelValues.setIntFeature(bar, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
    }

    /**
     * Adds one table "addition" (a {@code searchStringAddition} / {@code viewStatusAddition} /
     * {@code searchControlAddition} - the search box, view-status line and search control the designer
     * puts on a table). Named {@code <table><suffix>}, sourced from the table, carries its own extInfo
     * and the auto-children (extended tooltip + context menu). A no-op when the feature is absent.
     */
    private static void addTableAddition(EObject formModel, EObject table, String featureName,
        String suffix, String typeLiteral, String extInfoClassifier, boolean russianAutoNames)
    {
        EStructuralFeature feat = table.eClass().getEStructuralFeature(featureName);
        if (!(feat instanceof EReference) || feat.isMany() || !(feat.getEType() instanceof EClass))
        {
            return;
        }
        EObject addition = FormModelAccess.createFromClassifier(formModel, feat.getEType().getName());
        if (addition == null)
        {
            return;
        }
        // The table additions (search string / view status / search control) must be ENABLED to render
        // active rather than grey/read-only. The designer keeps these additions at visible=false /
        // userVisible=null (they are table chrome, shown regardless of 'visible') but enabled=true; the MCP
        // build path otherwise leaves enabled at its un-set default (false), which is exactly the grey
        // symptom. Set ONLY enabled here, so the rest of the addition matches the designer byte-for-byte.
        FormModelValues.setBooleanFeature(addition, FEATURE_ENABLED, true);
        String tableName = FormModelValues.stringFeature(table, FEATURE_NAME);
        FormModelValues.setStringFeature(addition, FEATURE_NAME, FormItemChildren.uniqueChildName(formModel, tableName, suffix));
        if (typeLiteral != null)
        {
            FormEnumValues.setEnumFeature(addition, FEATURE_TYPE, typeLiteral);
        }
        // 'source' is an AdditionSource reference - the table the addition searches (serialized as the
        // table name); the Table itself is the source.
        EStructuralFeature srcFeat = addition.eClass().getEStructuralFeature(FEATURE_SOURCE);
        if (srcFeat instanceof EReference)
        {
            addition.eSet(srcFeat, table);
        }
        FormItemExtInfo.setExtInfoClassifier(formModel, addition, extInfoClassifier);
        EObject extInfo = FormModelAccess.singleReference(addition, FEATURE_EXT_INFO);
        if (extInfo != null)
        {
            FormModelValues.setBooleanFeature(extInfo, KEY_AUTO_MAX_WIDTH, true);
        }
        table.eSet(feat, addition);
        FormModelValues.setIntFeature(addition, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        FormItemChildren.addAutoChildren(formModel, addition, true, russianAutoNames);
    }

    /** The designer's table scalar defaults (FormObjectFactory.newTable): selection, lines, scrollbars. */
    private static void applyTableDefaults(EObject table)
    {
        FormModelValues.setBooleanFeature(table, "changeRowSet", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeature(table, "changeRowOrder", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeature(table, KEY_AUTO_MAX_WIDTH, true);
        FormModelValues.setBooleanFeature(table, KEY_AUTO_MAX_HEIGHT, true);
        FormModelValues.setBooleanFeature(table, "autoMaxRowsCount", true); //$NON-NLS-1$
        FormEnumValues.setEnumFeature(table, "selectionMode", "MultiRow"); //$NON-NLS-1$ //$NON-NLS-2$
        FormModelValues.setBooleanFeature(table, "header", true); //$NON-NLS-1$
        FormModelValues.setIntFeature(table, "headerHeight", 1); //$NON-NLS-1$
        FormModelValues.setIntFeature(table, "footerHeight", 1); //$NON-NLS-1$
        FormEnumValues.setEnumFeature(table, "horizontalScrollBar", "AutoUse"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(table, "verticalScrollBar", "AutoUse"); //$NON-NLS-1$ //$NON-NLS-2$
        FormModelValues.setBooleanFeature(table, "horizontalLines", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeature(table, "verticalLines", true); //$NON-NLS-1$
        FormEnumValues.setEnumFeature(table, "representation", "HierarchicalList"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(table, "searchOnInput", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(table, "initialListView", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormModelValues.setBooleanFeature(table, "horizontalStretch", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeature(table, "verticalStretch", true); //$NON-NLS-1$
        FormEnumValues.setEnumFeature(table, "fileDragMode", "AsFileRef"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Sets the table's {@code rowFilter} to an mcore {@code UndefinedValue} - the explicit "no filter"
     * the designer serializes ({@code <rowFilter xsi:type="core:UndefinedValue"/>}). The classifier is
     * resolved from the mcore package by nsURI (no compile-time mcore dependency). No-op when the
     * feature or package is unavailable.
     */
    private static void setUndefinedRowFilter(EObject table)
    {
        EStructuralFeature feat = table.eClass().getEStructuralFeature("rowFilter"); //$NON-NLS-1$
        if (!(feat instanceof EReference))
        {
            return;
        }
        EPackage mcore = EPackage.Registry.INSTANCE.getEPackage(FormContentWriter.MCORE_PACKAGE_NS_URI);
        EClassifier undefined = mcore != null ? mcore.getEClassifier("UndefinedValue") : null; //$NON-NLS-1$
        if (undefined instanceof EClass)
        {
            table.eSet(feat, mcore.getEFactoryInstance().create((EClass)undefined));
        }
    }
}
