/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsModelLists.listDifference;
import static com.ditrix.edt.mcp.server.utils.DcsModelDifference.difference;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com._1c.g5.v8.dt.form.model.FormPackage;

/**
 * Compares the effective model content authored by the DCS writer.
 *
 * <p>This deliberately does not compare {@link EObject#eIsSet(EStructuralFeature)}. BM records an
 * explicit assignment of a default differently from a detached EMF object, although both expose
 * the same value and serialize/read the same way. Persisted attributes and the tool's ownership
 * tree are instead compared field by field. References outside that explicit ownership boundary
 * are not content the writer can claim to have applied and do not participate.</p>
 */
public final class DcsModelComparison
{

    private DcsModelComparison()
    {
        // Utility class
    }

    /**
     * Returns the first effective-content difference, including its model path, or {@code null}.
     */
    public static String firstDifference(EObject expected, EObject actual)
    {
        Map<EObject, Set<EObject>> visited = new IdentityHashMap<>();
        return firstDifference(expected, actual, "root", visited); //$NON-NLS-1$
    }

    /**
     * Takes a detached snapshot of the complete dynamic-list content owned by this tool.
     * {@code listSettings} is an external, non-containment property, so ordinary
     * {@link EcoreUtil#copy(EObject)} would retain a pointer to the transaction-owned object.
     */
    public static DynamicListExtInfo snapshot(DynamicListExtInfo source)
    {
        if (source == null)
        {
            return null;
        }
        DynamicListExtInfo result = EcoreUtil.copy(source);
        DataCompositionSettings settings = source.getListSettings();
        result.setListSettings(settings == null ? null : EcoreUtil.copy(settings));
        return result;
    }

    static String firstDifference(EObject expected, EObject actual, String path,
        Map<EObject, Set<EObject>> visited)
    {
        if (expected == actual)
        {
            return null;
        }
        if (expected == null || actual == null)
        {
            return difference(path, expected, actual);
        }
        if (!Objects.equals(expected.eClass().getName(), actual.eClass().getName()))
        {
            return difference(path + "/@type", expected.eClass().getName(), //$NON-NLS-1$
                actual.eClass().getName());
        }
        if (!markVisited(expected, actual, visited))
        {
            return null;
        }

        for (EStructuralFeature expectedFeature : expected.eClass().getEAllStructuralFeatures())
        {
            if (ignored(expectedFeature))
            {
                continue;
            }
            String difference = compareFeature(expected, actual, expectedFeature, path, visited);
            if (difference != null)
            {
                return difference;
            }
        }
        return null;
    }

    private static boolean ignored(EStructuralFeature expectedFeature)
    {
        boolean authoredExternal = expectedFeature
            == FormPackage.Literals.DYNAMIC_LIST_EXT_INFO__LIST_SETTINGS;
        return expectedFeature.isDerived() || !expectedFeature.isChangeable()
            || expectedFeature.isTransient() && !authoredExternal
            || expectedFeature instanceof EReference
                && !((EReference)expectedFeature).isContainment() && !authoredExternal;
    }

    private static String compareFeature(EObject expected, EObject actual,
        EStructuralFeature expectedFeature, String path, Map<EObject, Set<EObject>> visited)
    {
        EStructuralFeature actualFeature = actual.eClass()
            .getEStructuralFeature(expectedFeature.getName());
        String featurePath = path + '/' + expectedFeature.getName();
        if (actualFeature == null)
        {
            return difference(featurePath, expected.eGet(expectedFeature), "<missing feature>"); //$NON-NLS-1$
        }
        Object expectedValue = expected.eGet(expectedFeature);
        Object actualValue = actual.eGet(actualFeature);
        if (expectedFeature
            == FormPackage.Literals.DYNAMIC_LIST_EXT_INFO__LIST_SETTINGS
            && expectedValue == null && actualValue != null)
        {
            // The platform materializes a default settings carrier after commit, so its
            // presence cannot contradict a request that did not author listSettings (issue #581).
            return null;
        }
        String difference;
        if (expectedFeature instanceof EAttribute)
        {
            difference = attributeDifference(expectedValue, actualValue, featurePath);
        }
        else if (expectedFeature instanceof EReference)
        {
            difference = referenceDifference((EReference)expectedFeature, expectedValue,
                actualValue, featurePath, visited);
        }
        else
        {
            difference = Objects.deepEquals(expectedValue, actualValue) ? null
                : difference(featurePath, expectedValue, actualValue);
        }
        return difference;
    }

    private static String attributeDifference(Object expected, Object actual, String path)
    {
        if (expected instanceof List<?> || actual instanceof List<?>)
        {
            return listDifference(expected, actual, path, false, null, null);
        }
        return Objects.deepEquals(expected, actual) ? null : difference(path, expected, actual);
    }

    private static String referenceDifference(EReference reference, Object expected, Object actual,
        String path, Map<EObject, Set<EObject>> visited)
    {
        boolean owned = reference.isContainment()
            || reference == FormPackage.Literals.DYNAMIC_LIST_EXT_INFO__LIST_SETTINGS;
        if (reference.isMany())
        {
            return listDifference(expected, actual, path, owned, reference, visited);
        }
        if (owned)
        {
            if (expected instanceof EObject || actual instanceof EObject)
            {
                return firstDifference(asEObject(expected), asEObject(actual), path, visited);
            }
            return Objects.equals(expected, actual) ? null : difference(path, expected, actual);
        }
        return Objects.equals(expected, actual) ? null : difference(path, expected, actual);
    }

    private static boolean markVisited(EObject expected, EObject actual,
        Map<EObject, Set<EObject>> visited)
    {
        Set<EObject> actuals = visited.computeIfAbsent(expected,
            unused -> Collections.newSetFromMap(new IdentityHashMap<EObject, Boolean>()));
        return actuals.add(actual);
    }

    static EObject asEObject(Object value)
    {
        return value instanceof EObject ? (EObject)value : null;
    }
}
