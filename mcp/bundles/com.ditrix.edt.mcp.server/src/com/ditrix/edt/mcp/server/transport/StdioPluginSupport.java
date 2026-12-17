/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.Platform;
import org.eclipse.osgi.service.datalocation.Location;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.utils.FileUrls;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.ipc.EndpointRegistry;
import com.ditrix.edt.mcp.server.ipc.PrivatePaths;

/** Plugin lifecycle adapter and read-only client configuration export. */
public final class StdioPluginSupport
{
    /** The running listener; replaced only under the class lock, read lock-free by {@link #isIpcRunning}. */
    private static final AtomicReference<IpcListener> LISTENER = new AtomicReference<>();
    private StdioPluginSupport() { }

    public static synchronized void start()
    {
        if (LISTENER.get() != null) { return; }
        Path bootstrap = null;
        try { bootstrap = extractBootstrap(); }
        catch (Exception e) { Log.warning("Cannot extract the stdio bootstrap (" + e.getClass().getSimpleName() + "); HTTP is unaffected.", e); }
        try
        {
            Path workspace = realLocation(Platform.getInstanceLocation(), "instance");
            LISTENER.set(new IpcListener(new EndpointRegistry(EndpointRegistry.privateDirectory(
                EndpointRegistry.userDirectory().resolve("ipc")), workspace),
                PluginState.current().getBundle().getVersion().toString(), bootstrap));
            Log.info("EDT MCP IPC listener started for " + workspace);
        }
        catch (Exception e) { Log.warning("Cannot start EDT MCP IPC listener (" + e.getClass().getSimpleName() + "); HTTP is unaffected.", e); }
    }

    public static boolean isIpcRunning()
    { IpcListener current = LISTENER.get(); return current != null && current.isRunning(); }

    public static synchronized void stop()
    {
        IpcListener current = LISTENER.getAndSet(null);
        if (current != null)
        {
            try { current.close(); } catch (IOException e) { Log.error("Cannot close EDT MCP IPC listener", e); }
        }
    }

    public static synchronized Path extractBootstrap() throws IOException
    {
        Path install = realLocation(Platform.getInstallLocation(), "install");
        Path root = EndpointRegistry.privateDirectory(EndpointRegistry.userDirectory().resolve("bootstrap"));
        Path directory = EndpointRegistry.privateDirectory(root.resolve(EndpointRegistry.workspaceKey(install)));
        return extractBootstrap(directory, embedded("edt-mcp-runtime.jar"), embedded("edt-mcp-bootstrap.jar"), Files::delete);
    }

    @FunctionalInterface
    interface RuntimeDelete { void delete(Path runtime) throws IOException; }

    @FunctionalInterface
    interface EntryWrite { void write(Path destination, byte[] entry) throws IOException; }

    static Path extractBootstrap(Path directory, byte[] runtime, byte[] entry, RuntimeDelete delete) throws IOException
    { return extractBootstrap(directory, runtime, entry, delete, StdioPluginSupport::writeJar); }

