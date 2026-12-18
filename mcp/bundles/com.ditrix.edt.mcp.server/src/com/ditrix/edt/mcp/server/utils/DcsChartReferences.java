/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsChartPaths.canonical;
import static com.ditrix.edt.mcp.server.utils.DcsChartPaths.isPercentTerm;
import static com.ditrix.edt.mcp.server.utils.DcsChartPaths.lower;
import static com.ditrix.edt.mcp.server.utils.DcsChartPaths.userFieldKey;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldExpression;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.dcs.model.settings.UserField;
import com.ditrix.edt.mcp.server.utils.DcsChartSchema.FieldInfo;

/**
 * Reference guard for DCS charts. A chart draws its point (category) and series axes from
 * group fields and its values from its selection, whose items must be resources. The platform
 * stores a chart whose references resolve to nothing and then renders an empty area.
 *
 * <p>The guard is a ratchet over the whole schema: {@link #census} counts the broken chart
 * references of every settings tree (default settings and each variant), and {@link #error}
 * refuses a write after which some kind of broken reference (settings tree, role and field) is
 * more frequent than before it. A write that breaks an unchanged chart by changing the schema is
 * refused like one that adds a broken chart, and a problem that was already there in the same
 * tree never blocks an unrelated edit. Switched-off points, series and measures are not judged.</p>
 *
 * <p>Resolution mirrors EDT's available-fields rules on the schema model: data-set and calculated
 * fields group unless their use restriction forbids it, a resource is a {@code totalFields}
 * entry, a user field is a leaf with no attributes or percent fields, and paths compare
 * case-insensitively. What the model cannot prove is accepted: the attribute part of a dotted
 * path under a schema field ({@code Field.Attribute}), whose existence depends on a runtime type;
 * any unlisted field when an auto-fill query data set exists, because EDT derives such a set's
 * fields by parsing its query; and a case user field as a measure.</p>
 */
public final class DcsChartReferences
{
    /** Role of a point (category) group field. */
    public static final String ROLE_POINTS = "points"; //$NON-NLS-1$
    /** Role of a series group field. */
    public static final String ROLE_SERIES = "series"; //$NON-NLS-1$
    /** Role of a measure, an item of the chart's selection. */
    public static final String ROLE_MEASURE = "selection"; //$NON-NLS-1$

    private DcsChartReferences()
    {
        // Utility class
    }

    /** One chart reference; {@code field} is {@code null} for an automatic measure. */
    public static final class Reference
    {
        public final String role;
        public final String field;
        public final String address;
        /** {@code false} when the item or a folder or group holding it is switched off. */
        public final boolean use;

        Reference(String role, String field, String address)
        {
            this(role, field, address, true);
        }

        Reference(String role, String field, String address, boolean use)
        {
            this.role = role;
            this.field = field;
            this.address = address;
            this.use = use;
        }
    }

    /**
     * The broken chart references of a schema, in document order and counted by kind. A kind is
     * a settings tree plus role and field: within one tree a reference resolves the same way in
     * every chart, so a write may move a break between charts of one tree but never add one.
     */
    public static final class Census
    {
        private final List<Problem> problems = new ArrayList<>();
        private final List<String> keys = new ArrayList<>();
        private final Map<String, Integer> counts = new HashMap<>();

        private void add(String tree, Problem problem)
        {
            String key = tree + '\u0000' + problem.key;
            problems.add(problem);
            keys.add(key);
            counts.merge(key, Integer.valueOf(1), Integer::sum);
        }

        private int count(String key)
        {
            Integer count = counts.get(key);
            return count == null ? 0 : count.intValue();
        }

        /** Number of broken references counted. */
        public int size()
        {
            return problems.size();
        }

        private void inspect(SettingsTree tree, Map<String, DataCompositionChart> charts, DcsChartSchema schema)
        {
            Resolver resolver = new Resolver(schema, tree.settings());
            for (Map.Entry<String, DataCompositionChart> chart : charts.entrySet())
            {
                String chartAddress = tree.address() + "/" + chart.getKey(); //$NON-NLS-1$
                for (Problem problem : resolver.problems(chart.getValue(), chartAddress))
                {
                    add(tree.identity(), problem);
                }
            }
        }
    }

