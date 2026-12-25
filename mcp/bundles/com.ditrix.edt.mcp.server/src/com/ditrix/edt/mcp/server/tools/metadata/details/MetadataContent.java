/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.Package;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead.RenderContext;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.DcsStructureReader;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import com.ditrix.edt.mcp.server.utils.XdtoStructureReader;

/** Reads lazy template and XDTO content before entering the rendering transaction. */
final class MetadataContent
{
    private MetadataContent()
    {
    }

    static record LazyContent(String template, String xdto, String xdtoError, String xdtoReadAddress) { }
    private static record ContentIds(Long template, Long xdto) { }

    static LazyContent prepareContent(String fqn, RenderContext ctx)
    {
        if (ctx.assignable) { return new LazyContent(null, null, null, null); }
        ContentIds ids = BmTransactions.read(ctx.bmModel, "MetadataContentIds",
            (tx, monitor) -> resolveContentIds(fqn, ctx));
        String template = null;
        if (ids.template() != null)
        {
            template = renderTemplateText(ctx.project, ctx.bmModel, ids.template(), fqn);
            if (template == null)
            {
                template = renderTemplateDcs(ctx.bmModel, ids.template(), fqn, ctx.effectiveLanguage);
            }
        }
        XdtoStructureReader.MemberResult xdto = ids.xdto() == null ? null
            : renderXdtoPackageStructure(ctx.bmModel, ids.xdto(), fqn, ctx.limit > 0 ? ctx.limit : Pagination.DEFAULT_LIMIT, ctx.offset);
        return new LazyContent(template, xdto == null ? null : xdto.text(), xdto == null ? null : xdto.error(),
            xdto == null || xdto.text() == null ? null : xdto.readAddress());
    }

    private static ContentIds resolveContentIds(String fqn, RenderContext ctx)
    {
        String packageFqn = XdtoStructureReader.memberPackageFqn(fqn);
        var node = MetadataNodeResolver.resolveExisting(ctx.scope, packageFqn == null ? fqn : packageFqn);
        if (node == null || !(node.object instanceof IBmObject bm)) { return new ContentIds(null, null); }
        return new ContentIds(node.object instanceof BasicTemplate ? bm.bmGetId() : null,
            node.object instanceof XDTOPackage ? bm.bmGetId() : null);
    }

    /** Read the file-backed text under a BM boundary, without changing the model or the file. */
    private static String renderTemplateText(IProject project, IBmModel bmModel, long templateId, String fqn)
    {
        return BmTransactions.executeAndRollback(bmModel, "GetMetadataDetailsTextTemplate", (tx, monitor) ->
        {
            Object object = tx.getObjectById(templateId);
            if (!(object instanceof BasicTemplate)
                || ((BasicTemplate)object).getTemplateType() != TemplateType.TEXT_DOCUMENT)
            {
                return null;
            }
            BasicTemplate template = (BasicTemplate)object;
            String text = TemplateContentSupport.readText(TemplateContentSupport.contentFile(project, template));
            return TemplateContentSupport.renderText(MetadataTypeUtils.normalizeFqn(fqn), text);
        });
    }

    /** Lazy DCS materialization needs a rollback task, outside the ordinary read transaction. */
    private static String renderTemplateDcs(IBmModel bmModel, long templateBmId, String fqn, String language)
    {
        final String normalized = MetadataTypeUtils.normalizeFqn(fqn);
        return BmTransactions.executeAndRollback(bmModel, "GetMetadataDetailsTemplateDcs", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txTemplate = tx.getObjectById(templateBmId);
            EObject content =
                txTemplate instanceof BasicTemplate ? ((BasicTemplate)txTemplate).getTemplate() : null;
            if (!(content instanceof DataCompositionSchema))
            {
                return null;
            }
            return DcsStructureReader.render(normalized, (DataCompositionSchema)content, language);
        });
    }

    /** Lazy XDTO materialization retains its rollback boundary and never persists changes. */
    private static XdtoStructureReader.MemberResult renderXdtoPackageStructure(IBmModel bmModel,
        long pkgBmId, String fqn, int limit, int offset)
    {
        final String normalized = MetadataTypeUtils.normalizeFqn(fqn);
        return BmTransactions.executeAndRollback(bmModel, "GetMetadataDetailsXdtoPackage", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txPackage = tx.getObjectById(pkgBmId);
            Package content = txPackage instanceof XDTOPackage ? ((XDTOPackage)txPackage).getPackage() : null;
            if (XdtoStructureReader.memberPackageFqn(normalized) == null)
            {
                return new XdtoStructureReader.MemberResult(
                    XdtoStructureReader.render(normalized, content, limit, offset), null,
                    XdtoStructureReader.firstMemberAddress(normalized, content, offset));
            }
            var member = XdtoStructureReader.renderMember(normalized, content, limit, offset);
            return new XdtoStructureReader.MemberResult(member.text(), member.error(), normalized);
        });
    }
}
