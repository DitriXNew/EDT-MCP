/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;

/** WMI creates the GUI outside the client's process tree and Job Object. No system Java or PATH. */
public final class WindowsEdtStarter implements StartupCoordinator.Starter
{
    public static final class InstallationException extends IOException
    {
        private static final long serialVersionUID = 1L;
        private InstallationException(String message, Exception cause) { super(message, cause); }
    }

    private final Path install;
    private final Path workspace;
    private final Path configuration;
    private final boolean headless;
    private final WmiProbe wmi;
    public WindowsEdtStarter(Path install, Path workspace, Path configuration)
    { this(install, workspace, configuration, false); }

    public WindowsEdtStarter(Path install, Path workspace, Path configuration, boolean headless)
    { this(install, workspace, configuration, headless, new WmiProbe()); }

    WindowsEdtStarter(Path install, Path workspace, Path configuration, boolean headless, WmiProbe wmi)
    {
        this.install = install; this.workspace = workspace; this.configuration = configuration;
        this.headless = headless; this.wmi = wmi;
    }

    public static void checkRuntime(Path install) throws IOException
    {
        if (Runtime.version().feature() < 17) { throw new IOException("EDT MCP requires Java 17 or newer; use the EDT launcher or -vm."); }
        if (!System.getProperty("os.name").startsWith("Windows")) { return; }
        int required = 17;
        Path ini = install.resolve("1cedt.ini");
        String version = null;
        try
        {
            for (String line : Files.readAllLines(ini))
            {
                if (line.startsWith("-Dosgi.requiredJavaVersion="))
                {
                    version = line.substring(line.indexOf('=') + 1);
                    required = Integer.parseInt(version.split("\\.", 2)[0]);
                }
            }
        }
        catch (IOException e) { throw new InstallationException("Cannot read " + ini + ".", e); }
        catch (NumberFormatException e)
        { throw new InstallationException("Invalid -Dosgi.requiredJavaVersion value '" + version + "' in " + ini + ".", e); }
        if (Runtime.version().feature() < required)
        { throw new IOException("This EDT install requires Java " + required + "; select it with the EDT launcher -vm option."); }
    }

    @Override public StartupCoordinator.Started start() throws Exception
    {
        checkRuntime(install);
        return createDetached(command(), install, headless, wmi);
    }

    public List<String> command()
    {
        List<String> command = new ArrayList<>(List.of(install.resolve(headless ? "1cedtc.exe" : "1cedt.exe").toString(),
            "--launcher.ini", install.resolve("1cedt.ini").toString(), "--launcher.suppressErrors", "-nosplash",
            "-vm", Path.of(System.getProperty("java.home"), "bin", headless ? "java.exe" : "javaw.exe").toString(),
            "-install", install.toString(), "-data", workspace.toString()));
        if (configuration != null) { command.addAll(List.of("-configuration", configuration.toString())); }
        if (headless) { command.addAll(List.of("-application", "com.ditrix.edt.mcp.server.stdioHost")); }
        // Explicit launch-only override. Never changes the user's HTTP auto-start preference.
        command.addAll(List.of("--launcher.appendVmargs", "-vmargs", "-Dedt.mcp.stdioOnly=true"));
        return List.copyOf(command);
    }

    @Override public Long runningFor() throws Exception
    {
        if (!supportsStartup()) { return null; }
        String script = "$ErrorActionPreference='Stop';Get-CimInstance Win32_Process -Filter \"Name='1cedt.exe' OR Name='1cedtc.exe' "
            + "OR Name='javaw.exe' OR Name='java.exe'\" | ForEach-Object { if ($_.CommandLine) { [Console]::Out.WriteLine("
            + "[string]$_.ProcessId + [char]9 + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($_.CommandLine))) } }";
        String output = wmi.run(script, "process listing"); //$NON-NLS-1$
        for (String line : output.split("\\R"))
        {
            int tab = line.indexOf('\t');
            if (tab <= 0) { continue; }
            String commandLine = new String(Base64.getDecoder().decode(line.substring(tab + 1).trim()), StandardCharsets.UTF_8);
            if (launchesWorkspace(commandLine, workspace)) { return Long.parseLong(line.substring(0, tab).trim()); }
        }
        return null;
    }

