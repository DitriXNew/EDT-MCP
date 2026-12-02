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
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.PublicationAdmission;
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
        /** What a setParent job that has not ended still has to give back; the test ends the job by running it. */
        final List<Runnable> unfinished = new ArrayList<>();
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

        public JobOutcome setParent(String e, String b, long t, Runnable ended)
        {
            setParentCalls++;
            log.add("setParent");
            JobOutcome outcome = setParentCalls == 1 ? first : second;
            // as production: a job that ended, or never ran and never will, gives its hold back before the call
            // returns; one that may still run keeps it until EDT reports it done
            if (outcome.outcome() == BoundedJob.Outcome.COMPLETED
                || outcome.outcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
            {
                ended.run();
            }
            else
            {
                unfinished.add(ended);
            }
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

    private static void assertCommittedNotUnknown(String result)
    {
        JsonObject o = json(result);
        assertFalse(result, o.get("success").getAsBoolean());
        assertTrue(result, o.has("mutationCommitted") && o.get("mutationCommitted").getAsBoolean());
        assertNull(result, o.get("mutationOutcomeUnknown"));
    }

    private static void assertPlainError(String result)
    {
        JsonObject o = json(result);
        assertFalse(result, o.get("success").getAsBoolean());
        assertNull(result, o.get("mutationCommitted"));
        assertNull(result, o.get("mutationOutcomeUnknown"));
    }

    /** setParent ended with a failure and half a change: a fake prepared for the compensation path. */
    private static <F extends Fake> F halfChanged(F f)
    {
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "disk full");
        f.applyOnFirst = false;
        f.halfApply = true;
        return f;
    }

    @Test
    public void failedCompensationIsACommittedErrorNotUnknown()
    {
        // setParent has ended and the read-back shows a change: whatever the restoring does, the change is known
        Fake f = halfChanged(new Fake());
        f.second = new JobOutcome(BoundedJob.Outcome.COMPLETED, "again");
        String result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("reopen"));
        assertTrue(result, result.contains("failed as well (again)"));

        f = halfChanged(new Fake());
        f.oldBaseRefusal = "closed";
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("half-changed"));
        assertTrue(result, result.contains("DT-INF/PROJECT.PMF declares '" + NEW + "', EDT resolves '" + OLD + "'"));
        assertEquals(1, f.setParentCalls);

        f = halfChanged(new Fake());
        f.second = new JobOutcome(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, null);
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("did not start"));
    }

    @Test
    public void anExceptionAfterAFailedSetParentIsACommittedErrorNotUnknown()
    {
        // the first read-back raises: unchanged is not proven, so it is not a plain error, and setParent has
        // ended, so it is not an unknown outcome either
        Fake f = new Fake()
        {
            @Override
            public String runtimeBase(String e)
            {
                if (log.contains("setParent"))
                {
                    throw new IllegalStateException("project gone");
                }
                return super.runtimeBase(e);
            }
        };
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "disk full");
        f.applyOnFirst = false;
        String result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("disk full") && result.contains("project gone"));
        assertEquals(1, f.setParentCalls);

        // the check of the old base raises
        f = halfChanged(new Fake()
        {
            @Override
            public String baseRefusal(String b)
            {
                if (log.contains("setParent"))
                {
                    throw new IllegalStateException("workspace locked");
                }
                return super.baseRefusal(b);
            }
        });
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("workspace locked"));

        // the restoring setParent raises
        f = halfChanged(new Fake()
        {
            @Override
            public JobOutcome setParent(String e, String b, long t, Runnable ended)
            {
                if (setParentCalls == 1)
                {
                    setParentCalls++;
                    ended.run();
                    throw new IllegalStateException("scheduler broke");
                }
                return super.setParent(e, b, t, ended);
            }
        });
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("scheduler broke"));
        assertEquals(2, f.setParentCalls);
    }

    @Test
    public void aFailedSetParentIsAPlainErrorOnlyWhenBothFormsReadBackUnchanged()
    {
        // both unchanged: plain
        Fake f = new Fake();
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "boom");
        f.applyOnFirst = false;
        String result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("The base project is unchanged"));
        assertEquals(1, f.setParentCalls);

        // only the manifest changed: restored, committed
        f = halfChanged(new Fake());
        assertCommittedNotUnknown(call(f, true));
        assertEquals(2, f.setParentCalls);

        // only the runtime base changed: not unchanged either
        f = new Fake()
        {
            @Override
            public JobOutcome setParent(String e, String b, long t, Runnable ended)
            {
                JobOutcome outcome = super.setParent(e, b, t, ended);
                if (setParentCalls == 1)
                {
                    runtime = b;
                }
                return outcome;
            }
        };
        f.first = new JobOutcome(BoundedJob.Outcome.COMPLETED, "boom");
        f.applyOnFirst = false;
        assertCommittedNotUnknown(call(f, true));
        assertEquals(2, f.setParentCalls);
    }

    @Test
    public void aFailureBeforeSetParentIsCalledChangesNothingAndSaysSo()
    {
        // the reservation raises
        Fake f = new Fake()
        {
            @Override
            public UpdateGate reserveUpdates(Collection<String> projects, String holder)
            {
                throw new IllegalStateException("registry closed");
            }
        };
        String result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("registry closed") && result.contains("Nothing was changed"));
        assertEquals(0, f.setParentCalls);
        assertTrue(f.closed);

        // the manifest read before the change raises
        f = new Fake()
        {
            @Override
            public byte[] manifestBytes(String e)
            {
                throw new IllegalStateException("disk gone");
            }
        };
        result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("disk gone") && result.contains("Nothing was changed"));
        assertEquals(0, f.setParentCalls);

        // preparing the restart raises
        f = new Fake()
        {
            @Override
            public Restart prepareRestart(String e)
            {
                throw new IllegalStateException("no orchestrator");
            }
        };
        result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("no orchestrator") && result.contains("Nothing was changed"));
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
        String gatePublishing;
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
            if (gateJob != null || gatePublishing != null || gateHeldBy != null)
            {
                return UpdateGate.refused(gateJob, gatePublishing, gateHeldBy);
            }
            return UpdateGate.held(() -> {
                gateClosed = true;
                log.add("release");
            });
        }

        @Override
        public JobOutcome setParent(String e, String b, long t, Runnable ended)
        {
            if (setParentCalls == 0)
            {
                gateOpenAtSetParent = !gateClosed && log.contains("reserve");
            }
            else
            {
                gateOpenAtCompensation = !gateClosed;
            }
            return super.setParent(e, b, t, ended);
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

        // a launch or a platform update that holds its admission
        f = new RacyFake();
        f.gatePublishing = "a launch of application 'app' in project 'OldBase'";
        assertRefused(call(f, true), f.setParentCalls, "EDT is publishing", "a launch of application 'app'",
            "Nothing was changed");
    }

    @Test
    public void aBaseThatMovedBeforeTheReservationWasTakenIsRefusedUnderIt()
    {
        // an earlier change of the same extension that had timed out ended between this call's checks and its
        // reservation: the reservation was taken for a base the extension no longer has
        RacyFake f = new RacyFake()
        {
            @Override
            public String runtimeBase(String e)
            {
                return log.contains("reserve") ? "Third" : super.runtimeBase(e);
            }

            @Override
            public String declaredBase(String e)
            {
                return log.contains("reserve") ? "Third" : super.declaredBase(e);
            }
        };
        String result = call(f, true);
        assertRefused(result, f.setParentCalls, "changed while this call was being prepared", "Third",
            "Nothing was changed");
        assertPlainError(result);
        assertTrue("the reservation taken for the wrong base is given back", f.gateClosed);
        assertTrue(f.closed);

        // only one of the two forms moved: refused as well
        f = new RacyFake()
        {
            @Override
            public String declaredBase(String e)
            {
                return log.contains("reserve") ? "Third" : super.declaredBase(e);
            }
        };
        assertRefused(call(f, true), f.setParentCalls, "changed while this call was being prepared");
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

        // held through the wait for the restart too: a publication admitted while the extension restarts would
        // run under the change just as one admitted during setParent
        assertTrue(f.log.toString(), f.log.indexOf("release") > f.log.indexOf("awaitRestart"));
        assertTrue(f.log.toString(), f.log.indexOf("release") > f.log.indexOf("awaitJobs"));
        assertTrue(f.log.toString(), f.log.indexOf("release") > f.log.indexOf("derived"));

        f = halfChanged(new RacyFake());
        call(f, true);
        assertEquals(2, f.setParentCalls);
        assertTrue("the reservation must still be held while the old base is restored", f.gateOpenAtCompensation);
        assertTrue(f.gateClosed);
    }

    @Test
    public void reservationOutlivesTheCallWhileSetParentCanStillRun()
    {
        for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED,
            BoundedJob.Outcome.NOT_RUN))
        {
            RacyFake f = new RacyFake();
            f.first = new JobOutcome(outcome, null);
            String result = call(f, true);
            assertTrue(result, json(result).get("mutationOutcomeUnknown").getAsBoolean());
            assertTrue("the call itself is over", f.closed);
            assertEquals(1, f.unfinished.size());
            assertFalse(outcome + ": the job can still change the base, so the projects stay reserved", f.gateClosed);
            // EDT reports the job done: only now may anything publish for these projects again
            f.unfinished.get(0).run();
            assertTrue(outcome + ": released once the job has ended", f.gateClosed);
            // a second terminal notification releases nothing twice
            f.unfinished.get(0).run();
            assertEquals(1, f.log.stream().filter("release"::equals).count());
        }

        // a job the deadline caught before it started never runs: nothing outlives the call
        RacyFake f = new RacyFake();
        f.first = new JobOutcome(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, null);
        assertPlainError(call(f, true));
        assertTrue(f.gateClosed);
    }

    @Test
    public void reservationOutlivesTheCallWhileTheRestoringSetParentCanStillRun()
    {
        for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED,
            BoundedJob.Outcome.NOT_RUN))
        {
            RacyFake f = halfChanged(new RacyFake());
            f.second = new JobOutcome(outcome, null);
            String result = call(f, true);
            // the change itself was read back, so it is committed; what is open is the restoring
            assertCommittedNotUnknown(result);
            assertTrue(result, result.contains("may still apply"));
            assertEquals(2, f.setParentCalls);
            assertFalse(outcome + ": the restoring job can still change the base", f.gateClosed);
            f.unfinished.get(0).run();
            assertTrue(f.gateClosed);
        }
    }

    @Test
    public void gateIsReleasedOnceByItsLastHold()
    {
        int[] released = new int[1];
        UpdateGate gate = UpdateGate.held(() -> released[0]++);
        Runnable first = gate.retain();
        Runnable second = gate.retain();
        first.run();
        first.run();
        assertEquals("a hold given back twice counts once", 0, released[0]);
        gate.close();
        gate.close();
        assertEquals("the other job still holds the gate", 0, released[0]);
        second.run();
        assertEquals(1, released[0]);
        second.run();
        gate.close();
        assertEquals(1, released[0]);

        // the other order: the jobs end first, the caller closes last
        UpdateGate other = UpdateGate.held(() -> released[0]++);
        other.retain().run();
        assertEquals(1, released[0]);
        other.close();
        assertEquals(2, released[0]);

        // a refused gate holds nothing and releases nothing
        UpdateGate refused = UpdateGate.refused("job-7", null, null);
        refused.retain().run();
        refused.close();
        assertEquals("job-7", refused.runningJob());
    }

    /** A fake that reserves in a real registry, as production does. */
    private static class ReservingFake extends Fake
    {
        final ApplicationUpdateJobs updates;

        ReservingFake(ApplicationUpdateJobs updates)
        {
            this.updates = updates;
        }

        @Override
        public UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            return SetExtensionBaseProjectTool.gateOf(updates.reserve(projects, holder));
        }
    }

    @Test
    public void aTimedOutChangeKeepsEveryPublicationAndEveryOtherChangeOutUntilItsJobEnds() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            PublicationAdmission admission = new PublicationAdmission();
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs, admission);
            ReservingFake f = new ReservingFake(updates);
            f.first = new JobOutcome(BoundedJob.Outcome.TIMED_OUT, null);
            String result = call(f, true);
            assertTrue(result, json(result).get("mutationOutcomeUnknown").getAsBoolean());

            // the call is over, the setParent job is not: it can still move the extension between the bases
            for (String project : List.of(EXT, OLD, NEW))
            {
                var update = updates.start(project, "app", () -> {
                    throw new AssertionError("an update ran under a base change that has not ended");
                });
                assertFalse(project, update.admitted());
                assertTrue(project, update.reservedBy().contains(EXT));
                assertFalse(project + ": a launch or a platform update must be refused",
                    admission.admit(List.of("OtherExt", project), "a launch").admitted());
            }
            // a second change of the same extension, and one of another extension of the same base
            ReservingFake second = new ReservingFake(updates);
            assertRefused(call(second, true), second.setParentCalls, "Another base change", EXT);
            ReservingFake sibling = new ReservingFake(updates);
            assertRefused(SetExtensionBaseProjectTool.run(new Request("OtherExt", NEW, true, 1000), sibling),
                sibling.setParentCalls, "Another base change");

            // EDT reports the job done
            f.unfinished.get(0).run();
            assertNull(updates.reservedBy(List.of(EXT, OLD, NEW)));
            try (PublicationAdmission.Publication launch = admission.admit(List.of("OtherExt", OLD), "a launch"))
            {
                assertTrue(launch.admitted());
            }
            var update = updates.start(OLD, "app", () -> "ok");
            assertTrue(update.admitted());
            assertTrue(jobs.await(update.job().getId(), 5_000) != null);
            assertTrue(json(call(new ReservingFake(updates), true)).get("success").getAsBoolean());
        }
    }

    @Test
    public void theGateOfAReservationCarriesWhyItWasRefused() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            PublicationAdmission admission = new PublicationAdmission();
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs, admission);
            // something publishes for the new base: a launch, a pre-launch chain, a platform update
            try (PublicationAdmission.Publication launch = admission.admit(List.of(NEW), "a launch of 'app'"))
            {
                ReservingFake f = new ReservingFake(updates);
                assertRefused(call(f, true), f.setParentCalls, "EDT is publishing", "a launch of 'app'");
                assertNull("a refused change holds nothing", updates.reservedBy(List.of(EXT, OLD, NEW)));
            }
            // a held gate releases the real reservation with its last hold
            UpdateGate gate = SetExtensionBaseProjectTool.gateOf(updates.reserve(List.of(EXT, OLD, NEW), "holder"));
            assertNull(gate.runningJob());
            assertNull(gate.publishing());
            assertNull(gate.heldBy());
            Runnable job = gate.retain();
            gate.close();
            assertEquals("holder", updates.reservedBy(List.of(OLD)));
            UpdateGate other = SetExtensionBaseProjectTool.gateOf(updates.reserve(List.of("Third", OLD), "second"));
            assertEquals("holder", other.heldBy());
            other.close();
            job.run();
            assertNull(updates.reservedBy(List.of(EXT, OLD, NEW)));
        }
    }

    @Test
    public void compensationIsNotReportedAsRestoredWhenTheReadBackDisagrees()
    {
        // the second call completes as a no-op: EDT still resolves the old base, the manifest keeps the new one
        Fake f = new Fake()
        {
            @Override
            public JobOutcome setParent(String e, String b, long t, Runnable ended)
            {
                JobOutcome outcome = super.setParent(e, b, t, ended);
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
        // the change was read back before the restoring, so it is a committed one, never an unknown outcome
        assertCommittedNotUnknown(result);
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
            public JobOutcome setParent(String e, String b, long t, Runnable ended)
            {
                ended.run();
                throw new IllegalStateException("scheduler broke");
            }
        };
        o = json(call(f, true));
        assertTrue(o.get("mutationOutcomeUnknown").getAsBoolean());
        assertNull(o.get("mutationCommitted"));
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
        // the admission ended with the call: the same extension is admitted again
        Fake again = new Fake();
        assertTrue(json(call(again, true)).get("success").getAsBoolean());
    }

    @Test
    public void confirmedCallsForUnknownProjectsLeaveNothingBehind()
    {
        int before = SetExtensionBaseProjectTool.inFlightCount();
        for (int i = 0; i < 200; i++)
        {
            Fake f = new Fake();
            f.extensionRefusal = "Project not found";
            String result = SetExtensionBaseProjectTool.run(new Request("NoSuchProject" + i, NEW, true, 1000), f);
            assertRefused(result, f.setParentCalls, "Project not found");
        }
        // a refusal, an exception and a success all give the name back
        Fake throwing = new Fake()
        {
            @Override
            public String extensionRefusal(String p)
            {
                throw new IllegalStateException("workspace closed");
            }
        };
        assertPlainError(SetExtensionBaseProjectTool.run(new Request("Throwing", NEW, true, 1000), throwing));
        assertTrue(json(call(new Fake(), true)).get("success").getAsBoolean());
        assertEquals("the registry of calls in flight must not grow with the names it was asked about", before,
            SetExtensionBaseProjectTool.inFlightCount());
    }

    // ------------------------------------------------- the production setParent job

    private static final long JOB_WAIT_MS = 10_000L;

    @Test
    public void aCompletedSetParentJobGivesItsHoldBackBeforeTheCallReturns()
    {
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        JobOutcome done = SetExtensionBaseProjectTool.runSetParentJob("test: setParent completes", JOB_WAIT_MS,
            monitor -> { }, ended::incrementAndGet, org.eclipse.core.runtime.jobs.Job::schedule);
        assertTrue(done.succeeded());
        assertEquals(1, ended.get());

        JobOutcome failed = SetExtensionBaseProjectTool.runSetParentJob("test: setParent raises", JOB_WAIT_MS,
            monitor -> { throw new IllegalStateException("disk full"); }, ended::incrementAndGet,
            org.eclipse.core.runtime.jobs.Job::schedule);
        assertEquals(BoundedJob.Outcome.COMPLETED, failed.outcome());
        assertTrue(failed.failure(), failed.failure().contains("disk full"));
        assertEquals(2, ended.get());
    }

    @Test
    public void aTimedOutSetParentJobKeepsItsHoldUntilItReallyEnds() throws Exception
    {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
        try
        {
            // the work ignores its monitor, as a platform call that never polls does; the wait is long enough for
            // a loaded machine to have started the job, as in BoundedJobTest
            JobOutcome outcome = SetExtensionBaseProjectTool.runSetParentJob("test: setParent outlives its wait", 2_000L,
                monitor -> {
                    entered.countDown();
                    finish.await(60_000L, java.util.concurrent.TimeUnit.MILLISECONDS);
                }, ended::countDown, org.eclipse.core.runtime.jobs.Job::schedule);
            assertEquals(BoundedJob.Outcome.TIMED_OUT, outcome.outcome());
            assertTrue(entered.await(JOB_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS));
            assertEquals("the job is still running: its hold must not be given back", 1L, ended.getCount());
        }
        finally
        {
            finish.countDown();
        }
        assertTrue("the hold comes back when the job ends",
            ended.await(JOB_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS));
    }

    @Test
    public void aSetParentJobThatHasNotRunYetKeepsItsHoldUntilItHasRun() throws Exception
    {
        // A scheduler that holds the job back stands for a suspended job manager: the bounded wait answers
        // NOT_RUN at once, and the job runs later.
        org.eclipse.core.runtime.jobs.Job[] held = new org.eclipse.core.runtime.jobs.Job[1];
        java.util.concurrent.atomic.AtomicBoolean ran = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
        JobOutcome outcome = SetExtensionBaseProjectTool.runSetParentJob("test: setParent runs late", JOB_WAIT_MS,
            monitor -> ran.set(true), ended::countDown, job -> held[0] = job);
        assertEquals(BoundedJob.Outcome.NOT_RUN, outcome.outcome());
        assertFalse(ran.get());
        assertEquals("the job can still run: its hold must not be given back", 1L, ended.getCount());

        held[0].schedule();
        assertTrue("the hold comes back when the late job has run",
            ended.await(JOB_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS));
        assertTrue(ran.get());
    }

    @Test
    public void aSetParentJobThatCouldNotBeScheduledGivesItsHoldBack()
    {
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        try
        {
            SetExtensionBaseProjectTool.runSetParentJob("test: setParent is not scheduled", JOB_WAIT_MS,
                monitor -> { }, ended::incrementAndGet, job -> {
                    throw new IllegalStateException("Headless EDT is shutting down");
                });
            org.junit.Assert.fail("the scheduling failure must propagate");
        }
        catch (IllegalStateException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("shutting down"));
        }
        assertEquals("a job that was never scheduled holds nothing", 1, ended.get());
    }
}
