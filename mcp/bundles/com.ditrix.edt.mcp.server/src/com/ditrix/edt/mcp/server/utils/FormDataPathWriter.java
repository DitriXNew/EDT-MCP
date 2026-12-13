/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

/** Constructs model paths and maintains dynamic-list UseAlways registrations. */
final class FormDataPathWriter
{
    private FormDataPathWriter()
    {
    }

    /** Dynamic-list paths whose UseAlways value differs from the unchecked default. */
    private static final String FEATURE_NOT_DEFAULT_USE_ALWAYS_ATTRIBUTES =
        "notDefaultUseAlwaysAttributes"; //$NON-NLS-1$

    /**
     * Sets a contained {@code DataPath} whose {@code segments} are the dot-split parts of
     * {@code pathString} (e.g. {@code Object.Goods.Product} -> three segments). The validator resolves
     * the path segment by segment (the {@code Object} attribute -> its type -> the {@code Goods}
     * tabular section -> {@code Product}); a single dotted segment would be read as one object name and
     * flagged {@code form-data-path}. The on-disk serializer re-joins the segments with dots, so this
     * stays byte-identical to a designer-built path.
     */
    static void buildDataPath(EObject formModel, EObject item, String pathString)
    {
        EStructuralFeature dpFeat = item.eClass().getEStructuralFeature("dataPath"); //$NON-NLS-1$
        if (dpFeat instanceof EReference)
        {
            EObject dataPath = newDataPath(formModel, Arrays.asList(pathString.split("\\."))); //$NON-NLS-1$
            if (dataPath != null)
            {
                item.eSet(dpFeat, dataPath);
                registerDynamicListUseAlwaysPath(formModel, dataPath);
            }
        }
    }

    /** Shared segment builder for item bindings and additional-column table paths. */
    @SuppressWarnings("unchecked")
    static EObject newDataPath(EObject formModel, List<String> segments)
    {
        EObject dataPath = FormModelAccess.createFromClassifier(formModel, "DataPath"); //$NON-NLS-1$
        if (dataPath != null)
        {
            EStructuralFeature feature = dataPath.eClass().getEStructuralFeature("segments"); //$NON-NLS-1$
            if (feature != null && dataPath.eGet(feature) instanceof EList<?>)
            {
                EList<String> target = (EList<String>)dataPath.eGet(feature);
                segments.stream().filter(segment -> !segment.isEmpty()).forEach(target::add);
            }
        }
        return dataPath;
    }

    /**
     * Registers a copy of a dynamic-list column path on its root form attribute. Dynamic-list
     * columns default to unchecked UseAlways, so the platform represents UseAlways=true by putting
     * the path in {@code notDefaultUseAlwaysAttributes}. The item and registration deliberately keep
     * the same caller-supplied segment spelling.
     */
    @SuppressWarnings("unchecked")
    private static void registerDynamicListUseAlwaysPath(EObject formModel, EObject dataPath)
    {
        List<String> segments = segmentsOf(dataPath);
        if (segments.size() < 2)
        {
            return;
        }
        EObject attribute = FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), segments.get(0));
        if (attribute == null || !FormDynamicListWriter.isDynamicListAttribute(attribute))
        {
            return;
        }
        EStructuralFeature registrationsFeature =
            attribute.eClass().getEStructuralFeature(FEATURE_NOT_DEFAULT_USE_ALWAYS_ATTRIBUTES);
        if (!(registrationsFeature instanceof EReference) || !registrationsFeature.isMany()
            || !(attribute.eGet(registrationsFeature) instanceof EList<?>))
        {
            return;
        }
        EList<EObject> registrations = (EList<EObject>)attribute.eGet(registrationsFeature);
        for (EObject registered : registrations)
        {
            if (sameDataPath(registered, segments))
            {
                return;
            }
        }
        registrations.add(EcoreUtil.copy(dataPath));
    }

    /** The string segments stored on a DataPath, copied out so they survive containment changes. */
    @SuppressWarnings("unchecked")
    static List<String> segmentsOf(EObject dataPath)
    {
        if (dataPath == null)
        {
            return Collections.emptyList();
        }
        EStructuralFeature segmentsFeature = dataPath.eClass().getEStructuralFeature("segments"); //$NON-NLS-1$
        if (segmentsFeature == null || !(dataPath.eGet(segmentsFeature) instanceof List<?>))
        {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        for (Object segment : (List<Object>)dataPath.eGet(segmentsFeature))
        {
            if (segment instanceof String)
            {
                result.add((String)segment);
            }
        }
        return result;
    }

    /** Address equality is case-insensitive; persisted EDT PathKey values still need canonical spelling. */
    static boolean sameDataPath(EObject dataPath, List<String> expectedSegments)
    {
        List<String> actualSegments = segmentsOf(dataPath);
        if (actualSegments.size() != expectedSegments.size())
        {
            return false;
        }
        for (int i = 0; i < actualSegments.size(); i++)
        {
            if (!actualSegments.get(i).equalsIgnoreCase(expectedSegments.get(i)))
            {
                return false;
            }
        }
        return true;
    }

    static void removeUnusedDynamicListUseAlwaysPath(EObject formModel, List<String> path)
    {
        EObject attribute = path.size() >= 2
            ? FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), path.get(0)) : null;
        if (attribute == null || !FormDynamicListWriter.isDynamicListAttribute(attribute) || FormDataPathUsage.formReferencesDataPath(formModel, path))
        {
            return;
        }
        removeRegistrations(attribute, path);
    }

    @SuppressWarnings("unchecked")
    private static void removeRegistrations(EObject attribute, List<String> path)
    {
        EStructuralFeature registrationsFeature =
            attribute.eClass().getEStructuralFeature(FEATURE_NOT_DEFAULT_USE_ALWAYS_ATTRIBUTES);
        if (!(registrationsFeature instanceof EReference) || !registrationsFeature.isMany()
            || !(attribute.eGet(registrationsFeature) instanceof EList<?>))
        {
            return;
        }
        EList<EObject> registrations = (EList<EObject>)attribute.eGet(registrationsFeature);
        for (int i = registrations.size() - 1; i >= 0; i--)
        {
            if (sameDataPath(registrations.get(i), path))
            {
                registrations.remove(i);
            }
        }
    }
}
