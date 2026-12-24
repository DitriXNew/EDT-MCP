/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IDebugEventSetListener;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IThread;

import com.ditrix.edt.mcp.server.host.Log;

/**
 * Singleton registry that tracks active 1C debug sessions, suspended state and
 * issues stable IDs for threads/stack frames so MCP tools can refer to them
 * across calls.
 *
 * <p>The registry installs a single {@link IDebugEventSetListener} on the
 * Eclipse {@link DebugPlugin} on first use. Suspend events are recorded per
 * launch (keyed by {@code applicationId} extracted from the launch configuration —
 * real {@code ATTR_APPLICATION_ID} for runtime-client launches, or the synthetic
 * {@code attach:<configName>} id for attach launches); resume/terminate events
 * purge the cached snapshot and any associated IDs.
 */
public final class DebugSessionRegistry // NOSONAR intentional singleton (Eclipse service / getInstance); a single instance is by design
{
    private static final DebugSessionRegistry INSTANCE = new DebugSessionRegistry();

    private final AtomicBoolean listenerRegistered = new AtomicBoolean(false);
    private Runnable listenerDisposable;
    private final AtomicLong idGenerator = new AtomicLong(1);

    /** applicationId → most recent suspend snapshot. */
    private final Map<String, SuspendSnapshot> snapshots = new ConcurrentHashMap<>();
    /** stable threadId → live IThread reference. */
    private final Map<Long, IThread> threadsById = new ConcurrentHashMap<>();
    /** stable frameRef → live IStackFrame reference. */
    private final Map<Long, IStackFrame> framesById = new ConcurrentHashMap<>();
    /** stable threadId → owning applicationId (for cleanup). */
    private final Map<Long, String> threadAppId = new ConcurrentHashMap<>();
    /** stable frameRef → owning applicationId (for cleanup). */
    private final Map<Long, String> frameAppId = new ConcurrentHashMap<>();

    /** Upper bound of {@link #endedIds}; the set is emptied when it is reached. */
    private static final int MAX_ENDED_IDS = 256;

    /**
     * Application ids whose debug session ended (a TERMINATE event, or terminate_launch removing the
     * launch) and have not suspended since, so a wait on such an id can say the session ended.
     */
    private final Set<String> endedIds = ConcurrentHashMap.newKeySet();

    private DebugSessionRegistry()
    {
    }

    public static DebugSessionRegistry get()
    {
        return INSTANCE;
    }

    /** Snapshot of a suspended thread at the moment a SUSPEND event arrived. */
    public static final class SuspendSnapshot
    {
        public final long threadId;
        public final IThread thread;
        public final long timestamp;

        SuspendSnapshot(long threadId, IThread thread)
        {
            this.threadId = threadId;
            this.thread = thread;
            this.timestamp = System.currentTimeMillis();
        }
    }

    /**
     * Lazily installs the global debug event listener. Safe to call from any thread.
     */
    public synchronized Runnable ensureListenerRegistered()
    {
        if (!listenerRegistered.compareAndSet(false, true))
        {
            return listenerDisposable;
        }
        DebugPlugin debugPlugin = DebugPlugin.getDefault();
        if (debugPlugin == null)
        {
            listenerRegistered.set(false);
            return listenerDisposable;
        }
        IDebugEventSetListener listener = new IDebugEventSetListener()
        {
            @Override
            public void handleDebugEvents(DebugEvent[] events)
            {
                for (DebugEvent ev : events)
                {
                    handleEvent(ev);
                }
            }
        };
        debugPlugin.addDebugEventListener(listener);
        listenerDisposable = ListenerDisposables.register(() -> {
            debugPlugin.removeDebugEventListener(listener);
            listenerRegistered.set(false);
        });
        Log.info("DebugSessionRegistry: event listener registered"); //$NON-NLS-1$
        return listenerDisposable;
    }

