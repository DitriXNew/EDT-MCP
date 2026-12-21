/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormAttributeUsage;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;
import com.google.gson.JsonObject;

/** Dispatches one verified create request to the writer for its addressed kind. */
public final class CreationRequest
{
    private final Session session;

    CreationRequest(Session session)
    {
        this.session = session;
    }

    String executeCreate(Map<String, String> params)
    {
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        String shapeErr = CreateMetadataService.propertiesShapeRefusal(params);
        if (shapeErr != null)
        {
            return shapeErr;
        }
        boolean expectedNotExists = JsonUtils.extractBooleanArgument(params, KEY_EXPECTED_NOT_EXISTS, false);
        boolean normalizeYo = JsonUtils.extractBooleanArgument(params, "normalizeYo", true); //$NON-NLS-1$
        List<JsonObject> properties = JsonArrayArguments.extractObjectArray(params, "properties"); //$NON-NLS-1$
        String callType = JsonUtils.extractStringArgument(params, KEY_CALL_TYPE);
        String positionText = JsonUtils.extractStringArgument(params, "insertPosition");
        Integer insertPosition = JsonNumbers.parseIntegralInt(positionText);
        if (params.containsKey("insertPosition") && insertPosition == null)
        {
            return ToolResult.error("Invalid insertPosition '" + positionText
                + "'; choose a whole 1-based integer or omit insertPosition to append.").toJson();
        }

        // Normalize 'ё'->'е' at the PARSE step, BEFORE identifier validation, so a Name carrying the
        // letter 'ё' (which the 1C standard mdo-ru-name-unallowed-letter rejects) is stored compliant.
        // Only the NAME (the trailing FQN segment) and synonym / comment values are touched here; the
        // type / kind tokens of the FQN are left exactly as supplied.
        MdNameNormalizer.Report normReport = new MdNameNormalizer.Report(normalizeYo);

        // A FQN that addresses a FORM's content (e.g. Catalog.X.Form.F.Command.C) is handled by a
        // dedicated branch: form members live on the editable Form content model (a cross-model hop),
        // not the mdclass tree, and take 'title'/'parent' properties rather than synonym/comment.
        String normFqn = CreationNames.normalizeLeafName(MetadataTypeUtils.normalizeFqn(fqn), normReport);
        String destinationError = validateDestination(params, projectName, fqn, normFqn, insertPosition);
        if (destinationError != null) return destinationError;
        if (params.get(CreationTarget.KEY_TEMPLATE_FILE) != null && !CreationProperties.isTemplateFqn(normFqn))
        {
            return ToolResult.error("templateFile applies only to a new AddIn or BinaryData template, not to '" //$NON-NLS-1$
                + fqn + "'. Drop templateFile.").toJson(); //$NON-NLS-1$
        }
        String formResult = dispatchFormCreation(params, projectName, fqn, normFqn, callType, properties, normReport);
        if (formResult != null)
        {
            return formResult;
        }

        // A FQN that addresses an XDTO PACKAGE MEMBER (an ObjectType or a Property - issue #183 stream 1)
        // is handled by a dedicated branch: an ObjectType/Property lives on the package's editable
        // xdto.model content (a cross-model hop, the same @ExternalProperty shape a report's DCS uses),
        // not the mdclass tree, and is addressed by its own small FQN grammar (XdtoWriter.parseMemberRef)
        // rather than MetadataNodeResolver (which does not know "ObjectType"/"Property" as mdclass child
        // kinds). Dispatched BEFORE the generic 'properties' parse (synonym/comment only) because an XDTO
        // member's assignable attributes (type/bounds/nillable/flags) are a completely different
        // vocabulary reusing the SAME 'properties' parameter shape.
        XdtoWriter.MemberRef xdtoRef = XdtoWriter.parseMemberRef(normFqn);
        if (xdtoRef != null)
        {
            return new CreateXdtoMember(session).createXdtoMember(projectName, normFqn, xdtoRef, properties);
        }

        // A FQN addressing a PREDEFINED item (Catalog/ChartOfCharacteristicTypes.Name.Predefined.Item)
        // is handled by a dedicated branch: the predefined content is a plain EMF containment on the
        // owner (not an mdclass member collection MetadataNodeResolver knows), so it must be parsed
        // and dispatched BEFORE the generic member resolution below (issue #293).
        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(normFqn);
        if (predefinedRef != null)
        {
            return new CreatePredefinedItem(session).createPredefinedItem(projectName, normFqn, predefinedRef, properties,
                expectedNotExists, normReport);
        }

        return new CreationTarget(session).createMetadataNode(new CreationTarget.NodeRequest(params, projectName, fqn,
            normFqn, expectedNotExists, normReport), insertPosition, properties);
    }

