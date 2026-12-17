/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.XdtoMemberDelete.xdtoPackageUnresolvedError;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoMembers;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

/** Locates XDTO members and removes the transaction-bound target. */
public final class XdtoMemberRemoval
{
    private XdtoMemberRemoval()
    {
    }

    /** The write-transaction result for {@link #writeXdtoMemberDelete}: the removed kind + the content's own export FQN. */
    static final class XdtoDeleteResult
    {
        final String kind;
        final String contentFqn;

        XdtoDeleteResult(String kind, String contentFqn)
        {
            this.kind = kind;
            this.contentFqn = contentFqn;
        }
    }

    /**
     * The write-transaction body for {@link #writeXdtoMemberDelete}: re-fetches the XDTOPackage,
     * reads its (possibly {@code null} / never-materialized) content directly - no ATTACH needed for a
     * delete of an EXISTING member, since a package that already has a member was necessarily
     * materialized + attached by an earlier create/modify - derives the content's OWN export FQN (for
     * the dual force-export) from the OWNER via the generator, locates the target and removes it.
     * Deriving the content FQN from the owner (never via {@code bmGetFqn()} on the content itself) is
     * REQUIRED, not a style choice: a live-stand regression proved {@code bmGetFqn()} throws
     * {@code BmAssertionException} on this package's content even when it looks fully attached
     * ({@code bmIsTop() == true}) - see {@link XdtoWriter#resolvePackageContent}'s javadoc for the full
     * trail. Throws {@link XdtoWriteException} (a ready JSON error) when the package or the target
     * member cannot be resolved, rolling the whole write back with no partial mutation.
     */
    static XdtoDeleteResult deleteXdtoMemberInTx(IBmTransaction tx, long pkgBmId,
        XdtoWriter.MemberRef ref, ITopObjectFqnGenerator fqnGenerator)
    {
        Object inTx = tx.getObjectById(pkgBmId);
        if (!(inTx instanceof XDTOPackage))
        {
            throw new XdtoWriteException(xdtoPackageUnresolvedError());
        }
        XDTOPackage txPkg = (XDTOPackage)inTx;
        Package content = txPkg.getPackage();
        if (content == null)
        {
            throw new XdtoWriteException(xdtoMemberNotFoundError(ref));
        }
        // Derived from the OWNER, never from the content (see the method javadoc above) - the ONLY call
        // proven safe regardless of which transaction attached the content.
        String contentFqn =
            fqnGenerator.generateExternalPropertyFqn(txPkg, MdClassPackage.Literals.XDTO_PACKAGE__PACKAGE);
        if (contentFqn == null || contentFqn.isEmpty())
        {
            throw new XdtoWriteException(ToolResult.error("Cannot resolve the on-disk resource for the " //$NON-NLS-1$
                + "XDTO package content; report it with the package FQN '" + ref.packageFqn + "'.") //$NON-NLS-1$ //$NON-NLS-2$
                    .toJson());
        }

        return removeXdtoMember(content, ref, contentFqn);
    }

    static XdtoDeleteResult removeXdtoMember(Package content, XdtoWriter.MemberRef ref, String contentFqn)
    {
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            ObjectType type = requireXdtoType(content, ref);
            String kind = type.eClass().getName();
            XdtoMembers.removeObjectType(content, type);
            return new XdtoDeleteResult(kind, contentFqn);
        }
        EList<Property> owner = content.getProperties();
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY)
        {
            owner = requireXdtoType(content, ref).getProperties();
        }
        Property property = XdtoMembers.findProperty(owner, ref.propertyName);
        if (property == null)
        {
            throw new XdtoWriteException(xdtoMemberNotFoundError(ref));
        }
        String kind = property.eClass().getName();
        XdtoMembers.removeProperty(owner, property);
        return new XdtoDeleteResult(kind, contentFqn);
    }

    private static ObjectType requireXdtoType(Package content, XdtoWriter.MemberRef ref)
    {
        ObjectType type = XdtoMembers.findObjectType(content, ref.objectTypeName);
        if (type == null)
        {
            throw new XdtoWriteException(xdtoMemberNotFoundError(ref));
        }
        return type;
    }

    /**
     * Locates the target member (a pure read, used by the preview): {eClassName}, or {@code null}.
     * Package-visible for tests.
     */
    public static String[] locateXdtoMember(Package content, XdtoWriter.MemberRef ref)
    {
        if (content == null)
        {
            return null; // NOSONAR null = member not found; preview callers and tests rely on it
        }
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            ObjectType type = XdtoMembers.findObjectType(content, ref.objectTypeName);
            return type == null ? null : new String[] { type.eClass().getName() };
        }
        EList<Property> owner = content.getProperties();
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY)
        {
            ObjectType type = XdtoMembers.findObjectType(content, ref.objectTypeName);
            if (type == null)
            {
                return null; // NOSONAR null = member not found; preview callers and tests rely on it
            }
            owner = type.getProperties();
        }
        Property property = XdtoMembers.findProperty(owner, ref.propertyName);
        return property == null ? null : new String[] { property.eClass().getName() };
    }

    /**
     * The actionable "member not found" error, naming the ObjectType/Property and its owner.
     * Package-visible for tests.
     */
    public static String xdtoMemberNotFoundError(XdtoWriter.MemberRef ref)
    {
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            return ToolResult.error("ObjectType not found: '" + ref.objectTypeName + "' in package " //$NON-NLS-1$ //$NON-NLS-2$
                + ref.packageFqn + ". Use get_metadata_details on the package FQN to list its object " //$NON-NLS-1$
                + "types.").toJson(); //$NON-NLS-1$
        }
        String owner = ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY
            ? ref.packageFqn + ".ObjectType." + ref.objectTypeName //$NON-NLS-1$
            : ref.packageFqn;
        return ToolResult.error("Property not found: '" + ref.propertyName + "' on " + owner //$NON-NLS-1$ //$NON-NLS-2$
            + ". Use get_metadata_details on the package FQN to list its properties.").toJson(); //$NON-NLS-1$
    }
}
