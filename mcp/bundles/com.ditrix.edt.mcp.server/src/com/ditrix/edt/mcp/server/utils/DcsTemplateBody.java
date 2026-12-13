/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBindingBody.applyBinding;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBindingRestatement.restateBinding;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateCellPatch.patchCells;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateGrid.applyRows;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.string;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateParameters.applyParameters;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateRestatement.restateTemplate;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.dcs.util.DcsTerms;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

/**
 * JSON body of a schema's area template and of a grouping binding, in both directions (#662).
 *
 * <p>{@link #apply} and {@link DcsTemplateBindingBody#applyBinding} build the model the way EDT's template designer does
 * ({@code DataCompositionAreaTemplateBuilder}): a static text is a core {@code LocalString}, a
 * parameter cell is a {@code DataCompositionParameter}, and cell or field appearance items are core
 * {@code DataCompositionParameterValue}s named by the platform appearance catalogue - plus the three
 * template-only keys the designer adds outside that catalogue ({@code HorizontalMerge},
 * {@code VerticalMerge}, {@code Details}, spelled by {@link DcsTerms}).
 *
 * <p>{@link #restate} is the inverse, and {@link #restatementRefusal} is the reproducibility guard:
 * a stored node is restated, rebuilt by the writer in a dry run, and compared with
 * {@link DcsModelComparison}. A stored value the writer cannot rebuild exactly is therefore never
 * silently replaced.
 */
public final class DcsTemplateBody
{
    static final String KEY_NAME = "name"; //$NON-NLS-1$
    static final String KEY_ROWS = "rows"; //$NON-NLS-1$
    static final String KEY_CELLS = "cells"; //$NON-NLS-1$
    static final String KEY_PARAMETERS = "parameters"; //$NON-NLS-1$
    static final String KEY_ROW = "row"; //$NON-NLS-1$
    static final String KEY_COL = "col"; //$NON-NLS-1$
    static final String KEY_GROUP_NAME = "groupName"; //$NON-NLS-1$
    static final String KEY_GROUP_FIELDS = "groupFields"; //$NON-NLS-1$
    static final String KEY_TEMPLATE_TYPE = "templateType"; //$NON-NLS-1$
    static final String KEY_TEMPLATE = "template"; //$NON-NLS-1$

    static final String KEY_ITEMS = "items"; //$NON-NLS-1$
    static final String KEY_TEXT = "text"; //$NON-NLS-1$
    static final String KEY_PARAMETER = "parameter"; //$NON-NLS-1$
    static final String KEY_VALUE = "value"; //$NON-NLS-1$
    static final String KEY_VALUES = "values"; //$NON-NLS-1$
    static final String KEY_USE = "use"; //$NON-NLS-1$
    static final String KEY_KIND = "kind"; //$NON-NLS-1$
    static final String KEY_APPEARANCE = "appearance"; //$NON-NLS-1$
    static final String KEY_EXPRESSION = "expression"; //$NON-NLS-1$
    static final String KEY_FIELD_EXPRESSION = "fieldExpression"; //$NON-NLS-1$
    static final String KEY_FIELD = "field"; //$NON-NLS-1$
    static final String KEY_MAIN_ACTION = "mainAction"; //$NON-NLS-1$
    static final String KEY_UNSUPPORTED = "unsupported"; //$NON-NLS-1$
    static final String KIND_EXPRESSION = "expression"; //$NON-NLS-1$
    static final String KIND_DETAILS = "details"; //$NON-NLS-1$
    static final String KIND_PARAMETER = "parameter"; //$NON-NLS-1$

    static final com._1c.g5.v8.dt.dcs.model.areaTemplate.DcsFactory AREA =
        com._1c.g5.v8.dt.dcs.model.areaTemplate.DcsFactory.eINSTANCE;
    static final com._1c.g5.v8.dt.dcs.model.core.DcsFactory CORE =
        com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE;
    private static final com._1c.g5.v8.dt.dcs.model.schema.DcsFactory SCHEMA =
        com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE;

    private DcsTemplateBody()
    {
        // utility class
    }

    /**
     * The appearance keys EDT's template designer writes outside the platform appearance catalogue:
     * cell merges and the details parameter. Their names come from {@link DcsTerms}
     * ({@code String[]{en, ru}}), so no Cyrillic literal enters this class.
     */
    enum TemplateKey
    {
        HORIZONTAL_MERGE(DcsTerms.kDCSAppearanceHorizontalMergeTerm, true),
        VERTICAL_MERGE(DcsTerms.kDCSAppearanceVerticalMergeTerm, true),
        DETAILS(DcsTerms.kDCSAppearanceDetailTerm, false);

        private final String[] terms;
        final boolean merge;

