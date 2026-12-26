// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.base.MetadataChangeBatchTest.FakeWriter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The batch job: the step loop, stop at the first failure, retry facts, consent, hash and the job answers (#582). */
public class MetadataBatchRunnerTest
{
    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);
    private final FakeWriter create = new FakeWriter("create_metadata");
    private final FakeWriter modify = new FakeWriter("modify_metadata");
    private final FakeWriter delete = new FakeWriter("delete_metadata");
    private final List<String> executed = new ArrayList<>();
    private final Set<String> model = new HashSet<>();
    private final AtomicInteger consents = new AtomicInteger();
    private final AtomicInteger commits = new AtomicInteger();
    private Function<String, String> answers = fqn -> "{\"success\":true,\"action\":\"done\",\"fqn\":\"" + fqn + "\"}";
    private ConsentDecision consent = ConsentDecision.ALLOW;
    private final Map<String, Map<String, String>> paramsByFqn = new java.util.HashMap<>();
    private final Map<String, com.ditrix.edt.mcp.server.utils.BatchConsentGrant> grantByTool = new java.util.HashMap<>();
    private final List<String> grantlessTools = new ArrayList<>();
    private com.ditrix.edt.mcp.server.utils.ConsentPreview lastConsent;
    private String notReady;
    private final List<Boolean> precededByCommit = new ArrayList<>();

    @After
    public void closeJobs()
    {
        jobs.close();
    }

    private MetadataBatchRunner.Env env()
    {
        Function<String, IMcpTool> tools = name -> name.equals("create_metadata") ? create
            : name.equals("modify_metadata") ? modify : delete;
        return new MetadataBatchRunner.Env(tools, name -> true, jobs, (tool, preview) -> {
            consents.incrementAndGet();
            lastConsent = preview;
            return consent;
        }, (tool, params, run) -> {
            String fqn = params.get("fqn");
            if (run.beforeHandOff() != null && !"false".equals(params.get("confirm")) && !run.beforeHandOff().getAsBoolean())
            {
                return "{\"success\":false,\"error\":\"cancelled. Nothing ran.\"}";
            }
            executed.add(tool.getName() + " " + fqn + ("false".equals(params.get("confirm")) ? " preview" : ""));
            precededByCommit.add(run.precededByCommit());
            if (!"false".equals(params.get("confirm")))
            {
                paramsByFqn.put(fqn, new java.util.HashMap<>(params));
                if (run.consentGrant() == null)
                {
                    grantlessTools.add(tool.getName());
                }
                else
                {
                    grantByTool.put(tool.getName(), run.consentGrant());
                }
            }
            return answers.apply(fqn);
        }, new MetadataBatchRunner.ModelReader()
        {
            @Override
            public <T> T read(String projectName,
                Function<com.ditrix.edt.mcp.server.utils.MetadataBatchVirtualState.ModelLookup, T> work)
            {
                return work.apply((fqn, yo) -> model.contains(fqn) ? Boolean.TRUE
                    : fqn.contains(".Form.G.") ? null : Boolean.FALSE); // a form member the model cannot judge
            }
        }, (tool, params, waitMs, cancelled) -> notReady);
    }

    private JsonObject run(String operations, String... extra)
    {
        Map<String, String> params = new java.util.LinkedHashMap<>();
        params.put("projectName", "P");
        params.put("operations", operations);
        params.put("waitSeconds", "10");
        params.put("waitForReadySeconds", "0");
        for (int i = 0; i < extra.length; i += 2)
        {
            params.put(extra[i], extra[i + 1]);
        }
        // The previous call's job is DONE a moment before its worker returns the admission slot (the production
        // contract: a project stays held until the job's platform work has ended). These tests have no platform
        // work, so wait for that slot instead of racing it; a holder that never lets go still fails the test.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true)
        {
            JsonObject out = JsonParser.parseString(MetadataBatchRunner.execute(env(), params)).getAsJsonObject();
            if (!out.has("blockingJobId") || System.nanoTime() > deadline)
            {
                return out;
            }
            awaitSlotReleased(out.get("blockingJobId").getAsString(), deadline);
        }
    }

    private void awaitSlotReleased(String jobId, long deadlineNanos)
    {
        BackgroundJobs.JobSnapshot holder = jobs.get(jobId);
        while (holder != null && holder.isSlotHeld() && System.nanoTime() < deadlineNanos)
        {
            Thread.onSpinWait();
            Thread.yield();
            holder = jobs.get(jobId);
        }
    }

    private static final String CHAIN = "[{\"action\":\"create\",\"fqn\":\"Catalog.A\"},"
        + "{\"action\":\"create\",\"fqn\":\"Catalog.A.Attribute.W\"},"
        + "{\"action\":\"modify\",\"fqn\":\"Catalog.A.Attribute.W\"},"
        + "{\"action\":\"create\",\"fqn\":\"Catalog.B\"}]";

    @Test
    public void allStepsAppliedInOrder()
    {
        JsonObject out = run(CHAIN);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals("executed", out.get("action").getAsString());
        assertEquals("[0,1,2,3]", out.get("completedSteps").toString());
        assertEquals(List.of("create_metadata Catalog.A", "create_metadata Catalog.A.Attribute.W",
            "modify_metadata Catalog.A.Attribute.W", "create_metadata Catalog.B"), executed);
        assertEquals("persisted", out.get("persistenceState").getAsString());
    }

    @Test
    public void unknownKindInALaterStepRunsNothing()
    {
        JsonObject out = run("[{\"action\":\"create\",\"fqn\":\"Catalog.A\"},"
            + "{\"action\":\"create\",\"fqn\":\"Catalogue.B\"}]");
        assertFalse(out.get("success").getAsBoolean());
        assertEquals("invalidBatch", out.get("reason").getAsString());
        assertEquals("[]", out.get("completedSteps").toString());
        assertEquals(1, out.getAsJsonObject("failedStep").get("index").getAsInt());
        assertEquals(List.of(), executed);
        assertEquals(0, consents.get());
    }

    @Test
    public void onlyTheFirstStepRunsWithNoCommittedStepBeforeIt()
    {
        answers = fqn -> fqn.endsWith("W") ? "{\"success\":false,\"error\":\"bad property\"}"
            : "{\"success\":true}";
        run(CHAIN);
        assertEquals("a lock refusal of step 1 must not say the batch wrote nothing", List.of(false, true),
            precededByCommit);
    }

    @Test
    public void stopsAtFirstFailedStepAndListsNotExecuted()
    {
        answers = fqn -> fqn.endsWith("W") ? "{\"success\":false,\"error\":\"bad property\"}"
            : "{\"success\":true}";
        JsonObject out = run(CHAIN);
        assertFalse(out.get("success").getAsBoolean());
        assertEquals("[0]", out.get("completedSteps").toString());
        assertEquals(1, out.getAsJsonObject("failedStep").get("index").getAsInt());
        assertEquals("stepFailed", out.getAsJsonObject("failedStep").get("reason").getAsString());
        assertEquals("[2,3]", out.get("notExecutedSteps").toString());
        assertEquals(2, executed.size());
        assertEquals("applied", out.getAsJsonArray("steps").get(0).getAsJsonObject().get("status").getAsString());
        assertEquals("failed", out.getAsJsonArray("steps").get(1).getAsJsonObject().get("status").getAsString());
        assertEquals("notExecuted", out.getAsJsonArray("steps").get(3).getAsJsonObject().get("status").getAsString());
    }

    @Test
    public void remainingOperationsAreTheExactSentSteps()
    {
        answers = fqn -> fqn.endsWith("W") ? "{\"success\":false,\"error\":\"bad\"}" : "{\"success\":true}";
        JsonObject out = run(CHAIN);
        JsonObject retry = out.getAsJsonObject("retry");
        assertTrue(retry.get("safe").getAsBoolean());
        JsonArray remaining = retry.getAsJsonArray("remainingOperations");
        assertEquals(JsonParser.parseString(CHAIN).getAsJsonArray().get(1), remaining.get(0));
        assertEquals(3, remaining.size());
    }

    @Test
    public void outcomeUnknownStepMakesRetryUnsafeAndIsExcluded()
    {
        answers = fqn -> fqn.endsWith("W") ? "{\"success\":false,\"mutationOutcomeUnknown\":true,\"error\":\"?\"}"
            : "{\"success\":true}";
        JsonObject out = run(CHAIN);
        assertEquals("stepOutcomeUnknown", out.get("reason").getAsString());
        assertEquals("[1]", out.get("outcomeUnknownSteps").toString());
        JsonObject retry = out.getAsJsonObject("retry");
        assertFalse(retry.get("safe").getAsBoolean());
        assertEquals("the uncertain step and the applied one are both excluded", 2,
            retry.getAsJsonArray("remainingOperations").size());
        assertEquals("unknown", out.get("persistenceState").getAsString());
        assertTrue(retry.get("instruction").getAsString().contains("get_metadata_details"));
    }

    @Test
    public void persistedFalseStops()
    {
        answers = fqn -> fqn.endsWith("A") ? "{\"success\":true,\"persisted\":false}" : "{\"success\":true}";
        JsonObject out = run(CHAIN);
        assertEquals("persistenceIncomplete", out.get("reason").getAsString());
        assertEquals("appliedNotPersisted", out.getAsJsonArray("steps").get(0).getAsJsonObject().get("status")
            .getAsString());
        assertFalse(out.getAsJsonObject("retry").get("safe").getAsBoolean());
        assertEquals("[0]", "[" + out.getAsJsonObject("failedStep").get("index") + "]");
        assertEquals(1, executed.size());
    }

    @Test
    public void notReadyAtTheStartRunsNothing()
    {
        notReady = "{\"success\":false,\"error\":\"Waited 1 s and the project is still not ready.\"}";
        JsonObject out = run(CHAIN, "waitForReadySeconds", "1");
        assertEquals("notReady", out.get("reason").getAsString());
        assertTrue(executed.isEmpty());
        assertEquals("unchanged", out.get("persistenceState").getAsString());
    }

    @Test
    public void stepRefusedAsNotReadyIsReportedAsNotReadyAndKeepsEarlierSteps()
    {
        answers = fqn -> fqn.endsWith("W")
            ? "{\"success\":false,\"error\":\"Waited 5 s (waitForReadySeconds) and the project is still not ready.\"}"
            : "{\"success\":true}";
        JsonObject out = run(CHAIN);
        assertEquals("notReady", out.get("reason").getAsString());
        assertEquals("[0]", out.get("completedSteps").toString());
    }

    @Test
    public void deleteBatchWithoutConfirmIsAPreviewAndNothingIsWrittenOrConsented()
    {
        model.add("Catalog.Old");
        JsonObject out = run("[{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"},{\"action\":\"create\",\"fqn\":\"Catalog.N\"}]");
        assertEquals("preview", out.get("action").getAsString());
        assertTrue(out.get("contentHash").getAsString().length() == 64);
        assertEquals(List.of("delete_metadata Catalog.Old preview"), executed);
        assertEquals(0, consents.get());
        assertEquals("previewed", out.getAsJsonArray("steps").get(0).getAsJsonObject().get("status").getAsString());
        assertEquals("checked", out.getAsJsonArray("steps").get(1).getAsJsonObject().get("status").getAsString());
    }

    @Test
    public void previewDelegatesDeletePreviewOnlyForPresentTargets()
    {
        JsonObject out = run("[{\"action\":\"create\",\"fqn\":\"Catalog.N\"},{\"action\":\"delete\",\"fqn\":\"Catalog.N\"}]");
        assertEquals("previewUnavailable", out.getAsJsonArray("steps").get(1).getAsJsonObject().get("status")
            .getAsString());
        assertTrue(executed.isEmpty());
    }

    @Test
    public void confirmWithoutOrWrongHashRefused()
    {
        model.add("Catalog.Old");
        String ops = "[{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"}]";
        assertEquals("hashMismatch", run(ops, "confirm", "true").get("reason").getAsString());
        assertEquals("hashMismatch", run(ops, "confirm", "true", "expectedHash", "bad").get("reason").getAsString());
        assertTrue(executed.isEmpty());
        assertEquals(0, consents.get());
    }

    @Test
    public void confirmedDeleteBatchAsksConsentOnceAndRunsWithConfirmTrue()
    {
        model.add("Catalog.Old");
        String ops = "[{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"},{\"action\":\"create\",\"fqn\":\"Catalog.N\"}]";
        String hash = run(ops).get("contentHash").getAsString();
        executed.clear();
        JsonObject out = run(ops, "confirm", "true", "expectedHash", hash);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals(1, consents.get());
        assertEquals("the confirm re-reads the delete preview, then runs the steps",
            List.of("delete_metadata Catalog.Old preview", "delete_metadata Catalog.Old", "create_metadata Catalog.N"),
            executed);
    }

    @Test
    public void rejectedRetypeStopsBeforeCreate()
    {
        deniedRetype(ConsentDecision.REJECT);
    }

    @Test
    public void timedOutRetypeStopsBeforeCreate()
    {
        deniedRetype(ConsentDecision.TIMEOUT);
    }

    private static final String CREATE_RETYPE = """
        [{"action":"create","fqn":"Catalog.M.Attribute.W"},
         {"action":"modify","fqn":"Catalog.M.Attribute.W","properties":[{"name":"Type","value":{"types":[{"kind":"Number","precision":10,"scale":0}]}}]}]
        """;

    private void deniedRetype(ConsentDecision decision)
    {
        model.add("Catalog.M");
        consent = decision;
        JsonObject out = run(CREATE_RETYPE);
        assertEquals(out.toString(), "consentDenied", out.get("reason").getAsString());
        assertEquals(com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.consentDeniedMessage(
            decision, MetadataBatchRunner.NAME) + " " + com.ditrix.edt.mcp.server.protocol.McpConstants.NOTHING_RAN,
            out.get("error").getAsString());
        assertEquals("unchanged", out.get("persistenceState").getAsString());
        assertEquals("[]", out.get("completedSteps").toString());
        assertEquals("[0,1]", out.get("notExecutedSteps").toString());
        assertEquals(1, consents.get());
        assertTrue(executed.isEmpty());
    }

    @Test
    public void createdAttributeAndAnotherRetypeShareOneApproval()
    {
        model.add("Catalog.M");
        model.add("EventSubscription.Change");
        JsonArray ops = JsonParser.parseString(CREATE_RETYPE).getAsJsonArray();
        ops.add(JsonParser.parseString("""
            {"action":"modify","fqn":"EventSubscription.Change","properties":[{"name":"source","value":"Catalog"}]}
            """));
        JsonObject out = run(ops.toString());
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals(1, consents.get());
        assertEquals(List.of("create_metadata"), grantlessTools);
        assertEquals("[0,1,2]", out.get("completedSteps").toString());
        assertTrue(lastConsent.getSubtitle().contains("2 possible retype(s)"));
        assertTrue(lastConsent.getSubtitle().contains("created earlier"));
        assertEquals(List.of("modify Catalog.M.Attribute.W (retype: stored values may be dropped on the next database update) [step 1]",
            "modify EventSubscription.Change (retype: stored values may be dropped on the next database update) [step 2]"),
            lastConsent.getTopNames());
    }

    @Test
    public void ordinaryEditAsksNothingAndGetsNoGrant()
    {
        model.add("Catalog.M");
        JsonObject out = run("""
            [{"action":"modify","fqn":"Catalog.M","properties":[{"name":"comment","value":"Edited"}]}]
            """);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals(0, consents.get());
        assertEquals(List.of("modify_metadata"), grantlessTools);
    }

    @Test
    public void styleTypeAndLayoutTypeAreNotDataRetypes()
    {
        model.add("StyleItem.Brand");
        model.add("Catalog.M.Form.F.Group.Header");
        JsonObject out = run("""
            [{"action":"modify","fqn":"StyleItem.Brand","properties":[{"name":"type","value":"Color"}]},
             {"action":"modify","fqn":"Catalog.M.Form.F.Group.Header","properties":[{"name":"type","value":"Pages"}]}]
            """);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals(0, consents.get());
        assertEquals(List.of("modify_metadata", "modify_metadata"), grantlessTools);
    }

    @Test
    public void commandParameterAndPredefinedValueTypeAreCovered()
    {
        model.add("CommonCommand.Show");
        model.add(com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch.canonicalFqn(
            "ChartOfCharacteristicTypes.Props.Predefined.Color"));
        JsonObject out = run("""
            [{"action":"modify","fqn":"CommonCommand.Show","properties":[{"name":"commandParameterType","value":"Number"}]},
             {"action":"modify","fqn":"ChartOfCharacteristicTypes.Props.Predefined.Color","properties":[{"name":"valueType","value":"String"}]}]
            """);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals(1, consents.get());
        assertTrue(grantlessTools.isEmpty());
        assertTrue(lastConsent.getTopNames().get(0).startsWith("modify CommonCommand.Show (retype"));
        assertTrue(lastConsent.getTopNames().get(1).contains("Color (retype"));
    }

    @Test
    public void lastStepAfterTwentyEditsIsNamedAndAloneGetsAGrant()
    {
        String fqn = "Catalog.M.Form.F.Attribute.A";
        model.add(fqn);
        String edit = """
            {"action":"modify","fqn":"Catalog.M.Form.F.Attribute.A","properties":[{"name":"comment","value":"ok"}]},
            """;
        JsonObject out = run("[" + edit.repeat(20) + """
            {"action":"modify","fqn":"Catalog.M.Form.F.Attribute.A","properties":[{"name":"main","value":false}]}]
            """);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals(1, consents.get());
        assertEquals(20, grantlessTools.size());
        assertEquals(List.of(fqn), grantByTool.get("modify_metadata").targets());
        assertEquals("modify " + fqn + " (main flag: may delete form root ext-info and its event handlers) [step 20]",
            lastConsent.getTopNames().get(20));
    }

    @Test
    public void consentRejectNothingRan()
    {
        model.add("Catalog.Old");
        String ops = "[{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"}]";
        String hash = run(ops).get("contentHash").getAsString();
        executed.clear();
        consent = ConsentDecision.REJECT;
        JsonObject out = run(ops, "confirm", "true", "expectedHash", hash);
        assertEquals("consentDenied", out.get("reason").getAsString());
        assertEquals("only the dry preview ran", List.of("delete_metadata Catalog.Old preview"), executed);
    }

    @Test
    public void virtualErrorsRefuseTheWholeBatchBeforeAnyWrite()
    {
        JsonObject out = run("[{\"action\":\"create\",\"fqn\":\"Catalog.A\"},"
            + "{\"action\":\"modify\",\"fqn\":\"Catalog.Missing\"},{\"action\":\"modify\",\"fqn\":\"Catalog.Gone\"}]");
        assertEquals("invalidBatch", out.get("reason").getAsString());
        assertEquals(2, out.getAsJsonArray("errors").size());
        assertTrue(executed.isEmpty());
    }

    @Test
    public void inlineAndPolledResultsIdentical()
    {
        String ops = "[{\"action\":\"create\",\"fqn\":\"Catalog.A\"}]";
        JsonObject inline = run(ops);
        assertTrue(inline.get("success").getAsBoolean());
        JsonObject pending = run(ops, "waitSeconds", "0");
        if (pending.has("status"))
        {
            assertEquals("running", pending.get("status").getAsString());
            BackgroundJobs.JobSnapshot done = jobs.await(pending.get("jobId").getAsString(), 10_000L);
            assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
            JsonObject polled = JsonParser.parseString(String.valueOf(done.getResult())).getAsJsonObject();
            assertEquals(pending.get("jobId"), polled.get("jobId"));
            inline.remove("jobId");
            polled.remove("jobId");
            assertEquals(inline, polled);
        }
        else
        {
            inline.remove("jobId");
            pending.remove("jobId");
            assertEquals("the job already ended: the answer is the same inline text", inline, pending);
        }
    }

    @Test
    public void invalidRequestStartsNoJob()
    {
        JsonObject out = run("[{\"action\":\"create\",\"fqn\":\"Catalog.A\",\"bogus\":1}]");
        assertEquals("invalidBatch", out.get("reason").getAsString());
        assertTrue(jobs.running().isEmpty());
    }

    @Test
    public void budgetExpiryAfterCommitStopsBetweenSteps()
    {
        BackgroundJobs.ProgressReporter reporter = new BackgroundJobs.ProgressReporter()
        {
            @Override
            public void add(String message)
            {
                // not recorded
            }

            @Override
            public long remainingMillis()
            {
                return commits.get() > 0 ? 0L : Long.MAX_VALUE;
            }

            @Override
            public boolean tryCommit()
            {
                commits.incrementAndGet();
                return true;
            }
        };
        MetadataChangeBatch batch = MetadataChangeBatch.parse("P", CHAIN, name -> create, name -> true);
        assertTrue(batch.errors().toString(), batch.errors().isEmpty());
        answers = fqn -> "{\"success\":true}";
        MetadataBatchRunner.Env env = env();
        // A step whose hand-off asks tryCommit once, then the budget is gone: the next step must not start.
        MetadataBatchRunner.Env stepping = new MetadataBatchRunner.Env(env.tools(), env.enabled(), env.jobs(),
            env.consent(), (tool, params, run) -> {
                run.beforeHandOff().getAsBoolean();
                executed.add(params.get("fqn"));
                return "{\"success\":true}";
            }, env.reader(), env.ready());
        Object result = invoke(stepping, batch, reporter);
        JsonObject out = JsonParser.parseString(String.valueOf(result)).getAsJsonObject();
        assertEquals("stoppedBetweenSteps", out.get("reason").getAsString());
        assertEquals("[0]", out.get("completedSteps").toString());
        assertEquals("[1,2,3]", out.get("notExecutedSteps").toString());
        assertEquals(1, executed.size());
    }

    // ----- review fixes (#582 PR-C) -----

    @Test
    public void stoppedBatchAfterAppliedStepsIsMarkedCommitted()
    {
        answers = fqn -> fqn.endsWith("W") ? "{\"success\":false,\"error\":\"bad property\"}" : "{\"success\":true}";
        JsonObject out = run(CHAIN);
        assertFalse(out.get("success").getAsBoolean());
        assertTrue(out.toString(), out.get("mutationCommitted").getAsBoolean());
        assertFalse(out.has("mutationOutcomeUnknown"));
    }

    @Test
    public void unknownFirstStepIsMarkedUnknownAtTheTop()
    {
        answers = fqn -> "{\"success\":false,\"mutationOutcomeUnknown\":true,\"error\":\"?\"}";
        JsonObject out = run(CHAIN);
        assertEquals("stepOutcomeUnknown", out.get("reason").getAsString());
        assertTrue(out.toString(), out.get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(out.has("mutationCommitted"));
    }

    @Test
    public void failedStepThatReportsACommitMarksTheBatchCommittedNotUnknown()
    {
        answers = fqn -> "{\"success\":false,\"mutationCommitted\":true,\"error\":\"registration unconfirmed\"}";
        JsonObject out = run(CHAIN);
        assertFalse(out.get("success").getAsBoolean());
        assertTrue(out.toString(), out.get("mutationCommitted").getAsBoolean());
        assertFalse(out.toString(), out.has("mutationOutcomeUnknown"));
    }

    @Test
    public void normalizeYoIsReadWithTheDelegatedToolsBooleanAliases()
    {
        String yo = "Catalog.\u0401\u043b\u043a\u0430";
        for (String no : new String[] { "no", "0" })
        {
            JsonObject out = run("[{\"action\":\"create\",\"fqn\":\"" + yo + "\",\"normalizeYo\":\"" + no + "\"},"
                + "{\"action\":\"modify\",\"fqn\":\"" + yo + "\",\"normalizeYo\":false}]");
            assertFalse("alias " + no + ": " + out, "invalidBatch".equals(
                out.has("reason") ? out.get("reason").getAsString() : ""));
        }
    }

    @Test
    public void formMainLossAndRetypeAreBothNamedBeforeTheBatch()
    {
        model.add("Catalog.Old");
        model.add("Catalog.M.Form.F.Attribute.A");
        model.add("Catalog.M");
        String ops = "[{\"action\":\"modify\",\"fqn\":\"Catalog.M.Form.F.Attribute.A\","
            + "\"properties\":[{\"name\":\"main\",\"value\":false},{\"name\":\"valueType\",\"value\":\"Number\"}]},"
            + "{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"}]";
        String hash = run(ops).get("contentHash").getAsString();
        JsonObject out = run(ops, "confirm", "true", "expectedHash", hash);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals(1, consents.get());
        assertEquals(List.of("Catalog.M.Form.F.Attribute.A"), grantByTool.get("modify_metadata").targets());
        assertEquals(List.of("Catalog.Old"), grantByTool.get("delete_metadata").targets());
        String warning = lastConsent.getTopNames().get(0);
        assertTrue(warning, warning.contains("retype: stored values"));
        assertTrue(warning, warning.contains("may delete form root ext-info and its event handlers"));
    }

    @Test
    public void failedFirstStepCarriesNoMutationMarker()
    {
        answers = fqn -> "{\"success\":false,\"error\":\"bad\"}";
        JsonObject out = run(CHAIN);
        assertFalse(out.has("mutationCommitted"));
        assertFalse(out.has("mutationOutcomeUnknown"));
    }

    @Test
    public void appliedNotPersistedStepsHaveTheirOwnListAndAreNamedInTheError()
    {
        answers = fqn -> fqn.endsWith("A") ? "{\"success\":true,\"persisted\":false}" : "{\"success\":true}";
        JsonObject out = run(CHAIN);
        assertEquals("[0]", out.get("appliedNotPersistedSteps").toString());
        assertEquals("[]", out.get("completedSteps").toString());
        assertTrue(out.get("error").getAsString().contains("appliedNotPersistedSteps"));
        assertTrue(out.get("mutationCommitted").getAsBoolean());
    }

    @Test
    public void finalAnswerNamesItsJob()
    {
        JsonObject out = run("[{\"action\":\"create\",\"fqn\":\"Catalog.A\"}]");
        assertTrue(out.toString(), out.has("jobId"));
        assertEquals(out.toString(), String.valueOf(jobs.get(out.get("jobId").getAsString()).getResult()).length() > 0,
            true);
        assertEquals(JsonParser.parseString(String.valueOf(jobs.get(out.get("jobId").getAsString()).getResult())), out);
    }

    @Test
    public void cancelJobAfterTheFirstWriteStopsBeforeTheNextStep() throws Exception
    {
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        answers = fqn -> {
            if (fqn.equals("Catalog.A"))
            {
                started.countDown();
                try
                {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
            return "{\"success\":true}";
        };
        JsonObject pending = run(CHAIN, "waitSeconds", "0");
        String jobId = pending.get("jobId").getAsString();
        assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
        BackgroundJobs.CancellationResult cancelled = jobs.cancel(jobId);
        assertEquals(BackgroundJobs.CancellationOutcome.TERMINATION_REQUESTED, cancelled.getOutcome());
        release.countDown();
        BackgroundJobs.JobSnapshot done = jobs.await(jobId, 10_000L);
        assertEquals(BackgroundJobs.Status.CANCELLED, done.getStatus());
        JsonObject out = JsonParser.parseString(MetadataBatchRunner.answer(done, true)).getAsJsonObject();
        assertEquals("stoppedBetweenSteps", out.get("reason").getAsString());
        assertEquals("[0]", out.get("completedSteps").toString());
        assertEquals("[1,2,3]", out.get("notExecutedSteps").toString());
        assertEquals(jobId, out.get("jobId").getAsString());
        assertEquals("the running step finished; no later step ran", List.of("create_metadata Catalog.A"), executed);
    }

    @Test
    public void cancelledWithoutAccountAfterCommitIsNotNothingRan()
    {
        BackgroundJobs.JobSnapshot snapshot = jobs.start("apply_metadata_changes", 10_000L, "x", progress -> {
            Thread.sleep(5_000L);
            return null;
        });
        jobs.cancel(snapshot.getId());
        BackgroundJobs.JobSnapshot done = jobs.await(snapshot.getId(), 5_000L);
        assertEquals(BackgroundJobs.Status.CANCELLED, done.getStatus());
        assertTrue(MetadataBatchRunner.answer(done, false).contains("before the first write"));
        JsonObject after = JsonParser.parseString(MetadataBatchRunner.answer(done, true)).getAsJsonObject();
        assertTrue(after.get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(after.get("error").getAsString().contains("before the first write"));
    }

    @Test
    public void previewWithAFailedDeletePreviewIsNotConfirmable()
    {
        model.add("Catalog.Old");
        answers = fqn -> "{\"success\":false,\"error\":\"cannot read references\"}";
        JsonObject out = run("[{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"}]");
        assertFalse(out.get("success").getAsBoolean());
        assertEquals("previewFailed", out.get("reason").getAsString());
        assertFalse(out.has("contentHash"));
        assertEquals("previewFailed", out.getAsJsonArray("steps").get(0).getAsJsonObject().get("status").getAsString());
    }

    @Test
    public void formMemberDeleteBindsItsPreviewScopeIntoTheHashAndPassesItToTheStep()
    {
        String member = "Catalog.A.Form.F.Attribute.X";
        model.add(member);
        String[] scope = {"s1"};
        answers = fqn -> "{\"success\":true,\"contentHash\":\"" + scope[0] + "\"}";
        String ops = "[{\"action\":\"delete\",\"fqn\":\"" + member + "\"}]";
        String first = run(ops).get("contentHash").getAsString();
        scope[0] = "s2"; // the form changed after the preview
        executed.clear();
        JsonObject stale = run(ops, "confirm", "true", "expectedHash", first);
        assertEquals("hashMismatch", stale.get("reason").getAsString());
        assertEquals(List.of("delete_metadata " + member + " preview"), executed);
        String fresh = run(ops).get("contentHash").getAsString();
        assertFalse(first.equals(fresh));
        JsonObject out = run(ops, "confirm", "true", "expectedHash", fresh);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals("s2", paramsByFqn.get(member).get("expectedHash"));
    }

    @Test
    public void formScopeIsNotPassedWhenAnEarlierStepChangesThatForm()
    {
        model.add("Catalog.A.Form.F.Attribute.X");
        model.add("Catalog.A.Form.F.Attribute.Y");
        answers = fqn -> "{\"success\":true,\"contentHash\":\"s1\"}";
        String ops = "[{\"action\":\"delete\",\"fqn\":\"Catalog.A.Form.F.Attribute.Y\"},"
            + "{\"action\":\"delete\",\"fqn\":\"Catalog.A.Form.F.Attribute.X\"}]";
        String hash = run(ops).get("contentHash").getAsString();
        JsonObject out = run(ops, "confirm", "true", "expectedHash", hash);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertEquals("s1", paramsByFqn.get("Catalog.A.Form.F.Attribute.Y").get("expectedHash"));
        assertFalse(paramsByFqn.get("Catalog.A.Form.F.Attribute.X").containsKey("expectedHash"));
    }

    @Test
    public void consentListsForceCountsBlockingReferencesAndRetype()
    {
        delete.schema.set(delete.schema.get().replace("\"confirm\":", "\"force\":{\"type\":\"boolean\"},\"confirm\":"));
        model.add("Catalog.Old");
        model.add("Catalog.A.Attribute.W");
        answers = fqn -> fqn.equals("Catalog.Old")
            ? "{\"success\":true,\"descendants\":[\"a\",\"b\"],\"blockingReferencesCount\":2}"
            : "{\"success\":true}";
        String ops = "[{\"action\":\"modify\",\"fqn\":\"Catalog.A.Attribute.W\",\"properties\":[{\"name\":\"type\","
            + "\"value\":\"Number(10,3)\"}]},{\"action\":\"delete\",\"fqn\":\"Catalog.Old\",\"force\":true}]";
        String hash = run(ops).get("contentHash").getAsString();
        run(ops, "confirm", "true", "expectedHash", hash);
        List<String> names = lastConsent.getTopNames();
        assertTrue(names.toString(), names.get(0).startsWith("modify Catalog.A.Attribute.W (retype"));
        assertEquals("delete Catalog.Old (force=true, 3 item(s), 2 blocking reference(s))", names.get(1));
    }

    @Test
    public void consentShowsForceThroughTheDelegatedToolsBooleanAliases()
    {
        delete.schema.set(delete.schema.get().replace("\"confirm\":", "\"force\":{\"type\":\"boolean\"},\"confirm\":"));
        model.add("Catalog.Old");
        model.add("Catalog.Older");
        String ops = "[{\"action\":\"delete\",\"fqn\":\"Catalog.Old\",\"force\":\"yes\"},"
            + "{\"action\":\"delete\",\"fqn\":\"Catalog.Older\",\"force\":1}]";
        String hash = run(ops).get("contentHash").getAsString();
        run(ops, "confirm", "true", "expectedHash", hash);
        List<String> names = lastConsent.getTopNames();
        assertTrue(names.toString(), names.get(0).startsWith("delete Catalog.Old (force=true"));
        assertTrue(names.toString(), names.get(1).startsWith("delete Catalog.Older (force=true"));
    }

    @Test
    public void deleteBeneathAnOwnerCreatedEarlierDisclosesUnknownScopeBeforeWriting()
    {
        model.add("Catalog.Old");
        String ops = "[{\"action\":\"create\",\"fqn\":\"Catalog.N\"},"
            + "{\"action\":\"create\",\"fqn\":\"Catalog.N.Form.G\"},"
            + "{\"action\":\"delete\",\"fqn\":\"Catalog.N.Form.G.Attribute.Object\"},"
            + "{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"}]";
        JsonObject preview = run(ops);
        assertEquals(preview.toString(), "preview", preview.get("action").getAsString());
        JsonObject deferred = preview.getAsJsonArray("steps").get(2).getAsJsonObject();
        assertEquals("previewUnavailable", deferred.get("status").getAsString());
        assertTrue(deferred.toString(), deferred.get("message").getAsString().contains("when it runs"));
        assertEquals(List.of("delete_metadata Catalog.Old preview"), executed);
        executed.clear();
        JsonObject out = run(ops, "confirm", "true", "expectedHash", preview.get("contentHash").getAsString());
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        assertTrue(lastConsent.getTopNames().toString(), lastConsent.getTopNames().get(0).contains("beneath an object created"));
        assertFalse(executed.toString(), executed.contains("delete_metadata Catalog.N.Form.G.Attribute.Object preview"));
        assertEquals("the last delete gets its own scoped grant",
            List.of("Catalog.Old"), grantByTool.get("delete_metadata").targets());
        assertEquals(List.of("create_metadata", "create_metadata"), grantlessTools);
        assertTrue(lastConsent.getTopNames().get(0).contains("cannot yet be previewed"));
    }

    @Test
    public void consentGrantGoesToTheStepsOfTheConsentedTools()
    {
        model.add("Catalog.Old");
        model.add("Catalog.M");
        String ops = "[{\"action\":\"modify\",\"fqn\":\"Catalog.M\"},{\"action\":\"delete\",\"fqn\":\"Catalog.Old\"},"
            + "{\"action\":\"create\",\"fqn\":\"Catalog.N\"}]";
        String hash = run(ops).get("contentHash").getAsString();
        JsonObject out = run(ops, "confirm", "true", "expectedHash", hash);
        assertTrue(out.toString(), out.get("success").getAsBoolean());
        com.ditrix.edt.mcp.server.utils.BatchConsentGrant grant = grantByTool.get("delete_metadata");
        assertEquals("delete_metadata", grant.toolName());
        assertEquals(hash, grant.hash());
        assertEquals(List.of("Catalog.Old"), grant.targets());
        assertEquals(List.of("modify_metadata", "create_metadata"), grantlessTools);
    }

    @Test
    public void stepToolMustBeAvailableOnThisHost()
    {
        Function<String, IMcpTool> registered = name -> name.equals("gone") ? null : create;
        java.util.function.Predicate<String> windowed = MetadataBatchRunner.stepToolEnabled(registered,
            name -> !name.equals("off"), () -> com.ditrix.edt.mcp.server.host.HostKind.WINDOWED, name -> true);
        assertTrue(windowed.test("create_metadata"));
        assertFalse(windowed.test("off"));
        assertFalse(windowed.test("gone"));
        java.util.function.Predicate<String> headless = MetadataBatchRunner.stepToolEnabled(registered,
            name -> false, () -> com.ditrix.edt.mcp.server.host.HostKind.HEADLESS, name -> !name.equals("windowedOnly"));
        assertTrue("a headless host serves every registered tool", headless.test("create_metadata"));
        assertFalse("a windowed-only tool is refused under a headless host", headless.test("windowedOnly"));
    }

    @Test
    public void formPathIsRecognisedInRussianAndEnglishPluralSpelling()
    {
        assertEquals("Catalog.A.Form.F", MetadataBatchForms.formPathOf(
            com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch.canonicalFqn("Справочник.A.Формы.F.Реквизит.X")));
        assertEquals("Catalog.A.Form.F", MetadataBatchForms.formPathOf(
            com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch.canonicalFqn("Catalog.A.Forms.F.Attribute.X")));
        assertEquals("a delete of the form itself does not reach INTO it", null, MetadataBatchForms.formPathOf(
            com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch.canonicalFqn("Catalog.A.Forms.F")));
    }

    @Test(timeout = 30_000)
    public void aCancelBetweenTheFinalAnswerAndTheJobCompletionKeepsTheAnswer() throws Exception
    {
        BackgroundJobs jobs = new BackgroundJobs(10, 2);
        try
        {
            AtomicBoolean stop = new AtomicBoolean();
            AtomicReference<String> finalAnswer = new AtomicReference<>();
            CountDownLatch answered = new CountDownLatch(1);
            CountDownLatch cancelled = new CountDownLatch(1);
            BackgroundJobs.JobSnapshot started = jobs.start("batch_stop_test", 20_000, Integer.MAX_VALUE, "queued",
                MetadataBatchRunner.stopCapability(stop, finalAnswer), progress -> {
                    progress.tryCommit();
                    // The batch has its final answer; the cancel lands before the job is completed with it.
                    finalAnswer.set("the batch answer");
                    answered.countDown();
                    cancelled.await(10, TimeUnit.SECONDS);
                    return "the batch answer";
                });
            assertTrue(answered.await(10, TimeUnit.SECONDS));
            jobs.cancel(started.getId());
            cancelled.countDown();
            BackgroundJobs.JobSnapshot done = jobs.await(started.getId(), 10_000);
            assertEquals(BackgroundJobs.Status.CANCELLED, done.getStatus());
            assertTrue(stop.get());
            assertEquals("the batch answer", done.getResult());
        }
        finally
        {
            jobs.close();
        }
    }

    private static Object invoke(MetadataBatchRunner.Env env, MetadataChangeBatch batch,
        BackgroundJobs.ProgressReporter reporter)
    {
        return MetadataBatchRunner.runForTest(env, batch, reporter);
    }

    @Test
    public void invalidOperationKeepsItsOwnIndexAndFieldsNotTheFilteredStepsOnes()
    {
        JsonObject out = run("[{\"action\":\"create\",\"fqn\":\"Catalog.A\",\"bogus\":1},"
            + "{\"action\":\"modify\",\"fqn\":\"Catalog.B\"}]");
        assertEquals("invalidBatch", out.get("reason").getAsString());
        JsonObject failed = out.getAsJsonObject("failedStep");
        assertEquals(0, failed.get("index").getAsInt());
        assertEquals("create", failed.get("action").getAsString());
        assertEquals("Catalog.A", failed.get("fqn").getAsString());
    }

    @Test
    public void batchesShareTheWaitingWriterCapOfTheWriteJobs() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission admission =
                new com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission(jobs, "create_metadata", "accepted");
            var holders = new java.util.HashSet<String>();
            for (String project : new String[] {"X1", "X2"})
            {
                MetadataWriteJobs.Capped started = MetadataWriteJobs.startCapped(jobs, "create_metadata",
                    () -> admission.startProject(project, null, progress -> {
                        release.await();
                        return "done";
                    }));
                assertTrue(started.submission().admitted());
                holders.add(started.submission().job().getId());
            }
            Map<String, String> params = new java.util.LinkedHashMap<>();
            params.put("projectName", "P");
            params.put("operations", "[{\"action\":\"create\",\"fqn\":\"Catalog.A\"}]");
            params.put("waitSeconds", "0");
            params.put("waitForReadySeconds", "0");
            JsonObject out = JsonParser.parseString(MetadataBatchRunner.execute(env(), params)).getAsJsonObject();
            assertFalse(out.toString(), out.get("success").getAsBoolean());
            assertTrue(out.toString(), out.has("blockingJobId"));
            assertTrue(out.toString(), holders.contains(out.get("blockingJobId").getAsString()));
            assertTrue(out.toString(), out.get("error").getAsString().contains("Nothing ran"));
            assertTrue(out.toString(), out.get("error").getAsString().contains("limit of 2"));
            assertTrue("the refused batch started no job", executed.isEmpty());
            assertEquals(2, jobs.running().size());
        }
        finally
        {
            release.countDown();
        }
    }
}
