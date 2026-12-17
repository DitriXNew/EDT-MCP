/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.List;
import java.util.function.Supplier;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;
import com.google.gson.JsonObject;

/** Plans a package member and applies the XDTO edit inside the existing transaction. */
final class CreateXdtoMember
{
    private final Session session;

    CreateXdtoMember(Session session)
    {
        this.session = session;
    }

    /**
     * Creates an XDTO PACKAGE MEMBER (an ObjectType or a Property, package-global or nested in an
     * ObjectType) addressed by {@code ref}. Resolves the owning XDTOPackage top object, materializes +
     * attaches its {@code Package} content inside ONE write transaction ({@link XdtoWriter#resolvePackageContent}),
     * appends the new member after asserting no duplicate exists by name, and applies any optional
     * {@code properties} (ObjectType flags, or a Property's REQUIRED {@code type} plus optional
     * bounds/nillable/ref/fixed/default) via {@link XdtoWriter}. Force-exports the owning package's FQN
     * (dual-export with the content's own resource FQN when it is a distinct top object, guarding the
     * #239-class silent-false-success).
     */
    String createXdtoMember(String projectName, String normFqn, XdtoWriter.MemberRef ref,
        List<JsonObject> properties)
    {
        return Session.prepare(com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project(), () ->
            prepareXdtoMember(projectName, normFqn, ref, properties));
    }

    private Supplier<String> prepareXdtoMember(String projectName, String normFqn,
        XdtoWriter.MemberRef ref, List<JsonObject> properties)
    {
        ResolvedProject ctx = session.resolve(projectName, normFqn);
        if (ctx.hasError())
        {
            return () -> ctx.error;
        }
        // The leaf name is written verbatim into Package.xdto as an XML name - validate it with the
        // same identifier rule the mdclass member create enforces (a 1C identifier is a safe subset
        // of an XML NCName), or 'ObjectType.123Bad' would succeed yet produce an invalid file.
        String newMemberName = ref.kind == XdtoWriter.Kind.OBJECT_TYPE ? ref.objectTypeName : ref.propertyName;
        if (!CreationNames.isValidIdentifier(newMemberName))
        {
            return () -> ToolResult.error("Invalid XDTO member name '" + newMemberName + "': a name must start " //$NON-NLS-1$ //$NON-NLS-2$
                + "with a letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
        }
        MetadataNodeResolver.MetadataNode pkgNode =
            MetadataNodeResolver.resolveExistingWithYoFallback(ctx.config, ref.packageFqn).node;
        if (pkgNode == null || !(pkgNode.object instanceof XDTOPackage)
            || !(pkgNode.object instanceof IBmObject))
        {
            return () -> ToolResult.error("XDTOPackage not found: " + ref.packageFqn + ". Create it first " //$NON-NLS-1$ //$NON-NLS-2$
                + "with create_metadata on 'XDTOPackage.<Name>'.").toJson(); //$NON-NLS-1$
        }
        return planXdtoWrite(ctx, normFqn, ref, properties, (XDTOPackage)pkgNode.object, projectName);
    }

    private Supplier<String> planXdtoWrite(ResolvedProject ctx, String normFqn,
        XdtoWriter.MemberRef ref, List<JsonObject> properties, XDTOPackage pkg, String projectName)
    {
        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        ITopObjectFqnGenerator fqnGenerator = EdtAccess.projects().getTopObjectFqnGenerator();
        if (bmModelManager == null || fqnGenerator == null)
        {
            return () -> ToolResult.error(ERR_SERVICES_UNAVAILABLE).toJson();
        }
        IBmModel bmModel = BmModelResolver.resolve(ctx.project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return () -> ToolResult.error(ERR_NO_BM_MODEL + projectName).toJson();
        }

        final long pkgBmId = ((IBmObject)pkg).bmGetId();
        final String[] contentFqnHolder = { null };
        final boolean headless = HostKind.current() == HostKind.HEADLESS;
        final String packageName = headless ? pkg.getName() : null;
        return () -> {
            XdtoMemberCreation.Result result;
            try
            {
                result = BmTransactions.<XdtoMemberCreation.Result> write(bmModel, "CreateXdtoMember", (tx, pm) -> //$NON-NLS-1$
                    XdtoMemberCreation.createXdtoMemberInTx(tx, pkgBmId, fqnGenerator, ref, properties, contentFqnHolder));
            }
            catch (Exception e)
            {
                String ready = XdtoWriteException.jsonOf(e);
                if (ready != null)
                {
                    return ready;
                }
                Log.error("Error creating XDTO member", e); //$NON-NLS-1$
                return ToolResult.error("Failed to create XDTO member: " + Session.failure(e)).toJson(); //$NON-NLS-1$
            }

            return XdtoMemberCreation.export(ctx.project, normFqn, result, VAL_CREATED, pkg,
                headless, packageName, contentFqnHolder[0]);
        };
    }

    // ---- predefined-item creation (a plain EMF containment on the owner, issue #293) --------------
}
