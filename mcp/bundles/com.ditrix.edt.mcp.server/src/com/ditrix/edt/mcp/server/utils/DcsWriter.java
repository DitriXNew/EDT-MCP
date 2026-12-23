/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Authors the CONTENT of a 1C Data Composition Schema (\u0421\u041a\u0414 / a {@code .dcs}
 * resource) - the {@link DataCompositionSchema} model behind a Report's Data Composition Schema
 * {@code BasicTemplate} - from the structured schema body a client passes to the {@code dcs} tool.
 * The writer is a pure, typed EMF transformation: it takes an already-resolved
 * {@link DataCompositionSchema} (reached by the caller inside a BM boundary from
 * {@code BasicTemplate.getTemplate()}) and applies a parsed spec of data sources / query data sets (with
 * their fields) / schema parameters using the TYPED DCS API (the schema / core / common
 * {@code DcsFactory} singletons) - never a reflective {@code eSet}, never opening a transaction or
 * force-exporting (the caller owns both, exactly like {@link SpreadsheetTemplateWriter}).
 *
 * <p>The schema body shape:</p>
 *
 * <pre>
 * {
 *   "dataSources": [ {"name":"DataSource1", "type":"Local"} ],           // optional
 *   "dataSets": [
 *     { "name":"DataSet1", "type":"query", "query":"SELECT ...",
 *       "dataSource":"DataSource1", "autoFillFields":true,
 *       "fields": [ {"dataPath":"Goods", "field":"Goods", "title":"Goods",
 *                    "role":{"dimension":true}} ] }
 *   ],
 *   "parameters": [ {"name":"Period", "valueType":{types:[{kind:'Date'}]},
 *                    "title":"Period", "use":"Auto"} ],
 *   "calculatedFields": [ {"dataPath":"Margin", "expression":"Revenue - Cost", "title":"Margin"} ]
 * }
 * </pre>
 *
 * <p>Model shape (all typed, no DOM):</p>
 * <ul>
 * <li>{@link DataCompositionSchema#getDataSources()} holds {@link com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSource}s
 * (a {@code name} + a {@code dataSourceType}, {@code "Local"} for the current infobase). Every query data
 * set references a data source by name, so the writer ENSURES a data source exists for each referenced
 * name (auto-creating a default {@code "Local"} source when the payload declares none).</li>
 * <li>{@link DataCompositionSchema#getDataSets()} holds {@link com._1c.g5.v8.dt.dcs.model.schema.DataSet}s; v1 authors a
 * {@link com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery} ({@code name} + {@code query} text + {@code dataSource} +
 * {@code autoFillAvailableFields}). {@code autoFillAvailableFields} defaults to {@code true} when no
 * explicit {@code fields} are given (EDT derives the fields from the query) and to {@code false} when the
 * caller lists explicit fields, unless {@code autoFillFields} overrides it.</li>
 * <li>A data set's {@link com._1c.g5.v8.dt.dcs.model.schema.DataSet#getFields()} holds {@link com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField}s
 * ({@code dataPath} = the available-field path exposed to settings, {@code field} = the source query
 * column - defaulted to {@code dataPath} - an optional {@code title} {@link Presentation}, and an optional
 * structured {@code role}).</li>
 * <li>{@link DataCompositionSchema#getParameters()} holds {@link DataCompositionSchemaParameter}s
 * ({@code name} + an optional mcore {@link TypeDescription} value type + an optional {@code title}
 * {@link Presentation} + an optional {@link com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterUse use}).</li>
 * <li>{@link DataCompositionSchema#getCalculatedFields()} holds {@link DataCompositionSchemaCalculatedField}s
 * ({@code dataPath} = the available-field path exposed to settings, {@code expression} = the 1C
 * expression computed from the OTHER available fields (e.g. two other dataset fields), and an optional
 * {@code title} {@link Presentation}). Found-or-updated by {@code dataPath}, exactly like a data set
 * field: a repeated {@code calculatedFields} entry for the same {@code dataPath} UPDATES its
 * {@code expression} / {@code title} in place rather than adding a duplicate.</li>
 * </ul>
 *
 * <p>A {@code title} is a core {@link Presentation}: a plain JSON string sets its language-neutral
 * {@link Presentation#setValue(String) value}; a JSON object {@code {"ru":"...","en":"..."}} populates a
 * localized {@link LocalString} keyed by language code.</p>
 *
 * <p>A parameter's value type needs the platform type provider (primitive proxies) and the configuration
 * (reference targets), which are NOT headless - so the writer stays pure by delegating type building to a
 * {@link TypeResolver} the caller supplies (wrapping {@link MetadataTypeBuilder#build} with its
 * {@code config} / {@code version}). All parameter value types are resolved up front, before any model
 * mutation, so a bad type spec mutates nothing.</p>
 *
 * <p>The whole spec is PARSED + VALIDATED up front ({@link #parse(JsonObject)}) - required names, the data
 * set {@code type}, every enum ({@code use}, a role's {@code periodType}) resolved by literal name
 * (case-insensitive, with an actionable error naming the valid tokens) - so a malformed spec fails before
 * ANY model mutation. Parsing is pure (no DCS factory, no model) and separately unit-testable; only
 * {@link #apply} touches the model. A rejected spec leaves the schema untouched and reports a ready
 * {@link com.ditrix.edt.mcp.server.protocol.ToolResult#error} JSON string (which the calling tool returns verbatim, rolling its write
 * transaction back).</p>
 */
public final class DcsWriter
{
    // ---- top-level spec keys ------------------------------------------------------------------

    static final String KEY_DATA_SOURCES = "dataSources"; //$NON-NLS-1$
    static final String KEY_DATA_SETS = "dataSets"; //$NON-NLS-1$
    static final String KEY_PARAMETERS = "parameters"; //$NON-NLS-1$
    static final String KEY_CALCULATED_FIELDS = "calculatedFields"; //$NON-NLS-1$
    static final String KEY_TOTAL_FIELDS = "totalFields"; //$NON-NLS-1$
    static final String KEY_DATA_SET_LINKS = "dataSetLinks"; //$NON-NLS-1$

    // ---- per-entry keys -----------------------------------------------------------------------

    static final String KEY_NAME = "name"; //$NON-NLS-1$
    static final String KEY_TYPE = "type"; //$NON-NLS-1$
    static final String KEY_QUERY = "query"; //$NON-NLS-1$
    static final String KEY_DATA_SOURCE = "dataSource"; //$NON-NLS-1$
    static final String KEY_AUTO_FILL = "autoFillFields"; //$NON-NLS-1$
    static final String KEY_FIELDS = "fields"; //$NON-NLS-1$
    static final String KEY_DATA_PATH = "dataPath"; //$NON-NLS-1$
    static final String KEY_FIELD = "field"; //$NON-NLS-1$
    static final String KEY_EXPRESSION = "expression"; //$NON-NLS-1$
    static final String KEY_TITLE = "title"; //$NON-NLS-1$
    static final String KEY_ROLE = "role"; //$NON-NLS-1$
    static final String KEY_VALUE_TYPE = "valueType"; //$NON-NLS-1$
    static final String KEY_USE = "use"; //$NON-NLS-1$
    static final String KEY_CONNECTION_STRING = "connectionString"; //$NON-NLS-1$
    static final String KEY_USE_RESTRICTION = "useRestriction"; //$NON-NLS-1$
    static final String KEY_GROUPS = "groups"; //$NON-NLS-1$
    static final String KEY_ITEMS = "items"; //$NON-NLS-1$
    static final String KEY_OBJECT_NAME = "objectName"; //$NON-NLS-1$
    static final String KEY_SOURCE_DATA_SET = "sourceDataSet"; //$NON-NLS-1$
    static final String KEY_DESTINATION_DATA_SET = "destinationDataSet"; //$NON-NLS-1$
    static final String KEY_SOURCE_EXPRESSION = "sourceExpression"; //$NON-NLS-1$
    static final String KEY_DESTINATION_EXPRESSION = "destinationExpression"; //$NON-NLS-1$
    static final String KEY_PARAMETER = "parameter"; //$NON-NLS-1$
    static final String KEY_PARAMETER_LIST_ALLOWED = "parameterListAllowed"; //$NON-NLS-1$
    static final String KEY_LINK_CONDITION = "linkCondition"; //$NON-NLS-1$
    static final String KEY_START_EXPRESSION = "startExpression"; //$NON-NLS-1$
    static final String KEY_REQUIRED = "required"; //$NON-NLS-1$
    static final String KEY_APPEARANCE = "appearance"; //$NON-NLS-1$
    static final String KEY_ATTRIBUTE_USE_RESTRICTION = "attributeUseRestriction"; //$NON-NLS-1$
    static final String KEY_PRESENTATION_EXPRESSION = "presentationExpression"; //$NON-NLS-1$
    static final String KEY_ORDER_EXPRESSIONS = "orderExpressions"; //$NON-NLS-1$
    static final String KEY_ORDER_EXPRESSION = "orderExpression"; //$NON-NLS-1$
    static final String KEY_IN_HIERARCHY_DATA_SET = "inHierarchyDataSet"; //$NON-NLS-1$
    static final String KEY_IN_HIERARCHY_DATA_SET_PARAMETER = "inHierarchyDataSetParameter"; //$NON-NLS-1$
    static final String KEY_AVAILABLE_VALUES = "availableValues"; //$NON-NLS-1$
    static final String KEY_INPUT_PARAMETERS = "inputParameters"; //$NON-NLS-1$
    static final String KEY_VALUES = "values"; //$NON-NLS-1$
    static final String KEY_PRESENTATION = "presentation"; //$NON-NLS-1$
    static final String KEY_VALUE = "value"; //$NON-NLS-1$
    static final String KEY_USE_RESTRICTION_FLAG = "useRestriction"; //$NON-NLS-1$
    static final String KEY_VALUE_LIST_ALLOWED = "valueListAllowed"; //$NON-NLS-1$
    static final String KEY_AVAILABLE_AS_FIELD = "availableAsField"; //$NON-NLS-1$
    static final String KEY_DENY_INCOMPLETE_VALUES = "denyIncompleteValues"; //$NON-NLS-1$
    static final String KEY_FUNCTIONAL_OPTIONS_PARAMETER = "functionalOptionsParameter"; //$NON-NLS-1$
    static final String KEY_LINK_CONDITION_EXPRESSION = "linkConditionExpression"; //$NON-NLS-1$
    static final String KEY_ORDER_TYPE = "orderType"; //$NON-NLS-1$
    static final String KEY_AUTO_ORDER = "autoOrder"; //$NON-NLS-1$

    static final String RESTRICTION_FIELD = "field"; //$NON-NLS-1$
    static final String RESTRICTION_CONDITION = "condition"; //$NON-NLS-1$
    static final String RESTRICTION_GROUP = "group"; //$NON-NLS-1$
    static final String RESTRICTION_ORDER = "order"; //$NON-NLS-1$

    /** The only v1-supported data set type token. */
    static final String TYPE_QUERY = "query"; //$NON-NLS-1$
    static final String TYPE_OBJECT = "object"; //$NON-NLS-1$
    static final String TYPE_UNION = "union"; //$NON-NLS-1$

    /**
     * The default data source type: the current infobase. The platform-canonical token is {@code "Local"}
     * (capital L) - EDT's own DCS designer ({@code DcsUiUtil} / {@code DcsNewWizardRelatedModelsFactory})
     * calls {@code setDataSourceType("Local")} and the serializer writes it verbatim (no case
     * normalization), so a query data set only binds to the current infobase when the token matches exactly.
     */
    static final String LOCAL_SOURCE_TYPE = "Local"; //$NON-NLS-1$

    /** The auto-created default data source name when the payload declares none but a query needs one. */
    static final String DEFAULT_DATA_SOURCE_NAME = "DataSource1"; //$NON-NLS-1$

    private DcsWriter()
    {
        // Utility class
    }

    // ---- type-building seam -------------------------------------------------------------------

    /**
     * Builds a parameter's mcore {@link TypeDescription} from a {@code valueType} JSON spec. Supplied by
     * the caller (inside its BM boundary, with the resolved {@code Configuration} / platform {@code Version})
     * so the pure writer never touches the platform type provider directly - typically
     * {@code spec -> MetadataTypeBuilder.build(spec, config, version)} adapted to a {@link TypeResolution}.
     */
    @FunctionalInterface
    public interface TypeResolver
    {
        /**
         * Resolves a {@code valueType} spec into an mcore {@link TypeDescription}, or an actionable error.
         *
         * @param valueTypeSpec the {@code valueType} JSON (an object like {@code {types:[{kind:'String'}]}})
         * @return the resolution - exactly one of {@link TypeResolution#typeDescription} /
         *         {@link TypeResolution#error} is non-null
         */
        TypeResolution resolve(JsonElement valueTypeSpec);
    }

    /**
     * What a write body is read against in the target project: value types, presentation languages,
     * the platform version and named style colors.
     */
    public record Vocabulary(TypeResolver typeResolver, DcsPresentationParser.LanguageContext languages,
        Version version, StyleValueBuilder.NamedColorResolver namedColors)
    {
    }

    /**
     * Model-aware exceptions to lifecycle requirements enforced by the otherwise shape-only parser.
     * Data-set paths include every containing union; expression keys include their collection, so one
     * legacy node cannot relax validation for an unrelated new entry in the same payload.
     */
    static final class DataSetValidationContext
    {
        private final Set<List<String>> missingObjectNameAllowed = new HashSet<>();
        private final Set<List<String>> missingExpressionAllowed = new HashSet<>();

        void allowMissingObjectName(List<String> dataSetPath)
        {
            missingObjectNameAllowed.add(new ArrayList<>(dataSetPath));
        }

        boolean allowsMissingObjectName(List<String> dataSetPath)
        {
            return missingObjectNameAllowed.contains(dataSetPath);
        }

        void allowMissingExpression(String collection, String dataPath)
        {
            missingExpressionAllowed.add(Arrays.asList(collection, dataPath));
        }

        boolean allowsMissingExpression(String collection, String dataPath)
        {
            return missingExpressionAllowed.contains(Arrays.asList(collection, dataPath));
        }
    }

    /** The outcome of a {@link TypeResolver}: a built type or a ready error message. */
    public static final class TypeResolution
    {
        /** The built value type, or {@code null} on error. */
        public final TypeDescription typeDescription;
        /** The error message, or {@code null} on success. */
        public final String error;

        private TypeResolution(TypeDescription typeDescription, String error)
        {
            this.typeDescription = typeDescription;
            this.error = error;
        }

        /**
         * A successful resolution.
         *
         * @param typeDescription the built type (may be {@code null} if the resolver chose to skip)
         * @return the resolution
         */
        public static TypeResolution of(TypeDescription typeDescription)
        {
            return new TypeResolution(typeDescription, null);
        }

        /**
         * A failed resolution.
         *
         * @param error the actionable error message (must not be {@code null})
         * @return the resolution
         */
        public static TypeResolution failed(String error)
        {
            return new TypeResolution(null, error);
        }
    }

    // ---- result -------------------------------------------------------------------------------

    /**
     * The outcome of applying a {@code dcs} spec: either an actionable {@link com.ditrix.edt.mcp.server.protocol.ToolResult#error} JSON string
     * in {@link #error} (a validation / type-resolution failure) or the counts of what was applied. Exactly
     * one of {@code error} / the counts is meaningful; check {@link #hasError()} first.
     */
    public static final class Result
    {
        /** Non-null when the spec was rejected (nothing meaningfully authored): a ready ToolResult.error. */
        public final String error;
        /** Number of data sources applied (declared + any auto-created default). */
        public final int dataSources;
        /** Number of data sets applied. */
        public final int dataSets;
        /** Number of data set fields applied (across all data sets). */
        public final int fields;
        /** Number of schema parameters applied. */
        public final int parameters;
        /** Number of calculated fields applied (created or updated in place). */
        public final int calculatedFields;
        /** Number of total fields applied (created or updated in place). */
        public final int totalFields;

        private Result(String error, int dataSources, int dataSets, int fields, int parameters,
            int calculatedFields, int totalFields)
        {
            this.error = error;
            this.dataSources = dataSources;
            this.dataSets = dataSets;
            this.fields = fields;
            this.parameters = parameters;
            this.calculatedFields = calculatedFields;
            this.totalFields = totalFields;
        }

        static Result failed(String error)
        {
            return new Result(error, 0, 0, 0, 0, 0, 0);
        }

        static Result ok(int dataSources, int dataSets, int fields, int parameters, int calculatedFields,
            int totalFields)
        {
            return new Result(null, dataSources, dataSets, fields, parameters, calculatedFields, totalFields);
        }

        public boolean hasError()
        {
            return error != null;
        }
    }

    // ---- entry point --------------------------------------------------------------------------

    /**
     * Applies a {@code dcs} spec WITHOUT a parameter type resolver - the convenience overload for callers
     * that author only data sources / data sets / fields / parameters that carry NO {@code valueType}. A
     * parameter that DOES declare a {@code valueType} needs the platform type provider + configuration, so
     * it is rejected with an actionable error; use {@link #apply(DataCompositionSchema, JsonObject,
     * TypeResolver)} (passing a {@link MetadataTypeBuilder}-backed resolver) to author typed parameters.
     *
     * @param schema the report's Data Composition Schema content (must not be {@code null})
     * @param spec the {@code dcs} payload (see the class javadoc for the shape)
     * @return a {@link Result} - check {@link Result#hasError()} first
     */
    public static Result apply(DataCompositionSchema schema, JsonObject spec)
    {
        return apply(schema, spec, null);
    }

    /**
     * Applies a {@code dcs} spec to the given {@link DataCompositionSchema}. Validates the whole spec up
     * front (so a malformed entry mutates nothing), resolves every parameter value type through
     * {@code typeResolver} before any mutation, then find-or-creates the data sources / query data sets
     * (with their fields) / parameters with the typed DCS API. Does NOT open a transaction and does NOT
     * force-export - the caller ({@code DcsTool}) reaches the schema inside its own BM write
     * boundary and drains it to the {@code .dcs} after this returns.
     *
     * @param schema the report's Data Composition Schema content (must not be {@code null})
     * @param spec the schema body (see the class javadoc for the shape)
     * @param typeResolver builds a parameter's value type from its {@code valueType} spec; may be
     *            {@code null} only when no parameter carries a {@code valueType}
     * @return a {@link Result} - check {@link Result#hasError()} first; {@link Result#error} is a ready
     *         {@link com.ditrix.edt.mcp.server.protocol.ToolResult#error} JSON string the caller returns verbatim
     */
    public static Result apply(DataCompositionSchema schema, JsonObject spec, TypeResolver typeResolver)
    {
        return apply(schema, spec, typeResolver, null);
    }

    /**
     * Shared parameter-type resolver used by the {@code dcs} tool. It deliberately routes through
     * the one metadata type grammar in {@link MetadataTypeBuilder}. A caller's bad spec is returned
     * as a failed resolution; a platform failure is RAISED unmarked, so the tool logs it at ERROR.
     */
    public static TypeResolver typeResolver(Configuration configuration, Version version)
    {
        return typeResolver(configuration, version, false);
    }

    /**
     * {@link #typeResolver(Configuration, Version)} for a project that may be a configuration EXTENSION:
     * there an unresolved reference also suggests adopting the base object, as {@code modify_metadata}
     * does (issue #920) - an extension sees a base object only once it is adopted.
     */
    public static TypeResolver typeResolver(Configuration configuration, Version version,
        boolean isExtensionProject)
    {
        return valueTypeSpec -> {
            if (version == null)
            {
                return TypeResolution.failed(
                    "Cannot resolve the platform version needed to build the parameter type."); //$NON-NLS-1$
            }
            MetadataTypeBuilder.Result result = MetadataTypeBuilder.build(valueTypeSpec, configuration,
                version, isExtensionProject, MetadataTypeBuilder.TypeTarget.DCS_PARAMETER);
            if (result.platformFailure)
            {
                throw result.asException("Cannot build the parameter type: " + result.error); //$NON-NLS-1$
            }
            return result.error != null ? TypeResolution.failed(result.error)
                : TypeResolution.of(result.typeDescription);
        };
    }

    /**
     * Applies a DCS schema body with shared configured-language validation for every nested
     * presentation. The language context also records the canonical codes used by the body.
     */
    public static Result apply(DataCompositionSchema schema, JsonObject spec, TypeResolver typeResolver,
        DcsPresentationParser.LanguageContext languages)
    {
        return apply(schema, spec, typeResolver, languages, Version.LATEST, null);
    }

    /** Applies schema members that also need the project's appearance catalogue and named colors. */
    public static Result apply(DataCompositionSchema schema, JsonObject spec, TypeResolver typeResolver,
        DcsPresentationParser.LanguageContext languages, Version version,
        StyleValueBuilder.NamedColorResolver namedColors)
    {
        return DcsSchemaApplication.apply(schema, spec, typeResolver, languages, version, namedColors, null);
    }

    /** Restates stored schema values using the same resolver as the write path. */
    static String declaredValueRefusal(TypeDescription declared, Value stored,
        DcsPresentationParser.LanguageContext languages)
    {
        return DcsMemberResolver.declaredValueRefusal(declared, stored, languages);
    }

    /**
     * Plans the field/calculated-field/parameter collections shared by a schema and a dynamic list.
     * The existing dynamic-list items are copied into a detached scratch schema and authored through
     * this class's normal parser, natural-key collision checks, type resolver, and typed item appliers.
     * The caller commits the returned detached lists only after every other dynamic-list member has
     * validated, so there is still one implementation of these item bodies and no partial mutation.
     *
     * @param fields current dynamic-list fields
     * @param calculatedFields current dynamic-list calculated fields
     * @param parameters current dynamic-list parameters
     * @param action requested {@code upsert} or {@code update} semantics
     * @param body object containing any of {@code fields}, {@code calculatedFields}, {@code parameters}
     * @param typeResolver shared metadata value-type resolver
     * @param languages configured presentation-language context
     * @return detached item lists or the ready error JSON produced by the shared writer
     */
    public static DynamicItemsResult planDynamicListItems(List<DataSetField> fields,
        List<DataCompositionSchemaCalculatedField> calculatedFields,
        List<DataCompositionSchemaParameter> parameters, String action, JsonObject body,
        TypeResolver typeResolver, DcsPresentationParser.LanguageContext languages)
    {
        return planDynamicListItems(fields, calculatedFields, parameters, action, body,
            new Vocabulary(typeResolver, languages, Version.LATEST, null));
    }

    /** Live-project item planner: the body is read against the target project's {@link Vocabulary}. */
    public static DynamicItemsResult planDynamicListItems(List<DataSetField> fields,
        List<DataCompositionSchemaCalculatedField> calculatedFields,
        List<DataCompositionSchemaParameter> parameters, String action, JsonObject body,
        Vocabulary vocabulary)
    {
        return DcsDynamicItems.planDynamicListItems(fields, calculatedFields, parameters, action, body, vocabulary);
    }

    /** Detached dynamic-list item plan produced by the schema item implementation. */
    public static final class DynamicItemsResult
    {
        private final List<DataSetField> fields;
        private final List<DataCompositionSchemaCalculatedField> calculatedFields;
        private final List<DataCompositionSchemaParameter> parameters;
        private final boolean fieldsTouched;
        private final boolean calculatedFieldsTouched;
        private final boolean parametersTouched;
        private final Result applied;
        private final String errorJson;

        /** A planned result; {@link #errorJson} is {@code null}. */
        private DynamicItemsResult(List<DataSetField> fields,
            List<DataCompositionSchemaCalculatedField> calculatedFields,
            List<DataCompositionSchemaParameter> parameters, boolean fieldsTouched,
            boolean calculatedFieldsTouched, boolean parametersTouched, Result applied)
        {
            this.fields = fields;
            this.calculatedFields = calculatedFields;
            this.parameters = parameters;
            this.fieldsTouched = fieldsTouched;
            this.calculatedFieldsTouched = calculatedFieldsTouched;
            this.parametersTouched = parametersTouched;
            this.applied = applied;
            this.errorJson = null;
        }

        /** A refusal: no lists, nothing touched, no applied counts. */
        private DynamicItemsResult(String errorJson)
        {
            this.fields = null;
            this.calculatedFields = null;
            this.parameters = null;
            this.fieldsTouched = false;
            this.calculatedFieldsTouched = false;
            this.parametersTouched = false;
            this.applied = null;
            this.errorJson = errorJson;
        }

        static DynamicItemsResult success(List<DataSetField> fields,
            List<DataCompositionSchemaCalculatedField> calculatedFields,
            List<DataCompositionSchemaParameter> parameters, boolean fieldsTouched,
            boolean calculatedFieldsTouched, boolean parametersTouched, Result applied)
        {
            return new DynamicItemsResult(fields, calculatedFields, parameters, fieldsTouched,
                calculatedFieldsTouched, parametersTouched, applied);
        }

        static DynamicItemsResult failure(String errorJson)
        {
            return new DynamicItemsResult(errorJson);
        }

        public boolean isSuccess() { return errorJson == null; }
        public List<DataSetField> fields() { return fields; }
        public List<DataCompositionSchemaCalculatedField> calculatedFields() { return calculatedFields; }
        public List<DataCompositionSchemaParameter> parameters() { return parameters; }
        public boolean fieldsTouched() { return fieldsTouched; }
        public boolean calculatedFieldsTouched() { return calculatedFieldsTouched; }
        public boolean parametersTouched() { return parametersTouched; }
        public Result applied() { return applied; }
        public String errorJson() { return errorJson; }
    }

    // ---- parsing / validation (pure, no model) ------------------------------------------------

    /**
     * Parses + validates a {@code dcs} spec into a {@link DcsSchemaPlan} of resolved entries, or a ready error
     * message. Pure: touches no DCS factory and no model, so it is independently unit-testable. Every enum
     * ({@code use}, a role's {@code periodType}) is resolved to its literal here (a bad token fails the
     * parse); required names and the data set {@code type} are enforced here too. A parameter's
     * {@code valueType} is only SHAPE-checked here (it must be a JSON object) - it is built later, at
     * apply time, through the caller's {@link TypeResolver}.
     *
     * @param spec the {@code dcs} payload
     * @return a {@link ParseResult} - its {@link ParseResult#error} is non-null on invalid input
     */
    static ParseResult parse(JsonObject spec)
    {
        return DcsSchemaParser.parseBody(spec, null, null);
    }

    // ---- parsed spec (pure data) --------------------------------------------------------------

    /** A parsed {@link DcsSchemaPlan} OR a ready error message from up-front validation. */
    static final class ParseResult
    {
        final DcsSchemaPlan plan;
        final String error;

        private ParseResult(DcsSchemaPlan plan, String error)
        {
            this.plan = plan;
            this.error = error;
        }

        static ParseResult ok(DcsSchemaPlan plan)
        {
            return new ParseResult(plan, null);
        }

        static ParseResult failed(String error)
        {
            return new ParseResult(null, error);
        }
    }
}