    /** Package-visible for headless unit testing (a {@link DebugEvent} is a plain DTO). */
    void handleEvent(DebugEvent ev)
    {
        Object source = ev.getSource();
        switch (ev.getKind())
        {
            case DebugEvent.SUSPEND:
                if (source instanceof IThread)
                {
                    onSuspend((IThread) source);
                }
                break;
            case DebugEvent.RESUME:
                if (source instanceof IThread)
                {
                    onResumeOrTerminate(findApplicationIdFor((IThread) source));
                    // Launch-attribute lookup above can NEVER produce a minted
                    // ServerApplication.<app> key, so snapshots injected under such
                    // keys survived their own resume — purge them by
                    // reverse thread lookup. Evaluation resumes are skipped: the
                    // thread returns to the very same suspend location, and for a
                    // minted key no follow-up SUSPEND event would re-create the
                    // snapshot it would destroy.
                    if (!ev.isEvaluation())
                    {
                        purgeByEventSource(source, true);
                    }
                }
                else if (source instanceof IDebugTarget && ev.isStepStart())
                {
                    // A 1C step fires RESUME on the target and the thread only gets a CHANGE
                    // event, so a step started outside the step tool (an EDT toolbar button)
                    // shows up only here. A plain resume also fires a target RESUME with
                    // detail 1 (STEP_INTO), so the event alone proves nothing: each registered
                    // thread's own isStepping() decides.
                    forgetSteppingThreads((IDebugTarget) source);
                }
                break;
            case DebugEvent.TERMINATE:
                if (source instanceof IDebugTarget)
                {
                    onTerminate(findApplicationIdFor((IDebugTarget) source));
                }
                else if (source instanceof IThread)
                {
                    // One thread ending does not end the session: its snapshot goes, no end mark.
                    onResumeOrTerminate(findApplicationIdFor((IThread) source));
                }
                else if (source instanceof ILaunch)
                {
                    onTerminate(findApplicationIdFor((ILaunch) source));
                }
                // Same minted-key blind spot as RESUME — purge whatever
                // the terminated thread/target/launch still owns, unconditionally.
                purgeByEventSource(source, false, !(source instanceof IThread));
                break;
            default:
                break;
        }
    }

    /**
     * Purges every cached application whose REGISTERED thread matches the given
     * debug-event source — reverse lookup through the {@code threadAppId}/
     * {@code threadsById} maps (every snapshot's thread is registered there, both by
     * {@link #onSuspend} and {@link #injectSuspend}). This is the only event-driven
     * cleanup path for snapshots keyed by ids the launch-attribute lookup cannot
     * produce — i.e. minted {@code ServerApplication.<app>} keys.
     *
     * <p>A thread matches when it IS the source, or its debug target / launch is the
     * source (TERMINATE events may carry any of the three).
     *
     * <p>{@code onlyIfNotSuspended} guards RESUME events against asynchronous event
     * dispatch: a LATE resume event — dispatched after a poll-based tool (step /
     * wait_for_break) already observed the NEXT suspend and injected a fresh
     * snapshot for the same thread — must not destroy that fresh snapshot. If the
     * source thread still reports suspended, the resume is stale news; skip.
     *
     * <p>Package-visible for headless unit testing.
     *
     * @param source the debug-event source ({@link IThread}, {@link IDebugTarget}
     *     or {@link ILaunch}; anything else is ignored)
     * @param onlyIfNotSuspended when {@code true} and the source is a thread that
     *     still reports suspended, the purge is skipped (RESUME semantics)
     */
    synchronized void purgeByEventSource(Object source, boolean onlyIfNotSuspended)
    {
        purgeByEventSource(source, onlyIfNotSuspended, false);
    }

