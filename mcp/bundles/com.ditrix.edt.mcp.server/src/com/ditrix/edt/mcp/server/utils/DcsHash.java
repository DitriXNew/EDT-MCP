/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsHashTokens.token;
import static com.ditrix.edt.mcp.server.utils.DcsHashTokens.canonicalValue;
import static com.ditrix.edt.mcp.server.utils.DcsHashTokens.sha256;
import static com.ditrix.edt.mcp.server.utils.DcsHashTokens.toHex;
import static com.ditrix.edt.mcp.server.utils.DcsHashTokens.appendAttributeValue;
import static com.ditrix.edt.mcp.server.utils.DcsHashTokens.referenceIdentity;

import java.security.MessageDigest;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.form.model.FormPackage;

/**
 * Computes a compact structural fingerprint for a resolved DCS or dynamic-list root.
 *
 * <p>The fingerprint is deliberately a within-session stale-address guard, not a serialized format
 * or a promise of stability across EDT/model versions. It records containment order, each node's
 * EClass and every explicitly set attribute. A non-containment reference whose target the DCS tool
 * authors is fingerprinted by content; pointers to objects outside the tool's ownership boundary
 * are fingerprinted by identity. A caller must compute it while the root is still inside the same
 * BM transaction boundary used to read it.</p>
 */
public final class DcsHash
{
    private static final int SHORT_HEX_LENGTH = 20;

    /**
     * The explicit authoring-ownership boundary for non-containment references. Entries here are
     * owned subtrees that the tool mutates/replaces, so their complete content participates in the
     * hash. Every other non-containment target is an external pointer and contributes identity only.
     */
    private static final Set<EReference> CONTENT_HASHED_REFERENCES = Set.of(
        FormPackage.Literals.DYNAMIC_LIST_EXT_INFO__LIST_SETTINGS);

    private DcsHash()
    {
        // utility class
    }

    /**
     * Fingerprints {@code root}. A missing external resource has its own stable value, distinct from
     * every materialized EObject tree.
     *
     * @param root resolved schema or dynamic-list ext-info, possibly {@code null}
     * @return a short lowercase SHA-256 prefix suitable for {@code expectedHash}
     */
    public static String compute(EObject root)
    {
        MessageDigest digest = sha256();
        if (root == null)
        {
            token(digest, "missing-root"); //$NON-NLS-1$
        }
        else
        {
            visit(digest, root, "root", 0); //$NON-NLS-1$
        }
        String hex = toHex(digest.digest());
        return hex.substring(0, SHORT_HEX_LENGTH);
    }

    private static void visit(MessageDigest digest, EObject object, String containmentFeature,
        int containmentIndex)
    {
        token(digest, "node"); //$NON-NLS-1$
        token(digest, containmentFeature);
        token(digest, Integer.toString(containmentIndex));
        token(digest, object.eClass().getName());

        for (EAttribute attribute : object.eClass().getEAllAttributes())
        {
            if (!object.eIsSet(attribute))
            {
                continue;
            }
            token(digest, "attribute"); //$NON-NLS-1$
            token(digest, attribute.getName());
            appendAttributeValue(digest, object.eGet(attribute));
        }
        appendReferences(digest, object);
        appendChildren(digest, object);
    }

    private static void appendReferences(MessageDigest digest, EObject object)
    {
        // Non-containment references follow the authoring boundary declared above. Owned targets
        // contribute their complete raw model content; external targets contribute identity only.
        // Neither path resolves a localized presentation, so the hash never depends on language.
        for (EReference reference : object.eClass().getEAllReferences())
        {
            // The transient skip stays for every OTHER reference: a transient feature is not
            // persisted and may be derived or session-scoped, so folding those into the
            // fingerprint would make it drift on an unchanged model. listSettings is transient
            // AND authored, and it is admitted by the ownership set above - not by relaxing the
            // rule for everything.
            boolean authored = CONTENT_HASHED_REFERENCES.contains(reference);
            if (reference.isContainment() || reference.isDerived() || !object.eIsSet(reference)
                || reference.isTransient() && !authored)
            {
                continue;
            }
            token(digest, "reference"); //$NON-NLS-1$
            token(digest, reference.getName());
            Object value = object.eGet(reference);
            if (authored)
            {
                appendReferenceContent(digest, reference, value);
            }
            else
            {
                appendReferenceIds(digest, value);
            }
        }
    }

    private static void appendReferenceIds(MessageDigest digest, Object value)
    {
        if (value instanceof List<?>)
        {
            List<?> targets = (List<?>)value;
            token(digest, "list-size"); //$NON-NLS-1$
            token(digest, Integer.toString(targets.size()));
            for (int i = 0; i < targets.size(); i++)
            {
                token(digest, Integer.toString(i));
                token(digest, referenceIdentity(targets.get(i)));
            }
        }
        else
        {
            token(digest, referenceIdentity(value));
        }
    }

    private static void appendChildren(MessageDigest digest, EObject object)
    {
        for (EReference reference : object.eClass().getEAllContainments())
        {
            if (!object.eIsSet(reference))
            {
                continue;
            }
            Object value = object.eGet(reference);
            if (reference.isMany())
            {
                visitList(digest, reference, value);
            }
            else if (value instanceof EObject)
            {
                visit(digest, (EObject)value, reference.getName(), 0);
            }
        }
    }

    private static void visitList(MessageDigest digest, EReference reference, Object value)
    {
        if (value instanceof List<?>)
        {
            List<?> children = (List<?>)value;
            for (int i = 0; i < children.size(); i++)
            {
                Object child = children.get(i);
                if (child instanceof EObject)
                {
                    visit(digest, (EObject)child, reference.getName(), i);
                }
            }
        }
    }

    private static void appendReferenceContent(MessageDigest digest, EReference reference,
        Object value)
    {
        token(digest, "content"); //$NON-NLS-1$
        if (value instanceof List<?>)
        {
            List<?> targets = (List<?>)value;
            token(digest, "list-size"); //$NON-NLS-1$
            token(digest, Integer.toString(targets.size()));
            for (int i = 0; i < targets.size(); i++)
            {
                Object target = targets.get(i);
                if (target instanceof EObject)
                {
                    visit(digest, (EObject)target, reference.getName(), i);
                }
                else
                {
                    token(digest, Integer.toString(i));
                    token(digest, canonicalValue(target));
                }
            }
        }
        else if (value instanceof EObject)
        {
            visit(digest, (EObject)value, reference.getName(), 0);
        }
        else
        {
            token(digest, canonicalValue(value));
        }
    }
}
