/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.XdtoFactory;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.XdtoWriter.ContentResolution;

final class XdtoPackageContent
{
    private XdtoPackageContent() { }

    static ContentResolution resolvePackageContent(XDTOPackage txPkg, IBmTransaction tx,
        ITopObjectFqnGenerator fqnGenerator)
    {
        Package existing = txPkg.getPackage();
        if (existing instanceof IBmObject && ((IBmObject)existing).bmIsTop())
        {
            String namespaceError = ensureNamespace(txPkg, existing);
            if (namespaceError != null)
            {
                return ContentResolution.failed(namespaceError);
            }
            // The reference ALREADY points at `existing` - generate AFTER, mirroring the proven order.
            String contentFqn =
                fqnGenerator.generateExternalPropertyFqn(txPkg, MdClassPackage.Literals.XDTO_PACKAGE__PACKAGE);
            if (contentFqn == null || contentFqn.isEmpty())
            {
                return ContentResolution.failed(ToolResult.error("Could not generate the content resource " //$NON-NLS-1$
                    + "FQN for the XDTO package; report it with the package FQN.").toJson()); //$NON-NLS-1$
            }
            return ContentResolution.of(existing, contentFqn);
        }
        String namespaceError = ensureNamespace(txPkg, null);
        if (namespaceError != null)
        {
            return ContentResolution.failed(namespaceError);
        }
        Package pkg = XdtoFactory.eINSTANCE.createPackage();
        pkg.setNsUri(txPkg.getNamespace());
        // SET the reference to the fresh content FIRST, THEN generate its FQN, THEN attach - the exact
        // order ModifyMetadataTool.resolveDcsContent / resolveSpreadsheetContent / FormElementWriter's
        // content-form attach all use (see the javadoc trail above for why the order matters here).
        txPkg.setPackage(pkg);
        String contentFqn =
            fqnGenerator.generateExternalPropertyFqn(txPkg, MdClassPackage.Literals.XDTO_PACKAGE__PACKAGE);
        if (contentFqn == null || contentFqn.isEmpty())
        {
            // UNDO the just-set reference: leaving the owner pointing at a fresh, UNATTACHED Package
            // would make the surrounding transaction fail at commit ("Failed to persist reference
            // value") even for callers that treat this resolution as best-effort (the top-level
            // XDTOPackage create). The owner is then created cleanly WITHOUT content.
            txPkg.setPackage(null);
            return ContentResolution.failed(ToolResult.error("Could not generate the content resource FQN " //$NON-NLS-1$
                + "for the XDTO package; report it with the package FQN.").toJson()); //$NON-NLS-1$
        }
        tx.attachTopObject((IBmObject)pkg, contentFqn);
        return ContentResolution.of(pkg, contentFqn);
    }

    /**
     * Requires {@code txPkg.getNamespace()} to be non-empty (a ready JSON error otherwise) and, when
     * {@code content} is supplied and its {@code nsUri} differs from the owner namespace, RE-SYNCS it to
     * the owner (the owner is the single source of truth - this propagates a namespace changed AFTER the
     * content was materialized, not only a missing one). Pass {@code content == null} for the
     * fresh-materialize path (nothing to sync yet - the caller seeds the freshly-created
     * {@link Package}'s {@code nsUri} itself once this returns {@code null}).
     *
     * @return a ready {@link ToolResult#error} JSON when the owner has no namespace set, else {@code null}
     */
    private static String ensureNamespace(XDTOPackage txPkg, Package content)
    {
        String namespace = txPkg.getNamespace();
        if (namespace == null || namespace.isEmpty())
        {
            return ToolResult.error("XDTOPackage '" + safeName(txPkg) //$NON-NLS-1$
                + "' has no target namespace set; set one first (modify_metadata with a 'namespace' " //$NON-NLS-1$
                + "property) before authoring its content.").toJson(); //$NON-NLS-1$
        }
        if (content != null && !namespace.equals(content.getNsUri()))
        {
            content.setNsUri(namespace);
        }
        return null;
    }

    private static String safeName(XDTOPackage txPkg)
    {
        String name = txPkg.getName();
        return name != null ? name : "?"; //$NON-NLS-1$
    }
}
