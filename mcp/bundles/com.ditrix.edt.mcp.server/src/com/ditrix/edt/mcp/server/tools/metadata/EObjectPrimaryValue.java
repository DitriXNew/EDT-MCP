/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Finds the primary attribute of a simple model wrapper. */
final class EObjectPrimaryValue
{
    private EObjectPrimaryValue()
    {
    }

    /** Feature names that typically hold primary values in wrapper classes */
    private static final List<String> PRIMARY_VALUE_FEATURE_NAMES =
        Arrays.asList("category", "group", "type", "value"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * Get the "primary value" from a wrapper EObject.
     *
     * Priority order:
     * 1. Enum attribute (like 'category' in StandardCommandGroup)
     * 2. Known primary value feature names (category, group, type, value)
     * 3. 'name' feature
     * 4. First non-derived, non-name attribute
     * 5. Class name as fallback
     *
     * @param eObj the EObject to extract value from
     * @return the primary value, or class name as fallback
     */
    public static Object getPrimaryValue(EObject eObj)
    {
        if (eObj == null)
        {
            return null;
        }

        EClass eClass = eObj.eClass();

        // 1. Look for enum attributes first (highest priority)
        Object enumValue = findEnumAttributeValue(eObj, eClass);
        if (enumValue != null)
        {
            return enumValue;
        }

        // 2. Look for known primary value feature names
        Object namedFeatureValue = findNamedPrimaryFeatureValue(eObj, eClass);
        if (namedFeatureValue != null)
        {
            return namedFeatureValue;
        }

        // 3. Try 'name' feature
        Object nameValue = findNameFeatureValue(eObj, eClass);
        if (nameValue != null)
        {
            return nameValue;
        }

        // 4. First non-derived, non-name attribute that is set
        Object firstSetAttr = findFirstSetNonNameAttribute(eObj, eClass);
        if (firstSetAttr != null)
        {
            return firstSetAttr;
        }

        // 5. Fallback to class name
        return eClass.getName();
    }

    /**
     * Find the value of the first non-derived enum attribute that is set.
     *
     * @param eObj the owning EObject
     * @param eClass the EObject's class
     * @return the enum value, or {@code null} if no enum attribute holds a value
     */
    private static Object findEnumAttributeValue(EObject eObj, EClass eClass)
    {
        for (EAttribute attr : eClass.getEAllAttributes())
        {
            if (attr.isDerived() || attr.isTransient())
            {
                continue;
            }

            Object value = eObj.eGet(attr);
            if (value != null && value.getClass().isEnum())
            {
                return value;
            }
        }
        return null;
    }

    /**
     * Find the value of the first known primary-value feature (category, group, type, value).
     *
     * @param eObj the owning EObject
     * @param eClass the EObject's class
     * @return the feature value, or {@code null} if none of the known features is set
     */
    private static Object findNamedPrimaryFeatureValue(EObject eObj, EClass eClass)
    {
        for (String featureName : PRIMARY_VALUE_FEATURE_NAMES)
        {
            EStructuralFeature f = eClass.getEStructuralFeature(featureName);
            if (f != null && eObj.eIsSet(f))
            {
                Object value = eObj.eGet(f);
                if (value != null)
                {
                    return value;
                }
            }
        }
        return null;
    }

    /**
     * Find the value of the 'name' feature when it is set and non-empty.
     *
     * @param eObj the owning EObject
     * @param eClass the EObject's class
     * @return the name value, or {@code null} if the feature is absent, unset, or empty
     */
    private static Object findNameFeatureValue(EObject eObj, EClass eClass)
    {
        EStructuralFeature nameFeature = eClass.getEStructuralFeature("name"); //$NON-NLS-1$
        if (nameFeature != null && eObj.eIsSet(nameFeature))
        {
            Object name = eObj.eGet(nameFeature);
            if (name != null && !name.toString().isEmpty())
            {
                return name;
            }
        }
        return null;
    }

    /**
     * Find the value of the first set, non-derived attribute that is not a name attribute.
     *
     * @param eObj the owning EObject
     * @param eClass the EObject's class
     * @return the attribute value, or {@code null} if no such attribute holds a value
     */
    private static Object findFirstSetNonNameAttribute(EObject eObj, EClass eClass)
    {
        for (EAttribute attr : eClass.getEAllAttributes()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (attr.isDerived() || attr.isTransient())
            {
                continue;
            }
            String attrName = attr.getName();
            if ("name".equalsIgnoreCase(attrName) || "nameRu".equalsIgnoreCase(attrName)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                continue;
            }
            if (eObj.eIsSet(attr))
            {
                Object value = eObj.eGet(attr);
                if (value != null)
                {
                    return value;
                }
            }
        }
        return null;
    }

    /**
     * Get the primary value formatted as a string.
     *
     * @param eObj the EObject to extract value from
     * @return the primary value as string
     */
    public static String getPrimaryValueAsString(EObject eObj)
    {
        Object value = getPrimaryValue(eObj);
        if (value == null)
        {
            return ""; //$NON-NLS-1$
        }
        return value.toString();
    }
}
