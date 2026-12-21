// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.Status;
import org.junit.After;
import org.junit.Test;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State;
import com.ditrix.edt.mcp.server.utils.InfobaseTarget;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** create_infobase's job: where it commits, and that no credential reaches its record (#1080). */
public class CreateInfobaseJobTest
{
    private static final Map<String, String> ARGUMENTS = Map.of("projectName", "Project", "infobaseServer", "host", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "infobaseRef", "base", "user", "secret-user", "password", "secret-password"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 1);
    private final State state = newState();
    private final IInfobaseManager infobases = mock(IInfobaseManager.class);
    private final IInfobaseAssociationManager associations = mock(IInfobaseAssociationManager.class);

    private static State newState()
    {
        try
        {
            return new State();
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }
    }

    @After
    public void closeRegistry()
    {
        jobs.close();
    }

    private JsonObject register(BooleanSupplier commit)
    {
        when(infobases.getLoadStatus()).thenReturn(Status.OK_STATUS);
        var setup = new InfobaseSetup()
        {
            @Override
            InfobaseBindings captureBindings(IApplicationManager manager)
            {
                return state.snapshot();
            }
        };
        var context = BranchContexts.toContext("feat/create"); //$NON-NLS-1$
        return JsonParser.parseString(setup.committing(commit).prepareInfobase(
            InfobaseSetupContext.CreateContext.of(state.project, state.manager, infobases, associations), context,
            "project", new InfobaseTarget(null, new ServerInfobaseTarget("host", "base")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new InfobaseCreation.CreationOptions("new", null, false, true, //$NON-NLS-1$
                new InfobaseCreation.Credentials(null, null, null)),
            () -> context)).getAsJsonObject();
    }

    @Test
    public void aCancelThatWinsTheCommitRegistersNothing() throws Exception
    {
        JsonObject answer = register(() -> false);
        assertFalse(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        verify(infobases, never()).add(any(), any());
        verifyZeroInteractions(associations);
    }

    @Test
    public void aDuplicateAddressIsRefusedBeforeTheCommit()
    {
        when(infobases.getAll()).thenReturn(List.of(new ServerInfobaseTarget("host", "base").reference("existing"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject answer = register(() -> {
            fail("a refusal must stay before the point of no return"); //$NON-NLS-1$
            return true;
        });
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("already registered")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theJobsRecordAndPollKeepNoCredential()
    {
        InfobaseJob job = InfobaseCreation.job(ARGUMENTS, jobs, 0, true);
        String pending;
        try (var caller = LocationScrubber.asCaller(ARGUMENTS.values()))
        {
            pending = job.run(steps -> {
                steps.commit("Creating or registering the infobase."); //$NON-NLS-1$
                return ToolResult.error("association refused").toJson(); //$NON-NLS-1$
            });
        }
        String id = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString(); //$NON-NLS-1$
        JobSnapshot failed = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        assertTrue(failed.getCallerValues().contains("base")); //$NON-NLS-1$
        for (String text : List.of(pending, failed.getCallerValues().toString(), BackgroundJobRenderer.render(failed)))
        {
            assertFalse(text, text.contains("secret-")); //$NON-NLS-1$
        }
    }

    @Test
    public void theJobSuppressesTheAccessDialogUntilItEnds()
    {
        int before = InfobaseAuthDialogSuppressor.inFlightCount();
        var during = new java.util.concurrent.atomic.AtomicInteger();
        InfobaseCreation.job(ARGUMENTS, jobs, 30, true).run(steps -> {
            during.set(InfobaseAuthDialogSuppressor.inFlightCount());
            return ToolResult.success().toJson();
        });
        assertEquals(before + 1, during.get());
        assertEquals(before, InfobaseAuthDialogSuppressor.inFlightCount());
    }
}
