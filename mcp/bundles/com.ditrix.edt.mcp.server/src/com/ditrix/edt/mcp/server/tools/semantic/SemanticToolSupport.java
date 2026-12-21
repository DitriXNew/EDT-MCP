// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.semantic;

import java.util.Arrays;
import java.util.List;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

public final class SemanticToolSupport
{
    private SemanticToolSupport() { }

    public static SemanticSearchService service()
    {
        EdtAccess.Integration activator = EdtAccess.integration();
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

    private static boolean indexingToolsEnabled() {
        var settings = com.ditrix.edt.mcp.server.preferences.ToolSettingsService.getInstance();
        return indexingToolsEnabled(settings::isToolEnabled);
    }

    static boolean indexingToolsEnabled(java.util.function.Predicate<String> enabled) {
        return enabled.test("semantic_index") && enabled.test("get_job_status");
    }

    private static final String INDICATOR = "ask the user to start indexing from the Semantic status-bar indicator";

    public static String checkIndex() {
        return indexingToolsEnabled() ? "Check semantic_index action=status and retry." : "Check the Semantic status-bar indicator and retry.";
    }

    public static String guidance(String prose) {
        return guidance(prose, indexingToolsEnabled());
    }

    static String guidance(String prose, boolean enabled) {
        if (prose == null || enabled) { return prose; }
        return prose.replace("run semantic_index action=clearIndex, then start", "ask the user to clear and start indexing from the Semantic status-bar indicator")
            .replace("run semantic_index action=start", INDICATOR)
            .replace("call semantic_index action=start", INDICATOR)
            .replace("resume with semantic_index action=start", INDICATOR)
            .replace("confirm with semantic_index action=start", INDICATOR);
    }

    /**
     * Removes private locations from semantic text: those of this host first, so a folder inside a project is named
     * through its project, then the configured documentation and test folders outside them, each by its name.
     *
     * @param provider the service whose settings name the folders
     * @return the scrub
     */
    public static java.util.function.UnaryOperator<String> scrub(SemanticSearchService provider)
    {
        var host = com.ditrix.edt.mcp.server.utils.LocationScrubber.current();
        java.util.List<String> configured;
        try {
            configured = provider.configuredFolders();
        } catch (RuntimeException e) { // NOSONAR settings unreadable: the host roots still apply
            configured = java.util.List.of();
        }
        var folders = new com.ditrix.edt.mcp.server.utils.LocationScrubber(configured.stream()
            .map(com.ditrix.edt.mcp.server.utils.LocationScrubber.Root::folder).toList());
        return text -> folders.scrub(host.scrub(text));
    }

    public static String coverage(SemanticSearchService.Coverage coverage)
    {
        return coverage(coverage, com.ditrix.edt.mcp.server.utils.LocationScrubber.current()::scrub);
    }

    /**
     * The coverage section. Its folder lists, missing entries and problems come from the stored index: the private
     * locations in them (a project folder, the workspace, the home) are replaced by name when rendered, so an index
     * built before needs no new pass.
     */
    public static String coverage(SemanticSearchService.Coverage coverage,
        java.util.function.UnaryOperator<String> scrubber)
    {
        // Raw values first, before Markdown escaping alters their spelling; then the rendered rest.
        return scrubber.apply(coverageText(coverage, scrubber));
    }

    private static String coverageText(SemanticSearchService.Coverage coverage,
        java.util.function.UnaryOperator<String> scrub)
    {
        var result = new StringBuilder("## Coverage\n\n");
        boolean enabled = indexingToolsEnabled();
        String index = indexLine(coverage, System.currentTimeMillis(), java.time.ZoneId.systemDefault(), enabled);
        if (index != null) { result.append(index).append("\n\n"); }
        result.append("Readiness: ").append(coverage.readiness()).append("\n\n");
        if (coverage.codeLanguages().isEmpty()) {
            result.append("Code language: unavailable.\n\n");
        } else {
            result.append("Code language: ").append(coverage.codeLanguages().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> escapeValue(entry.getValue()) + " (" + escapeValue(entry.getKey()) + ")")
                .collect(Collectors.joining("; "))).append(". Keyword and hybrid ranking need queries in it; dense ranking also matches other languages.\n\n");
        }
        if (coverage.sources().stream().anyMatch(source -> source.source() != SemanticSearchService.Source.methods)) {
            result.append("For documentation and tests, write queries in the document's own language.\n\n");
        }
        if (coverage.message() != null) {
            result.append(prose(guidance(scrub.apply(coverage.message()), enabled))).append("\n\n");
        }
        if (coverage.readiness() == SemanticSearchService.Readiness.notIndexed) {
            result.append(enabled ? "Start indexing with `semantic_index action=start` or the indicator.\n\n"
                : "Please " + INDICATOR + ".\n\n");
        }
        if (coverage.keywordProgress() != null) {
            result.append("Keyword progress: ").append(coverage.keywordProgress().describe()).append("\n\n");
        }
        if (coverage.vectorProgress() != null) {
            result.append("Vector progress: ").append(coverage.vectorProgress().describe()).append("\n\n");
        }
        result.append(MarkdownUtils.tableHeader("Source", "Scope", "Indexed", "Pending", "Skipped", "Detail"));
        for (var source : coverage.sources()) {
            result.append(MarkdownUtils.tableRow(source.source().name(), scrub.apply(source.scope()), Long.toString(source.indexed()),
                Long.toString(source.pending()), Long.toString(source.skipped()), guidance(scrub.apply(source.detail()), enabled)));
        }
        return result.toString();
    }

