/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.mcore.StyleColor;
import com._1c.g5.v8.dt.mcore.StyleFont;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.StyleItem;

/** Renders attached and unresolved color and font references without resolving proxies. */
final class AppearanceReferenceNames
{
    private AppearanceReferenceNames()
    {
    }

    /**
     * The {@code <Source>.<Name>} of a colour / font reference. An unresolved proxy is named from its
     * URI before anything resolves it: a platform proxy carries the registered name as its fragment,
     * a configuration one the {@code StyleItem.<Name>} / {@code PaletteColor.<Name>} top object.
     *
     * @return the name, an explicit "Unresolved reference" text for an unnamed proxy, or {@code null}
     *     when the reference holds no target at all
     */
    static String referenceName(EObject owner, EReference feature)
    {
        Object raw = owner.eGet(feature, false);
        if (!(raw instanceof EObject))
        {
            return null;
        }
        EObject target = (EObject)raw;
        if (target.eIsProxy() && target instanceof InternalEObject)
        {
            URI uri = ((InternalEObject)target).eProxyURI();
            String fromUri = nameFromProxyUri(uri);
            if (fromUri != null)
            {
                return fromUri;
            }
            return "Unresolved reference" + (uri == null ? "" : ": " + uri); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return containedName(target);
    }

    private static String containedName(EObject target)
    {
        EObject container = target.eContainer();
        if (container instanceof MdObject)
        {
            String prefix = container instanceof StyleItem ? AppearanceValueBuilder.STYLE : AppearanceValueBuilder.PALETTE;
            return prefix + "." + ((MdObject)container).getName(); //$NON-NLS-1$
        }
        if (target instanceof NamedElement && ((NamedElement)target).getName() != null)
        {
            String name = ((NamedElement)target).getName();
            // A platform item is registered under its prefixed name already; a detached appearance
            // item of a configuration item carries the bare one.
            if (isQualified(name))
            {
                return name;
            }
            return (target instanceof StyleColor || target instanceof StyleFont ? AppearanceValueBuilder.STYLE : AppearanceValueBuilder.PALETTE)
                + "." + name; //$NON-NLS-1$
        }
        return target.eClass().getName();
    }

    private static String nameFromProxyUri(URI uri)
    {
        if (uri == null)
        {
            return null;
        }
        if (BmUriUtil.isBmUri(uri))
        {
            String fqn = BmUriUtil.extractTopObjectFqn(uri);
            if (fqn != null && fqn.startsWith("StyleItem.")) //$NON-NLS-1$
            {
                return AppearanceValueBuilder.STYLE + fqn.substring("StyleItem".length()); //$NON-NLS-1$
            }
            if (fqn != null && fqn.startsWith("PaletteColor.")) //$NON-NLS-1$
            {
                return AppearanceValueBuilder.PALETTE + fqn.substring("PaletteColor".length()); //$NON-NLS-1$
            }
            return null;
        }
        return unresolvedName(uri);
    }

    private static String unresolvedName(URI uri)
    {
        if ("unresolved".equals(uri.scheme()) && uri.segmentCount() > 0) //$NON-NLS-1$
        {
            // What EDT's DCS reader makes of web:Red without a platform catalogue:
            // unresolved:/Web.Red, named by its first segment as EDT's own writer reads it back.
            String name = uri.segment(0);
            return name != null && isQualified(name) ? name : null;
        }
        String fragment = uri.fragment();
        if (fragment == null)
        {
            return null;
        }
        String name = fragment.startsWith("/") ? fragment.substring(1) : fragment; //$NON-NLS-1$
        return isQualified(name) ? name : null;
    }

    /** Whether a name carries a prefix: it holds a dot, and not as its first character. */
    private static boolean isQualified(String name)
    {
        return name.contains(".") && !name.startsWith("."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ---- JSON helpers ---------------------------------------------------------------------------
}
