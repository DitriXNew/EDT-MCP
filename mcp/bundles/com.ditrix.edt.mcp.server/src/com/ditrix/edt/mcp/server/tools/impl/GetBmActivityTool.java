/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BmActivity;
import com.ditrix.edt.mcp.server.utils.BmActivity.GateCounters;
import com.ditrix.edt.mcp.server.utils.BmActivity.ServiceWaiter;
import com.ditrix.edt.mcp.server.utils.BmActivity.Snapshot;
import com.ditrix.edt.mcp.server.utils.BmActivity.ThreadFacts;
import com.ditrix.edt.mcp.server.utils.BmActivity.Transaction;
import com.ditrix.edt.mcp.server.utils.BmActivityReader;
import com.ditrix.edt.mcp.server.utils.BmActivityVerdict;
import com.ditrix.edt.mcp.server.utils.BmActivityVerdict.Verdict;
import com.ditrix.edt.mcp.server.utils.BmThreadSampler;

/**
 * Read-only diagnosis of the BM platform's operation gate: whether EDT is busy, or stuck behind a transaction
 * that cannot finish. The gate is workspace-global, so the answer is too.
 * <p>
 * Reads private gate fields and thread dumps only; it opens no BM transaction, calls no EDT getter that takes the
 * gate lock and never touches the UI thread, so it answers even while the gate is jammed.
 */
public class GetBmActivityTool implements IMcpTool
{
    private static final String WAITING_SERVICE_OPERATIONS = "waitingServiceOperations"; //$NON-NLS-1$

    public static final String NAME = McpConstants.TOOL_GET_BM_ACTIVITY;

    static final String KEY_SAMPLE_MS = "sampleMs"; //$NON-NLS-1$
    static final String KEY_MAX_FRAMES = "maxFrames"; //$NON-NLS-1$

    static final int DEFAULT_SAMPLE_MS = 1000;
    static final int MAX_SAMPLE_MS = 2000;
    static final int DEFAULT_MAX_FRAMES = 12;
    static final int MAX_MAX_FRAMES = 40;

    private final BmActivity.Reader reader;

    public GetBmActivityTool()
    {
        this(new BmActivityReader());
    }

    GetBmActivityTool(BmActivity.Reader reader)
    {
        this.reader = reader;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Tell whether EDT's BM platform is idle, busy, waiting, likely stuck or deadlocked: gate counters, " //$NON-NLS-1$
            + "the threads owning active transactions, and the service operation waiting for them. Workspace-wide. " //$NON-NLS-1$
            + "Call it when clean_project or a writer reports a BM service operation waiting. The verdict is a " //$NON-NLS-1$
            + "hint; observedForMs counts from this tool's first sight. " //$NON-NLS-1$
            + "Full parameters and examples: call get_tool_guide('get_bm_activity')."; //$NON-NLS-1$
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .integerProperty(KEY_SAMPLE_MS, "Milliseconds to watch the owners for CPU and stack progress, " //$NON-NLS-1$
                + "0 to " + MAX_SAMPLE_MS + " (default " + DEFAULT_SAMPLE_MS + "). 0 skips the progress check.") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .integerProperty(KEY_MAX_FRAMES, "Stack frames shown per thread, 1 to " + MAX_MAX_FRAMES //$NON-NLS-1$
                + " (default " + DEFAULT_MAX_FRAMES + ").") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .enumProperty("verdict", "idle, busy, waiting, likelyStuck, deadlocked (proven cycle only) or " //$NON-NLS-1$ //$NON-NLS-2$
                + "unknown (gate unreadable)", BmActivityVerdict.VALUES.toArray(new String[0])) //$NON-NLS-1$
            .stringProperty("verdictReason", "One sentence with the evidence the verdict used") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("advice", "What to do next") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("gate", "Gate counters; a counter that could not be read is absent") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("transactions", "Active BM transactions: thread, readOnly, namespaces, " //$NON-NLS-1$ //$NON-NLS-2$
                + "observedForMs (since this tool first saw it; absent on the first call), ownerIsMcpTool (absent " //$NON-NLS-1$
                + "when the owner's full stack could not be read)") //$NON-NLS-1$
            .objectArrayProperty(WAITING_SERVICE_OPERATIONS, "Threads parked in beginServiceOperation: thread, " //$NON-NLS-1$
                + "operation, observedForMs") //$NON-NLS-1$
            .objectArrayProperty("blockedOnGate", "Threads parked in beginTransaction behind the gate") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("uiThread", "The UI thread; absent on a headless host") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("startingProjects", "Projects whose lifecycle phase is starting or restarting") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("sampleMs", "The sample length actually used") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        Integer sampleMs = readBounded(params, KEY_SAMPLE_MS, DEFAULT_SAMPLE_MS, 0, MAX_SAMPLE_MS);
        if (sampleMs == null)
        {
            return boundsError(KEY_SAMPLE_MS, params.get(KEY_SAMPLE_MS), 0, MAX_SAMPLE_MS);
        }
        Integer maxFrames = readBounded(params, KEY_MAX_FRAMES, DEFAULT_MAX_FRAMES, 1, MAX_MAX_FRAMES);
        if (maxFrames == null)
        {
            return boundsError(KEY_MAX_FRAMES, params.get(KEY_MAX_FRAMES), 1, MAX_MAX_FRAMES);
        }
        // On the UI thread (an in-process bridge call) the tool must not sleep: one dump only.
        int used = BmThreadSampler.callerIsUiThread() ? 0 : sampleMs.intValue();
        Snapshot snapshot;
        try
        {
            snapshot = reader.read(used);
        }
        catch (VirtualMachineError e)
        {
            throw e;
        }
        catch (RuntimeException e)
        {
            return ToolResult.error("The BM activity could not be read: " + e //$NON-NLS-1$
                + ". The call changed nothing; call get_server_status for what EDT is running.").toJson(); //$NON-NLS-1$
        }
        return render(snapshot, BmActivityVerdict.classify(snapshot), used, maxFrames.intValue());
    }

