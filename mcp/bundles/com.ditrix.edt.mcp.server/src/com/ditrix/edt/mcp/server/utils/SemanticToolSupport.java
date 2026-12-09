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

    public static String failureSentence(RuntimeException failure)
    {
        String message = PlatformFailures.describe(failure);
        return message.endsWith(".") ? message : message + ".";
    }

    public static String notInstalled()
    {
        return ToolResult.error("Semantic search is not installed. Install the optional semantic-search feature (EDT 2026.2+).").toJson();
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
        var result = new StringBuilder("## Coverage\n\n");
        String index = indexLine(coverage, System.currentTimeMillis(), java.time.ZoneId.systemDefault());
        if (index != null) { result.append(index).append("\n\n"); }
        result.append("Readiness: ").append(coverage.readiness()).append("\n\n");
        if (coverage.codeLanguages().isEmpty()) {
            result.append("Code language: unavailable.\n\n");
        } else {
            result.append("Code language: ").append(coverage.codeLanguages().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> escapeValue(entry.getValue()) + " (" + escapeValue(entry.getKey()) + ")")
                .collect(Collectors.joining("; "))).append(". Write queries in it.\n\n");
        }
        if (coverage.sources().stream().anyMatch(source -> source.source() != SemanticSearchService.Source.methods)) {
            result.append("For documentation and tests, write queries in the document's own language.\n\n");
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

    /**
     * The verdict an agent acts on: whether to index, when the index was last completed, and while a pass
     * runs, its job and estimated finish. Null when the provider reports no verdict.
     */
    public static String indexLine(SemanticSearchService.Coverage coverage, long nowMs, java.time.ZoneId zone)
    {
        var freshness = coverage.freshness();
        if (freshness == null) { return null; }
        String last = freshness.lastIndexedAtMs() == null ? null : time(freshness.lastIndexedAtMs(), zone);
        String start = "call semantic_index action=start: it returns a jobId; poll get_job_status with it to know when indexing ends.";
        return switch (freshness.state()) {
            case upToDate -> "Index: up to date" + (last == null ? "" : "; last indexed " + last) + ". No indexing needed.";
            case notIndexed -> "Index: not indexed yet; " + start;
            case disabled -> "Index: semantic search is disabled (EDT_MCP_SEMANTIC_ENABLED).";
            case needsIndexing -> "Index: needs indexing (" + MarkdownUtils.escapeMarkdown(String.join("; ", freshness.reasons())) + ")"
                + (last == null ? "" : "; last completed " + last) + ". Results may be stale; " + start;
            case indexing -> "Index: indexing now, job " + MarkdownUtils.inlineCode(freshness.jobId()) + " ("
                + (freshness.automaticJob() ? "an automatic refresh after a change" : "an explicit start: the user, or a semantic_index call")
                + ")" + (freshness.queuedJobId() == null ? ""
                    : "; an explicit pass " + MarkdownUtils.inlineCode(freshness.queuedJobId()) + " is queued after it")
                + "; " + finish(coverage, nowMs, zone) + ". Results come from the last published index"
                + (last == null ? "" : " (completed " + last + ")")
                + " until it ends. Do not start another pass; poll get_job_status with this jobId to know when it ends.";
        };
    }

    // The later of the keyword and vector estimates: both phases must end.
    private static String finish(SemanticSearchService.Coverage coverage, long nowMs, java.time.ZoneId zone)
    {
        Long eta = null;
        for (var phase : java.util.Arrays.asList(coverage.keywordProgress(), coverage.vectorProgress())) {
            if (phase != null && phase.etaSeconds() != null) { eta = eta == null ? phase.etaSeconds() : Math.max(eta, phase.etaSeconds()); }
        }
        if (eta == null) { return "estimated finish not known yet"; }
        long minutes = (eta + 59) / 60;
        return "estimated finish about " + time(nowMs + eta * 1000, zone) + " (in "
            + (minutes >= 60 ? minutes / 60 + " h " + minutes % 60 + " min" : minutes + " min") + ")";
    }

    private static String time(long epochMs, java.time.ZoneId zone)
    {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xxx")
            .format(java.time.Instant.ofEpochMilli(epochMs).atZone(zone));
    }

    private static String escapeValue(String value)
    {
        return MarkdownUtils.escapeForTable(MarkdownUtils.escapeMarkdown(value));
    }
}
