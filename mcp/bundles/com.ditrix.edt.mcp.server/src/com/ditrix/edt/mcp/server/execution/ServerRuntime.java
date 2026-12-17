// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.execution;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Consumer;

/** Operations shared by the HTTP and IPC front ends. The host owns startup and shutdown. */
public interface ServerRuntime
{
    /** Starts the listener; {@code reason} names the initiator and is logged first. */
    void start(int port, ServerLifecycleReason reason) throws IOException;

    /** Stops the listener; {@code reason} names the initiator and is logged first. */
    void stop(ServerLifecycleReason reason);

    boolean hostShutdownArmed();

    boolean requestHostShutdown(Consumer<Boolean> completion);

    /** Restarts the listener; {@code reason} names the initiator and is logged before the stop. */
    void restart(int port, ServerLifecycleReason reason) throws IOException;

    boolean isRunning();

    int getPort();

    boolean isBoundRemotely();

    ThreadPoolExecutor getMainExecutor();

    ExecutorService getSseExecutor();

    long getRequestCount();

    void incrementRequestCount();

    String getCurrentToolName();

    void bindToolCall(ActiveToolCall call);

    void unbindToolCall();

    ActiveToolCall getExecutingToolCall();

    boolean isToolExecuting();

    long getToolExecutionSeconds();

    void setUserSignal(ActiveToolCall call, UserSignal signal);

    void publishActiveToolCall(ActiveToolCall toolCall);

    ActiveToolCall getActiveToolCall();

    void clearActiveToolCall(ActiveToolCall toolCall);

    boolean interruptToolCall(UserSignal signal);

    CancellationSlots.Registration registerToolCall(Object session, ActiveToolCall call);

    boolean holdsToolCallId(Object session, Object requestId);

    void unregisterToolCall(Object session, ActiveToolCall call);

    boolean cancelToolCall(Object session, Object requestId);

    void endQueuedCallsOf(Object session);

    boolean reserveDeferredExchange();

    void releaseDeferredExchange();

    void forgetCancellations(Object session);

    ToolLane laneFor(String toolName);

    long getToolQueueWaitMs();

    TrackedCalls getDeferredHttpCalls();

    boolean endCancelled(ActiveToolCall call);

    void deliverLater(ActiveToolCall call);

    ScheduledFuture<?> scheduleDeadline(Runnable task, long delayMillis); // NOSONAR mirrors ScheduledExecutorService.schedule(Runnable)

    boolean interruptToolCall(ActiveToolCall call, UserSignal signal);

    Set<String> controlTools();
}
