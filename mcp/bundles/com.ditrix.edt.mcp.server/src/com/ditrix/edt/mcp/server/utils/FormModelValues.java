/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Reads and writes scalar model features, titles and adjustable booleans. */
public final class FormModelValues
{
    private FormModelValues()
    {
    }

    private static final String FEATURE_COMMON = "common"; //$NON-NLS-1$
    private static final String FEATURE_TITLE = "title"; //$NON-NLS-1$

    // ---- reflective helpers ---------------------------------------------------------------------

    /** Writes the title for a language CODE into the object's {@code title} EMap (never the name). */
    static void applyTitle(EObject object, String languageCode, String title)
    {
        if (languageCode == null || title == null || title.isEmpty())
        {
            return;
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(FEATURE_TITLE);
        if (feature == null)
        {
            return;
        }
        Object value = object.eGet(feature);
        if (value instanceof EMap<?, ?>)
        {
            @SuppressWarnings("unchecked")
            EMap<String, String> map = (EMap<String, String>)value;
            map.put(languageCode, title);
        }
    }

    /**
     * Fills a contained {@code AdjustableBoolean} feature ({@code userVisible} on a visual item,
     * {@code use} on a command, {@code view} / {@code edit} on a form attribute) with an instance whose
     * {@code common} flag is set - what the platform factory's {@code newAdjustableBoolean} produces.
     * A no-op when the feature is absent.
     * <p>
     * When the declared reference type is ABSTRACT (the {@code AdjustableBoolean} EReference type may be
     * abstract on a live stand - the EFactory cannot instantiate it directly), a CONCRETE instantiable
     * subtype is resolved from the type's own EPackage and instantiated instead, so the feature is set
     * rather than silently dropped (which would lose the designer-exact {@code view}/{@code edit} flags
     * on the seeded object attribute - issue #208 round 2). Only when no concrete subtype is available
     * (the genuinely un-instantiable case) is the feature left unset, staying unattended-safe.
     */
    static void setAdjustableBooleanFeature(EObject owner, String featureName)
    {
        setAdjustableBooleanFeature(owner, featureName, true);
    }

    /**
     * The {@link #setAdjustableBooleanFeature(EObject, String)} variant that writes an explicit
     * {@code common} value, so {@code modify_metadata} can turn an {@code AdjustableBoolean} feature
     * OFF as well as on (issue #382).
     * <p>
     * An ALREADY PRESENT instance is reused and only its {@code common} flag is rewritten. Replacing it
     * with a fresh one would silently drop the sibling {@code for} list - the per-role / per-functional
     * option overrides the designer writes next to {@code common} - turning a flag edit into a quiet
     * loss of adjustment data. A new instance is created only when the feature is genuinely unset.
     *
     * @param owner the object carrying the feature
     * @param featureName the {@code AdjustableBoolean} feature's name
     * @param common the value for the nested {@code common} flag
     * @return {@code true} when the feature was written, {@code false} when it is absent or its type
     *     cannot be instantiated (both left untouched, unattended-safe)
     */
    public static boolean setAdjustableBooleanFeature(EObject owner, String featureName, boolean common)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return false;
        }
        Object existing = owner.eGet(feature);
        if (existing instanceof EObject)
        {
            // Reuse: keep the sibling 'for' overrides, rewrite only the common flag.
            setBooleanFeature((EObject)existing, FEATURE_COMMON, common);
            return true;
        }
        EClass declared = ((EReference)feature).getEReferenceType();
        if (declared == null || declared.getEPackage() == null)
        {
            return false;
        }
        EClass concrete = declared.isAbstract() ? FormModelAccess.concreteSubtype(declared) : declared;
        if (concrete == null)
        {
            return false;
        }
        EObject adjustable = concrete.getEPackage().getEFactoryInstance().create(concrete);
        setBooleanFeature(adjustable, FEATURE_COMMON, common);
        owner.eSet(feature, adjustable);
        return true;
    }

    static void recordKind(EObject element, String[] createdKind)
    {
        if (createdKind != null && createdKind.length > 0)
        {
            createdKind[0] = element.eClass().getName();
        }
    }

    static String stringFeature(EObject object, String featureName)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        Object value = feature != null ? object.eGet(feature) : null;
        return value instanceof String ? (String)value : null;
    }

    static int intFeature(EObject object, String featureName)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        Object value = feature != null ? object.eGet(feature) : null;
        return value instanceof Integer ? ((Integer)value).intValue() : 0;
    }

    static void setStringFeature(EObject object, String featureName, String value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null)
        {
            object.eSet(feature, value);
        }
    }

    static void setBooleanFeature(EObject object, String featureName, boolean value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null)
        {
            object.eSet(feature, Boolean.valueOf(value));
        }
    }

    /**
     * Sets an int feature, skipping the write when the feature already holds that value.
     * <p>
     * The guard is not an optimization: an {@code eSet} with an equal value still marks the object
     * changed, and on an ADOPTED object that is enough to materialize the extension's merged delta
     * into its {@code Form.form} (issue #514). {@link FormItemIds#normalizeFormItemIds} re-stamps the form
     * root's {@code autoCommandBar} sentinel on every single form edit, so without this every write
     * to an adopted form dirtied its root.
     * <p>
     * Deliberately NOT applied to the sibling string / boolean / enum setters. Their call sites
     * write designer-exact defaults ({@code AdjustableBoolean.common == false} is the whole payload
     * of the issue #382 fix), and EMF omits a default-valued feature that was never set - so
     * skipping an equal write there would silently stop serializing the value. Every {@code int}
     * call site here writes an allocated id or the {@code -1} sentinel, never a default.
     */
    static void setIntFeature(EObject object, String featureName, int value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null && !Integer.valueOf(value).equals(object.eGet(feature)))
        {
            object.eSet(feature, Integer.valueOf(value));
        }
    }

    /**
     * Sets a boolean feature only when the factory (or anyone else) has not already set it
     * ({@code eIsSet}); used by {@link FormContentWriter#applyFormDefaults} so the real {@code FormObjectFactory}'s
     * version-correct values are never clobbered. A no-op when the feature is absent.
     */
    static void setBooleanFeatureIfUnset(EObject object, String featureName, boolean value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null && !object.eIsSet(feature))
        {
            object.eSet(feature, Boolean.valueOf(value));
        }
    }
}
