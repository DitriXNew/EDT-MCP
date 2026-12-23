/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.openParseScope;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.withNamedColors;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.ParameterValues;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/**
 * The single typed authoring implementation for {@link DataCompositionSettings}. Schema default
 * settings, schema variants, and dynamic-list list settings all enter through {@link #planSettings};
 * the owner-specific methods only locate the settings object and commit the detached plan.
 *
 * <p>Every plan is built against an {@link org.eclipse.emf.ecore.util.EcoreUtil#copy} (or a new detached settings object). Thus
 * enum, value, subtype, index and unknown-member validation finishes before the caller performs the
 * first mutation of its transaction-bound model.</p>
 */
public final class DcsSettingsWriter
{
    static final String ACTION_UPSERT = "upsert"; //$NON-NLS-1$
    static final String ACTION_UPDATE = "update"; //$NON-NLS-1$
    static final String ACTION_REPLACE = "replace"; //$NON-NLS-1$
    static final String ACTION_REMOVE = "remove"; //$NON-NLS-1$

    static final String TYPE_SCHEMA = "schema"; //$NON-NLS-1$
    static final String TYPE_DYNAMIC_LIST = "dynamicList"; //$NON-NLS-1$
    static final String TYPE_VARIANT = "variant"; //$NON-NLS-1$
    static final String TYPE_GROUPING = "grouping"; //$NON-NLS-1$
    static final String TYPE_SELECTION = "selection"; //$NON-NLS-1$
    static final String TYPE_FILTER = "filter"; //$NON-NLS-1$
    static final String TYPE_DATA_PARAMETER = "dataParameter"; //$NON-NLS-1$
    static final String TYPE_ORDER = "order"; //$NON-NLS-1$
    static final String TYPE_CONDITIONAL_APPEARANCE = "conditionalAppearance"; //$NON-NLS-1$
    static final String TYPE_TABLE = "table"; //$NON-NLS-1$
    static final String TYPE_CHART = "chart"; //$NON-NLS-1$
    static final String TYPE_USER_FIELD = "userField"; //$NON-NLS-1$
    static final String TYPE_OUTPUT_PARAMETER = "outputParameter"; //$NON-NLS-1$
    static final String TYPE_USER_SETTINGS = "userSettings"; //$NON-NLS-1$

    static final String KEY_ITEMS = "items"; //$NON-NLS-1$
    static final String KEY_KIND = "kind"; //$NON-NLS-1$
    static final String KIND_STANDARD_PERIOD = "standardPeriod"; //$NON-NLS-1$
    static final String KIND_STANDARD_BEGINNING_DATE = "standardBeginningDate"; //$NON-NLS-1$
    static final String KIND_VALUE_LIST = "valueList"; //$NON-NLS-1$
    static final String KEY_VARIANT = "variant"; //$NON-NLS-1$
    static final String KEY_START_DATE = "startDate"; //$NON-NLS-1$
    static final String KEY_END_DATE = "endDate"; //$NON-NLS-1$
    static final String KEY_DATE = "date"; //$NON-NLS-1$
    static final String KEY_LAST_ID = "lastId"; //$NON-NLS-1$
    static final String KEY_CHECK_STATE = "checkState"; //$NON-NLS-1$
    static final String KEY_VALUES = "values"; //$NON-NLS-1$
    static final String KEY_NAME = "name"; //$NON-NLS-1$
    static final String KEY_USE = "use"; //$NON-NLS-1$
    static final String KEY_FIELD = "field"; //$NON-NLS-1$
    static final String KEY_TITLE = "title"; //$NON-NLS-1$
    static final String KEY_PRESENTATION = "presentation"; //$NON-NLS-1$
    static final String KEY_VIEW_MODE = "viewMode"; //$NON-NLS-1$
    static final String KEY_USER_SETTING_ID = "userSettingID"; //$NON-NLS-1$
    static final String KEY_USER_SETTING_PRESENTATION = "userSettingPresentation"; //$NON-NLS-1$
    static final String KEY_ID = "id"; //$NON-NLS-1$
    static final String KEY_GROUP_STATE = "groupState"; //$NON-NLS-1$
    static final String KEY_ADDITIONAL_PROPERTIES = "additionalProperties"; //$NON-NLS-1$

    private DcsSettingsWriter()
    {
        // Utility class
    }

