/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.indexOf;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.areaTemplate.AreaTemplateParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTableGroup;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.Plan;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.PlanResult;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.State;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.Summary;

/** Checks references against the resulting template collections and gathers non-blocking warnings. */
final class DcsTemplateChecks
{
    private DcsTemplateChecks()
    {
        // Utility class
    }

    static PlanResult finish(State state, String error)
    {
        if (error == null) error = integrityError(state);
        if (error != null) return PlanResult.failure(error);
        List<String> warnings = new ArrayList<>(state.warnings);
        checkGroupings(state, warnings);
        checkParameters(state, warnings);
        return PlanResult.success(new Plan(state.templates, state.groupTemplates, state.groupHeaderTemplates,
            new Summary(state.templateCount, state.groupTemplateCount, state.groupHeaderTemplateCount, warnings)));
    }

    /**
     * Bindings this call writes must name a template of the resulting schema, spelled exactly:
     * EDT's template editor resolves a binding's template with {@code String.equals}
     * ({@code Templates.getTemplateDescription}), so {@code totalrow} does not reach
     * {@code TotalRow}. The guards that refuse (name collision, a removed or renamed template
     * still named) compare case-insensitively instead, so no two templates differ only by case.
     */
    private static String integrityError(State state)
    {
        Set<String> names = new LinkedHashSet<>();
        for (DataCompositionSchemaTemplateDescription template : state.templates)
        {
            if (template.getName() != null) names.add(template.getName());
        }
        for (Map.Entry<DataCompositionSchemaGroupTemplate, String> entry : state.writtenBindings.entrySet())
        {
            String template = entry.getKey().getTemplate();
            if (!names.contains(template))
            {
                return missingTemplate(names, template, bindingAddress(state, entry.getValue(), entry.getKey()));
            }
        }
        return null;
    }

    private static String missingTemplate(Set<String> names, String template, String address)
    {
        String spelled = null;
        for (String name : names)
        {
            if (name.equalsIgnoreCase(template)) spelled = name;
        }
        return "The binding written to '" + address //$NON-NLS-1$
            + "' names template '" + template + "', which this schema does not have. " //$NON-NLS-1$ //$NON-NLS-2$
            + (spelled == null ? "" //$NON-NLS-1$
                : "Template names are matched exactly, as EDT's template editor resolves them: " //$NON-NLS-1$
                    + "spell it '" + spelled + "'. ") //$NON-NLS-1$ //$NON-NLS-2$
            + "Existing templates: " + (names.isEmpty() ? "(none)" : String.join(", ", names)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Create the template first (or in the same root call), or name an existing one; " //$NON-NLS-1$
            + "nothing was written."; //$NON-NLS-1$
    }

    private static String bindingAddress(State state, String collection, DataCompositionSchemaGroupTemplate binding)
    {
        int index = indexOf(state.bindings(collection), binding);
        return DcsAddress.render(state.rootFqn, List.of(collection, Integer.toString(index)));
    }

    private static void checkGroupings(State state, List<String> all)
    {
        Set<String> groupings = groupingNames(state.schema);
        for (Map.Entry<DataCompositionSchemaGroupTemplate, String> entry : state.writtenBindings.entrySet())
        {
            String groupName = entry.getKey().getGroupName();
            if (groupName == null || groupName.isEmpty() || containsIgnoreCase(groupings, groupName)) continue;
            all.add("Binding '" + bindingAddress(state, entry.getValue(), entry.getKey()) + "' names grouping '" //$NON-NLS-1$ //$NON-NLS-2$
                + groupName + "', which no grouping of the default settings or of a variant carries" //$NON-NLS-1$
                + " (named groupings: " + (groupings.isEmpty() ? "none" : String.join(", ", groupings)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "). EDT does not check this; the binding takes effect once a grouping has that name."); //$NON-NLS-1$
        }
    }

    private static void checkParameters(State state, List<String> all)
    {
        for (Map.Entry<DataCompositionSchemaTemplateDescription, Set<String>> entry : state.writtenTemplates.entrySet())
        {
            if (!state.templates.contains(entry.getKey())) continue;
            List<String> undeclared = undeclared(entry.getKey(), entry.getValue());
            if (!undeclared.isEmpty())
            {
                all.add("Template '" + entry.getKey().getName() + "' refers to parameter(s) " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(", ", undeclared) + " that it does not declare in parameters. EDT " //$NON-NLS-1$ //$NON-NLS-2$
                    + "does not check this; declare them so the cells get a value."); //$NON-NLS-1$
            }
        }
    }

    private static List<String> undeclared(DataCompositionSchemaTemplateDescription template,
        Set<String> references)
    {
        Set<String> declared = new LinkedHashSet<>();
        for (AreaTemplateParameter parameter : template.getParameters())
        {
            if (parameter.getName() != null) declared.add(parameter.getName().toLowerCase(Locale.ROOT));
        }
        List<String> undeclared = new ArrayList<>();
        for (String reference : references)
        {
            if (!declared.contains(reference.toLowerCase(Locale.ROOT))) undeclared.add(reference);
        }
        return undeclared;
    }

    private static boolean containsIgnoreCase(Set<String> values, String value)
    {
        for (String candidate : values)
        {
            if (candidate.equalsIgnoreCase(value)) return true;
        }
        return false;
    }

    /** Names of the groupings (group, table group, chart group) of the default settings and variants. */
    static Set<String> groupingNames(DataCompositionSchema schema)
    {
        Set<String> result = new LinkedHashSet<>();
        List<DataCompositionSettings> settings = new ArrayList<>();
        if (schema.getDefaultSettings() != null) settings.add(schema.getDefaultSettings());
        for (SettingsVariant variant : schema.getSettingsVariants())
        {
            if (variant.getSettings() != null) settings.add(variant.getSettings());
        }
        for (DataCompositionSettings item : settings)
        {
            collectGroupings(item, result);
        }
        return result;
    }

    private static void collectGroupings(DataCompositionSettings item, Set<String> result)
    {
        var contents = item.eAllContents();
        while (contents.hasNext())
        {
            EObject object = contents.next();
            String name;
            if (object instanceof DataCompositionGroup)
            {
                name = ((DataCompositionGroup)object).getName();
            }
            else if (object instanceof DataCompositionTableGroup)
            {
                name = ((DataCompositionTableGroup)object).getName();
            }
            else if (object instanceof DataCompositionChartGroup)
            {
                name = ((DataCompositionChartGroup)object).getName();
            }
            else
            {
                name = null;
            }
            if (name != null && !name.isEmpty()) result.add(name);
        }
    }
}
