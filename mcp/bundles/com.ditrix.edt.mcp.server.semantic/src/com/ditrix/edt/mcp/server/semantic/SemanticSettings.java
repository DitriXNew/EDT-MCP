// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.ModuleKind;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.ENABLED;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.SCOPES;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MAX_RUN_MINUTES;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.PROVIDER;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.BULK_SESSIONS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.INTRA_THREADS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.IDLE_MINUTES;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MODEL_DIR;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.SIDECAR_DIR;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.DEVICE;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.GPU_BATCH;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MODEL_MIRROR;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.SIDECAR_MIRROR;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.REMOTE_DIRTY_CAP;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.BATCH_SIZE;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.REMOTE_PARALLELISM;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.QUERY_TIMEOUT_SECONDS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.TIMEOUT_SECONDS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MODEL;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.CACHE_DIR;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.URL;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.OUTPUT_DIM;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.TRUNCATE_DIM;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.REVISION;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.API_KEY;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.QUERY_TEMPLATE;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.DOCUMENT_TEMPLATE;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.CHAIN;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.DOC_DIRS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.TEST_DIRS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MIN_RELATIVE_SCORE;

record SemanticSettings(boolean enabled, Scope scope, Duration maximumRun, Map<String, String> environment,
    List<Problem> issues, Map<String, String> sources, int cores)
{
    /** The SCOPES value of the default scope, which leaves out form modules. */
    static final String SCOPE_DEFAULT = "default";
    private static final String SOURCE_DEFAULT = "default";
    private static final String VALID_FILESYSTEM_PATH = "valid filesystem path";
    /** The PROVIDER value of the OpenAI-compatible provider. */
    private static final String OPENAI = "openai";

    private static final String PREFIX = "EDT_MCP_SEMANTIC_";
    private static final String PROPERTY_PREFIX = "edt.mcp.semantic.";
    private static final List<String> NAMES = List.of(ENABLED, SCOPES, MAX_RUN_MINUTES, PROVIDER,
        BULK_SESSIONS, INTRA_THREADS, IDLE_MINUTES, MODEL_DIR, SIDECAR_DIR, DEVICE, GPU_BATCH, MODEL_MIRROR, SIDECAR_MIRROR, REMOTE_DIRTY_CAP,
        BATCH_SIZE, REMOTE_PARALLELISM, QUERY_TIMEOUT_SECONDS, TIMEOUT_SECONDS, MODEL, CACHE_DIR, URL,
        OUTPUT_DIM, TRUNCATE_DIM, REVISION, API_KEY, QUERY_TEMPLATE, DOCUMENT_TEMPLATE, CHAIN, DOC_DIRS, TEST_DIRS, MIN_RELATIVE_SCORE);

    // Read live by the running service; every other setting is bound when EDT starts.
    private static final Set<String> LIVE = Set.of(SCOPES, DOC_DIRS, TEST_DIRS, MIN_RELATIVE_SCORE);
    private static final Set<String> OPENAI_PREFERENCES = Set.of(URL, MODEL, QUERY_TEMPLATE, DOCUMENT_TEMPLATE,
        CHAIN, OUTPUT_DIM, TRUNCATE_DIM, REVISION, TIMEOUT_SECONDS, REMOTE_PARALLELISM);

    record Problem(String message, boolean preference) {}
    /** The values the service binds at startup: a change to any of them applies only after an EDT restart. */
    Map<String, String> startupBound() {
        var bound = new HashMap<String, String>();
        for (String name : NAMES) {
            String value = environment.get(PREFIX + name);
            if (value != null && !LIVE.contains(name)) { bound.put(name, value); }
        }
        // Resolved, so an explicit default equals the unset one.
        bound.put(PROVIDER, providerKind());
        bound.put(DEVICE, device());
        bound.put(ENABLED, Boolean.toString(enabled));
        bound.put(CACHE_DIR, cachePath().toString());
        try {
            bound.put(GPU_BATCH, Integer.toString(gpuBatch()));
            bound.put(BULK_SESSIONS, Integer.toString(bulkSessions()));
            bound.put(INTRA_THREADS, Integer.toString(intraThreads()));
            bound.put(IDLE_MINUTES, Long.toString(idleTimeout().toMinutes()));
            bound.put(BATCH_SIZE, Integer.toString(embeddingBatchSize()));
            bound.put(REMOTE_PARALLELISM, Integer.toString(remoteParallelism()));
            bound.put(QUERY_TIMEOUT_SECONDS, Long.toString(queryTimeout().toSeconds()));
            bound.put(REMOTE_DIRTY_CAP, Integer.toString(remoteDirtyCap()));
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
        return "Device: " + device() + " (" + source(DEVICE) + "); GPU batch: " + gpuBatch() + " (" + source(GPU_BATCH) + "); Bulk sessions x intra threads: " + bulkSessions() + " x " + intraThreads()
            + " (" + source(BULK_SESSIONS) + ", " + source(INTRA_THREADS) + ")"
            + (OPENAI.equals(providerKind()) ? "; Remote parallel requests: " + remoteParallelism() + " (" + source(REMOTE_PARALLELISM) + ")" : "")
            + (overrides.isEmpty() ? "" : "; non-default setting sources: "
                + String.join(", ", overrides.entrySet().stream()
                    .map(e -> e.getKey() + " (" + e.getValue() + ")").toList()));
    }
    private String source(String name) { return sources.getOrDefault(PREFIX + name, SOURCE_DEFAULT); }

    List<String> documentationFolders() { return folders(DOC_DIRS); }
    List<String> testFolders() { return folders(TEST_DIRS); }
    private List<String> folders(String key) {
        return FolderRules.split(environment.getOrDefault(PREFIX + key, ""));
    }
    String providerKind() { return environment.getOrDefault(PREFIX + PROVIDER, "builtin"); }
    String device() { return environment.getOrDefault(PREFIX + DEVICE, "auto"); }
    int minRelativeScore() { return Integer.parseInt(environment.getOrDefault(PREFIX + MIN_RELATIVE_SCORE, "80")); }
    int gpuBatch() { return Integer.parseInt(environment.getOrDefault(PREFIX + GPU_BATCH, "16")); }
    int bulkSessions() { return Integer.parseInt(environment.getOrDefault(PREFIX + BULK_SESSIONS,
        Integer.toString(defaultSessions(cores)))); }
    int intraThreads() { return Integer.parseInt(environment.getOrDefault(PREFIX + INTRA_THREADS,
        Integer.toString(defaultThreads(cores)))); }
    Duration idleTimeout() { return Duration.ofMinutes(Integer.parseInt(environment.getOrDefault(PREFIX + IDLE_MINUTES, "10"))); }
    int remoteDirtyCap() { return Integer.parseInt(environment.getOrDefault(PREFIX + REMOTE_DIRTY_CAP, "500")); }
    int embeddingBatchSize() { return Integer.parseInt(environment.getOrDefault(PREFIX + BATCH_SIZE, "64")); }
    /** Concurrent bulk-indexing requests of the OpenAI-compatible provider; 1 sends them one by one. */
    int remoteParallelism() { return Integer.parseInt(environment.getOrDefault(PREFIX + REMOTE_PARALLELISM, "1")); }
    Duration embeddingTimeout() { return embeddingTimeout(embeddingBatchSize()); }
    Duration embeddingTimeout(int textCount) {
        return Duration.ofSeconds(Integer.parseInt(environment.getOrDefault(PREFIX + TIMEOUT_SECONDS,
            Integer.toString(10 + textCount))));
    }
    Duration queryTimeout() { return Duration.ofSeconds(Integer.parseInt(environment.getOrDefault(PREFIX + QUERY_TIMEOUT_SECONDS, "3"))); }
    boolean hasEmbeddingTimeoutOverride() { return environment.containsKey(PREFIX + TIMEOUT_SECONDS); }
    java.nio.file.Path cachePath() {
        return java.nio.file.Path.of(environment.getOrDefault(PREFIX + CACHE_DIR,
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
        return from(env, SemanticSettings::systemProperty, explicitPreferences, Runtime.getRuntime().availableProcessors());
    }

    // A system property as the settings read it; for the API key only whether it is set, never its value.
    private static String systemProperty(String key) {
        if (PROPERTY_PREFIX.concat("apiKey").equals(key)) { return System.getProperties().containsKey(key) ? "" : null; }
        return System.getProperty(key);
    }

    static SemanticSettings from(Map<String, String> env, java.util.function.UnaryOperator<String> property,
        Map<String, String> explicitPreferences, int cores) {
        var values = new HashMap<String, String>();
        var sources = new HashMap<String, String>();
        var problems = new ArrayList<Problem>();
        String provider = resolveProvider(env, property, explicitPreferences);
        // The default (including invalid provider fallback) is built-in. Dormant IDE
        // endpoint preferences remain stored, but never mask operator overrides.
        boolean builtin = !OPENAI.equals(provider) && !"none".equals(provider);
        for (String name : NAMES) {
            String key = PREFIX + name;
            String camel = camelName(name);
            String propertyName = PROPERTY_PREFIX + camel;
            String systemValue = property.apply(propertyName);
            String preference = builtin && OPENAI_PREFERENCES.contains(name) ? null : explicitPreferences.get(camel);
            String value = env.get(key);
            String source = "environment variable " + key;
            if (API_KEY.equals(name)) {
                refusePlaintextApiKey(key, propertyName, systemValue, preference, problems);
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
        validate(values, sources, problems, ENABLED, "true or false", v -> Set.of("true", "false").contains(v.toLowerCase(java.util.Locale.ROOT)));
        validate(values, sources, problems, SCOPES, "default, exported or all", Set.of(SCOPE_DEFAULT, "exported", "all")::contains);
        validate(values, sources, problems, MAX_RUN_MINUTES, "positive integer minutes", v -> Long.parseLong(v) > 0 && Long.parseLong(v) <= Long.MAX_VALUE / 60_000);
        validate(values, sources, problems, PROVIDER, "builtin, openai or none", Set.of("builtin", OPENAI, "none")::contains);
        validate(values, sources, problems, BULK_SESSIONS, "integer 1..4", intRange(1, 4));
        validate(values, sources, problems, INTRA_THREADS, "positive integer up to available processors",
            intRange(1, cores));
        limitParallelism(values, sources, problems, cores);
        validate(values, sources, problems, IDLE_MINUTES, "integer 1..1440", intRange(1, 1440));
        validate(values, sources, problems, DEVICE, "auto, cpu or gpu", Set.of("auto", "cpu", "gpu")::contains);
        validate(values, sources, problems, GPU_BATCH, "integer 1..32", intRange(1, 32));
        validate(values, sources, problems, MIN_RELATIVE_SCORE, "integer 0..100", intRange(0, 100));
        validate(values, sources, problems, SIDECAR_DIR, VALID_FILESYSTEM_PATH, SemanticSettings::validPath);
        validate(values, sources, problems, MODEL_DIR, VALID_FILESYSTEM_PATH, SemanticSettings::validPath);
        for (String mirror : List.of(MODEL_MIRROR, SIDECAR_MIRROR)) {
            validate(values, sources, problems, mirror, "HTTP(S) URL without credentials, query or fragment",
                SemanticSettings::validHttpUrl);
        }
        validate(values, sources, problems, REMOTE_DIRTY_CAP, "non-negative integer", v -> Integer.parseInt(v) >= 0);
        validate(values, sources, problems, BATCH_SIZE, "integer 1..256", intRange(1, 256));
        validate(values, sources, problems, REMOTE_PARALLELISM, "integer 1..32", intRange(1, 32));
        validate(values, sources, problems, QUERY_TIMEOUT_SECONDS, "integer 1..30", intRange(1, 30));
        validate(values, sources, problems, TIMEOUT_SECONDS, "integer 1..3600", intRange(1, 3600));
        validate(values, sources, problems, MODEL, "non-empty model identifier", v -> !v.isBlank());
        validate(values, sources, problems, CACHE_DIR, VALID_FILESYSTEM_PATH, SemanticSettings::validPath);
        validate(values, sources, problems, URL, "HTTP(S) base URL without credentials, query or fragment",
            SemanticSettings::validHttpUrl);
        validate(values, sources, problems, OUTPUT_DIM, "positive integer", v -> Integer.parseInt(v) > 0);
        String model = values.getOrDefault(PREFIX + MODEL, ProviderDescriptor.USER2.model());
        int output = outputDimension(model, values);
        validate(values, sources, problems, TRUNCATE_DIM, "integer 1.." + Math.min(1024, output),
            intRange(1, Math.min(1024, output)));
        return new SemanticSettings(Boolean.parseBoolean(values.getOrDefault(PREFIX + ENABLED, "true")),
            Scope.valueOf(values.getOrDefault(PREFIX + SCOPES, SCOPE_DEFAULT).toUpperCase(java.util.Locale.ROOT)),
            Duration.ofMinutes(Long.parseLong(values.getOrDefault(PREFIX + MAX_RUN_MINUTES, "360"))),
            Map.copyOf(values), List.copyOf(problems), Map.copyOf(sources), cores);
    }

    // The provider as the settings resolve it: an explicit preference, then a system property, then the environment.
    private static String resolveProvider(Map<String, String> env, java.util.function.UnaryOperator<String> property,
        Map<String, String> explicitPreferences) {
        String provider = explicitPreferences.get("provider");
        if (provider == null) { provider = property.apply(PROPERTY_PREFIX + "provider"); }
        if (provider == null) { provider = env.get(PREFIX + PROVIDER); }
        return provider;
    }

    // The API key is never read from a system property or a plaintext preference; report either one.
    private static void refusePlaintextApiKey(String key, String propertyName, String systemValue, String preference,
        List<Problem> problems) {
        if (systemValue != null) {
            problems.add(new Problem(propertyName + " system property refused; API key must use the headless environment or IDE secure storage, never plaintext 1cedt.ini", false));
        }
        if (preference != null) {
            problems.add(new Problem(key + " plaintext plugin preference refused; use IDE secure storage", true));
        }
    }

    // Drops both parallelism settings when together they exceed twice the available processors.
    private static void limitParallelism(Map<String, String> values, Map<String, String> sources, List<Problem> problems,
        int cores) {
        int sessions = Integer.parseInt(values.getOrDefault(PREFIX + BULK_SESSIONS,
            Integer.toString(defaultSessions(cores))));
        int threads = Integer.parseInt(values.getOrDefault(PREFIX + INTRA_THREADS, Integer.toString(defaultThreads(cores))));
        if ((long)sessions * threads > 2L * cores) {
            problems.add(new Problem(PREFIX + "BULK_SESSIONS (" + sources.getOrDefault(PREFIX + BULK_SESSIONS, SOURCE_DEFAULT)
                + ") * INTRA_THREADS (" + sources.getOrDefault(PREFIX + INTRA_THREADS, SOURCE_DEFAULT)
                + ") exceeds twice the available processors; using defaults",
                preferenceSource(sources.get(PREFIX + BULK_SESSIONS)) || preferenceSource(sources.get(PREFIX + INTRA_THREADS))));
            values.remove(PREFIX + BULK_SESSIONS);
            values.remove(PREFIX + INTRA_THREADS);
            sources.remove(PREFIX + BULK_SESSIONS);
            sources.remove(PREFIX + INTRA_THREADS);
        }
    }

    // An integer in min..max inclusive.
    private static java.util.function.Predicate<String> intRange(int min, int max) {
        return v -> {
            int number = Integer.parseInt(v);
            return number >= min && number <= max;
        };
    }

    private static boolean validPath(String v) { return !v.isBlank() && java.nio.file.Path.of(v) != null; }

    private static boolean validHttpUrl(String v) {
        var uri = java.net.URI.create(v);
        return uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
            && Set.of("http", "https").contains(uri.getScheme());
    }

    // The output dimension of a built-in model, else the configured one.
    private static int outputDimension(String model, Map<String, String> values) {
        if (model.equals(ProviderDescriptor.USER2.model())) { return ProviderDescriptor.USER2.outputDim(); }
        return model.equals(ProviderDescriptor.E5.model()) ? ProviderDescriptor.E5.outputDim()
            : Integer.parseInt(values.getOrDefault(PREFIX + OUTPUT_DIM, "1536"));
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
        String display = (suffix.equals(URL) || suffix.equals(MODEL_MIRROR) || suffix.equals(SIDECAR_MIRROR)) ? "<redacted>" : value;
        String source = sources.remove(key);
        problems.add(new Problem(key + " (" + source + ") value '" + display + "' is invalid; expected " + accepted + "; using default",
            preferenceSource(source)));
        values.remove(key);
    }
}
