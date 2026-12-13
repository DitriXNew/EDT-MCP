/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

import com.ditrix.edt.mcp.server.tools.resync.DanglingReferences.DanglingResult;

/** Finds dangling metadata references in one open transaction. */
final class DanglingScan
{
    private DanglingScan()
    {
    }

    /**
     * Scans every many-valued {@link com._1c.g5.v8.dt.metadata.mdclass.MdObject} reference of the Configuration for
     * unresolved-proxy (dangling) elements, records them in {@code result}, and -
     * when {@code remove} is {@code true} - removes them from their {@link EList}.
     * <p>
     * Runs inside the supplied BM transaction so {@link #isDanglingReference} can
     * confirm a BM proxy's target is truly absent via
     * {@link IBmTransaction#getTopObjectByFqn(String)}.
     *
     * @return whether any dangling entry was removed INSIDE the transaction. The
     *         caller ({@link DanglingReferences#runRemovalWriteTask}) turns this into the
     *         {@code removedFromModel} claim only after the transaction commits.
     */
    static boolean scanAndRemove(Configuration cfg, IBmTransaction tx, boolean remove,
        DanglingResult result)
    {
        boolean removedAny = false;
        for (EReference ref : cfg.eClass().getEAllReferences())
        {
            if (!isCandidateReference(ref))
            {
                continue;
            }
            // Read WITHOUT resolving proxies: a dangling target must stay a proxy so
            // eIsProxy() can detect it; resolving a valid ref returns the real object.
            Object value = cfg.eGet(ref, false);
            if (!(value instanceof EList<?> list))
            {
                continue;
            }
            List<EObject> dangling = collectDangling(list, ref, tx, result);
            if (remove && !dangling.isEmpty())
            {
                list.removeAll(dangling);
                removedAny = true;
            }
        }
        return removedAny;
    }

    /**
     * Decides whether a Configuration reference is a candidate "lost reference at
     * position N" collection the md-reference-integrity check reports, i.e. a
     * many-valued, persisted, changeable {@link com._1c.g5.v8.dt.metadata.mdclass.MdObject} reference. Single-valued,
     * derived/transient/volatile/unmodifiable and non-{@code MdObject} references
     * are never the dangling source and are skipped.
     */
    private static boolean isCandidateReference(EReference ref)
    {
        if (!ref.isMany())
        {
            // Single-valued references are not the "lost reference at position N"
            // collections the md-reference-intergrity check reports; skip them.
            return false;
        }
        if (ref.isDerived() || ref.isTransient() || ref.isVolatile() || !ref.isChangeable())
        {
            // Derived/computed collections are not the persisted Configuration.mdo
            // registrations and may be unmodifiable - never the dangling source.
            return false;
        }
        return isMdObjectReference(ref);
    }

    /**
     * Scans a single many-valued reference's {@code list} for dangling proxies,
     * recording each into {@code result} (incrementing {@code result.found} and
     * appending a {field, lostFqn, position} detail entry), and returns the dangling
     * elements in encounter order. Positions are taken from a snapshot walk so the
     * reported position matches the original .mdo layout even when the caller later
     * removes earlier entries. Does not mutate {@code list}.
     */
    private static List<EObject> collectDangling(EList<?> list, EReference ref,
        IBmTransaction tx, DanglingResult result)
    {
        // Walk a snapshot of positions so the reported position matches the
        // original .mdo layout even as earlier entries are removed.
        List<EObject> dangling = new ArrayList<>();
        int position = 0;
        for (Object item : list)
        {
            EObject element = (EObject)item;
            if (element != null && isDanglingReference(element, tx))
            {
                result.found++;
                String lostFqn = proxyFqnOf(element);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("field", ref.getName()); //$NON-NLS-1$
                entry.put("lostFqn", lostFqn != null ? lostFqn : "(unknown)"); //$NON-NLS-1$ //$NON-NLS-2$
                entry.put("position", Integer.valueOf(position)); //$NON-NLS-1$
                result.details.add(entry);
                dangling.add(element);
            }
            position++;
        }
        return dangling;
    }

    /**
     * Returns {@code true} when {@code ref} points at metadata objects, i.e. its
     * reference type is a subtype of {@link com._1c.g5.v8.dt.metadata.mdclass.MdObject}. The Configuration also holds
     * non-{@code MdObject} references (e.g. the default-language/object pointers)
     * that are not part of the "lost reference" collections, so they are excluded.
     */
    private static boolean isMdObjectReference(EReference ref)
    {
        return ref.getEReferenceType() != null
            && MdClassPackage.Literals.MD_OBJECT.isSuperTypeOf(ref.getEReferenceType());
    }

    /**
     * Tests whether a Configuration reference element is a dangling (unresolvable)
     * entry, using the same approach the codebase applies to BM references.
     * <p>
     * The element is dangling when it is an EMF proxy that cannot be resolved: it is
     * an {@link InternalEObject} with {@link InternalEObject#eIsProxy()} set, and -
     * when the proxy URI is a BM URI - its target top object is absent from the
     * transaction ({@link IBmTransaction#getTopObjectByFqn(String)} is {@code null}).
     * A non-proxy element (a real, resolvable object) is never dangling, so a valid
     * reference is never removed.
     */
    private static boolean isDanglingReference(EObject element, IBmTransaction tx)
    {
        if (!(element instanceof InternalEObject))
        {
            return false;
        }
        InternalEObject internal = (InternalEObject)element;
        if (!internal.eIsProxy())
        {
            // Resolvable / already-resolved object: a genuine reference, never removed.
            return false;
        }
        URI proxyUri = internal.eProxyURI();
        if (proxyUri == null)
        {
            // A proxy with no URI cannot be resolved at all: dangling by definition.
            return true;
        }
        if (BmUriUtil.isBmUri(proxyUri))
        {
            // BM proxy: confirm the target top object genuinely does not exist before
            // treating it as dangling, so a not-yet-loaded-but-present object is kept.
            String fqn = BmUriUtil.extractTopObjectFqn(proxyUri);
            if (fqn == null || fqn.isEmpty())
            {
                return true;
            }
            return tx.getTopObjectByFqn(fqn) == null;
        }
        // Non-BM proxy on an MdObject reference: try one last resolution against the
        // element's own resource set; only if it stays an unresolved proxy is it
        // dangling. EcoreUtil.resolve returns the proxy unchanged when it cannot be
        // resolved, so an equal-and-still-proxy result means genuinely unresolvable.
        EObject resolved = EcoreUtil.resolve(element, element);
        return resolved == element && ((InternalEObject)resolved).eIsProxy();
    }

    /**
     * Extracts the lost FQN reported by a dangling proxy for the
     * {@code danglingRemoved} report. For a BM proxy URI this is the referenced top
     * object FQN (e.g. {@code "WebService.TestService"}); otherwise the raw proxy
     * URI string, or {@code null} when none is available.
     */
    private static String proxyFqnOf(EObject element)
    {
        if (!(element instanceof InternalEObject))
        {
            return null;
        }
        URI proxyUri = ((InternalEObject)element).eProxyURI();
        if (proxyUri == null)
        {
            return null;
        }
        if (BmUriUtil.isBmUri(proxyUri))
        {
            String fqn = BmUriUtil.extractTopObjectFqn(proxyUri);
            if (fqn != null && !fqn.isEmpty())
            {
                return fqn;
            }
        }
        return proxyUri.toString();
    }
}
