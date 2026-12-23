// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

final class UiState {
    private static final String DOWNLOADING = "downloading";
    private static final String STOPPING = "Stopping";
    private static final String INDEXING = "indexing";
    private static final String STOPPED = "stopped";

    // Parsed from KeywordSearchService.folderCoverage's detail.
    private static final java.util.regex.Pattern MATCHING_FILES = java.util.regex.Pattern.compile("; matching files: (\\d+);");
    private static final java.util.regex.Pattern IGNORED = java.util.regex.Pattern.compile("; ignored by -: lines: (\\d+);");
    private static final java.util.regex.Pattern OTHER_KIND = java.util.regex.Pattern.compile("they hold (\\d+) (\\.feature|Markdown) files?:");
    // Ask only when this save changed a startup-bound value and the running service differs from the result.
    static boolean restartNeeded(SemanticSettings saved, SemanticSettings next, KeywordSearchService running, boolean keyChanged) {
        if (keyChanged && "openai".equals(next.providerKind())) { return true; }
        return !saved.startupBound().equals(next.startupBound()) && (running == null || running.needsRestart(next));
    }
    static java.util.Set<String> projectFilter(org.eclipse.ui.IMemento memento) {
        var projects = new java.util.TreeSet<String>();
        if (memento != null) {
            for (var child : memento.getChildren("projectFilter")) {
                if (child.getID() != null) { projects.add(child.getID()); }
            }
        }
        return projects;
    }
    static void saveProjectFilter(org.eclipse.ui.IMemento memento, java.util.Set<String> projects) {
        for (String project : projects) { memento.createChild("projectFilter", project); }
    }
    static String projectLabel(java.util.Set<String> projects) {
        if (projects.isEmpty()) { return text("allProjects"); }
        return projects.size() == 1 ? projects.iterator().next() : text("projectCount", projects.size());
    }
    static String state(Coverage coverage) {
        if (coverage.problem() != null || coverage.message().contains("breaker open")) { return text("error"); }
        if (coverage.readiness() == Readiness.stopped && coverage.message().contains("Settings changed:")) { return text("incomplete"); }
        if (coverage.message().contains(DOWNLOADING)) { return text(DOWNLOADING); }
        if (keywordIndexing(coverage)) { return text(INDEXING); }
        if (coverage.message().contains("Latest job ") || coverage.keywordProgress() != null
            && STOPPING.equals(coverage.keywordProgress().state())) { return text(STOPPED); }
        if (coverage.readiness() == Readiness.ready && incomplete(coverage)) { return text("incomplete"); }
        if (coverage.readiness() == Readiness.ready && coverage.message().startsWith("Keyword-only")) {
            return text("keywordOnly");
        }
        return text(coverage.readiness().name());
    }
    /** Whether the keyword index is warming up, clearing or counting progress, and is not stopping. */
    private static boolean keywordIndexing(Coverage coverage) {
        var progress = coverage.keywordProgress();
        return progress != null && (progress.state().startsWith("Warming up") || progress.state().equals("Clearing")
            || progress.percent() != null) && !STOPPING.equals(progress.state());
    }
    static boolean incomplete(Coverage coverage) {
        return coverage.message().contains("incomplete vectors") || coverage.message().contains("incomplete vector refresh")
            // Skipped entries (missing folder, oversize file) are permanent: the tooltip lists them, green stays reachable.
            || coverage.sources().stream().anyMatch(source -> source.pending() > 0);
    }
    static String shortState(Coverage c) {
        String label = state(c);
        if (label.equals(text(DOWNLOADING))) {
            var match = java.util.regex.Pattern.compile("downloading[^;]*?\\b(\\d+)/(\\d+) bytes").matcher(c.message());
            if (match.find()) {
                long total = Long.parseLong(match.group(2));
                if (total > 0) { label += " " + (long)(100.0 * Long.parseLong(match.group(1)) / total) + "%"; }
            }
        } else if (c.keywordProgress() != null && c.keywordProgress().percent() != null) {
            label += " " + c.keywordProgress().percent() + "%";
        }
        return label;
    }
    static String phase(PhaseProgress p) {
        if (p == null) { return text("unknown"); }
        String state = switch (p.state()) {
            case "Indexing", INDEXING -> text(INDEXING);
            case "ready", "Checkpointed" -> text("ready");
            case "notIndexed", "Not indexed" -> text("notIndexed");
            case STOPPED, STOPPING -> text(STOPPED);
            case "Warming up", "Warming up (enumerating modules)" -> text("warmingPhase");
            case "Embedding" -> text("embedding");
            case "Checkpointing" -> text("checkpointing");
            case "Waiting for modules", "Waiting for embeddings" -> text("waiting");
            case "Clearing" -> text("clearIndex");
            default -> p.state();
        };
        return state + (p.percent() == null ? "" : " " + p.percent() + "%") + " · " + (p.documentsPerSecond() == null ? text("warming")
            : text("rate", p.documentsPerSecond())) + " · " + (p.etaSeconds() == null ? text("etaUnknown")
            : text("eta", p.etaSeconds() / 60, p.etaSeconds() % 60));
    }
    static String summary(Coverage c) {
        String problem = c.problem() == null ? "" : " - " + SemanticStatusContribution.brief(c.problem());
        return shortState(c) + problem + " · " + text("keywordPhase", phase(c.keywordProgress()))
            + " · " + text("vectorPhase", phase(c.vectorProgress())) + settingsReason(c);
    }
    private static String settingsReason(Coverage c) {
        int start = c.message().indexOf("Settings changed:");
        if (start < 0) { return ""; }
        for (String tail : java.util.List.of("; start indexing.", "; the running job is indexing them.")) {
            int end = c.message().indexOf(tail, start);
            if (end >= 0) { return " - " + localizedSettings(c.message().substring(start, end + tail.length())); }
        }
        return " - " + localizedSettings(c.message().substring(start));
    }
    private static String localizedSettings(String reason) {
        return reason.replace("indexing scope", text("changedScope"))
            .replace("documentation folders", text("changedDocs")).replace("test folders", text("changedTests"));
    }
    // The note after a folder source's counts: its folders look swapped, or none of them holds a matching file.
    private static String folderNote(SourceCoverage s, String detail, boolean sourceSwapped, java.util.regex.Matcher other) {
        if (sourceSwapped) { return " - " + text("foldersSwapped", other.group(1), other.group(2)); }
        return s.indexed() == 0 && detail.contains(" files found in ") ? " - " + text("noFolderFiles") : "";
    }
    // A few short lines for a tooltip; the full coverage report stays in semantic_index status.
    static String detail(Coverage c) {
        var lines = new java.util.ArrayList<String>();
        lines.add(headline(c));
        var keyword = c.keywordProgress();
        if (c.readiness() == Readiness.indexing || keyword != null && keyword.percent() != null) {
            lines.add(text("keywordPhase", phase(keyword)));
            lines.add(text("vectorPhase", phase(c.vectorProgress())));
        }
        boolean swapped = false;
        for (var s : c.sources()) {
            String detail = s.detail() == null ? "" : s.detail();
            var other = OTHER_KIND.matcher(detail);
            boolean sourceSwapped = detail.contains("settings look swapped") && other.find();
            swapped |= sourceSwapped;
            lines.add(sourceLine(s, detail, sourceSwapped, other));
        }
        // One actionable line, not one per swapped source.
        if (swapped) { lines.add(text("foldersSwappedFix")); }
        String reason = settingsReason(c);
        if (!reason.isEmpty()) { lines.add(reason.substring(3)); }
        return String.join("\n", lines);
    }
    // The tooltip's first line: the short state, the problem and when the index was last built.
    private static String headline(Coverage c) {
        var freshness = c.freshness();
        return shortState(c) + (c.problem() == null ? "" : " - " + SemanticStatusContribution.brief(c.problem()))
            + (freshness == null || freshness.lastIndexedAtMs() == null ? ""
                : " · " + text("lastIndexed", java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .format(java.time.Instant.ofEpochMilli(freshness.lastIndexedAtMs()).atZone(java.time.ZoneId.systemDefault()))));
    }
    // One source's tooltip line: its counts, then its pending, skipped and ignored entries and its folder note.
    private static String sourceLine(SourceCoverage s, String detail, boolean sourceSwapped, java.util.regex.Matcher other) {
        var files = MATCHING_FILES.matcher(detail);
        // A folder source counts the files it found and the chunks cut from them.
        String counts = files.find() ? text("folderCounts", files.group(1), String.valueOf(s.indexed()))
            : String.valueOf(s.indexed());
        return text(s.source().name()) + ": " + counts
            + (s.pending() > 0 ? ", " + text("briefPending", s.pending()) : "")
            + (s.skipped() > 0 ? ", " + text("briefSkipped", s.skipped()) : "")
            + (ignored(detail) > 0 ? ", " + text("briefIgnored", ignored(detail)) : "")
            + folderNote(s, detail, sourceSwapped, other);
    }
    static String downloadMessage(SidecarEmbeddingProvider.DownloadPlan plan) {
        var lines = new java.util.ArrayList<String>();
        lines.add(text("downloadIntro"));
        if (plan.modelBytes() > 0) { lines.add(text("downloadModel", plan.modelBytes() / 1048576.0)); }
        if (plan.sidecarBytes() > 0) { lines.add(text("downloadSidecar", plan.sidecarBytes() / 1048576.0)); }
        lines.add(text("downloadSource", String.join(", ", plan.sources())));
        lines.add(text("downloadFolders"));
        plan.folders().forEach(folder -> lines.add(folder.toString()));
        lines.add("");
        lines.add(text("downloadAfter"));
        return String.join("\n", lines);
    }
    /** Null when the folder holds a model bundle the built-in engine loads on this device, else why it does not. */
    static String modelFolderProblem(java.nio.file.Path folder, boolean gpu) {
        try {
            new ModelStore(folder, true, ModelStore.MIRROR, null, ModelStore.bundle(gpu, true, folder)).checkBundle();
            return null;
        } catch (java.io.IOException e) { return String.valueOf(e.getMessage()); }
    }
    /** Null when the folder holds the sidecar executable, else why it does not. */
    static String sidecarFolderProblem(java.nio.file.Path folder, boolean windows) {
        String name = SidecarStore.executableName(windows);
        var file = folder.resolve(name);
        boolean usable = java.nio.file.Files.isRegularFile(file) && (windows || java.nio.file.Files.isExecutable(file));
        return usable ? null : text("sidecarMissing", name);
    }
    static String clearMessage(CacheStatus status) {
        return text("clearConfirm", status.vectorBytes() / 1048576.0, status.registeredWorkspaces());
    }
    private static long ignored(String detail) {
        var m = IGNORED.matcher(detail);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }
}
