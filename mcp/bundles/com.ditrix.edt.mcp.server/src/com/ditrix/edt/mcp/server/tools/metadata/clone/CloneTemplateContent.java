/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.BmUriUtil;

/**
 * The content of an adopted template copied into another extension's adopted copy of the same base template, the way
 * EDT's adopter fills an adopted content: the target keeps its identity and gets every feature of the source. A
 * reference out of the content that lives in the source project is moved to the same address in the destination; a
 * reference into the shared base configuration, or to a platform value, stays as it is.
 */
final class CloneTemplateContent
{
    private CloneTemplateContent() { }

    /**
     * Replaces everything in {@code target} with a copy of {@code source}.
     *
     * @param outside maps each referenced object outside {@code source}'s tree; it throws when it cannot
     */
    @SuppressWarnings("unchecked")
    static void replace(EObject source, EObject target, UnaryOperator<EObject> outside)
    {
        if (source.eClass() != target.eClass())
        {
            throw new IllegalStateException("The adopted content is a " + target.eClass().getName()
                + ", the source content a " + source.eClass().getName() + ".");
        }
        for (EStructuralFeature feature : source.eClass().getEAllStructuralFeatures())
        {
            if (copied(feature))
            {
                target.eUnset(feature);
            }
        }
        EcoreUtil.Copier copier = new EcoreUtil.Copier(true, true);
        copier.put(source, target);
        for (EStructuralFeature feature : source.eClass().getEAllStructuralFeatures())
        {
            if (!copied(feature) || !source.eIsSet(feature)
                || feature instanceof EReference reference && !reference.isContainment())
            {
                continue;
            }
            Object value = source.eGet(feature);
            if (feature instanceof EReference)
            {
                value = feature.isMany() ? copier.copyAll((Collection<? extends EObject>)value)
                    : copier.copy((EObject)value);
            }
            set(target, feature, value);
        }
        copier.copyReferences();
        Set<EObject> copies = Collections.newSetFromMap(new IdentityHashMap<>());
        copies.addAll(copier.values());
        for (EObject copy : copier.values())
        {
            retarget(copy, copies, outside);
        }
    }

    /**
     * The addresses {@code source} references in {@code sourceNamespace} that {@code resolve} cannot find at the
     * same place in {@code targetNamespace}, as top FQNs or {@code Top#path}.
     */
    static List<String> missing(EObject source, String sourceNamespace, String targetNamespace,
        Function<URI, EObject> resolve)
    {
        Set<EObject> inside = Collections.newSetFromMap(new IdentityHashMap<>());
        inside.add(source);
        source.eAllContents().forEachRemaining(inside::add);
        Set<String> missing = new TreeSet<>();
        for (EObject node : inside)
        {
            addMissing(node, inside, sourceNamespace, targetNamespace, resolve, missing);
        }
        return new ArrayList<>(missing);
    }

    /** Adds the addresses {@code node} references outside {@code inside} that are missing in the target. */
    private static void addMissing(EObject node, Set<EObject> inside, String sourceNamespace, String targetNamespace,
        Function<URI, EObject> resolve, Set<String> missing)
    {
        for (EReference reference : node.eClass().getEAllReferences())
        {
            if (!copiedReference(reference) || !node.eIsSet(reference))
            {
                continue;
            }
            for (Object value : values(node.eGet(reference, false)))
            {
                String address = missingAddress(value, inside, sourceNamespace, targetNamespace, resolve);
                if (address != null)
                {
                    missing.add(address);
                }
            }
        }
    }

    /** The address of a referenced value outside {@code inside} that is missing in the target, or {@code null}. */
    private static String missingAddress(Object value, Set<EObject> inside, String sourceNamespace,
        String targetNamespace, Function<URI, EObject> resolve)
    {
        URI uri = value instanceof EObject object && !inside.contains(object) ? uriOf(object) : null;
        URI moved = uri == null ? null : moved(uri, sourceNamespace, targetNamespace);
        if (moved != null && resolve.apply(moved) == null)
        {
            String top = BmUriUtil.extractTopObjectFqn(uri);
            return BmUriUtil.isTopObjectUri(uri) ? top
                : top + "#" + BmUriUtil.extractContainmentPath(uri);
        }
        return null;
    }

    /**
     * The address {@code uri} has in {@code targetNamespace} when it is a reference into {@code sourceNamespace};
     * {@code null} for any other reference (base configuration, platform values), which stays as it is.
     */
    static URI moved(URI uri, String sourceNamespace, String targetNamespace)
    {
        if (uri == null || !BmUriUtil.isBmUri(uri) || !sourceNamespace.equals(BmUriUtil.extractNamespace(uri)))
        {
            return null;
        }
        String top = BmUriUtil.extractTopObjectFqn(uri);
        return BmUriUtil.isTopObjectUri(uri) ? BmUriUtil.createTopBmObjectUri(targetNamespace, top)
            : BmUriUtil.createContainedBmObjectUri(targetNamespace, top, BmUriUtil.extractContainmentPath(uri));
    }

    static URI uriOf(EObject object)
    {
        return object.eIsProxy() ? ((InternalEObject)object).eProxyURI() : EcoreUtil.getURI(object);
    }

    private static void retarget(EObject copy, Set<EObject> copies, UnaryOperator<EObject> outside)
    {
        for (EReference reference : copy.eClass().getEAllReferences())
        {
            if (!copiedReference(reference) || !copy.eIsSet(reference))
            {
                continue;
            }
            if (reference.isMany())
            {
                retargetMany(copy, reference, copies, outside);
            }
            else
            {
                retargetOne(copy, reference, copies, outside);
            }
        }
    }

    /** Maps each value of a many-valued reference that points outside the copies. */
    private static void retargetMany(EObject copy, EReference reference, Set<EObject> copies,
        UnaryOperator<EObject> outside)
    {
        @SuppressWarnings("unchecked")
        EList<EObject> list = (EList<EObject>)copy.eGet(reference, false);
        for (int index = 0; index < list.size(); index++)
        {
            EObject value = list.get(index);
            if (!copies.contains(value))
            {
                list.set(index, outside.apply(value));
            }
        }
    }

    /** Maps the value of a single-valued reference when it points outside the copies. */
    private static void retargetOne(EObject copy, EReference reference, Set<EObject> copies,
        UnaryOperator<EObject> outside)
    {
        EObject value = (EObject)copy.eGet(reference, false);
        if (value != null && !copies.contains(value))
        {
            copy.eSet(reference, outside.apply(value));
        }
    }

    private static boolean copied(EStructuralFeature feature)
    {
        return feature.isChangeable() && !feature.isDerived()
            && !(feature instanceof EReference reference && reference.isContainer());
    }

    private static boolean copiedReference(EReference reference)
    {
        return copied(reference) && !reference.isContainment() && !reference.isTransient();
    }

    @SuppressWarnings("unchecked")
    private static void set(EObject target, EStructuralFeature feature, Object value)
    {
        if (feature.isMany())
        {
            ((EList<Object>)target.eGet(feature)).addAll((Collection<Object>)value);
        }
        else
        {
            target.eSet(feature, value);
        }
    }

    private static Iterable<?> values(Object value)
    {
        return value instanceof Iterable<?> iterable ? iterable : Collections.singletonList(value);
    }
}
