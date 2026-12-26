/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;
import static com.ditrix.edt.mcp.server.utils.MetadataScalarPreparation.formOf;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyPreparation.nonAssignablePropertyError;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.prepare;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.MetadataFormChanges;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormPropertyReceiver.FormHolder;
import com.ditrix.edt.mcp.server.utils.ExcludedCommandsSupport;
import com.ditrix.edt.mcp.server.utils.FormChoiceParameters;
import com.ditrix.edt.mcp.server.utils.FormDataPathPlanner;
import com.ditrix.edt.mcp.server.utils.FormItemExtInfo;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PrepareContext;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public final class FormMemberPreparation
{
    private static final String DATA_PATH = "dataPath"; //$NON-NLS-1$

    private final ModifyMetadataService service;

    FormMemberPreparation(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * The form-root variant may add discovery guidance for the common form's mdclass surface. The
     * five-argument overload remains the ordinary member path and preserves its validation contract.
     */
    List<HolderChange> prepareBatch(MetadataScope scope, Version version, // NOSONAR shared validation contract
        EObject member, List<JsonObject> properties, MdNameNormalizer.Report normReport,
        String nonAssignableHint)
    {
        validateFormBatch(member, properties);
        if (nonAssignableHint != null)
        {
            checkFormRootProperties(member, properties, nonAssignableHint);
        }
        List<HolderChange> changes = new ArrayList<>();
        boolean dataPathSeen = false;
        for (JsonObject prop : properties)
        {
            if (DATA_PATH.equalsIgnoreCase(asString(prop.get("name")))) //$NON-NLS-1$
            {
                if (dataPathSeen)
                {
                    throw new FormValidationException(ToolResult.error(
                        "Set 'dataPath' only once per modify_metadata call. An intermediate table binding " //$NON-NLS-1$
                            + "can introduce binding-specific configuration; pass the final path in one property.") //$NON-NLS-1$
                        .toJson());
                }
                dataPathSeen = true;
            }
            String guard = guardFormProperty(prop);
            if (guard != null)
            {
                throw new FormValidationException(guard);
            }
            changes.add(prepareFormMemberChange(scope, version, member, prop, normReport));
        }
        return changes;
    }

    private static void checkFormRootProperties(EObject member, List<JsonObject> properties,
        String nonAssignableHint)
    {
        // A CommonForm.Name fallback was chosen only because no requested name belongs to the
        // common form's mdclass object. If a name is absent from the content root as well, report
        // BOTH surfaces before a structural guard can replace the ordinary assignability error.
        for (JsonObject prop : properties)
        {
            JsonObject normProp = normalizeFormProperty(member, prop);
            String name = asString(normProp.get("name")); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                continue;
            }
            FormHolder holder = FormPropertyReceiver.resolveFormHolder(member, name);
            if (MetadataPropertyIntrospector.findFeature(member, holder.classifyExtInfo, name) == null)
            {
                EClass extInfoEClass = holder.classifyExtInfo != null
                    ? holder.classifyExtInfo.eClass() : FormItemExtInfo.resolveExtInfoEClass(member);
                throw new FormValidationException(nonAssignablePropertyError(member, name,
                    extInfoEClass, nonAssignableHint));
            }
        }
    }

    private static void validateFormBatch(EObject member, List<JsonObject> properties)
    {
        // Reject a classifier `type` change batched with a nested-extInfo layout prop BEFORE building any
        // change: the extInfo props are validated against the pre-change type's extInfo EClass, so
        // applying both in one tx is order-dependent and unsafe (see formTypeExtInfoComboError).
        String excludedBatchErr = ExcludedCommandsSupport.isFeature(
            member.eClass().getEStructuralFeature(ExcludedCommandsSupport.PROPERTY))
                ? ExcludedCommandsSupport.batchError(properties) : null;
        String comboErr = excludedBatchErr == null ? null : ToolResult.error(excludedBatchErr).toJson();
        if (comboErr == null)
        {
            comboErr = FormBatchRules.formTypeExtInfoComboError(member, properties);
        }
        if (comboErr == null)
        {
            comboErr = FormBatchRules.useAlwaysWithRetypeError(properties);
        }
        if (comboErr != null)
        {
            throw new FormValidationException(comboErr);
        }
    }

    /**
     * Validates ONE form-member property and pairs the resulting {@link PreparedChange} with the
     * receiver it must be applied to. The receiver is decided reflectively: a DIRECT feature of the
     * member stays on the member; a property that lives on the member's nested {@code <extInfo>} (a
     * layout / kind-specific sub-object) is flagged {@code onExtInfo} so the caller routes the
     * {@code eSet} to the extInfo holder. The change is BUILT against the same extInfo the receiver was
     * chosen from (so the enum / boolean / ... value is coerced to the correct feature); an invalid
     * value throws {@link FormValidationException} BEFORE any mutation.
     */
    private HolderChange prepareFormMemberChange(MetadataScope scope, Version version, EObject member,
        JsonObject prop, MdNameNormalizer.Report normReport)
    {
        String property = asString(prop.get("name"));
        if (FormChoiceParameters.isProperty(property))
        {
            try
            {
                FormChoiceParameters.requireInputField(member, property);
            }
            catch (IllegalArgumentException e)
            {
                throw new FormValidationException(ToolResult.error(e.getMessage()).toJson());
            }
        }
        if (DATA_PATH.equalsIgnoreCase(property))
        {
            return prepareDataPath(member, prop.get(KEY_VALUE));
        }
        JsonObject normProp = normalizeFormProperty(member, prop);
        FormBindingRules.validateRetypeBindings(member, normProp);
        FormHolder holder = FormPropertyReceiver.resolveFormHolder(member, asString(normProp.get("name"))); //$NON-NLS-1$
        List<PreparedChange> built = new ArrayList<>();
        // The extension-adopt hint (issue #262) is scoped to the mdclass 'type' property path
        // (validateAndPrepare, which threads the project's extension status through); a form member's
        // 'type' is a platform-type classifier (group/field/decoration kind), never a metadata reference,
        // so there is no unresolved-reference case here to hint. `project` is null: a form member is
        // never a ScheduledJob / EventSubscription, so validateMethodReference never dereferences it.
        String pErr = prepare(PrepareContext.forFormMember(scope, version, service::buildTypeDescription), member, holder.classifyExtInfo, normProp,
            built, normReport, false);
        if (pErr != null)
        {
            throw new FormValidationException(pErr);
        }
        // prepare() appends exactly one change on success.
        return new HolderChange(holder.onExtInfo, built.get(0));
    }

    private static HolderChange prepareDataPath(EObject member, JsonElement value)
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
        {
            throw new FormValidationException(ToolResult.error(
                "'dataPath' takes a non-empty string naming a form attribute or its field/collection path.") //$NON-NLS-1$
                .toJson());
        }
        FormElementWriter.DataPathPlan plan =
            FormDataPathPlanner.planDataPathChange(formOf(member), member, value.getAsString());
        if (plan.error() != null)
        {
            throw new FormValidationException(ToolResult.error(plan.error()).toJson());
        }
        return new HolderChange(false, MetadataFormChanges.formDataPath(
            member.eClass().getEStructuralFeature(DATA_PATH), plan));
    }

    /**
     * Refuses the structural form property a client must not set as a value: {@code id} (the
     * form-wide-unique item id is allocated automatically). The {@code name} (rename) property is
     * already refused by {@link #prepare}. Returns a JSON error to reject, or {@code null} to allow.
     */
    private static String guardFormProperty(JsonObject prop)
    {
        String name = asString(prop.get("name")); //$NON-NLS-1$
        if (FormItemExtInfo.isAllocatedId(name)) //$NON-NLS-1$
        {
            return ToolResult.error("The form item 'id' is allocated automatically and must stay " //$NON-NLS-1$
                + "form-wide unique - it cannot be set.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Maps the friendly {@code type} alias to a form attribute's real {@code valueType} feature so a
     * form attribute's data type is set with the same {@code {name:'type', value:{types:[...]}}} shape
     * mdclass attributes use. Returns the original prop unchanged when no alias applies.
     */
    static JsonObject normalizeFormProperty(EObject member, JsonObject prop)
    {
        String name = asString(prop.get("name")); //$NON-NLS-1$
        if ("type".equalsIgnoreCase(name) //$NON-NLS-1$
            && member.eClass().getEStructuralFeature("type") == null //$NON-NLS-1$
            && member.eClass().getEStructuralFeature(ModifyMetadataService.PROP_VALUE_TYPE) != null)
        {
            JsonObject copy = prop.deepCopy();
            copy.addProperty("name", ModifyMetadataService.PROP_VALUE_TYPE); //$NON-NLS-1$
            return copy;
        }
        return prop;
    }

    // ---- helpers --------------------------------------------------------------------------------

    /**
     * A {@link PreparedChange} paired with WHERE it must be applied: {@code onExtInfo == false} targets
     * the form member itself (a direct feature); {@code onExtInfo == true} targets the member's nested
     * {@code <extInfo>} holder (a layout / kind-specific property - a UsualGroup's grouping / united /
     * ... live under {@code <extInfo>}). Threading the receiver per property lets a mixed direct +
     * extInfo batch apply each change to the correct EObject inside the one form write transaction.
     */
    public static final class HolderChange
    {
        final boolean onExtInfo;
        final PreparedChange change;

        public HolderChange(boolean onExtInfo, PreparedChange change)
        {
            this.onExtInfo = onExtInfo;
            this.change = change;
        }

        /** @return the prepared change (package-visible for tests) */
        public PreparedChange change()
        {
            return change;
        }
    }
}