    private String dispatchFormCreation(Map<String, String> params, String projectName, String fqn,
        String normFqn, String callType, List<JsonObject> properties, MdNameNormalizer.Report normReport)
    {
        FormElementWriter.FormMemberRef formRef = FormMemberAddress.parse(normFqn);
        // callType is meaningful ONLY for a form event handler FQN; reject it loudly elsewhere rather
        // than silently dropping the interception intent.
        boolean isHandlerFqn = formRef != null && FormKindTokens.isHandlerToken(formRef.kindToken);
        if (callType != null && !callType.trim().isEmpty() && !isHandlerFqn)
        {
            return ToolResult.error("callType applies only to a form EVENT HANDLER FQN " //$NON-NLS-1$
                + "('...Form.F.<ItemKind>.Item.Handler.<Event>' or '...Form.F.Handler.<Event>'). " //$NON-NLS-1$
                + "The FQN '" + fqn + "' is not a form event handler; omit callType.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String formResult;
        try
        {
            formResult = tryDispatchFormFqn(projectName, normFqn, formRef, properties, params,
                normReport, callType);
        }
        catch (MetadataNodeResolver.AmbiguousAddressException e)
        {
            // Two owners of a nested form that differ only in case: a normal tool error (#1149).
            return ToolResult.error(e.getMessage()).toJson();
        }
        return formResult;
    }

    private String validateDestination(Map<String, String> params, String projectName, String fqn,
        String normFqn, Integer insertPosition)
    {
        if ((JsonUtils.extractBooleanArgument(params, KEY_GENERATE_CONTENT, false)
            || JsonUtils.extractStringArgument(params, KEY_FORM_TYPE) != null)
            && FormMemberAddress.parseFormObjectCreate(normFqn) == null
            && FormMemberAddress.parseNestedFormObjectCreate(normFqn) == null)
        {
            return ToolResult.error("generateContent=true and formType require an owned form FQN "
                + "('Type.Object.Form.FormName', or for an external data source " //$NON-NLS-1$
                + "'ExternalDataSource.E.Table.T.Form.F' / 'ExternalDataSource.E.Cube.C.Form.F' / " //$NON-NLS-1$
                + "'ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.F'); '" + fqn //$NON-NLS-1$
                + "' is not one. Omit these options or create an owned form.").toJson();
        }
        if (insertPosition != null)
        {
            String positionError = validateInsertBeforeWrite(projectName, normFqn, insertPosition);
            if (positionError != null)
            {
                return positionError;
            }
        }
        return null;
    }

    /**
     * Dispatches a form address to its writer. A 6+-part FQN is created as a handler or a
     * plain member; a 4-part {@code Type.Object.Form.FormName} FQN addresses the FORM OBJECT itself
     * (the BasicForm mdo plus a renderable content Form). Returns {@code null} when {@code normFqn}
     * is not a form-targeted FQN, so the caller falls through to mdclass-member creation.
     *
     * @return the form-creation result JSON, or {@code null} when this is not a form FQN
     */
    private String tryDispatchFormFqn(String projectName, String normFqn,
        FormElementWriter.FormMemberRef formRef, List<JsonObject> properties, Map<String, String> params,
        MdNameNormalizer.Report normReport, String callType)
    {
        if (formRef != null)
        {
            // Checked BEFORE the handler/member split: a handler FQN whose owning item is addressed
            // as a Column takes the handler branch, which never sees createFormMember's guard, and
            // would bind the handler to a same-named visual ITEM (issue #295 review).
            String columnErr = FormAttributeUsage.columnAddressingError(formRef);
            if (columnErr != null)
            {
                return ToolResult.error(columnErr).toJson();
            }
            if (FormKindTokens.isHandlerToken(formRef.kindToken))
            {
                return new CreateFormHandler(session).createFormHandler(projectName, normFqn, formRef, properties, callType);
            }
            return new CreateFormMember(session).createFormMember(projectName, normFqn, formRef, properties, normReport);
        }

        // A 4-part form FQN (Type.Object.Form.FormName) addresses the FORM OBJECT itself - neither a
        // form member (6+ parts, handled above) nor an mdclass member (Form is not a child-kind token).
        // It creates a working managed form (the BasicForm mdo + a renderable content Form).
        FormElementWriter.FormObjectRef formObjectRef = FormMemberAddress.parseFormObjectCreate(normFqn);
        if (formObjectRef != null)
        {
            return new CreateOwnedForm(session).createFormObject(projectName, normFqn, formObjectRef, properties, params, normReport);
        }
        // The same form OBJECT on a nested object of an external data source (a Table, a Cube or a cube
        // DimensionTable): a 6- or 8-part address whose owner is resolved through the shared node resolver.
        formObjectRef = FormMemberAddress.parseNestedFormObjectCreate(normFqn);
        if (formObjectRef != null)
        {
            return new CreateOwnedForm(session).createFormObject(projectName, normFqn, formObjectRef, properties, params, normReport);
        }
        return null;
    }

    // ---- XDTO package member creation (issue #183 stream 1) --------------------------------------
    //
    // An ObjectType / Property lives on the package's lazily-materialized xdto.model content (a
    // cross-model hop, the SAME transient @ExternalProperty shape a report's DCS uses), not the
    // mdclass tree - MetadataNodeResolver cannot see it. The duplicate check runs INSIDE the write
    // transaction (mirrors resolveMemberOwnerInTx's own "Member already exists" check for a generic
    // mdclass member), because the package's content is lazy: only materializing it (inside the tx)
    // proves whether a same-named member already exists on disk.

    private String validateInsertBeforeWrite(String projectName, String fqn, int position)
    {
        ResolvedProject ctx = session.resolve(projectName, fqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        BmModelResolver.Resolution bm = BmModelResolver.resolve(ctx.project);
        if (!bm.isAvailable())
        {
            return ToolResult.error(bm.actionableError(TOOL_NAME, "Nothing was changed.")).toJson();
        }
        try
        {
            MetadataAutoSort.Settings autosort = MetadataAutoSort.forProject(ctx.project);
            BmTransactions.read(bm.getModel(), "ValidateMetadataInsertPosition", (tx, pm) -> {
                validateInsertDestination(tx.toTransactionObject(ctx.config), fqn, position, autosort);
                return null;
            });
            return null;
        }
        catch (Exception e)
        {
            String refusal = MetadataAutoSort.refusalJson(e);
            if (refusal != null)
            {
                return refusal;
            }
            return ToolResult.error("Cannot use insertPosition for '" + fqn + "': "
                + Session.failure(e) + " Omit insertPosition for external content or fix the metadata collection/index.").toJson();
        }
    }

    public static void validateInsertDestination(Configuration config, String fqn, int position, MetadataAutoSort.Settings autosort)
    {
        MetadataOrdering.Level destination = MetadataOrdering.destination(config, fqn);
        EReference ref = destination.collections().get(0);
        MetadataOrdering.validateInsertPosition(position, MetadataOrdering.members(destination.owner(), ref).size());
        autosort.forCollection(ref).requireManualOrder(MetadataOrdering.collectionAddress(destination.owner(), ref));
    }

    // ---- top-level creation (mirrors the former create_metadata_object) -------------------------
}
