/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTargetRootKinds.classifyForm;
import static com.ditrix.edt.mcp.server.utils.DcsTargetRootKinds.isNestedKind;
import static com.ditrix.edt.mcp.server.utils.DcsTargetRootKinds.unsupportedRootMessage;
import static com.ditrix.edt.mcp.server.utils.DcsFormTargetsResolver.resolveDynamicList;
import static com.ditrix.edt.mcp.server.utils.DcsFormTargetsResolver.resolveForm;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargetsResolver.resolveReport;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargetsResolver.resolveTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.bm.integration.IBmModel;

/**
 * Resolves the DCS root forms to transaction-stable BM ids and their persistence targets. Metadata
 * and form navigation stays in the shared resolvers; no workspace path or configuration tree is
 * traversed here by hand.
 *
 * <p>The caller first resolves the project with {@link ProjectContext#resolveMetadataRoot(String)} and
 * resolves its BM model, returning either shared failure before calling this class. Model objects never
 * escape this resolver: the result contains ids, canonical FQNs and the parsed form-member reference that
 * a later transaction uses to re-fetch the live object.</p>
 */
public final class DcsTargetResolver
{

    private DcsTargetResolver()
    {
        // utility class
    }

    /** The metadata/form root shape selected by the FQN. */
    public enum TargetKind
    {
        REPORT_MAIN_DCS,
        COMMON_TEMPLATE,
        OWNED_TEMPLATE,
        FORM,
        DYNAMIC_LIST
    }

    /** Named transaction roles for BM ids returned by a successful resolution. */
    public enum BmRole
    {
        ROOT_OWNER,
        TEMPLATE,
        DCS_CONTENT,
        MD_FORM,
        FORM_CONTENT,
        FORM_ATTRIBUTE,
        DYNAMIC_LIST_EXT_INFO,
        LIST_SETTINGS
    }

    /**
     * Semantic force-export roles. A role is present even when its resource does not exist yet and its
     * FQN is therefore {@code null}; a write that creates that resource must fill the FQN inside its
     * transaction before submitting exports.
     */
    public enum ExportRole
    {
        OWNER_TOP_OBJECT,
        DCS_CONTENT,
        FORM_CONTENT,
        DYNAMIC_LIST_SETTINGS
    }

    /** Stable category for a structured resolution failure. */
    public enum FailureCode
    {
        INVALID_CONTEXT,
        UNSUPPORTED_ROOT,
        TARGET_NOT_FOUND,
        WRONG_TARGET_TYPE,
        BM_OBJECT_UNAVAILABLE,
        TRANSACTION_TARGET_MISSING,
        FORM_CONTENT_UNAVAILABLE,
        NOT_DYNAMIC_LIST,
        RESOLUTION_FAILED
    }

    /**
     * Resolves an address root. {@code projectContext} must be the successful result of
     * {@link ProjectContext#resolveMetadataRoot(String)}; this method does not repeat project resolution.
     * Reads of {@link BasicTemplate#getTemplate()} run only in
     * {@link BmTransactions#executeAndRollback(IBmModel, String, BmTransactions.BmOperation)} because the
     * getter lazily materializes the external resource.
     *
     * @param projectContext successful shared project/root resolution
     * @param bmModel the project's resolved BM model
     * @param address parsed DCS address
     * @return a target or a structured actionable failure
     */
    public static Resolution resolve(ProjectContext.ConfigurationResult projectContext,
        IBmModel bmModel, DcsAddress address)
    {
        return resolve(projectContext, bmModel, address, false);
    }

    /**
     * Write resolution variant that also accepts a plain form attribute. The caller must run the
     * existing destructive dynamic-list conversion preflight and consent gate before mutating it.
     */
    public static Resolution resolveForWrite(ProjectContext.ConfigurationResult projectContext,
        IBmModel bmModel, DcsAddress address)
    {
        return resolve(projectContext, bmModel, address, true);
    }

    private static Resolution resolve(ProjectContext.ConfigurationResult projectContext,
        IBmModel bmModel, DcsAddress address, boolean allowPlainDynamicList)
    {
        RootClassification classification = classifyRoot(address);
        if (!classification.isSuccess())
        {
            return Resolution.failure(classification.failure);
        }
        if (projectContext == null || !projectContext.ok() || projectContext.project() == null
            || projectContext.scope() == null)
        {
            return failure(FailureCode.INVALID_CONTEXT, classification.normalizedRoot, null,
                "DCS target '" + classification.normalizedRoot + "' cannot be resolved without a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "successful ProjectContext.resolveMetadataRoot result. Return the project-resolution " //$NON-NLS-1$
                    + "error before resolving the DCS target."); //$NON-NLS-1$
        }
        if (bmModel == null)
        {
            return failure(FailureCode.BM_OBJECT_UNAVAILABLE, classification.normalizedRoot, null,
                "BM model is not available for DCS target '" + classification.normalizedRoot //$NON-NLS-1$
                    + "'. Wait for EDT to finish opening the project, then retry."); //$NON-NLS-1$
        }

        return resolveClassified(projectContext, bmModel, address, allowPlainDynamicList, classification);
    }