    /** As {@link #purgeByEventSource(Object, boolean)}; {@code ended} also marks each purged id as ended. */
    private synchronized void purgeByEventSource(Object source, boolean onlyIfNotSuspended, boolean ended)
    {
        if (source == null)
        {
            return;
        }
        if (onlyIfNotSuspended && source instanceof IThread)
        {
            try
            {
                if (((IThread) source).isSuspended())
                {
                    return; // late event — the thread is already suspended again
                }
            }
            catch (Exception ex)
            {
                // state unknown — fall through and purge (resume was reported)
            }
        }
        List<String> stale = new ArrayList<>();
        for (Map.Entry<Long, String> entry : threadAppId.entrySet())
        {
            IThread thread = threadsById.get(entry.getKey());
            if (thread != null && matchesEventSource(thread, source) && !stale.contains(entry.getValue()))
            {
                stale.add(entry.getValue());
            }
        }
        for (String appId : stale)
        {
            if (ended)
            {
                markEnded(appId);
            }
            forgetApplication(appId);
        }
    }

    /**
     * Forgets the state of every registered thread of the target that is stepping: its
     * thread ids, the frames registered for it and the snapshot it owns. This is the
     * cleanup for a step started outside the step tool, which EDT reports only as a
     * step-detail RESUME on the target.
     *
     * <p>The cleanup is per thread, never per application. An application can hold
     * several registered stops, and the event is dispatched asynchronously: a late
     * RESUME arrives after the stepping thread (or another thread) already stopped
     * again and produced a fresh snapshot, and that snapshot must survive. A thread
     * that is not stepping keeps everything; so does one whose state cannot be read.
     *
     * <p>A plain resume also fires a target RESUME with detail 1, but it leaves its
     * threads RESUMED, not STEPPING, so it is a no-op here; the thread RESUME it fires
     * as well is handled by the thread branch of {@link #handleEvent}.
     *
     * <p>Package-visible for headless unit testing.
     *
     * @param target the debug target named by the RESUME event
     */
    synchronized void forgetSteppingThreads(IDebugTarget target)
    {
        if (target == null)
        {
            return;
        }
        List<IThread> stepping = new ArrayList<>();
        for (IThread thread : threadsById.values())
        {
            if (thread != null && !containsIdentity(stepping, thread) && isSteppingOn(thread, target))
            {
                stepping.add(thread);
            }
        }
        if (stepping.isEmpty())
        {
            return;
        }
        threadsById.entrySet().removeIf(entry -> {
            if (containsIdentity(stepping, entry.getValue()))
            {
                threadAppId.remove(entry.getKey());
                return true;
            }
            return false;
        });
        framesById.entrySet().removeIf(entry -> {
            if (containsIdentity(stepping, threadOf(entry.getValue())))
            {
                frameAppId.remove(entry.getKey());
                return true;
            }
            return false;
        });
        snapshots.values().removeIf(snapshot -> containsIdentity(stepping, snapshot.thread));
        notifyAll();
    }

    /**
     * @return {@code true} when the thread belongs to the target (identity) and reports
     *     stepping. An unreadable state answers {@code false}: the thread is kept. Never throws.
     */
    private static boolean isSteppingOn(IThread thread, IDebugTarget target)
    {
        try
        {
            return thread.getDebugTarget() == target && thread.isStepping();
        }
        catch (Exception ex)
        {
            return false; // state unknown — keep the thread
        }
    }

    /** @return the frame's thread, or {@code null} when it cannot be read. Never throws. */
    private static IThread threadOf(IStackFrame frame)
    {
        try
        {
            return frame != null ? frame.getThread() : null;
        }
        catch (Exception ex)
        {
            return null; // unknown owner — keep the frame
        }
    }

