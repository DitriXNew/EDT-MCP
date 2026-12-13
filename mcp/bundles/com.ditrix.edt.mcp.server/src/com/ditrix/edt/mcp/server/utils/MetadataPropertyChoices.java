/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.ValueKind;

/** Lists permitted property values and resolves enum literals. */
public final class MetadataPropertyChoices
{
    private MetadataPropertyChoices()
    {
    }

    /**
     * Resolves an enum input string to its {@link EEnumLiteral} on an enum feature, case-insensitively
     * by literal or by name.
     *
     * @param feature the enum feature
     * @param value the input value
     * @return the matching literal, or {@code null} if the value is not a valid literal
     */
    public static EEnumLiteral resolveEnumLiteral(EStructuralFeature feature, String value)
    {
        EEnum eEnum = enumTypeOf(feature);
        if (eEnum == null || value == null)
        {
            return null;
        }
        for (EEnumLiteral literal : eEnum.getELiterals())
        {
            if (value.equalsIgnoreCase(literal.getLiteral()) || value.equalsIgnoreCase(literal.getName()))
            {
                return literal;
            }
        }
        return null;
    }

    // ---- internals ------------------------------------------------------------------------------

    private static EEnum enumTypeOf(EStructuralFeature feature)
    {
        if (feature instanceof EAttribute)
        {
            EClassifier type = ((EAttribute)feature).getEAttributeType();
            if (type instanceof EEnum)
            {
                return (EEnum)type;
            }
        }
        return null;
    }

    /**
     * The "allowed values" column for a property of {@code holder}: what EDT offers for a
     * {@link ValueKind#FIELD_LIST} or {@link ValueKind#EXCLUDED_COMMANDS} depends on the OBJECT
     * (its inferred fields or commands), every other kind's values on the feature alone.
     */
    static List<String> allowedValuesFor(EObject holder, EStructuralFeature feature, ValueKind kind)
    {
        if (kind == ValueKind.EXCLUDED_COMMANDS)
        {
            return ExcludedCommandsSupport.allowedValues(holder);
        }
        return kind == ValueKind.FIELD_LIST ? FieldListSupport.allowedValues(holder, feature)
            : allowedValuesFor(feature, kind);
    }

    /** The schema "allowed values" column: enum literals for enum kinds, reference target otherwise. */
    static List<String> allowedValuesFor(EStructuralFeature feature, ValueKind kind)
    {
        if (kind == ValueKind.FORM_CHOICE_VALUES)
        {
            return "choiceParameters".equals(feature.getName())
                ? List.of("[{name,value:ValueSpec}]; fixedArray: {kind:'fixedArray',values:[ValueSpec]}; [] clears")
                : List.of("[{name,dataPath,changeMode:'Clear'|'DontChange'}]; [] clears");
        }
        if (kind == ValueKind.MEMBER_VALUES)
        {
            return switch (feature.getName())
            {
                case "fillValue" -> List.of("ValueSpec: {kind,value}; {kind:'ref',ref}; {kind:'undefined'}");
                case "choiceParameters" -> List.of("[{name,value:ValueSpec}]; fixedArray: {kind:'fixedArray',values:[ValueSpec]}; [] clears");
                default -> List.of("[{name,field,changeMode:'Clear'|'DontChange'}]; [] clears");
            };
        }
        if (kind == ValueKind.ENUM || kind == ValueKind.MANY_ENUM)
        {
            return enumLiterals(feature);
        }
        return referenceChoices(feature, kind);
    }

    private static List<String> referenceChoices(EStructuralFeature feature, ValueKind kind)
    {
        if (kind == ValueKind.REFERENCE || kind == ValueKind.MANY_REFERENCE)
        {
            if (MetadataReferenceKinds.isCommandGroupReference(feature))
            {
                // Both forms modify_metadata takes, not the bare interface name (issue #733).
                return Collections.singletonList(MetadataPropertyIntrospector.COMMAND_GROUP_ALLOWED);
            }
            String target = MetadataReferenceKinds.referenceTargetTypeName(feature);
            return target != null ? Collections.singletonList(target) : null;
        }
        if (kind == ValueKind.SCHEDULE)
        {
            return Collections.singletonList(ScheduledJobScheduleSupport.SHAPE);
        }
        if (kind == ValueKind.COLOR || kind == ValueKind.FONT)
        {
            // The value shape, shown where the property is discovered (issue #660).
            return Collections.singletonList(kind == ValueKind.COLOR ? AppearanceValueBuilder.COLOR_SHAPES
                : AppearanceValueBuilder.FONT_SHAPES);
        }
        return Collections.emptyList();
    }

    private static List<String> enumLiterals(EStructuralFeature feature)
    {
        List<String> values = new ArrayList<>();
        EEnum eEnum = enumTypeOf(feature);
        if (eEnum != null)
        {
            for (EEnumLiteral literal : eEnum.getELiterals())
            {
                values.add(literal.getName());
            }
        }
        return values;
    }
}
