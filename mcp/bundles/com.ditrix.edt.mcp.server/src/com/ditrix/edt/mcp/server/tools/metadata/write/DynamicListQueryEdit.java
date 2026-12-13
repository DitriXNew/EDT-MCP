/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataBatchValidation.dynamicListRetypeVerdict;
import static com.ditrix.edt.mcp.server.utils.MetadataBatchValidation.orphanColumnsError;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormDynamicListWriter;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.QueryWriteValidation;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public final class DynamicListQueryEdit
{
    private final ModifyMetadataService service;

    DynamicListQueryEdit(ModifyMetadataService service)
    {
        this.service = service;
    }

    // --- DynamicList custom query (set on a form ATTRIBUTE) -----------------------------------------

    /** Whether a property name is the {@code queryText} dynamic-list property (English or Russian). */
    public static boolean isQueryTextProp(String name)
    {
        return DynamicListQueryRequest.isQueryTextProp(name);
    }

    /** Whether a property name is the {@code customQuery} dynamic-list property (English or Russian). */
    public static boolean isCustomQueryProp(String name)
    {
        return DynamicListQueryRequest.isCustomQueryProp(name);
    }

    /** Whether a property name is the {@code mainTable} dynamic-list property (English or Russian). */
    public static boolean isMainTableProp(String name)
    {
        return DynamicListQueryRequest.isMainTableProp(name);
    }

    /**
     * Configures a form attribute as a custom-query dynamic list ({@code queryText} / {@code customQuery}).
     * Mirrors {@link FormModification#modifyFormMemberProperties}: resolves the platform version, then applies the change
     * inside ONE BM write transaction ({@link FormDynamicListWriter#configureDynamicListQuery} creates /
     * configures the {@code DynamicListExtInfo} reflectively) and force-exports the content form. The
     * query properties are structural (they create the ext-info and the {@code DynamicList} value type),
     * so they must not be mixed with ordinary property changes in one call - the same policy the move /
     * handler / command branches enforce.
     */
    String configureDynamicListQuery(WriteProject ctx, String normFqn,
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties,
        MdNameNormalizer.Report normReport)
    {
        DynamicListQueryRequest req = DynamicListQueryRequest.parse(properties);
        if (req.error() != null)
        {
            return req.error();
        }
        final String qt = req.queryText();
        final Boolean cq = req.customQuery();
        final String mt = req.mainTable();

        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(ctx.project,
                ctx.scope, ref.formPath,
                ModifyMetadataService.ERR_FORM_NOT_FOUND_PREFIX + normFqn + "'. Address the dynamic-list attribute as " //$NON-NLS-1$
                    + "'Type.Object.Form.FormName.Attribute.Name'."); //$NON-NLS-1$
            // Converting a plain (or collection-typed) attribute into a dynamic list REPLACES its
            // valueType, exactly like the `type` property does - and that path asks the consent gate.
            // The order is resolve -> read/validate -> ask -> write (see gateFormRetype); the gate may
            // block on a dialog, so it never runs inside a transaction (issue #295 review).
            // Resolved BEFORE the gate: the conversion needs the DynamicList value type for this
            // version, and failing to build it refuses the write whatever the user answers.
            final Version version = ctx.platformVersion();
            QueryWriteValidation.Batch queryValidation = QueryWriteValidation.validate(ctx.project,
                qt == null ? List.of() : List.of(new QueryWriteValidation.Query("queryText", qt, false)));
            if (queryValidation.errorJson() != null) return queryValidation.errorJson();
            return service.consent.gateFormRetype(() -> dynamicListRetypePreview(normFqn),
                () -> dynamicListRetypePreflight(fctx, ctx.config, version, ref, qt, mt),
                () -> applyDynamicListQuery(ctx, normFqn, ref, qt, cq, mt, normReport, fctx, version, queryValidation));
        }
        catch (Exception e)
        {
            String validationJson = FormValidationException.jsonOf(e);
            if (validationJson != null)
            {
                return validationJson;
            }
            Log.error("Error configuring dynamic-list query", e); //$NON-NLS-1$
            return ToolResult.error("Failed to set the dynamic-list query: " //$NON-NLS-1$
                + WriteProject.failureMessage(e)).toJson();
        }
    }

    /**
     * Applies the dynamic-list query change: ONE BM write transaction plus the success payload. Split
     * out of {@link #configureDynamicListQuery} so the WHOLE mutation is the callback
     * {@link ModificationConsent#gateFormRetype} invokes (issue #295 review). Throws like the code it was extracted from;
     * the caller maps the exception.
     *
     * @param ctx the resolved project context
     * @param normFqn the normalized attribute FQN
     * @param ref the parsed form-member ref
     * @param qt the custom query text, or {@code null}
     * @param cq the {@code customQuery} toggle, or {@code null}
     * @param mt the main-table FQN, or {@code null}
     * @param normReport the name-normalization report
     * @param fctx the already-resolved form edit context
     * @return the tool's JSON result
     */
    private String applyDynamicListQuery(WriteProject ctx, String normFqn, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        FormElementWriter.FormMemberRef ref, String qt, Boolean cq, String mt,
        MdNameNormalizer.Report normReport, FormElementWriter.FormEditContext fctx, Version version,
        QueryWriteValidation.Batch queryValidation)
    {
        final List<String> applied = new ArrayList<>();
        boolean persisted = FormElementWriter.writeEditableForm(fctx, "ConfigureDynamicListQuery", //$NON-NLS-1$
            (formModel, tx) ->
            {
                EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
                if (member == null)
                {
                    // A dynamic list lives on a form ATTRIBUTE; when the name belongs to an element
                    // of another kind, say so instead of advising a create that would collide.
                    throw new FormValidationException(ToolResult.error("Form attribute not found: " //$NON-NLS-1$
                        + ref.name + " on " + ref.formPath //$NON-NLS-1$
                        + FormStructuralEdit.advisedOr(FormAddressAdvice.kindMismatchAdvice(formModel, ref, normFqn),
                            ". Create it with create_metadata, then set its query.")).toJson()); //$NON-NLS-1$
                }
                // This branch retypes the attribute to DynamicList without going through the
                // property path, so it needs the SAME stranded-columns guard (issue #295 review) -
                // but ONLY when a conversion is actually on the table. A customQuery-only request
                // converts nothing, and answering it with "delete the columns first" hid the real
                // problem ("provide a queryText"), which the writer raises just below.
                boolean converts = (qt != null && !qt.isEmpty()) || (mt != null && !mt.isEmpty());
                String orphanErr = converts ? orphanColumnsError(member) : null;
                if (orphanErr != null)
                {
                    throw new FormValidationException(orphanErr);
                }
                applied.addAll(FormDynamicListWriter.configureDynamicListQuery(
                    formModel, member, qt, cq, mt, ctx.transactionScope(tx).configuration(), version));
            });

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, ModifyMetadataService.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(ModifyMetadataService.KEY_APPLIED, applied)
            .put(ModifyMetadataService.KEY_PERSISTED, persisted);
        queryValidation.addTo(result);
        normReport.addTo(result);
        return result
            .put(McpKeys.MESSAGE, "Configured dynamic-list query on " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) //$NON-NLS-1$
                + " (" + String.join(", ", applied) + ")") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .toJson();
    }

    /**
     * Parses a flag property value (a JSON boolean, or the string {@code "true"} / {@code "false"}),
     * or {@code null} when the value is not a recognizable boolean.
     */
    public static Boolean parseBooleanFlag(JsonElement value)
    {
        return DynamicListQueryRequest.parseBooleanFlag(value);
    }

    /** What the user authorizes when a plain attribute is converted into a dynamic list. */
    private static ConsentPreview dynamicListRetypePreview(String normFqn)
    {
        return new ConsentPreview(
            "Convert a form attribute into a dynamic list", //$NON-NLS-1$
            "This replaces the attribute's data type with DynamicList. Any value the form held " //$NON-NLS-1$
                + "through it is dropped on the next database update.", //$NON-NLS-1$
            1, List.of(normFqn));
    }

    /**
     * The dynamic-list branch's PRE-CHECK, run before the consent gate (see {@link ModificationConsent#gateFormRetype}).
     * ONE read transaction decides whether a prompt is warranted at all, because every case below
     * either cannot convert or is refused outright - and a denial would come back INSTEAD of the
     * actionable validation error (issue #295 review):
     *
     * <ul>
     * <li>the request carries neither {@code queryText} nor {@code mainTable}, so no list can be
     * created (a {@code customQuery}-only request is rejected downstream);</li>
     * <li>the attribute is absent (the write answers "attribute not found");</li>
     * <li>the {@code mainTable} FQN does not resolve - the same refusal the write would raise, only
     * without a dialog in front of it;</li>
     * <li>the attribute is ALREADY a dynamic list, so nothing is retyped;</li>
     * <li>it still owns columns the conversion would strand.</li>
     * </ul>
     *
     * @param fctx the resolved form edit context
     * @param config the configuration the main table is resolved against
     * @param ref the parsed form-member ref
     * @param queryText the requested custom query text, or {@code null}
     * @param mainTable the requested main-table FQN, or {@code null}
     * @return a ready JSON error to return as-is, {@code ""} to write without prompting, or
     *         {@code null} to ask
     */
    private static String dynamicListRetypePreflight(FormElementWriter.FormEditContext fctx, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        Configuration config, Version version, FormElementWriter.FormMemberRef ref, String queryText,
        String mainTable)
    {
        boolean couldConvert = (queryText != null && !queryText.isEmpty())
            || (mainTable != null && !mainTable.isEmpty());
        if (!couldConvert)
        {
            return ""; //$NON-NLS-1$
        }
        return FormElementWriter.readEditableForm(fctx, "DynamicListRetypeProbe", //$NON-NLS-1$
            (formModel, tx) -> dynamicListRetypeVerdict(HostKind.current() == HostKind.HEADLESS
                ? com.ditrix.edt.mcp.server.utils.ProjectContext.of(fctx.project.getName())
                    .resolveMetadataRootInTransaction().configuration() : config, version, formModel,
                FormMemberLookup.resolveFormMember(formModel, ref), mainTable));
    }
}