        TemplateKey(String[] terms, boolean merge)
        {
            this.terms = terms;
            this.merge = merge;
        }

        /** The name the configuration's default language writes (the catalogue's own rule). */
        String spelled(DcsPresentationParser.LanguageContext languages)
        {
            String code = languages == null ? "en" : languages.configurationCode(); //$NON-NLS-1$
            return terms["ru".equalsIgnoreCase(code) && terms.length > 1 ? 1 : 0]; //$NON-NLS-1$
        }

        String english()
        {
            return terms[0];
        }

        static TemplateKey of(String name)
        {
            if (name == null) return null;
            for (TemplateKey key : values())
            {
                for (String term : key.terms)
                {
                    if (term != null && term.equalsIgnoreCase(name)) return key;
                }
            }
            return null;
        }
    }

    /** One mutation's build context: platform version, languages, appearance catalogue, colors. */
    public static final class Context
    {
        final Version version;
        final DcsPresentationParser.LanguageContext languages;
        final StyleValueBuilder.NamedColorResolver namedColors;
        /** The mutation's catalogues, read only when an appearance key needs them; null for an explicit catalogue. */
        private final DcsWriterCatalogues catalogues;
        private final DcsAvailableParameterCollection explicitAppearance;

        private Context(Version version, DcsPresentationParser.LanguageContext languages,
            DcsWriterCatalogues catalogues, DcsAvailableParameterCollection explicitAppearance,
            StyleValueBuilder.NamedColorResolver namedColors)
        {
            this.version = version == null ? Version.LATEST : version;
            this.languages = languages;
            this.catalogues = catalogues;
            this.explicitAppearance = explicitAppearance;
            this.namedColors = namedColors;
        }

        /**
         * The writer's context: the mutation's catalogues (the appearance catalogue is loaded only
         * when a body has an appearance key, once per mutation) with the call's own language
         * context, so used languages are recorded.
         */
        public static Context of(DcsWriterCatalogues catalogues,
            DcsPresentationParser.LanguageContext languages)
        {
            return new Context(catalogues.version(), languages, catalogues, null, catalogues.namedColors());
        }

        /** The platform appearance catalogue, or {@code null} when it could not be loaded. */
        DcsAvailableParameterCollection appearance()
        {
            return catalogues == null ? explicitAppearance : catalogues.appearanceCatalogue().parameters();
        }

        /** Why the appearance catalogue could not be loaded, or {@code null}. */
        String appearanceFailure()
        {
            return catalogues == null ? null : catalogues.appearanceCatalogue().failure();
        }

        /** The guard's context: the same catalogues, with a dry-run copy of their languages. */
        static Context forGuard(DcsWriterCatalogues catalogues)
        {
            DcsPresentationParser.LanguageContext languages = catalogues.languages();
            return of(catalogues, languages == null ? null : languages.dryRun());
        }

        /** A context over an explicit appearance catalogue (headless tests). */
        static Context of(Version version, DcsPresentationParser.LanguageContext languages,
            DcsAvailableParameterCollection appearance, StyleValueBuilder.NamedColorResolver namedColors)
        {
            return new Context(version, languages, null, appearance, namedColors);
        }

        Context dryRun()
        {
            return new Context(version, languages == null ? null : languages.dryRun(), catalogues,
                explicitAppearance, namedColors);
        }
    }

    /** A stored node restated as a body, with the members that have no body form. */
    static final class Restatement
    {
        final JsonObject body;
        final List<String> unsupported;

        Restatement(JsonObject body, List<String> unsupported)
        {
            this.body = body;
            this.unsupported = unsupported;
        }
    }

    // ----- build --------------------------------------------------------------------------------

    /**
     * Applies a template body to {@code target}, a detached template description (a new one, or a
     * copy of the stored one).
     *
     * @param target the description to change
     * @param spec the body: {@code name}, {@code rows} | {@code cells}, {@code parameters}
     * @param context the build context
     * @param path where an error says the body came from
     * @param authoritative whether omitted {@code rows}/{@code parameters} are reset (replace)
     * @param references collects the template-parameter names the written cells refer to
     * @return {@code null} on success, otherwise the error; {@code target} is then unusable
     */
    static String apply(DataCompositionSchemaTemplateDescription target, JsonObject spec,
        Context context, String path, boolean authoritative, Set<String> references)
    {
        String headerError = validateTemplateHeader(target, spec, path, authoritative);
        if (headerError != null) return headerError;
        String rowsError = applyRows(target, spec, context, path, authoritative, references);
        if (rowsError != null) return rowsError;
        if (spec.has(KEY_CELLS))
        {
            String error = patchCells(target, spec.get(KEY_CELLS), context, path + ".cells", references); //$NON-NLS-1$
            if (error != null) return error;
        }
        return applyParameters(target, spec, path, authoritative);
    }

