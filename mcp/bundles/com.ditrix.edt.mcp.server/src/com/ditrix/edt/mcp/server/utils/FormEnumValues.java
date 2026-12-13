/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Reads, validates and sets enum features using the model's literal names. */
final class FormEnumValues
{
    private FormEnumValues()
    {
    }

    /** Resolves a requested EEnum literal case-insensitively to its canonical form, or {@code null}. */
    static String resolveEnumLiteral(EObject owner, String featureName, String requested)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute)
            || !(((EAttribute)feature).getEAttributeType() instanceof EEnum))
        {
            // The platform model's shape, not the caller's literal: raise it, never refuse it.
            throw FormModelAccess.modelLacks("The form model's " + owner.eClass().getName() + "." + featureName //$NON-NLS-1$ //$NON-NLS-2$
                + " is not an enum attribute."); //$NON-NLS-1$
        }
        for (EEnumLiteral literal : ((EEnum)((EAttribute)feature).getEAttributeType()).getELiterals())
        {
            if (literal.getLiteral().equalsIgnoreCase(requested))
            {
                return literal.getLiteral();
            }
        }
        return null;
    }

    /** A comma-separated list of an EEnum attribute's literals (for the unknown-literal advisory). */
    static String enumLiteralsOf(EObject owner, String featureName)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute)
            || !(((EAttribute)feature).getEAttributeType() instanceof EEnum))
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder();
        for (EEnumLiteral literal : ((EEnum)((EAttribute)feature).getEAttributeType()).getELiterals())
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(literal.getLiteral());
        }
        return sb.toString();
    }

    /** The literal of a set EEnum attribute (e.g. a group's {@code type}), or {@code null}. */
    static String enumLiteralOf(EObject owner, String featureName)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute)
            || !(((EAttribute)feature).getEAttributeType() instanceof EEnum))
        {
            return null;
        }
        Object value = owner.eGet(feature);
        if (value instanceof Enumerator)
        {
            return ((Enumerator)value).getLiteral();
        }
        return value != null ? value.toString() : null;
    }

    static void setEnumFeature(EObject object, String featureName, String literal)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute))
        {
            return;
        }
        EClassifier type = ((EAttribute)feature).getEAttributeType();
        if (!(type instanceof EEnum))
        {
            return;
        }
        EEnumLiteral enumLiteral = ((EEnum)type).getEEnumLiteralByLiteral(literal);
        if (enumLiteral != null)
        {
            object.eSet(feature, enumLiteral.getInstance());
        }
    }

    /**
     * Sets an EEnum feature only when it is not already set ({@code eIsSet}), resolving the requested
     * value against the literal string OR the literal name, case-insensitively. The resilient
     * resolution matters for form-model enums whose literal differs from the name (e.g.
     * {@code ShowTitle851.AUTO} has name {@code "Auto"} but literal {@code "auto"}). A no-op when the
     * feature is absent, not an EEnum, or the value resolves to no literal.
     */
    static void setEnumFeatureIfUnset(EObject object, String featureName, String literalOrName)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute) || object.eIsSet(feature))
        {
            return;
        }
        EClassifier type = ((EAttribute)feature).getEAttributeType();
        if (!(type instanceof EEnum))
        {
            return;
        }
        for (EEnumLiteral enumLiteral : ((EEnum)type).getELiterals())
        {
            if (literalOrName.equalsIgnoreCase(enumLiteral.getLiteral())
                || literalOrName.equalsIgnoreCase(enumLiteral.getName()))
            {
                object.eSet(feature, enumLiteral.getInstance());
                return;
            }
        }
    }
}
