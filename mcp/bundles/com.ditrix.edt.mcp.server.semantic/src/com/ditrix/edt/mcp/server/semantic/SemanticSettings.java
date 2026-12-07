// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.time.Duration;
import java.util.Map;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.ModuleKind;

record SemanticSettings(boolean enabled, Scope scope, Duration maximumRun, Map<String, String> environment)
{
    String providerKind() { return environment.getOrDefault("EDT_MCP_SEMANTIC_PROVIDER", "builtin"); }
    int remoteDirtyCap() { return Integer.parseInt(environment.getOrDefault("EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP", "500")); }
    int embeddingBatchSize() { return Integer.parseInt(environment.getOrDefault("EDT_MCP_SEMANTIC_BATCH_SIZE", "64")); }
    java.nio.file.Path cachePath() {
        return java.nio.file.Path.of(environment.getOrDefault("EDT_MCP_SEMANTIC_CACHE_DIR",
            java.nio.file.Path.of(System.getProperty("user.home"), ".edt-mcp", "semantic-cache").toString()));
    }
    @Override public String toString() { return "SemanticSettings[" + scope + ", " + providerKind() + "]"; }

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
        var settings = new SemanticSettings(Boolean.parseBoolean(enabled), scope, Duration.ofMinutes(minutes),
            env.entrySet().stream().filter(e -> e.getKey().startsWith("EDT_MCP_SEMANTIC_"))
                .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue)));
        if (settings.remoteDirtyCap() < 0) { throw new IllegalArgumentException("EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP must be non-negative"); }
        if (settings.embeddingBatchSize() < 1 || settings.embeddingBatchSize() > 256) {
            throw new IllegalArgumentException("EDT_MCP_SEMANTIC_BATCH_SIZE must be 1..256");
        }
        return settings;
    }
}