    /** Every point and series group field and every measure of a chart, with its address. */
    public static List<Reference> references(DataCompositionChart chart, String chartAddress)
    {
        return DcsChartSelection.references(chart, chartAddress);
    }

    /** Whether {@code planned} holds a chart that {@code current} does not hold unchanged. */
    public static boolean changesCharts(DataCompositionSettings current, DataCompositionSettings planned)
    {
        return !DcsChartTraversal.changed(charts(current), charts(planned)).isEmpty();
    }

    /**
     * The broken chart references of every settings tree of {@code schema}, judged against the
     * schema's own fields and each tree's own user fields.
     *
     * @param schema the schema, possibly {@code null}
     * @param rootFqn the canonical root the reported addresses start with
     * @return the census, empty when the schema has no chart
     */
    public static Census census(DataCompositionSchema schema, String rootFqn)
    {
        Census census = new Census();
        if (schema == null) return census;
        DcsChartSchema fields = null;
        for (SettingsTree tree : settingsTrees(schema, rootFqn))
        {
            Map<String, DataCompositionChart> charts = drawnCharts(tree.settings());
            if (charts.isEmpty()) continue;
            if (fields == null) fields = new DcsChartSchema(schema);
            census.inspect(tree, charts, fields);
        }
        return census;
    }

    private record SettingsTree(String identity, String address, DataCompositionSettings settings)
    {
    }

    private static List<SettingsTree> settingsTrees(DataCompositionSchema schema, String rootFqn)
    {
        List<SettingsTree> trees = new ArrayList<>();
        trees.add(new SettingsTree("d", DcsAddress.render(rootFqn, List.of("defaultSettings")), //$NON-NLS-1$ //$NON-NLS-2$
            schema.getDefaultSettings()));
        // The census identity of each tree: named variants by name (and rank among same-named
        // ones), unnamed ones by index, so neither kind can collide with the other.
        List<SettingsVariant> variants = schema.getSettingsVariants();
        Map<String, Integer> sameName = new HashMap<>();
        for (int i = 0; i < variants.size(); i++)
        {
            String name = variants.get(i).getName();
            boolean unnamed = name == null || name.isEmpty();
            String selector = unnamed ? Integer.toString(i) : name;
            String address = DcsAddress.render(rootFqn, List.of("variants", selector, "settings")); //$NON-NLS-1$ //$NON-NLS-2$
            String identity = unnamed ? "i" + i //$NON-NLS-1$
                : "n" + name + '\u0000' + sameName.merge(name, Integer.valueOf(1), Integer::sum); //$NON-NLS-1$
            trees.add(new SettingsTree(identity, address, variants.get(i).getSettings()));
        }
        return trees;
    }

    /**
     * Refusal when {@code after} holds more broken chart references of some kind than
     * {@code before}, or {@code null}. It lists every reference of each kind that grew.
     *
     * @param before the census of the schema before the write
     * @param after the census of the state the write leaves behind
     * @return an actionable refusal, or {@code null}
     */
    public static String error(Census before, Census after)
    {
        List<Problem> grown = new ArrayList<>();
        Set<String> kinds = new LinkedHashSet<>();
        for (int i = 0; i < after.problems.size(); i++)
        {
            String key = after.keys.get(i);
            if (after.count(key) > before.count(key))
            {
                grown.add(after.problems.get(i));
                kinds.add(key);
            }
        }
        if (grown.isEmpty()) return null;
        int added = 0;
        for (String kind : kinds)
        {
            added += after.count(kind) - before.count(kind);
        }
        return DcsChartRefusal.render(grown, added);
    }

    /** Charts of a settings tree, keyed by their address relative to the settings. */
    static Map<String, DataCompositionChart> charts(DataCompositionSettings settings)
    {
        return DcsChartTraversal.collect(settings, false);
    }

    /** Whether the chart is drawn as {@link #drawnCharts} judges it: it and every structure group above are on. */
    public static boolean isDrawn(DataCompositionChart chart)
    {
        if (!chart.isUse()) return false;
        for (EObject container = chart.eContainer(); container != null
            && !(container instanceof DataCompositionSettings); container = container.eContainer())
        {
            if (container instanceof DataCompositionGroup && !DcsChartTraversal.drawn((DataCompositionGroup)container)) return false;
        }
        return true;
    }

