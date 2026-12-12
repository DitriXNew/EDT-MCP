/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.util.Map;
import java.util.Properties;

/**
 * Immutable configuration for the standalone MCP proxy.
 *
 * <p>Values are resolved with the precedence: CLI argument &gt; environment variable &gt; config
 * file &gt; built-in default.
 * Supported CLI options: {@code --port N}, {@code --scan FROM-TO}, {@code --refresh N}, {@code --timeout N},
 * {@code --bind HOST}, {@code --config PATH}.
 * Supported environment variables: {@code EDT_MCP_PROXY_PORT}, {@code EDT_MCP_PROXY_SCAN} (e.g.
 * {@code "8765-8774"}), {@code EDT_MCP_PROXY_REFRESH}, {@code EDT_MCP_PROXY_TIMEOUT},
 * {@code EDT_MCP_PROXY_HOST}.
 *
 * <p><b>Config file (issue #253 follow-up).</b> A plain {@link Properties} file with the keys
 * {@code port}, {@code scan}, {@code refresh}, {@code timeout}, {@code bind} (same semantics as
 * the matching CLI flag/env variable). An explicit {@code --config PATH} names the file
 * directly and fails fast when it cannot be read; without it, a file named
 * {@value #AUTO_CONFIG_FILE_NAME} next to the running jar is loaded automatically when present
 * and silently skipped when it is not (the config file is always optional). The jar's directory
 * is resolved via this class's {@link CodeSource} - when that cannot be determined (e.g. running
 * from a test classpath with no jar at all) auto-discovery simply finds nothing.
 *
 * <p>Any invalid value fails fast with an {@link IllegalArgumentException} carrying an actionable
 * message that names the source it came from (a CLI flag, an env variable, or {@code "config
 * file &lt;name&gt;: &lt;key&gt;"}). The {@code --help} flag is handled by {@link Main} /
 * {@link CliCommands} before parsing, not here.
 *
 * <p>An inverted scan range ({@code FROM > TO}) is accepted and means an <b>empty</b> scan range:
 * no backend ports are probed and the proxy starts (and stays alive) with zero backends.
 *
 * <p><b>Bind address (security).</b> By default the proxy binds the JVM's preferred loopback address,
 * mirroring the EDT-MCP plugin's own default: the proxy forwards {@code tools/call} to EDT-MCP
 * backends whose tool surface includes arbitrary-BSL execution and destructive operations, so it
 * must not be reachable from the network unless explicitly opted in. Setting {@code --bind HOST}
 * (or {@value #ENV_HOST}) - e.g. {@code --bind 0.0.0.0} - opts into binding {@code HOST} instead
 * and sets {@link #allowRemote}. A resolved non-loopback bind requires client authentication.
 * Backend credentials also require client authentication, including on loopback. Tokens are
 * read from the config file or environment at startup, never from command-line arguments.
 */
public final class ProxyConfig
{
    /** Environment variable overriding the proxy listen port. */
    public static final String ENV_PORT = "EDT_MCP_PROXY_PORT"; //$NON-NLS-1$

    /** Environment variable overriding the backend scan range, formatted {@code FROM-TO}. */
    public static final String ENV_SCAN = "EDT_MCP_PROXY_SCAN"; //$NON-NLS-1$

    /** Environment variable overriding the periodic refresh interval in seconds. */
    public static final String ENV_REFRESH = "EDT_MCP_PROXY_REFRESH"; //$NON-NLS-1$

    /** Environment variable overriding the per-forwarded-call backend timeout in seconds. */
    public static final String ENV_TIMEOUT = "EDT_MCP_PROXY_TIMEOUT"; //$NON-NLS-1$

    /**
     * Environment variable requesting a non-loopback bind host (e.g. {@code "0.0.0.0"}).
     * Setting it, like {@code --bind}, opts into {@link #allowRemote}.
     */
    public static final String ENV_HOST = "EDT_MCP_PROXY_HOST"; //$NON-NLS-1$

