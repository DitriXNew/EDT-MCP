// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.List;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

/** A section or scenario part; its vector text deliberately excludes the absolute root. */
record TextDocument(Source source, String project, String folder, String relative, List<String> headings,
    String feature, String scenario, List<String> tags, int ordinal, int part, int start, int end,
    String text, String header, String language) implements IndexedDocument {
    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
    TextDocument {
        headings = List.copyOf(headings);
        tags = List.copyOf(tags);
    }
    public String path() { return java.nio.file.Path.of(folder).resolve(relative).toString(); }
    public String address() { return source + ":" + path(); }
    public String key() {
        return source + ":" + GSON.toJson(List.of(folder, relative,
            source == Source.documentation ? headings : ordinal, part));
    }
    private String prefix() {
        return source == Source.documentation
            ? relative + "\n" + String.join(" > ", headings) + "\n"
            : relative + "\n" + feature + "\n" + scenario + "\n" + String.join(" ", tags) + "\n";
    }
    private String suffix() { return source == Source.tests ? "\n" + header : ""; }
    private static String cap(String text, int max) {
        if (text.length() <= max) { return text; }
        return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }
    private static String prefixBudget(String prefix) { return cap(prefix, FolderChunker.BUDGET / 2); }
    private static String suffixBudget(String prefix, String suffix) {
        return cap(suffix, Math.max(1, FolderChunker.BUDGET / 2 - prefixBudget(prefix).length()));
    }
    static int bodyBudget(String prefix, String suffix) {
        return FolderChunker.BUDGET - prefixBudget(prefix).length() - suffixBudget(prefix, suffix).length();
    }
    public String embedText() {
        String body = source == Source.tests ? FolderChunker.scenarioBody(text, part) : text;
        return prefixBudget(prefix()) + cap(body, bodyBudget(prefix(), suffix())) + suffixBudget(prefix(), suffix());
    }
    String keywordText() { return prefix() + text + suffix(); }
}