    /** Charts of a settings tree that are drawn: neither they nor a structure group above is off. */
    static Map<String, DataCompositionChart> drawnCharts(DataCompositionSettings settings)
    {
        return DcsChartTraversal.collect(settings, true);
    }

    /** Whether a user-field expression aggregates, outside its string literals. */
    static boolean aggregates(String expression)
    {
        return DcsChartPaths.aggregates(expression);
    }

    /** One unresolved reference, why, and the resolver that judged it. */
    static final class Problem
    {
        final Reference reference;
        final String reason;
        final String chartAddress;
        final Resolver resolver;
        /** Role and lower-case field; the two field-less measure problems get their own marker. */
        final String key;

        Problem(Reference reference, String reason, String chartAddress, Resolver resolver, String marker)
        {
            this.reference = reference;
            this.reason = reason;
            this.chartAddress = chartAddress;
            this.resolver = resolver;
            // A NUL-led marker cannot collide with a field path such as a literal '#none'.
            // A literal schema path keeps its own key; only spellings the resolver aliases share one.
            String fieldKey;
            if (reference.field == null)
            {
                fieldKey = '\u0000' + marker;
            }
            else if (resolver.schema.isSchemaPath(reference.field))
            {
                fieldKey = lower(reference.field);
            }
            else
            {
                fieldKey = canonical(reference.field);
            }
            this.key = reference.role + '\n' + fieldKey;
        }
    }

    /**
     * The fields and resources of a schema, and the user fields of one settings tree. A user
     * field maps to {@code TRUE} when it is a resource, {@code FALSE} when it is not, and
     * {@code null} when the model cannot tell.
     */
    static final class Resolver
    {
        private final DcsChartSchema schema;
        private final Map<String, String> userFields = new LinkedHashMap<>();
        private final Map<String, Boolean> userResources = new HashMap<>();

        Resolver(DcsChartSchema schema, DataCompositionSettings settings)
        {
            this.schema = schema;
            if (settings == null || settings.getUserFields() == null) return;
            for (UserField field : settings.getUserFields().getItems())
            {
                String dataPath = field.getDataPath();
                // A switched-off user field is not available to a chart.
                if (!field.isUse() || dataPath == null || dataPath.isEmpty()) continue;
                String key = userFieldKey(dataPath);
                key = key == null ? lower(dataPath) : key;
                userFields.putIfAbsent(key, dataPath);
                Boolean resource = isResource(field);
                userResources.put(key, userResources.containsKey(key)
                    ? either(userResources.get(key), resource) : resource);
            }
        }

        /** A duplicated user field is a resource if either spelling is; unknown beats "not". */
        private static Boolean either(Boolean first, Boolean second)
        {
            if (Boolean.TRUE.equals(first) || Boolean.TRUE.equals(second)) return Boolean.TRUE;
            return first == null || second == null ? null : Boolean.FALSE;
        }

        /** As EDT decides it: a total expression, or an aggregate in the detail expression. */
        private static Boolean isResource(UserField field)
        {
            if (!(field instanceof DataCompositionUserFieldExpression)) return null; // NOSONAR tri-state: null = not an expression field, never a plain no
            DataCompositionUserFieldExpression expression = (DataCompositionUserFieldExpression)field;
            String total = expression.getTotalExpression();
            return Boolean.valueOf(total != null && !total.trim().isEmpty()
                || aggregates(expression.getDetailExpression()));
        }