    private static final String OPT_PORT = "--port"; //$NON-NLS-1$
    private static final String OPT_SCAN = "--scan"; //$NON-NLS-1$
    private static final String OPT_REFRESH = "--refresh"; //$NON-NLS-1$
    private static final String OPT_TIMEOUT = "--timeout"; //$NON-NLS-1$
    private static final String OPT_BIND = "--bind"; //$NON-NLS-1$
    private static final String OPT_CONFIG = "--config"; //$NON-NLS-1$

    private static final String PROP_PORT = "port"; //$NON-NLS-1$
    private static final String PROP_SCAN = "scan"; //$NON-NLS-1$
    private static final String PROP_REFRESH = "refresh"; //$NON-NLS-1$
    private static final String PROP_TIMEOUT = "timeout"; //$NON-NLS-1$
    private static final String PROP_BIND = "bind"; //$NON-NLS-1$

    /** Name of the config file auto-discovered next to the running jar when {@code --config} is absent. */
    private static final String AUTO_CONFIG_FILE_NAME = "edt-mcp-proxy.properties"; //$NON-NLS-1$

    private static final int DEFAULT_PORT = 8764;
    private static final int DEFAULT_SCAN_FROM = 8765;
    private static final int DEFAULT_SCAN_TO = 8774;
    private static final int DEFAULT_REFRESH_SECONDS = 20;
    /**
     * How long EDT itself waits for a tool call before it answers "still running, outcome unknown" (mirrors
     * {@code McpServer.DEFERRED_RESPONSE_DEADLINE_MS} of the plugin, which the proxy does not compile against).
     */
    static final int BACKEND_RESPONSE_DEADLINE_SECONDS = 570;

    /** What the default leaves, past the backend's own deadline, for that answer to travel back. */
    private static final int RELAY_MARGIN_SECONDS = 30;

    /**
     * Above the backend's deadline, so a long call ends with EDT's own answer while the proxy still holds the call
     * and can route its cancellation - not with the proxy giving up first on a call that goes on running.
     */
    static final int DEFAULT_BACKEND_TIMEOUT_SECONDS = BACKEND_RESPONSE_DEADLINE_SECONDS + RELAY_MARGIN_SECONDS;

    private static final int MIN_PORT = 1;
    private static final int MAX_PORT = 65535;

    /** HTTP port the proxy listens on. Default {@value #DEFAULT_PORT}; {@code 0} = pick an ephemeral port. */
    public final int port;

    /** First backend port of the discovery scan range, inclusive. Default {@value #DEFAULT_SCAN_FROM}. */
    public final int scanFrom;

    /** Last backend port of the discovery scan range, inclusive. Default {@value #DEFAULT_SCAN_TO}. */
    public final int scanTo;

    /** Interval of the periodic backend registry refresh, in seconds. Default {@value #DEFAULT_REFRESH_SECONDS}. */
    public final int refreshSeconds;

    /** Timeout for a single forwarded backend call, in seconds. Default {@value #DEFAULT_BACKEND_TIMEOUT_SECONDS}. */
    public final int backendTimeoutSeconds;

    /**
     * {@code true} when the proxy is configured to bind beyond loopback (via {@code --bind} /
     * {@value #ENV_HOST}). Default {@code false} - loopback only, no authentication needed
     * because nothing off-box can reach the port.
     */
    public final boolean allowRemote;

    /**
     * The host to bind when {@link #allowRemote} is {@code true} (e.g. {@code "0.0.0.0"} for all
     * interfaces, or a specific interface address). {@code null} when {@link #allowRemote} is
     * {@code false} - the loopback address is used instead.
     */
    public final String bindHost;

    /** Kept out of status responses and diagnostics. */
    final ProxyCredentials credentials;

