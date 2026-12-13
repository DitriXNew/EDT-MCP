/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.List;
import java.util.Map;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;

import org.eclipse.emf.ecore.EObject;

public final class CloneValidation
{
    private CloneValidation() { }

    public static void validateClone(MdObject source, MdObject clone, String newName)
    {
        validateClone(source, clone, newName, null);
    }

    /**
     * @param sourceNamespace the source's BM namespace when the clone lives in ANOTHER project: then no clone
     *     reference may stay in the source namespace at all, and a top address equal to the source's (the clone keeps
     *     the source name) is the clone itself; {@code null} for a clone in the same project
     */
    public static void validateClone(MdObject source, MdObject clone, String newName, String sourceNamespace)
    {
        validateIdentity(source, clone, newName);
        Map<String, EObject> originals = MetadataClonePlan.graph(source);
        Map<String, EObject> copies = MetadataClonePlan.graph(clone);
        for (Map.Entry<String, EObject> entry : originals.entrySet())
        {
            EObject counterpart = copies.get(entry.getKey());
            if (counterpart == null || counterpart == entry.getValue())
            {
                throw new IllegalStateException("Incomplete native copy at '" + entry.getKey()
                    + "'. Inspect the clone before retrying.");
            }
            checkReferences(source, clone, sourceNamespace, originals, entry.getKey(), counterpart);
        }
    }

    private static void validateIdentity(MdObject source, MdObject clone, String newName)
    {
        if (source == clone || java.util.Objects.equals(source.getUuid(), clone.getUuid())
            || (newName != null && !newName.equals(clone.getName())))
        {
            throw new IllegalStateException("EDT did not create a new identity under the requested name. "
                + "Inspect get_metadata_objects and do not repeat confirm.");
        }
        com.ditrix.edt.mcp.server.utils.MetadataCloneIdentities.validate(
            List.of(new com.ditrix.edt.mcp.server.utils.MetadataSetReferences.Member(source, clone)));
    }

    private static void checkReferences(MdObject source, MdObject clone, String sourceNamespace,
        Map<String, EObject> originals, String key, EObject counterpart)
    {
        for (org.eclipse.emf.ecore.EReference reference : counterpart.eClass().getEAllReferences())
        {
            if (owned(reference)) continue;
            Object value = counterpart.eGet(reference, false);
            Iterable<?> targets = value instanceof Iterable<?> ? (Iterable<?>)value : java.util.Arrays.asList(value);
            for (Object target : targets)
            {
                if (originalTarget(target, originals, source, clone, sourceNamespace))
                {
                    throw new IllegalStateException("Clone reference '" + reference.getName()
                        + "' still targets an original owned node at '" + key
                        + "'. Inspect the clone before retrying.");
                }
            }
        }
    }

    private static boolean owned(org.eclipse.emf.ecore.EReference reference)
    {
        return reference.isDerived() || reference.isContainment() || reference.isContainer()
            || (reference.isTransient() && !MetadataClonePlan.external(reference));
    }

    private static boolean originalTarget(Object target, Map<String, EObject> originals, MdObject source,
        MdObject clone, String sourceNamespace)
    {
        boolean originalTarget = originals.containsValue(target);
        if (target instanceof EObject && source instanceof IBmObject)
        {
            org.eclipse.emf.common.util.URI uri = org.eclipse.emf.ecore.util.EcoreUtil.getURI((EObject)target);
            if (com._1c.g5.v8.bm.core.BmUriUtil.isBmUri(uri))
            {
                originalTarget |= targetsSource(uri, ((IBmObject)source).bmGetFqn(), sourceNamespace,
                    source.getName().equals(clone.getName()));
            }
        }
        return originalTarget;
    }

    /**
     * Whether a clone reference still points at the source. In one project that is any address inside the source's
     * top object. In another project a reference left in the source namespace is never valid, and the source's
     * address in the destination namespace is the clone's own exactly when the clone kept the source name.
     *
     * @param uri a BM reference of the clone
     * @param sourceTop the source's top FQN
     * @param sourceNamespace the source namespace of a cross-project clone, {@code null} in one project
     * @param keptName whether the clone has the source's name
     */
    public static boolean targetsSource(org.eclipse.emf.common.util.URI uri, String sourceTop, String sourceNamespace,
        boolean keptName)
    {
        String top = com._1c.g5.v8.bm.core.BmUriUtil.extractTopObjectFqn(uri);
        boolean sourceAddress = top != null && sourceTop != null
            && (top.equals(sourceTop) || top.startsWith(sourceTop + "."));
        if (sourceNamespace == null)
        {
            return sourceAddress;
        }
        return sourceNamespace.equals(com._1c.g5.v8.bm.core.BmUriUtil.extractNamespace(uri))
            || (sourceAddress && !keptName);
    }
}