    /**
     * Builds a detached schema-settings mutation. Calling {@link SchemaPlan#commit} is the only point
     * that mutates {@code schema}.
     */
    public static synchronized SchemaResult planSchema(DataCompositionSchema schema, String action, String type,
        DcsAddress address, JsonObject body, DcsPresentationParser.LanguageContext languages)
    {
        return planSchema(schema, action, type, address, body, languages, Version.LATEST);
    }

    /** Version-aware entry used by the live tool for typed appearance parameters. */
    public static synchronized SchemaResult planSchema(DataCompositionSchema schema, String action, String type,
        DcsAddress address, JsonObject body, DcsPresentationParser.LanguageContext languages,
        Version version)
    {
        try (var scope = openParseScope())
        {
            return DcsSchemaSettings.planSchemaScoped(schema, action, type, address, body, languages, version);
        }
    }

    /**
     * Live-project entry that reads the body against the project's languages and version and
     * additionally resolves style/palette named colors; the vocabulary's type resolver is not used.
     */
    public static synchronized SchemaResult planSchema(DataCompositionSchema schema, String action, String type,
        DcsAddress address, JsonObject body, DcsWriter.Vocabulary vocabulary)
    {
        return withNamedColors(vocabulary.namedColors(),
            () -> planSchema(schema, action, type, address, body, vocabulary.languages(), vocabulary.version()));
    }

    /** Builds a detached dynamic-list settings mutation through the same {@link #planSettings} path. */
    public static synchronized SettingsResult planDynamicList(DataCompositionSettings current, String action,
        String type, DcsAddress address, JsonObject body,
        DcsPresentationParser.LanguageContext languages)
    {
        return planDynamicList(current, action, type, address, body, languages, Version.LATEST);
    }

    /**
     * Builds a detached mutation of a form's own conditional appearance. Form addresses are rooted
     * directly at the holder, so their pointer segments are prefixed with the wrapper feature used
     * by the shared settings machinery. Appearance keys deliberately come from EDT's
     * {@link com._1c.g5.v8.dt.dcs.parameters.appearance.FormAppearanceParameters}, while every holder/item mutation retains the same semantics
     * as schema and dynamic-list conditional appearance. The body is read against the vocabulary's
     * languages, version and named colors; its type resolver is not used.
     */
    public static synchronized SettingsResult planFormConditionalAppearance(
        DataCompositionConditionalAppearance current, String action, String type,
        DcsAddress address, JsonObject body, DcsWriter.Vocabulary vocabulary)
    {
        try (var scope = openParseScope())
        {
            return DcsListSettings.planFormConditionalAppearanceScoped(current,
                new DcsListSettings.AppearanceEdit(action, type, address, body), vocabulary.languages(),
                vocabulary.version(), vocabulary.namedColors());
        }
    }

    /** Version-aware dynamic-list settings entry used by the live tool. */
    public static synchronized SettingsResult planDynamicList(DataCompositionSettings current, String action,
        String type, DcsAddress address, JsonObject body,
        DcsPresentationParser.LanguageContext languages, Version version)
    {
        try (var scope = openParseScope())
        {
            return DcsListSettings.planDynamicListScoped(current, action, type, address, body, languages, version);
        }
    }

    /**
     * Live-project dynamic-list entry that reads the body against the project's languages and version
     * and additionally resolves style/palette named colors; the vocabulary's type resolver is not used.
     */
    public static synchronized SettingsResult planDynamicList(DataCompositionSettings current, String action,
        String type, DcsAddress address, JsonObject body, DcsWriter.Vocabulary vocabulary)
    {
        return withNamedColors(vocabulary.namedColors(),
            () -> planDynamicList(current, action, type, address, body, vocabulary.languages(), vocabulary.version()));
    }

    /**
     * Shared owner-independent settings planner. This is deliberately public for the equivalence unit
     * test: both report and dynamic-list entry points must produce this same settings tree.
     */
    public static synchronized SettingsResult planSettings(DataCompositionSettings current, List<String> relative,
        String action, String type, JsonObject body, DcsPresentationParser.LanguageContext languages)
    {
        return planSettings(current, relative, action, type, body, languages, Version.LATEST);
    }