    /** True for an EDT or its JVM opened on this workspace; stdio bootstraps name the workspace too and are skipped. */
    public static boolean launchesWorkspace(String commandLine, Path workspace)
    {
        List<String> args = arguments(commandLine);
        if (args.stream().anyMatch(a -> a.toLowerCase(java.util.Locale.ROOT).contains("edt-mcp-bootstrap"))) { return false; }
        for (int i = 0; i + 1 < args.size(); i++)
        {
            if (args.get(i).equalsIgnoreCase("-data") && normalized(args.get(i + 1)).equals(normalized(workspace.toString())))
            { return true; }
        }
        return false;
    }

    private static String normalized(String path)
    {
        String value = path.replace('/', '\\').toLowerCase(java.util.Locale.ROOT);
        while (value.length() > 3 && value.endsWith("\\")) { value = value.substring(0, value.length() - 1); }
        return value;
    }

    /** CommandLineToArgvW splitting: quotes group, 2n backslashes before a quote become n. */
    static List<String> arguments(String commandLine)
    {
        List<String> args = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false, any = false;
        int slashes = 0;
        for (char c : commandLine.toCharArray())
        {
            if (c == '\\') { slashes++; any = true; continue; }
            if (c == '"')
            {
                current.append("\\".repeat(slashes / 2)); any = true;
                if (slashes % 2 == 1) { current.append('"'); } else { quoted = !quoted; }
                slashes = 0; continue;
            }
            current.append("\\".repeat(slashes)); slashes = 0;
            if (!quoted && (c == ' ' || c == '\t'))
            {
                if (any) { args.add(current.toString()); current.setLength(0); any = false; }
                continue;
            }
            current.append(c); any = true;
        }
        current.append("\\".repeat(slashes));
        if (any) { args.add(current.toString()); }
        return args;
    }

    private static Process powershell(String script) throws IOException
    {
        Path powershell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        return new ProcessBuilder(powershell.toString(), "-NoLogo", "-NoProfile", //$NON-NLS-1$ //$NON-NLS-2$
            "-NonInteractive", "-WindowStyle", "Hidden", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "-EncodedCommand", Base64.getEncoder().encodeToString(( //$NON-NLS-1$
                "$OutputEncoding=[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false);" + script) //$NON-NLS-1$
                .getBytes(StandardCharsets.UTF_16LE)))
            .redirectErrorStream(true).start();
    }

    /** Subprocess seam: tests exercise the real timeout/drain path without Windows or a WMI service. */
    @FunctionalInterface interface Provider { Process start(String script) throws IOException; }

    static final class WmiProbe
    {
        final boolean supported;
        private final Provider provider;
        private final long timeoutMillis;

        WmiProbe()
        {
            this(System.getProperty("os.name").startsWith("Windows"), //$NON-NLS-1$ //$NON-NLS-2$
                WindowsEdtStarter::powershell, 15000);
        }

        WmiProbe(boolean supported, Provider provider, long timeoutMillis)
        { this.supported = supported; this.provider = provider; this.timeoutMillis = timeoutMillis; }

