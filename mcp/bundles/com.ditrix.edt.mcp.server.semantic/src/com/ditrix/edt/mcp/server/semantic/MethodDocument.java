// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.List;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

record MethodDocument(String project, String path, String name, int ordinal, boolean duplicate,
    String callPath, String nameWords, String signature, String description, String parameters, String returns,
    ModuleKind kind, boolean exported, boolean deprecated, List<String> regions,
    int start, int end, String hash, String language) implements IndexedDocument
{
    MethodDocument { regions = List.copyOf(regions); }

    public String key() { return project + "/" + path + "::" + name + "#" + ordinal; }

    public String embedText()
    {
        String prefix = callPath + "\n" + signature;
        int remaining = Math.max(0, 768 - prefix.length() - nameWords.length());
        String tail = description;
        if (tail.length() > remaining) {
            int boundary = Math.max(tail.lastIndexOf(". ", remaining), tail.lastIndexOf("\n", remaining));
            tail = tail.substring(0, boundary > 0 ? boundary + 1 : Math.min(remaining, tail.length()));
            if (!tail.isEmpty() && Character.isHighSurrogate(tail.charAt(tail.length() - 1))) {
                tail = tail.substring(0, tail.length() - 1);
            }
        }
        return prefix + "\n" + tail + "\n" + nameWords;
    }

    String visibility()
    {
        if (regions.stream().anyMatch(r -> r.equalsIgnoreCase("Public") || r.equalsIgnoreCase("ПрограммныйИнтерфейс"))) {
            return "publicApi";
        }
        if (regions.stream().anyMatch(r -> r.equalsIgnoreCase("Internal") || r.equalsIgnoreCase("СлужебныйПрограммныйИнтерфейс"))) {
            return "internalApi";
        }
        return exported ? "exported" : "private";
    }
}
