/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataSetPath.describe;
import static com.ditrix.edt.mcp.server.utils.MetadataSetPath.steps;
import static com.ditrix.edt.mcp.server.utils.MetadataSetSource.address;
import static com.ditrix.edt.mcp.server.utils.MetadataSetSource.renamedTail;
import static com.ditrix.edt.mcp.server.utils.MetadataSetSource.sourceAddress;
import static com.ditrix.edt.mcp.server.utils.MetadataSetSource.tops;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.utils.MetadataSetPath.Step;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences.Member;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences.Pair;
import com.ditrix.edt.mcp.server.utils.MetadataSetSource.SourceAddress;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/** The correspondence between the objects of the set and their clones, and the address rules that extend it. */
final class MetadataSetLinks
{
    private final MetadataSetPath paths;
    private final MetadataSetAddress addresses;
    final Map<String, String> tops;
    final Map<String, EObject> sourceRoots = new LinkedHashMap<>();
    final Map<EObject, EObject> sourceToClone = new IdentityHashMap<>();
    final List<Pair> pairs = new ArrayList<>();
    final Map<EObject, Boolean> originalNodes = new IdentityHashMap<>();
    final String sourceNamespace;
    final String targetNamespace;
    final PrefixRename rename;
    final Function<URI, EObject> resolve;

    MetadataSetLinks(List<Member> members, String sourceNamespace, String targetNamespace, PrefixRename rename,
        Function<URI, EObject> resolve)
    {
        this.tops = tops(members);
        this.sourceNamespace = sourceNamespace;
        this.targetNamespace = targetNamespace;
        this.rename = rename;
        this.resolve = resolve;
        for (Member member : members)
        {
            sourceRoots.put(member.sourceTop(), member.source());
            Map<String, EObject> originals = MetadataClonePlan.graph(member.source());
            Map<String, EObject> copies = MetadataClonePlan.graph(member.copy());
            for (Map.Entry<String, EObject> entry : originals.entrySet())
            {
                EObject copy = copies.get(entry.getKey());
                if (copy == null || copy == entry.getValue())
                {
                    throw new IllegalStateException("Incomplete native copy of " + member.sourceTop() + " at '"
                        + entry.getKey() + "'. Inspect the clone before retrying.");
                }
                sourceToClone.put(entry.getValue(), copy);
                originalNodes.put(entry.getValue(), Boolean.TRUE);
                pairs.add(new Pair(member, entry.getKey(), entry.getValue(), copy));
            }
        }
        addresses = new MetadataSetAddress(this);
        paths = new MetadataSetPath(this, addresses);
    }

    /**
     * The clone object that a SOURCE reference value must become, or {@code null} when it targets nothing of
     * the set. One rule for every target inside a member: the node of the clone that sits on the same
     * containment path from the nearest copied node, and when the clone has no such node yet, the address of
     * that path under the clone's top object.
     */
    EObject counterpart(Object value, EReference reference)
    {
        if (!(value instanceof EObject target))
        {
            return null;
        }
        EObject direct = sourceToClone.get(target);
        if (direct != null)
        {
            return direct;
        }
        SourceAddress source = sourceAddress(target, sourceNamespace, tops);
        EObject node = sourceNode(target, source, reference);
        EObject counterpart = node == null ? null : sourceToClone.get(node);
        if (counterpart == null)
        {
            counterpart = followPath(node, source, reference);
            if (counterpart == null) return null;
        }
        if (counterpart == null || !reference.getEReferenceType().isInstance(counterpart))
        {
            throw missing(source.label(), reference);
        }
        return counterpart;
    }

    private EObject sourceNode(EObject target, SourceAddress source, EReference reference)
    {
        EObject node = target;
        if (target.eIsProxy())
        {
            try
            {
                node = source.setTop() == null ? null : resolve.apply(address(sourceNamespace, source.top(), source.path()));
            }
            catch (RuntimeException e)
            {
                throw new IllegalStateException(missing(source.label(), reference)
                    .getMessage(), e);
            }
        }
        if (source.setTop() != null && (node == null || node.eIsProxy()))
        {
            throw missing(source.label(), reference);
        }
        return node;
    }

    private EObject followPath(EObject node, SourceAddress source, EReference reference)
    {
        List<Step> steps = node == null ? List.of() : steps(node);
        int anchor = paths.anchor(steps);
        EObject counterpart = anchor < 0 ? null : paths.walk(steps, anchor);
        if (counterpart != null) return counterpart;
        if (source.setTop() == null)
        {
            if (anchor < 0) return null;
            throw missing(describe(steps), reference);
        }
        EObject resolved = targetNode(node, source, steps, anchor);
        if (resolved == null) throw missing(source.label(), reference);
        return resolved;
    }

    private EObject targetNode(EObject node, SourceAddress source, List<Step> steps, int anchor)
    {
        String top = source.top();
        String path = source.path();
        String setTop = source.setTop();
        // What EDT builds for an object itself (the types it produces, standard attributes and tabular
        // sections, characteristics) may not exist in the clone before the transaction ends. EDT addresses
        // such an element by its path under the top object, and so does a reference it copies to another
        // project; the path of the clone differs only in the names the prefix swap changed.
        String newTop = tops.get(setTop) + renamedTail(top.substring(setTop.length()), rename);
        URI address = address(targetNamespace, newTop, path == null ? null : addresses.renamedPath(top, path, steps));
        EObject counterpart = resolve.apply(address);
        if (counterpart == null && path != null && anchor >= 0
            && steps.stream().anyMatch(step -> step.feature().isDerived() || step.feature().isTransient()))
        {
            counterpart = proxy(node.eClass(), address);
        }
        return counterpart;
    }

    private static IllegalStateException missing(String what, EReference reference)
    {
        return new IllegalStateException("The clone of '" + what + "' that '" + reference.getName()
            + "' must point to does not exist. Inspect the clones with get_metadata_objects and do not repeat "
            + "confirm.");
    }

    private static EObject proxy(EClass type, URI uri)
    {
        EObject proxy = EcoreUtil.create(type);
        ((InternalEObject)proxy).eSetProxyURI(uri);
        return proxy;
    }

}
