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
    public String embedText() {
        return source == Source.documentation
            ? relative + "\n" + String.join(" > ", headings) + "\n" + text
            : relative + "\n" + feature + "\n" + scenario + "\n" + String.join(" ", tags) + "\n" + FolderChunker.scenarioBody(text, part) + "\n" + header;
    }
}
