// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.List;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

public final class SemanticToolSupport
{
    private SemanticToolSupport() { }

    public static SemanticSearchService service()
    {
        var activator = Activator.getDefault();
        return activator == null ? null : activator.getSemanticSearchService();
    }

    public static String notInstalled()
    {
        return ToolResult.error("Semantic search is not installed. Install the optional semantic-search feature (EDT 2026.2+).").toJson();
    }

    public static void validateEnumArray(String key, String raw)
    {
        if (raw == null) { return; }
        try {
            var array = com.google.gson.JsonParser.parseString(raw);
            if (array.isJsonArray() && java.util.stream.StreamSupport.stream(array.getAsJsonArray().spliterator(), false)
                .allMatch(item -> item.isJsonPrimitive() && item.getAsJsonPrimitive().isString())) { return; }
        } catch (RuntimeException e) { /* Refuse malformed arrays below. */ }
        throw new IllegalArgumentException(key + "='" + raw + "' is invalid; use an array of enum strings.");
    }

    public static <E extends Enum<E>> E enumValue(Class<E> type, String key, String value)
    {
        try { return Enum.valueOf(type, value); }
        catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalArgumentException(key + "='" + value + "' is invalid; use one of "
                + Arrays.toString(type.getEnumConstants()) + ".");
        }
    }

    public static <E extends Enum<E>> Set<E> enumValues(Class<E> type, String key, List<String> values, Set<E> defaults)
    {
        if (values == null) { return defaults; }
        var result = EnumSet.noneOf(type);
        for (String value : values) { result.add(enumValue(type, key, value)); }
        return result;
    }

    public static Map<String, Object> enumArray(Class<? extends Enum<?>> type)
    {
        return Map.of("type", "array", "items", Map.of("type", "string", "enum",
            Arrays.stream(type.getEnumConstants()).map(Enum::name).toList()));
    }

    public static String coverage(SemanticSearchService.Coverage coverage)
    {
        var result = new StringBuilder("## Coverage\n\nReadiness: ").append(coverage.readiness()).append("\n\n");
        if (coverage.codeLanguages().isEmpty()) {
            result.append("Code language: unavailable.\n\n");
        } else {
            result.append("Code language: ").append(coverage.codeLanguages().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> escapeValue(entry.getValue()) + " (" + escapeValue(entry.getKey()) + ")")
                .collect(Collectors.joining("; "))).append(". Write queries in it.\n\n");
        }
        if (coverage.message() != null) {
            result.append(MarkdownUtils.escapeMarkdown(coverage.message())).append("\n\n");
        }
        if (coverage.readiness() == SemanticSearchService.Readiness.notIndexed) {
            result.append("Start indexing with `semantic_index action=start` or the indicator.\n\n");
        }
        if (coverage.keywordProgress() != null) {
            result.append("Keyword progress: ").append(coverage.keywordProgress().describe()).append("\n\n");
        }
        if (coverage.vectorProgress() != null) {
            result.append("Vector progress: ").append(coverage.vectorProgress().describe()).append("\n\n");
        }
        result.append(MarkdownUtils.tableHeader("Source", "Scope", "Indexed", "Pending", "Skipped", "Detail"));
        for (var source : coverage.sources()) {
            result.append(MarkdownUtils.tableRow(source.source().name(), source.scope(), Long.toString(source.indexed()),
                Long.toString(source.pending()), Long.toString(source.skipped()), source.detail()));
        }
        return result.toString();
    }

    private static String escapeValue(String value)
    {
        return MarkdownUtils.escapeForTable(MarkdownUtils.escapeMarkdown(value));
    }
}
