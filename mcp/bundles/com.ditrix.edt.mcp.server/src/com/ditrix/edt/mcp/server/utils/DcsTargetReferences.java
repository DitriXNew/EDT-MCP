/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.BmRole;
import com._1c.g5.v8.bm.core.IBmObject;

/** Reads stable top object identifiers and single-valued references for DCS targets. */
final class DcsTargetReferences
{
    private DcsTargetReferences() { }

    static EObject singleReference(EObject object, String featureName)
    {
        if (object == null)
        {
            return null;
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature == null || feature.isMany())
        {
            return null;
        }
        Object value = object.eGet(feature);
        return value instanceof EObject ? (EObject)value : null;
    }

    static void putId(Map<BmRole, Long> ids, BmRole role, Object object)
    {
        if (object instanceof IBmObject)
        {
            ids.put(role, Long.valueOf(((IBmObject)object).bmGetId()));
        }
    }

    static IBmObject topObject(IBmObject object)
    {
        if (object == null)
        {
            return null;
        }
        return object.bmIsTop() ? object : object.bmGetTopObject();
    }

    /**
     * The FQN of an object's BM top object, or {@code null} when it has none. {@code bmGetFqn()} is
     * legal only on an ATTACHED TOP object and throws otherwise, so both conditions are checked here -
     * a transient {@code @ExternalProperty} sub-resource (a form's list settings, a template's DCS
     * content before it is attached) legitimately has no FQN, and that is an answer, not a failure.
     */
    private static String topFqn(IBmObject object)
    {
        return fqnOrNull(topObject(object));
    }

    static String ownTopFqn(Object object)
    {
        return object instanceof IBmObject ? fqnOrNull((IBmObject)object) : null;
    }

    /**
     * The object's BM FQN, or {@code null} when it has none. {@code bmGetFqn()} is legal only on an
     * ATTACHED TOP object and THROWS otherwise, and {@link IBmObject} exposes no attachment predicate -
     * {@code bmIsTop()} alone is not enough, because a detached top object still answers {@code true}.
     * The call is therefore the only reliable test.
     * <p>
     * Having no FQN is a legitimate answer here, not a failure: a form's list settings and a template's
     * DCS content are transient {@code @ExternalProperty} sub-resources that never carry one. Callers
     * fall back to the owning top object, which is what actually drains them to disk.
     */
    static String fqnOrNull(IBmObject object)
    {
        if (object == null || !object.bmIsTop())
        {
            return null;
        }
        try
        {
            return object.bmGetFqn();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    static String carrierFqn(Object object)
    {
        return object instanceof IBmObject ? topFqn((IBmObject)object) : null;
    }

    static String typeName(EObject object)
    {
        return object == null ? "none" : object.eClass().getName(); //$NON-NLS-1$
    }
}
