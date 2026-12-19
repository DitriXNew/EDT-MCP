/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoMembers;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;
import com.google.gson.JsonObject;

/** Creates package members in the caller's transaction and serializes the resulting change. */
final class XdtoMemberCreation
{
    private XdtoMemberCreation() {}

    /** Groups a successfully created XDTO member's result fields for {@link #xdtoMemberSuccess}. */
    static final class Result
    {
        final String eClassName;
        final String name;
        final List<String> applied;

        Result(String eClassName, String name, List<String> applied)
        {
            this.eClassName = eClassName;
            this.name = name;
            this.applied = applied;
        }
    }

    /**
     * The write-transaction body for {@link #createXdtoMember}: re-fetches the XDTOPackage, materializes
     * its content, records the content's own export FQN (captured by {@link XdtoWriter#resolvePackageContent}
     * itself - NEVER re-derived here via a post-attach {@code bmGetFqn()}, which throws on a just-attached,
     * not-yet-settled object; a live-stand-caught regression) into {@code contentFqnHolder}, then
     * dispatches to the ObjectType / Property creation by {@code ref.kind}. Throws
     * {@link XdtoWriteException} (a ready JSON error) on a resolution / duplicate / validation failure,
     * rolling the whole write back.
     */
    static Result createXdtoMemberInTx(IBmTransaction tx, long pkgBmId,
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

        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            return createObjectTypeInTx(content, ref, properties);
        }
        if (ref.kind == XdtoWriter.Kind.PACKAGE_PROPERTY)
        {
            return createPropertyInTx(content.getProperties(), content, ref, properties);
        }
        // OBJECT_TYPE_PROPERTY: the owning ObjectType must already exist (the parent must exist, like
        // every other create_metadata member kind).
        ObjectType owner = XdtoMembers.findObjectType(content, ref.objectTypeName);
        if (owner == null)
        {
            throw new XdtoWriteException(ToolResult.error("ObjectType not found: '" + ref.objectTypeName //$NON-NLS-1$
                + "' in package " + ref.packageFqn + ". Create it first with " //$NON-NLS-1$ //$NON-NLS-2$
                + "'" + ref.packageFqn + ".ObjectType." + ref.objectTypeName + "'.").toJson()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return createPropertyInTx(owner.getProperties(), content, ref, properties);
    }

    private static Result createObjectTypeInTx(Package content, XdtoWriter.MemberRef ref,
        List<JsonObject> properties)
    {
        // EXACT duplicate check (no yo fallback): with normalizeYo=false a caller may legitimately
        // create a distinct name differing only by yo from an existing one.
        if (XdtoMembers.findObjectTypeExact(content, ref.objectTypeName) != null)
        {
            throw new XdtoWriteException(ToolResult.error("ObjectType already exists: '" + ref.objectTypeName //$NON-NLS-1$
                + "' in package " + ref.packageFqn).toJson()); //$NON-NLS-1$
        }
        // ObjectTypes and local ValueTypes share the package's TYPE namespace (the QName resolver
        // treats both as local type targets), so an ObjectType may not reuse a ValueType's name -
        // the serialized Package.xdto would carry two same-named local types.
        if (XdtoMembers.findValueTypeExact(content, ref.objectTypeName) != null)
        {
            throw new XdtoWriteException(ToolResult.error("A local value type named '" + ref.objectTypeName //$NON-NLS-1$
                + "' already exists in package " + ref.packageFqn //$NON-NLS-1$
                + "; an ObjectType may not reuse a local type name.").toJson()); //$NON-NLS-1$
        }
        ObjectType type = XdtoMembers.createObjectType(content, ref.objectTypeName);
        // The optional flags (open/abstract/mixed/ordered/sequenced) come from the SAME 'properties'
        // array a Property's attributes do - applied here too, else a caller's open=true / etc. is
        // silently dropped (codex review finding #7).
        XdtoWriter.Result applied = XdtoWriter.applyObjectTypeProperties(type, properties);
        if (applied.hasError())
        {
            throw new XdtoWriteException(applied.error);
        }
        return new Result(type.eClass().getName(), ref.objectTypeName, applied.applied);
    }

    private static Result createPropertyInTx(EList<Property> owner, Package content,
        XdtoWriter.MemberRef ref, List<JsonObject> properties)
    {
        String name = ref.propertyName;
        // EXACT duplicate check (no yo fallback) - see createObjectTypeInTx.
        if (XdtoMembers.findPropertyExact(owner, name) != null)
        {
            throw new XdtoWriteException(ToolResult.error("Property already exists: '" + name + "' on " //$NON-NLS-1$ //$NON-NLS-2$
                + normFqnOfProperty(ref)).toJson());
        }
        Property property = XdtoMembers.createProperty(owner, name);
        XdtoWriter.Result applied = XdtoWriter.applyPropertyProperties(property, content, properties, true);
        if (applied.hasError())
        {
            throw new XdtoWriteException(applied.error);
        }
        return new Result(property.eClass().getName(), name, applied.applied);
    }

    /** Describes where a Property member lives, for an actionable duplicate error. */
    private static String normFqnOfProperty(XdtoWriter.MemberRef ref)
    {
        return ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY
            ? ref.packageFqn + ".ObjectType." + ref.objectTypeName //$NON-NLS-1$
            : ref.packageFqn;
    }

    /**
     * Builds the success JSON for a created/modified XDTO member: {@code fqn} / {@code kind} /
     * {@code name} / {@code persisted} / {@code applied} (the optional attributes actually set) plus a
     * confirmation message. Shared by {@link #createXdtoMember} (this tool) and reusable verbatim by the
     * modify path's own success builder shape.
     */
    private static String xdtoMemberSuccess(String normFqn, Result result, boolean persisted,
        String action, String verb)
    {
        return ToolResult.success()
            .put(McpKeys.ACTION, action)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("kind", result.eClassName) //$NON-NLS-1$
            .put("name", result.name) //$NON-NLS-1$
            .put(CreateMetadataService.KEY_PERSISTED, persisted)
            .put(CreateMetadataService.KEY_APPLIED, result.applied)
            .put(McpKeys.MESSAGE, verb + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + (result.applied.isEmpty() ? "" //$NON-NLS-1$
                : " (" + String.join(", ", result.applied) + ")")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .toJson();
    }

    /** Force-exports the package and its content after a create, then builds the {@code created} success JSON. */
    static String export(IProject project, String normFqn, Result result, XDTOPackage pkg,
        boolean headless, String packageName, String contentFqn)
    {
        List<String> exportFqns = new java.util.ArrayList<>();
        // Export by the RESOLVED package's canonical FQN: with the yo (ё->е) fallback the
        // caller-typed ref.packageFqn may differ from the stored name, and force-export must
        // target the stored top object (never the caller-supplied spelling).
        String pkgExportFqn = "XDTOPackage." + (headless ? packageName : pkg.getName());
        exportFqns.add(pkgExportFqn);
        if (contentFqn != null && !contentFqn.equals(pkgExportFqn))
        {
            exportFqns.add(contentFqn);
        }
        boolean persisted = BmTransactions.forceExportToDisk(project, exportFqns);
        return xdtoMemberSuccess(normFqn, result, persisted, CreateMetadataService.VAL_CREATED, "Created "); //$NON-NLS-1$
    }
}