    private static Resolution resolveClassified(ProjectContext.ConfigurationResult projectContext,
        IBmModel bmModel, DcsAddress address, boolean allowPlainDynamicList, RootClassification classification)
    {
        try
        {
            switch (classification.kind)
            {
                case REPORT_MAIN_DCS:
                    return resolveReport(projectContext, bmModel, address, classification);
                case COMMON_TEMPLATE:
                case OWNED_TEMPLATE:
                    return resolveTemplate(projectContext, bmModel, address, classification);
                case DYNAMIC_LIST:
                    return resolveDynamicList(projectContext, bmModel, address, classification,
                        allowPlainDynamicList);
                case FORM:
                    return resolveForm(projectContext, bmModel, address, classification);
                default:
                    return failure(FailureCode.UNSUPPORTED_ROOT, classification.normalizedRoot, null,
                        unsupportedRootMessage(classification.normalizedRoot));
            }
        }
        catch (RuntimeException e)
        {
            return failure(FailureCode.RESOLUTION_FAILED, classification.normalizedRoot,
                e.getClass().getSimpleName(),
                "Could not resolve DCS target '" + classification.normalizedRoot + "': " //$NON-NLS-1$ //$NON-NLS-2$
                    + messageOf(e) + ". Re-open or clean the project, then retry; if it persists, " //$NON-NLS-1$
                    + "report the target FQN and this message."); //$NON-NLS-1$
        }
    }

    /** Pure root-shape dispatch seam used by the unit test and by {@link #resolve}. */
    static RootClassification classifyRoot(DcsAddress address)
    {
        if (address == null)
        {
            return RootClassification.failed(new Failure(FailureCode.UNSUPPORTED_ROOT, null, null,
                unsupportedRootMessage(null)));
        }
        String normalized = MetadataTypeUtils.normalizeFqn(address.rootFqn());
        String[] parts = normalized.split("\\.", -1); //$NON-NLS-1$
        String englishType = MetadataTypeUtils.toEnglishSingular(parts[0]);

        if (parts.length == 2 && ("Report".equals(englishType) //$NON-NLS-1$
            || "ExternalReport".equals(englishType))) //$NON-NLS-1$
        {
            return RootClassification.success(TargetKind.REPORT_MAIN_DCS, normalized, null);
        }
        if (parts.length == 2 && "CommonTemplate".equals(englishType)) //$NON-NLS-1$
        {
            return RootClassification.success(TargetKind.COMMON_TEMPLATE, normalized, null);
        }
        if (parts.length == 4 && isNestedKind(parts[2], "Template")) //$NON-NLS-1$
        {
            return RootClassification.success(TargetKind.OWNED_TEMPLATE, normalized, null);
        }

        return classifyForm(normalized);
    }

    /** Pure mapping that makes every root kind's required persistence targets explicit. */
    static List<ExportRole> requiredExportRoles(TargetKind kind)
    {
        if (kind == TargetKind.FORM)
        {
            return Collections.singletonList(ExportRole.FORM_CONTENT);
        }
        if (kind == TargetKind.DYNAMIC_LIST)
        {
            List<ExportRole> roles = new ArrayList<>();
            roles.add(ExportRole.FORM_CONTENT);
            roles.add(ExportRole.DYNAMIC_LIST_SETTINGS);
            return Collections.unmodifiableList(roles);
        }
        if (kind == TargetKind.REPORT_MAIN_DCS || kind == TargetKind.COMMON_TEMPLATE
            || kind == TargetKind.OWNED_TEMPLATE)
        {
            List<ExportRole> roles = new ArrayList<>();
            roles.add(ExportRole.OWNER_TOP_OBJECT);
            roles.add(ExportRole.DCS_CONTENT);
            return Collections.unmodifiableList(roles);
        }
        return Collections.emptyList();
    }

    /** Pure actionable error for a template whose external content is not a DCS. */
    static String nonDcsTemplateMessage(String fqn, String actualType)
    {
        return "Template '" + fqn + "' contains '" + actualType //$NON-NLS-1$ //$NON-NLS-2$
            + "', not a DataCompositionSchema. Address a DATA_COMPOSITION_SCHEMA template; " //$NON-NLS-1$
            + "for SpreadsheetDocument content use template_content(method='modify') instead."; //$NON-NLS-1$
    }

    /** Pure actionable error for an attribute whose ext-info is not a dynamic list. */
    static String notDynamicListMessage(String fqn, String actualType)
    {
        return "Form attribute '" + fqn + "' is not a dynamic list (its extInfo is '" //$NON-NLS-1$ //$NON-NLS-2$
            + actualType + "'). Address an attribute whose value type is DynamicList and whose " //$NON-NLS-1$
            + "extInfo is DynamicListExtInfo."; //$NON-NLS-1$
    }

    static Resolution failure(FailureCode code, String fqn, String actualType, String message)
    {
        return Resolution.failure(new Failure(code, fqn, actualType, message));
    }

    private static String messageOf(RuntimeException error)
    {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }

    /** Successful target or structured failure; neither branch throws across the utility boundary. */
    public static final class Resolution
    {
        private final Target target;
        private final Failure failure;

        private Resolution(Target target, Failure failure)
        {
            this.target = target;
            this.failure = failure;
        }

        static Resolution success(Target target)
        {
            return new Resolution(target, null);
        }

        static Resolution failure(Failure failure)
        {
            return new Resolution(null, failure);
        }

        /** @return whether a target resolved */
        public boolean isSuccess()
        {
            return target != null;
        }

        /** @return the resolved descriptor, or {@code null} on failure */
        public Target target()
        {
            return target;
        }

        /** @return the structured failure, or {@code null} on success */
        public Failure failure()
        {
            return failure;
        }
    }

    /** Transaction-stable descriptor of a resolved root. */
    public static final class Target
    {
        private final DcsAddress address;
        private final String normalizedRootFqn;
        private final TargetKind kind;
        private final Map<BmRole, Long> bmIds;
        private final List<ExportTarget> exportTargets;
        private final FormElementWriter.FormMemberRef formMemberRef;

        Target(DcsAddress address, String normalizedRootFqn, TargetKind kind,
            Map<BmRole, Long> bmIds, List<ExportTarget> exportTargets,
            FormElementWriter.FormMemberRef formMemberRef)
        {
            this.address = address;
            this.normalizedRootFqn = normalizedRootFqn;
            this.kind = kind;
            this.bmIds = Collections.unmodifiableMap(new EnumMap<>(bmIds));
            this.exportTargets = Collections.unmodifiableList(new ArrayList<>(exportTargets));
            this.formMemberRef = formMemberRef;
        }

        public DcsAddress address()
        {
            return address;
        }

        public String normalizedRootFqn()
        {
            return normalizedRootFqn;
        }

        public TargetKind kind()
        {
            return kind;
        }

        public Map<BmRole, Long> bmIds()
        {
            return bmIds;
        }

        public Long bmId(BmRole role)
        {
            return bmIds.get(role);
        }

        public List<ExportTarget> exportTargets()
        {
            return exportTargets;
        }

        /**
         * Existing FQNs to pass to {@link BmTransactions#forceExportToDisk}, in stable order and
         * without duplicates. A write that materializes a currently-null export role must append its
         * in-transaction FQN before calling the exporter.
         */
        public List<String> forceExportFqns()
        {
            LinkedHashSet<String> fqns = new LinkedHashSet<>();
            for (ExportTarget target : exportTargets)
            {
                if (target.fqn != null && !target.fqn.isEmpty())
                {
                    fqns.add(target.fqn);
                }
            }
            return Collections.unmodifiableList(new ArrayList<>(fqns));
        }

        public FormElementWriter.FormMemberRef formMemberRef()
        {
            return formMemberRef;
        }

        /** Form path in the shape accepted by {@link FormElementWriter#resolveForEdit}. */
        public String formPath()
        {
            return formMemberRef == null ? FormMemberAddress.parseFormPath(normalizedRootFqn)
                : formMemberRef.formPath;
        }
    }

    /** One required persistence role and the currently resolved carrier FQN. */
    public static final class ExportTarget
    {
        private final ExportRole role;
        private final String fqn;

        ExportTarget(ExportRole role, String fqn)
        {
            this.role = role;
            this.fqn = fqn;
        }

        public ExportRole role()
        {
            return role;
        }

        /** @return current carrier FQN, or {@code null} when the write must materialize it */
        public String fqn()
        {
            return fqn;
        }
    }

    /** Structured failure for the future tool layer to wrap with {@code ToolResult.error(message)}. */
    public static final class Failure
    {
        private final FailureCode code;
        private final String fqn;
        private final String actualType;
        private final String message;

        Failure(FailureCode code, String fqn, String actualType, String message)
        {
            this.code = code;
            this.fqn = fqn;
            this.actualType = actualType;
            this.message = message;
        }

        public FailureCode code()
        {
            return code;
        }

        public String fqn()
        {
            return fqn;
        }

        public String actualType()
        {
            return actualType;
        }

        public String message()
        {
            return message;
        }
    }

    static final class RootClassification
    {
        final TargetKind kind;
        final String normalizedRoot;
        final FormElementWriter.FormMemberRef formMemberRef;
        final Failure failure;

        private RootClassification(TargetKind kind, String normalizedRoot,
            FormElementWriter.FormMemberRef formMemberRef, Failure failure)
        {
            this.kind = kind;
            this.normalizedRoot = normalizedRoot;
            this.formMemberRef = formMemberRef;
            this.failure = failure;
        }

        static RootClassification success(TargetKind kind, String normalizedRoot,
            FormElementWriter.FormMemberRef formMemberRef)
        {
            return new RootClassification(kind, normalizedRoot, formMemberRef, null);
        }

        static RootClassification failed(Failure failure)
        {
            return new RootClassification(null, failure.fqn(), null, failure);
        }

        boolean isSuccess()
        {
            return kind != null;
        }
    }
}
