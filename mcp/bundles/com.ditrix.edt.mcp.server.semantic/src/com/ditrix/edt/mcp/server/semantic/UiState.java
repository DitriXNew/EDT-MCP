// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

final class UiState {
    static String state(Coverage coverage) {
        if (coverage.message().contains("downloading")) { return text("downloading"); }
        if (coverage.keywordProgress() != null && (coverage.keywordProgress().state().startsWith("Warming up")
            || coverage.keywordProgress().state().equals("Clearing") || coverage.keywordProgress().percent() != null)
            && !"Stopping".equals(coverage.keywordProgress().state())) { return text("indexing"); }
        if (coverage.message().contains("Latest job ") || coverage.keywordProgress() != null
            && "Stopping".equals(coverage.keywordProgress().state())) { return text("stopped"); }
        if (coverage.readiness() == Readiness.ready && coverage.message().startsWith("Keyword-only")) {
            return text("keywordOnly");
        }
        return text(coverage.readiness().name());
    }
    static String shortState(Coverage c) {
        String label = state(c);
        if (label.equals(text("downloading"))) {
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
            case "Indexing", "indexing" -> text("indexing");
            case "ready", "Checkpointed" -> text("ready");
            case "notIndexed", "Not indexed" -> text("notIndexed");
            case "stopped", "Stopping" -> text("stopped");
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
            + " · " + text("vectorPhase", phase(c.vectorProgress()));
    }
    static String detail(Coverage c) {
        return state(c) + " · " + c.message() + "\n" + text("language", c.codeLanguages())
            + "\n" + text("keywordPhase", phase(c.keywordProgress())) + "\n" + text("vectorPhase", phase(c.vectorProgress()));
    }
    static String clearMessage(CacheStatus status) {
        return text("clearConfirm", status.vectorBytes(), status.registeredWorkspaces());
    }
}
