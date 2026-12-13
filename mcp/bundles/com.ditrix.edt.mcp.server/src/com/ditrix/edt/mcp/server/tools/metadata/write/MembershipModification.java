/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.MSG_IS_A;

import java.util.List;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.google.gson.JsonObject;

public final class MembershipModification
{
    private MembershipModification() { }

    static java.util.function.Supplier<String> planHeadlessContent(WriteProject ctx, WriteProject handle,
        String fqn, MdObject target, ModifyArgs args)
    {
        String dropped = AdoptedPropertyRouter.refusalIfDropped(target, membershipList(target), fqn,
            ctx.project, ctx.platformVersion());
        if (dropped != null) return () -> dropped;
        if (target instanceof CommonAttribute)
            return () -> MembershipWrite.modifyCommonAttributeContent(handle, fqn, null, args.properties, args.content);
        if (target instanceof ExchangePlan)
            return () -> MembershipWrite.modifyExchangePlanContent(handle, fqn, null, args.properties, args.content);
        if (target instanceof Catalog)
            return () -> MembershipWrite.modifyCatalogOwners(handle, fqn, null, args.properties, args.content);
        if (target instanceof Document)
            return () -> MembershipWrite.modifyDocumentRegisterRecords(handle, fqn, null, args.properties, args.content);
        String refusal = dispatchContentPayload(ctx, fqn, target, args.properties, args.content);
        return () -> refusal;
    }

    /**
     * Dispatches a content payload (content[]) by the resolved object's KIND to its dedicated membership
     * writer: a member of that kind's structured list (a common attribute's owner, an exchange plan's
     * content object, a catalog's owner, a document's register record) is attached / detached through
     * the list surface, not the generic property bag. Each per-kind writer runs a BM write tx + a single
     * forceExport of the resolved TOP FQN and refuses mixing the content payload with a generic
     * 'properties' change (the same policy the Role rights branch enforces). A content payload addressed
     * to an unsupported kind is refused here (it must not fall through to the generic property path,
     * which - with an empty 'properties' - would apply nothing yet report a false success and silently
     * drop the content payload). Extracted verbatim from {@link ModifyMetadataService#executeOnUiThread} (entered only when a
     * content payload is present).
     */
    static String dispatchContentPayload(WriteProject ctx, String normFqn, MdObject target,
        List<JsonObject> properties, List<JsonObject> content)
    {
        // The list of an object an extension adopted reaches its .mdo only when the extension marks it;
        // otherwise EDT's .mdo writer drops it (issues #709 / #710).
        String dropped = WriteProject.readPreparation(ctx.project, () -> {
            MdObject current = HostKind.current() == HostKind.HEADLESS
                ? MetadataNodeResolver.resolveAddress(ctx.preparationScope(), normFqn, true) : target;
            return AdoptedPropertyRouter.refusalIfDropped(current, membershipList(current), normFqn,
                ctx.project, ctx.platformVersion());
        });
        if (dropped != null)
        {
            return dropped;
        }
        if (target instanceof CommonAttribute)
        {
            return MembershipWrite.modifyCommonAttributeContent(ctx, normFqn, (CommonAttribute)target, properties,
                content);
        }
        if (target instanceof ExchangePlan)
        {
            return MembershipWrite.modifyExchangePlanContent(ctx, normFqn, (ExchangePlan)target, properties, content);
        }
        if (target instanceof Catalog)
        {
            return MembershipWrite.modifyCatalogOwners(ctx, normFqn, (Catalog)target, properties, content);
        }
        if (target instanceof Document)
        {
            return MembershipWrite.modifyDocumentRegisterRecords(ctx, normFqn, (Document)target, properties, content);
        }
        return ToolResult.error("'content' is only valid for a CommonAttribute, ExchangePlan, " //$NON-NLS-1$
            + "Catalog, Document or Subsystem FQN; '" + normFqn + MSG_IS_A + target.eClass().getName() //$NON-NLS-1$
            + ". Use 'properties' for its generic properties, or address a CommonAttribute.<Name> " //$NON-NLS-1$
            + "(owners), ExchangePlan.<Name> (content objects), Catalog.<Name> (owners), " //$NON-NLS-1$
            + "Document.<Name> (register records) or Subsystem.<Name> (content objects).").toJson(); //$NON-NLS-1$
    }

    /**
     * The feature the membership {@code content} payload edits on {@code target}: a common attribute's or an
     * exchange plan's content, a catalog's owners, a document's register records, a subsystem's content.
     *
     * @param target the resolved object
     * @return the feature, or {@code null} for another kind
     */
    public static EStructuralFeature membershipList(MdObject target)
    {
        if (target instanceof CommonAttribute)
        {
            return MdClassPackage.Literals.COMMON_ATTRIBUTE__CONTENT;
        }
        if (target instanceof ExchangePlan)
        {
            return MdClassPackage.Literals.EXCHANGE_PLAN__CONTENT;
        }
        if (target instanceof Catalog)
        {
            return MdClassPackage.Literals.CATALOG__OWNERS;
        }
        if (target instanceof Document)
        {
            return MdClassPackage.Literals.DOCUMENT__REGISTER_RECORDS;
        }
        return target instanceof Subsystem ? MdClassPackage.Literals.SUBSYSTEM__CONTENT : null;
    }
}