    private static boolean containsIdentity(List<IThread> threads, Object candidate)
    {
        if (candidate == null)
        {
            return false;
        }
        for (IThread thread : threads)
        {
            if (thread == candidate)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * @return {@code true} when the registered thread belongs to the debug-event
     *     source: it IS the source thread, or its debug target / launch is the
     *     source. Identity comparison only; best-effort, never throws.
     */
    private static boolean matchesEventSource(IThread thread, Object source)
    {
        if (thread == source)
        {
            return true;
        }
        try
        {
            if (source instanceof IDebugTarget)
            {
                return thread.getDebugTarget() == source;
            }
            if (source instanceof ILaunch)
            {
                return thread.getLaunch() == source;
            }
        }
        catch (Exception ex)
        {
            // best-effort
        }
        return false;
    }

    private synchronized void onSuspend(IThread thread)
    {
        String appId = findApplicationIdFor(thread);
        if (appId == null)
        {
            return;
        }
        // Always a new stop: a 1C step fires its RESUME on the target, so one thread can suspend
        // twice with no thread RESUME between. Ids handed out earlier for this thread stop
        // resolving when the target's step RESUME is dispatched while the thread is still
        // stepping; a RESUME dispatched after the thread stopped again leaves them alive.
        long threadId = idGenerator.getAndIncrement();
        threadsById.put(threadId, thread);
        threadAppId.put(threadId, appId);
        SuspendSnapshot snapshot = new SuspendSnapshot(threadId, thread);
        snapshots.put(appId, snapshot);
        endedIds.remove(appId);
        // notify any waiters
        notifyAll();
    }

    private synchronized void onResumeOrTerminate(String appId)
    {
        forgetApplication(appId);
    }

    private synchronized void onTerminate(String appId)
    {
        markEnded(appId);
        forgetApplication(appId);
    }

    /**
     * Records that the debug session of {@code appId} ended, so a later {@code wait_for_break} or
     * {@code step} on that id answers {@code terminated} instead of waiting out its timeout. The mark
     * is dropped when that id suspends again. No-op for a {@code null} id.
     *
     * @param appId the applicationId (real or synthetic) whose session ended
     */
    public void markEnded(String appId)
    {
        if (appId == null)
        {
            return;
        }
        if (endedIds.size() >= MAX_ENDED_IDS)
        {
            endedIds.clear();
        }
        endedIds.add(appId);
    }

    /**
     * Whether the session of {@code appId} ended and has not suspended since.
     *
     * @param appId the applicationId (real or synthetic)
     * @return {@code true} if a TERMINATE event or terminate_launch marked it ended
     */
    public boolean hasEnded(String appId)
    {
        return appId != null && endedIds.contains(appId);
    }

    /**
     * Purges every cached entry the registry holds for the given applicationId —
     * the suspend snapshot plus all thread/frame references owned by that app —
     * and wakes any waiters. This is exactly the cleanup a RESUME/TERMINATE debug
     * event performs, exposed so {@code terminate_launch} can clear the registry
     * for a launch it removes from {@link ILaunchManager} even when no TERMINATE
     * event ever fired (the stale/orphaned-launch case).
     *
     * <p>No-op for a {@code null} appId or an appId with no cached state.
     *
     * @param appId the applicationId (real or synthetic) to forget
     */
    public synchronized void forgetApplication(String appId)
    {
        if (appId == null)
        {
            return;
        }
        snapshots.remove(appId);
        // drop stale thread/frame references for this app
        threadAppId.entrySet().removeIf(entry -> {
            if (appId.equals(entry.getValue()))
            {
                threadsById.remove(entry.getKey());
                return true;
            }
            return false;
        });
        // drop frames owned by this application
        frameAppId.entrySet().removeIf(entry -> {
            if (appId.equals(entry.getValue()))
            {
                framesById.remove(entry.getKey());
                return true;
            }
            return false;
        });
        notifyAll();
    }

    /**
     * Blocks the calling thread until a SUSPEND snapshot for the given application
     * appears, or the timeout expires.
     *
     * @return snapshot if a suspend was observed (or already present), or {@code null} on timeout.
     */
    public synchronized SuspendSnapshot waitForSuspend(String applicationId, long timeoutMs)
            throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + timeoutMs;
        SuspendSnapshot s = snapshots.get(applicationId);
        if (s != null)
        {
            return s;
        }
        while (true)
        {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0)
            {
                return null;
            }
            wait(remaining);
            s = snapshots.get(applicationId);
            if (s != null)
            {
                return s;
            }
        }
    }

