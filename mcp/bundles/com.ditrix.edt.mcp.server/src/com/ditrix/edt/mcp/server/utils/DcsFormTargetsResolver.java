/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTargetIdentity.captureForm;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.carrierFqn;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.ownTopFqn;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.putId;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.singleReference;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.typeName;
import static com.ditrix.edt.mcp.server.utils.DcsTargetResolver.notDynamicListMessage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.DcsTargetIdentity.RootIdentity;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.BmRole;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.ExportRole;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.ExportTarget;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.Failure;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.FailureCode;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.Resolution;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.RootClassification;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.Target;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.form.model.Form;

/** Resolves managed form and dynamic list DCS targets in rollback transactions. */
final class DcsFormTargetsResolver
{
    private DcsFormTargetsResolver() { }

    private static final String ECLASS_DYNAMIC_LIST_EXT_INFO = "DynamicListExtInfo"; //$NON-NLS-1$
    private static final String FEATURE_EXT_INFO = "extInfo"; //$NON-NLS-1$
    private static final String FEATURE_LIST_SETTINGS = "listSettings"; //$NON-NLS-1$
    static Resolution resolveDynamicList(ProjectContext.ConfigurationResult context,
        IBmModel bmModel, DcsAddress address, RootClassification classification,
        boolean allowPlainDynamicList)
    {
        // Resolve the FORM through the form-aware resolver, the same one FormElementWriter.resolveForEdit
        // uses - not the generic MetadataNodeResolver. A managed form is addressed as
        // 'Type.Object.Form.Name' (or 'CommonForm.Name'), a shape the generic node resolver does not
        // walk, so using it here made every dynamic-list root report "not found" for a form that
        // modify_metadata could resolve perfectly well.
        RootIdentity identity = captureForm(context, classification.normalizedRoot,
            classification.formMemberRef.formPath);
        if (identity.failure() != null) return Resolution.failure(identity.failure());
        long mdFormBmId = identity.objectId();
        DynamicListInspection inspection = BmTransactions.executeAndRollback(bmModel,
            "ResolveDynamicListDcs", (tx, monitor) -> //$NON-NLS-1$
                inspectAttribute(tx.getObjectById(mdFormBmId), classification, allowPlainDynamicList));
        if (inspection.failure != null)
        {
            return Resolution.failure(inspection.failure);
        }

        EnumMap<BmRole, Long> ids = new EnumMap<>(BmRole.class);
        ids.put(BmRole.MD_FORM, mdFormBmId);
        inspection.copyIdsTo(ids);
        List<ExportTarget> exports = new ArrayList<>();
        exports.add(new ExportTarget(ExportRole.FORM_CONTENT, inspection.formContentFqn));
        exports.add(new ExportTarget(ExportRole.DYNAMIC_LIST_SETTINGS, inspection.settingsCarrierFqn));
        return Resolution.success(new Target(address, classification.normalizedRoot,
            TargetKind.DYNAMIC_LIST, ids, exports, classification.formMemberRef));
    }

    private static DynamicListInspection inspectAttribute(EObject txMdForm, RootClassification classification,
        boolean allowPlainDynamicList)
    {
        if (txMdForm == null)
        {
            return DynamicListInspection.failed(new Failure(FailureCode.TRANSACTION_TARGET_MISSING,
                classification.normalizedRoot, null,
                "Form for dynamic-list target '" + classification.normalizedRoot //$NON-NLS-1$
                    + "' disappeared before it could be read. Re-run dcs action=get.")); //$NON-NLS-1$
        }
        EObject form = FormElementWriter.getEditableForm(txMdForm);
        if (form == null)
        {
            return DynamicListInspection.failed(new Failure(FailureCode.FORM_CONTENT_UNAVAILABLE,
                classification.normalizedRoot, null,
                "Form for dynamic-list target '" + classification.normalizedRoot //$NON-NLS-1$
                    + "' has no editable managed-form content. Open and save it in the form designer, " //$NON-NLS-1$
                    + "then retry.")); //$NON-NLS-1$
        }
        EObject attribute = FormMemberLookup.resolveFormMember(form, classification.formMemberRef);
        if (attribute == null)
        {
            return DynamicListInspection.failed(new Failure(FailureCode.TARGET_NOT_FOUND,
                classification.normalizedRoot, null,
                "Form attribute '" + classification.normalizedRoot //$NON-NLS-1$
                    + "' was not found. Verify its programmatic Name with get_metadata_details.")); //$NON-NLS-1$
        }
        return inspectSettings(form, attribute, classification, allowPlainDynamicList);
    }