    /** The value of an optional integer parameter within bounds, the default when absent, {@code null} when invalid. */
    static Integer readBounded(Map<String, String> params, String key, int defaultValue, int min, int max)
    {
        String raw = params == null ? null : params.get(key);
        if (raw == null || raw.isBlank())
        {
            return Integer.valueOf(defaultValue);
        }
        try
        {
            double number = Double.parseDouble(raw.trim());
            if (number != Math.floor(number) || number < min || number > max)
            {
                return null;
            }
            return Integer.valueOf((int) number);
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private static String boundsError(String key, String value, int min, int max)
    {
        return ToolResult.error(key + " must be an integer from " + min + " to " + max + ", but was '" + value //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "'. Omit it to use the default.").toJson(); //$NON-NLS-1$
    }

    /** Renders the snapshot; absent facts are left out rather than written as null. */
    static String render(Snapshot snapshot, Verdict verdict, int sampleMs, int maxFrames)
    {
        Integer gateLock = snapshot.gate().lockIdentity();
        ToolResult result = ToolResult.success()
            .put("verdict", verdict.verdict()) //$NON-NLS-1$
            .put("verdictReason", verdict.reason()) //$NON-NLS-1$
            .put("advice", verdict.advice()) //$NON-NLS-1$
            .put("sampleMs", sampleMs) //$NON-NLS-1$
            .put("gate", gate(snapshot, gateLock, maxFrames)); //$NON-NLS-1$
        List<Object> transactions = new ArrayList<>();
        for (Transaction transaction : snapshot.transactions())
        {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("thread", thread(transaction.thread(), gateLock, maxFrames)); //$NON-NLS-1$
            entry.put("readOnly", transaction.readOnly()); //$NON-NLS-1$
            entry.put("namespaces", transaction.namespaces()); //$NON-NLS-1$
            entry.put("observedForMs", transaction.observedForMs()); //$NON-NLS-1$
            entry.put("ownerIsMcpTool", transaction.ownerIsMcpTool()); //$NON-NLS-1$
            transactions.add(entry);
        }
        result.put("transactions", transactions); //$NON-NLS-1$
        List<Object> waiters = new ArrayList<>();
        for (ServiceWaiter waiter : snapshot.serviceWaiters())
        {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("thread", thread(waiter.thread(), gateLock, maxFrames)); //$NON-NLS-1$
            entry.put("operation", waiter.operation()); //$NON-NLS-1$
            entry.put("observedForMs", waiter.observedForMs()); //$NON-NLS-1$
            waiters.add(entry);
        }
        result.put(WAITING_SERVICE_OPERATIONS, waiters);
        List<Object> blocked = new ArrayList<>();
        for (ThreadFacts thread : snapshot.blockedOnGate())
        {
            blocked.add(thread(thread, gateLock, maxFrames));
        }
        result.put("blockedOnGate", blocked); //$NON-NLS-1$
        if (snapshot.ui() != null)
        {
            result.put("uiThread", thread(snapshot.ui(), gateLock, maxFrames)); //$NON-NLS-1$
        }
        result.put("startingProjects", snapshot.startingProjects()); //$NON-NLS-1$
        return result.toJson();
    }

    private static Map<String, Object> gate(Snapshot snapshot, Integer gateLock, int maxFrames)
    {
        GateCounters gate = snapshot.gate();
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("state", gate.state()); //$NON-NLS-1$
        entry.put("activeTransactions", gate.activeTransactions()); //$NON-NLS-1$
        entry.put("serviceOperationRunning", gate.serviceOperationRunning()); //$NON-NLS-1$
        entry.put(WAITING_SERVICE_OPERATIONS, gate.waitingServiceOperations());
        entry.put("uninterruptableOperations", gate.uninterruptableOperations()); //$NON-NLS-1$
        if (snapshot.runner() != null)
        {
            entry.put("serviceOperationRunner", thread(snapshot.runner(), gateLock, maxFrames)); //$NON-NLS-1$
        }
        entry.values().removeIf(java.util.Objects::isNull);
        return entry;
    }

    private static Map<String, Object> thread(ThreadFacts thread, Integer gateLock, int maxFrames)
    {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", thread.name()); //$NON-NLS-1$
        entry.put("id", thread.id()); //$NON-NLS-1$
        entry.put("state", thread.state()); //$NON-NLS-1$
        entry.put("job", thread.job()); //$NON-NLS-1$
        entry.put("cpuMsInSample", thread.cpuMsInSample()); //$NON-NLS-1$
        entry.put("stackChangedInSample", thread.stackChangedInSample()); //$NON-NLS-1$
        entry.put("waitingOn", BmActivityVerdict.waitingOn(thread, gateLock)); //$NON-NLS-1$
        entry.put("topFrames", thread.frames().subList(0, Math.min(maxFrames, thread.frames().size()))); //$NON-NLS-1$
        entry.values().removeIf(java.util.Objects::isNull);
        return entry;
    }
}
