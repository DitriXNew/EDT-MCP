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

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;

/** Keeps attribute extension data aligned with the selected value type. */
public final class FormAttributeExtInfo
{
    private FormAttributeExtInfo()
    {
    }

    // ---- the form-attribute <extInfo> that its VALUE TYPE decides -------------------------------
    //
    // Nine platform value types do not stand alone on a form attribute: each pairs with a concrete
    // FormAttributeExtInfo whose absence leaves the attribute half-built (issue #369). The pairing
    // below is a faithful copy of the platform's own ExtInfoManagementService.createAttributeExtInfo,
    // keyed by EClass NAME so this bundle still needs no compile-time form-model dependency.

    /** The {@code ValueListExtInfo} classifier - the only pairing that also seeds a nested type. */
    private static final String ECLASS_VALUE_LIST_EXT_INFO = "ValueListExtInfo"; //$NON-NLS-1$

    /** {@code ValueListExtInfo}'s own type feature: the type of the list's ITEMS. */
    private static final String FEATURE_ITEM_VALUE_TYPE = "itemValueType"; //$NON-NLS-1$

    /**
     * A form attribute's value-type CATEGORY &rarr; the concrete {@code FormAttributeExtInfo} classifier
     * the platform pairs with it, copied from {@code ExtInfoManagementService.createAttributeExtInfo}.
     * A category not listed here takes NO ext-info (a String / reference / composite attribute), which
     * is why the sync CLEARS a stale one rather than leaving it: the platform does the same.
     */
    private static final Map<String, String> ATTRIBUTE_EXT_INFO_BY_TYPE_CATEGORY =
        buildAttributeExtInfoMap();

