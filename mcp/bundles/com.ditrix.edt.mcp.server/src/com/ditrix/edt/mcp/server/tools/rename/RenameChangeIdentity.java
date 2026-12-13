/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import static com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.GET_FILE;
import static com.ditrix.edt.mcp.server.tools.rename.RenameReflection.invokeNoArg;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.text.edits.TextEdit;

import com._1c.g5.v8.bm.core.IBmObject;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;

/** Stable, length-prefixed components used for matching rename preview rows at confirmation. */
final class RenameChangeIdentity
{
    private RenameChangeIdentity() {}

    /** Stable descriptions for the edit-target shapes EDT and Eclipse expose to LTK changes. */
    static String stableTargetIdentity(Object target)
    {
        if (target == null)
        {
            return null;
        }
        if (target instanceof IResource resource)
        {
            return identityPart("resource", resource.getFullPath().toPortableString()); //$NON-NLS-1$
        }
        if (target instanceof IPath path)
        {
            return identityPart("path", path.toPortableString()); //$NON-NLS-1$
        }
        if (target instanceof IBmObject bmObject)
        {
            return bmIdentity(bmObject);
        }
        return emfOrValueIdentity(target);
    }

    private static String bmIdentity(IBmObject bmObject)
    {
        boolean top = bmObject.bmIsTop();
        String address = top ? BmObjectAddress.topFqnOrNull(bmObject) : BmObjectAddress.uriOrNull(bmObject);
        if (address != null && !address.isBlank())
        {
            String engine = bmObject.bmGetEngine() != null ? bmObject.bmGetEngine().getId() : ""; //$NON-NLS-1$
            return identityPart("bmEngine", engine) //$NON-NLS-1$
                + identityPart(top ? "bmFqn" : "bmUri", address); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!top)
        {
            // A detached EMF object's relative URI (such as #//) cannot identify a BM child.
            return null;
        }
        return emfOrValueIdentity(bmObject);
    }

    private static String emfOrValueIdentity(Object target)
    {
        if (target instanceof EObject eObject)
        {
            org.eclipse.emf.common.util.URI uri = EcoreUtil.getURI(eObject);
            if (uri != null && !uri.toString().isBlank())
            {
                return identityPart("eObjectUri", uri.toString()); //$NON-NLS-1$
            }
        }
        if (target instanceof org.eclipse.emf.common.util.URI uri)
        {
            return identityPart("emfUri", uri.toString()); //$NON-NLS-1$
        }
        if (target instanceof java.net.URI uri)
        {
            return identityPart("uri", uri.toASCIIString()); //$NON-NLS-1$
        }
        return valueOrFileIdentity(target);
    }

    private static String valueOrFileIdentity(Object target)
    {
        if (target instanceof CharSequence || target instanceof Number || target instanceof Boolean
            || target instanceof Character || target instanceof Enum<?>)
        {
            return identityPart(target.getClass().getName(), String.valueOf(target));
        }

        // Several EDT wrappers expose the actual workspace file rather than implementing IResource.
        Object fileObject = invokeNoArg(target, GET_FILE);
        if (fileObject != target && fileObject instanceof IFile file)
        {
            return identityPart("file", file.getFullPath().toPortableString()); //$NON-NLS-1$
        }
        return null;
    }

    /** Uses affected objects only when every entry has a stable representation. */
    static String stableAffectedObjectsIdentity(Object affected)
    {
        if (!(affected instanceof Object[] affectedObjects) || affectedObjects.length == 0)
        {
            return null;
        }
        StringBuilder identity = new StringBuilder();
        for (Object affectedObject : affectedObjects)
        {
            String part = stableTargetIdentity(affectedObject);
            if (part == null)
            {
                return null;
            }
            identity.append(identityPart("affected", part)); //$NON-NLS-1$
        }
        return identity.toString();
    }

    /** Stable structural form of an LTK text edit, including replacement text when exposed. */
    static String stableTextEditIdentity(TextEdit edit)
    {
        StringBuilder identity = new StringBuilder();
        appendStableTextEditIdentity(edit, identity);
        return identity.toString();
    }

    private static void appendStableTextEditIdentity(TextEdit edit, StringBuilder identity)
    {
        identity.append(identityPart("editClass", edit.getClass().getName())) //$NON-NLS-1$
            .append(identityPart("offset", String.valueOf(edit.getOffset()))) //$NON-NLS-1$
            .append(identityPart("length", String.valueOf(edit.getLength()))); //$NON-NLS-1$
        Object text = invokeNoArg(edit, "getText"); //$NON-NLS-1$
        if (text instanceof String replacement)
        {
            identity.append(identityPart("text", replacement)); //$NON-NLS-1$
        }
        TextEdit[] children = edit.getChildren();
        if (children != null)
        {
            for (TextEdit child : children)
            {
                identity.append(identityPart("child", stableTextEditIdentity(child))); //$NON-NLS-1$
            }
        }
    }

    /** Length-prefixing keeps identity components unambiguous without trusting their character set. */
    static String identityPart(String kind, String value)
    {
        String nonNullValue = value != null ? value : ""; //$NON-NLS-1$
        return kind.length() + ":" + kind + nonNullValue.length() + ":" + nonNullValue; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
