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
        final Map<String, EObject> sourceRoots = new LinkedHashMap<>();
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
            URI uri = EcoreUtil.getURI(target);
            boolean addressed = uri != null && BmUriUtil.isBmUri(uri)
                && sourceNamespace.equals(BmUriUtil.extractNamespace(uri));
            String top = addressed ? BmUriUtil.extractTopObjectFqn(uri) : null;
            String setTop = top == null ? null : setTopOf(top, tops);
            String path = setTop == null || BmUriUtil.isTopObjectUri(uri) ? null
                : BmUriUtil.extractContainmentPath(uri);
            EObject node = target;
            if (target.eIsProxy())
            {
                try
                {
                    node = setTop == null ? null : resolve.apply(address(sourceNamespace, top, path));
                }
                catch (RuntimeException e)
                {
                    throw new IllegalStateException(missing(top + (path == null ? "" : "#" + path), reference)
                        .getMessage(), e);
                }
            }
            if (setTop != null && (node == null || node.eIsProxy()))
            {
                throw missing(top + (path == null ? "" : "#" + path), reference);
            }
            EObject counterpart = node == null ? null : sourceToClone.get(node);
            List<Step> steps = node == null || counterpart != null ? List.of() : steps(node);
            int anchor = anchor(steps);
            if (counterpart == null && anchor >= 0)
            {
                counterpart = walk(steps, anchor);
            }
            if (counterpart == null && setTop == null)
            {
                if (anchor < 0)
                {
                    return null;
                }
                throw missing(describe(steps), reference);
            }
            if (counterpart == null)
            {
                // What EDT builds for an object itself (the types it produces, standard attributes and tabular
                // sections, characteristics) may not exist in the clone before the transaction ends. EDT addresses
                // such an element by its path under the top object, and so does a reference it copies to another
                // project; the path of the clone differs only in the names the prefix swap changed.
                String newTop = tops.get(setTop) + renamedTail(top.substring(setTop.length()), rename);
                URI address = address(targetNamespace, newTop, path == null ? null : renamedPath(top, path, steps));
                counterpart = resolve.apply(address);
                if (counterpart == null && path != null && anchor >= 0
                    && steps.stream().anyMatch(step -> step.feature().isDerived() || step.feature().isTransient()))
                {
                    counterpart = proxy(node.eClass(), address);
                }
            }
            if (counterpart == null || !reference.getEReferenceType().isInstance(counterpart))
            {
                throw missing(top + (path == null ? "" : "#" + path), reference);
            }
            return counterpart;
        }

        private static IllegalStateException missing(String what, EReference reference)
        {
            return new IllegalStateException("The clone of '" + what + "' that '" + reference.getName()
                + "' must point to does not exist. Inspect the clones with get_metadata_objects and do not repeat "
                + "confirm.");
        }

        /** The containment steps from the root of {@code node} down to it; empty when one of them has no feature. */
        private static List<Step> steps(EObject node)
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
        private int anchor(List<Step> steps)
        {
            for (int i = steps.size() - 1; i >= 0; i--)
            {
                if (sourceToClone.containsKey(steps.get(i).node().eContainer()))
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
        private EObject walk(List<Step> steps, int first)
        {
            EObject current = sourceToClone.get(steps.get(first).node().eContainer());
            for (int i = first; i < steps.size() && current != null; i++)
            {
                Step step = steps.get(i);
                EStructuralFeature feature = current.eClass().getEStructuralFeature(step.feature().getName());
                if (!(feature instanceof EReference) || feature.isDerived())
                {
                    return null;
                }
                Object held = current.eGet(feature);
                current = held instanceof List<?> list ? item(list, step) : held instanceof EObject one ? one : null;
                if (current != null && (current.eIsProxy() || current.eClass() != step.node().eClass()))
                {
                    return null;
                }
            }
            return current;
        }

        /** Match list entries by EDT's collection identity, never by an unchecked position. */
        private EObject item(List<?> list, Step step)
        {
            EStructuralFeature id = MetadataCloneIdentity.feature(step.feature());
            String planned = id == null ? null : plannedIdentity(step.feature(), step.node(),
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

        /** The name of the corresponding clone node, or the planned name of a not-yet-derived node. */
        private String plannedName(EObject original)
        {
            EObject copy = sourceToClone.get(original);
            if (copy != null)
            {
                return name(copy);
            }
            String name = name(original);
            return name == null ? null : original instanceof MdObject ? rename.name(name) : rename.text(name);
        }

        /**
         * Rebuild every keyed segment using the model's identity feature. EDT's ContainmentUtil uses the
         * CollectionItemId annotation, otherwise Map.Entry.key or name. In the mcore/md/form models the other
         * identities are fieldId (kind + ':' + name), HelpPage.lang and FormAttributeAdditionalColumns.tablePath.
         * Map keys are excluded from copying text changes; lang/tablePath are ordinary copied strings.
         */
        private String renamedPath(String top, String path, List<Step> steps)
        {
            String[] segments = path.substring(path.startsWith("/") ? 1 : 0).split("/", -1);
            boolean known = steps.size() == segments.length;
            for (int i = 0; i < segments.length && known; i++)
            {
                String feature = segments[i].split(":", 2)[0];
                known = feature.equals(steps.get(i).feature().getName());
            }
            EObject root = sourceRoots.get(top);
            if (root == null && !known)
            {
                root = resolve.apply(address(sourceNamespace, top, null));
            }
            EClass type = known ? steps.get(0).feature().getEContainingClass() : root == null ? null : root.eClass();
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < segments.length; i++)
            {
                int colon = segments[i].indexOf(':');
                String feature = colon < 0 ? segments[i] : segments[i].substring(0, colon);
                String item = colon < 0 ? null : BmUriUtil.decodeCollectionItemId(segments[i].substring(colon + 1));
                if ("@findByNameInSubtree".equals(feature) && i == segments.length - 1 && item != null)
                {
                    result.append('/').append(feature).append(':')
                        .append(BmUriUtil.encodeCollectionItemId(rename.name(item)));
                    continue;
                }
                EStructuralFeature structural = known ? steps.get(i).feature()
                    : type == null ? null : type.getEStructuralFeature(feature);
                if (!(structural instanceof EReference reference))
                {
                    throw new IllegalStateException("Cannot rebuild clone address '" + top + "#" + path
                        + "': unknown containment feature '" + feature + "'. Inspect the source before retrying.");
                }
                result.append('/').append(feature);
                if (item != null)
                {
                    String renamed = plannedIdentity(reference, known ? steps.get(i).node() : null, item);
                    result.append(':').append(BmUriUtil.encodeCollectionItemId(renamed));
                }
                type = reference.getEReferenceType();
            }
            return result.toString();
        }

        private String plannedIdentity(EReference collection, EObject original, String oldId)
        {
            EStructuralFeature id = MetadataCloneIdentity.feature(collection);
            if (id == null)
            {
                throw new IllegalStateException("Cannot rebuild clone address for collection '"
                    + collection.getName() + "': EDT defines no identity. Inspect the source.");
            }
            EObject copy = original == null ? null : sourceToClone.get(original);
            if (copy != null)
            {
                return String.valueOf(copy.eGet(id));
            }
            if (id == com._1c.g5.v8.dt.mcore.McorePackage.Literals.FIELD__FIELD_ID)
            {
                int colon = oldId.indexOf(':');
                String prefix = colon < 0 ? "" : oldId.substring(0, colon + 1);
                String fieldName = original == null ? null : plannedName(original);
                return prefix + (fieldName == null ? rename.name(oldId.substring(colon + 1)) : fieldName);
            }
            return MetadataCloneIdentity.renamed(id, oldId, rename);
        }

        private static String describe(List<Step> steps)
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

    /** One containment step to a node of a source object: the feature, the place in a list or -1, the node. */
    private record Step(EReference feature, int index, EObject node)
    {
    }

    private static String name(EObject object)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature("name");
        Object value = feature instanceof EAttribute && !feature.isMany() ? object.eGet(feature) : null;
        return value instanceof String text ? text : null;
    }

    private static EObject proxy(EClass type, URI uri)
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
            if (attribute.isDerived() || attribute.isTransient()
                || !(attribute == MdClassPackage.Literals.MD_OBJECT__NAME || NativeMetadataClone.renamesStrings(attribute))
                || !original.eClass().getEAllAttributes().contains(attribute))
            {
                continue;
            }
            Object before = original.eGet(attribute);
            Object after = copy.eGet(attribute);
            Object expected;
            if (before instanceof String text)
            {
                expected = attribute == MdClassPackage.Literals.MD_OBJECT__NAME ? rename.name(text) : rename.text(text);
            }
            else if (before instanceof List<?> values && values.stream().allMatch(String.class::isInstance))
            {
                // AbstractDataPath identities are composed from a many-valued string feature (segments).
                expected = values.stream().map(value -> rename.text((String)value)).toList();
            }
            else
            {
                continue;
            }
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
