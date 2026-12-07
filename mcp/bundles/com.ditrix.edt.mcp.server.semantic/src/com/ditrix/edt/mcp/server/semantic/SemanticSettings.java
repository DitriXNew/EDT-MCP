// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.ModuleKind;

record SemanticSettings(boolean enabled, Scope scope, Duration maximumRun, Map<String, String> environment,
    List<String> problems)
{
    private static final String PREFIX = "EDT_MCP_SEMANTIC_";
    String providerKind() { return environment.getOrDefault(PREFIX + "PROVIDER", "builtin"); }
    int bulkSessions() { return Integer.parseInt(environment.getOrDefault(PREFIX + "BULK_SESSIONS",
        Integer.toString(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2))))); }
    int intraThreads() { return Integer.parseInt(environment.getOrDefault(PREFIX + "INTRA_THREADS",
        Integer.toString(Math.min(2, Runtime.getRuntime().availableProcessors())))); }
    Duration idleTimeout() { return Duration.ofMinutes(Integer.parseInt(environment.getOrDefault(PREFIX + "IDLE_MINUTES", "10"))); }
    int remoteDirtyCap() { return Integer.parseInt(environment.getOrDefault(PREFIX + "REMOTE_DIRTY_CAP", "500")); }
    int embeddingBatchSize() { return Integer.parseInt(environment.getOrDefault(PREFIX + "BATCH_SIZE", "64")); }
    Duration embeddingTimeout() { return embeddingTimeout(embeddingBatchSize()); }
    Duration embeddingTimeout(int textCount) {
        return Duration.ofSeconds(Integer.parseInt(environment.getOrDefault(PREFIX + "TIMEOUT_SECONDS",
            Integer.toString(10 + textCount))));
    }
    Duration queryTimeout() { return Duration.ofSeconds(Integer.parseInt(environment.getOrDefault(PREFIX + "QUERY_TIMEOUT_SECONDS", "3"))); }
    boolean hasEmbeddingTimeoutOverride() { return environment.containsKey(PREFIX + "TIMEOUT_SECONDS"); }
    java.nio.file.Path cachePath() {
        return java.nio.file.Path.of(environment.getOrDefault(PREFIX + "CACHE_DIR",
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
        var values = new HashMap<String, String>();
        env.forEach((key, value) -> { if (key.startsWith(PREFIX)) { values.put(key, value); } });
        var problems = new ArrayList<String>();
        validate(values, problems, "ENABLED", "true or false", v -> Set.of("true", "false").contains(v.toLowerCase(java.util.Locale.ROOT)));
        validate(values, problems, "SCOPES", "default, exported or all", Set.of("default", "exported", "all")::contains);
        validate(values, problems, "MAX_RUN_MINUTES", "positive integer minutes", v -> Long.parseLong(v) > 0 && Long.parseLong(v) <= Long.MAX_VALUE / 60_000);
        validate(values, problems, "PROVIDER", "builtin, openai or none", Set.of("builtin", "openai", "none")::contains);
        validate(values, problems, "BULK_SESSIONS", "integer 1..4", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 4);
        validate(values, problems, "INTRA_THREADS", "positive integer up to available processors",
            v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= Runtime.getRuntime().availableProcessors());
        int cores = Runtime.getRuntime().availableProcessors();
        int sessions = Integer.parseInt(values.getOrDefault(PREFIX + "BULK_SESSIONS",
            Integer.toString(Math.max(1, Math.min(4, cores / 2)))));
        int threads = Integer.parseInt(values.getOrDefault(PREFIX + "INTRA_THREADS", Integer.toString(Math.min(2, cores))));
        if ((long)sessions * threads > 2L * cores) {
            problems.add(PREFIX + "BULK_SESSIONS * INTRA_THREADS exceeds twice the available processors; using defaults");
            values.remove(PREFIX + "BULK_SESSIONS");
            values.remove(PREFIX + "INTRA_THREADS");
        }
        validate(values, problems, "IDLE_MINUTES", "integer 1..1440", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 1440);
        validate(values, problems, "MODEL_DIR", "valid filesystem path", v -> !v.isBlank() && java.nio.file.Path.of(v) != null);
        validate(values, problems, "MODEL_MIRROR", "HTTP(S) URL without credentials, query or fragment", v -> {
            var uri = java.net.URI.create(v);
            return uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                && Set.of("http", "https").contains(uri.getScheme());
        });
        validate(values, problems, "REMOTE_DIRTY_CAP", "non-negative integer", v -> Integer.parseInt(v) >= 0);
        validate(values, problems, "BATCH_SIZE", "integer 1..256", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 256);
        validate(values, problems, "QUERY_TIMEOUT_SECONDS", "integer 1..30", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 30);
        validate(values, problems, "TIMEOUT_SECONDS", "integer 1..3600", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 3600);
        validate(values, problems, "MODEL", "non-empty model identifier", v -> !v.isBlank());
        validate(values, problems, "CACHE_DIR", "valid filesystem path", v -> !v.isBlank() && java.nio.file.Path.of(v) != null);
        validate(values, problems, "URL", "HTTP(S) base URL without credentials, query or fragment", v -> {
            var uri = java.net.URI.create(v);
            return uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                && Set.of("http", "https").contains(uri.getScheme());
        });
        validate(values, problems, "OUTPUT_DIM", "positive integer", v -> Integer.parseInt(v) > 0);
        String model = values.getOrDefault(PREFIX + "MODEL", ProviderDescriptor.USER2.model());
        int output = model.equals(ProviderDescriptor.USER2.model()) ? ProviderDescriptor.USER2.outputDim()
            : model.equals(ProviderDescriptor.E5.model()) ? ProviderDescriptor.E5.outputDim()
            : Integer.parseInt(values.getOrDefault(PREFIX + "OUTPUT_DIM", "1536"));
        validate(values, problems, "TRUNCATE_DIM", "integer 1.." + Math.min(1024, output),
            v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= Math.min(1024, output));
        return new SemanticSettings(Boolean.parseBoolean(values.getOrDefault(PREFIX + "ENABLED", "true")),
            Scope.valueOf(values.getOrDefault(PREFIX + "SCOPES", "default").toUpperCase(java.util.Locale.ROOT)),
            Duration.ofMinutes(Long.parseLong(values.getOrDefault(PREFIX + "MAX_RUN_MINUTES", "360"))),
            Map.copyOf(values), List.copyOf(problems));
    }

    private static void validate(Map<String, String> values, List<String> problems, String suffix,
        String accepted, java.util.function.Predicate<String> valid)
    {
        String key = PREFIX + suffix;
        String value = values.get(key);
        if (value == null) { return; }
        try { if (valid.test(value)) { return; } }
        catch (RuntimeException e) { /* Report invalid value, not the parsing exception. */ }
        // URLs may contain credentials even when invalid; never echo them or the API key.
        String display = (suffix.equals("URL") || suffix.equals("MODEL_MIRROR")) ? "<redacted>" : value;
        problems.add(key + " value '" + display + "' is invalid; expected " + accepted + "; using default");
        values.remove(key);
    }
}
