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

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Configures list queries and the main table, promoting a plain attribute as needed. */
public final class FormDynamicListWriter
{
    private FormDynamicListWriter()
    {
    }

    /** The dynamic list's main table - a DbViewDef reference (resolved from an object FQN). */
    private static final String FEATURE_MAIN_TABLE = "mainTable"; //$NON-NLS-1$
    /** "Dynamic data reading" - the designer enables it for a new dynamic list. */
    private static final String FEATURE_DYNAMIC_DATA_READ = "dynamicDataRead"; //$NON-NLS-1$
    private static final String FEATURE_AUTO_FILL_AVAILABLE_FIELDS = "autoFillAvailableFields"; //$NON-NLS-1$
    private static final String FEATURE_CUSTOM_QUERY = "customQuery"; //$NON-NLS-1$
    private static final String FEATURE_QUERY_TEXT = "queryText"; //$NON-NLS-1$

    /**
     * Configures the form {@code attribute} as a <b>dynamic list with a custom query</b>, fully
     * reflectively (no compile dependency on the form model). If the attribute is not already a dynamic
     * list it is turned into one: a {@code DynamicListExtInfo} is created, the {@code DynamicList} value
     * type is set, {@code autoFillAvailableFields} is turned on (so the platform derives the available
     * fields from the query - no DCS {@code <fields>} block is authored), and the attribute is marked as
     * the form's main attribute when the form has none yet. Then {@code queryText} and/or
     * {@code customQuery} are applied to the ext-info. A non-null {@code queryText} implies
     * {@code customQuery=true} unless {@code customQuery} is given explicitly. Runs inside the BM write
     * transaction opened by the caller (the {@code attribute} is the tx-bound member).
     *
     * @param formModel the tx-bound content form
     * @param attribute the form attribute to configure (must be a {@code FormAttribute})
     * @param queryText the custom query text, or {@code null} to leave it unchanged
     * @param customQuery the explicit custom-query flag, or {@code null} to default it from
     *            {@code queryText}
     * @param mainTableFqn the FQN of the object whose main table the list reads from (its
     *            {@code DbViewDef} is set as the list's {@code mainTable}), or {@code null} to leave it
     *            unchanged
     * @param config the configuration, to resolve {@code mainTableFqn}
     * @param version the platform version (to build the {@code DynamicList} value type)
     * @return the feature names actually set (for the success payload), in apply order
     */
    public static List<String> configureDynamicListQuery(EObject formModel, EObject attribute,
        String queryText, Boolean customQuery, String mainTableFqn, Configuration config, Version version)
    {
        List<String> applied = new ArrayList<>();

        EObject extInfo = FormModelAccess.singleReference(attribute, FEATURE_EXT_INFO);
        boolean alreadyDynamicList = isDynamicListAttribute(attribute);
        if (!alreadyDynamicList && queryText == null && mainTableFqn == null)
        {
            // Converting a plain attribute to a dynamic list needs a query or a main table, so a bare
            // 'customQuery' toggle on a not-yet-dynamic-list attribute would create an incomplete list.
            // Require the query text (or main table) up front. (Toggling 'customQuery' on an EXISTING
            // dynamic list keeps its stored query, so it is allowed.)
            throw new FormValidationException(ToolResult.error(
                "To create a dynamic list, provide a 'queryText' (the custom query), e.g. " //$NON-NLS-1$
                + "{name:'queryText', value:'SELECT Ref, Description AS Description FROM " //$NON-NLS-1$
                + "Catalog.Products'}. 'customQuery' alone only toggles an attribute that is already a " //$NON-NLS-1$
                + "dynamic list.").toJson()); //$NON-NLS-1$
        }
        boolean promotedToMain = false;
        if (!alreadyDynamicList)
        {
            boolean hadMainAttribute = FormRootExtInfo.hasMainAttribute(formModel);
            extInfo = convertPlainAttributeToDynamicList(formModel, attribute, version, applied);
            promotedToMain = !hadMainAttribute && FormRootExtInfo.isMainAttribute(attribute);
        }

        applyQuery(extInfo, queryText, customQuery, applied);
        if (mainTableFqn != null)
        {
            applyMainTable(extInfo, config, mainTableFqn, applied);
        }
        // This branch sets main itself, outside the property loop that syncs the form root - so it
        // asks here, but ONLY when it actually promoted the attribute. A query edit on a list that
        // was already dynamic writes no main flag, and the root node is not its business.
        if (promotedToMain)
        {
            FormRootExtInfo.syncFormExtInfo(formModel);
        }
        return applied;
    }

    private static void applyQuery(EObject extInfo, String queryText, Boolean customQuery, List<String> applied)
    {
        boolean effectiveCustomQuery = customQuery != null ? customQuery.booleanValue() : queryText != null;
        if (queryText != null)
        {
            FormModelValues.setStringFeature(extInfo, FEATURE_QUERY_TEXT, queryText);
            applied.add(FEATURE_QUERY_TEXT);
        }
        if (customQuery != null || queryText != null)
        {
            FormModelValues.setBooleanFeature(extInfo, FEATURE_CUSTOM_QUERY, effectiveCustomQuery);
            applied.add(FEATURE_CUSTOM_QUERY);
            if (effectiveCustomQuery)
            {
                // A custom query without auto-filled fields trips the platform field-binding checks; keep
                // auto-fill on whenever the query is custom so EDT derives the available fields.
                FormModelValues.setBooleanFeature(extInfo, FEATURE_AUTO_FILL_AVAILABLE_FIELDS, true);
            }
        }
    }

