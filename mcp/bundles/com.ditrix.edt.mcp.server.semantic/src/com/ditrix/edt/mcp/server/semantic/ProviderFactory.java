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
    static final class ProxyConfigurationException extends IllegalStateException {
        ProxyConfigurationException(String message) { super(message); }
    }
    record Selection(EmbeddingProvider provider, String reason) { }

    static Selection create(SemanticSettings settings, SemanticHost.Kind kind) {
        Map<String, String> env = settings.environment();
        if ("none".equals(settings.providerKind())) { return new Selection(null, "Embedding provider disabled"); }
        if ("builtin".equals(settings.providerKind())) { return new Selection(null, "Built-in embedding provider not installed in this build"); }
        if (!"openai".equals(settings.providerKind())) { return new Selection(null, "Unknown embedding provider; use openai, builtin or none"); }
        try {
            String model = env.getOrDefault("EDT_MCP_SEMANTIC_MODEL", ProviderDescriptor.USER2.model());
            var descriptor = List.of(ProviderDescriptor.USER2, ProviderDescriptor.E5).stream()
                .filter(d -> d.model().equals(model)).findFirst().orElseGet(() -> new ProviderDescriptor(model,
                    "", "", "endpoint", Integer.parseInt(env.getOrDefault("EDT_MCP_SEMANTIC_OUTPUT_DIM", "1536")),
                    Integer.parseInt(env.getOrDefault("EDT_MCP_SEMANTIC_TRUNCATE_DIM",
                        env.getOrDefault("EDT_MCP_SEMANTIC_OUTPUT_DIM", "1536"))), "", ""));
            descriptor = new ProviderDescriptor(model, descriptor.queryTemplate(), descriptor.documentTemplate(),
                descriptor.chain(), descriptor.outputDim(),
                Integer.parseInt(env.getOrDefault("EDT_MCP_SEMANTIC_TRUNCATE_DIM", Integer.toString(descriptor.truncateDim()))),
                env.getOrDefault("EDT_MCP_SEMANTIC_REVISION", descriptor.revision()), descriptor.localFileHash());
            String key = kind == SemanticHost.Kind.HEADLESS ? env.getOrDefault("EDT_MCP_SEMANTIC_API_KEY", "")
                : SecurePreferencesFactory.getDefault().node("com.ditrix.edt.mcp.server.semantic").get("apiKey", "");
            var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5));
            ProxySelector selector = jvmProxySelector();
            builder.proxy(selector);
            try {
                var eclipse = installEclipseProxy(builder);
                if (eclipse != null) { selector = eclipse; }
            } catch (LinkageError e) { /* Optional Eclipse service. */ }
            selector.select(URI.create(env.getOrDefault("EDT_MCP_SEMANTIC_URL", "http://localhost:1234/v1")));
            return new Selection(new OpenAiEmbeddingProvider(descriptor,
                env.getOrDefault("EDT_MCP_SEMANTIC_URL", "http://localhost:1234/v1"), key,
                settings.embeddingBatchSize(),
                builder.build(), settings.embeddingTimeout(), !settings.hasEmbeddingTimeoutOverride(), Thread::sleep), "");
        } catch (ProxyConfigurationException e) {
            return new Selection(null, e.getMessage());
        } catch (Exception | LinkageError e) {
            return new Selection(null, "Cannot configure embedding provider; check endpoint, secure key, output dimension and truncation (maximum 1024)");
        }
    }

    static void storeApiKey(String key) throws org.eclipse.equinox.security.storage.StorageException, java.io.IOException {
        var node = SecurePreferencesFactory.getDefault().node("com.ditrix.edt.mcp.server.semantic");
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
            @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException failure) { }
        };
        builder.proxy(selector);
        builder.authenticator(new Authenticator() {
            @Override protected PasswordAuthentication getPasswordAuthentication() {
                if (getRequestorType() != RequestorType.PROXY) { return null; }
                var proxy = context.getService(reference);
                if (proxy == null) { return null; }
                try {
                    for (IProxyData data : proxy.getProxyData()) {
                        if (data.isRequiresAuthentication() && getRequestingHost().equalsIgnoreCase(data.getHost())
                            && getRequestingPort() == data.getPort() && data.getUserId() != null && data.getPassword() != null) {
                            return new PasswordAuthentication(data.getUserId(), data.getPassword().toCharArray());
                        }
                    }
                    return null;
                } finally { context.ungetService(reference); }
            }
        });
        return selector;
    }
}

