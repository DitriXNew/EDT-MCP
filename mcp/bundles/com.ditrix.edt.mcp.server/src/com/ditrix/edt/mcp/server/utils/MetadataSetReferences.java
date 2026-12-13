/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * MetadataSetLinks between the clones of a set that is copied together. EDT copies the objects one after another and leaves a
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
        MetadataSetLinks links = new MetadataSetLinks(members, sourceNamespace, targetNamespace, rename, resolve);
        int changed = 0;
        for (Pair pair : links.pairs)
        {
            for (EReference reference : pair.copy().eClass().getEAllReferences())
            {
                if (ordinary(reference) && reference.isChangeable())
                {
                    changed += retarget(links, pair, reference);
                }
            }
        }
        return changed;
    }

    private static int retarget(MetadataSetLinks links, Pair pair, EReference reference)
    {
        Object before = pair.original().eGet(reference, false);
        Object after = pair.copy().eGet(reference, false);
        if (after instanceof List<?>)
        {
            List<?> originals = sameSize(pair, reference, before, after);
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>)after;
            return retargetList(links, reference, originals, list);
        }
        EObject want = links.counterpart(before, reference);
        if (want != null && !same(after, want))
        {
            pair.copy().eSet(reference, want);
            return 1;
        }
        return 0;
    }

    private static int retargetList(MetadataSetLinks links, EReference reference, List<?> originals, List<Object> list)
    {
        int changed = 0;
        for (int i = 0; i < list.size(); i++)
        {
            EObject want = links.counterpart(originals.get(i), reference);
            if (want != null && !same(list.get(i), want))
            {
                list.set(i, want);
                changed++;
            }
        }
        return changed;
    }

    private static List<?> sameSize(Pair pair, EReference reference, Object before, Object after)
    {
        List<?> originals = before instanceof List<?> list ? list : List.of();
        if (originals.size() != ((List<?>)after).size())
        {
            throw new IllegalStateException("Native copy of " + pair.member().sourceTop() + " holds "
                + ((List<?>)after).size() + " values in '" + reference.getName() + "' at '" + pair.key()
                + "' where the source holds " + originals.size() + ". Inspect the clone before retrying.");
        }
        return originals;
    }

    /** A node of a source object and its node in the clone. */
    record Pair(Member member, String key, EObject original, EObject copy)
    {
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
        MetadataSetLinks links = new MetadataSetLinks(members, sourceNamespace, targetNamespace, rename, resolve);
        for (Pair pair : links.pairs)
        {
            MetadataSetStrings.checkStrings(pair.member(), pair.key(), pair.original(), pair.copy(), rename);
            checkReferences(links, pair);
        }
    }

    private static boolean ordinary(EReference reference)
    {
        return !(reference.isContainment() || reference.isContainer() || reference.isDerived()
            || reference.isTransient() || MetadataClonePlan.external(reference));
    }

    private static void checkReferences(MetadataSetLinks links, Pair pair)
    {
        for (EReference reference : pair.copy().eClass().getEAllReferences())
        {
            if (!ordinary(reference))
            {
                continue;
            }
            Object before = pair.original().eGet(reference, false);
            Object after = pair.copy().eGet(reference, false);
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
            checkTargets(links, pair, reference, originals, targets);
        }
    }

    private static void checkTargets(MetadataSetLinks links, Pair pair, EReference reference, List<?> originals, List<?> targets)
    {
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
                stale = target instanceof EObject node && MetadataSetSource.staleOutsideSet(links, node);
            }
            if (stale)
            {
                throw new IllegalStateException("Reference '" + reference.getName() + "' of the clone of "
                    + pair.member().sourceTop() + " at '" + pair.key() + "' still targets an original object or an "
                    + "old name. Inspect the clones before retrying.");
            }
        }
    }

    /** The source top FQNs of the members: the set that {@code missingReferences} and {@code captureInto} take. */
    public static Set<String> sourceTops(List<Member> members)
    {
        return Set.copyOf(MetadataSetSource.tops(members).keySet());
    }
}