    private static Map<String, String> buildAttributeExtInfoMap()
    {
        Map<String, String> m = new HashMap<>();
        m.put("DynamicList", ECLASS_DYNAMIC_LIST_EXT_INFO); //$NON-NLS-1$
        m.put("ValueList", ECLASS_VALUE_LIST_EXT_INFO); //$NON-NLS-1$
        m.put("Planner", "PlannerExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("SpreadsheetDocument", "SpreadsheetDocumentExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("Chart", "ChartExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("Dendrogram", "DendrogramExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GanttChart", "GanttChartExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GeographicalSchema", "GeographicalSchemaExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        // The platform TYPE is spelled GraphicalSchema, its ext-info EClass GraphicalScheme. Not a
        // typo on either side - the two spellings really do differ in the platform model.
        m.put("GraphicalSchema", "GraphicalSchemeExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        return Collections.unmodifiableMap(m);
    }

    /**
     * The classifier the platform pairs with this attribute's value type, or {@code null} when the
     * attribute takes none - which also covers a MULTI-typed attribute, whose category cannot be
     * read at all.
     */
    public static String attributeExtInfoClassifierNameFor(EObject attribute)
    {
        return ATTRIBUTE_EXT_INFO_BY_TYPE_CATEGORY.get(singleValueTypeCategory(attribute));
    }

    /**
     * Brings the form attribute's {@code <extInfo>} in line with the value type it now carries - the
     * step that turns a bare {@code valueType} set into the attribute the designer would have written
     * (issue #369). Mirrors {@code ExtInfoManagementService.setExtInfo(tx, attribute, type, version)}:
     * a SINGLE-typed attribute whose type category is one of the nine gets that category's ext-info,
     * anything else gets none, and an ext-info of the wrong EClass is replaced (a composite or
     * re-typed attribute must not keep the previous type's ext-info).
     *
     * <p>Only the ext-info OBJECT is written. The platform additionally attaches a nested BM top object
     * for seven of the nine (the Chart / GanttChart / Dendrogram / Planner / SpreadsheetDocument /
     * GeographicalSchema / GraphicalScheme the ext-info points at), but that object is BM-only: the
     * designer's own {@code .form} serializes those ext-infos EMPTY (verified against production
     * configurations), and EDT materializes the nested object lazily when the element is first edited.
     * Writing it here would add nothing to the file and would need four more model factories.</p>
     *
     * <p>A {@code FormAttributeColumn} carries a {@code valueType} but no {@code extInfo} feature, so
     * it is a no-op there - the caller may pass any form member.</p>
     *
     * @param formModel the editable content form (owns the form EPackage the classifier is created from)
     * @param attribute the form member whose value type has just been set, re-fetched inside the tx
     * @return the EClass name of the ext-info now on the attribute, or {@code null} when it carries none
     */
    public static String syncAttributeExtInfo(EObject formModel, EObject attribute)
    {
        EStructuralFeature extInfoFeature = attribute.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(extInfoFeature instanceof EReference) || extInfoFeature.isMany())
        {
            return null;
        }
        String classifier = ATTRIBUTE_EXT_INFO_BY_TYPE_CATEGORY.get(singleValueTypeCategory(attribute));
        EObject current = FormModelAccess.singleReference(attribute, FEATURE_EXT_INFO);
        if (classifier == null)
        {
            if (current != null)
            {
                attribute.eSet(extInfoFeature, null);
            }
            return null;
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            return classifier;
        }
        EObject created = FormItemPairing.replaceExtInfoClassifier(formModel, attribute, extInfoFeature, classifier);
        if (created == null)
        {
            return null;
        }
        if (ECLASS_VALUE_LIST_EXT_INFO.equals(classifier))
        {
            // The designer writes <itemValueType/> - an EMPTY TypeDescription, i.e. "items of any
            // type". Seeding it keeps the file byte-shaped like a designer-authored one and gives
            // modify_metadata a live holder to set the item type on later.
            ensureEmptyTypeDescription(created);
        }
        return created.eClass().getName();
    }

    /** The features {@code ExtInfoManagementService} refuses to carry over. */
    private static final Set<String> EXT_INFO_FEATURES_NOT_CARRIED_OVER =
        Set.of("orientation"); //$NON-NLS-1$

    /**
     * Carries the old ext-info's data over to the new one, mirroring
     * {@code ExtInfoManagementService.copyDataOfSameFeatures}: every feature the two kinds share by
     * NAME and TYPE, that the old one actually set, minus the ones the platform skips.
     *
     * <p>For a form ROOT that is what keeps the event handlers bound inside the node when its KIND
     * changes - promoting a different main attribute must not silently discard them.</p>
     */
    static void copySameFeatures(EObject source, EObject destination)
    {
        if (source == null || destination == null)
        {
            return;
        }
        EClass destinationClass = destination.eClass();
        for (EStructuralFeature feature : source.eClass().getEAllStructuralFeatures())
        {
            EStructuralFeature target = destinationClass.getEStructuralFeature(feature.getName());
            if (target == null || !feature.getEType().equals(target.getEType())
                || !source.eIsSet(feature)
                || EXT_INFO_FEATURES_NOT_CARRIED_OVER.contains(feature.getName()))
            {
                continue;
            }
            Object value = source.eGet(feature);
            // A containment list is COPIED before it is handed over: setting it moves the elements
            // out of the source, and the source list is what is being read.
            destination.eSet(target, value instanceof List<?> ? new ArrayList<>((List<?>)value) : value);
        }
    }

    /**
     * The English type CATEGORY of a SINGLE-typed member's value type (the name up to the first dot,
     * e.g. {@code CatalogRef} of {@code CatalogRef.Goods}), or {@code null} when the member declares no
     * type or more than one. Single-typed is the platform's own precondition: a composite attribute
     * takes no ext-info ({@code createAttributeExtInfo} returns null unless {@code types.size() == 1}).
     * The name is read through {@code McoreUtil.getTypeName}, which answers the ENGLISH name for a
     * platform PROXY as well as for a resolved type - so an attribute typed with the Russian spelling
     * classifies identically.
     * The read-only counterpart of {@link #typeCategoryOf(Object)} for a member that already
     * carries its type.
     *
     * @param member the form member, on the tx-bound model
     * @return the category, or {@code null}
     */
    public static String valueTypeCategoryOf(EObject member)
    {
        return member == null ? null : singleValueTypeCategory(member);
    }

    /**
     * The category of a member's SINGLE value type ({@code DynamicList}, {@code String}, the head of
     * a qualified name), or {@code null} when the member does not carry exactly one type - which is
     * the difference between "this type takes no ext-info" and "the type cannot be read at all".
     *
     * @param member the form attribute or column to read
     * @return the type category, or {@code null} when the value type is absent or not single
     */
    public static String singleValueTypeCategory(EObject member)
    {
        EStructuralFeature feature = member.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        return feature == null ? null : typeCategoryOf(member.eGet(feature));
    }

    /**
     * The type CATEGORY a value-type description names - the part before the first dot - or
     * {@code null} when it does not name exactly one type.
     *
     * <p>Asked of the DESCRIPTION rather than of the member on purpose: a caller deciding what a
     * batch will leave behind holds the type it is about to write, not a model that has it yet.</p>
     *
     * @param valueType the {@code TypeDescription}, or anything else (answered {@code null})
     * @return the category, or {@code null}
     */
    public static String typeCategoryOf(Object valueType)
    {
        if (!(valueType instanceof EObject))
        {
            return null;
        }
        List<EObject> types = FormModelAccess.referenceList((EObject)valueType, "types"); //$NON-NLS-1$
        if (types.size() != 1 || !(types.get(0) instanceof TypeItem))
        {
            return null;
        }
        String name = McoreUtil.getTypeName((TypeItem)types.get(0));
        if (name == null || name.isEmpty())
        {
            return null;
        }
        int dot = name.indexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    /** Gives {@code holder}'s {@code itemValueType} a fresh empty {@code TypeDescription} if it has none. */
    private static void ensureEmptyTypeDescription(EObject holder)
    {
        EStructuralFeature feature = holder.eClass().getEStructuralFeature(FEATURE_ITEM_VALUE_TYPE);
        if (!(feature instanceof EReference) || holder.eGet(feature) instanceof EObject)
        {
            return;
        }
        holder.eSet(feature, McoreFactory.eINSTANCE.createTypeDescription());
    }
}
