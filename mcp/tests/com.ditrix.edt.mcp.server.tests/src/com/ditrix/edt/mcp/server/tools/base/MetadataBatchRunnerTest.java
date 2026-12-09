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
import java.util.concurrent.atomic.AtomicInteger;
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
    private String notReady;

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
            return consent;
        }, (tool, params, run) -> {
            String fqn = params.get("fqn");
            if (run.beforeHandOff() != null && !"false".equals(params.get("confirm")) && !run.beforeHandOff().getAsBoolean())
            {
                return "{\"success\":false,\"error\":\"cancelled. Nothing ran.\"}";
            }
            executed.add(tool.getName() + " " + fqn + ("false".equals(params.get("confirm")) ? " preview" : ""));
            return answers.apply(fqn);
        }, new MetadataBatchRunner.ModelReader()
        {
            @Override
            public <T> T read(String projectName, Function<Function<String, Boolean>, T> work)
            {
                return work.apply(fqn -> Boolean.valueOf(model.contains(fqn)));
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
        return JsonParser.parseString(MetadataBatchRunner.execute(env(), params)).getAsJsonObject();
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
        assertEquals(List.of("delete_metadata Catalog.Old", "create_metadata Catalog.N"), executed);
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
        assertTrue(executed.isEmpty());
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
            assertEquals(inline, JsonParser.parseString(String.valueOf(done.getResult())).getAsJsonObject());
        }
        else
        {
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

    private static Object invoke(MetadataBatchRunner.Env env, MetadataChangeBatch batch,
        BackgroundJobs.ProgressReporter reporter)
    {
        return MetadataBatchRunner.runForTest(env, batch, reporter);
    }
}
