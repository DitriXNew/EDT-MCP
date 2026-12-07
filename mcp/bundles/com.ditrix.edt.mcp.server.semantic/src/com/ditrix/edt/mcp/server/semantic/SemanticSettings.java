// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.time.Duration;
import java.util.Map;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.ModuleKind;

record SemanticSettings(boolean enabled, Scope scope, Duration maximumRun)
{
    enum Scope
    {
        DEFAULT, EXPORTED, ALL;
        boolean includes(ModuleKind kind) { return this != DEFAULT || kind != ModuleKind.form; }
        boolean includes(MethodDocument method) { return includes(method.kind()) && (this == ALL || method.exported()); }
    }

    static SemanticSettings from(Map<String, String> env)
    {
        String enabled = env.getOrDefault("EDT_MCP_SEMANTIC_ENABLED", "true");
        if (!enabled.equalsIgnoreCase("true") && !enabled.equalsIgnoreCase("false")) {
            throw new IllegalArgumentException("EDT_MCP_SEMANTIC_ENABLED must be true or false");
        }
        Scope scope = switch (env.getOrDefault("EDT_MCP_SEMANTIC_SCOPES", "default")) {
            case "default" -> Scope.DEFAULT;
            case "exported" -> Scope.EXPORTED;
            case "all" -> Scope.ALL;
            default -> throw new IllegalArgumentException("EDT_MCP_SEMANTIC_SCOPES must be default, exported or all");
        };
        long minutes = Long.parseLong(env.getOrDefault("EDT_MCP_SEMANTIC_MAX_RUN_MINUTES", "360"));
        if (minutes < 1) { throw new IllegalArgumentException("EDT_MCP_SEMANTIC_MAX_RUN_MINUTES must be positive"); }
        return new SemanticSettings(Boolean.parseBoolean(enabled), scope, Duration.ofMinutes(minutes));
    }
}

