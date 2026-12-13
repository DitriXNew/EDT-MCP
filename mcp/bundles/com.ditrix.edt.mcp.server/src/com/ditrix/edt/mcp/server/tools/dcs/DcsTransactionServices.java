/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.currentRoot;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsRootReader;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;
import com.ditrix.edt.mcp.server.utils.DcsWriter;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.StyleValueBuilder;
import com.ditrix.edt.mcp.server.utils.AppearanceValueBuilder;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

/** Resolves transaction-local configuration, type, colour and vendor support services. */
final class DcsTransactionServices
{
    private DcsTransactionServices() { }

    /** Runtime failure forces the BM write transaction to roll back. */
    static final class DcsWriteFailure extends RuntimeException
    {
        private static final long serialVersionUID = 1L;
        final String errorJson;

        private DcsWriteFailure(String errorJson)
        {
            super(errorJson);
            this.errorJson = errorJson;
        }

        static DcsWriteFailure message(String message)
        {
            return new DcsWriteFailure(ToolResult.error(message).toJson());
        }

        static DcsWriteFailure json(String errorJson)
        {
            return new DcsWriteFailure(errorJson);
        }
    }

    /**
     * The vendor-support refusal for a DCS write, judged inside the write transaction on the
     * metadata object that owns the root: its template, its form, or the report itself (#642).
     */
    static String vendorSupportRefusal(IBmTransaction tx, ProjectContext.ConfigurationResult context,
        DcsTargetResolver.Target target, DcsAddress address)
    {
        // The template the write will touch, read now: a report's main template is asked of the report.
        EObject owner = target.kind() == TargetKind.DYNAMIC_LIST || target.kind() == TargetKind.FORM ? null
            : DcsRootReader.currentTemplate(tx, target);
        if (owner == null)
        {
            Long id = target.bmId(DcsTargetResolver.BmRole.MD_FORM);
            if (id == null)
            {
                id = target.bmId(DcsTargetResolver.BmRole.ROOT_OWNER);
            }
            owner = id == null ? null : tx.getObjectById(id.longValue());
        }
        return VendorSupportGuard.refusalFor(owner, com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                ? com.ditrix.edt.mcp.server.utils.MetadataScope.of(context.project(), configurationInTransaction(context, tx))
                : context.scope(), target.normalizedRootFqn(),
            String.valueOf(address), "changed"); //$NON-NLS-1$
    }

    static com._1c.g5.v8.dt.metadata.mdclass.Configuration configurationInTransaction(
        ProjectContext.ConfigurationResult context, IBmTransaction tx)
    {
        if (com.ditrix.edt.mcp.server.host.HostKind.current() != com.ditrix.edt.mcp.server.host.HostKind.HEADLESS)
        {
            return context.configuration();
        }
        EObject root = tx.getTopObjectByFqn("Configuration");
        return root instanceof com._1c.g5.v8.dt.metadata.mdclass.Configuration configuration
            ? configuration : currentRoot(context).configuration();
    }

    static DcsWriter.TypeResolver typesForTransaction(ProjectContext.ConfigurationResult context,
        Version version, IBmTransaction tx, DcsWriter.TypeResolver windowed)
    {
        return com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? DcsWriter.typeResolver(configurationInTransaction(context, tx), version,
                ExtensionOriginUtils.isExtensionProject(context.project())) : windowed;
    }

    static StyleValueBuilder.NamedColorResolver colorsForTransaction(ProjectContext.ConfigurationResult context,
        Version version, IBmTransaction tx, StyleValueBuilder.NamedColorResolver windowed)
    {
        return com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? StyleValueBuilder.forConfiguration(configurationInTransaction(context, tx),
                AppearanceValueBuilder.colorCatalogue(version)) : windowed;
    }
}
