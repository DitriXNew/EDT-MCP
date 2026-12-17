/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

record MetadataSetPath(MetadataSetLinks links, MetadataSetAddress addresses)
{
    /** One containment step to a node of a source object: the feature, the place in a list or -1, the node. */
    record Step(EReference feature, int index, EObject node)
    {
    }

    /** The containment steps from the root of {@code node} down to it; empty when one of them has no feature. */
    static List<Step> steps(EObject node)
    {
        List<Step> result = new ArrayList<>();
        for (EObject current = node; current.eContainer() != null; current = current.eContainer())
        {
            EReference feature = current.eContainmentFeature();
            if (feature == null)
            {
                return List.of();
            }
            int index = feature.isMany() ? ((List<?>)current.eContainer().eGet(feature)).indexOf(current) : -1;
            result.add(0, new Step(feature, index, current));
        }
        return result;
    }

    /** The index of the first step below the deepest copied node, or -1 when no container is a copied node. */
    int anchor(List<Step> steps)
    {
        for (int i = steps.size() - 1; i >= 0; i--)
        {
            if (links.sourceToClone.containsKey(steps.get(i).node().eContainer()))
            {
                return i;
            }
        }
        return -1;
    }

    /**
     * Follows the steps from {@code first} on in the clone. Stops with {@code null} at a step the clone does
     * not hold: what EDT computes after the transaction (the type inside a produced type and the fields of an
     * object are transient) is empty in a fresh clone. A derived feature is never read.
     */
    EObject walk(List<Step> steps, int first)
    {
        EObject current = links.sourceToClone.get(steps.get(first).node().eContainer());
        for (int i = first; i < steps.size() && current != null; i++)
        {
            Step step = steps.get(i);
            EStructuralFeature feature = current.eClass().getEStructuralFeature(step.feature().getName());
            if (!(feature instanceof EReference) || feature.isDerived())
            {
                return null;
            }
            Object held = current.eGet(feature);
            current = child(held, step);
            if (current != null && (current.eIsProxy() || current.eClass() != step.node().eClass()))
            {
                return null;
            }
        }
        return current;
    }

    private EObject child(Object held, Step step)
    {
        if (held instanceof List<?> list)
        {
            return item(list, step);
        }
        return held instanceof EObject one ? one : null;
    }

    /** Match list entries by EDT's collection identity, never by an unchecked position. */
    private EObject item(List<?> list, Step step)
    {
        EStructuralFeature id = MetadataCloneIdentity.feature(step.feature());
        String planned = id == null ? null : addresses.plannedIdentity(step.feature(), step.node(),
            String.valueOf(step.node().eGet(id)));
        EObject found = null;
        for (int i = 0; i < list.size(); i++)
        {
            Object other = list.get(i);
            if (other instanceof EObject candidate && candidate.eClass() == step.node().eClass()
                && (id == null ? i == step.index() : planned.equals(String.valueOf(candidate.eGet(id)))))
            {
                if (found != null)
                {
                    return null;
                }
                found = candidate;
            }
        }
        return found;
    }

    static String describe(List<Step> steps)
    {
        StringBuilder result = new StringBuilder();
        for (Step step : steps)
        {
            result.append('/').append(step.feature().getName());
            if (step.index() >= 0)
            {
                result.append('/').append(step.index());
            }
        }
        return result.toString();
    }
}
