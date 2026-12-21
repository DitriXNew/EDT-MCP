// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.core.net.proxy.IProxyService;
import org.eclipse.core.net.proxy.IProxyData;
import org.osgi.framework.FrameworkUtil;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;

final class ProviderFactory {
    private static final String TRUNCATE_DIM_KEY = SemanticPreferences.PREFIX + SemanticPreferences.TRUNCATE_DIM;

    static final class ProxyConfigurationException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        ProxyConfigurationException(String message) { super(message); }
    }
    record Selection(EmbeddingProvider provider, String reason) { }

    static Selection create(SemanticSettings settings, SemanticHost.Kind kind) {
        Map<String, String> env = settings.environment();
        if ("none".equals(settings.providerKind())) { return new Selection(null, "Embedding provider disabled"); }
        if ("builtin".equals(settings.providerKind())) { return builtin(settings); }
        if (!"openai".equals(settings.providerKind())) { return new Selection(null, "Unknown embedding provider; use openai, builtin or none"); }
        try {
            String model = env.getOrDefault("EDT_MCP_SEMANTIC_MODEL", ProviderDescriptor.USER2.model());
            var descriptor = List.of(ProviderDescriptor.USER2, ProviderDescriptor.E5).stream()
                .filter(d -> d.model().equals(model)).findFirst().orElseGet(() -> new ProviderDescriptor(model,
                    "", "", "endpoint", Integer.parseInt(env.getOrDefault("EDT_MCP_SEMANTIC_OUTPUT_DIM", "1536")),
                    Integer.parseInt(env.getOrDefault(TRUNCATE_DIM_KEY,
                        env.getOrDefault("EDT_MCP_SEMANTIC_OUTPUT_DIM", "1536"))), "", ""));
            descriptor = new ProviderDescriptor(model, env.getOrDefault("EDT_MCP_SEMANTIC_QUERY_TEMPLATE", descriptor.queryTemplate()),
                env.getOrDefault("EDT_MCP_SEMANTIC_DOCUMENT_TEMPLATE", descriptor.documentTemplate()),
                env.getOrDefault("EDT_MCP_SEMANTIC_CHAIN", descriptor.chain()), descriptor.outputDim(),
                Integer.parseInt(env.getOrDefault(TRUNCATE_DIM_KEY, Integer.toString(descriptor.truncateDim()))),
                env.getOrDefault("EDT_MCP_SEMANTIC_REVISION", descriptor.revision()), descriptor.localFileHash());
            String key = kind == SemanticHost.Kind.HEADLESS ? "" : SemanticPreferences.apiKey();
            if (key.isBlank()) { key = env.getOrDefault("EDT_MCP_SEMANTIC_API_KEY", ""); }
            var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5));
            ProxySelector selector = jvmProxySelector();
            builder.proxy(selector);
            var eclipse = installOptionalEclipseProxy(builder);
            if (eclipse != null) { selector = eclipse; }
            selector.select(URI.create(env.getOrDefault("EDT_MCP_SEMANTIC_URL", "http://localhost:1234/v1")));
            return new Selection(new OpenAiEmbeddingProvider(descriptor,
                new OpenAiEmbeddingProvider.Api(env.getOrDefault("EDT_MCP_SEMANTIC_URL", "http://localhost:1234/v1"), key),
                settings.embeddingBatchSize(),
                builder.build(),
                new OpenAiEmbeddingProvider.TimeoutPolicy(settings.embeddingTimeout(), !settings.hasEmbeddingTimeoutOverride()),
                Thread::sleep, settings.remoteParallelism()), "");
        } catch (ProxyConfigurationException e) {
            return new Selection(null, e.getMessage());
        } catch (Exception | LinkageError e) {
            return new Selection(null, "Cannot configure embedding provider; check endpoint, secure key, output dimension and truncation (maximum 1024)");
        }
    }

    private static Selection builtin(SemanticSettings settings) {
        try {
            if (settings.problems().stream().anyMatch(p -> p.startsWith("EDT_MCP_SEMANTIC_MODEL_DIR "))) {
                return new Selection(null, "Invalid self-provided model directory; correct EDT_MCP_SEMANTIC_MODEL_DIR");
            }
            var env = settings.environment();
            var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL);
            builder.proxy(jvmProxySelector());
            installOptionalEclipseProxy(builder);
            String os = org.eclipse.core.runtime.Platform.getOS();
            boolean windows = "win32".equals(os);
            String device = sidecarDevice(settings.device(), windows);
            if (settings.problems().stream().anyMatch(p -> p.startsWith("EDT_MCP_SEMANTIC_SIDECAR_DIR "))) {
                return new Selection(null, "Invalid self-provided sidecar directory; correct EDT_MCP_SEMANTIC_SIDECAR_DIR");
            }
            var http = builder.build();
            var sidecar = SidecarStore.create(settings, os, org.eclipse.core.runtime.Platform.getOSArch(), http);
            boolean supplied = env.containsKey("EDT_MCP_SEMANTIC_MODEL_DIR");
            var path = java.nio.file.Path.of(env.getOrDefault("EDT_MCP_SEMANTIC_MODEL_DIR",
                java.nio.file.Path.of(System.getProperty("user.home"), ".edt-mcp", "models", "user2-1c-onnx", ModelStore.REVISION).toString()));
            // A self-provided folder keeps working as before unless it also holds the GPU graph.
            var assets = ModelStore.bundle(gpuModel(device, windows, GpuProbe::installed), supplied, path);
            var store = new ModelStore(path, supplied, env.getOrDefault("EDT_MCP_SEMANTIC_MODEL_MIRROR",
                assets == ModelStore.GPU_ASSETS ? ModelStore.GPU_MIRROR : ModelStore.MIRROR), http, assets);
            if (!ProviderDescriptor.USER2.model().equals(env.getOrDefault("EDT_MCP_SEMANTIC_MODEL", ProviderDescriptor.USER2.model()))) {
                return new Selection(null, "Built-in engine supports only USER2-1C-code");
            }
            return new Selection(new SidecarEmbeddingProvider(List.of(sidecar.executable().toString()),
                windows, store,
                new SidecarEmbeddingProvider.Engine(Integer.parseInt(env.getOrDefault(TRUNCATE_DIM_KEY, "256")), settings.bulkSessions(),
                    settings.intraThreads(), settings.idleTimeout()),
                new SidecarEmbeddingProvider.Logs(
                    message -> org.eclipse.core.runtime.Platform.getLog(FrameworkUtil.getBundle(ProviderFactory.class))
                        .warn("Embedding sidecar: " + message),
                    message -> org.eclipse.core.runtime.Platform.getLog(FrameworkUtil.getBundle(ProviderFactory.class))
                        .info(message)),
                new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, System::nanoTime),
                new SidecarEmbeddingProvider.Placement(sidecar, device, settings.gpuBatch())), "");
        } catch (Exception | LinkageError e) {
            return new Selection(null, "Built-in provider unavailable: " + e.getMessage());
        }
    }
    /** Whether this device setting runs DirectML, which needs the fp16 graph: explicit GPU, or auto with a qualifying adapter. */
    static boolean gpuModel(String device, boolean windows, java.util.function.Supplier<List<GpuProbe.Adapter>> adapters) {
        if (!windows) { return false; }
        return "dml".equals(device) || "auto".equals(device) && GpuProbe.autoAdapter(adapters.get()).isPresent();
    }
    /** gpuModel for a device setting (auto, cpu or gpu) rather than the sidecar's device. */
    static boolean gpuSetting(String setting, boolean windows) {
        // An unsupported device (gpu off Windows) is refused by the factory itself, whatever the folder holds.
        try { return gpuModel(sidecarDevice(setting, windows), windows, GpuProbe::installed); }
        catch (java.io.IOException e) { return false; }
    }
    static String sidecarDevice(String device, boolean windows) throws java.io.IOException {
        if ("gpu".equals(device) && !windows) {
            throw new java.io.IOException("GPU is supported only on Windows (DirectML); set EDT_MCP_SEMANTIC_DEVICE=cpu or auto");
        }
        return "gpu".equals(device) ? "dml" : device;
    }
    static void storeApiKey(String key) throws org.eclipse.equinox.security.storage.StorageException, java.io.IOException {
        storeApiKey(SecurePreferencesFactory.getDefault().node(SemanticPreferences.ID), key);
    }
    static void storeApiKey(org.eclipse.equinox.security.storage.ISecurePreferences node, String key)
        throws org.eclipse.equinox.security.storage.StorageException, java.io.IOException {
        if (key.isBlank()) { node.remove("apiKey"); }
        else { node.put("apiKey", key, true); }
        node.flush();
    }

    private static ProxySelector jvmProxySelector() {
        return new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                var fallback = ProxySelector.getDefault();
                var proxies = fallback == null ? List.of(Proxy.NO_PROXY) : fallback.select(uri);
                for (Proxy proxy : proxies) {
                    if (proxy.type() == Proxy.Type.SOCKS) {
                        throw new ProxyConfigurationException("SOCKS embedding proxy unsupported; configure an HTTP(S) proxy");
                    }
                }
                return proxies;
            }
            @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException failure) {
                var fallback = ProxySelector.getDefault();
                if (fallback != null) { fallback.connectFailed(uri, address, failure); }
            }
        };
    }

    static List<Proxy> selectProxy(URI uri, IProxyData[] data) {
        for (IProxyData entry : data) {
            if (entry.getHost() == null || entry.getPort() <= 0) { continue; }
            if (IProxyData.SOCKS_PROXY_TYPE.equals(entry.getType())) {
                throw new ProxyConfigurationException("SOCKS embedding proxy unsupported; configure an HTTP(S) proxy");
            }
            if ("https".equals(uri.getScheme()) && entry.isRequiresAuthentication()
                && java.util.Arrays.stream(System.getProperty("jdk.http.auth.tunneling.disabledSchemes", "Basic").split(","))
                    .anyMatch(s -> "Basic".equalsIgnoreCase(s.strip()))) {
                throw new ProxyConfigurationException("Authenticated HTTPS embedding proxy requires -Djdk.http.auth.tunneling.disabledSchemes= at JVM startup");
            }
            return List.of(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(entry.getHost(), entry.getPort())));
        }
        return List.of(Proxy.NO_PROXY);
    }

    /** Installs the optional Eclipse proxy service; null when it is absent or cannot be linked. */
    private static ProxySelector installOptionalEclipseProxy(HttpClient.Builder builder) {
        try { return installEclipseProxy(builder); }
        catch (LinkageError e) { return null; /* Optional Eclipse proxy service. */ }
    }

    private static ProxySelector installEclipseProxy(HttpClient.Builder builder) {
        var bundle = FrameworkUtil.getBundle(ProviderFactory.class);
        if (bundle == null) { return null; }
        var context = bundle.getBundleContext();
        var reference = context.getServiceReference(IProxyService.class);
        if (reference == null) { return null; }
        var service = context.getService(reference);
        if (service == null) { return null; }
        context.ungetService(reference);
        var selector = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                var proxy = context.getService(reference);
                if (proxy == null) {
                    return jvmProxySelector().select(uri);
                }
                try {
                    if (proxy.isProxiesEnabled()) {
                        return selectProxy(uri, proxy.select(uri));
                    }
                    return List.of(Proxy.NO_PROXY);
                } finally { context.ungetService(reference); }
            }
            @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException failure) {
                // Nothing to record: the failed request reports its own error and the next one asks EDT again.
            }
        };
        builder.proxy(selector);
        builder.authenticator(new Authenticator() {
            @Override protected PasswordAuthentication getPasswordAuthentication() {
                if (getRequestorType() != RequestorType.PROXY) { return null; }
                var proxy = context.getService(reference);
                if (proxy == null) { return null; }
                try {
                    return proxyCredentials(proxy.getProxyData(), getRequestingHost(), getRequestingPort());
                } finally { context.ungetService(reference); }
            }
        });
        return selector;
    }

    /** The credentials of the authenticated proxy entry at this host and port; null when none has them. */
    private static PasswordAuthentication proxyCredentials(IProxyData[] entries, String host, int port) {
        for (IProxyData data : entries) {
            if (data.isRequiresAuthentication() && host.equalsIgnoreCase(data.getHost())
                && port == data.getPort() && data.getUserId() != null && data.getPassword() != null) {
                return new PasswordAuthentication(data.getUserId(), data.getPassword().toCharArray());
            }
        }
        return null;
    }
}
