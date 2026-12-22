// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.extension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;
import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool;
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

    /** How far a faked {@code setParent} gets: what the job would have recorded around the manager call. */
    private enum End
    {
        /** The manager returned. */
        DONE,
        /** The manager raised. */
        FAILED,
        /** The manager was entered and has not returned when the wait ended. */
        RUNNING,
        /** The manager was never entered (and the call is revoked). */
        NOT_ENTERED
    }

    /** One faked {@code setParent}: how far it gets, what it raised (or why it never started), how the wait ended. */
    private record JobOutcome(End end, String failure, BoundedJob.Outcome waitEnd)
    {
        static JobOutcome done()
        {
            return new JobOutcome(End.DONE, null, BoundedJob.Outcome.COMPLETED);
        }

        static JobOutcome failed(String failure)
        {
            return new JobOutcome(End.FAILED, failure, BoundedJob.Outcome.COMPLETED);
        }

        static JobOutcome running(BoundedJob.Outcome waitEnd)
        {
            return new JobOutcome(End.RUNNING, null, waitEnd);
        }

        static JobOutcome notEntered(BoundedJob.Outcome waitEnd, String why)
        {
            return new JobOutcome(End.NOT_ENTERED, why, waitEnd);
        }

        boolean succeeded()
        {
            return end == End.DONE;
        }
    }

    /** Hand-written fake that counts calls and keeps the order of the mutating ones. */
    private static class Fake implements Platform, BaseProjects, BaseDependencies
    {
        @Override
        public BaseProjects projects()
        {
            return this;
        }

        @Override
        public BaseDependencies dependencies()
        {
            return this;
        }

        final List<String> log = new ArrayList<>();
        int setParentCalls;
        String servicesRefusal;
        String extensionRefusal;
        String baseRefusal;
        String oldBaseRefusal;
        String runtime = OLD;
        String declared = OLD;
        /** Set = that reading fails with this reason (a failed reading is not "no base"). */
        String runtimeUnreadable;
        String declaredUnreadable;
        String notReady;
        String runningJob;
        String unsaved;
        boolean prepareFails;
        boolean reportFails;
        JobOutcome first = JobOutcome.done();
        JobOutcome second = JobOutcome.done();
        boolean applyOnFirst = true;
        boolean halfApply;
        boolean awaitRestartResult = true;
        boolean restartFailed;
        boolean started = true;
        boolean closed;
        /** What the quiet wait answers: nothing has been about to restart the extension for the quiet period. */
        boolean jobsQuiet = true;
        boolean derivedDone = true;
        /** What the restart watch reports between the waits. */
        boolean restartPending;
        long lifecycleEvents;
        /** The time every derived-data wait was given. */
        final List<Long> derivedTimeouts = new ArrayList<>();
        /** The bases the restart watch was asked to cover. */
        Collection<String> watchedBases;
        /** Runs at the start of each wait, named as it is logged; a test moves the fake's state from here. */
        java.util.function.Consumer<String> duringWait = step -> { };
        /** Set = a hold handed to the background wait for a restart is kept here instead of given back at once. */
        List<Runnable> lateReleases;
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
        public BaseReading runtimeBase(String e)
        {
            return runtimeUnreadable != null ? BaseReading.unavailable(runtimeUnreadable) : BaseReading.of(runtime);
        }
        public BaseReading declaredBase(String e)
        {
            return declaredUnreadable != null ? BaseReading.unavailable(declaredUnreadable) : BaseReading.of(declared);
        }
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

        public Restart prepareRestart(String e, Collection<String> bases)
        {
            log.add("prepare");
            watchedBases = bases;
            if (prepareFails)
            {
                return null;
            }
            return new Restart()
            {
                public boolean awaitRestart(long t)
                {
                    log.add("awaitRestart");
                    duringWait.accept("awaitRestart");
                    return awaitRestartResult;
                }
                public boolean awaitRestartJobs(long t)
                {
                    log.add("awaitJobs");
                    duringWait.accept("awaitJobs");
                    return jobsQuiet;
                }
                public boolean restartPending() { return restartPending; }
                public long lifecycleEvents() { return lifecycleEvents; }
                public boolean hasFailed() { return restartFailed; }
                public String failure() { return "restart exploded"; }
                public void close() { closed = true; }
            };
        }

        public void releaseAfterRestart(String e, Collection<String> bases, Runnable release)
        {
            log.add("lateRelease");
            if (lateReleases == null)
            {
                release.run();
            }
            else
            {
                lateReleases.add(release);
            }
        }

        public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
        {
            setParentCalls++;
            log.add("setParent");
            JobOutcome outcome = setParentCalls == 1 ? first : second;
            call.waited(outcome.waitEnd());
            // as production: the evidence is written around the manager call; a job that ended, or that never
            // entered the manager and was revoked, gives its hold back before the call returns; one whose
            // manager call is still running keeps it until EDT reports the job done
            switch (outcome.end())
            {
            case NOT_ENTERED:
                if (outcome.failure() != null)
                {
                    call.notReached(new IllegalStateException(outcome.failure()));
                }
                call.revoke();
                ended.run();
                return;
            case RUNNING:
                call.enter();
                unfinished.add(ended);
                return;
            default:
                break;
            }
            call.enter();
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
            }
            else if (second.succeeded())
            {
                runtime = b;
                declared = b;
            }
            managerReturns(b);
            call.returned(outcome.end() == End.FAILED ? new IllegalStateException(outcome.failure()) : null);
            ended.run();
        }

        /** A hook for a test: runs when the faked manager call is about to return or raise. */
        void managerReturns(String base)
        {
            // nothing by default
        }

        public boolean isStarted(String e) { return started; }
        public boolean awaitDerivedData(String e, long t)
        {
            log.add("derived");
            derivedTimeouts.add(t);
            duringWait.accept("derived");
            return derivedDone;
        }
    }

    /** A restart budget no run of a fake comes near: a stalled machine must not turn "completed" into "pending". */
    private static final long BUDGET_MS = 60_000L;

    private static String call(Fake f, boolean confirm)
    {
        return BaseProjectChange.run(new Request(EXT, NEW, confirm, BUDGET_MS), f);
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
        assertEquals(Set.of("projectName", "baseProjectName", "confirm", "waitSeconds"), schema.getAsJsonObject("properties").keySet());
        List<String> required = new ArrayList<>();
        schema.getAsJsonArray("required").forEach(e -> required.add(e.getAsString()));
        assertEquals(List.of("projectName", "baseProjectName"), required);
        JsonObject out = json(tool.getOutputSchema()).getAsJsonObject("properties");
        for (String key : List.of("success", "action", "confirmationRequired", "project", "previousBase", "baseProject",
            "manifestBase", "restart", "keepMappingByIds", "adopted", "applications", "warnings", "next", "message",
            "jobId", "status"))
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
        String message = EdtBaseProjects.baseNotFoundMessage("NoSuchBase");
        assertTrue(message, message.startsWith("Base project 'NoSuchBase' not found"));
        assertTrue(message, message.contains("list_projects"));
        String refusal = new EdtPlatform().projects().baseRefusal("NoSuchBase1062Absent");
        assertEquals(EdtBaseProjects.baseNotFoundMessage("NoSuchBase1062Absent"), refusal);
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
        f.first = JobOutcome.failed("boom");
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
        f.first = JobOutcome.failed("disk full");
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
        f.first = JobOutcome.failed("disk full");
        f.applyOnFirst = false;
        f.halfApply = true;
        return f;
    }

    @Test
    public void failedCompensationIsACommittedErrorNotUnknown()
    {
        // setParent has ended and the read-back shows a change: whatever the restoring does, the change is known
        Fake f = halfChanged(new Fake());
        f.second = JobOutcome.failed("again");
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
        f.second = JobOutcome.notEntered(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, null);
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
            public BaseReading runtimeBase(String e)
            {
                if (log.contains("setParent"))
                {
                    throw new IllegalStateException("project gone");
                }
                return super.runtimeBase(e);
            }
        };
        f.first = JobOutcome.failed("disk full");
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

        // the restoring setParent raises without having entered the manager: the first change stays committed
        f = halfChanged(new Fake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                if (setParentCalls == 1)
                {
                    setParentCalls++;
                    throw new IllegalStateException("scheduler broke");
                }
                super.setParent(e, b, t, call, ended);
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
        f.first = JobOutcome.failed("boom");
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
            void managerReturns(String base)
            {
                if (setParentCalls == 1)
                {
                    runtime = base;
                }
            }
        };
        f.first = JobOutcome.failed("boom");
        f.applyOnFirst = false;
        assertCommittedNotUnknown(call(f, true));
        assertEquals(2, f.setParentCalls);
    }

    /** A fake whose readings start to fail once the manager call of the first setParent has ended. */
    private static Fake unreadableAfterTheCall(boolean runtimeFails, boolean declaredFails)
    {
        Fake f = new Fake()
        {
            @Override
            void managerReturns(String base)
            {
                if (setParentCalls == 1)
                {
                    runtimeUnreadable = runtimeFails ? "EDT has not loaded the project" : null;
                    declaredUnreadable = declaredFails ? "the manifest is being rewritten" : null;
                }
            }
        };
        f.first = JobOutcome.failed("boom");
        f.applyOnFirst = false;
        return f;
    }

    @Test
    public void aReadBackThatFailedDoesNotProveTheBaseUnchanged()
    {
        // The extension had no base at all: every failed reading used to come back as null and so "equal" what
        // it was. The manager was entered and raised; nothing shows the runtime base is what it was.
        Fake f = unreadableAfterTheCall(true, false);
        f.runtime = null;
        f.declared = null;
        String result = call(f, true);
        assertCommittedNotUnknown(result);
        assertFalse(result, result.contains("The base project is unchanged"));
        assertTrue(result, result.contains("could not be read back"));
        assertTrue(result, result.contains("EDT resolves unreadable (EDT has not loaded the project)"));
        assertEquals("no old base to restore", 1, f.setParentCalls);

        // the same for the manifest: an unreadable file is not a manifest that declares nothing
        f = unreadableAfterTheCall(false, true);
        f.runtime = null;
        f.declared = null;
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("DT-INF/PROJECT.PMF declares unreadable (the manifest is being rewritten)"));

        // with an old base the restoring is attempted, and its own read-back must be read, not assumed
        f = unreadableAfterTheCall(true, false);
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertEquals(2, f.setParentCalls);
        assertFalse(result, result.contains("was restored"));
        assertTrue(result, result.contains("could not be verified"));
    }

    @Test
    public void theSnapshotABaseChangeStartsFromHasToBeRead()
    {
        // a reading that fails is refused before anything is changed, in the preview and in the confirmed call
        for (boolean confirm : new boolean[] { false, true })
        {
            Fake f = new Fake();
            f.runtimeUnreadable = "EDT has not loaded the project";
            String result = call(f, confirm);
            assertRefused(result, f.setParentCalls, "could not be read", "EDT resolves unreadable",
                "Nothing was changed");
            assertPlainError(result);

            f = new Fake();
            f.declaredUnreadable = "the manifest is missing, malformed or being rewritten";
            f.declared = null;
            f.runtime = null;
            result = call(f, confirm);
            assertRefused(result, f.setParentCalls, "could not be read", "DT-INF/PROJECT.PMF declares unreadable");
            assertFalse(f.log.contains("prepare"));
        }
        // no base at all is a reading, not a failure: the change goes on
        Fake none = new Fake();
        none.runtime = null;
        none.declared = null;
        JsonObject o = json(call(none, true));
        assertTrue(o.toString(), o.get("success").getAsBoolean());
        assertTrue(o.toString(), o.get("previousBase") == null || o.get("previousBase").isJsonNull());
    }

    @Test
    public void aBaseThatCannotBeReadAgainUnderTheReservationIsRefused()
    {
        RacyFake f = new RacyFake()
        {
            @Override
            public BaseReading declaredBase(String e)
            {
                return log.contains("reserve") ? BaseReading.unavailable("the manifest is being rewritten")
                    : super.declaredBase(e);
            }
        };
        String result = call(f, true);
        assertRefused(result, f.setParentCalls, "could not be read", "Nothing was changed");
        assertPlainError(result);
        assertTrue(f.gateClosed);
    }

    @Test
    public void aReadBackThatFailedAfterTheChangeIsACommittedError()
    {
        // the manifest cannot be read after a successful call
        Fake f = new Fake()
        {
            @Override
            void managerReturns(String base)
            {
                declaredUnreadable = "the manifest is being rewritten";
            }
        };
        String result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("did not settle") && result.contains("declares unreadable"));

        // the restart is over and EDT cannot be asked which base it resolves: not a success
        f = new Fake()
        {
            @Override
            void managerReturns(String base)
            {
                runtimeUnreadable = "EDT does not see the project as an extension";
            }
        };
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("EDT resolves unreadable"));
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
            public Restart prepareRestart(String e, Collection<String> bases)
            {
                throw new IllegalStateException("no orchestrator");
            }
        };
        result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("no orchestrator") && result.contains("Nothing was changed"));
    }

    @Test
    public void aCallWhoseManagerHasNotReturnedIsUnknownAndNeverRetried()
    {
        for (BoundedJob.Outcome wait : List.of(BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED))
        {
            Fake f = new Fake();
            f.first = JobOutcome.running(wait);
            String result = call(f, true);
            JsonObject o = json(result);
            assertTrue(result, o.get("mutationOutcomeUnknown").getAsBoolean());
            assertNull(result, o.get("mutationCommitted"));
            assertTrue(result, result.contains("may still apply"));
            assertEquals(1, f.setParentCalls);
            assertTrue(f.closed);
        }
    }

    @Test
    public void aCallThatNeverEnteredTheManagerIsAPlainErrorWhateverEndedItsWait()
    {
        // the wait can end in every way without the manager having been called; none of them changed anything
        for (JobOutcome never : List.of(
            JobOutcome.notEntered(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, null),
            JobOutcome.notEntered(BoundedJob.Outcome.TIMED_OUT, null),
            JobOutcome.notEntered(BoundedJob.Outcome.NOT_RUN, null),
            JobOutcome.notEntered(BoundedJob.Outcome.INTERRUPTED, null),
            JobOutcome.notEntered(null, "Headless EDT is shutting down"),
            JobOutcome.notEntered(BoundedJob.Outcome.COMPLETED, "EDT has not loaded 'Ext' as an extension")))
        {
            RacyFake f = new RacyFake();
            f.first = never;
            String result = call(f, true);
            assertPlainError(result);
            assertTrue(result, result.contains("did not start") && result.contains("Nothing was changed"));
            if (never.failure() != null)
            {
                assertTrue(result, result.contains(never.failure()));
            }
            assertEquals("never compensated: there is nothing to restore", 1, f.setParentCalls);
            assertFalse("the bases are not read back for a call that did not happen", f.log.contains("awaitRestart"));
            assertTrue("nothing outlives the call", f.gateClosed);
            assertEquals(OLD, f.runtime);
            assertEquals(OLD, f.declared);
        }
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
            public BaseReading runtimeBase(String e)
            {
                return log.contains("setParent") ? BaseReading.of(OLD) : super.runtimeBase(e);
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
        Runnable onReserve = () -> { };

        @Override
        public UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            onReserve.run();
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
        public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
        {
            if (setParentCalls == 0)
            {
                gateOpenAtSetParent = !gateClosed && log.contains("reserve");
            }
            else
            {
                gateOpenAtCompensation = !gateClosed;
            }
            super.setParent(e, b, t, call, ended);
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
            public BaseReading runtimeBase(String e)
            {
                return log.contains("reserve") ? BaseReading.of("Third") : super.runtimeBase(e);
            }

            @Override
            public BaseReading declaredBase(String e)
            {
                return log.contains("reserve") ? BaseReading.of("Third") : super.declaredBase(e);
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
            public BaseReading declaredBase(String e)
            {
                return log.contains("reserve") ? BaseReading.of("Third") : super.declaredBase(e);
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
        for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED))
        {
            RacyFake f = new RacyFake();
            f.first = JobOutcome.running(outcome);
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

        // a job that never entered the manager, and was revoked, cannot change anything: nothing outlives the call
        for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.TIMED_OUT_BEFORE_START,
            BoundedJob.Outcome.NOT_RUN, BoundedJob.Outcome.INTERRUPTED))
        {
            RacyFake f = new RacyFake();
            f.first = JobOutcome.notEntered(outcome, null);
            assertPlainError(call(f, true));
            assertTrue(outcome.toString(), f.gateClosed);
        }
    }

    @Test
    public void reservationOutlivesTheCallWhileTheRestoringSetParentCanStillRun()
    {
        for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED))
        {
            RacyFake f = halfChanged(new RacyFake());
            f.second = JobOutcome.running(outcome);
            String result = call(f, true);
            // the change itself was read back, so it is committed; what is open is the restoring
            assertCommittedNotUnknown(result);
            assertTrue(result, result.contains("may still apply"));
            assertEquals(2, f.setParentCalls);
            assertFalse(outcome + ": the restoring job can still change the base", f.gateClosed);
            f.unfinished.get(0).run();
            assertTrue(f.gateClosed);
        }

        // a restoring that never entered the manager holds nothing: the half change stays, and is said so
        RacyFake f = halfChanged(new RacyFake());
        f.second = JobOutcome.notEntered(BoundedJob.Outcome.NOT_RUN, null);
        String result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("half-changed") && result.contains("did not start"));
        assertTrue(f.gateClosed);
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
            return UpdateGate.gateOf(updates.reserve(projects, holder));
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
            f.first = JobOutcome.running(BoundedJob.Outcome.TIMED_OUT);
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
            assertRefused(BaseProjectChange.run(new Request("OtherExt", NEW, true, 1000), sibling),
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
            UpdateGate gate = UpdateGate.gateOf(updates.reserve(List.of(EXT, OLD, NEW), "holder"));
            assertNull(gate.runningJob());
            assertNull(gate.publishing());
            assertNull(gate.heldBy());
            Runnable job = gate.retain();
            gate.close();
            assertEquals("holder", updates.reservedBy(List.of(OLD)));
            UpdateGate other = UpdateGate.gateOf(updates.reserve(List.of("Third", OLD), "second"));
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
            void managerReturns(String base)
            {
                if (setParentCalls == 2)
                {
                    declared = NEW;
                    runtime = OLD;
                }
            }
        };
        f.first = JobOutcome.failed("disk full");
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
            public BaseReading runtimeBase(String e)
            {
                return log.contains("setParent") ? BaseReading.of(OLD) : super.runtimeBase(e);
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
    }

    @Test
    public void anExceptionOutOfSetParentIsLabelledByWhatTheManagerCallDid()
    {
        // The scheduler refused the job (headless EDT is shutting down): the manager was never called. The
        // exception is no evidence of a change - this used to be reported as "may still have been applied".
        RacyFake f = new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                setParentCalls++;
                throw new IllegalStateException("Headless EDT is shutting down");
            }
        };
        String result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("Headless EDT is shutting down") && result.contains("Nothing was changed"));
        assertTrue("a call that never entered the manager holds nothing", f.gateClosed);

        // raised while the manager is running: the change may still apply, and the job keeps the reservation
        f = new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                setParentCalls++;
                call.enter();
                unfinished.add(ended);
                throw new IllegalStateException("wait broke");
            }
        };
        result = call(f, true);
        JsonObject o = json(result);
        assertTrue(result, o.get("mutationOutcomeUnknown").getAsBoolean());
        assertNull(result, o.get("mutationCommitted"));
        assertFalse("the manager call can still change the base", f.gateClosed);
        f.unfinished.get(0).run();
        assertTrue(f.gateClosed);

        // raised after the manager returned: the base was changed
        f = new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                super.setParent(e, b, t, call, ended);
                throw new IllegalStateException("late failure");
            }
        };
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("was changed to '" + NEW + "'") && result.contains("late failure"));

        // raised after the manager itself raised: committed, the half change is not proven undone
        f = new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                super.setParent(e, b, t, call, ended);
                throw new IllegalStateException("late failure");
            }
        };
        f.first = JobOutcome.failed("disk full");
        result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("disk full") && result.contains("late failure"));
    }

    @Test
    public void aFailureThatEscapesItsLabellingIsUnknownOnceEdtWasAsked()
    {
        // An exception without a readable message breaks the labelling of the failure itself.
        class Unreadable extends IllegalStateException
        {
            private static final long serialVersionUID = 1L;

            @Override
            public String getMessage()
            {
                if (StackWalker.getInstance().walk(frames -> frames.anyMatch(
                    frame -> frame.getClassName().endsWith(".BaseProjectWrite"))))
                {
                    throw new IllegalStateException("no message");
                }
                return "unreadable";
            }
        }
        for (boolean asked : new boolean[] {true, false})
        {
            RacyFake f = new RacyFake()
            {
                @Override
                public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
                {
                    super.setParent(e, b, t, call, ended);
                    throw new Unreadable();
                }
            };
            String result = BaseProjectChange.run(new Request(EXT, NEW, true, BUDGET_MS), f, () -> {
                if (!asked)
                {
                    throw new Unreadable();
                }
                return true;
            });
            JsonObject o = json(result);
            assertFalse(result, o.get("success").getAsBoolean());
            assertEquals(result, asked, o.has("mutationOutcomeUnknown"));
            assertNull(result, o.get("mutationCommitted"));
        }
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
        int before = BaseProjectChange.inFlightCount();
        for (int i = 0; i < 200; i++)
        {
            Fake f = new Fake();
            f.extensionRefusal = "Project not found";
            String result = BaseProjectChange.run(new Request("NoSuchProject" + i, NEW, true, 1000), f);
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
        assertPlainError(BaseProjectChange.run(new Request("Throwing", NEW, true, 1000), throwing));
        assertTrue(json(call(new Fake(), true)).get("success").getAsBoolean());
        assertEquals("the registry of calls in flight must not grow with the names it was asked about", before,
            BaseProjectChange.inFlightCount());
    }

    // ------------------------------------------------------------ the restart wait

    private static void sleep(long ms)
    {
        try
        {
            Thread.sleep(ms);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static long count(Fake f, String step)
    {
        return f.log.stream().filter(step::equals).count();
    }

    @Test
    public void theRestartWatchCoversBothBases()
    {
        Fake f = new Fake();
        assertTrue(json(call(f, true)).get("success").getAsBoolean());
        assertEquals("a restart of either base takes the extension along", Set.of(OLD, NEW),
            Set.copyOf(f.watchedBases));
    }

    @Test
    public void theDerivedDataWaitIsNeverEnteredWithoutTimeLeft()
    {
        // EDT reads a derived-data timeout that is not positive as "no limit": a call whose restart waits have
        // used the budget up would hang in it, with the reservation held.
        Fake f = new Fake()
        {
            @Override
            public boolean awaitDerivedData(String e, long t)
            {
                if (t <= 0)
                {
                    throw new AssertionError("EDT waits without a limit for a timeout of " + t);
                }
                return super.awaitDerivedData(e, t);
            }
        };
        f.duringWait = step -> {
            if ("awaitJobs".equals(step))
            {
                sleep(80L);
            }
        };
        String result = BaseProjectChange.run(new Request(EXT, NEW, true, 40), f);
        JsonObject o = json(result);
        assertTrue(result, o.get("success").getAsBoolean());
        assertEquals("the derived data was not seen computed", "pending", o.get("restart").getAsString());
        assertTrue("not asked at all with nothing left: " + f.derivedTimeouts, f.derivedTimeouts.isEmpty());

        // with time left the wait is given what is left, never more than the budget
        f = new Fake();
        assertEquals("completed", json(call(f, true)).get("restart").getAsString());
        assertEquals(1, f.derivedTimeouts.size());
        assertTrue(f.derivedTimeouts.toString(),
            f.derivedTimeouts.get(0) > 0 && f.derivedTimeouts.get(0) <= BUDGET_MS);
    }

    @Test
    public void aRestartThatBeginsWhileTheDerivedDataIsAwaitedIsWaitedOutToo()
    {
        // The context stops and starts again during the (long) derived-data wait: what was seen before it - no
        // restart pending, context started - is stale, and so is a "computed" EDT gives for a context going away.
        Fake f = new Fake();
        f.duringWait = step -> {
            if ("derived".equals(step) && f.derivedTimeouts.size() == 1)
            {
                f.lifecycleEvents += 2;
            }
        };
        String result = call(f, true);
        JsonObject o = json(result);
        assertTrue(result, o.get("success").getAsBoolean());
        assertEquals("completed", o.get("restart").getAsString());
        assertEquals("everything is looked at again for the new generation: " + f.log, 2, count(f, "awaitJobs"));
        assertEquals(2, count(f, "derived"));

        // a restart asked for at the very end of a pass (nothing stopped yet) repeats the pass as well
        Fake asked = new Fake();
        asked.duringWait = step -> {
            if ("derived".equals(step))
            {
                asked.restartPending = asked.derivedTimeouts.size() == 1;
            }
        };
        assertEquals("completed", json(call(asked, true)).get("restart").getAsString());
        assertEquals(asked.log.toString(), 2, count(asked, "awaitJobs"));
    }

    @Test
    public void aRestartStillRunningWhenTheTimeIsUpIsNeverReportedCompleted()
    {
        // the second restart begins during the derived-data wait and outlasts the budget; EDT has answered
        // "computed" and still resolves the old base, because the context it asked is going away
        RacyFake f = new RacyFake()
        {
            @Override
            public BaseReading runtimeBase(String e)
            {
                return log.contains("derived") ? BaseReading.of(OLD) : super.runtimeBase(e);
            }
        };
        f.lateReleases = new ArrayList<>();
        // the budget is wide enough to reach the derived-data wait on a loaded machine; the wait then outlasts it
        long budgetMs = 1_500L;
        f.duringWait = step -> {
            if ("derived".equals(step))
            {
                f.lifecycleEvents++;
                f.started = false;
                f.restartPending = true;
                f.jobsQuiet = false;
                sleep(budgetMs + 100L);
            }
        };
        String result = BaseProjectChange.run(new Request(EXT, NEW, true, budgetMs), f);
        assertEquals("the derived-data wait was reached with time left", 1, f.derivedTimeouts.size());
        JsonObject o = json(result);
        assertTrue("a restart in flight is not a disagreement about the base: " + result,
            o.get("success").getAsBoolean());
        assertEquals("pending", o.get("restart").getAsString());
        // the call is out of time with the restart still ahead: the projects stay reserved until it is over
        assertEquals(1, f.lateReleases.size());
        assertFalse(f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);
    }

    @Test
    public void aPendingAnswerWithNoRestartAheadKeepsNothing()
    {
        // nothing is about to restart the extension and its context is started; only the derived data is late
        RacyFake f = new RacyFake();
        f.lateReleases = new ArrayList<>();
        f.derivedDone = false;
        JsonObject o = json(call(f, true));
        assertEquals("pending", o.get("restart").getAsString());
        assertTrue(f.lateReleases.isEmpty());
        assertTrue(f.gateClosed);

        // the restart did not finish in time: the projects are kept for it
        f = new RacyFake();
        f.lateReleases = new ArrayList<>();
        f.awaitRestartResult = false;
        f.jobsQuiet = false;
        o = json(call(f, true));
        assertEquals("pending", o.get("restart").getAsString());
        assertEquals(1, f.lateReleases.size());
        assertFalse(f.gateClosed);
    }

    @Test
    public void theCompensationWaitsForItsRestartUnderTheReservation()
    {
        // restoring the old base saves the manifest again and EDT restarts the extension about two seconds
        // later: the reservation must not end in between
        boolean[] gateOpenAtTheDrain = new boolean[1];
        RacyFake f = halfChanged(new RacyFake());
        f.duringWait = step -> {
            if ("awaitJobs".equals(step))
            {
                gateOpenAtTheDrain[0] = !f.gateClosed;
            }
        };
        String result = call(f, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("restored to '" + OLD + "'"));
        assertFalse(result, result.contains("still restarting"));
        int restore = f.log.lastIndexOf("setParent");
        int drain = f.log.lastIndexOf("awaitJobs");
        assertTrue(f.log.toString(), restore >= 0 && drain > restore && f.log.indexOf("release") > drain);
        assertTrue("the wait for the restart runs under the reservation", gateOpenAtTheDrain[0]);
        assertFalse("the derived data is not what the reservation waits for here", f.log.contains("derived"));

        // every committed exit of the compensation that leaves no running job waits the same way
        RacyFake unavailable = halfChanged(new RacyFake());
        unavailable.oldBaseRefusal = "closed";
        assertCommittedNotUnknown(call(unavailable, true));
        assertTrue(unavailable.log.toString(), unavailable.log.indexOf("release") > unavailable.log.indexOf("awaitJobs")
            && unavailable.log.contains("awaitJobs"));

        RacyFake failedAgain = halfChanged(new RacyFake());
        failedAgain.second = JobOutcome.failed("again");
        assertCommittedNotUnknown(call(failedAgain, true));
        assertTrue(failedAgain.log.toString(), failedAgain.log.contains("awaitJobs")
            && failedAgain.log.indexOf("release") > failedAgain.log.lastIndexOf("awaitJobs"));

        RacyFake neverStarted = halfChanged(new RacyFake());
        neverStarted.second = JobOutcome.notEntered(BoundedJob.Outcome.NOT_RUN, null);
        assertCommittedNotUnknown(call(neverStarted, true));
        assertTrue(neverStarted.log.toString(), neverStarted.log.contains("awaitJobs"));

        // a failed restart is said, with the way out
        RacyFake restartFailed = halfChanged(new RacyFake());
        restartFailed.restartFailed = true;
        result = call(restartFailed, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("restart exploded") && result.contains("clean_project"));
    }

    @Test
    public void aCompensationThatRunsOutOfTimeKeepsTheProjectsUntilTheRestartIsOver()
    {
        RacyFake f = halfChanged(new RacyFake());
        f.lateReleases = new ArrayList<>();
        f.jobsQuiet = false;
        f.restartPending = true;
        String result = BaseProjectChange.run(new Request(EXT, NEW, true, 0), f);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("still restarting"));
        assertEquals(1, f.lateReleases.size());
        assertFalse("the restart is still ahead", f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);
    }

    @Test
    public void aFailedRestartWithAnotherStillAheadKeepsTheProjectsWhateverIsAnswered()
    {
        // one restart job failed and EDT still holds a request for the same projects when the time is up: the
        // failure is answered, and the projects are kept until that restart is over
        RacyFake f = new RacyFake();
        f.lateReleases = new ArrayList<>();
        f.restartFailed = true;
        f.jobsQuiet = false;
        f.restartPending = true;
        String result = BaseProjectChange.run(new Request(EXT, NEW, true, 0), f);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("restart exploded") && result.contains("clean_project"));
        assertEquals(1, f.lateReleases.size());
        assertFalse("another restart is still ahead", f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);

        // the same when the request comes in behind a quiet period, with time left: a failure ends the call's
        // waiting, not the reservation
        RacyFake behind = new RacyFake();
        behind.lateReleases = new ArrayList<>();
        behind.restartFailed = true;
        behind.restartPending = true;
        result = call(behind, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("restart exploded"));
        assertEquals(1, behind.lateReleases.size());
        assertFalse(behind.gateClosed);

        // the compensation, the same
        RacyFake restored = halfChanged(new RacyFake());
        restored.lateReleases = new ArrayList<>();
        restored.restartFailed = true;
        restored.jobsQuiet = false;
        restored.restartPending = true;
        result = BaseProjectChange.run(new Request(EXT, NEW, true, 0), restored);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("restart exploded") && result.contains("restored to '" + OLD + "'"));
        assertEquals(1, restored.lateReleases.size());
        assertFalse(restored.gateClosed);
        restored.lateReleases.get(0).run();
        assertTrue(restored.gateClosed);

        // a failed restart with nothing ahead keeps nothing
        RacyFake over = new RacyFake();
        over.lateReleases = new ArrayList<>();
        over.restartFailed = true;
        assertCommittedNotUnknown(call(over, true));
        assertTrue(over.lateReleases.isEmpty());
        assertTrue(over.gateClosed);
        RacyFake restoredAndOver = halfChanged(new RacyFake());
        restoredAndOver.lateReleases = new ArrayList<>();
        restoredAndOver.restartFailed = true;
        assertCommittedNotUnknown(call(restoredAndOver, true));
        assertTrue(restoredAndOver.lateReleases.isEmpty());
        assertTrue(restoredAndOver.gateClosed);
    }

    @Test
    public void aManagerCallThatRaisedAndChangedNothingKeepsTheProjectsForARestartSeenAhead()
    {
        // the manager was entered and raised; both readings are what they were, so the answer is a plain error -
        // but a restart is in EDT's queue, and a publication must not be let in before it
        RacyFake f = new RacyFake();
        f.lateReleases = new ArrayList<>();
        f.first = JobOutcome.failed("disk full");
        f.applyOnFirst = false;
        f.restartPending = true;
        assertPlainError(call(f, true));
        assertEquals(1, f.lateReleases.size());
        assertFalse(f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);

        // nothing ahead: the reservation ends with the call
        RacyFake quiet = new RacyFake();
        quiet.lateReleases = new ArrayList<>();
        quiet.first = JobOutcome.failed("disk full");
        quiet.applyOnFirst = false;
        assertPlainError(call(quiet, true));
        assertTrue(quiet.lateReleases.isEmpty());
        assertTrue(quiet.gateClosed);
    }

    @Test
    public void aCallHandsItsReservationOverAtMostOnce()
    {
        // out of time with the restart ahead, and then a later step fails: one background wait, not two
        RacyFake f = new RacyFake()
        {
            @Override
            public BaseReading declaredBase(String e)
            {
                if (log.contains("awaitJobs"))
                {
                    throw new IllegalStateException("workspace locked");
                }
                return super.declaredBase(e);
            }
        };
        f.lateReleases = new ArrayList<>();
        f.awaitRestartResult = false;
        f.jobsQuiet = false;
        assertCommittedNotUnknown(call(f, true));
        assertEquals(1, f.lateReleases.size());
        assertFalse(f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);
    }

    @Test
    public void aSetParentThatEndsAfterItsCallKeepsTheProjectsUntilItsRestartIsOver()
    {
        // the wait for setParent timed out and the call answered "unknown"; when the job ends at last it has
        // asked EDT for a restart that no call waits for
        RacyFake f = new RacyFake();
        f.lateReleases = new ArrayList<>();
        f.first = JobOutcome.running(BoundedJob.Outcome.TIMED_OUT);
        String result = call(f, true);
        assertTrue(result, json(result).get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(f.gateClosed);
        assertTrue("nothing is handed over while the job runs", f.lateReleases.isEmpty());
        // EDT reports the job done
        f.unfinished.get(0).run();
        assertEquals(1, f.lateReleases.size());
        assertFalse("the restart the job asked for is still ahead", f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);

        // the restoring job of a compensation, the same
        RacyFake restoring = halfChanged(new RacyFake());
        restoring.lateReleases = new ArrayList<>();
        restoring.second = JobOutcome.running(BoundedJob.Outcome.TIMED_OUT);
        assertCommittedNotUnknown(call(restoring, true));
        restoring.unfinished.get(0).run();
        assertEquals(1, restoring.lateReleases.size());
        assertFalse(restoring.gateClosed);
        restoring.lateReleases.get(0).run();
        assertTrue(restoring.gateClosed);

        // a job that ends within its call is waited for by the call itself: nothing is handed over
        RacyFake inTime = new RacyFake();
        inTime.lateReleases = new ArrayList<>();
        assertTrue(json(call(inTime, true)).get("success").getAsBoolean());
        assertTrue(inTime.lateReleases.isEmpty());
        assertTrue(inTime.gateClosed);
    }

    @Test
    public void aStepThatFailsAfterTheChangeKeepsTheProjectsUntilTheRestartIsOver()
    {
        RacyFake f = new RacyFake()
        {
            @Override
            public boolean awaitDerivedData(String e, long t)
            {
                throw new IllegalStateException("model gone");
            }
        };
        f.lateReleases = new ArrayList<>();
        assertCommittedNotUnknown(call(f, true));
        assertEquals("the call no longer waits for the restart it caused", 1, f.lateReleases.size());
        assertFalse(f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);

        // a failure before EDT was asked for anything hands nothing over
        RacyFake before = new RacyFake()
        {
            @Override
            public byte[] manifestBytes(String e)
            {
                throw new IllegalStateException("disk gone");
            }
        };
        before.lateReleases = new ArrayList<>();
        assertPlainError(call(before, true));
        assertTrue(before.lateReleases.isEmpty());
        assertTrue(before.gateClosed);
    }

    @Test
    public void aHoldThatCannotBeHandedOverIsGivenBackNotLost()
    {
        // every path that hands a hold to the background wait: the late end of a job, a call out of time, a
        // failed step - when the hand-over itself fails the projects must not stay reserved for good
        class Broken extends RacyFake
        {
            @Override
            public void releaseAfterRestart(String e, Collection<String> bases, Runnable release)
            {
                log.add("lateRelease");
                throw new IllegalStateException("no job manager");
            }
        }
        Broken late = new Broken();
        late.first = JobOutcome.running(BoundedJob.Outcome.TIMED_OUT);
        call(late, true);
        assertFalse(late.gateClosed);
        late.unfinished.get(0).run();
        assertTrue(late.log.contains("lateRelease"));
        assertTrue(late.gateClosed);

        Broken outOfTime = new Broken();
        outOfTime.awaitRestartResult = false;
        outOfTime.jobsQuiet = false;
        JsonObject o = json(call(outOfTime, true));
        assertEquals("the answer is not spoiled by it", "pending", o.get("restart").getAsString());
        assertTrue(outOfTime.log.contains("lateRelease"));
        assertTrue(outOfTime.gateClosed);

        Broken failedStep = new Broken()
        {
            @Override
            public boolean awaitDerivedData(String e, long t)
            {
                throw new IllegalStateException("model gone");
            }
        };
        String result = call(failedStep, true);
        assertCommittedNotUnknown(result);
        assertTrue(result, result.contains("model gone"));
        assertTrue(failedStep.gateClosed);

        Broken compensated = halfChanged(new Broken());
        compensated.jobsQuiet = false;
        compensated.restartPending = true;
        assertCommittedNotUnknown(BaseProjectChange.run(new Request(EXT, NEW, true, 0), compensated));
        assertTrue(compensated.log.contains("lateRelease"));
        assertTrue(compensated.gateClosed);
    }

    /** What EDT's manager can raise after it queued the restart: not an Exception, so no "catch" of one sees it. */
    private static final LinkageError LINKAGE = new LinkageError("class version");

    /** An Error leaves the call as it is: no answer is made of it. */
    private static void assertRaisesTheError(Fake f)
    {
        assertSame(LINKAGE, assertThrows(LinkageError.class, () -> call(f, true)));
        assertEquals("the extension is free for the next call", 0, BaseProjectChange.inFlightCount());
    }

    private static void assertKeptUntilTheOneHandOverIsOver(RacyFake f)
    {
        assertEquals("one hold goes to the restart wait", 1, f.lateReleases.size());
        assertFalse("the restart is still ahead", f.gateClosed);
        f.lateReleases.get(0).run();
        assertTrue(f.gateClosed);
    }

    @Test
    public void anErrorOutOfTheManagerAfterItQueuedTheRestartKeepsTheProjects() throws Exception
    {
        // the production job: the manager applies the change (and so has asked EDT for the restart), then raises
        // an Error - BoundedJob rethrows it on the calling thread
        JobFake f = new JobFake();
        f.lateReleases = new ArrayList<>();
        f.preparation = () -> monitor -> {
            f.applies(NEW);
            throw LINKAGE;
        };
        assertRaisesTheError(f);
        await(f.jobEnded);
        assertEquals(1, f.managerCalls.get());
        assertKeptUntilTheOneHandOverIsOver(f);

        // the same through the fake: the evidence says "returned", the Error is on the calling thread
        RacyFake returned = new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                log.add("setParent");
                call.enter();
                call.returned(LINKAGE);
                ended.run();
                throw LINKAGE;
            }
        };
        returned.lateReleases = new ArrayList<>();
        assertRaisesTheError(returned);
        assertKeptUntilTheOneHandOverIsOver(returned);

        // raised while the manager call is still running: the job keeps its hold, and hands it over when it ends
        RacyFake running = new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                log.add("setParent");
                call.enter();
                unfinished.add(ended);
                throw LINKAGE;
            }
        };
        running.lateReleases = new ArrayList<>();
        assertRaisesTheError(running);
        assertTrue("nothing is handed over while the job runs", running.lateReleases.isEmpty());
        assertFalse(running.gateClosed);
        running.unfinished.get(0).run();
        assertKeptUntilTheOneHandOverIsOver(running);

        // raised before the manager was entered: nothing was asked of EDT, the reservation ends with the call
        RacyFake notEntered = new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                log.add("setParent");
                throw LINKAGE;
            }
        };
        notEntered.lateReleases = new ArrayList<>();
        assertRaisesTheError(notEntered);
        assertTrue(notEntered.lateReleases.isEmpty());
        assertTrue(notEntered.gateClosed);
    }

    @Test
    public void anErrorWhileTheCallWaitsForTheRestartKeepsTheProjects()
    {
        // in each wait after the change: the restart, the quiet period, the derived data
        for (String step : List.of("awaitRestart", "awaitJobs", "derived"))
        {
            RacyFake f = new RacyFake();
            f.lateReleases = new ArrayList<>();
            f.duringWait = at -> {
                if (at.equals(step))
                {
                    throw LINKAGE;
                }
            };
            assertRaisesTheError(f);
            assertEquals(step, 1, f.setParentCalls);
            assertKeptUntilTheOneHandOverIsOver(f);
        }

        // out of time, the reservation already handed over, and then an Error: still one hand-over
        RacyFake handedOver = new RacyFake()
        {
            @Override
            public BaseReading declaredBase(String e)
            {
                if (log.contains("awaitJobs"))
                {
                    throw LINKAGE;
                }
                return super.declaredBase(e);
            }
        };
        handedOver.lateReleases = new ArrayList<>();
        handedOver.awaitRestartResult = false;
        handedOver.jobsQuiet = false;
        assertRaisesTheError(handedOver);
        assertKeptUntilTheOneHandOverIsOver(handedOver);

        // after the restart was seen over there is nothing to keep the projects for
        RacyFake over = new RacyFake()
        {
            @Override
            public BaseReading declaredBase(String e)
            {
                if (log.contains("derived"))
                {
                    throw LINKAGE;
                }
                return super.declaredBase(e);
            }
        };
        over.lateReleases = new ArrayList<>();
        assertRaisesTheError(over);
        assertTrue(over.lateReleases.isEmpty());
        assertTrue(over.gateClosed);
    }

    @Test
    public void anErrorInTheCompensationKeepsTheProjects()
    {
        // reading back what the failed manager call left
        RacyFake readBack = new RacyFake()
        {
            @Override
            public BaseReading runtimeBase(String e)
            {
                if (log.contains("setParent"))
                {
                    throw LINKAGE;
                }
                return super.runtimeBase(e);
            }
        };
        readBack.lateReleases = new ArrayList<>();
        readBack.first = JobOutcome.failed("disk full");
        assertRaisesTheError(readBack);
        assertKeptUntilTheOneHandOverIsOver(readBack);

        // the restoring manager call raises it
        RacyFake restoring = halfChanged(new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                if (setParentCalls == 0)
                {
                    super.setParent(e, b, t, call, ended);
                    return;
                }
                setParentCalls++;
                log.add("setParent");
                call.enter();
                call.returned(LINKAGE);
                ended.run();
                throw LINKAGE;
            }
        });
        restoring.lateReleases = new ArrayList<>();
        assertRaisesTheError(restoring);
        assertEquals(2, restoring.setParentCalls);
        assertKeptUntilTheOneHandOverIsOver(restoring);

        // raised while the restoring manager call is still running: the call hands over for the first restart,
        // the restoring job for its own when it ends - the projects are free only after both
        RacyFake stillRestoring = halfChanged(new RacyFake()
        {
            @Override
            public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
            {
                if (setParentCalls == 0)
                {
                    super.setParent(e, b, t, call, ended);
                    return;
                }
                setParentCalls++;
                log.add("setParent");
                call.enter();
                unfinished.add(ended);
                throw LINKAGE;
            }
        });
        stillRestoring.lateReleases = new ArrayList<>();
        assertRaisesTheError(stillRestoring);
        assertEquals(1, stillRestoring.lateReleases.size());
        stillRestoring.lateReleases.get(0).run();
        assertFalse("the restoring job still holds the projects", stillRestoring.gateClosed);
        stillRestoring.unfinished.get(0).run();
        assertEquals(2, stillRestoring.lateReleases.size());
        assertFalse(stillRestoring.gateClosed);
        stillRestoring.lateReleases.get(1).run();
        assertTrue(stillRestoring.gateClosed);

        // the wait of the compensation for its restart
        RacyFake waiting = halfChanged(new RacyFake());
        waiting.lateReleases = new ArrayList<>();
        waiting.duringWait = at -> {
            throw LINKAGE;
        };
        assertRaisesTheError(waiting);
        assertEquals(2, waiting.setParentCalls);
        assertKeptUntilTheOneHandOverIsOver(waiting);
    }

    @Test
    public void anErrorOutOfTheHandOverGivesTheHoldBack() throws Exception
    {
        // the platform's hand-over raises it: the hold comes back, the Error goes on
        class Broken extends RacyFake
        {
            @Override
            public void releaseAfterRestart(String e, Collection<String> bases, Runnable release)
            {
                log.add("lateRelease");
                throw LINKAGE;
            }
        }
        Broken late = new Broken();
        late.first = JobOutcome.running(BoundedJob.Outcome.TIMED_OUT);
        call(late, true);
        assertFalse(late.gateClosed);
        assertSame(LINKAGE, assertThrows(LinkageError.class, () -> late.unfinished.get(0).run()));
        assertTrue(late.gateClosed);

        Broken outOfTime = new Broken();
        outOfTime.awaitRestartResult = false;
        outOfTime.jobsQuiet = false;
        assertRaisesTheError(outOfTime);
        assertTrue(outOfTime.log.contains("lateRelease"));
        assertTrue(outOfTime.gateClosed);

        // the background wait itself: a scheduler that raises an Error leaves nothing waiting
        java.util.concurrent.atomic.AtomicInteger releases = new java.util.concurrent.atomic.AtomicInteger();
        assertSame(LINKAGE, assertThrows(LinkageError.class, () -> RestartJobs.releaseAfterRestart(
            new Fake(), EXT, List.of(OLD, NEW), BUDGET_MS, releases::incrementAndGet, job -> {
                throw LINKAGE;
            })));
        assertEquals(1, releases.get());

        // and a wait that raises one inside its job still ends in the release
        java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        Fake raising = new Fake();
        raising.duringWait = at -> {
            throw LINKAGE;
        };
        RestartJobs.releaseAfterRestart(raising, EXT, List.of(OLD, NEW), BUDGET_MS,
            released::countDown, org.eclipse.core.runtime.jobs.Job::schedule);
        await(released);
        assertTrue("the watch is closed", raising.closed);
    }

    @Test
    public void theBackgroundWaitGivesTheHoldBackOnlyAfterTheRestartAndAlwaysOnce() throws Exception
    {
        // waits for the restart on a watch of its own, then gives the hold back
        Fake f = new Fake();
        java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger releases = new java.util.concurrent.atomic.AtomicInteger();
        boolean[] releasedBeforeTheWait = new boolean[1];
        f.duringWait = step -> releasedBeforeTheWait[0] |= releases.get() > 0;
        RestartJobs.releaseAfterRestart(f, EXT, List.of(OLD, NEW), 1000L, () -> {
            releases.incrementAndGet();
            released.countDown();
        }, org.eclipse.core.runtime.jobs.Job::schedule);
        await(released);
        assertTrue(f.log.toString(), f.log.contains("prepare") && f.log.contains("awaitJobs"));
        assertFalse("the hold must outlast the wait", releasedBeforeTheWait[0]);
        assertFalse("the reservation does not wait for derived data", f.log.contains("derived"));
        assertEquals(Set.of(OLD, NEW), Set.copyOf(f.watchedBases));
        assertTrue("the watch is closed", f.closed);

        // no watch, a watch that cannot be made, a job that cannot be scheduled, a job cancelled in the queue:
        // the hold comes back in every case, once
        Fake noWatch = new Fake();
        noWatch.prepareFails = true;
        Fake brokenWatch = new Fake()
        {
            @Override
            public Restart prepareRestart(String e, Collection<String> bases)
            {
                throw new IllegalStateException("no orchestrator");
            }
        };
        for (Fake platform : List.of(noWatch, brokenWatch))
        {
            java.util.concurrent.CountDownLatch back = new java.util.concurrent.CountDownLatch(1);
            RestartJobs.releaseAfterRestart(platform, EXT, List.of(OLD), 1000L, back::countDown,
                org.eclipse.core.runtime.jobs.Job::schedule);
            await(back);
        }
        java.util.concurrent.atomic.AtomicInteger unscheduled = new java.util.concurrent.atomic.AtomicInteger();
        RestartJobs.releaseAfterRestart(new Fake(), EXT, List.of(OLD), 1000L,
            unscheduled::incrementAndGet, job -> {
                throw new IllegalStateException("Headless EDT is shutting down");
            });
        assertEquals(1, unscheduled.get());
        java.util.concurrent.atomic.AtomicInteger cancelled = new java.util.concurrent.atomic.AtomicInteger();
        Fake neverRun = new Fake();
        RestartJobs.releaseAfterRestart(neverRun, EXT, List.of(OLD), 1000L,
            cancelled::incrementAndGet, job -> {
                job.schedule(60_000L);
                job.cancel();
            });
        assertEquals(1, cancelled.get());
        assertFalse(neverRun.log.contains("prepare"));
        Thread.sleep(50L);
        assertEquals("never twice", 1, releases.get());
    }

    @Test
    public void theBackgroundWaitEndsWhenItsJobIsCancelledAndAnInterruptedWaitDoesNotSpin() throws Exception
    {
        // a restart that stays pending: the wait would sit out its budget, sleeping between its probes
        java.util.concurrent.CountDownLatch waiting = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger quietWaits = new java.util.concurrent.atomic.AtomicInteger();
        Fake f = new Fake()
        {
            @Override
            public Restart prepareRestart(String e, Collection<String> bases)
            {
                Restart watch = super.prepareRestart(e, bases);
                return new Restart()
                {
                    public boolean awaitRestart(long t) { return watch.awaitRestart(t); }
                    public boolean awaitRestartJobs(long t)
                    {
                        quietWaits.incrementAndGet();
                        waiting.countDown();
                        try
                        {
                            Thread.sleep(t);
                        }
                        catch (InterruptedException ex)
                        {
                            Thread.currentThread().interrupt();
                        }
                        return false;
                    }
                    public boolean restartPending() { return true; }
                    public long lifecycleEvents() { return 0; }
                    public boolean hasFailed() { return false; }
                    public String failure() { return null; }
                    public void close() { watch.close(); }
                };
            }
        };
        org.eclipse.core.runtime.jobs.Job[] drain = new org.eclipse.core.runtime.jobs.Job[1];
        java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        long start = System.nanoTime();
        RestartJobs.releaseAfterRestart(f, EXT, List.of(OLD), 60_000L, released::countDown, job -> {
            drain[0] = job;
            job.schedule();
        });
        await(waiting);
        assertEquals("still waiting for the restart", 1L, released.getCount());
        drain[0].cancel();
        await(released);
        drain[0].join();
        assertTrue("the cancel ends the wait, not the budget", (System.nanoTime() - start) / 1_000_000L < 30_000L);
        assertEquals("an interrupted quiet wait ends the waiting instead of being repeated", 1, quietWaits.get());
        assertTrue(f.closed);
    }

    @Test
    public void aBackgroundWaitTheJobManagerNeverRunsGivesTheHoldBackAtItsDeadline() throws Exception
    {
        // the job manager accepts the job and does not run it (it is suspended): neither the job nor its
        // terminal notification will give the hold back, so the budget has to be enforced without them
        Fake f = new Fake();
        java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger releases = new java.util.concurrent.atomic.AtomicInteger();
        org.eclipse.core.runtime.jobs.Job[] queued = new org.eclipse.core.runtime.jobs.Job[1];
        long budgetMs = 1_500L;
        long start = System.nanoTime();
        RestartJobs.releaseAfterRestart(f, EXT, List.of(OLD), budgetMs, () -> {
            releases.incrementAndGet();
            released.countDown();
        }, job -> queued[0] = job);
        assertEquals("kept while the budget lasts", 0, releases.get());
        await(released);
        long waitedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue("not before the budget is spent: " + waitedMs, waitedMs >= budgetMs - 50L);
        assertFalse("the job never ran", f.log.contains("prepare"));

        // the job runs at last: it has nothing left to wait for, and the hold is not given back twice
        queued[0].schedule();
        queued[0].join();
        assertFalse(f.log.contains("prepare"));
        assertEquals(1, releases.get());
    }

    @Test
    public void theBackgroundWaitOutlastsARestartThatFailedWhileAnotherIsAhead() throws Exception
    {
        // a restart job fails and EDT holds one more request for the same projects: the wait has nothing to
        // answer, so the failure does not end it - only the restarts being over does
        java.util.concurrent.atomic.AtomicInteger quietWaits = new java.util.concurrent.atomic.AtomicInteger();
        Fake f = new Fake()
        {
            @Override
            public Restart prepareRestart(String e, Collection<String> bases)
            {
                Restart watch = super.prepareRestart(e, bases);
                return new Restart()
                {
                    public boolean awaitRestart(long t) { return watch.awaitRestart(t); }
                    public boolean awaitRestartJobs(long t)
                    {
                        quietWaits.incrementAndGet();
                        return true;
                    }
                    public boolean restartPending() { return quietWaits.get() < 3; }
                    public long lifecycleEvents() { return 0; }
                    public boolean hasFailed() { return true; }
                    public String failure() { return "restart exploded"; }
                    public void close() { watch.close(); }
                };
            }
        };
        java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        RestartJobs.releaseAfterRestart(f, EXT, List.of(OLD), 60_000L, released::countDown,
            org.eclipse.core.runtime.jobs.Job::schedule);
        await(released);
        assertEquals("waited until nothing was ahead any more", 3, quietWaits.get());
    }

    // ------------------------------------------------- the production setParent job

    private static final long JOB_WAIT_MS = 10_000L;

    /** A wait short enough to time out, long enough for a loaded machine to have started the job. */
    private static final long SHORT_WAIT_MS = 2_000L;

    /** Runs the production job with a manager call that resolves at once; the evidence is the result. */
    private static SetParentCall runJob(String name, long timeoutMs, ParentJobs.ManagerCall manager,
        Runnable ended, BoundedJob.IJobScheduler scheduler)
    {
        SetParentCall call = new SetParentCall();
        ParentJobs.runSetParentJob(name, timeoutMs, () -> manager, call, ended, scheduler);
        return call;
    }

    private static void await(java.util.concurrent.CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(JOB_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    public void aCompletedSetParentJobGivesItsHoldBackBeforeTheCallReturns()
    {
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        SetParentCall done = runJob("test: setParent completes", JOB_WAIT_MS, monitor -> { },
            ended::incrementAndGet, org.eclipse.core.runtime.jobs.Job::schedule);
        assertTrue(done.hasReturned());
        assertFalse(done.failed());
        assertNull(done.failure());
        assertEquals(BoundedJob.Outcome.COMPLETED, done.waitOutcome());
        assertFalse("a call that entered the manager cannot be revoked", done.revoke());
        assertEquals(1, ended.get());

        SetParentCall failed = runJob("test: setParent raises", JOB_WAIT_MS,
            monitor -> { throw new IllegalStateException("disk full"); }, ended::incrementAndGet,
            org.eclipse.core.runtime.jobs.Job::schedule);
        assertTrue(failed.hasReturned());
        assertTrue(failed.failed());
        assertTrue(failed.failure(), failed.failure().contains("disk full"));
        assertEquals(2, ended.get());
    }

    @Test
    public void aTimedOutSetParentJobKeepsItsHoldUntilItReallyEnds() throws Exception
    {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
        SetParentCall call;
        try
        {
            // the manager ignores its monitor, as a platform call that never polls does
            call = runJob("test: setParent outlives its wait", SHORT_WAIT_MS, monitor -> {
                entered.countDown();
                finish.await(60_000L, java.util.concurrent.TimeUnit.MILLISECONDS);
            }, ended::countDown, org.eclipse.core.runtime.jobs.Job::schedule);
            assertEquals(BoundedJob.Outcome.TIMED_OUT, call.waitOutcome());
            assertTrue(entered.await(JOB_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS));
            assertFalse("the manager is running: the call cannot be taken back", call.revoke());
            assertFalse(call.hasReturned());
            assertEquals("the job is still running: its hold must not be given back", 1L, ended.getCount());
        }
        finally
        {
            finish.countDown();
        }
        assertTrue("the hold comes back when the job ends",
            ended.await(JOB_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS));
        assertTrue(call.hasReturned());
        assertFalse(call.failed());
    }

    @Test
    public void aSetParentJobTheJobManagerHoldsBackIsRevokedAndNeverCallsTheManager() throws Exception
    {
        // A scheduler that holds the job back stands for a suspended job manager: the bounded wait answers
        // NOT_RUN at once, and the job runs later. Revoked, it must not call the manager then - so the call
        // is known not to have changed anything, and nothing has to be held for it.
        org.eclipse.core.runtime.jobs.Job[] held = new org.eclipse.core.runtime.jobs.Job[1];
        java.util.concurrent.atomic.AtomicBoolean managerCalled = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        SetParentCall call = runJob("test: setParent runs late", JOB_WAIT_MS, monitor -> managerCalled.set(true),
            ended::incrementAndGet, job -> held[0] = job);
        assertEquals(BoundedJob.Outcome.NOT_RUN, call.waitOutcome());
        assertTrue("not entered, and now never", call.revoke());
        assertFalse(call.hasReturned());
        assertEquals("a revoked job can change nothing: its hold comes back at once", 1, ended.get());

        held[0].schedule();
        held[0].join();
        assertFalse("the late job must not call the manager of a call that was given up", managerCalled.get());
        assertEquals("and gives nothing back twice", 1, ended.get());
    }

    @Test
    public void aSetParentJobThatCouldNotBeScheduledNeverEnteredTheManager()
    {
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean managerCalled = new java.util.concurrent.atomic.AtomicBoolean();
        SetParentCall call = runJob("test: setParent is not scheduled", JOB_WAIT_MS,
            monitor -> managerCalled.set(true), ended::incrementAndGet, job -> {
                throw new IllegalStateException("Headless EDT is shutting down");
            });
        assertTrue("the manager was not entered and never will be", call.revoke());
        assertFalse(call.hasReturned());
        assertFalse(managerCalled.get());
        assertTrue(call.failure(), call.failure().contains("shutting down"));
        assertNull("there was no wait", call.waitOutcome());
        assertEquals("a job that was never scheduled holds nothing", 1, ended.get());
    }

    @Test
    public void aQueuedSetParentJobCancelledBeforeItRanNeverEnteredTheManager()
    {
        // cancelled while still queued: EDT reports it done without having run it
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean managerCalled = new java.util.concurrent.atomic.AtomicBoolean();
        SetParentCall call = runJob("test: setParent is cancelled in the queue", JOB_WAIT_MS,
            monitor -> managerCalled.set(true), ended::incrementAndGet, job -> {
                job.schedule(60_000L);
                job.cancel();
            });
        assertEquals(BoundedJob.Outcome.NOT_RUN, call.waitOutcome());
        assertTrue(call.revoke());
        assertFalse(managerCalled.get());
        assertEquals(1, ended.get());
    }

    @Test
    public void aSetParentJobTheDeadlineCaughtInTheQueueNeverEnteredTheManager() throws Exception
    {
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean managerCalled = new java.util.concurrent.atomic.AtomicBoolean();
        org.eclipse.core.runtime.jobs.Job[] queued = new org.eclipse.core.runtime.jobs.Job[1];
        SetParentCall call = runJob("test: setParent is still queued at the deadline", 200L,
            monitor -> managerCalled.set(true), ended::incrementAndGet, job -> {
                queued[0] = job;
                job.schedule(60_000L);
            });
        assertEquals(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, call.waitOutcome());
        assertTrue(call.revoke());
        assertEquals(1, ended.get());
        queued[0].join();
        assertFalse(managerCalled.get());
    }

    @Test
    public void aPreparationThatFailsNeverEntersTheManager()
    {
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        SetParentCall call = new SetParentCall();
        ParentJobs.runSetParentJob("test: the projects do not resolve", JOB_WAIT_MS, () -> {
            throw new IllegalStateException("EDT has not loaded 'Ext' as an extension");
        }, call, ended::incrementAndGet, org.eclipse.core.runtime.jobs.Job::schedule);
        assertEquals("the job itself ran and ended", BoundedJob.Outcome.COMPLETED, call.waitOutcome());
        assertTrue("but the manager was not called", call.revoke());
        assertFalse(call.hasReturned());
        assertTrue(call.failure(), call.failure().contains("has not loaded"));
        assertEquals(1, ended.get());
    }

    @Test
    public void aManagerCallThatEndsWhileTheWaitGivesUpIsRecordedAsEnded() throws Exception
    {
        // The manager polls its monitor, so the cancel of the timed-out wait is what ends it: the wait says
        // TIMED_OUT, the call itself returned. The evidence, not the wait, is what the caller reads.
        java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
        SetParentCall call = runJob("test: setParent returns on cancel", SHORT_WAIT_MS, monitor -> {
            while (!monitor.isCanceled())
            {
                Thread.sleep(5L);
            }
        }, ended::countDown, org.eclipse.core.runtime.jobs.Job::schedule);
        assertEquals(BoundedJob.Outcome.TIMED_OUT, call.waitOutcome());
        assertTrue(ended.await(JOB_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS));
        assertTrue(call.hasReturned());
        assertFalse(call.failed());
        assertFalse(call.revoke());
    }

    /** A fake whose setParent IS the production job: only the manager call and the scheduler are given. */
    private static class JobFake extends RacyFake
    {
        long waitMs = JOB_WAIT_MS;
        BoundedJob.IJobScheduler scheduler = org.eclipse.core.runtime.jobs.Job::schedule;
        /** The first call; null = a manager call that applies the change. */
        ParentJobs.SetParentPreparation preparation;
        /** The job ends while its wait gives up: setParent returns only once EDT has reported it done. */
        boolean returnsAfterTheJobEnded;
        final java.util.concurrent.atomic.AtomicInteger managerCalls = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.CountDownLatch jobEnded = new java.util.concurrent.CountDownLatch(1);

        @Override
        public void setParent(String e, String b, long t, SetParentCall call, Runnable ended)
        {
            setParentCalls++;
            log.add("setParent");
            ParentJobs.SetParentPreparation prepared = preparation != null ? preparation
                : () -> monitor -> applies(b);
            ParentJobs.runSetParentJob("test: setParent of " + e, waitMs, prepared, call, () -> {
                ended.run();
                jobEnded.countDown();
            }, scheduler);
            if (returnsAfterTheJobEnded)
            {
                await(jobEnded);
            }
        }

        void applies(String base)
        {
            managerCalls.incrementAndGet();
            runtime = base;
            declared = base;
        }
    }

    @Test
    public void aSchedulerThatRefusesTheJobIsAPlainErrorNotAnUnknownOutcome()
    {
        // McpJobs.schedule raises while headless EDT shuts down: BoundedJob runs the completion and rethrows
        // without the job ever having existed for the job manager.
        JobFake f = new JobFake();
        f.scheduler = job -> {
            throw new IllegalStateException("Headless EDT is shutting down");
        };
        String result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("did not start") && result.contains("Headless EDT is shutting down"));
        assertTrue(result, result.contains("Nothing was changed"));
        assertEquals(0, f.managerCalls.get());
        assertEquals("nothing to compensate", 1, f.setParentCalls);
        assertTrue("and nothing left reserved", f.gateClosed);
    }

    @Test
    public void aJobThatFailsBeforeTheManagerIsAPlainErrorAndIsNotCompensated()
    {
        // the project stopped resolving between the checks and the job: the manager was not called, and the
        // project that cannot be read back must not turn that into a "committed" change
        JobFake f = new JobFake();
        f.preparation = () -> {
            f.runtimeUnreadable = "EDT has not loaded the project";
            throw new IllegalStateException("EDT has not loaded 'Ext' or 'NewBase' as an extension and a "
                + "configuration project");
        };
        String result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("did not start") && result.contains("has not loaded"));
        assertEquals(1, f.setParentCalls);
        assertTrue(f.gateClosed);
    }

    @Test
    public void aQueuedJobThatIsCancelledOrGivenUpIsAPlainError() throws Exception
    {
        // cancelled in the queue: NOT_RUN, and EDT has already reported it done
        JobFake f = new JobFake();
        f.scheduler = job -> {
            job.schedule(60_000L);
            job.cancel();
        };
        String result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("did not start") && result.contains("Nothing was changed"));
        assertEquals(0, f.managerCalls.get());
        assertTrue(f.gateClosed);

        // held back by a suspended job manager: NOT_RUN without a terminal notification; revoked, so the late
        // run changes nothing and the answer stays true
        org.eclipse.core.runtime.jobs.Job[] held = new org.eclipse.core.runtime.jobs.Job[1];
        f = new JobFake();
        f.scheduler = job -> held[0] = job;
        result = call(f, true);
        assertPlainError(result);
        assertTrue(f.gateClosed);
        held[0].schedule();
        held[0].join();
        assertEquals("the base is still what the answer said", 0, f.managerCalls.get());
        assertEquals(OLD, f.runtime);

        // still queued when the wait gives up: the cancel keeps it from ever starting
        f = new JobFake();
        f.waitMs = 200L;
        f.scheduler = job -> job.schedule(60_000L);
        result = call(f, true);
        assertPlainError(result);
        assertTrue(result, result.contains("did not start within"));
        assertTrue(f.gateClosed);
        assertEquals(0, f.managerCalls.get());
    }

    @Test
    public void aJobThatEndsWhileItsWaitGivesUpIsReadAsEndedNotAsUnknown()
    {
        // the manager applies the change and returns when its monitor is cancelled, which the timed-out wait does
        JobFake f = new JobFake();
        f.waitMs = SHORT_WAIT_MS;
        f.returnsAfterTheJobEnded = true;
        f.preparation = () -> monitor -> {
            while (!monitor.isCanceled())
            {
                Thread.sleep(5L);
            }
            f.applies(NEW);
        };
        String result = call(f, true);
        JsonObject o = json(result);
        assertTrue(result, o.get("success").getAsBoolean());
        assertEquals("changed", o.get("action").getAsString());
        assertNull(result, o.get("mutationOutcomeUnknown"));

        // the same race with a manager that raises on the cancel and changed nothing: read back, then plain
        JobFake raised = new JobFake();
        raised.waitMs = SHORT_WAIT_MS;
        raised.returnsAfterTheJobEnded = true;
        raised.preparation = () -> monitor -> {
            while (!monitor.isCanceled())
            {
                Thread.sleep(5L);
            }
            throw new org.eclipse.core.runtime.OperationCanceledException("cancelled");
        };
        result = call(raised, true);
        assertPlainError(result);
        assertTrue(result, result.contains("The base project is unchanged"));
        assertEquals(1, raised.setParentCalls);
    }

    @Test
    public void aManagerCallStillRunningIsUnknownAndKeepsTheReservationThroughTheRealJob() throws Exception
    {
        java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);
        JobFake f = new JobFake();
        f.waitMs = SHORT_WAIT_MS;
        f.preparation = () -> monitor -> {
            finish.await(60_000L, java.util.concurrent.TimeUnit.MILLISECONDS);
            f.applies(NEW);
        };
        try
        {
            String result = call(f, true);
            JsonObject o = json(result);
            assertTrue(result, o.get("mutationOutcomeUnknown").getAsBoolean());
            assertNull(result, o.get("mutationCommitted"));
            assertFalse("the manager is still running: the projects stay reserved", f.gateClosed);
        }
        finally
        {
            finish.countDown();
        }
        await(f.jobEnded);
        assertTrue(f.gateClosed);
        assertEquals(NEW, f.runtime);
    }

    // ---- the job of a confirmed change (#1080) ----

    private static String job(BackgroundJobs jobs, Fake f, int waitSeconds)
    {
        return BaseProjectJobs.run(new Request(EXT, NEW, true, BUDGET_MS), f, jobs, waitSeconds);
    }

    /** A fake whose manager call holds the job until the test lets it return. */
    private static class HeldFake extends RacyFake
    {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);

        @Override
        void managerReturns(String base)
        {
            entered.countDown();
            await(finish);
        }
    }

    @Test
    public void aChangeThatEndsInTimeAnswersExactlyAsTheChangeDoes()
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            RacyFake f = new RacyFake();
            JsonObject answer = json(job(jobs, f, 45));
            JsonObject inline = json(call(new RacyFake(), true));

            assertEquals(inline.keySet(), answer.keySet());
            assertEquals("changed", answer.get("action").getAsString());
            assertEquals("completed", answer.get("restart").getAsString());
            assertTrue("the reservation is given back", f.gateClosed);
        }
    }

    @Test
    public void aLongChangeAnswersItsJobIdRefusesASecondCallAndTheJobDeliversTheAnswer()
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            HeldFake f = new HeldFake();
            JsonObject running = json(job(jobs, f, 0));

            assertTrue(running.toString(), running.get("success").getAsBoolean());
            assertEquals("running", running.get("status").getAsString());
            assertFalse("nothing is reported changed yet: " + running, running.has("action"));
            assertTrue(running.toString(), running.get("message").getAsString().contains("get_job_status"));
            String id = running.get("jobId").getAsString();
            await(f.entered);

            Fake second = new Fake();
            String refused = job(jobs, second, 0);
            assertRefused(refused, second.setParentCalls, id, EXT);
            assertEquals("a held extension is not even read", List.of(), second.log);
            assertFalse("the projects stay reserved while the job runs", f.gateClosed);

            f.finish.countDown();
            BackgroundJobs.JobSnapshot done = jobs.await(id, JOB_WAIT_MS);
            assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
            assertEquals("changed", json((String)done.getResult()).get("action").getAsString());
            assertTrue(f.gateClosed);
            assertNull(com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.activeProjectJob(jobs, EXT));
        }
    }

    @Test
    public void aCancelBeforeEdtIsAskedChangesNothing()
    {
        java.util.concurrent.CountDownLatch reserving = new java.util.concurrent.CountDownLatch(1);
        RacyFake f = new RacyFake();
        f.onReserve = () -> {
            reserving.countDown();
            try
            {
                new java.util.concurrent.CountDownLatch(1).await();
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt(); // the cancel
            }
        };
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            String id = json(job(jobs, f, 0)).get("jobId").getAsString();
            await(reserving);

            assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());

            assertEquals(BackgroundJobs.Status.CANCELLED, jobs.await(id, JOB_WAIT_MS).getStatus());
            assertEquals(0, f.setParentCalls);
            assertEquals(OLD, f.runtime);
            assertTrue("the reservation is given back", f.gateClosed);
            assertEquals(0, BaseProjectChange.inFlightCount());
        }
    }

    @Test
    public void aCancelAfterEdtWasAskedIsRefusedAndTheChangeIsReported()
    {
        HeldFake f = new HeldFake();
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            String id = json(job(jobs, f, 0)).get("jobId").getAsString();
            await(f.entered);

            assertEquals(BackgroundJobs.CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());

            f.finish.countDown();
            BackgroundJobs.JobSnapshot done = jobs.await(id, JOB_WAIT_MS);
            assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
            assertEquals(NEW, f.runtime);
        }
    }

    @Test
    public void theAnswerAndTheJobAgreeOnWhetherTheChangeWasCommitted()
    {
        RacyFake committed = new RacyFake();
        committed.restartFailed = true;
        assertJobMarker(committed, "mutationCommitted");

        RacyFake unknown = new RacyFake();
        unknown.first = JobOutcome.running(BoundedJob.Outcome.TIMED_OUT);
        assertJobMarker(unknown, "mutationOutcomeUnknown");

        RacyFake unchanged = new RacyFake();
        unchanged.first = JobOutcome.notEntered(BoundedJob.Outcome.NOT_RUN, null);
        assertJobMarker(unchanged, null);

        // An Error after EDT was asked is not a plain failure either.
        RacyFake raised = new RacyFake()
        {
            @Override
            void managerReturns(String base)
            {
                throw LINKAGE;
            }
        };
        assertJobMarker(raised, "mutationOutcomeUnknown");
    }

    private static void assertJobMarker(RacyFake f, String marker)
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            String[] id = new String[1];
            f.onReserve = () -> id[0] = jobs.running().get(0).getId();
            JsonObject answer = json(job(jobs, f, 45));

            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            for (String key : List.of("mutationCommitted", "mutationOutcomeUnknown"))
            {
                assertEquals(key + " in " + answer, key.equals(marker), answer.has(key));
            }
            BackgroundJobs.JobSnapshot job = jobs.get(id[0]);
            assertEquals(BackgroundJobs.Status.FAILED, job.getStatus());
            assertEquals(marker, job.getErrorMarker());
            assertEquals(answer, json(job.getErrorMessage()));
        }
    }

    @Test
    public void aRefusalAnUnchangedBaseAndAPreviewStartNoJob()
    {
        BackgroundJobs closed = new BackgroundJobs(8, 1);
        closed.close(); // it refuses every job, so an answer proves none was asked for
        Fake refused = new Fake();
        refused.baseRefusal = "Base project 'NewBase' not found";
        assertRefused(job(closed, refused, 45), refused.setParentCalls, "NewBase");

        Fake same = new Fake();
        same.runtime = NEW;
        same.declared = NEW;
        assertEquals("unchanged", json(job(closed, same, 45)).get("action").getAsString());

        String preview = BaseProjectJobs.run(new Request(EXT, NEW, false, BUDGET_MS), new Fake(), closed, 45);
        assertEquals("preview", json(preview).get("action").getAsString());

        Fake f = new Fake();
        JsonObject notStarted = json(job(closed, f, 45));
        assertTrue(notStarted.toString(), notStarted.get("error").getAsString().contains("Nothing ran"));
        assertEquals(0, f.setParentCalls);
    }

    @Test
    public void anInvalidWaitIsRefusedBeforeAnythingIsRead()
    {
        java.util.Map<String, String> params = new java.util.HashMap<>();
        params.put("projectName", EXT);
        params.put("baseProjectName", NEW);
        params.put("waitSeconds", "46");
        String result = new SetExtensionBaseProjectTool().execute(params);
        assertTrue(result, result.contains("waitSeconds") && result.contains("0 to 45"));
    }
}
