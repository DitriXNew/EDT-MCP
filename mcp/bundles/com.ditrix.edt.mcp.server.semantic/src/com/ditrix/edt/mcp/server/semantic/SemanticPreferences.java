// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.osgi.service.prefs.Preferences;

final class SemanticPreferences {
    static final String ID = "com.ditrix.edt.mcp.server.semantic";
    static final String PREFIX = "EDT_MCP_SEMANTIC_";
    /** Setting names, each read as {@link #PREFIX} + name from the environment, system properties or preferences. */
    static final String ENABLED = "ENABLED";
    static final String SCOPES = "SCOPES";
    static final String MAX_RUN_MINUTES = "MAX_RUN_MINUTES";
    static final String PROVIDER = "PROVIDER";
    static final String BULK_SESSIONS = "BULK_SESSIONS";
    static final String INTRA_THREADS = "INTRA_THREADS";
    static final String IDLE_MINUTES = "IDLE_MINUTES";
    static final String MODEL_DIR = "MODEL_DIR";
    static final String SIDECAR_DIR = "SIDECAR_DIR";
    static final String DEVICE = "DEVICE";
    static final String GPU_BATCH = "GPU_BATCH";
    static final String MODEL_MIRROR = "MODEL_MIRROR";
    static final String SIDECAR_MIRROR = "SIDECAR_MIRROR";
    static final String REMOTE_DIRTY_CAP = "REMOTE_DIRTY_CAP";
    static final String BATCH_SIZE = "BATCH_SIZE";
    static final String REMOTE_PARALLELISM = "REMOTE_PARALLELISM";
    static final String QUERY_TIMEOUT_SECONDS = "QUERY_TIMEOUT_SECONDS";
    static final String TIMEOUT_SECONDS = "TIMEOUT_SECONDS";
    static final String MODEL = "MODEL";
    static final String CACHE_DIR = "CACHE_DIR";
    static final String URL = "URL";
    static final String OUTPUT_DIM = "OUTPUT_DIM";
    static final String TRUNCATE_DIM = "TRUNCATE_DIM";
    static final String REVISION = "REVISION";
    static final String API_KEY = "API_KEY";
    static final String QUERY_TEMPLATE = "QUERY_TEMPLATE";
    static final String DOCUMENT_TEMPLATE = "DOCUMENT_TEMPLATE";
    static final String CHAIN = "CHAIN";
    static final String DOC_DIRS = "DOC_DIRS";
    static final String TEST_DIRS = "TEST_DIRS";
    static final String MIN_RELATIVE_SCORE = "MIN_RELATIVE_SCORE";
    static final List<String> KEYS = List.of(PROVIDER, URL, MODEL, QUERY_TEMPLATE, DOCUMENT_TEMPLATE,
        CHAIN, OUTPUT_DIM, TRUNCATE_DIM, REVISION, TIMEOUT_SECONDS, REMOTE_PARALLELISM, MODEL_DIR, SIDECAR_DIR, DEVICE, GPU_BATCH, SCOPES, DOC_DIRS, TEST_DIRS, BULK_SESSIONS, INTRA_THREADS, MIN_RELATIVE_SCORE);
    static Preferences node() { return InstanceScope.INSTANCE.getNode(ID); }
    static Map<String, String> load(Preferences preferences) {
        var mapped = new HashMap<String, String>();
        for (String key : KEYS) {
            String value = preferences.get(key, null);
            if (value != null) { mapped.put(PREFIX + key, value); }
        }
        return mapped;
    }
    static SemanticSettings settings(Preferences prefs) {
        return SemanticSettings.from(System.getenv(), explicit(load(prefs)));
    }
    static Map<String, String> explicit(Map<String, String> prefixed) {
        var values = new HashMap<String, String>();
        for (String key : KEYS) {
            if (prefixed.containsKey(PREFIX + key)) {
                values.put(SemanticSettings.camelName(key), prefixed.get(PREFIX + key));
            }
        }
        return values;
    }
    static SemanticSettings settings(Preferences prefs, Map<String, String> env,
        java.util.function.UnaryOperator<String> properties, int cores) {
        return SemanticSettings.from(env, properties, explicit(load(prefs)), cores);
    }
    static void save(Preferences prefs, Map<String, String> values) throws org.osgi.service.prefs.BackingStoreException {
        for (String key : KEYS) {
            String value = values.get(key);
            if (value == null || value.isEmpty()) { prefs.remove(key); }
            else { prefs.put(key, value); }
        }
        prefs.flush();
    }
    static String apiKey() throws org.eclipse.equinox.security.storage.StorageException {
        return SecurePreferencesFactory.getDefault().node(ID).get("apiKey", "");
    }
    static String nativeProblem() {
        return SidecarStore.supported(org.eclipse.core.runtime.Platform.getOS(), org.eclipse.core.runtime.Platform.getOSArch())
            ? "" : UiMessages.text("nativeUnavailable");
    }
}