    /**
     * Turns a plain form attribute into a dynamic list: creates the {@code DynamicListExtInfo}, sets the
     * {@code DynamicList} value type, turns on {@code autoFillAvailableFields} and {@code dynamicDataRead}
     * (mirroring the designer's new-list defaults), and marks the attribute as the form's main one when the
     * form has none yet. Appends {@code "dynamicList"} to {@code applied} and returns the new ext-info.
     */
    private static EObject convertPlainAttributeToDynamicList(EObject formModel, EObject attribute,
        Version version, List<String> applied)
    {
        FormItemExtInfo.setExtInfoClassifier(formModel, attribute, ECLASS_DYNAMIC_LIST_EXT_INFO);
        EObject extInfo = FormModelAccess.singleReference(attribute, FEATURE_EXT_INFO);
        if (extInfo == null)
        {
            // Defence in depth: the caller answers this from dynamicListUnsupportedError BEFORE the
            // consent gate, so reaching it here means the metamodel changed under the transaction.
            throw new IllegalStateException(FormDynamicListErrors.ERR_NO_DYNAMIC_LIST_CLASSIFIER);
        }
        EObject dynamicListType = MetadataTypeObjects.dynamicListType(version);
        EStructuralFeature valueTypeFeature = attribute.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        if (dynamicListType == null || !(valueTypeFeature instanceof EReference))
        {
            // Refuse rather than half-convert: the ext-info classifier is already set, so returning
            // here would leave an attribute that carries a DynamicListExtInfo while its value type is
            // still the old one. The caller answers this from dynamicListTypeUnavailableError BEFORE
            // the consent gate; reaching it here rolls the transaction back (issue #295 review).
            throw new FormValidationException(FormDynamicListErrors.dynamicListTypeUnavailableJson());
        }
        attribute.eSet(valueTypeFeature, dynamicListType);
        FormModelValues.setBooleanFeature(extInfo, FEATURE_AUTO_FILL_AVAILABLE_FIELDS, true);
        // The designer turns on "dynamic data reading" for a new dynamic list (the model default is
        // false); mirror it so an MCP-created list matches a designer-created one.
        FormModelValues.setBooleanFeature(extInfo, FEATURE_DYNAMIC_DATA_READ, true);
        if (!FormRootExtInfo.hasMainAttribute(formModel))
        {
            FormModelValues.setBooleanFeature(attribute, FEATURE_MAIN, true);
        }
        applied.add("dynamicList"); //$NON-NLS-1$
        return extInfo;
    }

    /**
     * Resolves {@code mainTableFqn} to its {@code DbViewDef} and sets it as the dynamic list's
     * {@code mainTable} reference, appending {@code "mainTable"} to {@code applied}. Throws a
     * {@link FormValidationException} when the FQN cannot be resolved.
     */
    private static void applyMainTable(EObject extInfo, Configuration config, String mainTableFqn,
        List<String> applied)
    {
        EObject mainTable = resolveMainTableDbView(config, mainTableFqn);
        if (mainTable == null)
        {
            throw new FormValidationException(FormDynamicListErrors.mainTableNotResolvedJson(mainTableFqn));
        }
        EStructuralFeature mainTableFeature = extInfo.eClass().getEStructuralFeature(FEATURE_MAIN_TABLE);
        if (mainTableFeature instanceof EReference)
        {
            extInfo.eSet(mainTableFeature, mainTable);
            applied.add(FEATURE_MAIN_TABLE);
        }
    }

    /**
     * Whether the form attribute is ALREADY a dynamic list. Public so a caller can tell a query
     * update on an existing list from a RETYPE of a plain (or collection-typed) attribute, which is
     * destructive and must be consented to first (issue #295 review). Call on the tx-bound model.
     *
     * @param attribute the form attribute to inspect
     * @return {@code true} when it already carries a dynamic-list ext-info
     */
    public static boolean isDynamicListAttribute(EObject attribute)
    {
        EObject extInfo = FormModelAccess.singleReference(attribute, FEATURE_EXT_INFO);
        return extInfo != null && ECLASS_DYNAMIC_LIST_EXT_INFO.equals(extInfo.eClass().getName());
    }

    /**
     * Resolves an object FQN (e.g. {@code "Document.Order"}) to the {@code DbViewDef} of its MAIN table -
     * the value a dynamic list's {@code mainTable} reference holds. Reflective (no compile dependency on
     * the dbview model): {@code MdObject.dbViewDefs} -> the typed {@code *DbViewDefs} container ->
     * {@code mainView}. Returns {@code null} when the object, its db-view container, or the main view
     * cannot be resolved (e.g. derived data not yet computed). Must run inside the BM transaction so the
     * resolved DbViewDef is the project's canonical one.
     */
    static EObject resolveMainTableDbView(Configuration config, String fqn)
    {
        if (config == null)
        {
            return null;
        }
        MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(config, fqn);
        if (node == null || node.object == null)
        {
            return null;
        }
        EObject md = node.object;
        EStructuralFeature dbViewDefsFeature = md.eClass().getEStructuralFeature("dbViewDefs"); //$NON-NLS-1$
        if (dbViewDefsFeature == null || !(md.eGet(dbViewDefsFeature) instanceof EObject))
        {
            return null;
        }
        EObject dbViewDefs = (EObject)md.eGet(dbViewDefsFeature);
        EStructuralFeature mainViewFeature = dbViewDefs.eClass().getEStructuralFeature("mainView"); //$NON-NLS-1$
        if (mainViewFeature == null)
        {
            return null;
        }
        Object mainView = dbViewDefs.eGet(mainViewFeature);
        return mainView instanceof EObject ? (EObject)mainView : null;
    }
}