    /**
     * The verdict an agent acts on: whether to index, when the index was last completed, and while a pass
     * runs, its job and estimated finish. Null when the provider reports no verdict.
     */
    public static String indexLine(SemanticSearchService.Coverage coverage, long nowMs, java.time.ZoneId zone)
    {
        return indexLine(coverage, nowMs, zone, indexingToolsEnabled());
    }

    static String indexLine(SemanticSearchService.Coverage coverage, long nowMs, java.time.ZoneId zone, boolean indexingToolsEnabled) {
        var freshness = coverage.freshness();
        if (freshness == null) { return null; }
        String last = freshness.lastIndexedAtMs() == null ? null : time(freshness.lastIndexedAtMs(), zone);
        String start = indexingToolsEnabled ? "call semantic_index action=start: it returns a jobId; poll get_job_status with it to know when indexing ends."
            : INDICATOR + ".";
        return switch (freshness.state()) {
            case upToDate -> "Index: no changes seen since " + (last == null ? "the last pass" : last)
                + "; changes made while EDT was closed are not detected: "
                + (indexingToolsEnabled ? "run semantic_index action=start" : INDICATOR) + " after an external update.";
            case notIndexed -> "Index: not indexed yet; " + start;
            case disabled -> "Index: semantic search is disabled (EDT_MCP_SEMANTIC_ENABLED).";
            case needsIndexing -> "Index: needs indexing (" + prose(guidance(String.join("; ", freshness.reasons()), indexingToolsEnabled)) + ")"
                + (last == null ? "" : "; last completed " + last) + ". Results may be stale; " + start;
            case indexing -> indexingLine(coverage, freshness, nowMs, zone, last, indexingToolsEnabled);
        };
    }

    /** The verdict while a pass runs: its job, a queued explicit pass, the estimated finish and what to do meanwhile. */
    private static String indexingLine(SemanticSearchService.Coverage coverage, SemanticSearchService.Freshness freshness,
        long nowMs, java.time.ZoneId zone, String last, boolean indexingToolsEnabled)
    {
        return "Index: indexing now, job " + MarkdownUtils.inlineCode(freshness.jobId()) + " ("
            + (freshness.automaticJob() ? "an automatic refresh after a change" : "an explicit start: the user, or a semantic_index call")
            + ")" + (freshness.queuedJobId() == null ? ""
                : "; an explicit pass " + MarkdownUtils.inlineCode(freshness.queuedJobId()) + " is queued after it")
            + "; " + finish(coverage, nowMs, zone) + ". Results come from the last published index"
            + (last == null ? "" : " (completed " + last + ")")
            + " until it ends. Do not start another pass; " + (indexingToolsEnabled
                ? "poll get_job_status with this jobId to know when it ends." : "watch the Semantic status-bar indicator.");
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

    // Coverage prose embeds paths, setting values and error text. Neutralize what would render as Markdown,
    // but keep tool names (intraword underscores never emphasize) and Windows backslashes readable.
    public static String prose(String text)
    {
        if (text == null) { return null; }
        return text.replace("*", "\\*").replace("`", "\\`").replace("[", "\\[").replace("]", "\\]") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
            .replace("<", "&lt;").replaceAll("(?<![\\p{L}\\p{N}])_|_(?![\\p{L}\\p{N}])", "\\\\_"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static String escapeValue(String value)
    {
        return MarkdownUtils.escapeForTable(MarkdownUtils.escapeMarkdown(value));
    }
}
