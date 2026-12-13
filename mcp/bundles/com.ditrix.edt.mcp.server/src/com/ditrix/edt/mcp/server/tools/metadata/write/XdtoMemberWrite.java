/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoMembers;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

import com.google.gson.JsonObject;

/** Resolves and writes an existing XDTO member in the package transaction. */
final class XdtoMemberWrite
{
    private XdtoMemberWrite() { }

    /**
     * The write-transaction body for {@code modifyXdtoMember}: re-fetches the XDTOPackage, materializes
     * its content, records the content's own export FQN (captured by {@link XdtoWriter#resolvePackageContent}
     * itself - NEVER re-derived here via a post-attach {@code bmGetFqn()}, which throws on a just-attached,
     * not-yet-settled object; a live-stand-caught regression) into {@code contentFqnHolder}, resolves the
     * target ObjectType / Property (which must ALREADY exist), and applies {@code properties} via
     * {@link XdtoWriter}. Throws {@link XdtoWriteException} (a ready JSON error) on a resolution /
     * validation failure, rolling the whole write back.
     */
    static XdtoWriter.Result modifyXdtoMemberInTx(IBmTransaction tx, long pkgBmId,
        ITopObjectFqnGenerator fqnGenerator, XdtoWriter.MemberRef ref, List<JsonObject> properties,
        String[] contentFqnHolder)
    {
        Object inTx = tx.getObjectById(pkgBmId);
        if (!(inTx instanceof XDTOPackage))
        {
            throw new XdtoWriteException(ToolResult.error("The XDTO package could not be resolved " //$NON-NLS-1$
                + "inside the transaction.").toJson()); //$NON-NLS-1$
        }
        XDTOPackage txPkg = (XDTOPackage)inTx;
        XdtoWriter.ContentResolution resolved = XdtoWriter.resolvePackageContent(txPkg, tx, fqnGenerator);
        if (resolved.error != null)
        {
            throw new XdtoWriteException(resolved.error);
        }
        Package content = resolved.content;
        contentFqnHolder[0] = resolved.contentFqn;

        XdtoWriter.Result applied = apply(content, ref, properties);
        if (applied.hasError())
        {
            throw new XdtoWriteException(applied.error);
        }
        return applied;
    }

    private static XdtoWriter.Result apply(Package content, XdtoWriter.MemberRef ref, List<JsonObject> properties)
    {
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            return XdtoWriter.applyObjectTypeProperties(requireObjectType(content, ref), properties);
        }
        Property property = requireXdtoProperty(content, ref);
        return XdtoWriter.applyPropertyProperties(property, content, properties, false);
    }

    private static ObjectType requireObjectType(Package content, XdtoWriter.MemberRef ref)
    {
        ObjectType type = XdtoMembers.findObjectType(content, ref.objectTypeName);
        if (type == null)
        {
            throw new XdtoWriteException(xdtoObjectTypeNotFoundError(ref));
        }
        return type;
    }

    private static Property requireXdtoProperty(Package content, XdtoWriter.MemberRef ref)
    {
        EList<Property> owner = content.getProperties();
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY)
        {
            owner = requireObjectType(content, ref).getProperties();
        }
        Property property = XdtoMembers.findProperty(owner, ref.propertyName);
        if (property == null)
        {
            throw new XdtoWriteException(xdtoPropertyNotFoundError(ref));
        }
        return property;
    }

    /** The actionable "ObjectType not found" error, shared by the modify/delete XDTO branches. */
    static String xdtoObjectTypeNotFoundError(XdtoWriter.MemberRef ref)
    {
        return ToolResult.error("ObjectType not found: '" + ref.objectTypeName + "' in package " //$NON-NLS-1$ //$NON-NLS-2$
            + ref.packageFqn + ". Use get_metadata_details on the package FQN to list its object types.") //$NON-NLS-1$
                .toJson();
    }

    /** The actionable "Property not found" error, shared by the modify/delete XDTO branches. */
    static String xdtoPropertyNotFoundError(XdtoWriter.MemberRef ref)
    {
        String owner = ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY
            ? ref.packageFqn + ".ObjectType." + ref.objectTypeName //$NON-NLS-1$
            : ref.packageFqn;
        return ToolResult.error("Property not found: '" + ref.propertyName + "' on " + owner //$NON-NLS-1$ //$NON-NLS-2$
            + ". Use get_metadata_details on the package FQN to list its properties.").toJson(); //$NON-NLS-1$
    }
}
