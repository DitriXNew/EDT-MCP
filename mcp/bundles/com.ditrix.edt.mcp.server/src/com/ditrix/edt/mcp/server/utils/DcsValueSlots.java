/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.function.BiFunction;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.dcs.model.schema.AvailableValue;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.settings.DcsPackage;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.Value;

/** Classifies EMF value slots and asks the corresponding writer to validate each value. */
final class DcsValueSlots
{
    private DcsValueSlots() {}

    /**
     * Writer sinks keyed by their actual EMF feature. DcsWriterValueSlotCoverageTest discovers
     * Value-bearing accessors/literals in the compiled writers and requires a classification here.
     */
    static final Map<EReference, ValueSlot> VALUE_SLOTS = Map.ofEntries(
        Map.entry(com._1c.g5.v8.dt.dcs.model.core.DcsPackage.Literals
            .DATA_COMPOSITION_PARAMETER_VALUE__PARAMETER, ValueSlot.PARAMETER),
        Map.entry(com._1c.g5.v8.dt.dcs.model.core.DcsPackage.Literals
            .DATA_COMPOSITION_PARAMETER_VALUE__VALUES, ValueSlot.PARAMETER),
        Map.entry(com._1c.g5.v8.dt.dcs.model.core.DcsPackage.Literals
            .PRESENTATION__LOCAL_VALUE, ValueSlot.PRESENTATION),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_GROUP_FIELD__FIELD, ValueSlot.FIELD),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_SELECTED_FIELD__FIELD, ValueSlot.FIELD),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_SELECTED_FIELD_GROUP__FIELD, ValueSlot.FIELD),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_ORDER_ITEM__FIELD, ValueSlot.FIELD),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_APPEARANCE_FIELD__FIELD, ValueSlot.FIELD),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_FILTER_ITEM__LEFT, ValueSlot.UNTYPED),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_FILTER_ITEM__RIGHT, ValueSlot.UNTYPED),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_GROUP_FIELD__PERIOD_ADDITION_BEGIN,
            ValueSlot.PERIOD_BOUND),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_GROUP_FIELD__PERIOD_ADDITION_END,
            ValueSlot.PERIOD_BOUND),
        Map.entry(DcsPackage.Literals.DATA_COMPOSITION_USER_FIELDS_VARIANT__VALUE, ValueSlot.UNTYPED),
        Map.entry(com._1c.g5.v8.dt.dcs.model.schema.DcsPackage.Literals
            .DATA_COMPOSITION_SCHEMA_PARAMETER__VALUES, ValueSlot.DECLARED),
        Map.entry(com._1c.g5.v8.dt.dcs.model.schema.DcsPackage.Literals
            .AVAILABLE_VALUE__VALUE, ValueSlot.REQUIRED_DECLARED),
        Map.entry(McorePackage.Literals.STRUCTURE_PROPERTY__VALUE, ValueSlot.REQUIRED_UNTYPED),
        Map.entry(McorePackage.Literals.LINE__STYLE, ValueSlot.LINE_STYLE),
        Map.entry(McorePackage.Literals.TYPED_VALUE_LIST_ITEM__VALUE, ValueSlot.UNTYPED),
        Map.entry(com._1c.g5.v8.dt.dcs.model.areaTemplate.DcsPackage.Literals
            .DATA_COMPOSITION_AREA_TEMPLATE_FIELD__VALUE, ValueSlot.TEMPLATE),
        Map.entry(com._1c.g5.v8.dt.dcs.model.schema.DcsPackage.Literals
            .DATA_COMPOSITION_SCHEMA_GROUP_TEMPLATE__GROUP_FIELDS, ValueSlot.TEMPLATE));

    enum ValueSlot
    {
        UNTYPED((value, catalogues) -> DcsSettingsValues.untypedValueRefusal(value)),
        FIELD((value, catalogues) -> DcsSettingsValueGuard.fieldValueRefusal(value)),
        PERIOD_BOUND((value, catalogues) -> DcsSettingsValueGuard.periodBoundRefusal(value)),
        DECLARED((value, catalogues) -> DcsWriter.declaredValueRefusal(schemaValueType(value.eContainer()),
            value, catalogues.languages())),
        // The parent checks identity, catalogue, count, and each value with its actual writer.
        PARAMETER((value, catalogues) -> null),
        PRESENTATION((value, catalogues) -> DcsSettingsValueGuard.presentationValueRefusal((LocalString)value,
            catalogues.languages())),
        UNREGISTERED((value, catalogues) -> "this value slot has no registered writer"), //$NON-NLS-1$
        REQUIRED_UNTYPED(UNTYPED.refusal),
        REQUIRED_DECLARED(DECLARED.refusal),
        // The containing LineValue checks the enum's type and literal.
        LINE_STYLE((value, catalogues) -> null),
        // The template writer checks field values and group fields with the whole node.
        TEMPLATE((value, catalogues) -> null);

        final BiFunction<Value, DcsWriterCatalogues, String> refusal;

        ValueSlot(BiFunction<Value, DcsWriterCatalogues, String> refusal)
        {
            this.refusal = refusal;
        }

        boolean requiresValue()
        {
            return this == REQUIRED_UNTYPED || this == REQUIRED_DECLARED;
        }

        private static TypeDescription schemaValueType(EObject owner)
        {
            if (owner instanceof AvailableValue) owner = owner.eContainer();
            if (owner instanceof DataCompositionSchemaParameter)
                return ((DataCompositionSchemaParameter)owner).getValueType();
            if (owner instanceof DataCompositionSchemaDataSetField)
                return ((DataCompositionSchemaDataSetField)owner).getValueType();
            if (owner instanceof DataCompositionSchemaCalculatedField)
                return ((DataCompositionSchemaCalculatedField)owner).getValueType();
            return null;
        }
    }

    static String valueSlotRefusal(Value stored, DcsWriterCatalogues catalogues)
    {
        return DcsReadProjection.valueSlot(stored.eContainmentFeature()).refusal.apply(stored, catalogues);
    }
}
