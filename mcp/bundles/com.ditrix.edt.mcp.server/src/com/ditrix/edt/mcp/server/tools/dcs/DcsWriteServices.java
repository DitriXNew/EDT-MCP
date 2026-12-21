/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsFormMutation.executeFormConditionalAppearanceWrite;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsListMutation.executeDynamicListWrite;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaMutation.executeSchemaWrite;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.FORMAT_XML;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.currentRoot;

import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.ValidationScope;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsPresentationParser;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver;
import com.ditrix.edt.mcp.server.utils.DcsWriter;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.StyleValueBuilder;
import com.ditrix.edt.mcp.server.utils.AppearanceValueBuilder;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.google.gson.JsonObject;

/** Builds transaction-independent services for the resolved kind of mutation. */
final class DcsWriteServices
{
    private DcsWriteServices() { }

    /** One requested DCS mutation: where, what and with which body, the observed hash, language and validation. */
    record Mutation(DcsAddress address, String action, String type, JsonObject body, String expectedHash,
        String language, AtomicReference<ValidationScope> validation)
    {
    }

    static String resolveWriteServices(Mutation mutation, IBmModel model, ProjectContext.ConfigurationResult context,
        DcsTargetResolver.Target target, String effectiveLanguage)
    {
        String language = mutation.language();
        DcsPresentationParser.LanguageContext languages =
            ReadToolExecution.readOnHost(context.project(), "Read DCS languages", () ->
                new DcsPresentationParser.LanguageContext(currentRoot(context).scope().declaredLanguageCodes(),
                    effectiveLanguage, currentRoot(context).scope().defaultLanguageCode(),
                    language != null && !language.isEmpty()));
        Version version = ProjectContext.platformVersion(context.project());
        if (version == null)
        {
            return ToolResult.error("The platform version is unavailable for DCS target '" //$NON-NLS-1$
                + target.normalizedRootFqn()
                + "'. Wait for EDT to finish loading the project, then retry.").toJson(); //$NON-NLS-1$
        }
        DcsWriter.TypeResolver typeResolver = com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS ? null
                : DcsWriter.typeResolver(context.configuration(), version,
                    ExtensionOriginUtils.isExtensionProject(context.project()));
        StyleValueBuilder.NamedColorResolver namedColors = com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS ? null
                : StyleValueBuilder.forConfiguration(context.configuration(), AppearanceValueBuilder.colorCatalogue(version));
        return new WriteOperation(context, model, target, mutation.address(), mutation.action(), mutation.type(),
            mutation.body(), mutation.expectedHash(), languages, version, typeResolver, namedColors,
            mutation.validation()).execute();
    }

    /** Per-call state only. Transaction-bound objects are passed to the methods that use them. */
    record WriteOperation(ProjectContext.ConfigurationResult context, IBmModel model,
        DcsTargetResolver.Target target, DcsAddress address, String action, String type, JsonObject body,
        String expectedHash, DcsPresentationParser.LanguageContext languages, Version version,
        DcsWriter.TypeResolver typeResolver, StyleValueBuilder.NamedColorResolver namedColors,
        AtomicReference<ValidationScope> validation)
    {
        String execute()
        {
            if (target.kind() == DcsTargetResolver.TargetKind.DYNAMIC_LIST)
            {
                if (body != null && body.has(FORMAT_XML))
                {
                    return ToolResult.error("body.xml with type='schema' cannot replace dynamic-list root '" //$NON-NLS-1$
                        + target.normalizedRootFqn() + "'. Use a bare DataCompositionSchema root, or " //$NON-NLS-1$ //$NON-NLS-2$
                        + "author this dynamic list with its structured body and type='dynamicList'.").toJson(); //$NON-NLS-1$
                }
                return executeDynamicListWrite(this);
            }
            if (target.kind() == DcsTargetResolver.TargetKind.FORM)
            {
                if (body != null && body.has(FORMAT_XML))
                {
                    return ToolResult.error("body.xml cannot replace form conditional appearance at '" //$NON-NLS-1$
                        + target.normalizedRootFqn() + "'. Use the structured " //$NON-NLS-1$
                        + "type='conditionalAppearance' body.").toJson(); //$NON-NLS-1$
                }
                return executeFormConditionalAppearanceWrite(this);
            }
            return executeSchemaWrite(this);
        }

    }
}
