/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/**
 * Utility class for inspecting and analyzing EObject types in EDT EMF model.
 *
 * Provides methods to determine:
 * - If an EObject is a "simple value holder" (like StandardCommandGroup that wraps an enum)
 * - If an EObject needs to be "expanded" (like CharacteristicsDescription with multiple properties)
 * - How to extract the primary/meaningful value from wrapper objects
 *
 * This enables proper formatting without hardcoding class names.
 */
public final class EObjectInspector
{
    /** Maximum number of attributes for a class to be considered a "simple wrapper" */
    private static final int MAX_SIMPLE_WRAPPER_ATTRIBUTES = 5;

    /** Maximum number of attributes for showing as simple value vs expand */
    private static final int MAX_ATTRIBUTES_FOR_SIMPLE_VALUE = 3;

    private EObjectInspector()
    {
        // Utility class
    }

    /**
     * How an EObject value should be formatted.
     */
    public enum FormatStyle
    {
        /** Show as simple text value (e.g., enum name, string) */
        SIMPLE_VALUE,

        /** Show as reference (e.g., "Catalog.Products") */
        REFERENCE,

        /** Expand and show all properties in detail */
        EXPAND
    }

    /**
     * Determine how to format an EObject value.
     *
     * @param eObj the EObject to analyze
     * @return the recommended format style
     */
    public static FormatStyle getFormatStyle(EObject eObj)
    {
        if (eObj == null)
        {
            return FormatStyle.SIMPLE_VALUE;
        }

        // 1. MdObject references should be shown as references
        if (eObj instanceof MdObject)
        {
            return FormatStyle.REFERENCE;
        }

        // 2. Check for containment references (complex objects that need expansion)
        if (hasNonEmptyContainment(eObj))
        {
            return FormatStyle.EXPAND;
        }

        // 3. Count meaningful (set) attributes
        int meaningfulAttrs = countMeaningfulAttributes(eObj);

        // Simple wrappers have few attributes
        if (meaningfulAttrs <= MAX_ATTRIBUTES_FOR_SIMPLE_VALUE)
        {
            return FormatStyle.SIMPLE_VALUE;
        }

        // Complex objects need expansion
        return FormatStyle.EXPAND;
    }

    /**
     * Check if an EClass is a "simple value holder" wrapper class.
     *
     * Simple value holders:
     * - Have NO containment references (don't own complex child objects)
     * - Have at most a few attributes
     *
     * Examples: StandardCommandGroup, Color, Picture
     *
     * @param eClass the EClass to check
     * @return true if it's a simple value holder
     */
    public static boolean isSimpleValueHolder(EClass eClass)
    {
        if (eClass == null)
        {
            return false;
        }

        // Check for containment references
        for (EReference ref : eClass.getEAllReferences())
        {
            if (ref.isContainment() && !ref.isDerived() && !ref.isTransient())
            {
                return false; // Has containment - not a simple wrapper
            }
        }

        // Count non-derived attributes
        int attrCount = 0;
        for (EAttribute attr : eClass.getEAllAttributes())
        {
            if (!attr.isDerived() && !attr.isTransient())
            {
                attrCount++;
            }
        }

        // Simple wrappers typically have few attributes
        return attrCount <= MAX_SIMPLE_WRAPPER_ATTRIBUTES;
    }

    /**
     * Check if an EObject instance is a simple value holder with actual values set.
     *
     * @param eObj the EObject to check
     * @return true if it's a simple value holder
     */
    public static boolean isSimpleValueHolder(EObject eObj)
    {
        if (eObj == null)
        {
            return false;
        }
        return isSimpleValueHolder(eObj.eClass()) && !hasNonEmptyContainment(eObj);
    }

    /**
     * Check if an EObject has non-empty containment references.
     *
     * @param eObj the EObject to check
     * @return true if it has non-empty containment references
     */
    public static boolean hasNonEmptyContainment(EObject eObj)
    {
        if (eObj == null)
        {
            return false;
        }

        for (EReference ref : eObj.eClass().getEAllReferences())
        {
            if (isNonEmptyContainmentReference(eObj, ref))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Check whether a single containment reference holds a non-empty value.
     *
     * @param eObj the owning EObject
     * @param ref the reference to inspect
     * @return true if the reference is a persistent containment reference with a non-empty value
     */
    private static boolean isNonEmptyContainmentReference(EObject eObj, EReference ref)
    {
        if (ref.isContainment() && !ref.isDerived() && !ref.isTransient())
        {
            Object value = eObj.eGet(ref);
            if (value != null)
            {
                if (ref.isMany())
                {
                    return !((Collection<?>) value).isEmpty();
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Count the number of "meaningful" attributes that are set on an EObject.
     * Excludes derived, transient, and volatile attributes.
     *
     * @param eObj the EObject to analyze
     * @return the count of meaningful set attributes
     */
    public static int countMeaningfulAttributes(EObject eObj)
    {
        if (eObj == null)
        {
            return 0;
        }

        int count = 0;
        for (EAttribute attr : eObj.eClass().getEAllAttributes())
        {
            if (attr.isDerived() || attr.isTransient() || attr.isVolatile())
            {
                continue;
            }
            if (eObj.eIsSet(attr))
            {
                count++;
            }
        }
        return count;
    }

    /**
     * Check if an EObject represents a reference to an MdObject.
     *
     * @param eObj the EObject to check
     * @return true if it's an MdObject reference
     */
    public static boolean isMdObjectReference(EObject eObj)
    {
        return eObj instanceof MdObject;
    }
}
