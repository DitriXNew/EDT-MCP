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
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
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
     * Points every reference of the clones whose SOURCE reference targets an object of the set to the clone of
     * that object. The decision is made on the corresponding reference of the original, never on the address the
     * clone holds: EDT already redirects some references of a clone (the types it produces) to the clone itself, and
     * such an address can be the source name of another member of the set.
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
        Links links = new Links(members, sourceNamespace, targetNamespace, rename, resolve);
        int changed = 0;
        for (Pair pair : links.pairs)
        {
            for (EReference reference : pair.copy.eClass().getEAllReferences())
            {
                if (!ordinary(reference) || !reference.isChangeable())
                {
                    continue;
                }
                Object before = pair.original.eGet(reference, false);
                Object after = pair.copy.eGet(reference, false);
                if (after instanceof List<?>)
                {
                    List<?> originals = sameSize(pair, reference, before, after);
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>)after;
                    for (int i = 0; i < list.size(); i++)
                    {
                        EObject want = links.counterpart(originals.get(i), reference);
                        if (want != null && !same(list.get(i), want))
                        {
                            list.set(i, want);
                            changed++;
                        }
                    }
                }
                else
                {
                    EObject want = links.counterpart(before, reference);
                    if (want != null && !same(after, want))
                    {
                        pair.copy.eSet(reference, want);
                        changed++;
                    }
                }
            }
        }
        return changed;
    }

    private static List<?> sameSize(Pair pair, EReference reference, Object before, Object after)
    {
        List<?> originals = before instanceof List<?> list ? list : List.of();
        if (originals.size() != ((List<?>)after).size())
        {
            throw new IllegalStateException("Native copy of " + pair.member.sourceTop() + " holds "
                + ((List<?>)after).size() + " values in '" + reference.getName() + "' at '" + pair.key
                + "' where the source holds " + originals.size() + ". Inspect the clone before retrying.");
        }
        return originals;
    }

    /** A node of a source object and its node in the clone. */
    private record Pair(Member member, String key, EObject original, EObject copy)
    {
    }

    /** The correspondence between the objects of the set and their clones, and the address rules that extend it. */
    private static final class Links
    {
        final Map<String, String> tops;
        final Map<String, Member> byTop = new LinkedHashMap<>();
        final Map<EObject, EObject> sourceToClone = new IdentityHashMap<>();
        final List<Pair> pairs = new ArrayList<>();
        final Map<EObject, Boolean> originalNodes = new IdentityHashMap<>();
        final String sourceNamespace;
        final String targetNamespace;
        final PrefixRename rename;
        final Function<URI, EObject> resolve;

        Links(List<Member> members, String sourceNamespace, String targetNamespace, PrefixRename rename,
            Function<URI, EObject> resolve)
        {
            this.tops = tops(members);
            this.sourceNamespace = sourceNamespace;
            this.targetNamespace = targetNamespace;
            this.rename = rename;
            this.resolve = resolve;
            for (Member member : members)
            {
                byTop.put(member.sourceTop(), member);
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
        }

        /**
         * The clone object that a SOURCE reference value must become, or {@code null} when it targets nothing of
         * the set.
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
            URI uri = EcoreUtil.getURI(target);
            if (uri == null || !BmUriUtil.isBmUri(uri) || !sourceNamespace.equals(BmUriUtil.extractNamespace(uri)))
            {
                return null;
            }
            String top = BmUriUtil.extractTopObjectFqn(uri);
            String setTop = top == null ? null : setTopOf(top, tops);
            if (setTop == null)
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
            if (counterpart == null && top.equals(setTop) && path != null
                && derivedPath(byTop.get(setTop).copy(), path))
            {
                // An element EDT derives from the object (standard attributes, standard tabular sections,
                // characteristics, the fields of produced types) exists in the clone only after the transaction
                // computes it. Its address is the source address with the new top name, as EDT leaves its own.
                counterpart = derivedProxy(target.eClass(), address(targetNamespace, tops.get(setTop), path));
            }
            if (counterpart == null || !reference.getEReferenceType().isInstance(counterpart))
            {
                throw new IllegalStateException("The clone of '" + top + (path == null ? "" : "#" + path)
                    + "' that '" + reference.getName() + "' must point to does not exist. Inspect the clones with "
                    + "get_metadata_objects and do not repeat confirm.");
            }
            return counterpart;
        }
    }

    /** Whether the first step of {@code path} is a derived or transient feature of the clone's class. */
    private static boolean derivedPath(EObject copyTop, String path)
    {
        String step = path.startsWith("/") ? path.substring(1) : path;
        int end = step.length();
        for (int i = 0; i < step.length(); i++)
        {
            char c = step.charAt(i);
            if (c == ':' || c == '/' || c == '.')
            {
                end = i;
                break;
            }
        }
        EStructuralFeature feature = copyTop.eClass().getEStructuralFeature(step.substring(0, end));
        return feature != null && (feature.isDerived() || feature.isTransient());
    }

    private static EObject derivedProxy(EClass type, URI uri)
    {
        EObject proxy = EcoreUtil.create(type);
        ((InternalEObject)proxy).eSetProxyURI(uri);
        return proxy;
    }

    /** The same object, or two addresses of one object (a derived element is a proxy until it is computed). */
    private static boolean same(Object current, EObject want)
    {
        if (current == want)
        {
            return true;
        }
        if (!(current instanceof EObject node) || !(node.eIsProxy() || want.eIsProxy()))
        {
            return false;
        }
        URI left = EcoreUtil.getURI(node);
        URI right = EcoreUtil.getURI(want);
        return left != null && right != null && left.equals(right);
    }

    /**
     * The postconditions of {@link #retarget}: a reference of a clone whose source reference targets the set points
     * to the clone of that target, no other reference of a clone stays on an original node or in the source
     * namespace, and every name and string of a clone is what the rename makes of the original.
     *
     * @throws IllegalStateException with the first violation found
     */
    public static void validateSet(List<Member> members, String sourceNamespace, String targetNamespace,
        PrefixRename rename, Function<URI, EObject> resolve)
    {
        Links links = new Links(members, sourceNamespace, targetNamespace, rename, resolve);
        for (Pair pair : links.pairs)
        {
            checkStrings(pair.member, pair.key, pair.original, pair.copy, rename);
            checkReferences(links, pair);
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

    private static void checkReferences(Links links, Pair pair)
    {
        for (EReference reference : pair.copy.eClass().getEAllReferences())
        {
            if (!ordinary(reference))
            {
                continue;
            }
            Object before = pair.original.eGet(reference, false);
            Object after = pair.copy.eGet(reference, false);
            List<?> originals;
            List<?> targets;
            if (after instanceof List<?> list)
            {
                originals = sameSize(pair, reference, before, after);
                targets = list;
            }
            else
            {
                originals = Collections.singletonList(before);
                targets = Collections.singletonList(after);
            }
            for (int i = 0; i < targets.size(); i++)
            {
                Object target = targets.get(i);
                EObject want = links.counterpart(originals.get(i), reference);
                boolean stale;
                if (want != null)
                {
                    stale = !same(target, want);
                }
                else
                {
                    stale = target instanceof EObject node && staleOutsideSet(links, node);
                }
                if (stale)
                {
                    throw new IllegalStateException("Reference '" + reference.getName() + "' of the clone of "
                        + pair.member.sourceTop() + " at '" + pair.key + "' still targets an original object or an "
                        + "old name. Inspect the clones before retrying.");
                }
            }
        }
    }

    /** A clone reference to something outside the set must not be an original node or an address in the source. */
    private static boolean staleOutsideSet(Links links, EObject node)
    {
        if (links.originalNodes.containsKey(node))
        {
            return true;
        }
        URI uri = EcoreUtil.getURI(node);
        return uri != null && BmUriUtil.isBmUri(uri) && links.sourceNamespace.equals(BmUriUtil.extractNamespace(uri));
    }

    /** The source top FQNs of the members: the set that {@code missingReferences} and {@code captureInto} take. */
    public static Set<String> sourceTops(List<Member> members)
    {
        return Set.copyOf(tops(members).keySet());
    }
}
