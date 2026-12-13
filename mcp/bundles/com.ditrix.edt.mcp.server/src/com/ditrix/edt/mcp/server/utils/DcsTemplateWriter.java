/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Typed writes of a schema's area templates ({@code templates}) and grouping bindings
 * ({@code groupTemplates}, {@code groupHeaderTemplates}) under {@code type='schema'} (#662), at the
 * addresses the read prints and in the root body.
 *
 * <p>Everything is validated against the attached schema first; {@link Plan#commit} then performs
 * only the list operations the request needs, so templates and bindings the call does not touch
 * keep their objects. Integrity is judged on the resulting state: a binding this call writes must
 * name an existing template, and a template that bindings still name is not removed or renamed.
 */
public final class DcsTemplateWriter
{
    static final String TEMPLATES = DcsTemplateProjection.TEMPLATES;
    static final String GROUP_TEMPLATES = DcsTemplateProjection.GROUP_TEMPLATES;
    static final String GROUP_HEADER_TEMPLATES = DcsTemplateProjection.GROUP_HEADER_TEMPLATES;
    static final String FIELD_TEMPLATES = "fieldTemplates"; //$NON-NLS-1$
    static final String TOTAL_FIELDS_TEMPLATES = "totalFieldsTemplates"; //$NON-NLS-1$

    static final String ACTION_UPSERT = "upsert"; //$NON-NLS-1$
    static final String ACTION_REPLACE = "replace"; //$NON-NLS-1$
    static final String ACTION_REMOVE = "remove"; //$NON-NLS-1$
    static final String TYPE_SCHEMA = "schema"; //$NON-NLS-1$

    private DcsTemplateWriter()
    {
        // utility class
    }

    /** @return whether a {@code type='schema'} write addresses a template collection or one of its nodes */
    public static boolean handles(String type, List<String> segments)
    {
        return TYPE_SCHEMA.equals(type) && segments != null && !segments.isEmpty()
            && DcsTemplateProjection.isCollection(segments.get(0));
    }

    /** @return whether the address is one template or binding node */
    public static boolean isNodePath(String type, List<String> segments)
    {
        return handles(type, segments) && segments.size() == 2;
    }

    /**
     * The lexical refusals for a write at a template address, judged before any model work.
     *
     * @param action the requested write action
     * @param type the requested type token
     * @param address the parsed target
     * @param body the request body, or {@code null}
     * @return the refusal text, or {@code null}
     */
    public static String shapeRefusal(String action, String type, DcsAddress address, JsonObject body)
    {
        if (address == null || !address.hasPointer()) return null;
        String collection = address.segments().get(0);
        boolean authorable = DcsTemplateProjection.isCollection(collection);
        boolean xmlOnly = FIELD_TEMPLATES.equals(collection) || TOTAL_FIELDS_TEMPLATES.equals(collection);
        if (!authorable && !xmlOnly || !DcsTemplateProjection.isSchemaRoot(address)) return null;
        if (xmlOnly) return DcsUnsupportedAuthoring.templateCollectionRefusal(collection, address.toString());
        return DcsTemplateRequest.validateNode(action, type, address, collection, body);
    }

    /**
     * A body that patches stored cells depends on the observed grid, so it needs the hash of the
     * read it was made from, as {@code insertPosition} does.
     */
    public static boolean requiresHash(DcsAddress address, JsonObject body)
    {
        if (address == null || body == null) return false;
        if (address.hasPointer())
        {
            return TEMPLATES.equals(address.segments().get(0)) && body.has(DcsTemplateBody.KEY_CELLS);
        }
        JsonElement templates = body.get(TEMPLATES);
        if (templates == null || !templates.isJsonArray()) return false;
        for (JsonElement template : templates.getAsJsonArray())
        {
            if (template.isJsonObject() && template.getAsJsonObject().has(DcsTemplateBody.KEY_CELLS)) return true;
        }
        return false;
    }

    /** Removes the template members from a root body and returns them. */
    public static JsonObject takeRootMembers(JsonObject body)
    {
        JsonObject members = new JsonObject();
        for (String member : List.of(TEMPLATES, GROUP_TEMPLATES, GROUP_HEADER_TEMPLATES))
        {
            if (body != null && body.has(member)) members.add(member, body.remove(member));
        }
        return members;
    }

    // ----- planning ------------------------------------------------------------------------------

    /**
     * Plans a write at a template collection or node.
     *
     * @param schema the attached schema; not changed
     * @param action upsert, update, replace or remove
     * @param address the template address
     * @param body the request body, {@code null} for remove
     * @param context the build context
     * @return the plan or the refusal
     */
    public static PlanResult plan(DataCompositionSchema schema, String action, DcsAddress address,
        JsonObject body, DcsTemplateBody.Context context)
    {
        State state = new State(schema, address.rootFqn(), false);
        List<String> segments = address.segments();
        String collection = segments.get(0);
        String error;
        if (segments.size() == 1)
        {
            if (body == null) return PlanResult.failure("A body is required at '" + address + "'."); //$NON-NLS-1$ //$NON-NLS-2$
            error = TEMPLATES.equals(collection)
                ? DcsTemplateChanges.upsert(state, body, context, address.toString())
                : DcsTemplateBindings.upsert(state, collection, body, address.toString());
        }
        else
        {
            error = TEMPLATES.equals(collection)
                ? DcsTemplateChanges.changeNode(state, action, segments.get(1), body, context, address)
                : DcsTemplateBindings.changeNode(state, action, collection, segments.get(1), body, address);
        }
        return DcsTemplateChecks.finish(state, error);
    }

    /**
     * Plans the template members of a bare-root body. {@code replace} rebuilds the three
     * collections from the body alone; {@code upsert} keys templates by name and bindings by
     * grouping and template type.
     */
    public static PlanResult planRoot(DataCompositionSchema schema, String action, DcsAddress address,
        JsonObject members, DcsTemplateBody.Context context)
    {
        boolean replace = ACTION_REPLACE.equals(action);
        State state = new State(schema, address.rootFqn(), replace);
        String error = DcsTemplateRequest.applyRoot(state, members, context);
        return DcsTemplateChecks.finish(state, error);
    }

    // ----- state, plan and result ----------------------------------------------------------------

    /** The planned contents of the three collections, holding the attached objects that stay. */
    static final class State
    {
        final DataCompositionSchema schema;
        final String rootFqn;
        final List<DataCompositionSchemaTemplateDescription> templates;
        final List<DataCompositionSchemaGroupTemplate> groupTemplates;
        final List<DataCompositionSchemaGroupTemplate> groupHeaderTemplates;
        final Map<DataCompositionSchemaTemplateDescription, Set<String>> writtenTemplates = new IdentityHashMap<>();
        final Map<DataCompositionSchemaGroupTemplate, String> writtenBindings = new IdentityHashMap<>();
        final List<String> warnings = new ArrayList<>();
        int templateCount;
        int groupTemplateCount;
        int groupHeaderTemplateCount;

        State(DataCompositionSchema schema, String rootFqn, boolean cleared)
        {
            this.schema = schema;
            this.rootFqn = rootFqn;
            this.templates = cleared ? new ArrayList<>() : new ArrayList<>(schema.getTemplates());
            this.groupTemplates = cleared ? new ArrayList<>() : new ArrayList<>(schema.getGroupTemplates());
            this.groupHeaderTemplates = cleared ? new ArrayList<>()
                : new ArrayList<>(schema.getGroupHeaderTemplates());
            if (cleared)
            {
                templateCount = schema.getTemplates().size();
                groupTemplateCount = schema.getGroupTemplates().size();
                groupHeaderTemplateCount = schema.getGroupHeaderTemplates().size();
            }
        }

        List<DataCompositionSchemaGroupTemplate> bindings(String collection)
        {
            return GROUP_TEMPLATES.equals(collection) ? groupTemplates : groupHeaderTemplates;
        }

        void wroteTemplate(DataCompositionSchemaTemplateDescription template, Set<String> references)
        {
            writtenTemplates.put(template, references);
            templateCount++;
        }

        void wroteBinding(String collection, DataCompositionSchemaGroupTemplate binding)
        {
            writtenBindings.put(binding, collection);
            countBinding(collection);
        }

        void countBinding(String collection)
        {
            if (GROUP_TEMPLATES.equals(collection)) groupTemplateCount++;
            else groupHeaderTemplateCount++;
        }

        List<Integer> templatesNamed(String name, boolean ignoreCase)
        {
            List<Integer> result = new ArrayList<>();
            for (int i = 0; i < templates.size(); i++)
            {
                String candidate = templates.get(i).getName();
                if (candidate != null && (ignoreCase ? candidate.equalsIgnoreCase(name) : candidate.equals(name)))
                {
                    result.add(Integer.valueOf(i));
                }
            }
            return result;
        }

        /** The index the read's selector names, by the read's own rule; -1 when none. */
        int templateIndex(String selector)
        {
            for (int i = 0; i < templates.size(); i++)
            {
                if (selector.equals(selector(i))) return i;
            }
            return -1;
        }

        private String selector(int index)
        {
            DataCompositionSchemaTemplateDescription template = templates.get(index);
            String name = template.getName();
            return name == null || name.isEmpty() || DcsAddress.isZeroBasedIndex(name)
                || templatesNamed(name, false).size() != 1 ? Integer.toString(index) : name;
        }

        String selectors()
        {
            List<String> result = new ArrayList<>();
            for (int i = 0; i < templates.size(); i++) result.add(selector(i));
            return result.isEmpty() ? "(none)" : String.join(", ", result); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** The read's address of a planned template that is still the attached one. */
        DcsAddress templateAddress(int index)
        {
            return DcsAddress.parse(DcsAddress.render(rootFqn, List.of(TEMPLATES, selector(index))))
                .address();
        }

    }

    /** Names of the groupings (group, table group, chart group) of the default settings and variants. */
    static Set<String> groupingNames(DataCompositionSchema schema)
    {
        return DcsTemplateChecks.groupingNames(schema);
    }

    static <T> int indexOf(List<T> list, T item)
    {
        for (int i = 0; i < list.size(); i++)
        {
            if (list.get(i) == item) return i;
        }
        return -1;
    }

    /** A validated template write; {@link #commit} is its only model change. */
    public static final class Plan
    {
        private final List<DataCompositionSchemaTemplateDescription> templates;
        private final List<DataCompositionSchemaGroupTemplate> groupTemplates;
        private final List<DataCompositionSchemaGroupTemplate> groupHeaderTemplates;
        private final Summary summary;

        Plan(List<DataCompositionSchemaTemplateDescription> templates,
            List<DataCompositionSchemaGroupTemplate> groupTemplates,
            List<DataCompositionSchemaGroupTemplate> groupHeaderTemplates, Summary summary)
        {
            this.templates = templates;
            this.groupTemplates = groupTemplates;
            this.groupHeaderTemplates = groupHeaderTemplates;
            this.summary = summary;
        }

        /** Brings the attached collections to the planned contents with minimal list operations. */
        public void commit(DataCompositionSchema schema)
        {
            reconcile(schema.getTemplates(), templates);
            reconcile(schema.getGroupTemplates(), groupTemplates);
            reconcile(schema.getGroupHeaderTemplates(), groupHeaderTemplates);
        }

        public Summary summary()
        {
            return summary;
        }

        private static <T> void reconcile(EList<T> actual, List<T> wanted)
        {
            Set<T> keep = Collections.newSetFromMap(new IdentityHashMap<>());
            keep.addAll(wanted);
            for (int i = actual.size() - 1; i >= 0; i--)
            {
                if (!keep.contains(actual.get(i))) actual.remove(i);
            }
            for (int i = 0; i < wanted.size(); i++)
            {
                T item = wanted.get(i);
                if (i < actual.size() && actual.get(i) == item) continue;
                int at = indexOf(actual, item);
                if (at >= 0) actual.move(i, at);
                else actual.add(i, item);
            }
        }
    }

    /** What a template write did, for the tool's result. */
    public static final class Summary
    {
        private final int templates;
        private final int groupTemplates;
        private final int groupHeaderTemplates;
        private final List<String> warnings;

        Summary(int templates, int groupTemplates, int groupHeaderTemplates, List<String> warnings)
        {
            this.templates = templates;
            this.groupTemplates = groupTemplates;
            this.groupHeaderTemplates = groupHeaderTemplates;
            this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
        }

        public int templates()
        {
            return templates;
        }

        public int groupTemplates()
        {
            return groupTemplates;
        }

        public int groupHeaderTemplates()
        {
            return groupHeaderTemplates;
        }

        public List<String> warnings()
        {
            return warnings;
        }

        /** {@code templates=N, groupTemplates=N, groupHeaderTemplates=N}. */
        public String counts()
        {
            Map<String, Integer> counts = new LinkedHashMap<>();
            counts.put(TEMPLATES, Integer.valueOf(templates));
            counts.put(GROUP_TEMPLATES, Integer.valueOf(groupTemplates));
            counts.put(GROUP_HEADER_TEMPLATES, Integer.valueOf(groupHeaderTemplates));
            List<String> parts = new ArrayList<>();
            counts.forEach((key, value) -> parts.add(key + "=" + value)); //$NON-NLS-1$
            return String.join(", ", parts); //$NON-NLS-1$
        }
    }

    /** A plan or the refusal that stopped it. */
    public static final class PlanResult
    {
        private final Plan plan;
        private final String error;

        private PlanResult(Plan plan, String error)
        {
            this.plan = plan;
            this.error = error;
        }

        static PlanResult success(Plan plan)
        {
            return new PlanResult(plan, null);
        }

        static PlanResult failure(String error)
        {
            return new PlanResult(null, error);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public Plan plan()
        {
            return plan;
        }

        public String error()
        {
            return error;
        }
    }
}
