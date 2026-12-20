// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.tools.semantic.SemanticToolSupport;

public class SemanticSearchTool implements IMcpTool
{
    private static final String PROJECTS = "projects";
    private static final String QUERY = "query";
    private static final String MODULE_KINDS = "moduleKinds";
    private static final String VISIBILITY = "visibility";
    private static final String SOURCES = "sources";

    public static final String NAME = "semantic_search";
    private static final int DEFAULT_TOP = 20;
    private static final int MAX_LIMIT = 50;
    private static final String HYBRID_DROPPED = "hybrid requested but not applied: ";
    private static final String OUT_OF_SCOPE = "outside the indexed scope";
    private final Supplier<SemanticSearchService> service;

    public SemanticSearchTool() { this(SemanticToolSupport::service); }
    SemanticSearchTool(Supplier<SemanticSearchService> service) { this.service = service; }

    @Override public String getName() { return NAME; }
    @Override public String getDescription()
    {
        return "Find existing BSL methods by meaning (also project documentation and Gherkin tests). "
            + "Matches each method's name, signature and doc comment, not its body: use search_in_code for exact text in code. "
            + "Write the query in an indexed project's code language (named in every result).";
    }
    @Override public ResponseType getResponseType() { return ResponseType.MARKDOWN; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .property(PROJECTS, "Limit hits to these projects; omit to search the whole workspace.", Map.of("type", "array", "items", Map.of("type", "string")))
            .stringProperty(QUERY, "Natural language or identifier.", true)
            .property(MODULE_KINDS, "Methods only; defaults to indexed scope.", SemanticToolSupport.enumArray(ModuleKind.class))
            .enumProperty(VISIBILITY, "Methods only; defaults to exported.", "publicApi", "internalApi", "exported", "all")
            .booleanProperty("includeDeprecated", "Include deprecated methods (default true).")
            .booleanProperty("hybrid", "Also rank by the query's words when it is in the code language (default false: by meaning only).")
            .property(SOURCES, "Defaults to all three sources.", SemanticToolSupport.enumArray(Source.class))
            .integerProperty("top", "How many best-ranked candidates to return besides exact-name matches (default 20, maximum 100).")
            .integerProperty(McpKeys.LIMIT, "Page size (default top, maximum 50).")
            .integerProperty("offset", "Number of hits to skip (default 0).")
            .build();
    }

    @Override public String execute(Map<String, String> params)
    {
        var required = JsonUtils.requireArgument(params, QUERY, ". Provide natural language or an identifier.");
        if (required != null) { return required; }
        SearchRequest request;
        try {
            var projects = projects(params.get(PROJECTS));
            String query = JsonUtils.extractStringArgument(params, QUERY);
            if (query.isBlank()) { throw new IllegalArgumentException("query is blank; provide natural language or an identifier."); }
            var kinds = SemanticToolSupport.enumValues(ModuleKind.class, MODULE_KINDS,
                JsonArrayArguments.extractArrayArgument(params, MODULE_KINDS), Set.of());
            String visibility = JsonUtils.extractStringArgument(params, VISIBILITY);
            var scope = visibility == null ? Visibility.exported
                : SemanticToolSupport.enumValue(Visibility.class, VISIBILITY, visibility);
            boolean deprecated = JsonUtils.extractBooleanArgument(params, "includeDeprecated", true, true);
            boolean hybrid = JsonUtils.extractBooleanArgument(params, "hybrid", false, true);
            var sources = SemanticToolSupport.enumValues(Source.class, SOURCES,
                JsonArrayArguments.extractArrayArgument(params, SOURCES), EnumSet.allOf(Source.class));
            if (sources.isEmpty()) { throw new IllegalArgumentException("sources is empty; select at least one source."); }
            int top = JsonNumbers.extractStrictInt(params, "top", DEFAULT_TOP, 1, SemanticSearchService.MAX_TOP);
            String rawLimit = JsonUtils.extractStringArgument(params, McpKeys.LIMIT);
            Integer requestedLimit = params.containsKey(McpKeys.LIMIT)
                ? JsonNumbers.parseIntegralInt(rawLimit) : Integer.valueOf(Math.min(top, MAX_LIMIT));
            if (requestedLimit == null) {
                Long integral = JsonNumbers.parseIntegralLong(rawLimit);
                String problem = integral == null ? "is invalid or out of range" : "is out of range";
                throw new IllegalArgumentException("limit='" + (integral == null ? rawLimit : integral) + "' " + problem
                    + "; use a positive integer; maximum page size is " + MAX_LIMIT + ".");
            }
            if (requestedLimit < 1) {
                throw new IllegalArgumentException("limit='" + requestedLimit + "' must be a positive integer; maximum page size is " + MAX_LIMIT + ".");
            }
            int limit = Pagination.clampLimit(requestedLimit, MAX_LIMIT);
            int offset = JsonNumbers.extractStrictInt(params, "offset", 0, 0, Integer.MAX_VALUE);
            request = new SearchRequest(projects, query, kinds, scope, deprecated, sources, limit, offset, hybrid, top);
        } catch (IllegalArgumentException e) {
            return ToolResult.error(e.getMessage()).toJson();
        }
        try {
            var provider = service.get();
            if (provider == null) { return SemanticToolSupport.notInstalled(); }
            return render(provider.search(request), request.offset(), request.top(), SemanticToolSupport.scrub(provider));
        } catch (RuntimeException e) {
            return ToolResult.error("Semantic search failed: " + SemanticToolSupport.guidance(SemanticToolSupport.failureSentence(e)) + " " + SemanticToolSupport.checkIndex()).toJson();
        }
    }