    /** Registers an IStackFrame and returns a stable id for later lookup. */
    public synchronized long registerFrame(IStackFrame frame)
    {
        String appId = null;
        try
        {
            appId = findApplicationIdFor(frame.getThread());
        }
        catch (Exception ex)
        {
            // best effort
        }
        return registerFrame(frame, appId);
    }

    /**
     * Registers an IStackFrame owned by the given session, so forgetting that session drops it.
     * Pass the key the frame's snapshot lives under: a launchless server session's minted key is
     * never derivable from the frame's own launch.
     *
     * @param frame the stack frame
     * @param applicationId the owning session key, or {@code null} to leave it untracked
     * @return the stable frame reference
     */
    public synchronized long registerFrame(IStackFrame frame, String applicationId)
    {
        long id = idGenerator.getAndIncrement();
        framesById.put(id, frame);
        if (applicationId != null)
        {
            frameAppId.put(id, applicationId);
        }
        return id;
    }

    /** Returns true if the registry already holds a suspend snapshot for the given appId. */
    public boolean hasSnapshot(String appId)
    {
        return appId != null && snapshots.containsKey(appId);
    }

    /**
     * Injects a synthetic suspend snapshot for a thread that was already suspended
     * before the listener was installed. This allows wait_for_break to pick it up
     * without requiring a new SUSPEND event.
     */
    public synchronized void injectSuspend(String appId, IThread thread)
    {
        if (appId == null || thread == null || snapshots.containsKey(appId))
        {
            return;
        }
        long threadId = idGenerator.getAndIncrement();
        threadsById.put(threadId, thread);
        threadAppId.put(threadId, appId);
        SuspendSnapshot snapshot = new SuspendSnapshot(threadId, thread);
        snapshots.put(appId, snapshot);
        endedIds.remove(appId);
        notifyAll();
    }

    /**
     * Clears the snapshot for the given applicationId without touching thread/frame
     * caches. Used by StepTool to prevent waitForSuspend from returning the stale
     * pre-step snapshot.
     */
    public synchronized void clearSnapshot(String appId)
    {
        if (appId != null)
        {
            snapshots.remove(appId);
        }
    }

    public IThread getThread(long threadId)
    {
        return threadsById.get(threadId);
    }

    /**
     * Returns the applicationId under which the given stable threadId was
     * registered (by {@link #injectSuspend} or the SUSPEND event listener) —
     * i.e. the canonical key the thread's suspend snapshot lives under. This is
     * the authoritative key for tools that operate by {@code threadId} (step,
     * resume): re-deriving the key from the launch/server views could mint a
     * DIFFERENT id form for the same session and clear/inject the wrong snapshot.
     *
     * @param threadId stable thread id from a snapshot response
     * @return the owning applicationId, or {@code null} if unknown/stale
     */
    public String getThreadApplicationId(long threadId)
    {
        return threadAppId.get(threadId);
    }

    public IStackFrame getFrame(long frameRef)
    {
        return framesById.get(frameRef);
    }

    /** Returns the most recent suspend snapshot for the given appId, or {@code null}. */
    public SuspendSnapshot getSnapshot(String applicationId)
    {
        return applicationId != null ? snapshots.get(applicationId) : null;
    }

    /**
     * Walks the launch configuration of the given thread/target/launch and pulls
     * a stable applicationId: the real {@code ATTR_APPLICATION_ID} for runtime-client
     * launches, or the synthetic {@code attach:<configName>} id for attach launches.
     * Returns {@code null} if it can't be determined (orphan launch, unknown config type).
     */
    public static String findApplicationIdFor(IThread thread)
    {
        if (thread == null)
        {
            return null;
        }
        try
        {
            return findApplicationIdFor(thread.getDebugTarget());
        }
        catch (Exception ex)
        {
            return null;
        }
    }

