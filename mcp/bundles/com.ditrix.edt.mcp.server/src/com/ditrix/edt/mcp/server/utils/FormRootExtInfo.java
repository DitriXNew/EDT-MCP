/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Synchronizes the form root's extension object with the current main attribute. */
public final class FormRootExtInfo
{
    private static final String REPORT_FORM_EXT_INFO = "ReportFormExtInfo"; //$NON-NLS-1$

    private FormRootExtInfo()
    {
    }

    /**
     * The MAIN attribute's value-type CATEGORY &rarr; the concrete {@code FormExtInfo} classifier the
     * platform pairs with the form ROOT. A category not listed here normally leaves the form without
     * a root ext-info; importer-only ambiguity is named alongside the map.
     *
     * <p>The platform decides this in THREE places that do not agree:
     * {@code ExtInfoManagementService.createFormExtInfo} (the main-attribute checkbox), the form
     * generators ({@code ItemFormContainGenerator} and its siblings, at form creation) and
     * {@code FormExtInfoXmlPartReader} (designer-XML import). This map is their UNION, because a
     * form on disk carries whichever of them wrote it - the DT load path re-derives nothing - and a
     * narrower map would delete a node a different writer legitimately produced. Chart-of-accounts
     * object forms are the case that proves it: only the generator and the importer map them.</p>
     */
    static final Map<String, String> FORM_EXT_INFO_BY_TYPE_CATEGORY = buildFormExtInfoMap();

    // Deliberately absent: SpreadsheetDocument may still receive an importer node, while
    // InformationRegisterManager has no pairing from any writer.
    static final Set<String> FORM_EXT_INFO_CATEGORIES_WITH_POSSIBLE_WRITER_NODE =
        Set.of("SpreadsheetDocument"); //$NON-NLS-1$