        String run(String script, String operation) throws IOException, InterruptedException
        {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            Process process = provider.start(script);
            var reader = new FutureTask<>(() -> {
                try (var input = process.getInputStream())
                { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
            });
            Thread drain = new Thread(reader, "edt-mcp-wmi-output"); //$NON-NLS-1$
            drain.setDaemon(true);
            boolean complete = false;
            try
            {
                // Drain concurrently: a full pipe must not block WMI. Process exit and EOF share one budget.
                drain.start();
                if (!process.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                { throw new TimeoutException(); }
                String output = reader.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                complete = true;
                if (process.exitValue() != 0)
                {
                    throw new IOException("Windows WMI " + operation //$NON-NLS-1$
                        + " failed (exit " + process.exitValue() //$NON-NLS-1$
                        + "): " + diagnostic(output)); //$NON-NLS-1$
                }
                return output;
            }
            catch (TimeoutException e)
            { throw new IOException("Windows WMI " + operation + " timed out.", e); } //$NON-NLS-1$ //$NON-NLS-2$
            catch (ExecutionException e)
            {
                throw new IOException("Cannot read Windows WMI " + operation + " output.", //$NON-NLS-1$ //$NON-NLS-2$
                    e.getCause());
            }
            finally
            {
                if (!complete) { process.destroyForcibly(); }
                reader.cancel(true);
            }
        }
    }

    private static String diagnostic(String output)
    {
        String text = output.strip();
        return text.isEmpty() ? "no provider diagnostics" //$NON-NLS-1$
            : text.substring(0, Math.min(text.length(), 4096));
    }

    @Override public String notReadyMessage()
    {
        return headless ? "Headless " + StartupCoordinator.IPC_NOT_READY + " "
            + AgentTexts.askUserThenRetry(StartupCoordinator.INSPECT_LOG) : StartupCoordinator.Starter.super.notReadyMessage();
    }

    @Override public boolean supportsStartup() { return wmi.supported; }

    public static StartupCoordinator.Started createDetached(List<String> command, Path workingDirectory) throws Exception
    { return createDetached(command, workingDirectory, false, new WmiProbe()); }

    private static StartupCoordinator.Started createDetached(List<String> command, Path workingDirectory,
        boolean headless, WmiProbe wmi) throws Exception
    {
        if (!wmi.supported)
        { throw new StartupCoordinator.AdvisedFailure(StartupCoordinator.STARTUP_UNSUPPORTED); }
        String commandLine = command.stream().map(WindowsEdtStarter::quote).collect(java.util.stream.Collectors.joining(" "));
        String script = "$ErrorActionPreference='Stop';$s=([wmiclass]'Win32_ProcessStartup').CreateInstance();"
            + "$s.ShowWindow=" + (headless ? "0" : "1") + ";$s.CreateFlags=16777216;$r=([wmiclass]'Win32_Process').Create("
            + literal(commandLine) + "," + literal(workingDirectory.toString()) + ",$s);"
            + "if($r.ReturnValue -ne 0){throw ('WMI Create failed: '+$r.ReturnValue)};[Console]::Out.Write($r.ProcessId)";
        try
        {
            String result = wmi.run(script, "launch").trim(); //$NON-NLS-1$
            long pid;
            try { pid = Long.parseLong(result); }
            catch (NumberFormatException e)
            { throw new IOException("Invalid WMI launch response: " + diagnostic(result), e); } //$NON-NLS-1$
            if (pid <= 0) { throw new IOException("Invalid WMI launch PID: " + pid); } //$NON-NLS-1$
            Instant start = ProcessHandle.of(pid).flatMap(p -> p.info().startInstant()).orElseThrow(
                () -> new IOException(
                    "The EDT launcher exited before its process identity could be recorded")); //$NON-NLS-1$
            return new StartupCoordinator.Started(pid, start.toString());
        }
        catch (IOException | IllegalArgumentException | SecurityException e)
        {
            throw new StartupCoordinator.AdvisedFailure("Windows WMI automatic startup is unavailable: " //$NON-NLS-1$
                + e.getMessage() + " " + StartupCoordinator.ASK_TO_OPEN_WORKSPACE); //$NON-NLS-1$
        }
    }

    static String literal(String value) { return "'" + value.replace("'", "''") + "'"; }
    public static String quote(String value)
    {
        // Windows CommandLineToArgvW quoting, including trailing backslashes and quotes.
        StringBuilder out = new StringBuilder("\"");
        int slashes = 0;
        for (char c : value.toCharArray())
        {
            if (c == '\\') { slashes++; continue; }
            if (c == '"') { out.append("\\".repeat(slashes * 2 + 1)).append(c); }
            else { out.append("\\".repeat(slashes)).append(c); }
            slashes = 0;
        }
        return out.append("\\".repeat(slashes * 2)).append('"').toString();
    }
}