    private static String validateTemplateHeader(DataCompositionSchemaTemplateDescription target,
        JsonObject spec, String path, boolean authoritative)
    {
        String members = JsonUtils.unknownMemberError(spec, path, KEY_NAME, KEY_ROWS, KEY_CELLS,
            KEY_PARAMETERS);
        if (members != null) return members;
        if (spec.has(KEY_ROWS) && spec.has(KEY_CELLS))
        {
            return "'" + path + "' carries both rows and cells. Send rows to rewrite the whole " //$NON-NLS-1$ //$NON-NLS-2$
                + "template body, or cells to patch single cells of the stored one, not both."; //$NON-NLS-1$
        }
        if (authoritative && spec.has(KEY_CELLS))
        {
            return "action='replace' rebuilds the whole template, so '" + path //$NON-NLS-1$
                + ".cells' (a patch of single stored cells) is refused. Send rows, or patch the cells " //$NON-NLS-1$
                + "with action='update'."; //$NON-NLS-1$
        }
        if (spec.has(KEY_NAME))
        {
            String name = string(spec, KEY_NAME);
            if (name == null)
            {
                return "'" + path + ".name' must be a string."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            target.setName(name);
        }
        return null;
    }

    // ----- restatement ---------------------------------------------------------------------------

    /**
     * The body that restates a stored template description or binding, in canonical form: cells as
     * {@code items}, appearance as {@code {items:[...]}}, texts as language maps. A member with no
     * body form is shown as {@code {"unsupported":"<class>: <reason>"}} and listed.
     */
    static Restatement restate(EObject node)
    {
        List<String> unsupported = new ArrayList<>();
        JsonObject body = new JsonObject();
        if (node instanceof DataCompositionSchemaGroupTemplate)
        {
            restateBinding((DataCompositionSchemaGroupTemplate)node, body, unsupported);
        }
        else if (node instanceof DataCompositionSchemaTemplateDescription)
        {
            restateTemplate((DataCompositionSchemaTemplateDescription)node, body, unsupported);
        }
        else
        {
            unsupported.add(node == null ? "no node" : node.eClass().getName() //$NON-NLS-1$
                + ": not a template or a grouping binding"); //$NON-NLS-1$
        }
        return new Restatement(body, unsupported);
    }

    /** The restated body rendered as indented JSON, for a read page. */
    static String json(JsonObject body)
    {
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(body);
    }

    // ----- the guard -----------------------------------------------------------------------------

    /**
     * The reproducibility guard for a stored template description or binding: restate it, rebuild it
     * with the writer in a dry run, and compare. A node the writer would not rebuild exactly cannot
     * be replaced by a typed body without dropping a stored value.
     *
     * @param node a template description or a grouping binding
     * @param catalogues the mutation's catalogue snapshot
     * @return {@code null} when restatable, otherwise the reason
     */
    public static String restatementRefusal(EObject node, DcsWriterCatalogues catalogues)
    {
        return restatementRefusal(node, Context.forGuard(catalogues));
    }

    static String restatementRefusal(EObject node, Context context)
    {
        Restatement restated = restate(node);
        if (!restated.unsupported.isEmpty()) return restated.unsupported.get(0);
        EObject rebuilt;
        String error;
        if (node instanceof DataCompositionSchemaGroupTemplate)
        {
            DataCompositionSchemaGroupTemplate binding = SCHEMA.createDataCompositionSchemaGroupTemplate();
            error = applyBinding(binding, restated.body, "stored binding", true); //$NON-NLS-1$
            rebuilt = binding;
        }
        else
        {
            DataCompositionSchemaTemplateDescription template =
                SCHEMA.createDataCompositionSchemaTemplateDescription();
            error = apply(template, restated.body, context.dryRun(), "stored template", true, //$NON-NLS-1$
                new LinkedHashSet<>());
            rebuilt = template;
        }
        if (error != null) return "the writer rejects its own restatement: " + error; //$NON-NLS-1$
        String difference = DcsModelComparison.firstDifference(node, rebuilt);
        return difference == null ? null : "the writer would rebuild it differently (" + difference + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The guard for the stored parts an {@code update}/{@code upsert} discards: the area body when
     * the body carries {@code rows}, the parameter list when it carries {@code parameters}.
     */
    static String partRefusal(DataCompositionSchemaTemplateDescription stored, Context context,
        boolean rows, boolean parameters)
    {
        if (!rows && !parameters) return null;
        DataCompositionSchemaTemplateDescription probe = EcoreUtil.copy(stored);
        if (!rows) probe.setTemplate(null);
        if (!parameters) probe.getParameters().clear();
        return restatementRefusal(probe, context);
    }
}
