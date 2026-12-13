/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTargetIdentity.captureRoot;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.ownTopFqn;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.putId;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.typeName;
import static com.ditrix.edt.mcp.server.utils.DcsTargetResolver.nonDcsTemplateMessage;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EcorePackage;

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
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;

/** Inspects a report schema or template inside a rollback transaction. */
final class DcsSchemaTargetsResolver
{
    private DcsSchemaTargetsResolver() { }

    static Resolution resolveReport(ProjectContext.ConfigurationResult context,
        IBmModel bmModel, DcsAddress address, RootClassification classification)
    {
        String ownerType = DcsMainSchemaOwner.expectedType(classification.normalizedRoot);
        RootIdentity identity = captureRoot(context, classification, true);
        if (identity.failure() != null) return Resolution.failure(identity.failure());
        long reportBmId = identity.objectId();
        String ownerFqn = identity.ownerFqn();
        DcsInspection inspection = BmTransactions.executeAndRollback(bmModel,
            "ResolveReportMainDcs", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txObject = tx.getObjectById(reportBmId);
            if (!DcsMainSchemaOwner.supports(txObject))
            {
                return DcsInspection.failed(new Failure(FailureCode.TRANSACTION_TARGET_MISSING,
                    classification.normalizedRoot, typeName(txObject),
                    ownerType + " '" + classification.normalizedRoot //$NON-NLS-1$
                        + "' disappeared before its DCS " //$NON-NLS-1$
                        + "could be read. Re-run dcs action=get.")); //$NON-NLS-1$
            }
            BasicTemplate template = DcsMainSchemaOwner.get(txObject);
            return template == null ? DcsInspection.empty() : inspectTemplate(template,
                classification.normalizedRoot);
        });
        if (inspection.failure != null)
        {
            return Resolution.failure(inspection.failure);
        }

        EnumMap<BmRole, Long> ids = new EnumMap<>(BmRole.class);
        ids.put(BmRole.ROOT_OWNER, reportBmId);
        inspection.copyIdsTo(ids);
        List<ExportTarget> exports = dcsExports(ownerFqn, inspection.contentFqn);
        return Resolution.success(new Target(address, classification.normalizedRoot,
            TargetKind.REPORT_MAIN_DCS, ids, exports, null));
    }

    static Resolution resolveTemplate(ProjectContext.ConfigurationResult context,
        IBmModel bmModel, DcsAddress address, RootClassification classification)
    {
        RootIdentity identity = captureRoot(context, classification, false);
        if (identity.failure() != null) return Resolution.failure(identity.failure());
        long templateBmId = identity.objectId();
        String ownerFqn = identity.ownerFqn();
        DcsInspection inspection = BmTransactions.executeAndRollback(bmModel,
            "ResolveTemplateDcs", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txObject = tx.getObjectById(templateBmId);
            if (!(txObject instanceof BasicTemplate))
            {
                return DcsInspection.failed(new Failure(FailureCode.TRANSACTION_TARGET_MISSING,
                    classification.normalizedRoot, typeName(txObject),
                    "Template '" + classification.normalizedRoot + "' disappeared before its content " //$NON-NLS-1$ //$NON-NLS-2$
                        + "could be read. Re-run dcs action=get.")); //$NON-NLS-1$
            }
            return inspectTemplate((BasicTemplate)txObject, classification.normalizedRoot);
        });
        if (inspection.failure != null)
        {
            return Resolution.failure(inspection.failure);
        }

        EnumMap<BmRole, Long> ids = new EnumMap<>(BmRole.class);
        ids.put(BmRole.ROOT_OWNER, identity.ownerId());
        ids.put(BmRole.TEMPLATE, templateBmId);
        inspection.copyIdsTo(ids);
        return Resolution.success(new Target(address, classification.normalizedRoot,
            classification.kind, ids, dcsExports(ownerFqn, inspection.contentFqn), null));
    }

    private static DcsInspection inspectTemplate(BasicTemplate template, String fqn)
    {
        boolean declaresDcs = template.getTemplateType() == TemplateType.DATA_COMPOSITION_SCHEMA;
        EObject content = templateContent(template, declaresDcs);
        if (content != null && !(content instanceof DataCompositionSchema))
        {
            String actual = typeName(content);
            return DcsInspection.failed(new Failure(FailureCode.WRONG_TARGET_TYPE, fqn, actual,
                nonDcsTemplateMessage(fqn, actual)));
        }
        if (content == null && !declaresDcs)
        {
            String declared = template.getTemplateType() == null
                ? "no content; declared template type is unset" //$NON-NLS-1$
                : "no content; declared template type is " + template.getTemplateType().getName(); //$NON-NLS-1$
            return DcsInspection.failed(new Failure(FailureCode.WRONG_TARGET_TYPE, fqn, declared,
                nonDcsTemplateMessage(fqn, declared)));
        }

        DcsInspection result = new DcsInspection();
        putId(result.ids, BmRole.TEMPLATE, template);
        if (content != null)
        {
            putId(result.ids, BmRole.DCS_CONTENT, content);
            result.contentFqn = ownTopFqn(content);
        }
        return result;
    }

    private static EObject templateContent(BasicTemplate template, boolean declaresDcs)
    {
        EObject content = template.getTemplate();
        // A template DECLARED as a DCS whose .dcs resource has not been materialized yet does NOT
        // answer getTemplate() with null - it answers with an unresolved placeholder whose eClass
        // degrades to the bare EObject. That is an EMPTY schema awaiting its first write, not wrong
        // content, so it is normalized to "absent" here; the declared type is what makes this safe,
        // so a SpreadsheetDocument print form still reports its real content type below.
        if (content != null && !(content instanceof DataCompositionSchema) && declaresDcs
            && (content.eIsProxy() || content.eClass() == EcorePackage.Literals.EOBJECT))
        {
            content = null;
        }
        return content;
    }

    private static List<ExportTarget> dcsExports(String ownerFqn, String contentFqn)
    {
        List<ExportTarget> exports = new ArrayList<>();
        exports.add(new ExportTarget(ExportRole.OWNER_TOP_OBJECT, ownerFqn));
        exports.add(new ExportTarget(ExportRole.DCS_CONTENT, contentFqn));
        return exports;
    }

    private static final class DcsInspection
    {
        final EnumMap<BmRole, Long> ids = new EnumMap<>(BmRole.class);
        Failure failure;
        String contentFqn;

        static DcsInspection empty()
        {
            return new DcsInspection();
        }

        static DcsInspection failed(Failure failure)
        {
            DcsInspection result = new DcsInspection();
            result.failure = failure;
            return result;
        }

        void copyIdsTo(Map<BmRole, Long> destination)
        {
            destination.putAll(ids);
        }
    }
}
