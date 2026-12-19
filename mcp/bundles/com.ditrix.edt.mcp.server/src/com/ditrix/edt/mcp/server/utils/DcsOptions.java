/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTableGroup;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/** Builds the version-aware vocabularies accepted by DCS writes. */
public final class DcsOptions
{
    private DcsOptions()
    {
        // Utility class
    }

    /**
     * The DCS root an options request reads: its normalized FQN, its kind, and the transaction-local
     * root object, which may be {@code null} when the root has no content yet.
     */
    public record OptionsRoot(String rootFqn, TargetKind targetKind, EObject root)
    {
    }

    public static Result render(OptionsRoot target, DcsAddress address, String type, String configurationLanguage,
        Version version, Integer requestedLimit, int offset)
    {
        TargetKind targetKind = target.targetKind();
        DcsReadPointers.OptionsNode node =
            DcsReadPointers.resolveOptionsNode(target.rootFqn(), target.root(), address);
        if (!node.isSuccess())
        {
            return Result.failure(node.error);
        }
        String refusal = validate(targetKind, address, type, node);
        if (refusal != null) return Result.failure(refusal);

        String language = configurationLanguage == null ? "en" : configurationLanguage; //$NON-NLS-1$
        DcsPresentationParser.LanguageContext languages = new DcsPresentationParser.LanguageContext(
            Collections.singletonList(language), language);
        List<Option> options = new ArrayList<>();
        refusal = DcsParameterOptions.load(options, targetKind, address, type, node, version, languages);
        if (refusal != null) return Result.failure(refusal);
        DcsBodyOptions.addBodyEnums(options, bodyType(node.value, type));
        return page(address, type, languages, options, requestedLimit, offset);
    }

    private static String validate(TargetKind targetKind, DcsAddress address, String type,
        DcsReadPointers.OptionsNode node)
    {
        if (targetKind == TargetKind.FORM && !"conditionalAppearance".equals(type)) //$NON-NLS-1$
        {
            return "A form DCS root supports options only for " //$NON-NLS-1$
                + "type='conditionalAppearance'; got type='" + type + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (targetKind == TargetKind.DYNAMIC_LIST
            && ("chart".equals(type) || insideChart(node.value))) //$NON-NLS-1$
        {
            // The dynamic-list writer refuses every chart change, so no chart vocabulary applies.
            return "A dynamic list draws no chart, so '" + address //$NON-NLS-1$
                + "' has no writable chart options. Charts are authored in a report or template " //$NON-NLS-1$
                + "schema's defaultSettings or variants; request type='chart' options there."; //$NON-NLS-1$
        }
        if (address.hasPointer() && node.actualType != null && !type.equals(node.actualType))
        {
            return "Type '" + type + "' does not match options target '" //$NON-NLS-1$ //$NON-NLS-2$
                + address + "' (its type is '" + node.actualType + "')."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    private static String bodyType(Object value, String type)
    {
        // A group-field address is written by applyGroupField: only its own members apply.
        if (value instanceof DataCompositionGroupField) return "groupField"; //$NON-NLS-1$
        // A points/series/rows/columns group is typed as its chart/table but written as a grouping.
        boolean axisGroup = value instanceof DataCompositionChartGroup
            || value instanceof DataCompositionTableGroup;
        return axisGroup ? "grouping" : type; //$NON-NLS-1$
    }

    private static Result page(DcsAddress address, String type, DcsPresentationParser.LanguageContext languages,
        List<Option> options, Integer requestedLimit, int offset)
    {
        int limit = Pagination.clampLimit(requestedLimit == null ? Pagination.DEFAULT_LIMIT
            : requestedLimit.intValue(), Pagination.MAX_LIMIT);
        int start = Math.min(offset, options.size());
        int end = Math.min(options.size(), start + limit);
        StringBuilder markdown = new StringBuilder();
        markdown.append("# DCS write options\n\n") //$NON-NLS-1$
            .append("**Address:** `").append(address).append("`\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Type:** `").append(type).append("`\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Configuration language:** `").append(languages.configurationCode()) //$NON-NLS-1$
            .append("`\n\n") //$NON-NLS-1$
            .append("Parameter names below are the spelling a write stores in this project. ") //$NON-NLS-1$
            .append("The other English/Russian spelling is also accepted on input.\n\n") //$NON-NLS-1$
            .append("Declared value type is the concrete value accepted by writes; when platform ") //$NON-NLS-1$
            .append("metadata carries multiple entries, this is the writable catalogue default.\n\n") //$NON-NLS-1$
            .append(MarkdownUtils.tableHeader("Kind", "Name/member", "Declared value type", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Allowed platform literals")); //$NON-NLS-1$
        for (int i = start; i < end; i++)
        {
            Option option = options.get(i);
            markdown.append(MarkdownUtils.tableRow(option.kind, option.name, option.valueType,
                String.join(", ", option.literals))); //$NON-NLS-1$
        }
        markdown.append("\n**Total:** ").append(options.size()).append(" options\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Page:** offset ").append(start).append(", showing ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(end - start).append("\n"); //$NON-NLS-1$
        if (end < options.size())
        {
            markdown.append("\n**Next offset:** `").append(end).append("`\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return Result.success(markdown.toString());
    }

    /** Whether the options node is a chart or lies inside one (an axis group, group field, measure). */
    private static boolean insideChart(Object value)
    {
        for (EObject current = value instanceof EObject ? (EObject)value : null; current != null;
            current = current.eContainer())
        {
            if (current instanceof DataCompositionChart) return true;
        }
        return false;
    }

    static final class Option
    {
        final String kind;
        final String name;
        final String valueType;
        final List<String> literals;

        Option(String kind, String name, String valueType, List<String> literals)
        {
            this.kind = kind;
            this.name = name;
            this.valueType = valueType;
            this.literals = literals;
        }
    }

    public static final class Result
    {
        private final String markdown;
        private final String error;

        private Result(String markdown, String error)
        {
            this.markdown = markdown;
            this.error = error;
        }

        static Result success(String markdown)
        {
            return new Result(markdown, null);
        }

        static Result failure(String error)
        {
            return new Result(null, error);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public String markdown()
        {
            return markdown;
        }

        public String error()
        {
            return error;
        }
    }
}