    private ProxyConfig(int port, int scanFrom, int scanTo, int refreshSeconds, int backendTimeoutSeconds,
        boolean allowRemote, String bindHost, ProxyCredentials credentials)
    {
        this.port = port;
        this.scanFrom = scanFrom;
        this.scanTo = scanTo;
        this.refreshSeconds = refreshSeconds;
        this.backendTimeoutSeconds = backendTimeoutSeconds;
        this.allowRemote = allowRemote;
        this.bindHost = bindHost;
        this.credentials = credentials;
    }

    /**
     * Parses the configuration from CLI arguments and environment variables.
     *
     * @param args CLI arguments as passed to {@code main}, may be {@code null} or empty
     * @param env environment variables (normally {@code System.getenv()}), may be {@code null}
     * @return the resolved configuration, never {@code null}
     * @throws IllegalArgumentException on any unknown option or invalid value, with an actionable message
     */
    public static ProxyConfig parse(String[] args, Map<String, String> env)
    {
        int port = DEFAULT_PORT;
        int scanFrom = DEFAULT_SCAN_FROM;
        int scanTo = DEFAULT_SCAN_TO;
        int refreshSeconds = DEFAULT_REFRESH_SECONDS;
        int backendTimeoutSeconds = DEFAULT_BACKEND_TIMEOUT_SECONDS;
        boolean allowRemote = false;
        String bindHost = null;

        // Layer 1 (lowest precedence after the built-in defaults above): the config file,
        // either --config PATH or the auto-discovered file next to the jar.
        ConfigFileSource configFile = loadConfigFileSource(args);
        String fileValue = trimmedOrNull(configFile.properties.getProperty(PROP_PORT));
        if (fileValue != null)
        {
            port = parseListenPort(configFileSource(configFile.label, PROP_PORT), fileValue);
        }
        fileValue = trimmedOrNull(configFile.properties.getProperty(PROP_SCAN));
        if (fileValue != null)
        {
            int[] range = parseScanRange(configFileSource(configFile.label, PROP_SCAN), fileValue);
            scanFrom = range[0];
            scanTo = range[1];
        }
        fileValue = trimmedOrNull(configFile.properties.getProperty(PROP_REFRESH));
        if (fileValue != null)
        {
            refreshSeconds = parsePositive(configFileSource(configFile.label, PROP_REFRESH), fileValue);
        }
        fileValue = trimmedOrNull(configFile.properties.getProperty(PROP_TIMEOUT));
        if (fileValue != null)
        {
            backendTimeoutSeconds = parsePositive(configFileSource(configFile.label, PROP_TIMEOUT), fileValue);
        }
        fileValue = trimmedOrNull(configFile.properties.getProperty(PROP_BIND));
        if (fileValue != null)
        {
            bindHost = parseHost(configFileSource(configFile.label, PROP_BIND), fileValue);
            allowRemote = true;
        }

        // Layer 2: environment variables (win over the config file, lose to the CLI below).
        if (env != null)
        {
            String value = trimmedOrNull(env.get(ENV_PORT));
            if (value != null)
            {
                port = parseListenPort(ENV_PORT, value);
            }
            value = trimmedOrNull(env.get(ENV_SCAN));
            if (value != null)
            {
                int[] range = parseScanRange(ENV_SCAN, value);
                scanFrom = range[0];
                scanTo = range[1];
            }
            value = trimmedOrNull(env.get(ENV_REFRESH));
            if (value != null)
            {
                refreshSeconds = parsePositive(ENV_REFRESH, value);
            }
            value = trimmedOrNull(env.get(ENV_TIMEOUT));
            if (value != null)
            {
                backendTimeoutSeconds = parsePositive(ENV_TIMEOUT, value);
            }
            value = trimmedOrNull(env.get(ENV_HOST));
            if (value != null)
            {
                bindHost = parseHost(ENV_HOST, value);
                allowRemote = true;
            }
        }

        // Layer 3 (highest precedence): CLI arguments.
        if (args != null)
        {
            for (int i = 0; i < args.length; i++)
            {
                String option = args[i];
                switch (option)
                {
                case OPT_PORT:
                    port = parseListenPort(OPT_PORT, optionValue(OPT_PORT, args, ++i));
                    break;
                case OPT_SCAN:
                    int[] range = parseScanRange(OPT_SCAN, optionValue(OPT_SCAN, args, ++i));
                    scanFrom = range[0];
                    scanTo = range[1];
                    break;
                case OPT_REFRESH:
                    refreshSeconds = parsePositive(OPT_REFRESH, optionValue(OPT_REFRESH, args, ++i));
                    break;
                case OPT_TIMEOUT:
                    backendTimeoutSeconds = parsePositive(OPT_TIMEOUT, optionValue(OPT_TIMEOUT, args, ++i));
                    break;
                case OPT_BIND:
                    bindHost = parseHost(OPT_BIND, optionValue(OPT_BIND, args, ++i));
                    allowRemote = true;
                    break;
                case OPT_CONFIG:
                    // The path was already consumed by loadConfigFileSource() above; just skip
                    // its value here so it is not mistaken for an unknown option.
                    optionValue(OPT_CONFIG, args, ++i);
                    break;
                default:
                    throw new IllegalArgumentException(
                        "Unknown option '" + option + "'. Run with --help for the supported options."); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }

        return new ProxyConfig(port, scanFrom, scanTo, refreshSeconds, backendTimeoutSeconds, allowRemote, bindHost,
            ProxyCredentials.parse(configFile.properties, env));
    }

    /** Resolves status/stop options without resolving or validating backend credentials. */
    static ClientOptions parseClient(String[] args, Map<String, String> env)
    {
        ConfigFileSource file = loadConfigFileSource(args);
        String value = trimmedOrNull(file.properties.getProperty(PROP_PORT));
        int port = value == null ? DEFAULT_PORT : parseListenPort(configFileSource(file.label, PROP_PORT), value);
        value = trimmedOrNull(file.properties.getProperty(PROP_BIND));
        String bind = value == null ? null : parseHost(configFileSource(file.label, PROP_BIND), value);
        value = env == null ? null : trimmedOrNull(env.get(ENV_HOST));
        if (value != null)
        {
            bind = parseHost(ENV_HOST, value);
        }
        value = env == null ? null : trimmedOrNull(env.get(ENV_PORT));
        if (value != null)
        {
            port = parseListenPort(ENV_PORT, value);
        }
        if (args != null)
        {
            for (int i = 0; i < args.length; i++)
            {
                String option = args[i];
                if (OPT_PORT.equals(option))
                {
                    port = parseListenPort(OPT_PORT, optionValue(option, args, ++i));
                }
                else if (OPT_CONFIG.equals(option))
                {
                    optionValue(option, args, ++i);
                }
                else if (OPT_BIND.equals(option))
                {
                    bind = parseHost(OPT_BIND, optionValue(option, args, ++i));
                }
                else
                {
                    throw new IllegalArgumentException("Unknown option '" + option
                        + "'. Status and stop accept --port N, --bind HOST and --config PATH.");
                }
            }
        }
        if (port == 0)
        {
            throw new IllegalArgumentException("Status and stop require the running proxy's actual port;"
                + " supply --port N when the server configuration uses port=0.");
        }
        return new ClientOptions(port, bind, ProxyCredentials.readClientToken(file.properties, env));
    }

    static final class ClientOptions
    {
        final int port;
        final String token;
        final InetAddress address;

        ClientOptions(int port, String bind, String token)
        {
            this.port = port;
            this.token = token;
            try
            {
                // Match ProxyServer.start(), including the JVM's IPv6 preference when no bind is given.
                InetAddress resolved = bind == null ? InetAddress.getLoopbackAddress() : InetAddress.getByName(bind);
                // A wildcard listener includes loopback only in its own address family.
                address = resolved.isAnyLocalAddress()
                    ? InetAddress.getByName(resolved instanceof Inet6Address ? "::1" : "127.0.0.1") : resolved;
            }
            catch (UnknownHostException e)
            {
                throw new IllegalArgumentException("Cannot resolve the configured proxy bind address: " + bind);
            }
        }

        URI uri(String path)
        {
            // Use the resolved numeric address for every request, including session cleanup.
            String host = address instanceof Inet6Address ? "[" + address.getHostAddress() + "]"
                : address.getHostAddress();
            return URI.create("http://" + host + ":" + port + path);
        }
    }

    /**
     * Returns the default proxy listen port, for CLI subcommands ({@code status}/{@code stop})
     * that talk to an already-running proxy without going through full {@link #parse} resolution.
     *
     * @return the default port ({@value #DEFAULT_PORT})
     */
    public static int defaultPort()
    {
        return DEFAULT_PORT;
    }

    /**
     * Returns the CLI usage text printed by {@code --help} and on invalid arguments.
     *
     * @return the multi-line usage text, never {@code null}
     */
    public static String usage()
    {
        return String.join(System.lineSeparator(),
            "edt-mcp-proxy - standalone MCP router for multiple 1C:EDT instances", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Usage: java -jar edt-mcp-proxy.jar serve [options]", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Options:", //$NON-NLS-1$
            "  --port N        HTTP port to listen on (default " + DEFAULT_PORT + ", 0 = ephemeral)", //$NON-NLS-1$ //$NON-NLS-2$
            "  --scan FROM-TO  Backend discovery port range, inclusive (default " + DEFAULT_SCAN_FROM + "-" //$NON-NLS-1$ //$NON-NLS-2$
                + DEFAULT_SCAN_TO + ")", //$NON-NLS-1$
            "  --refresh N     Periodic backend rediscovery interval in seconds (default " //$NON-NLS-1$
                + DEFAULT_REFRESH_SECONDS + ")", //$NON-NLS-1$
            "  --timeout N     Per-forwarded-call backend timeout in seconds (default " //$NON-NLS-1$
                + DEFAULT_BACKEND_TIMEOUT_SECONDS + ")", //$NON-NLS-1$
            "  --bind HOST     Bind HOST instead of loopback only (e.g. 0.0.0.0 for all interfaces).", //$NON-NLS-1$
            "                  Non-loopback binding requires a proxy auth token.", //$NON-NLS-1$
            "  --config PATH   Load port/scan/refresh/timeout/bind from a java.util.Properties", //$NON-NLS-1$
            "                  file (keys: port, scan, refresh, timeout, bind). Without this flag,", //$NON-NLS-1$
            "                  a file named " + AUTO_CONFIG_FILE_NAME + " next to the running jar is used if present.", //$NON-NLS-1$ //$NON-NLS-2$
            "  --help          Print this help and exit", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Authentication (config file only; tokens must not be put on the command line):",
            "  authToken / authTokenEnv           Proxy token, or name of its environment variable",
            "  backend.<port>.token / tokenEnv    EDT token, or name of its environment variable",
            "  Configure only one form per token. Backend tokens require proxy authentication.",
            "  Tokens are loaded at startup; restart after rotation. Use HTTPS/VPN for network traffic.",
            "",
            "Precedence: CLI options > environment variables > config file > defaults.", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Environment variables:", //$NON-NLS-1$
            "  EDT_MCP_PROXY_PORT, EDT_MCP_PROXY_SCAN (FROM-TO),", //$NON-NLS-1$
            "  EDT_MCP_PROXY_REFRESH, EDT_MCP_PROXY_TIMEOUT, EDT_MCP_PROXY_HOST,", //$NON-NLS-1$
            "  EDT_MCP_PROXY_AUTH_TOKEN (overrides authToken/authTokenEnv)");
    }

    private static String optionValue(String option, String[] args, int index)
    {
        if (index >= args.length)
        {
            throw new IllegalArgumentException(
                "Option '" + option + "' requires a value. Run with --help for usage."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return args[index];
    }

    private static String trimmedOrNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int parseListenPort(String source, String value)
    {
        int parsed = parseInt(source, value);
        if (parsed < 0 || parsed > MAX_PORT)
        {
            throw new IllegalArgumentException("Invalid value for " + source + ": '" + value //$NON-NLS-1$ //$NON-NLS-2$
                + "' - expected a port number 0-65535 (0 = ephemeral)."); //$NON-NLS-1$
        }
        return parsed;
    }

    private static int[] parseScanRange(String source, String value)
    {
        int dash = value.indexOf('-');
        if (dash <= 0 || dash >= value.length() - 1)
        {
            throw new IllegalArgumentException("Invalid value for " + source + ": '" + value //$NON-NLS-1$ //$NON-NLS-2$
                + "' - expected FROM-TO, e.g. 8765-8774."); //$NON-NLS-1$
        }
        int from = parseScanPort(source, value.substring(0, dash).trim());
        int to = parseScanPort(source, value.substring(dash + 1).trim());
        return new int[] { from, to };
    }

    private static int parseScanPort(String source, String value)
    {
        int parsed = parseInt(source, value);
        if (parsed < MIN_PORT || parsed > MAX_PORT)
        {
            throw new IllegalArgumentException("Invalid value for " + source + ": '" + value //$NON-NLS-1$ //$NON-NLS-2$
                + "' - scan ports must be 1-65535."); //$NON-NLS-1$
        }
        return parsed;
    }

    private static int parsePositive(String source, String value)
    {
        int parsed = parseInt(source, value);
        if (parsed < 1)
        {
            throw new IllegalArgumentException("Invalid value for " + source + ": '" + value //$NON-NLS-1$ //$NON-NLS-2$
                + "' - expected a positive integer (seconds)."); //$NON-NLS-1$
        }
        return parsed;
    }

    private static String parseHost(String source, String value)
    {
        String trimmed = value == null ? null : value.trim();
        if (trimmed == null || trimmed.isEmpty())
        {
            throw new IllegalArgumentException("Invalid value for " + source + ": '" + value //$NON-NLS-1$ //$NON-NLS-2$
                + "' - expected a non-empty host, e.g. 0.0.0.0."); //$NON-NLS-1$
        }
        return trimmed;
    }

    private static int parseInt(String source, String value)
    {
        try
        {
            return Integer.parseInt(value);
        }
        catch (NumberFormatException e)
        {
            throw new IllegalArgumentException("Invalid value for " + source + ": '" + value //$NON-NLS-1$ //$NON-NLS-2$
                + "' - expected an integer."); //$NON-NLS-1$
        }
    }

    // ------------------------------------------------------------------------------------
    // Config file (issue #253 follow-up, spec section 3).
    // ------------------------------------------------------------------------------------

    /**
     * Resolves the config-file layer: an explicit {@code --config PATH} wins and fails fast when
     * unreadable (the caller asked for it by name); otherwise a {@value #AUTO_CONFIG_FILE_NAME}
     * file next to the running jar is used when present, and silently skipped when it is not (or
     * when the jar directory cannot be determined at all) - the config file is always optional
     * unless named explicitly.
     *
     * @param args the CLI arguments (scanned only for {@code --config}), may be {@code null}
     * @return the resolved (possibly empty) properties plus the label used in diagnostics
     */
    private static ConfigFileSource loadConfigFileSource(String[] args)
    {
        String explicitPath = findConfigOption(args);
        if (explicitPath != null)
        {
            return new ConfigFileSource(loadPropertiesFile(explicitPath, true), explicitPath);
        }

        Path autoPath = discoverConfigFileNextToJar();
        if (autoPath == null)
        {
            return new ConfigFileSource(new Properties(), AUTO_CONFIG_FILE_NAME);
        }
        return new ConfigFileSource(loadPropertiesFile(autoPath.toString(), false), AUTO_CONFIG_FILE_NAME);
    }

    /**
     * Scans {@code args} for {@code --config PATH}, without validating any other option (the
     * main CLI loop in {@link #parse} does that afterwards).
     *
     * @param args the CLI arguments, may be {@code null}
     * @return the path given after {@code --config}, or {@code null} when the flag is absent
     * @throws IllegalArgumentException when {@code --config} is the last argument with no value
     */
    private static String findConfigOption(String[] args)
    {
        if (args == null)
        {
            return null;
        }
        for (int i = 0; i < args.length; i++)
        {
            if (OPT_CONFIG.equals(args[i]))
            {
                if (i + 1 >= args.length)
                {
                    throw new IllegalArgumentException(
                        "Option '" + OPT_CONFIG + "' requires a value. Run with --help for usage."); //$NON-NLS-1$ //$NON-NLS-2$
                }
                return args[i + 1];
            }
        }
        return null;
    }

    /**
     * Resolves the directory of the running jar via this class's {@link CodeSource} and
     * appends {@value #AUTO_CONFIG_FILE_NAME}. Package-private so a unit test can call it
     * directly and prove it never throws (only returns {@code null}) even when no usable jar
     * location exists, e.g. running from a test classpath directory instead of a packaged jar.
     *
     * @return the candidate config file path, or {@code null} when the jar directory cannot be
     *         determined
     */
    static Path discoverConfigFileNextToJar()
    {
        try
        {
            CodeSource codeSource = ProxyConfig.class.getProtectionDomain().getCodeSource();
            if (codeSource == null || codeSource.getLocation() == null)
            {
                return null;
            }
            Path location = Paths.get(codeSource.getLocation().toURI());
            Path jarDir = Files.isDirectory(location) ? location : location.getParent();
            return jarDir == null ? null : jarDir.resolve(AUTO_CONFIG_FILE_NAME);
        }
        catch (URISyntaxException | IllegalArgumentException | SecurityException e)
        {
            // No usable jar location - auto-discovery simply finds nothing; the config file is
            // always optional when it was not named explicitly via --config.
            return null;
        }
    }

    /**
     * Loads a {@link Properties} file from disk.
     *
     * @param path the file path, as given by the caller (used verbatim in diagnostics)
     * @param required when {@code true}, a missing/unreadable file fails fast; when
     *            {@code false} it is treated as an empty file (auto-discovery)
     * @return the loaded properties, or empty when {@code !required} and the file is absent
     * @throws IllegalArgumentException when {@code required} and the file cannot be read/parsed
     */
    private static Properties loadPropertiesFile(String path, boolean required)
    {
        Properties properties = new Properties();
        Path file = Paths.get(path);
        if (!Files.isReadable(file))
        {
            if (required)
            {
                throw new IllegalArgumentException("Config file '" + path + "' not found or not readable."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return properties;
        }
        try
        {
            com.ditrix.edt.mcp.server.ipc.PrivatePaths.verifyFile(file.toAbsolutePath().normalize());
        }
        catch (IOException | SecurityException e)
        {
            java.util.logging.Logger.getLogger(ProxyConfig.class.getName()).warning(
                "Cannot verify private config ownership and permissions. Restrict access before storing tokens.");
        }
        try (InputStream in = Files.newInputStream(file))
        {
            properties.load(in);
        }
        catch (IOException e)
        {
            throw new IllegalArgumentException("Failed to read config file '" + path + "': " + e.getMessage(), e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return properties;
    }

    /** Builds the diagnostic "source" label for a config-file-sourced value, e.g. {@code "config file edt-mcp-proxy.properties: scan"}. */
    private static String configFileSource(String label, String key)
    {
        return "config file " + label + ": " + key; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The config-file layer's resolved properties plus the label used to name it in diagnostics. */
    private static final class ConfigFileSource
    {
        final Properties properties;
        final String label;

        ConfigFileSource(Properties properties, String label)
        {
            this.properties = properties;
            this.label = label;
        }
    }
}
