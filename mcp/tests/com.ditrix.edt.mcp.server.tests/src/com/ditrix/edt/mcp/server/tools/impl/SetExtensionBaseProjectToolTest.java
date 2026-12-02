// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.AppsView;
import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.JobOutcome;
import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.Platform;
import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.Request;
import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.Restart;
import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.UpdateGate;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs.AdoptedRef;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs.Snapshot;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class SetExtensionBaseProjectToolTest
{
    private static final String EXT = "Ext";
    private static final String OLD = "OldBase";
    private static final String NEW = "NewBase";

    /** Hand-written fake that counts calls and keeps the order of the mutating ones. */
    private static class Fake implements Platform
    {
        final List<String> log = new ArrayList<>();
        int setParentCalls;
        String servicesRefusal;
        String extensionRefusal;
        String baseRefusal;
        String oldBaseRefusal;
        String runtime = OLD;
        String declared = OLD;
        String notReady;
        String runningJob;
        String unsaved;
        boolean prepareFails;
        boolean reportFails;
        JobOutcome first = new JobOutcome(BoundedJob.Outcome.COMPLETED, null);
        JobOutcome second = new JobOutcome(BoundedJob.Outcome.COMPLETED, null);
        boolean applyOnFirst = true;
        boolean halfApply;
        boolean awaitRestartResult = true;
        boolean restartFailed;
        boolean started = true;
        boolean closed;
        byte[] manifestBefore = "Base-Project: OldBase".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] manifestAfter = "Base-Project: NewBase".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Collection<String> jobProjects;
        AppsView before = new AppsView(OLD, List.of("app1"), null);
        AppsView after = new AppsView(NEW, List.of("app2"), null);

        public String servicesRefusal() { return servicesRefusal; }
        public String extensionRefusal(String p) { return extensionRefusal; }
        public String baseRefusal(String b) { return NEW.equals(b) ? baseRefusal : OLD.equals(b) ? oldBaseRefusal : null; }
        public String runtimeBase(String e) { return runtime; }
        public String declaredBase(String e) { return declared; }
        public byte[] manifestBytes(String e)
        {
            return log.contains("setParent") ? manifestAfter : manifestBefore;
        }
        public String notReadyRefusal(String e, String b) { return notReady; }
        public String runningUpdateJob(Collection<String> p) { jobProjects = p; return runningJob; }
        public String unsavedRefusal(String e) { return unsaved; }

        public AdoptedBasePairs.Report adoptedReport(String e, String b) throws Exception
        {
            if (reportFails)
            {
                throw new IllegalStateException("model busy");
            }
            return AdoptedBasePairs.compare(new Snapshot(List.of(new AdoptedRef("Configuration", java.util.UUID.randomUUID()),
                new AdoptedRef("CommonModule.Calc", null)), true), java.util.Map.of("Configuration", java.util.UUID.randomUUID()));
        }

        public AppsView applications(String project, boolean inheriting)
        {
            log.add("apps:" + project + ":" + inheriting);
            return log.contains("setParent") ? after : (project.equals(NEW) ? after : before);
        }

        public Restart prepareRestart(String e)
        {
            log.add("prepare");
            if (prepareFails)
            {
                return null;
            }
            return new Restart()
            {
                public boolean awaitRestart(long t) { log.add("awaitRestart"); return awaitRestartResult; }
                public boolean awaitRestartJobs(long t) { log.add("awaitJobs"); return true; }
                public boolean hasFailed() { return restartFailed; }
                public String failure() { return "restart exploded"; }
                public void close() { closed = true; }
            };
        }

        public JobOutcome setParent(String e, String b, long t)
        {
            setParentCalls++;
            log.add("setParent");
            if (setParentCalls == 1)
            {
                if (applyOnFirst && first.succeeded())
                {
                    runtime = b;
                    declared = b;
                }
                else if (halfApply)
                {
                    // half applied: manifest already changed
                    declared = b;
                }
                return first;
            }
            if (second.succeeded())
            {
                runtime = b;
                declared = b;
            }
            return second;
        }

        public boolean isStarted(String e) { return started; }
        public boolean awaitDerivedData(String e, long t) { log.add("derived"); return true; }
    }

    private static String call(Fake f, boolean confirm)
    {
        return SetExtensionBaseProjectTool.run(new Request(EXT, NEW, confirm, 1000), f);
    }

    private static JsonObject json(String s)
    {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static void assertRefused(String result, int setParentCalls, String... fragments)
    {
        JsonObject o = json(result);
        assertFalse(result, o.get("success").getAsBoolean());
        for (String fragment : fragments)
        {
            assertTrue(result, result.contains(fragment));
        }
        assertEquals(0, setParentCalls);
    }

    @Test
    public void contract()
    {
        SetExtensionBaseProjectTool tool = new SetExtensionBaseProjectTool();
        assertEquals("set_extension_base_project", SetExtensionBaseProjectTool.NAME);
        assertEquals(SetExtensionBaseProjectTool.NAME, tool.getName());
        assertEquals(com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().endsWith("get_tool_guide('set_extension_base_project')."));
        JsonObject schema = json(tool.getInputSchema());
        assertEquals(Set.of("projectName", "baseProjectName", "confirm"), schema.getAsJsonObject("properties").keySet());
        List<String> required = new ArrayList<>();
        schema.getAsJsonArray("required").forEach(e -> required.add(e.getAsString()));
        assertEquals(List.of("projectName", "baseProjectName"), required);
        JsonObject out = json(tool.getOutputSchema()).getAsJsonObject("properties");
        for (String key : List.of("success", "action", "confirmationRequired", "project", "previousBase", "baseProject",
            "manifestBase", "restart", "keepMappingByIds", "adopted", "applications", "warnings", "next", "message"))
        {
            assertTrue(key, out.has(key));
        }
    }

    private static boolean warnsAboutManifest(JsonObject o)
    {
        for (com.google.gson.JsonElement w : o.getAsJsonArray("warnings"))
        {
            if (w.getAsString().contains("PROJECT.PMF") && w.getAsString().contains("changed on disk;"))
            {
                return true;
            }
        }
        return false;
    }

    @Test
    public void manifestWarningOnlyWhenTheFileContentChanged()
    {
        Fake f = new Fake();
        assertTrue(warnsAboutManifest(json(call(f, true))));

        // moving back to the original base leaves the file byte for byte as it was
        f = new Fake();
        f.manifestAfter = f.manifestBefore.clone();
        JsonObject o = json(call(f, true));
        assertTrue(o.get("success").getAsBoolean());
        assertEquals("changed", o.get("action").getAsString());
        assertFalse(o.toString(), warnsAboutManifest(o));

        // a file that cannot be read cannot be proven unchanged
        f = new Fake();
        f.manifestAfter = null;
        JsonObject unreadable = json(call(f, true));
        assertFalse(unreadable.toString(), warnsAboutManifest(unreadable));
        assertTrue(unreadable.toString(), unreadable.toString().contains("Could not verify whether DT-INF/PROJECT.PMF"));

        f = new Fake();
        f.manifestBefore = null;
        unreadable = json(call(f, true));
        assertFalse(unreadable.toString(), warnsAboutManifest(unreadable));
        assertTrue(unreadable.toString(), unreadable.toString().contains("Could not verify whether"));
    }

    @Test
    public void unchangedAnswerReportsApplicationsBeforeAndAfter()
    {
        Fake f = new Fake();
        f.runtime = NEW;
        f.declared = NEW;
        JsonObject applications = json(call(f, true)).getAsJsonObject("applications");
        assertTrue(applications.has("before"));
        assertTrue(applications.has("after"));
        assertEquals(applications.get("before"), applications.get("after"));
    }

    @Test
    public void missingBaseProjectNameHintsAtListProjects()
    {
        java.util.Map<String, String> params = new java.util.HashMap<>();
        params.put("projectName", EXT);
        String result = new SetExtensionBaseProjectTool().execute(params);
        assertFalse(json(result).get("success").getAsBoolean());
        assertTrue(result, result.contains("baseProjectName is required"));
        assertTrue(result, result.contains("list_projects"));
    }

    @Test
    public void unknownBaseIsNamedAsABase()
    {
        String message = SetExtensionBaseProjectTool.baseNotFoundMessage("NoSuchBase");
        assertTrue(message, message.startsWith("Base project 'NoSuchBase' not found"));
        assertTrue(message, message.contains("list_projects"));
        String refusal = new SetExtensionBaseProjectTool.EdtPlatform().baseRefusal("NoSuchBase1062Absent");
        assertEquals(SetExtensionBaseProjectTool.baseNotFoundMessage("NoSuchBase1062Absent"), refusal);
    }

    @Test
    public void missingArgumentsAreRefused()
    {
        String result = new SetExtensionBaseProjectTool().execute(new java.util.HashMap<>());
        assertFalse(json(result).get("success").getAsBoolean());
    }

    @Test
    public void everyRefusalLeavesTheProjectUntouched()
    {
        Fake f = new Fake();
        f.servicesRefusal = "EDT project services are unavailable";
        assertRefused(call(f, true), f.setParentCalls, "unavailable", "Nothing was changed");

        f = new Fake();
        f.extensionRefusal = "'Ext' is a configuration project";
        assertRefused(call(f, true), f.setParentCalls, "configuration project");

        f = new Fake();
        f.baseRefusal = "Base project 'NewBase' is closed";
        assertRefused(call(f, true), f.setParentCalls, "NewBase", "closed");

        f = new Fake();
        f.notReady = "Project 'Ext': building";
        assertRefused(call(f, true), f.setParentCalls, "building");

        f = new Fake();
        f.runningJob = "job-7";
        assertRefused(call(f, true), f.setParentCalls, "job-7", "get_job_status");
        assertEquals(Set.of(EXT, NEW, OLD), new java.util.HashSet<>(f.jobProjects));

        f = new Fake();
        f.unsaved = "Open EDT editors have unsaved changes in 'Ext'";
        assertRefused(call(f, true), f.setParentCalls, "unsaved");
        assertFalse(f.log.contains("prepare"));
    }

    @Test
    public void previewNeverCallsSetParent()
    {
        Fake f = new Fake();
        String result = call(f, false);
        JsonObject o = json(result);
        assertTrue(result, o.get("success").getAsBoolean());
        assertEquals("preview", o.get("action").getAsString());
        assertTrue(o.get("confirmationRequired").getAsBoolean());
        assertEquals(OLD, o.get("previousBase").getAsString());
        assertEquals(0, f.setParentCalls);
        assertFalse(f.log.contains("prepare"));
        JsonObject adopted = o.getAsJsonObject("adopted");
        assertEquals(1, adopted.get("missing").getAsInt());
        assertEquals(1, adopted.get("uuidDiffers").getAsInt());
        assertTrue(result, result.contains("md-ext-legacy"));
        assertFalse(result, result.contains("controlledMismatches=true for the paired"));
        assertTrue(o.getAsJsonObject("applications").has("after"));
    }

    @Test
    public void previewSurvivesAFailedReport()
    {
        Fake f = new Fake();
        f.reportFails = true;
        JsonObject o = json(call(f, false));
        assertTrue(o.get("success").getAsBoolean());
        assertTrue(o.getAsJsonObject("adopted").get("unavailable").getAsString().contains("model busy"));
    }

    @Test
    public void sameBaseInRuntimeAndManifestIsUnchanged()
    {
        Fake f = new Fake();
        f.runtime = NEW;
        f.declared = NEW;
        JsonObject o = json(call(f, true));
        assertTrue(o.get("success").getAsBoolean());
        assertEquals("unchanged", o.get("action").getAsString());
        assertEquals(0, f.setParentCalls);
        assertFalse(f.log.contains("prepare"));
    }

    @Test
    public void manifestAndRuntimeDisagreementIsRefused()
    {
        Fake f = new Fake();
        f.runtime = OLD;
        f.declared = "Third";
        assertRefused(call(f, true), f.setParentCalls, "has not applied", "Third", OLD);

        f = new Fake();
        f.declared = NEW;
        f.runtime = OLD;
        assertRefused(call(f, true), f.setParentCalls, "has not applied");

        f = new Fake();
        f.declared = NEW;
        f.runtime = null;
        assertRefused(call(f, true), f.setParentCalls, "has not applied");
    }

    @Test
    public void unavailableCurrentBaseIsAWarningNotARefusal()
    {
        Fake f = new Fake();
        f.runtime = null;
        f.declared = OLD;
        f.oldBaseRefusal = "closed";
        String result = call(f, false);
        JsonObject o = json(result);
        assertTrue(result, o.get("success").getAsBoolean());
        assertEquals(OLD, o.get("previousBase").getAsString());
        assertTrue(result, result.contains("is not available in EDT"));
    }

    @Test
    public void successfulChangeFollowsTheOrderAndReadsBack()
    {
        Fake f = new Fake();
        String result = call(f, true);
        JsonObject o = json(result);
        assertTrue(result, o.get("success").getAsBoolean());
        assertEquals("changed", o.get("action").getAsString());
        assertEquals("completed", o.get("restart").getAsString());
        assertEquals(NEW, o.get("manifestBase").getAsString());
        assertTrue(f.closed);
        int prepare = f.log.indexOf("prepare");
        int set = f.log.indexOf("setParent");
        int await = f.log.indexOf("awaitRestart");
        assertTrue(f.log.toString(), prepare >= 0 && prepare < set && set < await);
        assertTrue(result, result.contains("PROJECT.PMF"));
        assertTrue(result, result.contains("will") || result.contains("now targets"));
    }

    @Test
    public void unavailableRestartServicesRefuseBeforeChange()
    {
        Fake f = new Fake();
        f.prepareFails = true;
        assertRefused(call(f, true), f.setParentCalls, "unavailable");
    }

    @Test
    public void setParentFailureWithNothingChangedIsAPlainError()
    {
        Fake f = new Fake();
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "boom");
        f.applyOnFirst = false;
        f.declared = OLD;
        String result = call(f, true);
        JsonObject o = json(result);
        assertFalse(o.get("success").getAsBoolean());
        assertFalse(result, o.has("mutationCommitted"));
        assertEquals(1, f.setParentCalls);
    }

    @Test
    public void partialSetParentIsCompensatedWithTheOldBase()
    {
        Fake f = new Fake();
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "disk full");
        f.applyOnFirst = false;
        f.halfApply = true; // manifest changed, then the call raised
        String result = call(f, true);
        JsonObject o = json(result);
        assertFalse(o.get("success").getAsBoolean());
        assertTrue(result, o.get("mutationCommitted").getAsBoolean());
        assertTrue(result, result.contains("restored to '" + OLD + "'"));
        assertEquals(2, f.setParentCalls);
        assertEquals(OLD, f.declared);
    }

    @Test
    public void failedCompensationIsAnUnknownOutcome()
    {
        Fake f = new Fake();
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "disk full");
        f.applyOnFirst = false;
        f.halfApply = true;
        f.second = new JobOutcome(BoundedJob.Outcome.COMPLETED, "again");
        String result = call(f, true);
        assertTrue(result, json(result).get("mutationOutcomeUnknown").getAsBoolean());
        assertTrue(result, result.contains("reopen"));

        f = new Fake();
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "disk full");
        f.applyOnFirst = false;
        f.halfApply = true;
        f.oldBaseRefusal = "closed";
        result = call(f, true);
        assertTrue(result, json(result).get("mutationOutcomeUnknown").getAsBoolean());
        assertEquals(1, f.setParentCalls);
    }

    @Test
    public void timedOutJobIsUnknownAndNeverRetried()
    {
        for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED,
            BoundedJob.Outcome.NOT_RUN))
        {
            Fake f = new Fake();
            f.first = new JobOutcome(outcome, null);
            String result = call(f, true);
            assertTrue(result, json(result).get("mutationOutcomeUnknown").getAsBoolean());
            assertEquals(1, f.setParentCalls);
            assertTrue(f.closed);
        }
        Fake f = new Fake();
        f.first = new JobOutcome(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, null);
        JsonObject o = json(call(f, true));
        assertFalse(o.get("success").getAsBoolean());
        assertNull(o.get("mutationOutcomeUnknown"));
    }

    @Test
    public void restartTimeoutIsPendingSuccess()
    {
        Fake f = new Fake();
        f.awaitRestartResult = false;
        String result = call(f, true);
        JsonObject o = json(result);
        assertTrue(result, o.get("success").getAsBoolean());
        assertEquals("pending", o.get("restart").getAsString());
        assertTrue(o.getAsJsonObject("adopted").get("unavailable").getAsString().contains("restarting"));
        assertTrue(result, result.contains("do not call again"));
    }

    @Test
    public void restartFailureIsCommittedError()
    {
        Fake f = new Fake();
        f.restartFailed = true;
        String result = call(f, true);
        JsonObject o = json(result);
        assertFalse(o.get("success").getAsBoolean());
        assertTrue(o.get("mutationCommitted").getAsBoolean());
        assertTrue(result, result.contains("restart exploded") && result.contains("clean_project"));
    }

    @Test
    public void readBackMismatchIsCommittedError()
    {
        Fake f = new Fake()
        {
            @Override
            public String runtimeBase(String e)
            {
                return log.contains("setParent") ? OLD : super.runtimeBase(e);
            }
        };
        String result = call(f, true);
        JsonObject o = json(result);
        assertFalse(o.get("success").getAsBoolean());
        assertTrue(o.get("mutationCommitted").getAsBoolean());
    }

    @Test
    public void failedReportDoesNotSpoilAChange()
    {
        Fake f = new Fake();
        f.reportFails = true;
        JsonObject o = json(call(f, true));
        assertTrue(o.get("success").getAsBoolean());
        assertEquals("changed", o.get("action").getAsString());
        assertTrue(o.getAsJsonObject("adopted").has("unavailable"));
    }

    /** A fake whose snapshot sees no update job, but whose reservation (taken right before setParent) does. */
    private static class RacyFake extends Fake
    {
        String gateJob;
        String gateHeldBy;
        Collection<String> gateProjects;
        String gateHolder;
        boolean gateClosed;
        boolean gateOpenAtSetParent;
        boolean gateOpenAtCompensation;

        @Override
        public UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            gateProjects = projects;
            gateHolder = holder;
            log.add("reserve");
            if (gateJob != null || gateHeldBy != null)
            {
                return new UpdateGate(gateJob, gateHeldBy, () -> gateClosed = true);
            }
            return new UpdateGate(null, null, () -> {
                gateClosed = true;
                log.add("release");
            });
        }

        @Override
        public JobOutcome setParent(String e, String b, long t)
        {
            if (setParentCalls == 0)
            {
                gateOpenAtSetParent = !gateClosed && log.contains("reserve");
            }
            else
            {
                gateOpenAtCompensation = !gateClosed;
            }
            return super.setParent(e, b, t);
        }
    }

    @Test
    public void updateAdmittedAfterTheSnapshotIsRefusedByTheReservation()
    {
        RacyFake f = new RacyFake();
        f.gateJob = "job-7";
        String result = call(f, true);
        assertRefused(result, f.setParentCalls, "job-7", "Nothing was changed");
        assertEquals(Set.of(EXT, NEW, OLD), Set.copyOf(f.gateProjects));
        assertTrue(f.closed);

        f = new RacyFake();
        f.gateHeldBy = "set_extension_base_project for 'Other'";
        assertRefused(call(f, true), f.setParentCalls, "Another base change", "Other");
    }

    @Test
    public void reservationSpansSetParentAndCompensationAndIsReleased()
    {
        RacyFake f = new RacyFake();
        assertTrue(json(call(f, true)).get("success").getAsBoolean());
        assertTrue(f.gateOpenAtSetParent);
        assertTrue(f.gateClosed);
        assertTrue(f.gateHolder, f.gateHolder.contains(EXT));
        assertTrue(f.log.indexOf("release") > f.log.indexOf("setParent"));

        f = new RacyFake();
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "disk full");
        f.applyOnFirst = false;
        f.halfApply = true;
        call(f, true);
        assertEquals(2, f.setParentCalls);
        assertTrue("the reservation must still be held while the old base is restored", f.gateOpenAtCompensation);
        assertTrue(f.gateClosed);
    }

    @Test
    public void compensationIsNotReportedAsRestoredWhenTheReadBackDisagrees()
    {
        // the second call completes as a no-op: EDT still resolves the old base, the manifest keeps the new one
        Fake f = new Fake()
        {
            @Override
            public JobOutcome setParent(String e, String b, long t)
            {
                JobOutcome outcome = super.setParent(e, b, t);
                if (setParentCalls == 2)
                {
                    declared = NEW;
                    runtime = OLD;
                }
                return outcome;
            }
        };
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "disk full");
        f.applyOnFirst = false;
        f.halfApply = true;
        String result = call(f, true);
        JsonObject o = json(result);
        assertTrue(result, o.get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(result, result.contains("was restored"));
        assertTrue(result, result.contains("could not be verified"));
    }

    @Test
    public void idleRuntimeThatStillResolvesTheOldBaseIsAnErrorNotPending()
    {
        // no STOPPED/STARTED seen, no restart job left, context started, but EDT still resolves the old base
        Fake f = new Fake()
        {
            @Override
            public String runtimeBase(String e)
            {
                return log.contains("setParent") ? OLD : super.runtimeBase(e);
            }
        };
        f.awaitRestartResult = false;
        String result = call(f, true);
        JsonObject o = json(result);
        assertFalse(result, o.get("success").getAsBoolean());
        assertTrue(result, o.get("mutationCommitted").getAsBoolean());
        assertFalse(result, result.contains("still restarting"));
    }

    @Test
    public void exceptionAfterTheChangeIsACommittedErrorNotUnknown()
    {
        Fake f = new Fake()
        {
            @Override
            public boolean awaitDerivedData(String e, long t)
            {
                throw new IllegalStateException("model gone");
            }
        };
        String result = call(f, true);
        JsonObject o = json(result);
        assertFalse(result, o.get("success").getAsBoolean());
        assertTrue(result, o.get("mutationCommitted").getAsBoolean());
        assertNull(result, o.get("mutationOutcomeUnknown"));
        assertTrue(result, result.contains("model gone"));

        // an exception before setParent completed stays unknown
        f = new Fake()
        {
            @Override
            public JobOutcome setParent(String e, String b, long t)
            {
                throw new IllegalStateException("scheduler broke");
            }
        };
        o = json(call(f, true));
        assertTrue(o.get("mutationOutcomeUnknown").getAsBoolean());
    }

    @Test
    public void concurrentConfirmIsRefused() throws Exception
    {
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Fake blocking = new Fake()
        {
            @Override
            public String notReadyRefusal(String e, String b)
            {
                inside.countDown();
                try
                {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                }
                catch (InterruptedException ex)
                {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        };
        String[] first = new String[1];
        Thread t = new Thread(() -> first[0] = call(blocking, true));
        t.start();
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS));
        Fake other = new Fake();
        assertRefused(call(other, true), other.setParentCalls, "Another set_extension_base_project call");
        release.countDown();
        t.join(5000);
        assertTrue(first[0], json(first[0]).get("success").getAsBoolean());
    }
}
