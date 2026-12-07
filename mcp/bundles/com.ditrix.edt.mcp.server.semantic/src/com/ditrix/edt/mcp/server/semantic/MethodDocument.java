// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.List;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

record MethodDocument(String project, String path, String name, int ordinal, boolean duplicate,
    String callPath, String nameWords, String signature, String description, String parameters, String returns,
    ModuleKind kind, boolean exported, boolean deprecated, List<String> regions,
    int start, int end, String hash, String language)
{
    MethodDocument { regions = List.copyOf(regions); }

    String key() { return project + "/" + path + "::" + name + "#" + ordinal; }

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

