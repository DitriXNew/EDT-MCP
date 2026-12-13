/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CommonAttributeContentWriter;
import com.ditrix.edt.mcp.server.utils.ExchangePlanContentWriter;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferenceMembershipWriter;
import com.google.gson.JsonObject;

final class MembershipWrite
{
    private MembershipWrite() { }

    /**
     * Modifies a COMMON ATTRIBUTE's content list (the {@code content[]} payload) via
     * {@link CommonAttributeContentWriter}: attaches / detaches an owner object in the common
     * attribute's {@code <content>} list. A common attribute's content is edited through this dedicated
     * surface, not the generic property bag, so mixing the content payload with a generic
     * {@code properties} change in the same call is refused (the same policy the Role rights / move /
     * handler / command branches enforce). The writer mutates only through the BM write boundary; this
     * branch then force-exports the single CommonAttribute TOP FQN OUTSIDE the writer, once, after the
     * write has committed.
     */
    static String modifyCommonAttributeContent(WriteProject ctx, String normFqn,
        CommonAttribute commonAttribute, List<JsonObject> properties, List<JsonObject> content)
    {
        if (!properties.isEmpty())
        {
            return ToolResult.error("A common attribute content change ('content') cannot be combined " //$NON-NLS-1$
                + "with a generic 'properties' change in one call. Set the common attribute's own " //$NON-NLS-1$
                + "properties (comment / synonym) separately.").toJson(); //$NON-NLS-1$
        }

        CommonAttributeContentWriter.Result result =
            HostKind.current() == HostKind.HEADLESS
                ? CommonAttributeContentWriter.apply(ctx.project, normFqn, content)
                : CommonAttributeContentWriter.apply(ctx.project, ctx.config, commonAttribute, content);
        if (result.hasError())
        {
            return result.error;
        }

        // The content list lives inside the CommonAttribute's own .mdo, so exporting the CommonAttribute
        // TOP FQN once drains the change to disk.
        boolean persisted = BmTransactions.forceExportToDisk(ctx.project, normFqn);

        JsonObject applied = new JsonObject();
        applied.addProperty(ModifyMetadataService.KEY_ADDED, result.added);
        applied.addProperty("updated", result.updated); //$NON-NLS-1$
        applied.addProperty(ModifyMetadataService.KEY_REMOVED, result.removed);
        return ToolResult.success()
            .put(McpKeys.ACTION, ModifyMetadataService.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(ModifyMetadataService.KEY_CONTENT, applied)
            .put(ModifyMetadataService.KEY_PERSISTED, persisted)
            .put(McpKeys.MESSAGE, "Modified common attribute " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + " content (added: " //$NON-NLS-1$ //$NON-NLS-2$
                + result.added + ", updated: " + result.updated + ModifyMetadataService.MSG_REMOVED_COUNT + result.removed //$NON-NLS-1$
                + ")") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Modifies an EXCHANGE PLAN's content list (the {@code content[]} payload) via
     * {@link ExchangePlanContentWriter}: attaches / detaches an MdObject in the exchange plan's
     * {@code <content>} list, optionally with a per-object {@code autoRecord} (Allow / Deny) flag. An
     * exchange plan's content is edited through this dedicated surface, not the generic property bag, so
     * mixing the content payload with a generic {@code properties} change in the same call is refused
     * (the same policy the Role rights / CommonAttribute content branches enforce). The writer mutates
     * only through the BM write boundary; this branch then force-exports the single ExchangePlan TOP FQN
     * OUTSIDE the writer, once, after the write has committed.
     */
    static String modifyExchangePlanContent(WriteProject ctx, String normFqn,
        ExchangePlan exchangePlan, List<JsonObject> properties, List<JsonObject> content)
    {
        if (!properties.isEmpty())
        {
            return ToolResult.error("An exchange plan content change ('content') cannot be combined " //$NON-NLS-1$
                + "with a generic 'properties' change in one call. Set the exchange plan's own " //$NON-NLS-1$
                + "properties (comment / synonym) separately.").toJson(); //$NON-NLS-1$
        }

        ExchangePlanContentWriter.Result result =
            HostKind.current() == HostKind.HEADLESS
                ? ExchangePlanContentWriter.apply(ctx.project, normFqn, content)
                : ExchangePlanContentWriter.apply(ctx.project, ctx.config, exchangePlan, content);
        if (result.hasError())
        {
            return result.error;
        }

        // The content list lives inside the ExchangePlan's own .mdo, so exporting the ExchangePlan TOP
        // FQN once drains the change to disk.
        boolean persisted = BmTransactions.forceExportToDisk(ctx.project, normFqn);

        JsonObject applied = new JsonObject();
        applied.addProperty(ModifyMetadataService.KEY_ADDED, result.added);
        applied.addProperty("updated", result.updated); //$NON-NLS-1$
        applied.addProperty(ModifyMetadataService.KEY_REMOVED, result.removed);
        return ToolResult.success()
            .put(McpKeys.ACTION, ModifyMetadataService.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(ModifyMetadataService.KEY_CONTENT, applied)
            .put(ModifyMetadataService.KEY_PERSISTED, persisted)
            .put(McpKeys.MESSAGE, "Modified exchange plan " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + " content (added: " //$NON-NLS-1$ //$NON-NLS-2$
                + result.added + ", updated: " + result.updated + ModifyMetadataService.MSG_REMOVED_COUNT + result.removed //$NON-NLS-1$
                + ")") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Modifies a CATALOG's owners list (the {@code content[]} payload) via
     * {@link ReferenceMembershipWriter} with {@link ReferenceMembershipWriter.Kind#CATALOG_OWNERS}:
     * attaches / detaches an owner object (a PLAIN reference, no per-entry flag) in the catalog's
     * {@code <owners>} list. A catalog's owners are edited through this dedicated surface, not the
     * generic property bag, so mixing the content payload with a generic {@code properties} change in
     * the same call is refused (the same policy the Role rights / CommonAttribute content branches
     * enforce). The writer mutates only through the BM write boundary; this branch then force-exports
     * the single Catalog TOP FQN OUTSIDE the writer, once, after the write has committed.
     */
    static String modifyCatalogOwners(WriteProject ctx, String normFqn, Catalog catalog,
        List<JsonObject> properties, List<JsonObject> content)
    {
        if (!properties.isEmpty())
        {
            return ToolResult.error("A catalog owners change ('content') cannot be combined with a " //$NON-NLS-1$
                + "generic 'properties' change in one call. Set the catalog's own properties " //$NON-NLS-1$
                + "(comment / synonym) separately.").toJson(); //$NON-NLS-1$
        }

        ReferenceMembershipWriter.Result result = HostKind.current() == HostKind.HEADLESS
            ? ReferenceMembershipWriter.apply(ctx.project, normFqn, content, ReferenceMembershipWriter.Kind.CATALOG_OWNERS)
            : ReferenceMembershipWriter.apply(ctx.project, ctx.config, catalog, content, ReferenceMembershipWriter.Kind.CATALOG_OWNERS);
        if (result.hasError())
        {
            return result.error;
        }

        // The owners list lives inside the Catalog's own .mdo, so exporting the Catalog TOP FQN once
        // drains the change to disk.
        boolean persisted = BmTransactions.forceExportToDisk(ctx.project, normFqn);

        return buildMembershipResult(normFqn, "catalog", "owners", result, persisted); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Modifies a DOCUMENT's register records list / движения (the {@code content[]} payload) via
     * {@link ReferenceMembershipWriter} with
     * {@link ReferenceMembershipWriter.Kind#DOCUMENT_REGISTER_RECORDS}: attaches / detaches a register
     * (a PLAIN reference, no per-entry flag) in the document's {@code <registerRecords>} list. A
     * document's register records are edited through this dedicated surface, not the generic property
     * bag, so mixing the content payload with a generic {@code properties} change in the same call is
     * refused (the same policy the Role rights / CommonAttribute content branches enforce). The writer
     * mutates only through the BM write boundary; this branch then force-exports the single Document TOP
     * FQN OUTSIDE the writer, once, after the write has committed.
     */
    static String modifyDocumentRegisterRecords(WriteProject ctx, String normFqn, Document document,
        List<JsonObject> properties, List<JsonObject> content)
    {
        if (!properties.isEmpty())
        {
            return ToolResult.error("A document register records change ('content') cannot be combined " //$NON-NLS-1$
                + "with a generic 'properties' change in one call. Set the document's own properties " //$NON-NLS-1$
                + "(comment / synonym) separately.").toJson(); //$NON-NLS-1$
        }

        ReferenceMembershipWriter.Result result = HostKind.current() == HostKind.HEADLESS
            ? ReferenceMembershipWriter.apply(ctx.project, normFqn, content, ReferenceMembershipWriter.Kind.DOCUMENT_REGISTER_RECORDS)
            : ReferenceMembershipWriter.apply(ctx.project, ctx.config, document, content, ReferenceMembershipWriter.Kind.DOCUMENT_REGISTER_RECORDS);
        if (result.hasError())
        {
            return result.error;
        }

        // The register records list lives inside the Document's own .mdo, so exporting the Document TOP
        // FQN once drains the change to disk.
        boolean persisted = BmTransactions.forceExportToDisk(ctx.project, normFqn);

        return buildMembershipResult(normFqn, "document", "register records", result, persisted); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Builds the success JSON for a plain-reference membership change (Catalog owners / Document
     * register records / Subsystem content) applied via {@link ReferenceMembershipWriter}: the
     * {@code content} counts object ({@code added} / {@code removed}; a plain reference list has no
     * per-entry flag, so there is no {@code updated}) plus {@code persisted} and a confirmation message.
     * Pure helper shared by {@link #modifyCatalogOwners}, {@link #modifyDocumentRegisterRecords} and
     * {@link SubsystemModification#modifySubsystemContent}.
     */
    static String buildMembershipResult(String normFqn, String kindNoun, String listNoun,
        ReferenceMembershipWriter.Result result, boolean persisted)
    {
        JsonObject applied = new JsonObject();
        applied.addProperty(ModifyMetadataService.KEY_ADDED, result.added);
        applied.addProperty(ModifyMetadataService.KEY_REMOVED, result.removed);
        return ToolResult.success()
            .put(McpKeys.ACTION, ModifyMetadataService.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(ModifyMetadataService.KEY_CONTENT, applied)
            .put(ModifyMetadataService.KEY_PERSISTED, persisted)
            .put(McpKeys.MESSAGE, ModifyMetadataService.MSG_MODIFIED_PREFIX + kindNoun + " " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + " " + listNoun + " (added: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + result.added + ModifyMetadataService.MSG_REMOVED_COUNT + result.removed + ")") //$NON-NLS-1$
            .toJson();
    }
}
