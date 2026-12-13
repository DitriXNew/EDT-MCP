/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldUseRestriction;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/**
 * Adapts node-addressed {@code dcs} mutations to the shared bulk {@link DcsWriter}. The adapter is
 * read-only until {@link DcsWriter#apply}: it resolves natural keys, enforces update/upsert semantics,
 * and fills only the legacy writer's required members from the current model. Thus the complete
 * request is validated before the first schema mutation.
 */
public final class DcsSchemaWriter
{
    static final String ACTION_UPSERT = "upsert"; //$NON-NLS-1$
    static final String ACTION_UPDATE = "update"; //$NON-NLS-1$
    static final String ACTION_REPLACE = "replace"; //$NON-NLS-1$
    static final String ACTION_REMOVE = "remove"; //$NON-NLS-1$

    static final String TYPE_SCHEMA = "schema"; //$NON-NLS-1$
    static final String TYPE_DATA_SOURCE = "dataSource"; //$NON-NLS-1$
    static final String TYPE_DATA_SET = "dataSet"; //$NON-NLS-1$
    static final String TYPE_FIELD = "field"; //$NON-NLS-1$
    static final String TYPE_FIELD_FOLDER = "fieldFolder"; //$NON-NLS-1$
    static final String TYPE_PARAMETER = "parameter"; //$NON-NLS-1$
    static final String TYPE_CALCULATED_FIELD = "calculatedField"; //$NON-NLS-1$
    static final String TYPE_TOTAL_FIELD = "totalField"; //$NON-NLS-1$

    static final String KEY_NAME = "name"; //$NON-NLS-1$
    static final String KEY_DATA_PATH = "dataPath"; //$NON-NLS-1$
    static final String KEY_QUERY = "query"; //$NON-NLS-1$
    static final String KEY_DATA_SOURCE = "dataSource"; //$NON-NLS-1$
    static final String KEY_AUTO_FILL = "autoFillFields"; //$NON-NLS-1$
    static final String KEY_FIELDS = "fields"; //$NON-NLS-1$
    static final String KEY_FIELD = "field"; //$NON-NLS-1$
    static final String KEY_EXPRESSION = "expression"; //$NON-NLS-1$
    static final String KEY_TYPE = "type"; //$NON-NLS-1$
    static final String KEY_OBJECT_NAME = "objectName"; //$NON-NLS-1$
    static final String KEY_ITEMS = "items"; //$NON-NLS-1$
    static final String KEY_KIND = "kind"; //$NON-NLS-1$
    static final String KEY_USE_RESTRICTION = "useRestriction"; //$NON-NLS-1$
    static final String KIND_FIELD = "field"; //$NON-NLS-1$
    static final String KIND_FOLDER = "folder"; //$NON-NLS-1$
    static final String KEY_DATA_SET_LINKS = "dataSetLinks"; //$NON-NLS-1$

    private DcsSchemaWriter()
    {
        // Utility class
    }

    private static boolean supportedAction(String action)
    {
        return ACTION_UPSERT.equals(action) || ACTION_UPDATE.equals(action)
            || ACTION_REPLACE.equals(action) || ACTION_REMOVE.equals(action);
    }

