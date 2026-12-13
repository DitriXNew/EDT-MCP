/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.debug.core.ILaunch;

/** Live launches protected from termination by another preparation. */
public final class OwnedLaunches
{
    private OwnedLaunches() { }

    /**
     * Set of {@link ILaunch} instances that any MCP tool currently owns via
     * the auto-chain. The auto-chain will refuse to terminate any launch in
     * this set — instead it returns an error suggesting the caller wait or
     * call {@code terminate_launch} explicitly. Both modes of {@code run_yaxunit_tests}
     * register their spawned launches here so concurrent calls against the same IB protect each other.
     *
     * <p>Identity-equals is intentional: Eclipse {@code Launch} (the default
     * {@link ILaunch} implementation) inherits {@code Object.equals}, and we
     * register exactly the instance returned by {@code workingCopy.launch()}.
     * Terminated entries are pruned lazily inside {@link LaunchPreparation#prepareForFreshLaunch}.
     */
    private static final Set<ILaunch> OWNED_LAUNCHES = ConcurrentHashMap.newKeySet();

    /**
     * Registers a launch as owned by the auto-chain. After this call,
     * {@link LaunchPreparation#prepareForFreshLaunch} will refuse to terminate it — pass the
     * launch through {@code terminate_launch} explicitly to stop it.
     *
     * <p>Callers must invoke this with the exact {@link ILaunch} reference
     * returned by {@code workingCopy.launch()} so identity-equals lookups
     * inside the auto-chain work.
     */
    public static void registerOwnedLaunch(ILaunch launch)
    {
        if (launch != null)
        {
            OWNED_LAUNCHES.add(launch);
        }
    }

    /**
     * Removes a launch from the owned registry. Optional — terminated launches
     * are pruned automatically on the next {@link LaunchPreparation#prepareForFreshLaunch} call.
     */
    public static void unregisterOwnedLaunch(ILaunch launch)
    {
        if (launch != null)
        {
            OWNED_LAUNCHES.remove(launch);
        }
    }

    /**
     * @return {@code true} when {@code launch} is currently registered as owned by
     *     an MCP tool (identity-equals lookup — see {@link #registerOwnedLaunch});
     *     {@code false} for {@code null}
     */
    static boolean isOwnedLaunch(ILaunch launch)
    {
        return launch != null && OWNED_LAUNCHES.contains(launch);
    }

    static void clearTerminatedLaunches()
    {
        OWNED_LAUNCHES.removeIf(ILaunch::isTerminated);
    }
}
