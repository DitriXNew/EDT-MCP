// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.eclipse.core.runtime.jobs.Job;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Context;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Ref;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingWriter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class SetExtensionObjectMappingToolTest
{
    private static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111"); //$NON-NLS-1$

    private static class Fake implements SetExtensionObjectMappingTool.Platform
    {
        List<String> events = new ArrayList<>();
        List<Ref> refs = List.of(new Ref("Language.A", "Configuration", //$NON-NLS-1$ //$NON-NLS-2$
            "Checked", ID, true, true)); //$NON-NLS-1$
        Context context = new Context("E", ID, "B", "B", ID, true, true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String operation = "disable"; //$NON-NLS-1$
        String failAt;
        boolean unreadable;
        boolean drift;
        boolean closed;
        int writes;
        boolean busyAfterWrite;
        BuildUtils.DerivedDataState verificationReadiness = BuildUtils.DerivedDataState.COMPUTED;

        private void event(String event)
        {
            events.add(event);
            if (event.equals(failAt))
            {
                throw new AssertionError("Injected " + event + " failure"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        @Override
        public AdoptedMappingPlan plan()
        {
            event("plan"); //$NON-NLS-1$
            if (busyAfterWrite && writes > 0)
            {
                throw new IllegalStateException("Project 'E' is building; retry later."); //$NON-NLS-1$
            }
            return current();
        }

        AdoptedMappingPlan current()
        {
            return AdoptedMappingPlan.build(operation, context, refs, Map.of("Language.A", ID)); //$NON-NLS-1$
        }

        @Override
        public void apply(AdoptedMappingPlan plan)
        {
            event("write"); //$NON-NLS-1$
            if ("framework".equals(failAt)) //$NON-NLS-1$
            {
                throw new AdoptedMappingWriter
                    .UncertainWriteException(new AssertionError("commit callback failed")); //$NON-NLS-1$
            }
            AdoptedMappingWriter.apply(new AdoptedMappingWriter.Environment()
            {
                @Override
                public void write(Runnable work)
                {
                    List<Ref> before = refs;
                    try
                    {
                        work.run();
                    }
                    catch (RuntimeException | Error failure)
                    {
                        refs = before;
                        throw failure;
                    }
                }

                @Override
                public AdoptedMappingPlan replan()
                {
                    if (drift)
                    {
                        refs = List.of(new Ref("Language.A", "Configuration", //$NON-NLS-1$ //$NON-NLS-2$
                            "None", ID, true, true)); //$NON-NLS-1$
                    }
                    return current();
                }

                @Override
                public void apply(AdoptedMappingPlan.Row row)
                {
                    writes++;
                    refs = List.of(new Ref(row.ref().fqn(), row.ref().owner(), row.to(), row.baseUuid(),
                        row.ref().stateAvailable(), row.ref().checkedOffered()));
                }
            }, plan);
        }

        @Override
        public void export(AdoptedMappingPlan plan)
        {
            event("export"); //$NON-NLS-1$
        }

        @Override
        public BuildUtils.DerivedDataState awaitVerification(long timeoutMs)
        {
            assertTrue(timeoutMs > 0 && timeoutMs <= 5000L);
            event("derived"); //$NON-NLS-1$
            return verificationReadiness;
        }

        @Override
        public void verify(AdoptedMappingPlan plan)
        {
            event("readback"); //$NON-NLS-1$
            AdoptedMappingWriter.verify(plan, () -> unreadable ? null : current());
        }

        @Override
        public void report()
        {
            event("report"); //$NON-NLS-1$
        }

        @Override
        public void close()
        {
            closed = true;
        }
    }

    private static class Tool extends SetExtensionObjectMappingTool
    {
        final Fake fake;

        Tool(Fake fake)
        {
            this.fake = fake;
        }

        @Override
        protected Platform platform(Request request)
        {
            fake.operation = request.operation();
            return fake;
        }

        JsonObject stopped(Map<String, String> params, BoundedJob.Outcome outcome,
            BoundedJob.CallEvidence evidence)
        {
            return json(boundedOutcomeError(params, 100L, outcome, new WriteScope(), evidence));
        }

        JsonObject call(Map<String, String> params)
        {
            Invocation invocation = invocation();
            try
            {
                String result = invocation.execute(params, new BoundedJob.CallEvidence());
                return json(invocation.afterExport(params, result));
            }
            catch (Exception failure)
            {
                throw new AssertionError(failure);
            }
        }
    }

    private static JsonObject json(String value)
    {
        return JsonParser.parseString(value).getAsJsonObject();
    }

    private static Map<String, String> preview()
    {
        return new HashMap<>(Map.of("projectName", "E", "operation", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "disable")); //$NON-NLS-1$
    }

    private static Map<String, String> confirm(Fake fake)
    {
        Map<String, String> params = preview();
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", fake.current().contentHash()); //$NON-NLS-1$
        return params;
    }

    private static void refusal(JsonObject result, Fake fake, String value)
    {
        assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.toString(), result.get("error").getAsString().contains(value)); //$NON-NLS-1$
        assertTrue(result.toString(),
            result.get("error").getAsString().endsWith("Nothing was changed.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.has("mutationCommitted")); //$NON-NLS-1$
        assertEquals(0, fake.writes);
    }

    @Test
    public void contractSchemaRequiredAndOutputKeys()
    {
        var tool = new Tool(new Fake());
        assertEquals("set_extension_object_mapping", tool.getName()); //$NON-NLS-1$
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().endsWith("get_tool_guide('set_extension_object_mapping').")); //$NON-NLS-1$
        assertTrue(tool.getDescription().length() <= 430);
        JsonObject schema = json(tool.getInputSchema());
        assertEquals(2, schema.getAsJsonArray("required").size()); //$NON-NLS-1$
        assertTrue(schema.getAsJsonArray("required").toString().contains("projectName")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(schema.getAsJsonArray("required").toString().contains("operation")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("[\"disable\",\"relink\"]", //$NON-NLS-1$
            schema.getAsJsonObject("properties").getAsJsonObject("operation") //$NON-NLS-1$ //$NON-NLS-2$
                .get("enum").toString()); //$NON-NLS-1$
        for (String key : List.of("action", "confirmationRequired", //$NON-NLS-1$ //$NON-NLS-2$
            "baseProject", "baseAvailable", "totals", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "rows", "contentHash", "written", "exported", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "offset", "limit", "total", "hasMore")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertTrue(key, json(tool.getOutputSchema()).getAsJsonObject("properties").has(key)); //$NON-NLS-1$
        }
    }

    @Test
    public void f1MissingArgumentsNeverOpensPlatform()
    {
        Fake fake = new Fake();
        Tool tool = new Tool(fake);
        refusal(tool.call(Map.of()), fake, "projectName"); //$NON-NLS-1$
        refusal(tool.call(Map.of("projectName", "E")), fake, "operation"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(fake.events.isEmpty());
    }

    @Test
    public void f4InvalidOperationAndClearAreRejected()
    {
        for (String value : List.of("unknown", "clear")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Fake fake = new Fake();
            refusal(new Tool(fake).call(Map.of("projectName", "E", //$NON-NLS-1$ //$NON-NLS-2$
                "operation", value)), fake, value); //$NON-NLS-1$
            assertTrue(fake.events.isEmpty());
        }
    }

    @Test
    public void f5MalformedSelectorsNeverWidenScope()
    {
        for (String value : List.of("[]", "[null]", "[42]", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "[\" \" ]", "Catalog.A", "[")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Fake fake = new Fake();
            var params = preview();
            params.put("objectFqns", value); //$NON-NLS-1$
            JsonObject result = new Tool(fake).call(params);
            assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals(0, fake.writes);
            assertTrue(fake.events.isEmpty());
        }
    }

    @Test
    public void f10MissingHashNeverReadsOrWrites()
    {
        Fake fake = new Fake();
        var params = preview();
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        refusal(new Tool(fake).call(params), fake, "expectedHash"); //$NON-NLS-1$
        assertTrue(fake.events.isEmpty());
    }

    @Test
    public void f11ForeignHashAndInTransactionDriftNeverWrite()
    {
        Fake fake = new Fake();
        var params = confirm(fake);
        params.put("expectedHash", "foreign"); //$NON-NLS-1$ //$NON-NLS-2$
        refusal(new Tool(fake).call(params), fake, "plan changed"); //$NON-NLS-1$
        fake.drift = true;
        refusal(new Tool(fake).call(confirm(fake)), fake, "plan changed"); //$NON-NLS-1$
    }

    @Test
    public void previewHasNoWritesOrExportsAndStableHashAcrossPages()
    {
        Fake fake = new Fake();
        Tool tool = new Tool(fake);
        var params = preview();
        params.put("limit", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject first = tool.call(params);
        assertTrue(first.get("confirmationRequired").getAsBoolean()); //$NON-NLS-1$
        assertEquals("preview", first.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("offset", "2147483647"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject last = tool.call(params);
        assertEquals(first.get("contentHash"), last.get("contentHash")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(last.getAsJsonArray("rows").isEmpty()); //$NON-NLS-1$
        assertFalse(last.get("hasMore").getAsBoolean()); //$NON-NLS-1$
        assertEquals(List.of("plan", "report", "plan", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "report"), fake.events); //$NON-NLS-1$
        assertEquals(0, fake.writes);
        assertTrue(fake.closed);
    }

    @Test
    public void successOrdersWriteExportAndReadbackThenNoOpNeedsNoWrite()
    {
        Fake fake = new Fake();
        Tool tool = new Tool(fake);
        JsonObject changed = tool.call(confirm(fake));
        assertTrue(changed.toString(), changed.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("changed", changed.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("plan", "write", "export", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "report", "derived", "readback"), fake.events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(1, fake.writes);
        fake.events.clear();
        assertEquals("unchanged", tool.call(confirm(fake)).get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("plan", "report"), fake.events); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, fake.writes);
    }

    @Test
    public void committedFailuresIncludeErrorAndUnreadableReadback()
    {
        for (String event : List.of("export", "readback")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Fake fake = new Fake();
            fake.failAt = event;
            JsonObject result = new Tool(fake).call(confirm(fake));
            assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
            assertTrue(result.toString(), result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
            assertEquals(1, fake.writes);
            assertTrue(fake.closed);
        }
        Fake unreadable = new Fake();
        unreadable.unreadable = true;
        JsonObject result = new Tool(unreadable).call(confirm(unreadable));
        assertTrue(result.toString(), result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void reportFailureCannotReplaceVerifiedSuccess()
    {
        Fake fake = new Fake();
        fake.failAt = "report"; //$NON-NLS-1$
        assertTrue(new Tool(fake).call(confirm(fake)).get("success").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void baseUnavailableAllowsDisableButRefusesRelink()
    {
        Fake fake = new Fake();
        fake.context = new Context("E", ID, "B", "B", null, false, true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(new Tool(fake).call(preview()).get("success").getAsBoolean()); //$NON-NLS-1$
        var params = preview();
        params.put("operation", "relink"); //$NON-NLS-1$ //$NON-NLS-2$
        refusal(new Tool(fake).call(params), fake, "Base 'B'"); //$NON-NLS-1$
    }

    @Test
    public void boundsRejectFractionalNegativeAndOversizedValues()
    {
        for (String value : List.of("-1", "1.5", "2147483648")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Fake fake = new Fake();
            var params = preview();
            params.put("offset", value); //$NON-NLS-1$
            refusal(new Tool(fake).call(params), fake, value);
        }
        for (String value : List.of("0", "501", "1.5")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Fake fake = new Fake();
            var params = preview();
            params.put("limit", value); //$NON-NLS-1$
            refusal(new Tool(fake).call(params), fake, value);
        }
    }

    @Test
    public void uiTimeoutIsUncertainOnlyForConfirmedStartedWork()
    {
        Tool tool = new Tool(new Fake());
        assertEquals(60_000L, tool.uiThreadBoundMs(preview()));
        assertFalse(tool.uiThreadBoundOutcomeMayHaveMutated(preview(), BoundedJob.Outcome.TIMED_OUT));
        var params = confirm(tool.fake);
        assertTrue(tool.uiThreadBoundOutcomeMayHaveMutated(params, BoundedJob.Outcome.TIMED_OUT));
        assertFalse(tool.uiThreadBoundOutcomeMayHaveMutated(params, BoundedJob.Outcome.TIMED_OUT_BEFORE_START));
    }

    @Test
    public void missingExportObservationIsCommittedError()
    {
        Tool tool = new Tool(new Fake());
        String response = tool.call(confirm(tool.fake)).toString();
        JsonObject failed = json(tool.refreshAfterExportAwait(preview(), response, false));
        assertTrue(failed.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        JsonObject completed = json(tool.refreshAfterExportAwait(preview(), response, true));
        assertEquals("completed", completed.get("exported").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }
    @Test
    public void f12OversizedPlanRefusesWithoutWriting()
    {
        Fake fake = new Fake();
        List<Ref> many = new ArrayList<>();
        for (int i = 0; i <= AdoptedMappingPlan.CHANGE_LIMIT; i++)
        {
            many.add(new Ref("Language.L" + i, "Configuration", "Checked", ID, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                true, true));
        }
        fake.refs = many;
        refusal(new Tool(fake).call(preview()), fake, "5001"); //$NON-NLS-1$
    }

    @Test
    public void foreignHashAlsoRefusesAnUnchangedPlan()
    {
        Fake fake = new Fake();
        fake.refs = List.of(new Ref("Language.A", "Configuration", "None", ID, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            true, true));
        var params = confirm(fake);
        params.put("expectedHash", "foreign"); //$NON-NLS-1$ //$NON-NLS-2$
        refusal(new Tool(fake).call(params), fake, "plan changed"); //$NON-NLS-1$
    }

    @Test
    public void disableWithoutOfferedCheckedPreviewsWritesAndBecomesUnchanged()
    {
        Fake fake = new Fake();
        fake.refs = List.of(new Ref("Language.A", "Configuration", //$NON-NLS-1$ //$NON-NLS-2$
            "Checked", ID, true, false)); //$NON-NLS-1$
        Tool tool = new Tool(fake);
        JsonObject preview = tool.call(preview());
        assertEquals("preview", preview.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, preview.getAsJsonObject("totals").get("change").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, fake.writes);
        assertEquals("changed", tool.call(confirm(fake)).get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, fake.writes);
        assertEquals("unchanged", tool.call(confirm(fake)).get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, fake.writes);
        assertFalse(fake.refs.get(0).checkedOffered());
    }

    @Test
    public void relinkWithoutOfferedCheckedSkipsEvenAnExistingMatchingMapping()
    {
        Fake fake = new Fake();
        fake.operation = AdoptedMappingPlan.RELINK;
        fake.refs = List.of(new Ref("Language.A", "Configuration", //$NON-NLS-1$ //$NON-NLS-2$
            "Checked", ID, true, false)); //$NON-NLS-1$
        var params = confirm(fake);
        params.put("operation", AdoptedMappingPlan.RELINK); //$NON-NLS-1$
        JsonObject result = new Tool(fake).call(params);
        assertEquals("unchanged", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, result.getAsJsonObject("skipped").get("stateNotOffered") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsInt());
        assertEquals(0, fake.writes);
        assertFalse(fake.events.contains("export")); //$NON-NLS-1$
    }

    @Test
    public void preWriteErrorNeverBecomesCommittedAndResourcesAreClosed()
    {
        Fake fake = new Fake();
        fake.failAt = "plan"; //$NON-NLS-1$
        refusal(new Tool(fake).call(preview()), fake, "Injected plan failure"); //$NON-NLS-1$
        assertTrue(fake.closed);
    }

    @Test
    public void inheritedReadinessAndNoStartTimeoutRefusalsKeepNoMutationSuffix()
    {
        Tool tool = new Tool(new Fake());
        refusal(json(tool.preMutationRefusal("Project 'E' is building; retry later.")), tool.fake, //$NON-NLS-1$
            "E"); //$NON-NLS-1$
        JsonObject timeout = json(tool.uiThreadBoundError(preview(), 60_000L, BoundedJob.Outcome.TIMED_OUT));
        refusal(timeout, tool.fake, "did not finish"); //$NON-NLS-1$
        JsonObject unknown = json(tool.uiThreadBoundError(confirm(tool.fake), 60_000L, BoundedJob.Outcome.TIMED_OUT));
        assertFalse(unknown.get("error").getAsString().endsWith("Nothing was changed.")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void errorAfterTaskBodyIsUnknownRatherThanAClaimedRollback()
    {
        Fake fake = new Fake();
        fake.failAt = "framework"; //$NON-NLS-1$
        JsonObject result = new Tool(fake).call(confirm(fake));
        assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertFalse(result.has("mutationCommitted")); //$NON-NLS-1$
        assertFalse(result.get("error").getAsString().endsWith("Nothing was changed.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(fake.closed);
    }

    @Test
    public void suspendedConfirmationCannotMutateAfterMutationFreeAnswer() throws Exception
    {
        Tool tool = new Tool(new Fake());
        var params = confirm(tool.fake);
        var evidence = new BoundedJob.CallEvidence();
        var manager = Job.getJobManager();
        Job[] held = new Job[1];
        manager.suspend();
        try
        {
            BoundedJob.Result result = BoundedJob.run("test: suspended mapping", 100L, //$NON-NLS-1$
                monitor -> tool.executeOnUiThread(params, evidence), null, job -> {
                    held[0] = job;
                    job.schedule();
                });
            assertEquals(BoundedJob.Outcome.NOT_RUN, result.getOutcome());
            refusal(tool.stopped(params, result.getOutcome(), evidence), tool.fake, "revoked"); //$NON-NLS-1$
        }
        finally
        {
            manager.resume();
        }
        assertTrue(held[0].join(5000L, null));
        assertEquals(0, tool.fake.writes);
        assertTrue(evidence.isRevoked());
    }

    @Test
    public void everyAbandonedWaitRevokesEntryOrReportsUnknownOutcome()
    {
        for (var outcome : List.of(BoundedJob.Outcome.NOT_RUN, BoundedJob.Outcome.TIMED_OUT_BEFORE_START,
            BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED))
        {
            Tool tool = new Tool(new Fake());
            var params = confirm(tool.fake);
            var evidence = new BoundedJob.CallEvidence();
            refusal(tool.stopped(params, outcome, evidence), tool.fake, "revoked"); //$NON-NLS-1$
            refusal(json(tool.executeOnUiThread(params, evidence)), tool.fake, "revoked"); //$NON-NLS-1$
            var entered = new BoundedJob.CallEvidence();
            assertTrue(entered.enter());
            JsonObject unknown = tool.stopped(params, outcome, entered);
            assertTrue(unknown.toString(), unknown.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
            assertFalse(unknown.get("error").getAsString() //$NON-NLS-1$
                .endsWith("Nothing was changed.")); //$NON-NLS-1$
        }
    }

    @Test
    public void revocationDuringPlanningPreventsTheModelCall()
    {
        var evidence = new BoundedJob.CallEvidence();
        Fake fake = new Fake()
        {
            @Override
            public AdoptedMappingPlan plan()
            {
                AdoptedMappingPlan plan = super.plan();
                assertTrue(evidence.revoke());
                return plan;
            }
        };
        Tool tool = new Tool(fake);
        refusal(json(tool.executeOnUiThread(confirm(fake), evidence)), fake, "revoked"); //$NON-NLS-1$
        assertTrue(fake.closed);
    }

    @Test
    public void busyWritePipelineDoesNotApplyWriteReadinessToReadback()
    {
        Fake fake = new Fake();
        fake.busyAfterWrite = true;
        JsonObject result = new Tool(fake).call(confirm(fake));
        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("verified", result.get("verificationState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, fake.writes);
        assertEquals(1, fake.events.stream().filter("plan"::equals).count()); //$NON-NLS-1$
        assertEquals("None", fake.refs.get(0).state()); //$NON-NLS-1$
    }

    @Test
    public void pendingDerivedDataReportsCommittedPendingWithoutClaimingRollbackOrSuccess()
    {
        for (var state : List.of(BuildUtils.DerivedDataState.PENDING, BuildUtils.DerivedDataState.UNOBSERVABLE))
        {
            Fake fake = new Fake();
            fake.busyAfterWrite = true;
            fake.verificationReadiness = state;
            JsonObject result = new Tool(fake).call(confirm(fake));
            assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
            assertTrue(result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
            assertEquals("pending", result.get("verificationState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(result.has("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertFalse(fake.events.contains("readback")); //$NON-NLS-1$
            assertEquals("None", fake.refs.get(0).state()); //$NON-NLS-1$
            assertEquals(1, fake.writes);
            assertTrue(fake.closed);
        }
    }

    @Test
    public void exportFailureIsPreservedAndDoesNotStartVerification()
    {
        Fake fake = new Fake();
        fake.failAt = "export"; //$NON-NLS-1$
        JsonObject result = new Tool(fake).call(confirm(fake));
        assertTrue(result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertFalse(fake.events.contains("derived")); //$NON-NLS-1$
        assertFalse(fake.events.contains("readback")); //$NON-NLS-1$
    }

    @Test
    public void readbackTimeoutKeepsTheCommitAndClosesServicesWhenTheReadEventuallyEnds() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch readClosed = new CountDownLatch(1);
        Fake fake = new Fake()
        {
            @Override
            public void verify(AdoptedMappingPlan plan)
            {
                started.countDown();
                try
                {
                    assertTrue(release.await(5L, TimeUnit.SECONDS));
                    super.verify(plan);
                }
                catch (InterruptedException failure)
                {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
            }

            @Override
            public void close()
            {
                if (started.getCount() == 0)
                {
                    readClosed.countDown();
                }
                super.close();
            }
        };
        Tool tool = new Tool(fake)
        {
            @Override
            protected long verificationBudgetMs()
            {
                return 100L;
            }
        };
        try
        {
            JsonObject result = tool.call(confirm(fake));
            assertTrue(started.await(5L, TimeUnit.SECONDS));
            assertTrue(result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
            assertEquals("pending", result.get("verificationState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(1, fake.writes);
            assertEquals(1, readClosed.getCount());
        }
        finally
        {
            release.countDown();
            assertTrue(readClosed.await(5L, TimeUnit.SECONDS));
        }
        assertEquals(1, fake.writes);
    }

}
