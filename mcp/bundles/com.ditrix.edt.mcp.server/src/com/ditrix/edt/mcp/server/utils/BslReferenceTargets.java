/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeSet;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;

/** Collects the same target kinds for original and adopted objects, inside the caller's BM read. */
public final class BslReferenceTargets
{
    private BslReferenceTargets()
    {
        // Utility class.
    }

    /** Keeps already resolved URIs when a produced-types value or slot is unavailable. */
    public static Resolution resolve(IBmObject target)
    {
        List<URI> uris = new ArrayList<>();
        try
        {
            if (target == null)
            {
                return new Resolution(uris, false, "target is unavailable"); //$NON-NLS-1$
            }
            uris.add(EcoreUtil.getURI((EObject)target));
            if (!(target instanceof MdObject))
            {
                return new Resolution(uris, true, null);
            }
            MdObject object = (MdObject)target;
            boolean hasProducedTypes =
                object.eClass().getEStructuralFeature("producedTypes") != null; //$NON-NLS-1$
            MdTypes types = MdClassUtil.getProducedTypes(object);
            if (types == null)
            {
                return new Resolution(uris, !hasProducedTypes,
                    hasProducedTypes ? "produced types are unavailable" : null); //$NON-NLS-1$
            }
            String failure = null;
            for (EObject type : types.eContents())
            {
                String slotFailure = slotFailure(type);
                if (slotFailure == null)
                {
                    // Preserve the existing URI contract until the live #1095 trace proves otherwise.
                    uris.add(EcoreUtil.getURI(type));
                }
                else if (failure == null)
                {
                    failure = slotFailure;
                }
            }
            return new Resolution(uris, failure == null, failure);
        }
        catch (RuntimeException e)
        {
            return new Resolution(uris, false,
                "target lookup failed: " + e.getClass().getSimpleName()); //$NON-NLS-1$
        }
    }

    /** Why a produced-types slot is unusable, or {@code null} when its value is present. */
    private static String slotFailure(EObject type)
    {
        String slotFailure = null;
        if (type instanceof MdType)
        {
            if (((MdType)type).getType() == null)
            {
                slotFailure = "a produced type is unavailable"; //$NON-NLS-1$
            }
        }
        else if (type instanceof MdTypeSet)
        {
            if (((MdTypeSet)type).getTypeSet() == null)
            {
                slotFailure = "a produced type set is unavailable"; //$NON-NLS-1$
            }
        }
        else
        {
            slotFailure = "an indexed produced type could not be classified"; //$NON-NLS-1$
        }
        return slotFailure;
    }

    /** Target availability is independent of whether the semantic index contains every usage. */
    public record Resolution(List<URI> targetURIs, boolean complete, String failureReason)
    {
        public Resolution
        {
            targetURIs = List.copyOf(targetURIs);
        }
    }
}
