/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Groups set features by storage kind before rendering them. */
final class MetadataFeatureGroups
{
    private MetadataFeatureGroups()
    {
    }

    /**
     * Dynamically format properties, separating simple attributes from references.
     */
    static void formatDynamicPropertiesSeparated(StringBuilder sb, EObject eObject, String language)
    {
        // Collect simple attributes and references separately
        List<EAttribute> simpleAttributes = new ArrayList<>();
        List<EReference> singleReferences = new ArrayList<>();
        List<EReference> crossReferences = new ArrayList<>();
        classifySetFeatures(eObject, simpleAttributes, singleReferences, crossReferences);

        // Format simple attributes
        if (!simpleAttributes.isEmpty())
        {
            MetadataTable.addSectionHeader(sb, "Properties"); //$NON-NLS-1$
            MetadataTable.startTable(sb, AbstractMetadataFormatter.PROPERTY, AbstractMetadataFormatter.VALUE);
            appendFeatureValueRows(sb, eObject, simpleAttributes, language);
        }

        // Format single references (forms, modules, etc.)
        if (!singleReferences.isEmpty())
        {
            MetadataTable.addSectionHeader(sb, "References"); //$NON-NLS-1$
            MetadataTable.startTable(sb, AbstractMetadataFormatter.PROPERTY, AbstractMetadataFormatter.VALUE);
            appendFeatureValueRows(sb, eObject, singleReferences, language);
        }

        // Format cross-references (lists of references)
        if (!crossReferences.isEmpty())
        {
            for (EReference ref : crossReferences)
            {
                Object value = eObject.eGet(ref);
                if (value instanceof Collection && !((Collection<?>) value).isEmpty())
                {
                    MetadataReferenceRows.formatReferenceCollection(sb, ref.getName(), (Collection<?>) value, language);
                }
            }
        }

        // Note: containment references are typically handled separately (attributes, tabular sections, etc.)
    }

    /**
     * Sorts the set, stored structural features of an object into the buckets used by
     * {@link #formatDynamicPropertiesSeparated}: simple attributes, single (non-many)
     * non-containment references, and many (cross) non-containment references.
     * Derived/transient/volatile and unset features are skipped, and containment
     * references are intentionally dropped (handled separately). Bucket population
     * order matches the original inline loop exactly.
     *
     * @param eObject the object whose features are inspected
     * @param simpleAttributes receives the set {@link EAttribute}s
     * @param singleReferences receives the set single non-containment references
     * @param crossReferences receives the set many non-containment references
     */
    static void classifySetFeatures(EObject eObject, List<EAttribute> simpleAttributes,
        List<EReference> singleReferences, List<EReference> crossReferences)
    {
        List<EStructuralFeature> features = eObject.eClass().getEAllStructuralFeatures();
        for (EStructuralFeature feature : features)
        {
            if (isUnclassifiableFeature(eObject, feature))
            {
                continue;
            }
            classifyFeatureInto(feature, simpleAttributes, singleReferences, crossReferences);
        }
    }

    /**
     * Tests whether a feature is excluded from {@link #classifySetFeatures} before any
     * bucket routing: derived/transient/volatile (computed, not stored) and unset
     * features are skipped, matching the two leading {@code continue} guards of the
     * original inline loop.
     *
     * @param eObject the object whose feature-set state is checked
     * @param feature the structural feature to test
     * @return {@code true} if the feature should not be classified
     */
    static boolean isUnclassifiableFeature(EObject eObject, EStructuralFeature feature)
    {
        if (feature.isDerived() || feature.isTransient() || feature.isVolatile())
        {
            return true;
        }
        return !eObject.eIsSet(feature);
    }

    /**
     * Routes one set, stored feature into its bucket: {@link EAttribute}s to
     * {@code simpleAttributes}, single non-containment references to
     * {@code singleReferences}, and many non-containment references to
     * {@code crossReferences}; containment references and non-attribute/reference
     * features are dropped. Matches the per-feature body of {@link #classifySetFeatures}.
     *
     * @param feature the feature to route
     * @param simpleAttributes receives a matching {@link EAttribute}
     * @param singleReferences receives a matching single non-containment reference
     * @param crossReferences receives a matching many non-containment reference
     */
    static void classifyFeatureInto(EStructuralFeature feature, List<EAttribute> simpleAttributes,
        List<EReference> singleReferences, List<EReference> crossReferences)
    {
        if (feature instanceof EAttribute)
        {
            simpleAttributes.add((EAttribute) feature);
        }
        else if (feature instanceof EReference)
        {
            EReference ref = (EReference) feature;
            if (ref.isContainment())
            {
                // Containment references are typically handled separately.
                return;
            }
            if (!ref.isMany())
            {
                singleReferences.add(ref);
            }
            else
            {
                crossReferences.add(ref);
            }
        }
    }

    /**
     * Appends a Property/Value row for each given feature whose formatted value is
     * non-empty (skipping {@code null}, empty and {@link AbstractMetadataFormatter#DASH} values), matching the
     * inline attribute/single-reference rendering blocks in
     * {@link #formatDynamicPropertiesSeparated}. The table header must already have
     * been emitted by the caller.
     *
     * @param sb the table being built
     * @param eObject the object whose feature values are read
     * @param features the features to render, in order
     * @param language language for synonym rendering
     */
    static void appendFeatureValueRows(StringBuilder sb, EObject eObject,
        List<? extends EStructuralFeature> features, String language)
    {
        for (EStructuralFeature feature : features)
        {
            Object value = eObject.eGet(feature);
            String valueStr = MetadataDynamicValues.formatDynamicValue(value, language);
            if (valueStr != null && !valueStr.isEmpty() && !valueStr.equals(AbstractMetadataFormatter.DASH))
            {
                MetadataTable.addPropertyRow(sb, MetadataScalarValues.formatFeatureName(feature.getName()), valueStr);
            }
        }
    }
}
