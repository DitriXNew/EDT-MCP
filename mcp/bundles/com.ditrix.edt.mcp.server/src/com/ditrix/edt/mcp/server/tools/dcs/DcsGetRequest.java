/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.FORMAT_XML;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.resolveLanguage;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsReadProjection;
import com.ditrix.edt.mcp.server.utils.DcsRootReader;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver;
import com.ditrix.edt.mcp.server.utils.DcsXmlCodec;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Loads a DCS root and renders a requested Markdown or XML page. */
final class DcsGetRequest
{
    private DcsGetRequest() { }

    /** What one get reads and how it renders it: the address, type, format, page and the effective language. */
    private record PageRequest(DcsAddress address, String type, String format, Integer limit, int offset,
        String language)
    {
    }

    static String executeGet(String projectName, DcsAddress address, String type,
        String language, String format, Integer limit, int offset)
    {
        try
        {
            ProjectContext.ConfigurationResult context = ProjectContext.resolveMetadataRoot(projectName);
            if (!context.ok())
            {
                return context.errorJson();
            }
            String effectiveLanguage = ReadToolExecution.readOnHost(context.project(), "Resolve DCS language", () -> resolveLanguage(context, language));
            if (effectiveLanguage != null && effectiveLanguage.startsWith("ERROR:")) //$NON-NLS-1$
            {
                return ToolResult.error(effectiveLanguage.substring("ERROR:".length())).toJson(); //$NON-NLS-1$
            }
            IBmModelManager manager = EdtAccess.projects().getBmModelManager();
            IBmModel model = manager == null ? null : BmModelResolver.resolve(context.project(), manager).getModel();
            if (model == null)
            {
                return ToolResult.error("BM model is not available for project '" + projectName //$NON-NLS-1$
                    + "'. Wait for EDT to finish opening the project, then retry dcs action='get'.").toJson(); //$NON-NLS-1$
            }
            DcsTargetResolver.Resolution resolution = DcsTargetResolver.resolve(context, model, address);
            if (!resolution.isSuccess())
            {
                return ToolResult.error(resolution.failure().message()).toJson();
            }
            DcsTargetResolver.Target target = resolution.target();
            return readResolvedTarget(new PageRequest(address, type, format, limit, offset, effectiveLanguage),
                target, model, context);
        }
        catch (RuntimeException e)
        {
            Log.error("Error reading DCS target " + address, e); //$NON-NLS-1$
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return ToolResult.error("Could not read DCS target '" + address + "': " + message //$NON-NLS-1$ //$NON-NLS-2$
                + ". Re-open or clean the project, then retry action='get'.").toJson(); //$NON-NLS-1$
        }
    }

    private static String renderXmlPage(Integer limit, int offset, DcsTargetResolver.Target target,
        DcsRootReader.Result read, DcsXmlCodec resolvedCodec)
    {
        if (read.root() != null
            && !(read.root() instanceof DataCompositionSchema))
        {
            return ToolResult.error("format='xml' requires a DataCompositionSchema at '" //$NON-NLS-1$
                + target.normalizedRootFqn() + "'. Use format='md' for other roots.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        DcsXmlCodec.XmlResult xml = resolvedCodec.serialize(
            (DataCompositionSchema)read.root());
        if (!xml.isSuccess())
        {
            return ToolResult.error(xml.error()).toJson();
        }
        String hash = DcsHash.compute(read.root());
        return DcsXmlCodec.serializePageEnvelope(xml.xml(), hash, offset,
            limit.intValue());
    }

    private static String readTarget(PageRequest request, DcsTargetResolver.Target target, IBmTransaction tx,
        DcsXmlCodec resolvedCodec)
    {
        DcsRootReader.Result read = DcsRootReader.read(tx, target);
        if (!read.isSuccess())
        {
            return ToolResult.error(read.error()).toJson();
        }
        if (FORMAT_XML.equals(request.format()))
        {
            return renderXmlPage(request.limit(), request.offset(), target, read, resolvedCodec);
        }
        String hash = DcsHash.compute(read.root());
        DcsReadProjection.Result projection = DcsReadProjection.render(
            target.normalizedRootFqn(), target.kind(), read.root(),
            new DcsReadProjection.ReadRequest(request.address(), request.type(), request.language()),
            request.limit(), request.offset());
        if (!projection.isSuccess())
        {
            return ToolResult.error(projection.error()).toJson();
        }
        return "**Hash:** `" + hash + "`\n\n" + projection.markdown(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String readResolvedTarget(PageRequest request, DcsTargetResolver.Target target, IBmModel model,
        ProjectContext.ConfigurationResult context)
    {
        DcsXmlCodec codec = null;
        if (FORMAT_XML.equals(request.format()))
        {
            if (target.kind() == DcsTargetResolver.TargetKind.DYNAMIC_LIST
                || target.kind() == DcsTargetResolver.TargetKind.FORM)
            {
                String expected = target.kind() == DcsTargetResolver.TargetKind.FORM
                    ? "conditionalAppearance" : "dynamicList"; //$NON-NLS-1$ //$NON-NLS-2$
                return ToolResult.error("format='xml' cannot read form-backed DCS root '" //$NON-NLS-1$
                    + target.normalizedRootFqn() + "'. Use format='md' with type='" //$NON-NLS-1$
                    + expected + "'; " //$NON-NLS-1$
                    + "XML is only available for a DataCompositionSchema root.").toJson(); //$NON-NLS-1$
            }
            DcsXmlCodec.ResolveResult codecResult = DcsXmlCodec.resolve(context.project());
            if (!codecResult.isSuccess())
            {
                return ToolResult.error(codecResult.error()).toJson();
            }
            codec = codecResult.codec();
        }
        DcsXmlCodec resolvedCodec = codec;
        return BmTransactions.executeAndRollback(model, "DcsGet", (tx, monitor) -> //$NON-NLS-1$
        {
            return readTarget(request, target, tx, resolvedCodec);
        });
    }
}