    private static DynamicListInspection inspectSettings(EObject form, EObject attribute,
        RootClassification classification, boolean allowPlainDynamicList)
    {
        EObject extInfo = singleReference(attribute, FEATURE_EXT_INFO);
        String actual = extInfo == null ? "none" : extInfo.eClass().getName(); //$NON-NLS-1$
        if (extInfo == null || !ECLASS_DYNAMIC_LIST_EXT_INFO.equals(actual))
        {
            if (allowPlainDynamicList)
            {
                return inspectDynamicList(form, attribute, null, null,
                    classification.normalizedRoot);
            }
            return DynamicListInspection.failed(new Failure(FailureCode.NOT_DYNAMIC_LIST,
                classification.normalizedRoot, actual,
                notDynamicListMessage(classification.normalizedRoot, actual)));
        }
        EObject settings = singleReference(extInfo, FEATURE_LIST_SETTINGS);
        if (settings != null && !(settings instanceof DataCompositionSettings))
        {
            String settingsType = typeName(settings);
            return DynamicListInspection.failed(new Failure(FailureCode.WRONG_TARGET_TYPE,
                classification.normalizedRoot, settingsType,
                "Dynamic-list settings for '" + classification.normalizedRoot + "' are '" //$NON-NLS-1$ //$NON-NLS-2$
                    + settingsType + "', not DataCompositionSettings. Re-save the form in EDT, " //$NON-NLS-1$
                    + "then retry.")); //$NON-NLS-1$
        }
        return inspectDynamicList(form, attribute, extInfo, settings,
            classification.normalizedRoot);
    }

    static Resolution resolveForm(ProjectContext.ConfigurationResult context,
        IBmModel bmModel, DcsAddress address, RootClassification classification)
    {
        String formPath = FormMemberAddress.parseFormPath(classification.normalizedRoot);
        RootIdentity identity = captureForm(context, classification.normalizedRoot, formPath);
        if (identity.failure() != null) return Resolution.failure(identity.failure());
        long mdFormBmId = identity.objectId();
        FormInspection inspection = BmTransactions.executeAndRollback(bmModel,
            "ResolveFormConditionalAppearance", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txMdForm = tx.getObjectById(mdFormBmId);
            EObject content = txMdForm == null ? null : FormElementWriter.getEditableForm(txMdForm);
            if (!(content instanceof Form))
            {
                return FormInspection.failed(new Failure(FailureCode.FORM_CONTENT_UNAVAILABLE,
                    classification.normalizedRoot, typeName(content),
                    "Form '" + classification.normalizedRoot //$NON-NLS-1$
                        + "' has no editable managed-form content. Open and save it in the form " //$NON-NLS-1$
                        + "designer, then retry.")); //$NON-NLS-1$
            }
            String contentFqn = ownTopFqn(content);
            if (contentFqn == null)
            {
                return FormInspection.failed(new Failure(FailureCode.BM_OBJECT_UNAVAILABLE,
                    classification.normalizedRoot, typeName(content),
                    "Editable content Form for '" + classification.normalizedRoot //$NON-NLS-1$
                        + "' has no top-object FQN to export. Re-open and save the form, then retry.")); //$NON-NLS-1$
            }
            return FormInspection.success(contentFqn);
        });
        if (inspection.failure != null) return Resolution.failure(inspection.failure);

        EnumMap<BmRole, Long> ids = new EnumMap<>(BmRole.class);
        ids.put(BmRole.MD_FORM, mdFormBmId);
        List<ExportTarget> exports = Collections.singletonList(
            new ExportTarget(ExportRole.FORM_CONTENT, inspection.formContentFqn));
        return Resolution.success(new Target(address, classification.normalizedRoot,
            TargetKind.FORM, ids, exports, null));
    }

    private static DynamicListInspection inspectDynamicList(EObject form, EObject attribute,
        EObject extInfo, EObject settings, String fqn)
    {
        DynamicListInspection result = new DynamicListInspection();
        putId(result.ids, BmRole.FORM_CONTENT, form);
        putId(result.ids, BmRole.FORM_ATTRIBUTE, attribute);
        putId(result.ids, BmRole.DYNAMIC_LIST_EXT_INFO, extInfo);
        putId(result.ids, BmRole.LIST_SETTINGS, settings);

        result.formContentFqn = ownTopFqn(form);
        if (result.formContentFqn == null)
        {
            result.failure = new Failure(FailureCode.BM_OBJECT_UNAVAILABLE, fqn, typeName(form),
                "Editable content Form for '" + fqn + "' has no top-object FQN to export. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Re-open and save the form in EDT, then retry."); //$NON-NLS-1$
            return result;
        }
        // The list settings are an @ExternalProperty sub-resource, NOT a BM top object of their own, so
        // asking them for an FQN throws ("attached BM objects only"). What actually drains
        // Attributes/<Name>/ExtInfo/ListSettings.dcss is exporting the content FORM, so fall back to it
        // rather than losing the export.
        String carrier = settings == null ? null : carrierFqn(settings);
        result.settingsCarrierFqn = carrier != null ? carrier : result.formContentFqn;
        return result;
    }

    private static final class FormInspection
    {
        final String formContentFqn;
        final Failure failure;

        private FormInspection(String formContentFqn, Failure failure)
        {
            this.formContentFqn = formContentFqn;
            this.failure = failure;
        }

        static FormInspection success(String fqn)
        {
            return new FormInspection(fqn, null);
        }

        static FormInspection failed(Failure failure)
        {
            return new FormInspection(null, failure);
        }
    }
    private static final class DynamicListInspection
    {
        final EnumMap<BmRole, Long> ids = new EnumMap<>(BmRole.class);
        Failure failure;
        String formContentFqn;
        String settingsCarrierFqn;

        static DynamicListInspection failed(Failure failure)
        {
            DynamicListInspection result = new DynamicListInspection();
            result.failure = failure;
            return result;
        }

        void copyIdsTo(Map<BmRole, Long> destination)
        {
            destination.putAll(ids);
        }
    }
}
