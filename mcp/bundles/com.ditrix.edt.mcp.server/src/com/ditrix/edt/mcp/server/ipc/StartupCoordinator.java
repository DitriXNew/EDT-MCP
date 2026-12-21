/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.Gson;

/** Serializes first-call starts across bootstrap processes. A durable claim survives the client. */
public final class StartupCoordinator
{
    /** How long an agent is told to wait for an EDT that is starting: an estimate of a start, not a bound of it. */
    static final int START_RETRY_SECONDS = 15;
    public static final String STARTING = "EDT is starting. " + AgentTexts.retrySameCallIn(START_RETRY_SECONDS) + " "
        + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
    /** The one step that helps where EDT is not started for the user: the user opens the workspace in EDT. */
    static final String ASK_TO_OPEN_WORKSPACE = AgentTexts.askUserThenRetry("open this workspace in EDT");
    /** Why EDT is not started for the user off Windows, and the step that helps. */
    public static final String STARTUP_UNSUPPORTED = "Automatic EDT startup is supported only on Windows. " + ASK_TO_OPEN_WORKSPACE;
    public static final String OPEN_WORKSPACE = STARTUP_UNSUPPORTED + " " + McpConstants.NOTHING_RAN;
    /** EDT may already have started even though its running state could not be confirmed. */
    static final String UNCERTAIN_START = AgentTexts.uncertainEdtStartup(START_RETRY_SECONDS);
    /** EDT runs and its IPC listener is not up: the fact, before what the user is asked to look at. */
    public static final String IPC_NOT_READY = "EDT is running but IPC is not ready.";
    /** What the user looks at when a windowed EDT does not answer. */
    public static final String INSPECT_WINDOW = "inspect the EDT window";
    /** What the user looks at when a headless EDT does not answer: it has no window, only its log. */
    public static final String INSPECT_LOG = "inspect the EDT workspace log";
    /** The answer while the bridge attaches to a live EDT: the same call is worth repeating after its attach wait. */
    public static final String CONNECTING = McpConstants.EDT_CONNECTING + " "
        + AgentTexts.retrySameCallIn(TimeUnit.MILLISECONDS.toSeconds(StdioBootstrap.ATTACH_WAIT_MS)) + " "
        + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
    /** The workspace is open in an EDT whose IPC listener this bridge cannot reach. */
    public static final String OCCUPIED = "This workspace is already open, but its EDT MCP IPC listener is unavailable. "
        + AgentTexts.askUserThenRetry("inspect Window > Preferences > MCP Server") + " " + McpConstants.NOTHING_RAN;
    private static final Gson JSON = new Gson();
    public record Started(long pid, String startTime) { }

    /**
     * A failure to start EDT whose message already asks the user for the one step that helps and says when to retry:
     * whoever reports it adds no invitation of its own, only what it means for the call.
     */
    public static final class AdvisedFailure extends java.io.IOException
    {
        private static final long serialVersionUID = 1L;

        /** @param message why, then the step that helps, as {@link AgentTexts#askUserThenRetry} words it */
        public AdvisedFailure(String message) { super(message); }
    }
    private record Claim(String requested, Started process) { }
    @FunctionalInterface public interface Starter
    {
        Started start() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
        default boolean supportsStartup() { return true; }
        default String notReadyMessage()
        { return IPC_NOT_READY + " " + AgentTexts.askUserThenRetry(INSPECT_WINDOW + " for a blocking dialog"); }
        /** An EDT launched for this workspace before it locks it; null only for a successful listing with no match. */
        default Long runningFor() throws Exception { return null; } // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }
    private enum RunningState { ABSENT, PRESENT, UNKNOWN }
    private record Running(RunningState state, Long pid, String reason) { }
    private final EndpointRegistry registry;
    private final Starter starter;
    public StartupCoordinator(EndpointRegistry registry, Starter starter)
    { this.registry = registry; this.starter = starter; }

