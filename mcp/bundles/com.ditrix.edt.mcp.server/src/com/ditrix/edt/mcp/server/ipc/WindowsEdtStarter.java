/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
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
import java.util.function.Consumer;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;

/** WMI creates the GUI outside the client's process tree and Job Object. No system Java or PATH. */
public final class WindowsEdtStarter implements StartupCoordinator.Starter
{
    private static final String WINDOWS_WMI = "Windows WMI "; //$NON-NLS-1$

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
            if (line.isBlank()) { continue; }
            try
            {
                int tab = line.indexOf('\t');
                if (tab <= 0) { throw new IllegalArgumentException(); }
                long pid = Long.parseLong(line.substring(0, tab).trim());
                if (pid <= 0) { throw new IllegalArgumentException(); }
                String commandLine = utf8(Base64.getDecoder().decode(line.substring(tab + 1).trim()));
                if (commandLine.isBlank()) { throw new IllegalArgumentException(); }
                if (launchesWorkspace(commandLine, workspace)) { return pid; }
            }
            catch (IOException | IllegalArgumentException e)
            {
                // Neither malformed rows nor their parser exceptions may expose another process's command line.
                throw new IOException("Invalid WMI process listing."); //$NON-NLS-1$
            }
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
        ArgvSplitter splitter = new ArgvSplitter();
        for (char c : commandLine.toCharArray()) { splitter.accept(c); }
        return splitter.finish();
    }

    /** The state of {@link #arguments}: the arguments so far, the one being built, its quoting and pending backslashes. */
    private static final class ArgvSplitter
    {
        private final List<String> args = new ArrayList<>();
        private final StringBuilder current = new StringBuilder();
        private boolean quoted;
        private boolean any;
        private int slashes;

        void accept(char c)
        {
            if (c == '\\') { slashes++; any = true; }
            else if (c == '"') { quote(); }
            else { ordinary(c); }
        }

        private void quote()
        {
            current.append("\\".repeat(slashes / 2)); any = true;
            if (slashes % 2 == 1) { current.append('"'); } else { quoted = !quoted; }
            slashes = 0;
        }

        private void ordinary(char c)
        {
            current.append("\\".repeat(slashes)); slashes = 0; //$NON-NLS-1$
            if (!quoted && (c == ' ' || c == '\t'))
            {
                if (any) { args.add(current.toString()); current.setLength(0); any = false; }
            }
            else { current.append(c); any = true; }
        }

        List<String> finish()
        {
            current.append("\\".repeat(slashes));
            if (any) { args.add(current.toString()); }
            return args;
        }
    }

    private static Process powershell(String script) throws IOException
    {
        Path powershell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        return new ProcessBuilder(powershell.toString(), "-NoLogo", "-NoProfile", //$NON-NLS-1$ //$NON-NLS-2$
            "-NonInteractive", "-WindowStyle", "Hidden", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "-EncodedCommand", Base64.getEncoder().encodeToString(( //$NON-NLS-1$
                "$OutputEncoding=[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false);try {" //$NON-NLS-1$
                + script
                + "} catch {[Console]::Error.Write('WMI provider failed (HRESULT '" //$NON-NLS-1$
                + "+$_.Exception.HResult+')');exit 1}") //$NON-NLS-1$
                .getBytes(StandardCharsets.UTF_16LE)))
            .start();
    }

    /** Subprocess seam: tests exercise the real timeout/drain path without Windows or a WMI service. */
    @FunctionalInterface interface Provider { Process start(String script) throws IOException; }

    /** Evidence that no EDT was created: the provider never started, or WMI returned a nonzero Create result. */
    private static final class NotLaunchedException extends IOException
    {
        private static final long serialVersionUID = 1L;
        NotLaunchedException(String message, Throwable cause) { super(message, cause); }
    }

    static final class WmiProbe
    {
        final boolean supported;
        private final Provider provider;
        private final long timeoutMillis;
        private final long cleanupMillis;
        private final Consumer<String> warning;

        WmiProbe()
        {
            this(System.getProperty("os.name").startsWith("Windows"), //$NON-NLS-1$ //$NON-NLS-2$
                WindowsEdtStarter::powershell, 15000);
        }

        WmiProbe(boolean supported, Provider provider, long timeoutMillis)
        {
            this(supported, provider, timeoutMillis, 1000,
                message -> System.getLogger(WindowsEdtStarter.class.getName())
                    .log(System.Logger.Level.WARNING, message));
        }

        WmiProbe(boolean supported, Provider provider, long timeoutMillis, long cleanupMillis, Consumer<String> warning)
        {
            this.supported = supported; this.provider = provider; this.timeoutMillis = timeoutMillis;
            this.cleanupMillis = cleanupMillis; this.warning = warning;
        }

        String run(String script, String operation) throws IOException, InterruptedException
        {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            Process process;
            try { process = provider.start(script); }
            catch (IOException | SecurityException e)
            { throw new NotLaunchedException("Cannot start Windows WMI provider.", null); } //$NON-NLS-1$
            var output = new OutputReader(process.getInputStream(), false, "edt-mcp-wmi-output"); //$NON-NLS-1$
            var errors = new OutputReader(process.getErrorStream(), true, "edt-mcp-wmi-errors"); //$NON-NLS-1$
            boolean complete = false;
            try
            {
                // Both pipes drain concurrently; process exit and both EOFs share one budget.
                output.thread.start();
                errors.thread.start();
                if (!process.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                { throw new TimeoutException(); }
                String rows = output.result.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                String stderr = errors.result.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                complete = true;
                if (process.exitValue() != 0)
                {
                    String message = WINDOWS_WMI + operation
                        + " failed (exit " + process.exitValue() //$NON-NLS-1$
                        + "): " + diagnostic(stderr); //$NON-NLS-1$
                    // Exit 64 plus this exact marker is emitted only after a nonzero WMI Create ReturnValue.
                    if (process.exitValue() == 64
                        && rows.isBlank() && stderr.strip().matches("WMI Create failed: [1-9]\\d{0,9}")) //$NON-NLS-1$
                    { throw new NotLaunchedException(message, null); }
                    throw new IOException(message);
                }
                return rows;
            }
            catch (TimeoutException e)
            { throw new IOException(WINDOWS_WMI + operation + " timed out.", e); } //$NON-NLS-1$
            catch (ExecutionException e)
            {
                // Stream failures can carry the same sensitive data as the stream itself. Drop their cause.
                throw new IOException("Cannot read Windows WMI " + operation + " output."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new InterruptedException(
                    WINDOWS_WMI + operation + " interrupted."); //$NON-NLS-1$
            }
            finally
            {
                cleanup(process, List.of(output, errors), complete);
            }
        }

        private void cleanup(Process process, List<OutputReader> readers, boolean complete)
        {
            boolean interrupted = Thread.interrupted();
            try
            {
                if (!complete)
                {
                    process.destroyForcibly();
                    try
                    {
                        if (!process.waitFor(cleanupMillis, TimeUnit.MILLISECONDS))
                        {
                            warning.accept("WMI provider did not exit within cleanup timeout."); //$NON-NLS-1$
                        }
                    }
                    catch (InterruptedException e) { interrupted = true; }
                }
                readers.forEach(reader -> reader.result.cancel(true));
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cleanupMillis);
                for (OutputReader reader : readers)
                {
                    long remaining = deadline - System.nanoTime();
                    try { if (remaining > 0) { TimeUnit.NANOSECONDS.timedJoin(reader.thread, remaining); } }
                    catch (InterruptedException e) { interrupted = true; }
                    if (reader.thread.isAlive())
                    {
                        warning.accept(
                            "Windows WMI output reader did not exit within the cleanup timeout."); //$NON-NLS-1$
                    }
                }
            }
            finally { if (interrupted) { Thread.currentThread().interrupt(); } }
        }

        private static String diagnostic(String stderr)
        {
            // PowerShell's default error renderer includes source excerpts (and the embedded launch command).
            // Allow only complete, fixed diagnostics and numeric codes, never free-form provider text.
            String text = stderr.lines().map(String::strip).filter(line ->
                line.equals("Access denied") || line.equals("WMI policy denied") //$NON-NLS-1$ //$NON-NLS-2$
                    || line.matches("WMI Create failed: [1-9]\\d{0,9}") //$NON-NLS-1$
                    || line.matches("WMI provider failed \\(HRESULT -?\\d{1,10}\\)")) //$NON-NLS-1$
                .distinct().limit(8).collect(java.util.stream.Collectors.joining("; ")); //$NON-NLS-1$
            return text.isEmpty() ? "no safe provider diagnostics" : text; //$NON-NLS-1$
        }
    }

    private static String utf8(byte[] bytes) throws IOException
    { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }

    private static final class OutputReader
    {
        private final FutureTask<String> result;
        private final Thread thread;

        OutputReader(InputStream input, boolean diagnostic, String name)
        {
            result = new FutureTask<>(() -> {
                try (input)
                {
                    if (!diagnostic) { return utf8(input.readAllBytes()); }
                    // Drain the whole pipe, but retain at most 4 KiB for diagnostic classification.
                    var retained = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    boolean truncated = false;
                    for (int size; (size = input.read(buffer)) != -1;)
                    {
                        int keep = Math.min(size, 4096 - retained.size());
                        retained.write(buffer, 0, keep);
                        truncated |= keep < size;
                    }
                    // A truncated stream cannot be mistaken for an exact Create-refusal marker.
                    return retained.toString(StandardCharsets.UTF_8)
                        + (truncated ? "\n[truncated]" : ""); //$NON-NLS-1$ //$NON-NLS-2$
                }
            });
            thread = new Thread(result, name);
            thread.setDaemon(true);
        }
    }

    @Override public String notReadyMessage()
    {
        return headless ? "Headless " + StartupCoordinator.IPC_NOT_READY + " "
            + AgentTexts.askUserThenRetry(StartupCoordinator.INSPECT_LOG) : StartupCoordinator.Starter.super.notReadyMessage();
    }

    @Override public boolean supportsStartup() { return wmi.supported; }

    public static StartupCoordinator.Started createDetached(List<String> command, Path workingDirectory) throws IOException
    { return createDetached(command, workingDirectory, false, new WmiProbe()); }

    private static StartupCoordinator.Started createDetached(List<String> command, Path workingDirectory,
        boolean headless, WmiProbe wmi) throws IOException
    {
        if (!wmi.supported)
        { throw new StartupCoordinator.AdvisedFailure(StartupCoordinator.STARTUP_UNSUPPORTED); }
        String commandLine = command.stream().map(WindowsEdtStarter::quote).collect(java.util.stream.Collectors.joining(" "));
        String script = "$ErrorActionPreference='Stop';$s=([wmiclass]'Win32_ProcessStartup').CreateInstance();"
            + "$s.ShowWindow=" + (headless ? "0" : "1") + ";$s.CreateFlags=16777216;$r=([wmiclass]'Win32_Process').Create("
            + literal(commandLine) + "," + literal(workingDirectory.toString()) + ",$s);"
            + "if($r.ReturnValue -ne 0){" //$NON-NLS-1$
            + "[Console]::Error.Write('WMI Create failed: '+$r.ReturnValue);exit 64};" //$NON-NLS-1$
            + "[Console]::Out.Write($r.ProcessId)"; //$NON-NLS-1$
        try
        {
            String result = wmi.run(script, "launch").trim(); //$NON-NLS-1$
            long pid = launchedPid(result);
            if (pid <= 0) { throw new IOException("Invalid WMI launch PID."); } //$NON-NLS-1$
            Instant start = ProcessHandle.of(pid).flatMap(p -> p.info().startInstant()).orElseThrow(
                () -> new IOException(
                    "The EDT launcher exited before its process identity could be recorded")); //$NON-NLS-1$
            return new StartupCoordinator.Started(pid, start.toString());
        }
        catch (IOException | IllegalArgumentException | SecurityException | InterruptedException e)
        {
            if (e instanceof InterruptedException) { Thread.currentThread().interrupt(); }
            String reason = e instanceof IOException ? e.getMessage()
                : "Cannot verify Windows WMI launch outcome."; //$NON-NLS-1$
            throw new StartupCoordinator.AdvisedFailure("Windows WMI automatic startup is unavailable: " //$NON-NLS-1$
                + reason + " " + (e instanceof NotLaunchedException //$NON-NLS-1$
                    ? StartupCoordinator.ASK_TO_OPEN_WORKSPACE : StartupCoordinator.UNCERTAIN_START));
        }
    }

    /** Parses the PID that the WMI launch printed. */
    private static long launchedPid(String result) throws IOException
    {
        try { return Long.parseLong(result); }
        catch (NumberFormatException e)
        { throw new IOException("Invalid WMI launch response."); } //$NON-NLS-1$
    }

    static String literal(String value)
    {
        // PowerShell treats smart quotes as delimiters even inside a single-quoted literal.
        StringBuilder out = new StringBuilder("'");
        for (char c : value.toCharArray())
        {
            if (c == '\'' || (c >= '\u2018' && c <= '\u201B'))
            {
                out.append(c);
            }
            out.append(c);
        }
        return out.append('\'').toString();
    }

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
