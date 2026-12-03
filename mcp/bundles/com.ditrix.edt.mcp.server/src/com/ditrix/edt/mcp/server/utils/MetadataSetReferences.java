/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/**
 * Links between the clones of a set that is copied together. EDT copies the objects one after another and leaves a
 * reference from one object to another as an address with the SOURCE name, so every reference of every clone that
 * points into the set is pointed to the clone of its target here, after all clones exist. The match is by BM address,
 * never by a path made of names, so renamed members stay matched.
 *
 * <p>Both methods read and change model objects: call them inside the BM write transaction that holds the clones.
 */
public final class MetadataSetReferences
{
    private MetadataSetReferences()
    {
    }

    /** A member of the set and its clone (named {@code copy}: {@code clone} is taken by Object). */
    public record Member(MdObject source, MdObject copy)
    {
        String sourceTop()
        {
            return source.eClass().getName() + "." + source.getName();
        }

        String cloneTop()
        {
            return copy.eClass().getName() + "." + copy.getName();
        }
    }

    /**
     * Points every reference of the clones that targets an object of the set to the clone of that object.
     *
     * @param members every object of the set with its clone
     * @param sourceNamespace the BM namespace of the source project
     * @param targetNamespace the BM namespace of the destination project
     * @param rename the prefix swap that named the clones
     * @param resolve reads an object by its BM address in the current transaction
     * @return how many references were changed
     * @throws IllegalStateException when a target has no counterpart; nothing is committed then
     */
    public static int retarget(List<Member> members, String sourceNamespace, String targetNamespace,
        PrefixRename rename, Function<URI, EObject> resolve)
    {
        Map<String, String> tops = tops(members);
        Map<EObject, EObject> sourceToClone = new IdentityHashMap<>();
        Map<EObject, Boolean> clones = new IdentityHashMap<>();
        List<EObject> cloneNodes = new ArrayList<>();
        for (Member member : members)
        {
            Map<String, EObject> originals = MetadataClonePlan.graph(member.source());
            Map<String, EObject> copies = MetadataClonePlan.graph(member.copy());
            for (Map.Entry<String, EObject> entry : originals.entrySet())
            {
                EObject copy = copies.get(entry.getKey());
                if (copy == null)
                {
                    throw new IllegalStateException("Incomplete native copy of " + member.sourceTop() + " at '"
                        + entry.getKey() + "'. Inspect the clone before retrying.");
                }
                sourceToClone.put(entry.getValue(), copy);
            }
            for (EObject copy : copies.values())
            {
                clones.put(copy, Boolean.TRUE);
                cloneNodes.add(copy);
            }
        }
        int changed = 0;
        for (EObject node : cloneNodes)
        {
            for (EReference reference : node.eClass().getEAllReferences())
            {
                if (!ordinary(reference) || !reference.isChangeable())
                {
                    continue;
                }
                Object value = node.eGet(reference, false);
                if (value instanceof List<?>)
                {
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>)value;
                    for (int i = 0; i < list.size(); i++)
                    {
                        EObject replacement = replacement(list.get(i), reference, tops, sourceToClone, clones,
                            sourceNamespace, targetNamespace, rename, resolve);
                        if (replacement != null)
                        {
                            list.set(i, replacement);
                            changed++;
                        }
                    }
                }
                else
                {
                    EObject replacement = replacement(value, reference, tops, sourceToClone, clones,
                        sourceNamespace, targetNamespace, rename, resolve);
                    if (replacement != null)
                    {
                        node.eSet(reference, replacement);
                        changed++;
                    }
                }
            }
        }
        return changed;
    }

    /**
     * The postconditions of {@link #retarget}: no clone reference stays in the source namespace, on an original node
     * or on the old address of a renamed object of the set, and every name and string of a clone is what the rename
     * makes of the original.
     *
     * @throws IllegalStateException with the first violation found
     */
    public static void validateSet(List<Member> members, String sourceNamespace, String targetNamespace,
        PrefixRename rename)
    {
        Map<String, String> tops = tops(members);
        Map<EObject, Boolean> originalNodes = new IdentityHashMap<>();
        for (Member member : members)
        {
            MetadataClonePlan.graph(member.source()).values().forEach(node -> originalNodes.put(node, Boolean.TRUE));
        }
        for (Member member : members)
        {
            Map<String, EObject> originals = MetadataClonePlan.graph(member.source());
            Map<String, EObject> copies = MetadataClonePlan.graph(member.copy());
            for (Map.Entry<String, EObject> entry : originals.entrySet())
            {
                EObject original = entry.getValue();
                EObject copy = copies.get(entry.getKey());
                if (copy == null || copy == original)
                {
                    throw new IllegalStateException("Incomplete native copy of " + member.sourceTop() + " at '"
                        + entry.getKey() + "'. Inspect the clone before retrying.");
                }
                checkStrings(member, entry.getKey(), original, copy, rename);
                checkReferences(member, entry.getKey(), copy, tops, originalNodes, sourceNamespace,
                    targetNamespace);
            }
        }
    }

    /** Old top FQN to new top FQN, in the order of the members; an unchanged name is not an entry. */
    private static Map<String, String> tops(List<Member> members)
    {
        Map<String, String> result = new LinkedHashMap<>();
        for (Member member : members)
        {
            result.put(member.sourceTop(), member.cloneTop());
        }
        return result;
    }

    private static boolean ordinary(EReference reference)
    {
        return !(reference.isContainment() || reference.isContainer() || reference.isDerived()
            || reference.isTransient() || MetadataClonePlan.external(reference));
    }

    /** The clone object a reference value must be changed to, or {@code null} when it stays as it is. */
    private static EObject replacement(Object value, EReference reference, Map<String, String> tops,
        Map<EObject, EObject> sourceToClone, Map<EObject, Boolean> clones, String sourceNamespace,
        String targetNamespace, PrefixRename rename, Function<URI, EObject> resolve)
    {
        if (!(value instanceof EObject target) || clones.containsKey(target))
        {
            return null;
        }
        EObject direct = sourceToClone.get(target);
        if (direct != null)
        {
            return direct;
        }
        URI uri = EcoreUtil.getURI(target);
        if (uri == null || !BmUriUtil.isBmUri(uri))
        {
            return null;
        }
        String top = BmUriUtil.extractTopObjectFqn(uri);
        String setTop = top == null ? null : setTopOf(top, tops);
        String namespace = BmUriUtil.extractNamespace(uri);
        if (setTop == null || !(sourceNamespace.equals(namespace) || targetNamespace.equals(namespace)))
        {
            return null;
        }
        String path = BmUriUtil.isTopObjectUri(uri) ? null : BmUriUtil.extractContainmentPath(uri);
        EObject original = resolve.apply(address(sourceNamespace, top, path));
        EObject counterpart = original == null ? null : sourceToClone.get(original);
        if (counterpart == null)
        {
            // A member EDT creates with the object, such as the types it produces, has no node in the graph.
            String newTop = tops.get(setTop) + renamedTail(top.substring(setTop.length()), rename);
            counterpart = resolve.apply(address(targetNamespace, newTop, path));
        }
        if (counterpart == null || !reference.getEReferenceType().isInstance(counterpart))
        {
            throw new IllegalStateException("The clone of '" + top + (path == null ? "" : "#" + path)
                + "' that '" + reference.getName() + "' must point to does not exist. Inspect the clones with "
                + "get_metadata_objects and do not repeat confirm.");
        }
        return counterpart;
    }

    /** The set member whose address is {@code top} or the address of one of its separate models. */
    private static String setTopOf(String top, Map<String, String> tops)
    {
        for (String setTop : tops.keySet())
        {
            if (top.equals(setTop) || top.startsWith(setTop + "."))
            {
                return setTop;
            }
        }
        return null;
    }

    /** {@code .Form.Name.Form}: the names inside a separate model's address follow the prefix swap. */
    private static String renamedTail(String tail, PrefixRename rename)
    {
        if (tail.isEmpty())
        {
            return tail;
        }
        String[] parts = tail.split("\\.", -1);
        for (int i = 2; i < parts.length; i += 2)
        {
            parts[i] = rename.name(parts[i]);
        }
        return String.join(".", parts);
    }

    private static URI address(String namespace, String top, String path)
    {
        return path == null ? BmUriUtil.createTopBmObjectUri(namespace, top)
            : BmUriUtil.createContainedBmObjectUri(namespace, top, path);
    }

    private static void checkStrings(Member member, String key, EObject original, EObject copy, PrefixRename rename)
    {
        for (EAttribute attribute : copy.eClass().getEAllAttributes())
        {
            if (attribute.isDerived() || attribute.isTransient() || attribute.isMany()
                || !(attribute == MdClassPackage.Literals.MD_OBJECT__NAME || NativeMetadataClone.renamesStrings(attribute))
                || !original.eClass().getEAllAttributes().contains(attribute))
            {
                continue;
            }
            Object before = original.eGet(attribute);
            Object after = copy.eGet(attribute);
            if (!(before instanceof String text))
            {
                continue;
            }
            String expected = attribute == MdClassPackage.Literals.MD_OBJECT__NAME ? rename.name(text) : rename.text(text);
            if (!expected.equals(after))
            {
                throw new IllegalStateException("Clone of " + member.sourceTop() + " has '" + after + "' in '"
                    + attribute.getName() + "' at '" + key + "' where the prefix swap gives '" + expected
                    + "'. Inspect the clone before retrying.");
            }
        }
    }

    private static void checkReferences(Member member, String key, EObject copy, Map<String, String> tops,
        Map<EObject, Boolean> originalNodes, String sourceNamespace, String targetNamespace)
    {
        for (EReference reference : copy.eClass().getEAllReferences())
        {
            if (!ordinary(reference))
            {
                continue;
            }
            Object value = copy.eGet(reference, false);
            Iterable<?> targets = value instanceof Iterable<?> ? (Iterable<?>)value : Collections.singletonList(value);
            for (Object target : targets)
            {
                if (!(target instanceof EObject))
                {
                    continue;
                }
                boolean stale = originalNodes.containsKey(target);
                URI uri = EcoreUtil.getURI((EObject)target);
                if (!stale && uri != null && BmUriUtil.isBmUri(uri))
                {
                    String namespace = BmUriUtil.extractNamespace(uri);
                    String top = BmUriUtil.extractTopObjectFqn(uri);
                    String setTop = top == null ? null : setTopOf(top, tops);
                    stale = sourceNamespace.equals(namespace)
                        || (targetNamespace.equals(namespace) && setTop != null && !tops.get(setTop).equals(setTop));
                }
                if (stale)
                {
                    throw new IllegalStateException("Reference '" + reference.getName() + "' of the clone of "
                        + member.sourceTop() + " at '" + key + "' still targets an original object or an old name. "
                        + "Inspect the clones before retrying.");
                }
            }
        }
    }

    /** The source top FQNs of the members: the set that {@code missingReferences} and {@code captureInto} take. */
    public static Set<String> sourceTops(List<Member> members)
    {
        return Set.copyOf(tops(members).keySet());
    }
}