    public String ensureStarted() throws Exception
    { return ensureStarted(() -> { }); }

    public String ensureStarted(Runnable launching) throws Exception
    {
        if (!starter.supportsStartup()) { return OPEN_WORKSPACE; }
        try (FileChannel channel = PrivatePaths.lockFile(registry.lockPath()))
        {
            FileLock acquired;
            try { acquired = channel.tryLock(); }
            catch (OverlappingFileLockException e) { return STARTING; }
            if (acquired == null) { return STARTING; }
            try (FileLock lock = acquired)
            {
                String answer = answerWithoutLaunch();
                if (answer != null) { return answer; }
                EndpointRegistry.atomicWrite(registry.claimPath(), JSON.toJson(new Claim(Instant.now().toString(), null)));
                // Keep the claim if the provider outcome is uncertain. Never blindly retry a launch.
                launching.run();
                Started process = starter.start();
                EndpointRegistry.atomicWrite(registry.claimPath(), JSON.toJson(new Claim(Instant.now().toString(), process)));
                return STARTING;
            }
        }
    }

    /** @return the answer when EDT must not be launched now (connecting, starting, occupied, uncertain), or null to launch */
    private String answerWithoutLaunch() throws java.io.IOException
    {
        var endpoint = registry.read();
        if (endpoint != null && EndpointRegistry.live(endpoint))
        { return CONNECTING; }
        EndpointRegistry.StartupClaim claim;
        try { claim = registry.readStartupClaim(); }
        catch (java.io.IOException e) { return unknownStartup(e.getMessage()); }
        if (claim != null)
        {
            boolean live = claim.namesALiveProcess();
            if (claim.isRecent(Instant.now()) && (claim.pid() == null || live)) { return STARTING; }
            if (live) { return starter.notReadyMessage() + " " + McpConstants.NOTHING_RAN; }
        }
        // A missing listener must never cause a second EDT against an already-open workspace.
        EndpointRegistry.LockState workspaceLock = registry.workspaceLockState();
        if (workspaceLock == EndpointRegistry.LockState.UNKNOWN)
        { return unknownStartup("Cannot probe the EDT workspace lock."); } //$NON-NLS-1$
        if (workspaceLock == EndpointRegistry.LockState.HELD) { return OCCUPIED; }
        // An EDT started outside the bootstrap takes the workspace lock seconds after launch.
        return answerForRunningEdt();
    }

    /** @return the answer when an EDT is already running for this workspace or that is unknown, or null */
    private String answerForRunningEdt()
    {
        Running running = runningFor();
        if (running.state() == RunningState.UNKNOWN)
        {
            return unknownStartup("Cannot determine whether EDT is already running: " //$NON-NLS-1$
                + running.reason());
        }
        if (running.state() == RunningState.PRESENT) { return startingElsewhere(running.pid()); }
        return null;
    }

    private static String unknownStartup(String reason)
    { return reason + " " + UNCERTAIN_START + " " + McpConstants.NOTHING_RAN; } //$NON-NLS-1$ //$NON-NLS-2$

    private Running runningFor()
    {
        try
        {
            Long pid = starter.runningFor();
            return new Running(pid == null ? RunningState.ABSENT : RunningState.PRESENT, pid, null);
        }
        catch (Exception e)
        {
            if (e instanceof InterruptedException) { Thread.currentThread().interrupt(); }
            String reason = e.getMessage();
            return new Running(RunningState.UNKNOWN, null,
                reason == null || reason.isBlank() ? e.getClass().getSimpleName() : reason);
        }
    }

    static String startingElsewhere(long pid)
    {
        return "An EDT for this workspace is already starting (process " + pid + "). "
            + AgentTexts.retrySameCallIn(START_RETRY_SECONDS) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
    }

    /** @return what the user looks at when an EDT of this kind does not answer */
    public static String whatToInspect(boolean headless) { return headless ? INSPECT_LOG : INSPECT_WINDOW; }
}
