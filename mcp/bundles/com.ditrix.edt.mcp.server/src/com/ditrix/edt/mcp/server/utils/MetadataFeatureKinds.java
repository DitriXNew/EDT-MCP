/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.ValueKind;

/** Identifies assignable features and scalar property kinds. */
final class MetadataFeatureKinds
{
    private MetadataFeatureKinds()
    {
    }

    /**
     * The wire name of an assignable feature: its own name, except the use-always list, which is
     * published as {@code useAlways} because its values are checkbox states, not list members.
     */
    static String propertyName(EStructuralFeature feature, ValueKind kind)
    {
        return kind == ValueKind.USE_ALWAYS ? UseAlwaysSupport.PROPERTY : feature.getName();
    }

    static boolean isAssignable(EStructuralFeature feature)
    {
        // Only the EMF mutability gates here; classify() returns null to exclude the rest
        // (child-collection containment refs and object references are not simple values).
        // The one transient feature opened is a ScheduledJob's schedule (issue #1145).
        return feature != null && !feature.isDerived()
            && (!feature.isTransient() || ScheduledJobScheduleSupport.isFeature(feature))
            && !feature.isVolatile() && feature.isChangeable();
    }

    static ValueKind classify(EStructuralFeature feature)
    {
        if (ScheduledJobScheduleSupport.isFeature(feature))
        {
            return ValueKind.SCHEDULE;
        }
        // A StyleItem's `value` is a single-valued containment ref to an mcore Value (Color / Font).
        // It is assignable (the style item's whole point), but it is a containment ref so the generic
        // filter below would drop it - classify it explicitly as STYLE_VALUE.
        if (isStyleItemValue(feature))
        {
            return ValueKind.STYLE_VALUE;
        }
        if (isAdjustableBoolean(feature))
        {
            return ValueKind.ADJUSTABLE_BOOLEAN;
        }
        if (feature == FormPackage.Literals.FORM_ATTRIBUTE__SETTINGS_SAVED_DATA)
        {
            return ValueKind.SETTINGS_SAVED_DATA;
        }
        if (UseAlwaysSupport.isUseAlwaysFeature(feature))
        {
            return ValueKind.USE_ALWAYS;
        }
        if (feature instanceof EAttribute)
        {
            return classifyAttribute((EAttribute)feature);
        }
        if (feature instanceof EReference)
        {
            return MetadataReferenceKinds.classifyReference((EReference)feature);
        }
        return null;
    }

    /** Classifies an attribute feature by its data type and, for enum attributes, multiplicity. */
    private static ValueKind classifyAttribute(EAttribute feature)
    {
        EClassifier type = feature.getEAttributeType();
        if (type == McorePackage.Literals.UUID)
        {
            return feature == MdClassPackage.Literals.EXCHANGE_PLAN__THIS_NODE ? ValueKind.UUID : null;
        }
        if (type instanceof EEnum)
        {
            return feature.isMany() ? ValueKind.MANY_ENUM : ValueKind.ENUM;
        }
        String typeName = type != null ? type.getInstanceClassName() : null;
        return scalarKind(typeName);
    }

    private static ValueKind scalarKind(String typeName)
    {
        if ("boolean".equals(typeName) || "java.lang.Boolean".equals(typeName)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ValueKind.BOOLEAN;
        }
        if ("int".equals(typeName) || "java.lang.Integer".equals(typeName)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ValueKind.INTEGER;
        }
        if ("long".equals(typeName) || "java.lang.Long".equals(typeName)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ValueKind.LONG;
        }
        if ("double".equals(typeName) || "java.lang.Double".equals(typeName))
        {
            return ValueKind.DOUBLE;
        }
        return ValueKind.STRING;
    }

    static boolean isReadOnlyUuid(EObject object, String name)
    {
        return object.eClass().getEAllAttributes().stream().anyMatch(feature ->
            feature.getName().equalsIgnoreCase(name) && feature.getEAttributeType() == McorePackage.Literals.UUID
                && classifyAttribute(feature) == null);
    }

    /**
     * The {@code value} feature declared on (or inherited into) {@link StyleItem}: a single-valued
     * containment ref to an mcore {@code Value} (a Color or a Font). Matched by name + the declaring
     * class being {@code StyleItem}, so only the style item's value is treated as STYLE_VALUE.
     */
    private static boolean isStyleItemValue(EStructuralFeature feature)
    {
        if (!(feature instanceof EReference) || !"value".equals(feature.getName())) //$NON-NLS-1$
        {
            return false;
        }
        EClass owner = feature.getEContainingClass();
        return owner != null && MdClassPackage.Literals.STYLE_ITEM.isSuperTypeOf(owner);
    }

    /**
     * Whether {@code feature} is a contained {@code AdjustableBoolean} flag - the designer's
     * "flag plus optional per-role overrides" shape (issue #382).
     *
     * <p>The test is on the reference's TARGET TYPE, not on its name: one rule then covers every such
     * flag wherever it is declared - a form attribute's {@code view} / {@code edit}, a form item's
     * {@code userVisible}, a form command's {@code use} - instead of a name list that silently misses
     * the next one. Subtypes are admitted too, so a specialization of the type stays recognized.</p>
     */
    private static boolean isAdjustableBoolean(EStructuralFeature feature)
    {
        if (!(feature instanceof EReference))
        {
            return false;
        }
        EReference ref = (EReference)feature;
        EClass target = ref.getEReferenceType();
        return ref.isContainment() && !ref.isMany() && target != null
            && MdClassPackage.Literals.ADJUSTABLE_BOOLEAN.isSuperTypeOf(target);
    }
}