    static Path extractBootstrap(Path directory, byte[] runtime, byte[] entry, RuntimeDelete delete,
        EntryWrite writeEntry) throws IOException
    {
        Path destination = directory.resolve("edt-mcp-bootstrap.jar");
        try (var channel = PrivatePaths.lockFile(directory.resolve("extract.lock"));
             var lock = channel.lock())
        {
            String hash;
            try { hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(runtime)); }
            catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
            String current = hash + ".jar";
            Path currentPointer = directory.resolve("current");
            Path previousPointer = directory.resolve("previous");
            String previous = RuntimeFiles.runtimePointer(currentPointer);
            // Re-extracting the same build must not discard the preceding generation.
            if (current.equals(previous)) { previous = RuntimeFiles.runtimePointer(previousPointer); }
            writeJar(directory.resolve(current), runtime);
            EndpointRegistry.atomicWrite(previousPointer, previous == null ? "" : previous + "\n");
            EndpointRegistry.atomicWrite(currentPointer, current + "\n");
            // Publish compatible runtime updates before touching the stable entry. A preloaded
            // or locked ABI 1 entry must continue to discover the new runtime through current.
            try { writeEntry.write(destination, entry); }
            finally { RuntimeFiles.cleanupRuntimes(directory, current, previous, delete); }
            return destination;
        }
    }

    private static byte[] embedded(String name) throws IOException
    {
        var entry = PluginState.current().getBundle().getEntry("bootstrap/" + name);
        if (entry == null) { throw new IOException("This plugin build has no embedded " + name); }
        try (var input = entry.openStream()) { return input.readAllBytes(); }
    }

    private static void writeJar(Path destination, byte[] bytes) throws IOException
    {
        PrivatePaths.noLinks(destination);
        if (Files.exists(destination))
        {
            PrivatePaths.verifyFile(destination);
            if (java.util.Arrays.equals(Files.readAllBytes(destination), bytes)) { return; }
        }
        try
        {
            PrivatePaths.atomicWrite(destination, bytes);
        }
        catch (java.nio.file.AccessDeniedException e)
        { throw new IOException("Close stdio clients, then restart EDT for this installation and workspace to retry bootstrap extraction (GUI or headless).", e); }
    }

    /** The real path of an Eclipse location; the URL may be raw (see {@link FileUrls}). */
    static Path realLocation(Location location, String name) throws IOException
    {
        URL url = location == null ? null : location.getURL();
        if (url == null) { throw new IOException("The EDT " + name + " location is not available"); }
        return FileUrls.toPath(url).toRealPath();
    }

    public static String clientConfiguration() throws Exception
    {
        Path install = realLocation(Platform.getInstallLocation(), "install");
        Path workspace = realLocation(Platform.getInstanceLocation(), "instance");
        Path configuration = realLocation(Platform.getConfigurationLocation(), "configuration");
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        var arguments = windows ? List.of("--launcher.ini", install.resolve("1cedt.ini").toString(), "--launcher.suppressErrors",
            "-nosplash", "-vm", Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
            "-configuration", configuration.toString(),
            "-startup", extractBootstrap().toString(), "-install", install.toString(), "-data", workspace.toString())
            : List.of("-jar", extractBootstrap().toString(), "-install", install.toString(), "-data", workspace.toString());
        return new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(java.util.Map.of(
            "mcpServers", java.util.Map.of("edt", java.util.Map.of("type", "stdio",
                "command", windows ? install.resolve("1cedtc.exe").toString()
                    : Path.of(System.getProperty("java.home"), "bin", "java").toString(), "args", arguments))));
    }

    /** Generation pointers and cleanup under the bootstrap extraction lock. */
    private static final class RuntimeFiles
    {
        // ABI 1 is the original current/previous/<sha256>.jar layout. Keep the entry unchanged
        // until an incompatible runtime contract requires a new ABI namespace.
        private static final String RUNTIME_NAME_PATTERN = "[a-f0-9]{64}\\.jar";

        private static String runtimePointer(Path pointer) throws IOException
        {
            if (!Files.exists(pointer, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { return null; }
            PrivatePaths.verifyFile(pointer);
            String name = Files.readString(pointer).trim();
            return name.matches(RUNTIME_NAME_PATTERN) ? name : null;
        }

        private static void cleanupRuntimes(Path directory, String current, String previous, RuntimeDelete delete)
        {
            try
            {
                PrivatePaths.verifyDirectory(directory);
                try (var files = Files.newDirectoryStream(directory))
                {
                    for (Path file : files)
                    {
                        String name = file.getFileName().toString();
                        if (!name.matches(RUNTIME_NAME_PATTERN) || name.equals(current) || name.equals(previous)) { continue; }
                        deleteObsoleteRuntime(file, name, delete);
                    }
                }
            }
            catch (IOException | java.nio.file.DirectoryIteratorException e)
            { Log.debug("Cannot enumerate obsolete stdio runtimes (" + e.getClass().getSimpleName() + ")"); }
        }

        private static void deleteObsoleteRuntime(Path file, String name, RuntimeDelete delete)
        {
            try { PrivatePaths.verifyFile(file); delete.delete(file); }
            catch (IOException e)
            { Log.debug("Cannot remove obsolete stdio runtime " + name + " (" + e.getClass().getSimpleName() + ")"); }
        }
    }
}
