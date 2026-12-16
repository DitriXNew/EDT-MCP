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
    List<Problem> issues, Map<String, String> sources, int cores)
{
    private static final String ENABLED_2 = "ENABLED";
    private static final String SCOPES_2 = "SCOPES";
    private static final String MAX_RUN_MINUTES_2 = "MAX_RUN_MINUTES";
    private static final String PROVIDER_2 = "PROVIDER";
    private static final String BULK_SESSIONS_2 = "BULK_SESSIONS";
    private static final String INTRA_THREADS_2 = "INTRA_THREADS";
    private static final String IDLE_MINUTES_2 = "IDLE_MINUTES";
    private static final String DEVICE_2 = "DEVICE";
    private static final String GPU_BATCH_2 = "GPU_BATCH";
    private static final String MODEL_MIRROR_2 = "MODEL_MIRROR";
    private static final String SIDECAR_MIRROR_2 = "SIDECAR_MIRROR";
    private static final String REMOTE_DIRTY_CAP_2 = "REMOTE_DIRTY_CAP";
    private static final String BATCH_SIZE_2 = "BATCH_SIZE";
    private static final String QUERY_TIMEOUT_SECONDS_2 = "QUERY_TIMEOUT_SECONDS";
    private static final String TIMEOUT_SECONDS_2 = "TIMEOUT_SECONDS";
    private static final String MODEL_2 = "MODEL";
    private static final String CACHE_DIR_2 = "CACHE_DIR";
    private static final String OUTPUT_DIM_2 = "OUTPUT_DIM";
    private static final String TRUNCATE_DIM_2 = "TRUNCATE_DIM";
    private static final String DOC_DIRS_2 = "DOC_DIRS";
    private static final String TEST_DIRS_2 = "TEST_DIRS";
    private static final String MIN_RELATIVE_SCORE_2 = "MIN_RELATIVE_SCORE";
    private static final String DEFAULT_2 = "default";
    private static final String VALID_FILESYSTEM_PATH = "valid filesystem path";

    private static final String PREFIX = "EDT_MCP_SEMANTIC_";
    private static final String PROPERTY_PREFIX = "edt.mcp.semantic.";
    private static final List<String> NAMES = List.of(ENABLED_2, SCOPES_2, MAX_RUN_MINUTES_2, PROVIDER_2,
        BULK_SESSIONS_2, INTRA_THREADS_2, IDLE_MINUTES_2, "MODEL_DIR", "SIDECAR_DIR", DEVICE_2, GPU_BATCH_2, MODEL_MIRROR_2, SIDECAR_MIRROR_2, REMOTE_DIRTY_CAP_2,
        BATCH_SIZE_2, QUERY_TIMEOUT_SECONDS_2, TIMEOUT_SECONDS_2, MODEL_2, CACHE_DIR_2, "URL",
        OUTPUT_DIM_2, TRUNCATE_DIM_2, "REVISION", "API_KEY", "QUERY_TEMPLATE", "DOCUMENT_TEMPLATE", "CHAIN", DOC_DIRS_2, TEST_DIRS_2, MIN_RELATIVE_SCORE_2);

    // Read live by the running service; every other setting is bound when EDT starts.
    private static final Set<String> LIVE = Set.of(SCOPES_2, DOC_DIRS_2, TEST_DIRS_2, MIN_RELATIVE_SCORE_2);
    private static final Set<String> OPENAI_PREFERENCES = Set.of("URL", MODEL_2, "QUERY_TEMPLATE", "DOCUMENT_TEMPLATE",
        "CHAIN", OUTPUT_DIM_2, TRUNCATE_DIM_2, "REVISION", TIMEOUT_SECONDS_2);

    record Problem(String message, boolean preference) {}
    /** The values the service binds at startup: a change to any of them applies only after an EDT restart. */
    Map<String, String> startupBound() {
        var bound = new HashMap<String, String>();
        for (String name : NAMES) {
            String value = environment.get(PREFIX + name);
            if (value != null && !LIVE.contains(name)) { bound.put(name, value); }
        }
        // Resolved, so an explicit default equals the unset one.
        bound.put(PROVIDER_2, providerKind());
        bound.put(DEVICE_2, device());
        bound.put(ENABLED_2, Boolean.toString(enabled));
        bound.put(CACHE_DIR_2, cachePath().toString());
        try {
            bound.put(GPU_BATCH_2, Integer.toString(gpuBatch()));
            bound.put(BULK_SESSIONS_2, Integer.toString(bulkSessions()));
            bound.put(INTRA_THREADS_2, Integer.toString(intraThreads()));
            bound.put(IDLE_MINUTES_2, Long.toString(idleTimeout().toMinutes()));
            bound.put(BATCH_SIZE_2, Integer.toString(embeddingBatchSize()));
            bound.put(QUERY_TIMEOUT_SECONDS_2, Long.toString(queryTimeout().toSeconds()));
            bound.put(REMOTE_DIRTY_CAP_2, Integer.toString(remoteDirtyCap()));
        } catch (NumberFormatException e) { /* An invalid value stays raw; validation reports it. */ }
        return bound;
    }
    List<String> problems() { return issues.stream().map(Problem::message).toList(); }
    List<String> preferenceProblems() { return issues.stream().filter(Problem::preference).map(Problem::message).toList(); }
    List<String> inheritedProblems() { return issues.stream().filter(p -> !p.preference()).map(Problem::message).toList(); }
    private static boolean preferenceSource(String source) { return source != null && source.startsWith("plugin preference "); }

    static String camelName(String name) {
        var parts = name.toLowerCase(java.util.Locale.ROOT).split("_");
        var result = new StringBuilder(parts[0]);
        for (int i = 1; i < parts.length; i++) {
            result.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
        }
        return result.toString();
    }
    private static int defaultSessions(int cores) { return Math.max(1, Math.min(4, cores / 2)); }
    private static int defaultThreads(int cores) { return Math.min(2, cores); }

    String status() {
        var overrides = new java.util.TreeMap<>(sources);
        return "Device: " + device() + " (" + source(DEVICE_2) + "); GPU batch: " + gpuBatch() + " (" + source(GPU_BATCH_2) + "); Bulk sessions x intra threads: " + bulkSessions() + " x " + intraThreads()
            + " (" + source(BULK_SESSIONS_2) + ", " + source(INTRA_THREADS_2) + ")"
            + (overrides.isEmpty() ? "" : "; non-default setting sources: "
                + String.join(", ", overrides.entrySet().stream()
                    .map(e -> e.getKey() + " (" + e.getValue() + ")").toList()));
    }
    private String source(String name) { return sources.getOrDefault(PREFIX + name, DEFAULT_2); }

    List<String> documentationFolders() { return folders(DOC_DIRS_2); }
    List<String> testFolders() { return folders(TEST_DIRS_2); }
    private List<String> folders(String key) {
        return FolderRules.split(environment.getOrDefault(PREFIX + key, ""));
    }
    String providerKind() { return environment.getOrDefault(PREFIX + PROVIDER_2, "builtin"); }
    String device() { return environment.getOrDefault(PREFIX + DEVICE_2, "auto"); }
    int minRelativeScore() { return Integer.parseInt(environment.getOrDefault(PREFIX + MIN_RELATIVE_SCORE_2, "80")); }
    int gpuBatch() { return Integer.parseInt(environment.getOrDefault(PREFIX + GPU_BATCH_2, "16")); }
    int bulkSessions() { return Integer.parseInt(environment.getOrDefault(PREFIX + BULK_SESSIONS_2,
        Integer.toString(defaultSessions(cores)))); }
    int intraThreads() { return Integer.parseInt(environment.getOrDefault(PREFIX + INTRA_THREADS_2,
        Integer.toString(defaultThreads(cores)))); }
    Duration idleTimeout() { return Duration.ofMinutes(Integer.parseInt(environment.getOrDefault(PREFIX + IDLE_MINUTES_2, "10"))); }
    int remoteDirtyCap() { return Integer.parseInt(environment.getOrDefault(PREFIX + REMOTE_DIRTY_CAP_2, "500")); }
    int embeddingBatchSize() { return Integer.parseInt(environment.getOrDefault(PREFIX + BATCH_SIZE_2, "64")); }
    Duration embeddingTimeout() { return embeddingTimeout(embeddingBatchSize()); }
    Duration embeddingTimeout(int textCount) {
        return Duration.ofSeconds(Integer.parseInt(environment.getOrDefault(PREFIX + TIMEOUT_SECONDS_2,
            Integer.toString(10 + textCount))));
    }
    Duration queryTimeout() { return Duration.ofSeconds(Integer.parseInt(environment.getOrDefault(PREFIX + QUERY_TIMEOUT_SECONDS_2, "3"))); }
    boolean hasEmbeddingTimeoutOverride() { return environment.containsKey(PREFIX + TIMEOUT_SECONDS_2); }
    java.nio.file.Path cachePath() {
        return java.nio.file.Path.of(environment.getOrDefault(PREFIX + CACHE_DIR_2,
            java.nio.file.Path.of(System.getProperty("user.home"), ".edt-mcp", "semantic-cache").toString()));
    }
    @Override public String toString() { return "SemanticSettings[" + scope + ", " + providerKind() + "]"; }

    enum Scope
    {
        DEFAULT, EXPORTED, ALL;
        boolean includes(ModuleKind kind) { return this != DEFAULT || kind != ModuleKind.form; }
        boolean includes(MethodDocument method) { return includes(method.kind()) && (this == ALL || method.exported()); }
    }

    static SemanticSettings from(Map<String, String> env) {
        return from(env, Map.of());
    }

    // Wave 5 hook: pass only explicitly set IDE preferences, keyed by lowerCamelName.
    // Do not pass the preference store's defaults or plaintext credentials.
    static SemanticSettings from(Map<String, String> env, Map<String, String> explicitPreferences) {
        return from(env, key -> PROPERTY_PREFIX.concat("apiKey").equals(key)
            ? (System.getProperties().containsKey(key) ? "" : null)
            : System.getProperty(key), explicitPreferences, Runtime.getRuntime().availableProcessors());
    }

    static SemanticSettings from(Map<String, String> env, java.util.function.Function<String, String> property,
        Map<String, String> explicitPreferences, int cores) {
        var values = new HashMap<String, String>();
        var sources = new HashMap<String, String>();
        var problems = new ArrayList<Problem>();
        String provider = explicitPreferences.get("provider");
        if (provider == null) { provider = property.apply(PROPERTY_PREFIX + "provider"); }
        if (provider == null) { provider = env.get(PREFIX + PROVIDER_2); }
        // The default (including invalid provider fallback) is built-in. Dormant IDE
        // endpoint preferences remain stored, but never mask operator overrides.
        boolean builtin = !"openai".equals(provider) && !"none".equals(provider);
        for (String name : NAMES) {
            String key = PREFIX + name;
            String camel = camelName(name);
            String propertyName = PROPERTY_PREFIX + camel;
            String systemValue = property.apply(propertyName);
            String preference = builtin && OPENAI_PREFERENCES.contains(name) ? null : explicitPreferences.get(camel);
            String value = env.get(key);
            String source = "environment variable " + key;
            if ("API_KEY".equals(name)) {
                if (systemValue != null) {
                    problems.add(new Problem(propertyName + " system property refused; API key must use the headless environment or IDE secure storage, never plaintext 1cedt.ini", false));
                }
                if (preference != null) {
                    problems.add(new Problem(key + " plaintext plugin preference refused; use IDE secure storage", true));
                }
            } else if (preference != null) {
                value = preference;
                source = "plugin preference " + camel;
            } else if (systemValue != null) {
                value = systemValue;
                source = "system property " + propertyName;
            }
            if (value != null) {
                values.put(key, value);
                sources.put(key, source);
            }
        }
        validate(values, sources, problems, ENABLED_2, "true or false", v -> Set.of("true", "false").contains(v.toLowerCase(java.util.Locale.ROOT)));
        validate(values, sources, problems, SCOPES_2, "default, exported or all", Set.of(DEFAULT_2, "exported", "all")::contains);
        validate(values, sources, problems, MAX_RUN_MINUTES_2, "positive integer minutes", v -> Long.parseLong(v) > 0 && Long.parseLong(v) <= Long.MAX_VALUE / 60_000);
        validate(values, sources, problems, PROVIDER_2, "builtin, openai or none", Set.of("builtin", "openai", "none")::contains);
        validate(values, sources, problems, BULK_SESSIONS_2, "integer 1..4", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 4);
        validate(values, sources, problems, INTRA_THREADS_2, "positive integer up to available processors",
            v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= cores);
        int sessions = Integer.parseInt(values.getOrDefault(PREFIX + BULK_SESSIONS_2,
            Integer.toString(defaultSessions(cores))));
        int threads = Integer.parseInt(values.getOrDefault(PREFIX + INTRA_THREADS_2, Integer.toString(defaultThreads(cores))));
        if ((long)sessions * threads > 2L * cores) {
            problems.add(new Problem(PREFIX + "BULK_SESSIONS (" + sources.getOrDefault(PREFIX + BULK_SESSIONS_2, DEFAULT_2)
                + ") * INTRA_THREADS (" + sources.getOrDefault(PREFIX + INTRA_THREADS_2, DEFAULT_2)
                + ") exceeds twice the available processors; using defaults",
                preferenceSource(sources.get(PREFIX + BULK_SESSIONS_2)) || preferenceSource(sources.get(PREFIX + INTRA_THREADS_2))));
            values.remove(PREFIX + BULK_SESSIONS_2);
            values.remove(PREFIX + INTRA_THREADS_2);
            sources.remove(PREFIX + BULK_SESSIONS_2);
            sources.remove(PREFIX + INTRA_THREADS_2);
        }
        validate(values, sources, problems, IDLE_MINUTES_2, "integer 1..1440", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 1440);
        validate(values, sources, problems, DEVICE_2, "auto, cpu or gpu", Set.of("auto", "cpu", "gpu")::contains);
        validate(values, sources, problems, GPU_BATCH_2, "integer 1..32", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 32);
        validate(values, sources, problems, MIN_RELATIVE_SCORE_2, "integer 0..100", v -> Integer.parseInt(v) >= 0 && Integer.parseInt(v) <= 100);
        validate(values, sources, problems, "SIDECAR_DIR", VALID_FILESYSTEM_PATH, v -> !v.isBlank() && java.nio.file.Path.of(v) != null);
        validate(values, sources, problems, "MODEL_DIR", VALID_FILESYSTEM_PATH, v -> !v.isBlank() && java.nio.file.Path.of(v) != null);
        for (String mirror : List.of(MODEL_MIRROR_2, SIDECAR_MIRROR_2)) {
            validate(values, sources, problems, mirror, "HTTP(S) URL without credentials, query or fragment", v -> {
                var uri = java.net.URI.create(v);
                return uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && Set.of("http", "https").contains(uri.getScheme());
            });
        }
        validate(values, sources, problems, REMOTE_DIRTY_CAP_2, "non-negative integer", v -> Integer.parseInt(v) >= 0);
        validate(values, sources, problems, BATCH_SIZE_2, "integer 1..256", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 256);
        validate(values, sources, problems, QUERY_TIMEOUT_SECONDS_2, "integer 1..30", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 30);
        validate(values, sources, problems, TIMEOUT_SECONDS_2, "integer 1..3600", v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 3600);
        validate(values, sources, problems, MODEL_2, "non-empty model identifier", v -> !v.isBlank());
        validate(values, sources, problems, CACHE_DIR_2, VALID_FILESYSTEM_PATH, v -> !v.isBlank() && java.nio.file.Path.of(v) != null);
        validate(values, sources, problems, "URL", "HTTP(S) base URL without credentials, query or fragment", v -> {
            var uri = java.net.URI.create(v);
            return uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                && Set.of("http", "https").contains(uri.getScheme());
        });
        validate(values, sources, problems, OUTPUT_DIM_2, "positive integer", v -> Integer.parseInt(v) > 0);
        String model = values.getOrDefault(PREFIX + MODEL_2, ProviderDescriptor.USER2.model());
        int output = model.equals(ProviderDescriptor.USER2.model()) ? ProviderDescriptor.USER2.outputDim()
            : model.equals(ProviderDescriptor.E5.model()) ? ProviderDescriptor.E5.outputDim()
            : Integer.parseInt(values.getOrDefault(PREFIX + OUTPUT_DIM_2, "1536"));
        validate(values, sources, problems, TRUNCATE_DIM_2, "integer 1.." + Math.min(1024, output),
            v -> Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= Math.min(1024, output));
        return new SemanticSettings(Boolean.parseBoolean(values.getOrDefault(PREFIX + ENABLED_2, "true")),
            Scope.valueOf(values.getOrDefault(PREFIX + SCOPES_2, DEFAULT_2).toUpperCase(java.util.Locale.ROOT)),
            Duration.ofMinutes(Long.parseLong(values.getOrDefault(PREFIX + MAX_RUN_MINUTES_2, "360"))),
            Map.copyOf(values), List.copyOf(problems), Map.copyOf(sources), cores);
    }

    private static void validate(Map<String, String> values, Map<String, String> sources, List<Problem> problems, String suffix,
        String accepted, java.util.function.Predicate<String> valid)
    {
        String key = PREFIX + suffix;
        String value = values.get(key);
        if (value == null) { return; }
        try { if (valid.test(value)) { return; } }
        catch (RuntimeException e) { /* Report invalid value, not the parsing exception. */ }
        // URLs may contain credentials even when invalid; never echo them or the API key.
        String display = (suffix.equals("URL") || suffix.equals(MODEL_MIRROR_2) || suffix.equals(SIDECAR_MIRROR_2)) ? "<redacted>" : value;
        String source = sources.remove(key);
        problems.add(new Problem(key + " (" + source + ") value '" + display + "' is invalid; expected " + accepted + "; using default",
            preferenceSource(source)));
        values.remove(key);
    }
}
