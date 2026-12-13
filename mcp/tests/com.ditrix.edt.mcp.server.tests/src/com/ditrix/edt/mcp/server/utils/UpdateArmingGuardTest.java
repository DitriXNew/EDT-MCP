/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.LaunchApplicationUpdate.UpdateArmingGuard;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.Recovery;
import com.e1c.g5.dt.applications.ApplicationUpdateState;

/**
 * The pre-launch database update arms the dialog auto-confirmer for the platform update call only (#1086):
 * the server pre-flight, a recovery stop and the check before a retry run with nothing armed.
 */
public class UpdateArmingGuardTest
{
    private static final String STALE =
        "Can only start server that is stopped but current server state is STARTED"; //$NON-NLS-1$

    private final List<String> events = new ArrayList<>();

    private UpdateArmingGuard guard(BooleanSupplier arm)
    {
        return new UpdateArmingGuard(() -> {
            events.add("arm"); //$NON-NLS-1$
            return arm.getAsBoolean();
        }, () -> events.add("disarm")); //$NON-NLS-1$
    }

    @Test
    public void testPreflightArmsNothing()
    {
        UpdateArmingGuard guard = guard(() -> true);
        assertNull(guard.preflightRefusalOrNull());
        guard.suspend();
        assertTrue("the pre-flight must not arm", events.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testSingleAttemptIsArmedOnlyAroundTheUpdate()
    {
        UpdateArmingGuard guard = guard(() -> true);
        guard.preflightRefusalOrNull();
        events.add("preflight"); //$NON-NLS-1$
        ApplicationUpdateState state = StandaloneServerStateRecovery.attemptUpdates(() -> {
            events.add("update"); //$NON-NLS-1$
            return ApplicationUpdateState.UPDATED;
        }, guard, refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
        guard.suspend();
        assertSame(ApplicationUpdateState.UPDATED, state);
        assertEquals(Arrays.asList("preflight", "arm", "update", "disarm"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testRecoveryStopRunsDisarmedAndTheRetryArmsAgain()
    {
        UpdateArmingGuard guard = guard(() -> true);
        int[] updates = new int[1];
        ApplicationUpdateState state = StandaloneServerStateRecovery.attemptUpdates(() -> {
            events.add("update"); //$NON-NLS-1$
            if (++updates[0] == 1)
            {
                throw new IllegalStateException(STALE);
            }
            return ApplicationUpdateState.UPDATED;
        }, guard, refusal -> {
            events.add("recovery-stop"); //$NON-NLS-1$
            return Recovery.stopped();
        }, "app"); //$NON-NLS-1$
        guard.suspend();
        assertSame(ApplicationUpdateState.UPDATED, state);
        assertEquals(Arrays.asList("arm", "update", "disarm", "recovery-stop", "arm", "update", "disarm"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            events);
    }

    @Test
    public void testUpdateThatThrowsIsDisarmedBeforeTheExceptionLeaves()
    {
        UpdateArmingGuard guard = guard(() -> true);
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> {
                events.add("update"); //$NON-NLS-1$
                throw new IllegalArgumentException("boom"); //$NON-NLS-1$
            }, guard, refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
            fail("the failure must propagate"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertEquals("boom", e.getMessage()); //$NON-NLS-1$
        }
        guard.suspend();
        assertEquals(Arrays.asList("arm", "update", "disarm"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testNothingArmedMeansNothingDisarmed()
    {
        UpdateArmingGuard guard = guard(() -> false);
        StandaloneServerStateRecovery.attemptUpdates(() -> ApplicationUpdateState.UPDATED, guard,
            refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
        guard.suspend();
        assertEquals(Arrays.asList("arm"), events); //$NON-NLS-1$
    }

    @Test
    public void testArmThatThrowsLeavesNothingToDisarm()
    {
        UpdateArmingGuard guard = guard(() -> {
            throw new IllegalStateException("no display"); //$NON-NLS-1$
        });
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> {
                events.add("update"); //$NON-NLS-1$
                return ApplicationUpdateState.UPDATED;
            }, guard, refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
            fail("a failed arm must stop the attempt"); //$NON-NLS-1$
        }
        catch (StandaloneServerStateRecovery.AttemptRefusedException e)
        {
            assertTrue(e.getMessage().contains("no display")); //$NON-NLS-1$
        }
        guard.suspend();
        assertEquals(Arrays.asList("arm"), events); //$NON-NLS-1$
    }

    @Test
    public void testSuspendPaysTheArmExactlyOnce()
    {
        UpdateArmingGuard guard = guard(() -> true);
        guard.refusalOrNull();
        guard.suspend();
        guard.suspend();
        guard.attemptFinished();
        assertEquals(Arrays.asList("arm", "disarm"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testSecondCheckWithoutFinishGivesBackTheFirstArm()
    {
        UpdateArmingGuard guard = guard(() -> true);
        guard.refusalOrNull();
        guard.refusalOrNull();
        guard.suspend();
        assertEquals(Arrays.asList("arm", "disarm", "arm", "disarm"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }
}