    private static Map<String, String> buildFormExtInfoMap()
    {
        Map<String, String> m = new HashMap<>();
        m.put("BusinessProcessObject", "BusinessProcesFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CatalogObject", "CatalogFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ChartOfCharacteristicTypesObject", //$NON-NLS-1$
            "ChartOfCharacteristicTypesFormExtInfo"); //$NON-NLS-1$
        m.put("ConstantsSet", "ConstantsFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("DocumentObject", "DocumentFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceCubeDimensionTableObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExchangePlanObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("DataProcessorObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("DynamicList", "DynamicListFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("InformationRegisterRecordManager", //$NON-NLS-1$
            "InformationRegisterManagerFormExtInfo"); //$NON-NLS-1$
        m.put("RecalculationRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("CalculationRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("InformationRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("AccountingRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("SequenceRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("AccumulationRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ReportObject", REPORT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("DataCompositionSettingsComposer", "SettingsComposerFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TaskObject", "TaskFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceTableObject", "TableObjectFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceTableRecordManager", "TableRecordFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceCubeRecordManager", "CubeRecordFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        // Kinds only the GENERATORS and the designer-XML importer produce; createFormExtInfo has no
        // case for them and would clear a correct node.
        m.put("ChartOfAccountsObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ChartOfCalculationTypesObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExternalDataProcessor", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExternalDataProcessorObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExternalReport", REPORT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExternalReportObject", REPORT_FORM_EXT_INFO); //$NON-NLS-1$
        // ... and one only the record-set generator produces, for a cube.
        m.put("ExternalDataSourceCubeRecordSet", "CubeRecordSetFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        return Collections.unmodifiableMap(m);
    }

    private static final String ECLASS_OBJECT_FORM_EXT_INFO = "ObjectFormExtInfo"; //$NON-NLS-1$
    private static final String ECLASS_RECORD_SET_FORM_EXT_INFO = "RecordSetFormExtInfo"; //$NON-NLS-1$

    /**
     * Gives the form ROOT the ext-info its MAIN attribute calls for, mirroring the platform pair
     * {@code ExtInfoManagementService.setExtInfo(Form, FormAttribute, Version)} and
     * {@code resetExtInfo(Form, Version)}.
     *
     * <p>That node is what publishes a form's write and read events: without it a record form
     * refuses {@code BeforeWriteAtServer} outright, and no MCP property can supply it (issue #591).
     * The platform reaches the question from exactly ONE place - a write of the main-attribute flag
     * ({@code FormAttributeService.setMainAttribute}) - and answers it from the model alone: no main
     * attribute, or a category that maps to no kind, and the node is cleared, because
     * {@code isNeedUpdateExtInfo} returns true precisely when the new kind is {@code null}.</p>
     *
     * @param formModel the editable content form, re-fetched inside the tx
     * @return the EClass name of the ext-info now on the form root, or {@code null} when it carries none
     */
    public static String syncFormExtInfo(EObject formModel)
    {
        EStructuralFeature extInfoFeature = formModel.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(extInfoFeature instanceof EReference) || extInfoFeature.isMany())
        {
            return null;
        }
        EObject current = FormModelAccess.singleReference(formModel, FEATURE_EXT_INFO);
        // The kind the main attribute calls for: none when the form has no main attribute at all
        // (the platform's resetExtInfo) or when its category maps to nothing.
        String classifier = hasMainAttribute(formModel)
            ? FORM_EXT_INFO_BY_TYPE_CATEGORY.get(mainAttributeCategory(formModel)) : null;
        if (classifier == null)
        {
            if (current != null)
            {
                formModel.eSet(extInfoFeature, null);
            }
            return null;
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            return classifier;
        }
        EObject created =
            FormItemPairing.replaceExtInfoClassifier(formModel, formModel, extInfoFeature, classifier);
        if (created == null)
        {
            return null;
        }
        // A CHANGE of kind is not a reason to lose what the old node held - above all the event
        // handlers bound inside it.
        FormAttributeExtInfo.copySameFeatures(current, created);
        return created.eClass().getName();
    }

    /**
     * The type CATEGORY of the form's MAIN attribute, or {@code null} when the form has no main
     * attribute or its type is not single.
     *
     * <p>This is the one value {@link #syncFormExtInfo(EObject)} keys on. It is the FIRST main
     * attribute in list order, exactly what {@code FormUtil.getMainAttribute} answers; a form
     * carrying TWO of them is a state the platform reports as an error rather than resolves, so
     * {@link #demoteOtherMainAttributes(EObject, EObject)} keeps it from arising.</p>
     *
     * @param formModel the editable content form, on the tx-bound model
     * @return the category, or {@code null}
     */
    public static String mainAttributeCategory(EObject formModel)
    {
        for (EObject attr : FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (isMainAttribute(attr))
            {
                return FormAttributeExtInfo.singleValueTypeCategory(attr);
            }
        }
        return null;
    }

    /**
     * Whether writing {@code main} on this attribute would DELETE event handlers: the form root
     * carries an ext-info with bindings inside, and the kind it would be left with is none.
     *
     * <p>Following the platform ({@code resetExtInfo} clears the node unconditionally) costs
     * nothing when the node is empty or merely changes kind - a kind change carries the handlers
     * over. This is the one shape where it destroys something the caller did not name, so it is
     * the one the consent gate is asked about.</p>
     *
     * @param formModel the editable content form, on the tx-bound model
     * @param attribute the attribute whose main flag the request writes
     * @param mainAfter the value the request writes into that flag
     * @param categoryAfter the attribute's type category AFTER the batch - the same batch may
     *            retype it, and the model still holds the old one when this is asked
     * @param demotesOthers whether the batch takes the flag off every OTHER attribute, which it
     *            does as soon as it flags this one main at any point
     * @return {@code true} when the write would take bound handlers with the node
     */
    public static boolean clearsBoundFormExtInfo(EObject formModel, EObject attribute, // NOSONAR the decision needs all four; a parameter object would not make it clearer
        boolean mainAfter, String categoryAfter, boolean demotesOthers)
    {
        EObject current = FormModelAccess.singleReference(formModel, FEATURE_EXT_INFO);
        if (current == null || FormModelAccess.referenceList(current, KEY_HANDLERS).isEmpty())
        {
            return false;
        }
        if (mainAfter)
        {
            return !pairsWithACreatableKind(formModel, categoryAfter);
        }
        // With the others demoted the form is left with no main attribute at all, whatever it
        // carried before the batch.
        EObject deciding = demotesOthers ? null : otherMainAttribute(formModel, attribute);
        return deciding == null
            || !pairsWithACreatableKind(formModel, FormAttributeExtInfo.singleValueTypeCategory(deciding));
    }

    /**
     * Whether a category pairs with an ext-info kind THIS form model can actually create. The map
     * alone is not enough: on a platform whose form EPackage has no such EClass,
     * {@code replaceExtInfoClassifier} clears the slot rather than leave a stale node, so the
     * handlers go the same way as for a category that pairs with nothing.
     */
    private static boolean pairsWithACreatableKind(EObject formModel, String category)
    {
        String classifier = FORM_EXT_INFO_BY_TYPE_CATEGORY.get(category);
        return classifier != null && FormModelAccess.formEClass(formModel, classifier) != null;
    }

    /** The form's main attribute other than the given one, or {@code null} when there is none. */
    private static EObject otherMainAttribute(EObject formModel, EObject excluded)
    {
        for (EObject attr : FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (attr != excluded && isMainAttribute(attr))
            {
                return attr;
            }
        }
        return null;
    }

    /**
     * Clears {@code main} on every OTHER attribute of the form, mirroring
     * {@code FormAttributeService.setMainAttribute}, which demotes the previous main before it
     * flags the new one. A form may hold one main attribute or none - the platform reports two as
     * an error ({@code FormValidator.isMainFormAttributeOneOrNone}).
     *
     * <p>Called when the batch flags the attribute main AT ANY POINT, not when it is left main: a
     * batch of {@code [main=true, main=false]} promotes it and takes it back, and the platform's
     * two calls would have demoted the previous main on the way through.</p>
     *
     * @param formModel the editable content form, on the tx-bound model
     * @param promoted the attribute the batch flagged main
     * @return the names of the demoted attributes in list order, empty when there were none
     */
    public static List<String> demoteOtherMainAttributes(EObject formModel, EObject promoted)
    {
        List<EObject> attributes = FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES);
        // Only a member of the form's OWN attribute list can be its main one: that is the list
        // FormUtil.getMainAttribute reads, so a flag on a nested column decides nothing.
        if (promoted == null || !attributes.contains(promoted))
        {
            return List.of();
        }
        List<String> demoted = new ArrayList<>();
        for (EObject attr : attributes)
        {
            if (attr == promoted || !isMainAttribute(attr))
            {
                continue;
            }
            FormModelValues.setBooleanFeature(attr, FEATURE_MAIN, false);
            demoted.add(FormModelValues.stringFeature(attr, FEATURE_NAME));
        }
        return demoted;
    }

    /**
     * Whether a form member is flagged as the form's main data source ({@code main = true}).
     * Answers {@code false} for anything without that flag, an item or a column included.
     *
     * @param attribute the form member to inspect, on the tx-bound model
     * @return {@code true} only for the attribute the form reads its data through
     */
    public static boolean isMainAttribute(EObject attribute)
    {
        EStructuralFeature mainFeature = attribute.eClass().getEStructuralFeature(FEATURE_MAIN);
        return mainFeature != null && Boolean.TRUE.equals(attribute.eGet(mainFeature));
    }

    /** Whether the form already has an attribute flagged as its main data source. */
    static boolean hasMainAttribute(EObject formModel)
    {
        for (EObject attr : FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (isMainAttribute(attr))
            {
                return true;
            }
        }
        return false;
    }
}