        List<Problem> problems(DataCompositionChart chart, String chartAddress)
        {
            List<Problem> result = new ArrayList<>();
            boolean measured = false;
            for (Reference reference : references(chart, chartAddress))
            {
                if (!reference.use)
                {
                    // A switched-off item is not drawn: it neither breaks nor measures the chart.
                    continue;
                }
                String reason;
                if (ROLE_MEASURE.equals(reference.role))
                {
                    measured = true;
                    reason = reference.field == null ? autoMeasureReason() : measureReason(reference.field);
                }
                else
                {
                    reason = groupReason(reference.field);
                }
                if (reason != null)
                {
                    result.add(new Problem(reference, reason, chartAddress, this, "#auto")); //$NON-NLS-1$
                }
            }
            if (!measured)
            {
                result.add(new Problem(new Reference(ROLE_MEASURE, null, chartAddress + "/selection"), //$NON-NLS-1$
                    "the chart has no measure, so it has nothing to draw", chartAddress, this, "#none")); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return result;
        }

        private String autoMeasureReason()
        {
            boolean available = !schema.resources.isEmpty() || userResources.containsValue(Boolean.TRUE)
                || userResources.containsValue(null);
            return available ? null
                : "the automatic measure expands to the schema's resources, and it has none"; //$NON-NLS-1$
        }

        private String measureReason(String path)
        {
            if (path.isEmpty()) return "the measure names no field"; //$NON-NLS-1$
            String key = lower(path);
            if (schema.resources.containsKey(key)) return null;
            String userKey = userFieldKey(path);
            if (userKey != null && userFields.containsKey(userKey))
            {
                return !Boolean.FALSE.equals(userResources.get(userKey)) ? null
                    : "user field '" + userFields.get(userKey) + "' has no total expression and " //$NON-NLS-1$ //$NON-NLS-2$
                        + "no aggregate in its expression, so it is not a resource"; //$NON-NLS-1$
            }
            return schemaMeasureReason(path, key);
        }

        private String schemaMeasureReason(String path, String key)
        {
            int dot = path.lastIndexOf('.');
            if (dot > 0 && isPercentTerm(path.substring(dot + 1)))
            {
                String base = path.substring(0, dot);
                if (schema.resources.containsKey(lower(base))) return null;
                String baseUserKey = userFieldKey(base);
                if (baseUserKey != null && userFields.containsKey(baseUserKey))
                {
                    return "percent fields belong to totalFields resources; user field '" //$NON-NLS-1$
                        + userFields.get(baseUserKey) + "' has none"; //$NON-NLS-1$
                }
            }
            if (schema.fields.containsKey(key))
            {
                return "'" + schema.fields.get(key).dataPath + "' is a field but not a resource"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return "no resource has this data path"; //$NON-NLS-1$
        }

        private String groupReason(String path)
        {
            if (path.isEmpty()) return "the group field names no field"; //$NON-NLS-1$
            String key = lower(path);
            FieldInfo info = schema.fields.get(key);
            if (info != null)
            {
                return info.groupable ? null
                    : "'" + info.dataPath + "' is not available for grouping (its use restriction " //$NON-NLS-1$ //$NON-NLS-2$
                        + "forbids it)"; //$NON-NLS-1$
            }
            String userKey = userFieldKey(path);
            if (userKey != null) return userGroupReason(userKey);
            // An auto-fill set may derive a data-set field under a resource's name, and such a field groups.
            if (schema.resources.containsKey(key) && !schema.autoFill)
            {
                return "'" + schema.resources.get(key) + "' is a resource; a resource cannot be a point " //$NON-NLS-1$ //$NON-NLS-2$
                    + "or series"; //$NON-NLS-1$
            }
            return schema.attributeGroupReason(path);
        }

        /** A user field groups as itself only: EDT lists it as a leaf, with no attributes. */
        private String userGroupReason(String userKey)
        {
            if (userFields.containsKey(userKey)) return null;
            for (int dot = userKey.lastIndexOf('.'); dot > 0; dot = userKey.lastIndexOf('.', dot - 1))
            {
                String head = userKey.substring(0, dot);
                if (userFields.containsKey(head))
                {
                    return "user field '" + userFields.get(head) + "' has no attributes to group by; " //$NON-NLS-1$ //$NON-NLS-2$
                        + "group by the user field itself or by an attribute of a schema field"; //$NON-NLS-1$
                }
            }
            return "no user field of these settings has this data path"; //$NON-NLS-1$
        }

        List<String> measures()
        {
            List<String> choices = new ArrayList<>(schema.resources.values());
            for (Map.Entry<String, String> entry : userFields.entrySet())
            {
                if (Boolean.TRUE.equals(userResources.get(entry.getKey()))) choices.add(entry.getValue());
            }
            return choices;
        }

        List<String> groups()
        {
            List<String> choices = new ArrayList<>();
            for (FieldInfo info : schema.fields.values())
            {
                if (info.groupable) choices.add(info.dataPath);
            }
            choices.addAll(userFields.values());
            return choices;
        }
    }
}
