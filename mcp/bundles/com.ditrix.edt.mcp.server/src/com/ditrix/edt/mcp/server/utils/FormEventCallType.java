/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Resolves supported event interception literals, including designer aliases. */
final class FormEventCallType
{
    private FormEventCallType()
    {
    }

    private static final String CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE = "ChangeAndValidate"; //$NON-NLS-1$
    /** Enum literal/name of the method-only call type, never valid for a form EVENT. */
    private static final String CALL_TYPE_NAME_CHANGE_AND_VALIDATE = "CHANGE_AND_VALIDATE"; //$NON-NLS-1$
    private static final String CALL_TYPE_LITERAL_OVERRIDE = "Override"; //$NON-NLS-1$
    /** The 1C UI call-type label "Instead" (Вместо) maps to the EMF enum literal "Override". */
    private static final String CALL_TYPE_UI_INSTEAD = "Instead"; //$NON-NLS-1$

    /**
     * Resolves a user-facing form-event call type (Before | After | Instead) to the {@code
     * EventHandlerExtension.callType} EEnum literal. The 1C UI label "Instead" (Вместо) maps to the EMF
     * literal {@code Override}. Matching is case-insensitive against the literal OR the name. The
     * method-only {@code ChangeAndValidate} and any unknown token resolve to {@code null} (the caller
     * then errors loudly). No {@code com._1c.g5.v8.dt.form.model} import - all reflective.
     * Package-visible for the headless unit test.
     */
    static EEnumLiteral resolveEventCallType(EClass eventHandlerExtType, String token)
    {
        EEnum type = eventCallTypeEnum(eventHandlerExtType);
        String want = token.trim();
        if (CALL_TYPE_UI_INSTEAD.equalsIgnoreCase(want))
        {
            want = CALL_TYPE_LITERAL_OVERRIDE; // 1C UI label -> EMF enum literal
        }
        // A form EVENT never accepts the method-only call type, even if addressed by literal or name.
        if (CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE.equalsIgnoreCase(want)
            || CALL_TYPE_NAME_CHANGE_AND_VALIDATE.equalsIgnoreCase(want))
        {
            return null;
        }
        for (EEnumLiteral lit : type.getELiterals())
        {
            // Defense in depth: never hand back the method-only literal even if it were addressed
            // directly. The EEnum literal/name is "ChangeAndValidate" (not the Java constant name), so
            // compare against the literal form, case-insensitively.
            if (CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE.equalsIgnoreCase(lit.getName())
                || CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE.equalsIgnoreCase(lit.getLiteral()))
            {
                continue;
            }
            if (want.equalsIgnoreCase(lit.getLiteral()) || want.equalsIgnoreCase(lit.getName()))
            {
                return lit;
            }
        }
        return null;
    }

    private static EEnum eventCallTypeEnum(EClass eventHandlerExtType)
    {
        EStructuralFeature feature = eventHandlerExtType.getEStructuralFeature(FEATURE_CALL_TYPE);
        EClassifier type = feature instanceof EAttribute ? ((EAttribute)feature).getEAttributeType() : null;
        if (!(type instanceof EEnum))
        {
            // The platform model's shape, not the caller's token: raise it, never refuse it.
            throw FormModelAccess.modelLacks("The form model's " + eventHandlerExtType.getName() + "." + FEATURE_CALL_TYPE //$NON-NLS-1$ //$NON-NLS-2$
                + " is not an enum attribute."); //$NON-NLS-1$
        }
        return (EEnum)type;
    }

    /** The {@code callType} EEnum literal NAME currently set on an EventHandlerExtension, or null. */
    static String callTypeNameOf(EObject handler)
    {
        EStructuralFeature ctFeat = handler.eClass().getEStructuralFeature(FEATURE_CALL_TYPE);
        Object value = ctFeat != null ? handler.eGet(ctFeat) : null;
        return value instanceof Enumerator ? ((Enumerator)value).getName() : null;
    }

    /**
     * The call type of an extension handler as the tools spell it - Before | After | Instead, the
     * literal {@code Override} read as the 1C label "Instead" it stands for - or {@code null} for a
     * handler whose class declares no {@code callType} (a base handler).
     */
    static String callTypeLabelOf(EObject handler)
    {
        String name = callTypeNameOf(handler);
        if (name == null || name.isEmpty())
        {
            return null;
        }
        return CALL_TYPE_LITERAL_OVERRIDE.equalsIgnoreCase(name) ? CALL_TYPE_UI_INSTEAD : name;
    }
}
