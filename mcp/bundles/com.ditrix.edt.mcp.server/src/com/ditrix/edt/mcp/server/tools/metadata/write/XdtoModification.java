/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;
import com.google.gson.JsonObject;

public final class XdtoModification
{
    private XdtoModification() { }

    // ===== XDTO package member editing (issue #183 stream 1) ==========================================
    //
    // An XDTOPackage member (an ObjectType or a Property, package-global or nested in an ObjectType) is
    // modified through the SAME 'properties' surface as an ordinary mdclass member, but with an XDTO-
    // specific vocabulary applied by XdtoWriter (open/abstract/mixed/ordered/sequenced for an ObjectType;
    // type/ref/lowerBound/upperBound/nillable/fixed/default for a Property) - not the generic
    // MetadataPropertyIntrospector reflection path (an XDTO Property/ObjectType is not an MdObject).
    // The Package is a transient @ExternalProperty, materialized and attached via
    // XdtoWriter.resolvePackageContent (shared with create_metadata / delete_metadata).

    /**
     * Dispatches an XDTO PACKAGE MEMBER FQN: refuses a role / content payload (an XDTO
     * member is none of those - the same no-mixing policy every other cross-model-hop branch enforces,
     * so a sibling payload is never silently dropped while this branch reports success), then requires a
     * non-empty {@code properties} (the XDTO member's own change surface). Returns {@code null} when
     * {@code normFqn} is not an XDTO member FQN, so the caller continues to the generic mdclass resolver.
     */
    static String dispatchXdtoMemberPayload(WriteProject ctx, String normFqn, ModifyArgs args)
    {
        XdtoWriter.MemberRef ref = XdtoWriter.parseMemberRef(normFqn);
        if (ref == null)
        {
            return null;
        }
        String payloadError =
            xdtoMemberPayloadError(normFqn, args.hasRolePayload, args.hasContentPayload, args.properties);
        if (payloadError != null)
        {
            return payloadError;
        }
        return modifyXdtoMember(ctx, normFqn, ref, args.properties);
    }

    /**
     * The pure guard for an XDTO member FQN's payload: refuses a Role payload ({@code rights} /
     * {@code templates} / {@code roleProperties}) or a membership {@code content} payload (an XDTO
     * member is neither), then requires a non-empty {@code properties} (the XDTO member's own change
     * surface - there is no dedicated {@code xdto} payload key).
     * Returns the ready JSON error, or {@code null} when the payload is valid. Package-visible for tests.
     */
    public static String xdtoMemberPayloadError(String normFqn, boolean hasRolePayload, boolean hasContentPayload,
        List<JsonObject> properties)
    {
        if (hasRolePayload || hasContentPayload)
        {
            return ToolResult.error("'" + normFqn + "' addresses an XDTO package member, which cannot " //$NON-NLS-1$ //$NON-NLS-2$
                + "take a Role payload ('rights' / 'templates' / 'roleProperties') or a membership " //$NON-NLS-1$
                + "'content' payload. Use 'properties' to change an XDTO ObjectType/Property.").toJson(); //$NON-NLS-1$
        }
        if (properties.isEmpty())
        {
            return ToolResult.error("'properties' is required to modify an XDTO package member ('" //$NON-NLS-1$
                + normFqn + "'): an ObjectType takes the optional flags 'open' / 'abstract' / 'mixed' " //$NON-NLS-1$
                + "/ 'ordered' / 'sequenced'; a Property takes 'type' / 'lowerBound' / 'upperBound' / " //$NON-NLS-1$
                + "'nillable' / 'fixed' / 'default'.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Modifies an EXISTING XDTO ObjectType / Property's attributes via {@link XdtoWriter}. The owning
     * XDTOPackage's content is materialized + attached exactly like create_metadata's own XDTO member
     * write ({@link XdtoWriter#resolvePackageContent}, shared); the target member must ALREADY exist (a
     * modify does not create one - use create_metadata first). Force-exports the owning package's FQN
     * (dual-export with the content's own resource FQN when it is a distinct top object).
     */
    private static String modifyXdtoMember(WriteProject ctx, String normFqn, XdtoWriter.MemberRef ref,
        List<JsonObject> properties)
    {
        MetadataNodeResolver.ObjectIdentity pkg = WriteProject.readPreparation(ctx.project,
            () -> MetadataNodeResolver.resolveIdentity(ctx.preparationScope(), ref.packageFqn));
        if (pkg == null || !"XDTOPackage".equals(pkg.kind())) //$NON-NLS-1$
        {
            return ToolResult.error("XDTOPackage not found: " + ref.packageFqn + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        ITopObjectFqnGenerator fqnGenerator = EdtAccess.projects().getTopObjectFqnGenerator();
        if (bmModelManager == null || fqnGenerator == null)
        {
            return ToolResult.error(ModifyMetadataService.ERR_NO_BM_MANAGER).toJson();
        }
        IBmModel bmModel = BmModelResolver.resolve(ctx.project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return ToolResult.error(ModifyMetadataService.ERR_NO_BM_MODEL + ctx.project.getName()).toJson();
        }

        final long pkgBmId = pkg.bmId();
        final String[] contentFqnHolder = { null };
        XdtoWriter.Result result;
        try
        {
            result = BmTransactions.<XdtoWriter.Result> write(bmModel, "ModifyXdtoMember", (tx, pm) -> //$NON-NLS-1$
                XdtoMemberWrite.modifyXdtoMemberInTx(tx, pkgBmId, fqnGenerator, ref, properties, contentFqnHolder));
        }
        catch (Exception e)
        {
            String ready = XdtoWriteException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Log.error("Error modifying XDTO member", e); //$NON-NLS-1$
            return ToolResult.error("Failed to modify XDTO member: " + WriteProject.failureMessage(e)).toJson(); //$NON-NLS-1$
        }

        boolean persisted = BmTransactions.forceExportToDisk(ctx.project, xdtoExportFqns(pkg.fqn(), contentFqnHolder[0]));
        return ModificationResult.buildModifiedResult(normFqn, result.applied, persisted,
            new MdNameNormalizer.Report(false));
    }

    // Export by the RESOLVED package's canonical FQN: with the yo (ё->е) fallback the
    // caller-typed ref.packageFqn may differ from the stored name, and force-export must
    // target the stored top object (never the caller-supplied spelling).
    private static List<String> xdtoExportFqns(String pkgExportFqn, String contentFqn)
    {
        List<String> exportFqns = new ArrayList<>();
        exportFqns.add(pkgExportFqn);
        if (contentFqn != null && !contentFqn.equals(pkgExportFqn))
        {
            exportFqns.add(contentFqn);
        }
        return exportFqns;
    }

    /** The actionable "ObjectType not found" error, shared by the modify/delete XDTO branches. */
    public static String xdtoObjectTypeNotFoundError(XdtoWriter.MemberRef ref)
    {
        return XdtoMemberWrite.xdtoObjectTypeNotFoundError(ref);
    }

    /** The actionable "Property not found" error, shared by the modify/delete XDTO branches. */
    public static String xdtoPropertyNotFoundError(XdtoWriter.MemberRef ref)
    {
        return XdtoMemberWrite.xdtoPropertyNotFoundError(ref);
    }
}
