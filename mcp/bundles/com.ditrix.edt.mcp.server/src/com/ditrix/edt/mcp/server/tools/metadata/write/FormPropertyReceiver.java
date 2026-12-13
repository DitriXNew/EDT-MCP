/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.FormItemExtInfo;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;

public final class FormPropertyReceiver
{
    private FormPropertyReceiver() { }

    /**
     * Resolves the write receiver for a form-member property named {@code propName}: whether it lives
     * on the member directly or on the member's nested {@code <extInfo>}, plus the extInfo instance the
     * property is classified against. A DIRECT feature wins (mirroring {@link
     * MetadataPropertyIntrospector#findFeature(EObject, EObject, String)}). When the element carries no
     * extInfo instance yet but CAN (a form group's layout props live under an as-yet-uncreated
     * {@code <extInfo>}), the property is classified against a THROWAWAY (unattached) instance of the
     * element's concrete extInfo EClass, so an extInfo property is visible WITHOUT mutating the model
     * during validation - the real extInfo holder is created (and reused) at apply time via
     * {@link com.ditrix.edt.mcp.server.utils.FormItemPairing#ensureExtInfo}. Fully reflective; a no-op for an element with no extInfo.
     */
    public static FormHolder resolveFormHolder(EObject member, String propName)
    {
        EObject extInfo = extInfoOf(member);
        // A form group whose live extInfo no longer matches its `type` is STALE (the type was changed):
        // classify against the type-AUTHORITATIVE extInfo, not the stale holder, so a property is
        // validated against the class ensureExtInfo will actually (re)create at apply time (#235 review).
        EClass authoritative = FormItemExtInfo.resolveExtInfoEClass(member);
        boolean stale = extInfo != null && authoritative != null
            && !extInfo.eClass().getName().equals(authoritative.getName());
        EObject classifyAgainst = stale ? null : extInfo;
        PropertyInfo info = MetadataPropertyIntrospector.findFeature(member, classifyAgainst, propName);
        if (info == null && classifyAgainst == null && canProbeExtInfo(propName, authoritative))
        {
            EObject probe = authoritative.getEPackage().getEFactoryInstance().create(authoritative);
            PropertyInfo onProbe = MetadataPropertyIntrospector.findFeature(member, probe, propName);
            if (onProbe != null && onProbe.onExtInfo)
            {
                return new FormHolder(true, probe);
            }
        }
        return new FormHolder(info != null && info.onExtInfo, classifyAgainst);
    }

    private static boolean canProbeExtInfo(String propName, EClass authoritative)
    {
        return propName != null && !propName.isEmpty() && authoritative != null
            && !authoritative.isAbstract() && authoritative.getEPackage() != null;
    }

    /**
     * The element's nested {@code <extInfo>} EObject, read reflectively from the single-valued
     * {@code extInfo} containment reference, or {@code null} when the element has no such feature (an
     * mdclass object) or the slot is empty. Self-contained (no form-model import).
     */
    private static EObject extInfoOf(EObject element)
    {
        EStructuralFeature feature = element.eClass().getEStructuralFeature("extInfo"); //$NON-NLS-1$
        if (feature instanceof EReference && !feature.isMany())
        {
            Object value = element.eGet(feature);
            if (value instanceof EObject)
            {
                return (EObject)value;
            }
        }
        return null;
    }

    /**
     * The resolved receiver for a form-member property: {@code onExtInfo} tells the caller whether the
     * write goes to the member's nested {@code <extInfo>} holder (vs the member itself), and
     * {@code classifyExtInfo} is the extInfo instance the property was classified against (a live
     * instance, a throwaway probe for an as-yet-uncreated extInfo, or {@code null} for a pure-direct
     * member) - passed to {@link #prepare} so the value is coerced to the correct feature. Carries no
     * behaviour. Package-visible so {@link #resolveFormHolder} is unit-testable.
     */
    public static final class FormHolder
    {
        public final boolean onExtInfo;
        public final EObject classifyExtInfo;

        public FormHolder(boolean onExtInfo, EObject classifyExtInfo)
        {
            this.onExtInfo = onExtInfo;
            this.classifyExtInfo = classifyExtInfo;
        }
    }
}
