// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.osgi.service.prefs.Preferences;

final class SemanticPreferences {
    static final String ID = "com.ditrix.edt.mcp.server.semantic";
    static final String PREFIX = "EDT_MCP_SEMANTIC_";
    static final List<String> KEYS = List.of("PROVIDER", "URL", "MODEL", "QUERY_TEMPLATE", "DOCUMENT_TEMPLATE",
        "CHAIN", "OUTPUT_DIM", "TRUNCATE_DIM", "REVISION", "TIMEOUT_SECONDS", "MODEL_DIR", "SIDECAR_DIR", "DEVICE", "GPU_BATCH", "SCOPES", "DOC_DIRS", "TEST_DIRS", "BULK_SESSIONS", "INTRA_THREADS", "MIN_RELATIVE_SCORE");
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
        java.util.function.Function<String, String> properties, int cores) {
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
