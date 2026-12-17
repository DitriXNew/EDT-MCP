/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;

/** Identifies common and platform pictures using their original resource URI. */
final class MetadataPictureRead
{
    private MetadataPictureRead()
    {
    }

    /** Renders a stored PictureRef back to the same symbolic form accepted on the wire. */
    static String renderPicture(Object value)
    {
        if (!(value instanceof EObject))
        {
            return null;
        }
        EObject pictureRef = (EObject)value;
        EStructuralFeature pictureFeature = pictureRef.eClass().getEStructuralFeature("picture"); //$NON-NLS-1$
        if (pictureFeature == null)
        {
            return null;
        }
        // Prefix and name require different views of the same reference. Preserve the raw proxy URI
        // before resolving it; only the resolved object may be asked for its actual name below.
        Object raw = pictureRef.eGet(pictureFeature, false);
        if (!(raw instanceof EObject))
        {
            return null;
        }
        EObject rawPicture = (EObject)raw;
        URI proxyUri = null;
        URI definingUri = null;
        if (rawPicture.eIsProxy() && rawPicture instanceof InternalEObject)
        {
            proxyUri = ((InternalEObject)rawPicture).eProxyURI();
            definingUri = proxyUri;
        }
        else if (rawPicture.eResource() != null)
        {
            definingUri = rawPicture.eResource().getURI();
        }

        // A reloaded form may expose an unresolved CommonPicture proxy whose attributes are unset,
        // so resolve before reading either picture name. The scoped reload e2e covers this path, but
        // synthetic ResourceSet unit fixtures did not reproduce its proxy resolution faithfully.
        Object resolvedValue = MetadataPropertyRead.resolvingGet(pictureRef, pictureFeature);
        EObject resolvedPicture = resolvedValue instanceof EObject
            ? (EObject)resolvedValue : rawPicture;
        return pictureLabel(resolvedPicture, proxyUri, definingUri);
    }

    private static String pictureLabel(EObject resolvedPicture, URI proxyUri, URI definingUri)
    {
        if (resolvedPicture.eClass() == null
            || !McorePackage.Literals.PICTURE.isSuperTypeOf(resolvedPicture.eClass()))
        {
            return null;
        }
        if (resolvedPicture instanceof CommonPicture)
        {
            String fqn = PictureValueBuilder.commonPictureFqn((CommonPicture)resolvedPicture);
            if (fqn != null)
            {
                return fqn;
            }
            return unresolvedCommonPictureValue(proxyUri);
        }
        return platformLabel(resolvedPicture, definingUri, proxyUri);
    }

    private static String platformLabel(EObject resolvedPicture, URI definingUri, URI proxyUri)
    {

        // StdPicturesLoader registers extended pictures under StdExtPicture.*, while EDT's own
        // SymbolicNameService and FormQualifiedNameProvider currently return StdPicture.* for every
        // platform picture. Use the defining resource URI so the emitted value remains resolvable.
        // Do not use EcoreUtil.getURI here: it throws for a detached, non-proxy EObject and the
        // caller's broad render guard would silently turn that into an empty Current value.
        String prefix = definingUri != null
            && definingUri.toString().contains("/Pictures/StdExt/") //$NON-NLS-1$
            ? PictureValueBuilder.EXTENDED_PREFIX : PictureValueBuilder.STANDARD_PREFIX;

        String name = resolvedPicture.eIsProxy() ? null : pictureName(resolvedPicture);
        if (name == null)
        {
            // StdPicturesLoader creates proxy URIs with uri.appendFragment("/" + name), so this
            // fragment is the authoritative name when resolution is unavailable.
            name = platformPictureNameFromProxyUri(proxyUri);
        }
        if (name == null)
        {
            return null;
        }
        return prefix + name;
    }

    private static String pictureName(EObject picture)
    {
        EStructuralFeature nameFeature = picture.eClass() == null ? null
            : picture.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        Object name = nameFeature == null ? null : MetadataPropertyRead.resolvingGet(picture, nameFeature);
        return name == null || name.toString().isEmpty() ? null : name.toString();
    }

    /**
     * Renders a CommonPicture proxy that could not be resolved without silently blanking Current.
     * A BM proxy carries the target top-object FQN, so prefer that feedable value; otherwise expose
     * the unresolved URI explicitly instead of pretending the property is unset.
     */
    private static String unresolvedCommonPictureValue(URI proxyUri)
    {
        String fqn = PictureValueBuilder.commonPictureFqn(proxyUri);
        if (fqn != null)
        {
            return fqn;
        }
        return proxyUri == null ? "Unresolved CommonPicture reference" //$NON-NLS-1$
            : "Unresolved CommonPicture reference: " + proxyUri; //$NON-NLS-1$
    }

    private static String platformPictureNameFromProxyUri(URI proxyUri)
    {
        if (proxyUri == null)
        {
            return null;
        }
        String fragment = proxyUri.fragment();
        if (fragment == null)
        {
            return null;
        }
        String name = fragment.startsWith("/") ? fragment.substring(1) : fragment; //$NON-NLS-1$
        return name.isEmpty() ? null : name;
    }
}
