/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.search;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.problems.ExactObjectScope;
import com.ditrix.edt.mcp.server.tools.problems.ProblemFields;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ObjectScopeFilter;
import com.ditrix.edt.mcp.server.utils.SearchScope;

/**
 * The scope parameters of the full-text search tools: {@code objects} (loose substring over each hit's FQN) and
 * {@code objectFqns} (exact addresses, resolved like get_markers resolves them), mutually exclusive, and for
 * {@code search_in_code} the {@code moduleTypes} filter. Read in {@code execute} on the calling thread, before any
 * scan starts.
 */
public final class SearchScopeArguments
{
    /** Input param: the module kinds search_in_code reads. */
    public static final String PARAM_MODULE_TYPES = "moduleTypes"; //$NON-NLS-1$

    private final SearchScope scope;
    private final ExactObjectScope exact;
    private final String errorJson;

    private SearchScopeArguments(SearchScope scope, ExactObjectScope exact, String errorJson)
    {
        this.scope = scope;
        this.exact = exact;
        this.errorJson = errorJson;
    }

    /**
     * Adds {@code objects} and {@code objectFqns}.
     *
     * @param schema the tool's input schema
     * @return the schema
     */
    public static JsonSchemaBuilder addObjectScope(JsonSchemaBuilder schema)
    {
        return schema.stringArrayProperty(ProblemFields.PARAM_OBJECTS, "Loose case-insensitive SUBSTRING match " //$NON-NLS-1$
            + "against each hit's FQN ('Catalog.Goods', 'CommonModule.Calc'); mutually exclusive with objectFqns.") //$NON-NLS-1$
            .stringArrayProperty(ProblemFields.PARAM_OBJECT_FQNS, "EXACT model addresses; a file matches when its " //$NON-NLS-1$
                + "object is the address or under it. Mutually exclusive with objects; unknown addresses are " //$NON-NLS-1$
                + "reported as objectsNotFound."); //$NON-NLS-1$
    }

    /**
     * Adds {@code moduleTypes}, an array of the shared module kinds.
     *
     * @param schema the tool's input schema
     * @return the schema
     */
    public static JsonSchemaBuilder addModuleTypes(JsonSchemaBuilder schema)
    {
        // Plain strings, not an enum: the validator would refuse the Russian kind names read() accepts.
        return schema.property(PARAM_MODULE_TYPES, "Only modules of these kinds, e.g. ['ManagerModule']; " //$NON-NLS-1$
            + "text templates are excluded. " + ModuleAddressSchema.MODULE_TYPE_VALUES, //$NON-NLS-1$
            Map.of("type", "array", "items", Map.of("type", "string"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * Reads the scope of one project.
     *
     * @param params the call's arguments
     * @param projectName the project searched
     * @param moduleTypes the {@code moduleTypes} entries the tool read, empty when it declares none
     * @return the scope; check {@link #errorJson()} first
     */
    public static SearchScopeArguments read(Map<String, String> params, String projectName, List<String> moduleTypes)
    {
        List<String> objects = cleaned(JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_OBJECTS));
        List<String> objectFqns =
            cleaned(JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_OBJECT_FQNS));
        if (!objects.isEmpty() && !objectFqns.isEmpty())
        {
            return failed("Use either '" + ProblemFields.PARAM_OBJECTS + "' or '" //$NON-NLS-1$ //$NON-NLS-2$
                + ProblemFields.PARAM_OBJECT_FQNS + "', not both: '" + ProblemFields.PARAM_OBJECTS //$NON-NLS-1$
                + "' is a loose substring filter, '" + ProblemFields.PARAM_OBJECT_FQNS //$NON-NLS-1$
                + "' resolves each entry as an exact model address."); //$NON-NLS-1$
        }
        Set<BslModuleAddress.Kind> kinds = EnumSet.noneOf(BslModuleAddress.Kind.class);
        for (String token : cleaned(moduleTypes))
        {
            BslModuleAddress.Kind kind = BslModuleAddress.Kind.ofToken(token);
            if (kind == null)
            {
                return failed("Unknown " + PARAM_MODULE_TYPES + " value '" + token + "'. Use one of: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + String.join(", ", ModuleAddressSchema.moduleTypes()) + "."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            kinds.add(kind);
        }
        if (objectFqns.isEmpty())
        {
            return new SearchScopeArguments(SearchScope.of(ObjectScopeFilter.variants(objects, false), false, kinds),
                null, null);
        }
        ExactObjectScope exact = ExactObjectScope.forSearch(projectName, objectFqns);
        if (exact.errorJson() != null)
        {
            return new SearchScopeArguments(null, exact, exact.errorJson());
        }
        Set<String> variants = exact.variantsFor(projectName);
        return new SearchScopeArguments(variants == null ? SearchScope.NONE : SearchScope.of(variants, true, kinds),
            exact, null);
    }

    private static SearchScopeArguments failed(String message)
    {
        return new SearchScopeArguments(null, null, ToolResult.error(message).toJson());
    }

    /** The non-blank entries, trimmed, in request order. */
    private static List<String> cleaned(List<String> raw)
    {
        List<String> entries = new ArrayList<>();
        if (raw != null)
        {
            for (String entry : raw)
            {
                if (entry != null && !entry.isBlank())
                {
                    entries.add(entry.trim());
                }
            }
        }
        return entries;
    }

    /** @return the refusal, or {@code null} when the scope was read */
    public String errorJson()
    {
        return errorJson;
    }

    /** @return the scope; {@code null} after a refusal */
    public SearchScope scope()
    {
        return scope;
    }

    /**
     * Appends the not-found, unsupported and incomplete-scope notes of an {@code objectFqns} call, worded as
     * get_markers words them; nothing for any other call.
     *
     * @param answer the rendered answer
     * @return the answer with the notes
     */
    public String withWarnings(String answer)
    {
        if (exact == null || answer == null)
        {
            return answer;
        }
        StringBuilder md = new StringBuilder(answer);
        exact.appendWarnings(md);
        return md.toString();
    }
}