    public static String findApplicationIdFor(IDebugTarget target)
    {
        if (target == null)
        {
            return null;
        }
        return findApplicationIdFor(target.getLaunch());
    }

    public static String findApplicationIdFor(ILaunch launch)
    {
        return LaunchConfigUtils.getApplicationIdFor(launch);
    }

    /**
     * Searches for an active (non-terminated) {@link IDebugTarget} whose launch
     * resolves to the given applicationId (real or synthetic).
     */
    public static IDebugTarget findActiveTarget(String applicationId)
    {
        if (applicationId == null)
        {
            return null;
        }
        DebugPlugin debugPlugin = DebugPlugin.getDefault();
        if (debugPlugin == null)
        {
            return null;
        }
        ILaunchManager mgr = debugPlugin.getLaunchManager();
        for (boolean byDelegate : new boolean[] { false, true })
        {
            for (ILaunch launch : mgr.getLaunches()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            {
                if (launch.isTerminated() || !matches(launch, applicationId, byDelegate))
                {
                    continue;
                }
                IDebugTarget target = firstLiveTarget(launch);
                if (target != null)
                {
                    return target;
                }
            }
        }
        return null;
    }

    /** The launch's first debug target that is not terminated, or {@code null}. */
    private static IDebugTarget firstLiveTarget(ILaunch launch)
    {
        for (IDebugTarget target : launch.getDebugTargets())
        {
            if (target != null && !target.isTerminated())
            {
                return target;
            }
        }
        return null;
    }

    /**
     * Exact pass: the launch's own id. Delegate pass: a config without a persisted
     * {@code ATTR_APPLICATION_ID} (EDT clears it when its infobase is deleted or re-added)
     * runs the project's default application, so the real id get_applications returns
     * still names that session. The id is read from the launch's live debug targets, which
     * keep the application they started against even if the project default changes later.
     */
    private static boolean matches(ILaunch launch, String applicationId, boolean byDelegate)
    {
        String own = findApplicationIdFor(launch);
        if (!byDelegate)
        {
            return applicationId.equals(own);
        }
        return matchesDelegate(applicationId, own, () -> liveApplicationIds(launch));
    }

    /** Applications the launch's live debug targets were started against. */
    private static List<String> liveApplicationIds(ILaunch launch)
    {
        List<String> ids = new ArrayList<>();
        for (IDebugTarget target : launch.getDebugTargets())
        {
            String id = target == null || target.isTerminated() ? null : DebugServerTargetSupport.applicationIdOf(target);
            if (id != null)
            {
                ids.add(id);
            }
        }
        return ids;
    }

    /** Pure delegate-pass rule; live application ids are read only for an unbound EDT launch. */
    static boolean matchesDelegate(String requested, String ownId,
        java.util.function.Supplier<? extends java.util.Collection<String>> liveIds)
    {
        if (requested == null || ownId == null || LaunchConfigUtils.isSyntheticApplicationId(requested)
            || !ownId.startsWith(LaunchConfigUtils.LAUNCH_APP_ID_PREFIX))
        {
            return false;
        }
        return liveIds.get().contains(requested);
    }

    /**
     * Returns a per-application snapshot of the registry contents — used by tools
     * for diagnostic responses.
     */
    public Map<String, Object> snapshotInfo()
    {
        Map<String, Object> info = new HashMap<>();
        info.put("activeApplications", snapshots.size()); //$NON-NLS-1$
        info.put("liveThreads", threadsById.size()); //$NON-NLS-1$
        info.put("liveFrames", framesById.size()); //$NON-NLS-1$
        return info;
    }

    /**
     * Returns all applicationIds (real or synthetic) that currently have an active,
     * non-terminated <b>debug-mode</b> launch in the Eclipse launch manager.
     * <p>
     * RUN-mode launches are deliberately excluded: they never produce a debug target
     * or suspend events, so auto-resolving a debug operation onto a RUN launch could
     * never succeed - it would resolve to a session that can never break. (audit A13)
     */
    public static List<String> listActiveApplicationIds()
    {
        List<String> ids = new ArrayList<>();
        DebugPlugin debugPlugin = DebugPlugin.getDefault();
        if (debugPlugin == null)
        {
            return ids;
        }
        ILaunchManager mgr = debugPlugin.getLaunchManager();
        for (ILaunch launch : mgr.getLaunches())
        {
            if (!isActiveDebugLaunch(launch))
            {
                continue;
            }
            String appId = findApplicationIdFor(launch);
            if (appId != null && !ids.contains(appId))
            {
                ids.add(appId);
            }
        }
        return ids;
    }

    /**
     * @param launch the launch to test
     * @return {@code true} when the launch is non-terminated and was started in
     *         {@link ILaunchManager#DEBUG_MODE} (not run mode). Package-visible and
     *         static for headless unit testing.
     */
    static boolean isActiveDebugLaunch(ILaunch launch)
    {
        return launch != null
            && !launch.isTerminated()
            && ILaunchManager.DEBUG_MODE.equals(launch.getLaunchMode());
    }

    /**
     * Returns the first active (non-terminated) {@link ILaunch} whose launch resolves
     * to the given applicationId, <b>regardless of mode</b> (run or debug).
     * <p>
     * Unlike {@link #findActiveTarget}, this does not require a debug target, so it
     * also detects a RUN-mode session (which carries no debug target). Used by
     * launch to avoid starting a second client over an already-running one.
     * (audit A12)
     *
     * @param applicationId the application id (real or synthetic)
     * @return the active launch, or {@code null} if none matches
     */
    public static ILaunch findActiveLaunch(String applicationId)
    {
        if (applicationId == null)
        {
            return null;
        }
        DebugPlugin debugPlugin = DebugPlugin.getDefault();
        if (debugPlugin == null)
        {
            return null;
        }
        ILaunchManager mgr = debugPlugin.getLaunchManager();
        for (boolean byDelegate : new boolean[] { false, true })
        {
            for (ILaunch launch : mgr.getLaunches())
            {
                if (!launch.isTerminated() && matches(launch, applicationId, byDelegate))
                {
                    return launch;
                }
            }
        }
        return null;
    }

    /**
     * Returns a TERMINATED launch still registered in the launch manager whose launch
     * resolves to the given applicationId, or {@code null}. Lets a debug tool report
     * "that session ended" instead of "no such session" when the evidence is still there.
     *
     * @param applicationId the application id (real or synthetic)
     * @return a terminated launch for that id, or {@code null}
     */
    public static ILaunch findTerminatedLaunch(String applicationId)
    {
        if (applicationId == null)
        {
            return null;
        }
        DebugPlugin debugPlugin = DebugPlugin.getDefault();
        if (debugPlugin == null)
        {
            return null;
        }
        for (ILaunch launch : debugPlugin.getLaunchManager().getLaunches())
        {
            if (launch.isTerminated() && applicationId.equals(findApplicationIdFor(launch)))
            {
                return launch;
            }
        }
        return null;
    }

    /**
     * Convenience: returns the applicationId of the single active, non-terminated
     * debug launch, or {@code null} if there is none or more than one.
     */
    public static String findLoneActiveApplicationId()
    {
        List<String> ids = listActiveApplicationIds();
        return ids.size() == 1 ? ids.get(0) : null;
    }

    /** For tests only — drops all cached state. */
    public synchronized void clear()
    {
        snapshots.clear();
        endedIds.clear();
        threadsById.clear();
        framesById.clear();
        threadAppId.clear();
        frameAppId.clear();
        notifyAll();
    }
}
