/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;
import com.google.gson.JsonElement;

/** Resolves, inherits and assigns a characteristic item value type. */
final class PredefinedCharacteristicType
{
    private PredefinedCharacteristicType()
    {
    }

    /**
     * Gives a {@code ChartOfCharacteristicTypes} item that has no value type a copy of its chart's own
     * value type - what EDT's "New predefined characteristic" wizard does
     * ({@code PredefinedCharacteristicTypeWizard.createModel} sets
     * {@code new TypeDescriptionBuilder().clone(chart.getTypeDescription()).build()}). An item left
     * without a type crashes EDT's {@code ChartOfCharacteristicTypesValidator} (issue #700). Only a
     * MISSING type is filled, so an explicit {@code valueType}, applied first by {@link PredefinedWriter#create}, wins.
     * A FOLDER stays untyped, as EDT's "New predefined folder" wizard leaves it
     * ({@code PredefinedFolderWizard.createModel} sets only the id and {@code isFolder}; the
     * validator checks the type of a characteristic, never of a folder). A no-op for every other owner
     * and item kind. The chart's type is read through {@code getTypeDescription()}, as the wizard reads
     * it: for a chart ADOPTED into an extension whose own type is empty, that answers with the extension
     * object's type.
     *
     * @param owner the (tx-bound) owner of the new item
     * @param item the new item, not yet attached, its {@code isFolder} flag already set
     */
    static void inheritChartValueType(EObject owner, PredefinedItem item)
    {
        if (owner instanceof ChartOfCharacteristicTypes chart
            && item instanceof ChartOfCharacteristicTypesPredefinedItem cctItem && !cctItem.isIsFolder()
            && cctItem.getType() == null)
        {
            TypeDescription chartType = chart.getTypeDescription();
            if (chartType != null)
            {
                cctItem.setType(copyOf(chartType));
            }
        }
    }

    /**
     * A copy of {@code source} built the way the platform's {@code TypeDescriptionBuilder.clone}
     * builds one: a new plain {@link TypeDescription} over the SAME type items (a reference list) with
     * each qualifier block copied, so the source - contained by its own owner - is never moved.
     */
    private static TypeDescription copyOf(TypeDescription source)
    {
        TypeDescription copy = McoreFactory.eINSTANCE.createTypeDescription();
        copy.getTypes().addAll(source.getTypes());
        copy.setBinaryQualifiers(EcoreUtil.copy(source.getBinaryQualifiers()));
        copy.setDateQualifiers(EcoreUtil.copy(source.getDateQualifiers()));
        copy.setNumberQualifiers(EcoreUtil.copy(source.getNumberQualifiers()));
        copy.setStringQualifiers(EcoreUtil.copy(source.getStringQualifiers()));
        return copy;
    }

    /**
     * Builds/validates the {@code valueType} on {@code item} (issue #296 P2): meaningful ONLY for a
     * {@link ChartOfCharacteristicTypesPredefinedItem} - a {@link CatalogPredefinedItem} has no such
     * concept and is rejected outright. An EXPLICIT JSON {@code null} CLEARS an existing value type
     * ({@link PredefinedWriter#create} rejects a null upstream, mirroring how {@link PredefinedCodes#applyCode} treats a code clear
     * as a MODIFY concept in practice). Otherwise builds the {@link TypeDescription} via
     * {@link MetadataTypeBuilder#build(JsonElement, Configuration, Version, boolean)} - the SAME
     * payload shape / platform-type resolution an attribute's {@code type} property uses - using the
     * Configuration/Version/isExtensionProject context the caller stashed on {@code props}
     * ({@link ItemProps#config}/{@link ItemProps#version}/{@link ItemProps#isExtensionProject}): this
     * pure-EMF writer has no other way to reach the platform type-resolution machinery, so the caller
     * (create_metadata / modify_metadata) supplies it - mirroring how the generic attribute-type path
     * (e.g. {@code ModifyMetadataTool#prepareTypeDescription}) resolves the same context.
     *
     * <p>A caller REFUSAL is returned; a missing platform context is RAISED unmarked, because the
     * calling tool marks every returned string as a refusal and a server failure must keep its ERROR.
     *
     * @return {@code null} on success, or a ready, actionable error message
     * @throws IllegalStateException when the platform context needed to build the type is missing
     */
    static String applyValueType(EObject owner, PredefinedItem item, ItemProps props)
    {
        if (!(owner instanceof ChartOfCharacteristicTypes)
            || !(item instanceof ChartOfCharacteristicTypesPredefinedItem cctItem))
        {
            return "'valueType' applies only to a ChartOfCharacteristicTypes predefined item; " //$NON-NLS-1$
                + PredefinedOwnerRules.ownerLabel(owner) + " does not support it (it takes 'description'/'code', and its " //$NON-NLS-1$
                + "own owner-specific properties - see the modify_metadata description)."; //$NON-NLS-1$
        }
        JsonElement valueType = props.valueType;
        if (valueType == null || valueType.isJsonNull())
        {
            cctItem.setType(null);
            return null;
        }
        MetadataTypeBuilder.Result result = buildCharacteristicType(valueType, props);
        if (result.error != null)
        {
            return "Invalid 'valueType': " + result.error; //$NON-NLS-1$
        }
        return assignCharacteristicType(cctItem, result.typeDescription);
    }

    private static MetadataTypeBuilder.Result buildCharacteristicType(JsonElement valueType, ItemProps props)
    {
        if (props.version == null)
        {
            throw new IllegalStateException(
                "Cannot resolve the platform version needed to build 'valueType'."); //$NON-NLS-1$
        }
        if (props.config == null)
        {
            throw new IllegalStateException(
                "Cannot build 'valueType': the configuration context is unavailable."); //$NON-NLS-1$
        }
        MetadataTypeBuilder.Result result =
            MetadataTypeBuilder.build(valueType, props.config, props.version, props.isExtensionProject);
        if (result.platformFailure)
        {
            throw result.asException("Cannot build 'valueType': " + result.error); //$NON-NLS-1$
        }
        return result;
    }

    private static String assignCharacteristicType(ChartOfCharacteristicTypesPredefinedItem cctItem,
        TypeDescription description)
    {
        // A generic reference ({kind:'DocumentRef'}) is EDT's type editor's call for this item (#966).
        GenericReferenceTypeOffer.Problem offer = GenericReferenceTypeOffer.check(cctItem,
            cctItem.eClass().getEStructuralFeature("type"), description); //$NON-NLS-1$
        if (offer != null && offer.platformFailure())
        {
            throw new IllegalStateException("Cannot build 'valueType': " + offer.message()); //$NON-NLS-1$
        }
        if (offer != null)
        {
            return "Invalid 'valueType': " + offer.message(); //$NON-NLS-1$
        }
        cctItem.setType(description);
        return null;
    }
}