    private static Set<String> projects(String raw)
    {
        if (raw == null) { return Set.of(); }
        try {
            if (!raw.stripLeading().startsWith("[")) {
                if (raw.stripLeading().startsWith("{") || raw.isBlank()) { throw new IllegalArgumentException(); }
                var names = JsonArrayArguments.extractArrayArgument(Map.of(PROJECTS, raw), PROJECTS);
                if (names == null || names.isEmpty() || raw.split(",", -1).length != names.size()) { throw new IllegalArgumentException(); }
                return Set.copyOf(names);
            }
            var array = com.google.gson.JsonParser.parseString(raw).getAsJsonArray();
            var names = new java.util.LinkedHashSet<String>();
            for (var value : array) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank()) {
                    throw new IllegalArgumentException();
                }
                names.add(value.getAsString());
            }
            return Set.copyOf(names);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("projects='" + raw + "' must be nonblank indexed project names (array or comma-separated, no empty elements); omit projects for the whole workspace.");
        }
    }

    private static String render(SearchResult result, int offset, int top, java.util.function.UnaryOperator<String> scrubber)
    {
        var out = new StringBuilder();
        if (result.coverage().message() != null && result.coverage().message().startsWith("Keyword-only (BM25): the query model is starting")) {
            out.append("Ranking: keyword-only for this call (the query model is starting); repeat the call in a few seconds\n\n");
        }
        String message = result.coverage().message();
        int dropped = message == null ? -1 : message.indexOf(HYBRID_DROPPED);
        if (dropped >= 0) {
            int end = message.indexOf(". ", dropped);
            out.append("Ranking: dense only for this call; hybrid not applied: ")
                .append(SemanticToolSupport.prose(scrubber.apply(
                    message.substring(dropped + HYBRID_DROPPED.length(), end < 0 ? message.length() : end))))
                .append("\n\n");
        }
        result.coverage().sources().stream()
            .filter(source -> source.detail() != null && source.detail().contains(OUT_OF_SCOPE))
            .findFirst().ifPresent(source -> out.append("Scope: the requested moduleKinds/visibility include methods the index does not hold (indexed scope ")
                .append(source.scope()).append("); ask the user to widen Preferences > MCP Server > Semantic search > General > Indexing > Scope, or find them with search_in_code\n\n"));
        out.append("# Semantic search\n\n");
        out.append(SemanticToolSupport.coverage(result.coverage(), scrubber));
        out.append("\n**Found:** ").append(result.total())
            .append(" (exact-name matches plus at most top=").append(top).append(" ranked hits)");
        if (result.hits().isEmpty() && offset >= result.total() && offset > 0) {
            out.append(" (offset beyond the last hit)");
        } else {
            out.append(Pagination.pageNotice(offset, result.hits().size(), result.total()));
        }
        out.append("\n\n").append(MarkdownUtils.tableHeader("Source", "Project", "Location", "Lines", "Title / locator", "Text"));
        for (var hit : result.hits()) {
            var location = hit.location();
            String title = hitTitle(hit);
            String text = hitText(hit);
            out.append(MarkdownUtils.tableRow(hit.source().name(), location.projectName(), locationOf(hit, scrubber),
                location.startLine() + "-" + location.endLine(), title, text));
        }
        return out.toString();
    }

    /**
     * Where a hit is: a method by its module's {@code fqn moduleType}; a document or scenario by its file, a project
     * folder named by the project, and no other private location shown. Index content is read as stored.
     */
    static String locationOf(Hit hit, java.util.function.UnaryOperator<String> scrubber)
    {
        String path = hit.location().path();
        if (hit instanceof MethodHit && path != null && !path.isEmpty())
        {
            return ModuleAddressAnswer.ofSourcePath(path).label();
        }
        return scrubber.apply(path);
    }

    /** The title/locator cell of one hit: the method locator, the doc headings or the test scenario. */
    private static String hitTitle(Hit hit)
    {
        if (hit instanceof MethodHit method) {
            return method.signature() + (method.deprecated() ? " [deprecated]" : "")
                + "; methodName=" + method.methodName() + "; declaration=" + method.declarationOrdinal()
                + "; hash=" + method.contentHash() + "; read with "
                + (method.duplicateName() ? "read_module_source startLine/endLine" : "read_method_source")
                + " by the module's fqn and moduleType";
        }
        if (hit instanceof DocumentationHit doc) {
            return String.join(" > ", doc.headings());
        }
        var test = (TestHit) hit;
        return "scenario: " + test.feature() + " > " + test.scenario() + " tags=" + test.tags()
            + "; steps are not indexed: read the file at these lines";
    }

    /** The text cell of one hit, led by its match evidence and KNN score when it has them. */
    private static String hitText(Hit hit)
    {
        Float similarity = null;
        String match = null;
        if (hit instanceof DocumentationHit doc) {
            similarity = doc.similarity();
            match = doc.match();
        } else if (hit instanceof TestHit test) {
            similarity = test.similarity();
            match = test.match();
        }
        String separator = similarity == null ? "" : "; "; //$NON-NLS-1$ //$NON-NLS-2$
        String score = similarity == null ? "" : "KNN score: " + similarity; //$NON-NLS-1$ //$NON-NLS-2$
        String evidence = match == null ? "" : match + separator; //$NON-NLS-1$
        return match == null && similarity == null ? hit.text()
            : evidence + score + "\n" + hit.text(); //$NON-NLS-1$
    }
}