    /** Owner-independent settings planner with the target platform version. */
    public static synchronized SettingsResult planSettings(DataCompositionSettings current, List<String> relative,
        String action, String type, JsonObject body, DcsPresentationParser.LanguageContext languages,
        Version version)
    {
        try (var scope = openParseScope())
        {
            return DcsSettingsChanges.planSettingsScoped(current, relative, action, type, body, languages, version);
        }
    }

    /**
     * Resolves a variant replacement through applyVariant's own name parser and
     * exact natural-key lookup. Invalid or ambiguous requests are left to the planner to report.
     */
    public static synchronized String variantReplacementName(DataCompositionSchema schema,
        DcsAddress address, JsonObject body)
    {
        try (var scope = openParseScope())
        {
            return DcsVariantWriter.variantReplacementNameScoped(schema, address, body);
        }
    }

    public enum AppearanceCatalogue
    {
        SCHEMA,
        FORM,
        DYNAMIC_LIST
    }

    enum OutputParameterCatalogue
    {
        SETTINGS,
        GROUP,
        TABLE,
        TABLE_GROUP,
        CHART,
        CHART_GROUP;

        /** The holder-to-writer mapping used by the replace guard. */
        static OutputParameterCatalogue forHolder(ParameterValues holder)
        {
            return DcsPlatformParameters.forHolder(holder);
        }
    }

    /** Detached schema settings plan. */
    public static final class SchemaPlan
    {
        private final DataCompositionSettings defaultSettings;
        private final List<SettingsVariant> variants;
        private final boolean defaultTouched;
        private final boolean variantsTouched;

        SchemaPlan(DataCompositionSettings defaultSettings, List<SettingsVariant> variants,
            boolean defaultTouched, boolean variantsTouched)
        {
            this.defaultSettings = defaultSettings;
            this.variants = variants;
            this.defaultTouched = defaultTouched;
            this.variantsTouched = variantsTouched;
        }

        /** Commits the already-validated detached tree. */
        public void commit(DataCompositionSchema schema)
        {
            if (defaultTouched)
            {
                if (defaultSettings == null)
                {
                    schema.setDefaultSettings(null);
                }
                else if (schema.getDefaultSettings() == null)
                {
                    schema.setDefaultSettings(defaultSettings);
                }
                else
                {
                    DcsSettingsCommit.commitSettings(schema.getDefaultSettings(), defaultSettings);
                }
            }
            if (variantsTouched)
            {
                schema.getSettingsVariants().clear();
                schema.getSettingsVariants().addAll(variants);
            }
        }
    }

    /** Schema planning outcome. */
    public static final class SchemaResult
    {
        private final SchemaPlan plan;
        private final String error;
        private SchemaResult(SchemaPlan plan, String error) { this.plan = plan; this.error = error; }
        static SchemaResult success(SchemaPlan plan) { return new SchemaResult(plan, null); }
        static SchemaResult failure(String error) { return new SchemaResult(null, error); }
        public boolean isSuccess() { return error == null; }
        public SchemaPlan plan() { return plan; }
        public String error() { return error; }
    }

    /** Shared settings planning outcome. */
    public static final class SettingsResult
    {
        private final DataCompositionSettings settings;
        private final boolean touched;
        private final String error;
        private SettingsResult(DataCompositionSettings settings, boolean touched, String error)
        {
            this.settings = settings;
            this.touched = touched;
            this.error = error;
        }
        static SettingsResult success(DataCompositionSettings value, boolean touched)
        {
            return new SettingsResult(value, touched, null);
        }
        static SettingsResult failure(String error)
        {
            return new SettingsResult(null, false, error);
        }
        public boolean isSuccess() { return error == null; }
        public DataCompositionSettings settings() { return settings; }
        public boolean touched() { return touched; }
        public String error() { return error; }
    }

    static final class ValueResult
    {
        final Value value; final String error;
        private ValueResult(Value value, String error) { this.value = value; this.error = error; }
        static ValueResult success(Value value) { return new ValueResult(value, null); }
        static ValueResult failure(String error) { return new ValueResult(null, error); }
    }

    static final class AppearanceResult
    {
        final DataCompositionAppearance value; final String error;
        private AppearanceResult(DataCompositionAppearance value, String error)
        { this.value = value; this.error = error; }
        static AppearanceResult success(DataCompositionAppearance value)
        { return new AppearanceResult(value, null); }
        static AppearanceResult failure(String error)
        { return new AppearanceResult(null, error); }
    }
}
