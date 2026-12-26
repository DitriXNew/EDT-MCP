/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.BasicCommand;
import com._1c.g5.v8.dt.metadata.mdclass.BasicFeature;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.CharacteristicsDescription;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttributeContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlanContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.URLTemplate;

/** Routes non-empty EMF containment collections to the corresponding table format. */
final class MetadataContainment
{
    private final UniversalMetadataFormatter formatter;

    MetadataContainment(UniversalMetadataFormatter formatter)
    {
        this.formatter = formatter;
    }

    /**
     * Format all containment collections (attributes, tabular sections, forms, commands, etc.)
     */
    void formatContainmentCollections(StringBuilder sb, MdObject mdObject, boolean full, String language)
    {
        for (EStructuralFeature feature : mdObject.eClass().getEAllStructuralFeatures())
        {
            Collection<?> collection = eligibleContainmentCollection(feature, mdObject);
            if (collection == null || collection.isEmpty())
            {
                continue;
            }

            String collectionName = MetadataScalarValues.formatFeatureName(((EReference) feature).getName());

            // Special handling for known collection types
            Object firstItem = collection.iterator().next();

            dispatchContainmentCollection(sb, collectionName, collection, firstItem, full, language);
        }
    }

    /**
     * Returns the containment-collection value of {@code feature} on {@code mdObject} when the
     * feature is a non-derived, non-transient, non-volatile, set, many-valued containment
     * {@link EReference} whose value is a {@link Collection}; otherwise returns {@code null}.
     * Mirrors the original skip guards (each {@code null} return matches a {@code continue}).
     */
    private static Collection<?> eligibleContainmentCollection(EStructuralFeature feature, MdObject mdObject)
    {
        if (!(feature instanceof EReference))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        EReference ref = (EReference) feature;

        // Only process containment many-valued references
        if (!ref.isContainment() || !ref.isMany())
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        // Skip derived, transient, volatile
        if (ref.isDerived() || ref.isTransient() || ref.isVolatile())
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        if (!mdObject.eIsSet(ref))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        Object value = mdObject.eGet(ref);
        if (!(value instanceof Collection))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        return (Collection<?>) value;
    }

    /**
     * Dispatches a non-empty containment collection to the matching type-specific formatter, based on
     * the runtime type of its first element ({@code firstItem}). Preserves the original if/else-if order.
     */
    private void dispatchContainmentCollection(StringBuilder sb, String collectionName, Collection<?> collection,
        Object firstItem, boolean full, String language)
    {
        if (firstItem instanceof BasicForm)
        {
            MetadataFormsAndCommands.formatFormsCollection(sb, collectionName, collection, language);
        }
        else if (firstItem instanceof BasicCommand)
        {
            MetadataFormsAndCommands.formatCommandsCollection(sb, collectionName, collection, language);
        }
        else if (firstItem instanceof StandardAttribute)
        {
            // StandardAttributes are now formatted via formatStandardAttributes() method
            // Skip them here to avoid duplication
        }
        else if (firstItem instanceof CharacteristicsDescription)
        {
            MetadataCharacteristics.formatCharacteristicsCollection(sb, collectionName, collection);
        }
        else if (firstItem instanceof BasicTabularSection)
        {
            // Tabular Sections - format with extended details
            new MetadataTabularSections(formatter).formatTabularSectionsExtended(sb, collectionName, collection, full, language);
        }
        else if (firstItem instanceof BasicFeature)
        {
            // Attributes - format with extended properties
            new MetadataAttributes(formatter).formatAttributesCollection(sb, collectionName, collection, full, language);
        }
        else
        {
            formatOtherCollection(sb, collectionName, collection, firstItem, full, language);
        }
    }

    private void formatOtherCollection(StringBuilder sb, String collectionName, Collection<?> collection,
        Object firstItem, boolean full, String language)
    {
        if (firstItem instanceof java.util.Map.Entry)
        {
            // Handle EMap collections like Synonym, ObjectPresentation
            MetadataValueRows.formatMapEntryCollection(sb, collectionName, collection);
        }
        else if (firstItem instanceof CommonAttributeContentItem)
        {
            MetadataMembership.formatCommonAttributeContentCollection(sb, collectionName, collection);
        }
        else if (firstItem instanceof ExchangePlanContentItem)
        {
            MetadataMembership.formatExchangePlanContentCollection(sb, collectionName, collection);
        }
        else if (full && firstItem instanceof com._1c.g5.v8.dt.metadata.mdclass.Column)
        {
            MetadataObjectRows.formatJournalColumns(sb, collectionName, collection, language);
        }
        else if (full && firstItem instanceof BasicTemplate)
        {
            new MetadataObjectRows(formatter).formatTemplatesCollection(sb, collectionName, collection, language);
        }
        else if (firstItem instanceof com._1c.g5.v8.dt.metadata.mdclass.Operation)
        {
            MetadataTemplateMethods.formatOperations(sb, collectionName, collection, language);
        }
        else if (firstItem instanceof URLTemplate)
        {
            MetadataTemplateMethods.formatUrlTemplatesCollection(sb, collectionName, collection, full, language);
        }
        else if (firstItem instanceof MdObject)
        {
            new MetadataObjectRows(formatter).formatMdObjectCollection(sb, collectionName, collection, full, language);
        }
        else if (firstItem instanceof EObject)
        {
            MetadataValueRows.formatEObjectCollection(sb, collectionName, collection);
        }
    }
}