    /** Pure request preparation, including recursive presentation validation. */
    public static PrepareResult prepare(String action, String type, DcsAddress address, JsonObject body,
        DcsPresentationParser.LanguageContext languages)
    {
        if (!supportedAction(action))
        {
            return PrepareResult.failure("Schema authoring supports action='upsert' or 'update'; got '" //$NON-NLS-1$ //$NON-NLS-2$
                + action + "'. Use upsert, update, replace, or remove."); //$NON-NLS-1$
        }
        if (address == null || body == null && !ACTION_REMOVE.equals(action))
        {
            return PrepareResult.failure("A parsed DCS address and one body object are required. " //$NON-NLS-1$
                + "Pass the target fqn and a body matching type='" + type + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!schemaType(type))
        {
            return PrepareResult.failure("Type '" + type + "' is not authorable in the schema layer. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Use one of: schema, dataSource, dataSet, field, fieldFolder, parameter, calculatedField, " //$NON-NLS-1$
                + "totalField. Use the shared settings writer or dynamic-list writer for their " //$NON-NLS-1$
                + "respective target roots."); //$NON-NLS-1$
        }
        if (ACTION_UPDATE.equals(action) && !DcsSchemaPaths.isExactNode(type, address.segments()))
        {
            return PrepareResult.failure("action='update' requires one existing " + type + " node; '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + address + "' is a root or collection target. Copy an exact '#/...' node address " //$NON-NLS-1$
                + "from dcs action='get', or use action='upsert' with its natural key."); //$NON-NLS-1$
        }
        return PrepareResult.success(new Request(action, type, address,
            body == null ? null : body.deepCopy(), languages));
    }

    /**
     * Performs all model-aware validation and then delegates the only mutation to {@link DcsWriter}.
     * The caller must invoke this inside its single BM write transaction.
     */
    public static Result apply(DataCompositionSchema schema, Request request, DcsWriter.TypeResolver resolver)
    {
        return apply(schema, request, resolver, Version.LATEST, null);
    }

    public static Result apply(DataCompositionSchema schema, Request request,
        DcsWriter.TypeResolver resolver, Version version,
        StyleValueBuilder.NamedColorResolver namedColors)
    {
        return apply(schema, request, resolver, version, namedColors,
            DcsPlatformParameters.catalogues(version, request == null ? null : request.languages,
                DcsSettingsWriter.AppearanceCatalogue.SCHEMA, namedColors));
    }

    /** Reuses the tool's per-mutation catalogue snapshot when both layers are replaced. */
    public static Result apply(DataCompositionSchema schema, Request request,
        DcsWriter.TypeResolver resolver, Version version,
        StyleValueBuilder.NamedColorResolver namedColors, DcsWriterCatalogues catalogues)
    {
        if (schema == null)
        {
            return Result.failure("The DCS schema content is unavailable. Re-open the template and retry."); //$NON-NLS-1$
        }
        String error = requestError(schema, request, catalogues);
        if (error != null) return Result.failure(error);
        if (DcsTemplateWriter.handles(request.type, request.address.segments()))
        {
            // Templates and grouping bindings (#662): planned on the attached schema, committed
            // with minimal list operations so untouched templates keep their objects.
            DcsTemplateWriter.PlanResult planned = DcsTemplateWriter.plan(schema, request.action,
                request.address, request.body, DcsTemplateBody.Context.of(catalogues, request.languages));
            if (!planned.isSuccess()) return Result.failure(planned.error());
            planned.plan().commit(schema);
            return Result.success(null, planned.plan().summary());
        }
        DcsTemplateWriter.PlanResult root = planRootTemplates(schema, request, catalogues);
        if (root != null && !root.isSuccess()) return Result.failure(root.error());
        DcsTemplateWriter.Plan rootTemplates = root == null ? null : root.plan();
        if (onlyTemplateMembers(request, rootTemplates))
        {
            // Only template members: the legacy writer has nothing to apply.
            rootTemplates.commit(schema);
            return Result.success(null, rootTemplates.summary());
        }
        return DcsSchemaMutation.applyGuardedMutation(schema, request, resolver, version, namedColors, rootTemplates);
    }

    private static boolean onlyTemplateMembers(Request request, DcsTemplateWriter.Plan rootTemplates)
    {
        return rootTemplates != null && request.body.size() == 0 && !ACTION_REPLACE.equals(request.action);
    }

    private static String requestError(DataCompositionSchema schema, Request request, DcsWriterCatalogues catalogues)
    {
        String stringError = DcsSchemaPayload.requestStringMembersError(request);
        if (stringError != null) return stringError;
        return ACTION_REPLACE.equals(request.action)
            ? DcsMutationGuard.replaceError(schema, request.address, catalogues) : null;
    }

    /** Extracts template members before the remaining schema payload is validated. */
    private static DcsTemplateWriter.PlanResult planRootTemplates(DataCompositionSchema schema,
        Request request, DcsWriterCatalogues catalogues)
    {
        if (!TYPE_SCHEMA.equals(request.type) || !request.address.segments().isEmpty() || request.body == null)
            return null;
        JsonObject members = DcsTemplateWriter.takeRootMembers(request.body);
        if (members.size() == 0 && !ACTION_REPLACE.equals(request.action)) return null;
        return DcsTemplateWriter.planRoot(schema, request.action, request.address, members,
            DcsTemplateBody.Context.of(catalogues, request.languages));
    }

    /** Returns an actionable error when a complete assembled or imported schema has dangling references. */
    public static String validateAssembledReferences(DataCompositionSchema schema, String rootFqn)
    {
        return DcsSchemaReferences.assembledReferenceError(schema, rootFqn);
    }

    private static boolean schemaType(String type)
    {
        return TYPE_SCHEMA.equals(type) || TYPE_DATA_SOURCE.equals(type) || TYPE_DATA_SET.equals(type)
            || TYPE_FIELD.equals(type) || TYPE_FIELD_FOLDER.equals(type) || TYPE_PARAMETER.equals(type)
            || TYPE_CALCULATED_FIELD.equals(type) || TYPE_TOTAL_FIELD.equals(type);
    }

    /** Immutable request plan. */
    public static final class Request
    {
        final String action;
        final String type;
        final DcsAddress address;
        final JsonObject body;
        final DcsPresentationParser.LanguageContext languages;
        /** Set by renameForUpdate when it actually renamed the addressed node, else null. */
        String renamedTo;

        private Request(String action, String type, DcsAddress address, JsonObject body,
            DcsPresentationParser.LanguageContext languages)
        {
            this.action = action;
            this.type = type;
            this.address = address;
            this.body = body;
            this.languages = languages;
        }
    }

    /** Pure preparation result. */
    public static final class PrepareResult
    {
        private final Request request;
        private final String error;

        private PrepareResult(Request request, String error)
        {
            this.request = request;
            this.error = error;
        }

        private static PrepareResult success(Request request)
        {
            return new PrepareResult(request, null);
        }

        private static PrepareResult failure(String error)
        {
            return new PrepareResult(null, error);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public Request request()
        {
            return request;
        }

        public String error()
        {
            return error;
        }
    }

    /** Mutation result; an error may already be a serialized ToolResult from the shared writer. */
    public static final class Result
    {
        private final DcsWriter.Result applied;
        private final DcsTemplateWriter.Summary templates;
        private final String error;
        private final boolean errorJson;

        private Result(DcsWriter.Result applied, DcsTemplateWriter.Summary templates, String error,
            boolean errorJson)
        {
            this.applied = applied;
            this.templates = templates;
            this.error = error;
            this.errorJson = errorJson;
        }

        static Result success(DcsWriter.Result applied, DcsTemplateWriter.Summary templates)
        {
            return new Result(applied, templates, null, false);
        }

        static Result failure(String error)
        {
            return new Result(null, null, error, false);
        }

        static Result failureJson(String error)
        {
            return new Result(null, null, error, true);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public DcsWriter.Result applied()
        {
            return applied;
        }

        /** What the call did to templates and grouping bindings, or {@code null} when it wrote none. */
        public DcsTemplateWriter.Summary templates()
        {
            return templates;
        }

        public String error()
        {
            return error;
        }

        public boolean isErrorJson()
        {
            return errorJson;
        }
    }

    static final class PayloadResult
    {
        final JsonObject payload;
        final String error;

        private PayloadResult(JsonObject payload, String error)
        {
            this.payload = payload;
            this.error = error;
        }

        static PayloadResult success(JsonObject payload)
        {
            return new PayloadResult(payload, null);
        }

        static PayloadResult failure(String error)
        {
            return new PayloadResult(null, error);
        }
    }

    static final class FolderPlanResult
    {
        final JsonObject payload;
        final List<FolderSpec> folders;
        final String error;

        private FolderPlanResult(JsonObject payload, List<FolderSpec> folders, String error)
        {
            this.payload = payload;
            this.folders = folders;
            this.error = error;
        }

        static FolderPlanResult success(JsonObject payload, List<FolderSpec> folders)
        {
            return new FolderPlanResult(payload, folders, null);
        }

        static FolderPlanResult failure(String error)
        {
            return new FolderPlanResult(null, Collections.<FolderSpec>emptyList(), error);
        }
    }

    static final class FolderSpec
    {
        final List<String> dataSetPath;
        final String dataPath;
        final boolean titlePresent;
        final DcsPresentationParser.Plan title;
        final boolean restrictionPresent;
        final DataCompositionSchemaFieldUseRestriction restriction;

        FolderSpec(List<String> dataSetPath, String dataPath, boolean titlePresent,
            DcsPresentationParser.Plan title, boolean restrictionPresent,
            DataCompositionSchemaFieldUseRestriction restriction)
        {
            this.dataSetPath = new ArrayList<>(dataSetPath);
            this.dataPath = dataPath;
            this.titlePresent = titlePresent;
            this.title = title;
            this.restrictionPresent = restrictionPresent;
            this.restriction = restriction;
        }
    }

    static final class KeyResult
    {
        final String key;
        final String error;

        private KeyResult(String key, String error)
        {
            this.key = key;
            this.error = error;
        }

        static KeyResult success(String key)
        {
            return new KeyResult(key, null);
        }

        static KeyResult failure(String error)
        {
            return new KeyResult(null, error);
        }
    }
}
