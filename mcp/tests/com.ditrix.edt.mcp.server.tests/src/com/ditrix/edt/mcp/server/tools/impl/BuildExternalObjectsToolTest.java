/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.AutoConfirmerArmCounts;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.LaunchDialogDefaults;

/**
 * Ratchet tests for {@link BuildExternalObjectsTool} that exercise tool metadata, the
 * JSON input/output schemas (including schema/execute parameter parity and the
 * lowerCamelCase convention), and the argument/path-validation guards that fire BEFORE
 * any live external-object dump — so they run headless.
 * <p>
 * {@code execute()} validates the required arguments and normalizes {@code outputDir}
 * (a pure {@code java.nio.file} check that rejects a file path) up front, then resolves
 * the project (an unresolved name yields a value-naming "Project not found" error). The
 * real build needs a live workspace + 1C runtime and is covered by the E2E suite.
 */
public class BuildExternalObjectsToolTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    /** The exact set of input parameters {@code execute()} reads. Keep in lockstep with the schema. */
    private static final String[] EXECUTE_PARAMS =
        {"projectName", "objectName", "outputDir", "recordBuildTime", "waitSeconds"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /** The input parameters that are required. */
    private static final String[] REQUIRED_PARAMS = {"projectName", "outputDir"}; //$NON-NLS-1$ //$NON-NLS-2$

    // ==================== Metadata ====================

    @Test
    public void failureMessageCarriesTheFirstReason()
    {
        // A locked infobase failed the build with only "1 failed"; the reason sat in results, which text clients miss.
        List<Map<String, Object>> results = List.of(
            Map.of("name", "Ok", "success", true), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Map.of("name", "PerfLoad", "success", false, "error", "infobase is locked")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals("Built 1 of 2 external object(s) in 12 ms; 1 failed. First failure - PerfLoad: infobase is locked", //$NON-NLS-1$
            BuildExternalObjectsTool.failureMessage(results, 1, 1, 12));
    }

    @Test
    public void testName()
    {
        assertEquals("build_external_objects", new BuildExternalObjectsTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(BuildExternalObjectsTool.NAME, new BuildExternalObjectsTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        // The tool returns a structured object->path payload, so it must be JSON.
        assertEquals(ResponseType.JSON, new BuildExternalObjectsTool().getResponseType());
    }

    @Test
    public void testConnectsToInfobaseIsTrue()
    {
        // #270: the background dump Job connects to the infobase to read external objects
        // back — it must arm the auth-dialog suppressor's activity window.
        assertTrue(new BuildExternalObjectsTool().connectsToInfobase());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new BuildExternalObjectsTool().getDescription();
        assertNotNull(desc);
        assertFalse(desc.isEmpty());
    }

    @Test
    public void testDescriptionPointsToGuide()
    {
        String desc = new BuildExternalObjectsTool().getDescription();
        assertTrue(desc.contains("get_tool_guide('build_external_objects')")); //$NON-NLS-1$
    }

    @Test
    public void testGuideNotEmpty()
    {
        String guide = new BuildExternalObjectsTool().getGuide();
        assertNotNull(guide);
        assertFalse(guide.isEmpty());
    }

    @Test
    public void testGuideNotesGoldenRegeneration()
    {
        // The golden tools_list snapshot must be regenerated on the stand; the guide records this.
        String guide = new BuildExternalObjectsTool().getGuide();
        assertTrue("guide must note the golden snapshot must be regenerated", //$NON-NLS-1$
            guide.toLowerCase().contains("golden")); //$NON-NLS-1$
    }

    // ==================== Input schema ====================

    @Test
    public void testInputSchemaDeclaresAllExecuteParams()
    {
        String schema = new BuildExternalObjectsTool().getInputSchema();
        assertNotNull(schema);
        for (String param : EXECUTE_PARAMS)
        {
            assertTrue("input schema must declare execute() param: " + param, //$NON-NLS-1$
                schema.contains("\"" + param + "\"")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testInputSchemaDeclaresNoExtraParams()
    {
        // Parity (schema -> execute): every property name in the schema must be one execute() reads.
        String schema = new BuildExternalObjectsTool().getInputSchema();
        for (String declared : declaredPropertyNames(schema))
        {
            assertTrue("input schema declares a param execute() does not read: " + declared, //$NON-NLS-1$
                contains(EXECUTE_PARAMS, declared));
        }
    }

    @Test
    public void testRequiredParams()
    {
        String schema = new BuildExternalObjectsTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        assertTrue("schema must declare a required array", requiredIdx >= 0); //$NON-NLS-1$
        String tail = schema.substring(requiredIdx);
        for (String required : REQUIRED_PARAMS)
        {
            assertTrue(required + " must be required", tail.contains("\"" + required + "\"")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        // objectName is optional (omit = build all): it must NOT be in the required array.
        assertFalse("objectName must be optional (omit = build all)", //$NON-NLS-1$
            tail.contains("\"objectName\"")); //$NON-NLS-1$
        // recordBuildTime is optional (default true): it must NOT be in the required array.
        assertFalse("recordBuildTime must be optional (default true)", //$NON-NLS-1$
            tail.contains("\"recordBuildTime\"")); //$NON-NLS-1$
    }

    @Test
    public void testInputSchemaDeclaresRecordBuildTime()
    {
        String schema = new BuildExternalObjectsTool().getInputSchema();
        assertTrue("input schema must declare recordBuildTime", //$NON-NLS-1$
            schema.contains("\"recordBuildTime\"")); //$NON-NLS-1$
    }

    // ==================== recordBuildTime parsing (default true, opt-out) ====================

    @Test
    public void testRecordBuildTimeDefaultsTrueWhenAbsentOrBlank()
    {
        // Absent (null) and blank both keep the #202 behaviour: stamp the build time.
        assertTrue(BuildExternalObjectsTool.parseRecordBuildTime(null));
        assertTrue(BuildExternalObjectsTool.parseRecordBuildTime("")); //$NON-NLS-1$
        assertTrue(BuildExternalObjectsTool.parseRecordBuildTime("   ")); //$NON-NLS-1$
    }

    @Test
    public void testRecordBuildTimeTrueValuesEnableStamping()
    {
        assertTrue(BuildExternalObjectsTool.parseRecordBuildTime("true")); //$NON-NLS-1$
        assertTrue(BuildExternalObjectsTool.parseRecordBuildTime("TRUE")); //$NON-NLS-1$
        assertTrue(BuildExternalObjectsTool.parseRecordBuildTime(" True ")); //$NON-NLS-1$
    }

    @Test
    public void testRecordBuildTimeFalseValuesDisableStamping()
    {
        // false (or any non-true token) opts out of mutating the object's Comment.
        assertFalse(BuildExternalObjectsTool.parseRecordBuildTime("false")); //$NON-NLS-1$
        assertFalse(BuildExternalObjectsTool.parseRecordBuildTime("FALSE")); //$NON-NLS-1$
        assertFalse(BuildExternalObjectsTool.parseRecordBuildTime("0")); //$NON-NLS-1$
        assertFalse(BuildExternalObjectsTool.parseRecordBuildTime("no")); //$NON-NLS-1$
    }

    @Test
    public void testAllParamsLowerCamelCase()
    {
        String schema = new BuildExternalObjectsTool().getInputSchema();
        for (String declared : declaredPropertyNames(schema))
        {
            assertTrue("param must be lowerCamelCase: " + declared, isLowerCamelCase(declared)); //$NON-NLS-1$
        }
    }

    // ==================== Output schema ====================

    @Test
    public void testOutputSchemaShape()
    {
        String schema = new BuildExternalObjectsTool().getOutputSchema();
        assertNotNull(schema);
        assertTrue("outputSchema must declare success", schema.contains("\"success\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare project", schema.contains("\"project\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare outputDir", schema.contains("\"outputDir\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare results", schema.contains("\"results\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare built", schema.contains("\"built\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare failed", schema.contains("\"failed\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare stampExportState", //$NON-NLS-1$
            schema.contains("\"stampExportState\"") && schema.contains("\"UNOBSERVABLE\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must describe stampExportRefused", schema.contains("stampExportRefused")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputSchemaIsPermissive()
    {
        // An outputSchema must stay permissive so a conformant client never rejects a valid payload.
        String schema = new BuildExternalObjectsTool().getOutputSchema();
        assertFalse("outputSchema must not set additionalProperties:false", //$NON-NLS-1$
            schema.replace(" ", "").contains("\"additionalProperties\":false")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    // ==================== Early validation (returns before any live dump) ====================

    @Test
    public void testExecuteMissingProjectNameIsError()
    {
        // No projectName -> required-argument error, returned before any EDT access.
        Map<String, String> params = new HashMap<>();
        params.put("outputDir", "C:/tmp/out"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new BuildExternalObjectsTool().execute(params);
        assertTrue("missing projectName must produce a 'projectName is required' error", //$NON-NLS-1$
            result.contains("projectName is required")); //$NON-NLS-1$
        assertTrue("error payload must be JSON", result.trim().startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testExecuteMissingOutputDirIsError()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyExternalObjects"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new BuildExternalObjectsTool().execute(params);
        assertTrue("missing outputDir must produce an 'outputDir is required' error", //$NON-NLS-1$
            result.contains("outputDir is required. Pass '<root>/<relative path>'")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteOutputDirIsAFileIsError() throws IOException
    {
        // The "exists but is not a directory" guard runs purely on java.nio.file, before any EDT
        // lookup — so it is reachable headless. outputDir is validated first.
        Path tempFile = Files.createTempFile("build-ext-not-a-dir", ".tmp"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "MyExternalObjects"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("outputDir", AllowedRootsFixture.rooted(tempFile)); //$NON-NLS-1$
            String result = new BuildExternalObjectsTool().execute(params);
            assertTrue("a file outputDir must be rejected as not a directory", //$NON-NLS-1$
                result.contains("is not a directory")); //$NON-NLS-1$
            assertTrue("error payload must be JSON", result.trim().startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    public void testExecuteUnknownProjectIsNamedError() throws IOException
    {
        // A non-external (here: nonexistent) project resolves to a value-naming error that names
        // the bad project AND points at the discovery tool — reached after the pure outputDir check,
        // before any live dump.
        Path tempDir = Files.createTempDirectory("build-ext-out"); //$NON-NLS-1$
        try
        {
            String badProject = "NoSuchExternalObjectsProject_" + System.nanoTime(); //$NON-NLS-1$
            Map<String, String> params = new HashMap<>();
            params.put("projectName", badProject); //$NON-NLS-1$
            params.put("outputDir", AllowedRootsFixture.rooted(tempDir)); //$NON-NLS-1$
            String result = new BuildExternalObjectsTool().execute(params);
            assertTrue("error must name the bad project value", result.contains(badProject)); //$NON-NLS-1$
            assertTrue("error payload must be JSON", result.trim().startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("error must indicate failure", result.contains("\"success\":false")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            Files.deleteIfExists(tempDir);
        }
    }

    // ==================== #1080: background job mode (MODEL section 9) ====================

    /** An invalid wait refuses before admission: no resolution, no directory, no native job. */
    @Test
    public void testInvalidWaitRefusesBeforeAnyWork() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            for (String wait : List.of("-1", "46", "0.5", "true", "abc", "2147483648")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            {
                String result = f.call(wait, f.output, null);
                assertTrue(result, result.contains("must be an integer from 0 to 45")); //$NON-NLS-1$
                assertTrue(result, result.contains(wait));
            }
            assertEquals(0, f.prepares.get());
            assertFalse(Files.exists(f.output));
            assertTrue(f.events.isEmpty());
            assertTrue(f.jobs.running().isEmpty());
        }
    }

    /**
     * Finished within the wait: the terminal JSON inline, every object really written, each stamp
     * recorded as a fact, and the activity and arm bracket the whole native build.
     */
    @Test
    public void testDefaultWaitReturnsTheTerminalResultInline() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":2")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"failed\":0")); //$NON-NLS-1$
            assertFalse(result, result.contains("\"jobId\"")); //$NON-NLS-1$
            assertFalse(result, result.contains("notBuilt")); //$NON-NLS-1$
            assertEquals(2, count(result, "\"buildTimeRecorded\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"stampExportState\":\"DRAINED\"")); //$NON-NLS-1$
            assertFalse(result, result.contains("Warning")); //$NON-NLS-1$
            assertTrue(Files.size(f.output.resolve("Proc.epf")) > 0); //$NON-NLS-1$
            assertTrue(Files.size(f.output.resolve("Report.erf")) > 0); //$NON-NLS-1$
            assertEquals(List.of("activityStart", "arm", "schedule", "stamp:Proc", "export:Proc", "dump:Proc", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "stamp:Report", "export:Report", "dump:Report", "exportWait", "nativeEnd", "disarm", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "activityEnd"), f.events()); //$NON-NLS-1$
        }
    }

    /** recordBuildTime=false never enters the stamp transaction and reports no stamp fact. */
    @Test
    public void testRecordBuildTimeFalseNeverStamps() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            String result = f.call(null, f.output, "false"); //$NON-NLS-1$

            assertTrue(result, result.contains("\"success\":true")); //$NON-NLS-1$
            assertFalse(result, result.contains("buildTimeRecorded")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationCommitted")); //$NON-NLS-1$
            assertFalse(result, result.contains("stampExportState")); //$NON-NLS-1$
            assertTrue(f.events().stream().noneMatch(e -> e.startsWith("stamp:") || e.startsWith("export:"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(f.events().contains("exportWait")); //$NON-NLS-1$
            assertTrue(Files.isRegularFile(f.output.resolve("Proc.epf"))); //$NON-NLS-1$
        }
    }

    /**
     * A blocked dump outlives the call, the per-call wait AND the owner budget. Until the dump ends the
     * registry record stays running and the activity and arm stay held; budget expiry only requests a
     * stop between objects. The final result keeps the finished object, the stamp fact, and names the
     * skipped one - never success.
     */
    @Test
    public void testBlockedDumpHoldsJobActivityAndArmUntilNativeEnd() throws Exception
    {
        try (JobFixture f = new JobFixture(300))
        {
            f.blocked = "Proc"; //$NON-NLS-1$
            String pending = f.call("0", f.output, null); //$NON-NLS-1$
            assertTrue(pending, pending.contains("\"success\":true")); //$NON-NLS-1$
            assertTrue(pending, pending.contains("\"status\":\"running\"")); //$NON-NLS-1$
            assertTrue(pending, pending.contains("get_job_status")); //$NON-NLS-1$
            assertFalse(pending, pending.contains("\"built\"")); //$NON-NLS-1$
            String id = jobId(pending);
            assertTrue(f.dumpEntered.await(5, TimeUnit.SECONDS));

            // Well past the 300 ms owner budget and several observation slices.
            assertTrue(f.stopRequested.await(5, TimeUnit.SECONDS));
            Thread.sleep(BuildExternalObjectsTool.OBSERVE_SLICE_MS + 200);
            assertEquals(Status.RUNNING, f.jobs.get(id).getStatus());
            assertFalse(f.events().contains("disarm")); //$NON-NLS-1$
            assertFalse(f.events().contains("activityEnd")); //$NON-NLS-1$
            String running = f.poll(id);
            assertTrue(running, running.startsWith("# Background job: running")); //$NON-NLS-1$
            assertEquals(CancellationOutcome.ALREADY_COMMITTED, f.jobs.cancel(id).getOutcome());

            f.releaseDump.countDown();
            JobSnapshot done = f.done(id);
            String result = String.valueOf(done.getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"mutationCommitted\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"notBuilt\":[\"Report\"]")); //$NON-NLS-1$
            assertTrue(result, result.contains("budget")); //$NON-NLS-1$
            assertTrue(Files.size(f.output.resolve("Proc.epf")) > 0); //$NON-NLS-1$
            assertFalse(Files.exists(f.output.resolve("Report.erf"))); //$NON-NLS-1$
            List<String> events = f.events();
            assertTrue(events.toString(), events.indexOf("nativeEnd") < events.indexOf("disarm")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(events.toString(), events.indexOf("disarm") < events.indexOf("activityEnd")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(f.poll(id).endsWith("\n## Result\n\n" + result)); //$NON-NLS-1$
        }
    }

    /** Cancelled before commit: nothing is created, deleted, stamped or dumped. */
    @Test
    public void testCancelBeforeCommitTouchesNothing() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.holdPrepare = true;
            String pending = f.call("0", f.output, null); //$NON-NLS-1$
            String id = jobId(pending);
            assertTrue(f.preparing.await(5, TimeUnit.SECONDS));
            assertEquals(CancellationOutcome.CANCELLED, f.jobs.cancel(id).getOutcome());
            f.releasePrepare.countDown();
            assertEquals(Status.CANCELLED, f.jobs.await(id, 5000).getStatus());
            Thread.sleep(200);
            assertFalse(Files.exists(f.output));
            assertTrue(f.events().toString(), f.events().isEmpty());
        }
    }

    /** A second start for the same project, or an overlapping output directory, gets the running id. */
    @Test
    public void testDuplicateStartGetsTheRunningJobId() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.blocked = "Proc"; //$NON-NLS-1$
            String id = jobId(f.call("0", f.output, null)); //$NON-NLS-1$
            assertTrue(f.dumpEntered.await(5, TimeUnit.SECONDS));

            String sameProject = f.call("0", f.parent.resolve("other"), null); //$NON-NLS-1$ //$NON-NLS-2$
            String sameDir = f.callProject("0", "OtherProject", f.output.resolve("child/..")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (String refusal : List.of(sameProject, sameDir))
            {
                assertTrue(refusal, refusal.contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(refusal, refusal.contains(id));
                assertTrue(refusal, refusal.contains("no second build")); //$NON-NLS-1$
            }
            f.releaseDump.countDown();
            f.done(id);
            assertEquals(1, f.prepares.get());
        }
    }

    /**
     * One object fails after its stamp committed and leaves a partial file: the build goes on, the
     * result keeps both objects' facts, names the partial file as unverified and reports the commit.
     */
    @Test
    public void testFailedObjectKeepsPartialResultsAndFacts() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            Files.createDirectories(f.output);
            Files.writeString(f.output.resolve("Proc.epf"), "stale"); //$NON-NLS-1$ //$NON-NLS-2$
            f.failing = "Proc"; //$NON-NLS-1$
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"mutationCommitted\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"failed\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"staleOutputDeleted\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"unverifiedOutput\"")); //$NON-NLS-1$
            assertTrue(result, result.contains("First failure - Proc: compile failed")); //$NON-NLS-1$
            assertEquals(2, count(result, "\"buildTimeRecorded\":true")); //$NON-NLS-1$
            assertFalse(result, result.contains("notBuilt")); //$NON-NLS-1$
            assertEquals("partial", Files.readString(f.output.resolve("Proc.epf"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(Files.size(f.output.resolve("Report.erf")) > 0); //$NON-NLS-1$
        }
    }

    /**
     * A fatal failure before the object loop (application lock / server preflight) leaves every target
     * unattempted: they are listed in notBuilt, but the message must not claim a stop was requested.
     */
    @Test
    public void testFatalPreflightDoesNotClaimAStopRequest() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.lockFailure = new IllegalStateException("preflight boom"); //$NON-NLS-1$
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("preflight boom")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"notBuilt\":[\"Proc\",\"Report\"]")); //$NON-NLS-1$
            assertTrue(result, result.contains("Not attempted after the failure")); //$NON-NLS-1$
            assertFalse(result, result.contains("stop was requested")); //$NON-NLS-1$
        }
    }

    /** A scheduling failure leaves nothing entered: a retry-safe no-run, with the arm and activity released. */
    @Test
    public void testSchedulingFailureIsANoRunAndReleases() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.scheduleFailure = new IllegalStateException("job manager is shut down"); //$NON-NLS-1$
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("job manager is shut down")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationCommitted")); //$NON-NLS-1$
            assertEquals(List.of("activityStart", "arm", "schedule", "disarm", "activityEnd"), f.events()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        }
    }

    /** A domain refusal before commit is returned inline, unchanged, and creates no output directory. */
    @Test
    public void testPreCommitRefusalIsInlineAndCreatesNothing() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.refusal = "{\"success\":false,\"error\":\"Project not found: Ext\"}"; //$NON-NLS-1$
            String result = f.call(null, f.output, null);

            assertEquals(f.refusal, result);
            assertFalse(Files.exists(f.output));
            assertTrue(f.events().isEmpty());
        }
    }

    /** Build-all over an empty project stays a clear success with zero counts and no native job. */
    @Test
    public void testEmptyProjectIsANothingToBuildSuccess() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.targets.clear();
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":0")); //$NON-NLS-1$
            assertTrue(result, result.contains("nothing to build")); //$NON-NLS-1$
            assertTrue(f.events().isEmpty());
        }
    }

    /**
     * EDT's dumper returns without writing when its monitor is cancelled. The owner's stop (budget expiry)
     * lands while the first dump runs: that dump still sees an uncancelled monitor and writes its file, and
     * only the next object is skipped.
     */
    @Test
    public void testTheOwnersStopNeverReachesTheDumpInProgress() throws Exception
    {
        try (JobFixture f = new JobFixture(300))
        {
            f.blocked = "Proc"; //$NON-NLS-1$
            f.honouringCancel = "Proc"; //$NON-NLS-1$
            String id = jobId(f.call("0", f.output, null)); //$NON-NLS-1$
            assertTrue(f.dumpEntered.await(5, TimeUnit.SECONDS));
            assertTrue(f.stopRequested.await(5, TimeUnit.SECONDS));
            f.releaseDump.countDown();

            String result = String.valueOf(f.done(id).getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"failed\":0")); //$NON-NLS-1$
            assertTrue(result, result.contains("Proc.epf")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"notBuilt\":[\"Report\"]")); //$NON-NLS-1$
            assertTrue(Files.size(f.output.resolve("Proc.epf")) > 0); //$NON-NLS-1$
        }
    }

    /**
     * A dump that returns without writing is never success: after budget expiry the object is a failure with
     * no path claim, its stale-file deletion is still reported, and the skipped object is named.
     */
    @Test
    public void testADumpThatWroteNothingIsAFailure() throws Exception
    {
        try (JobFixture f = new JobFixture(300))
        {
            Files.createDirectories(f.output);
            Files.writeString(f.output.resolve("Proc.epf"), "stale"); //$NON-NLS-1$ //$NON-NLS-2$
            f.blocked = "Proc"; //$NON-NLS-1$
            f.silent = "Proc"; //$NON-NLS-1$
            String id = jobId(f.call("0", f.output, null)); //$NON-NLS-1$
            assertTrue(f.dumpEntered.await(5, TimeUnit.SECONDS));
            assertTrue(f.stopRequested.await(5, TimeUnit.SECONDS));
            f.releaseDump.countDown();

            String result = String.valueOf(f.done(id).getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":0")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"failed\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("dump returned without writing output")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"staleOutputDeleted\":true")); //$NON-NLS-1$
            assertFalse(result, result.contains("\"path\"")); //$NON-NLS-1$
            assertFalse(result, result.contains("unverifiedOutput")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"notBuilt\":[\"Report\"]")); //$NON-NLS-1$
            assertFalse(Files.exists(f.output.resolve("Proc.epf"))); //$NON-NLS-1$
        }
    }

    /**
     * The object left the model before its stamp transaction: the transaction stamped nothing, so the object
     * carries no stamp fact, is not dumped, and the build goes on with the next one.
     */
    @Test
    public void testAnObjectGoneBeforeItsStampIsNeitherRecordedNorBuilt() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.gone = "Proc"; //$NON-NLS-1$
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"failed\":1")); //$NON-NLS-1$
            assertEquals(1, count(result, "\"buildTimeRecorded\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("Proc: External object 'Proc' is no longer in the model")); //$NON-NLS-1$
            assertFalse(Files.exists(f.output.resolve("Proc.epf"))); //$NON-NLS-1$
            List<String> events = f.events();
            assertFalse(events.toString(), events.contains("export:Proc")); //$NON-NLS-1$
            assertFalse(events.toString(), events.contains("dump:Proc")); //$NON-NLS-1$
            assertTrue(events.toString(), events.contains("dump:Report")); //$NON-NLS-1$
        }
    }

    /** The only object is gone before its stamp: nothing was committed, so no mutation fact and no export wait. */
    @Test
    public void testAGoneOnlyObjectReportsNoMutation() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.targets.remove(1);
            f.gone = "Proc"; //$NON-NLS-1$
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertFalse(result, result.contains("buildTimeRecorded")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationCommitted")); //$NON-NLS-1$
            assertFalse(result, result.contains("stampExportState")); //$NON-NLS-1$
            assertFalse(f.events().contains("exportWait")); //$NON-NLS-1$
        }
    }

    /**
     * The stamped .mdo is not known to be on disk (a refused save task, an export queue that did not drain):
     * the build still reports what it built, and says so with a fact and a warning. The wait runs inside the
     * native job, before its end releases the project.
     */
    @Test
    public void testAnUnconfirmedStampExportIsReported() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.refusedExport = "Report"; //$NON-NLS-1$
            f.exportState = DiskExportState.PENDING;
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":2")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"stampExportState\":\"PENDING\"")); //$NON-NLS-1$
            assertEquals(1, count(result, "\"stampExportRefused\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("EDT refused the .mdo save of [Report]")); //$NON-NLS-1$
            assertTrue(result, result.contains("resync_to_disk")); //$NON-NLS-1$
            List<String> events = f.events();
            assertTrue(events.toString(), events.indexOf("dump:Report") < events.indexOf("exportWait")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(events.toString(), events.indexOf("exportWait") < events.indexOf("nativeEnd")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** An export queue that did not drain is named on its own, with the bounded wait. */
    @Test
    public void testAStampExportThatDidNotDrainIsAWarning() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.exportState = DiskExportState.PENDING;
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":true")); //$NON-NLS-1$
            assertFalse(result, result.contains("stampExportRefused")); //$NON-NLS-1$
            assertTrue(result, result.contains("did not drain within 60 s")); //$NON-NLS-1$
        }
    }

    /**
     * The owner budget runs out while an object is dumping, and the owner's stop has not reached the native
     * monitor yet: the next object boundary reads the budget itself and starts nothing more.
     */
    @Test
    public void testTheBudgetIsCheckedAtEveryObjectBoundary() throws Exception
    {
        try (JobFixture f = new JobFixture(300))
        {
            f.blocked = "Proc"; //$NON-NLS-1$
            f.stopNeverArrives = true;
            String id = jobId(f.call("0", f.output, null)); //$NON-NLS-1$
            assertTrue(f.dumpEntered.await(5, TimeUnit.SECONDS));
            assertTrue(f.stopRequested.await(5, TimeUnit.SECONDS));
            f.releaseDump.countDown();

            String result = String.valueOf(f.done(id).getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"notBuilt\":[\"Report\"]")); //$NON-NLS-1$
            assertTrue(result, result.contains("budget")); //$NON-NLS-1$
            assertFalse(f.events().toString(), f.events().contains("stamp:Report")); //$NON-NLS-1$
            assertFalse(f.events().toString(), f.events().contains("dump:Report")); //$NON-NLS-1$
        }
    }

    /** The owner budget expires before commit: a retry-safe no-run, no output directory, nothing scheduled. */
    @Test
    public void testBudgetExpiryBeforeCommitIsANoRun() throws Exception
    {
        try (JobFixture f = new JobFixture(200))
        {
            f.holdPrepare = true;
            String id = jobId(f.call("0", f.output, null)); //$NON-NLS-1$
            assertTrue(f.preparing.await(5, TimeUnit.SECONDS));
            Thread.sleep(500);
            f.releasePrepare.countDown();

            JobSnapshot ended = f.jobs.await(id, 5000);
            assertEquals(Status.FAILED, ended.getStatus());
            assertTrue(ended.getErrorMessage(), ended.getErrorMessage().contains("budget")); //$NON-NLS-1$
            Thread.sleep(300);
            assertFalse(Files.exists(f.output));
            assertTrue(f.events().toString(), f.events().isEmpty());
        }
    }

    /**
     * An owner interrupt after commit only requests a stop between objects: the wait goes on while the dump
     * runs, and the interrupt is restored only after the native end, before the owner's release.
     */
    @Test
    public void testOwnerInterruptAfterCommitWaitsForTheNativeEnd() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.blocked = "Proc"; //$NON-NLS-1$
            f.noEndListener = true;
            String id = jobId(f.call("0", f.output, null)); //$NON-NLS-1$
            assertTrue(f.dumpEntered.await(5, TimeUnit.SECONDS));
            assertTrue(f.awaiting.await(5, TimeUnit.SECONDS));
            f.owner.interrupt();
            assertTrue(f.stopRequested.await(5, TimeUnit.SECONDS));
            Thread.sleep(BuildExternalObjectsTool.OBSERVE_SLICE_MS + 200);
            assertEquals(Status.RUNNING, f.jobs.get(id).getStatus());
            assertFalse(f.events().contains("disarm")); //$NON-NLS-1$

            f.releaseDump.countDown();
            String result = String.valueOf(f.done(id).getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("interrupted")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"built\":1")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"notBuilt\":[\"Report\"]")); //$NON-NLS-1$
            List<String> events = f.events();
            assertTrue(events.toString(), events.indexOf("nativeEnd") < events.indexOf("disarm")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(events.toString(), events.contains("activityEnd:interrupted")); //$NON-NLS-1$
        }
    }

    /**
     * The owner loses track of a native job that already entered (here with an Error): the answer is a typed
     * unknown outcome, and the arm, the activity and the project/outputDir admission stay held until the
     * native job really ends.
     */
    @Test
    public void testEnteredButUnobservedKeepsEverythingHeldUntilTheNativeEnd() throws Exception
    {
        try (JobFixture f = new JobFixture())
        {
            f.blocked = "Proc"; //$NON-NLS-1$
            f.awaitFailure = new LinkageError("observer lost"); //$NON-NLS-1$
            String result = f.call(null, f.output, null);

            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(result, result.contains("observer lost")); //$NON-NLS-1$
            assertTrue(result, result.contains("stay reserved")); //$NON-NLS-1$
            assertFalse(result, result.contains("notBuilt")); //$NON-NLS-1$
            assertFalse(f.events().contains("disarm")); //$NON-NLS-1$
            assertFalse(f.events().contains("activityEnd")); //$NON-NLS-1$
            String duplicate = f.callProject("0", "OtherProject", f.output); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(duplicate, duplicate.contains("no second build")); //$NON-NLS-1$

            f.awaitFailure = null;
            f.releaseDump.countDown();
            long deadline = System.currentTimeMillis() + 5000;
            while (!f.events().contains("activityEnd") && System.currentTimeMillis() < deadline) //$NON-NLS-1$
            {
                Thread.sleep(20);
            }
            List<String> events = f.events();
            assertTrue(events.toString(), events.indexOf("nativeEnd") < events.indexOf("disarm")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(events.toString(), events.indexOf("disarm") < events.indexOf("activityEnd")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(Files.size(f.output.resolve("Proc.epf")) > 0); //$NON-NLS-1$
            String again = f.callProject("0", "OtherProject", f.output); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(again, again.contains("no second build")); //$NON-NLS-1$
        }
    }

    private static String jobId(String pending)
    {
        Matcher m = Pattern.compile("\"jobId\":\"([^\"]+)\"").matcher(pending); //$NON-NLS-1$
        assertTrue(pending, m.find());
        return m.group(1);
    }

    private static int count(String text, String token)
    {
        return text.split(Pattern.quote(token), -1).length - 1;
    }

    /** The real registry, admission, owner and result rendering; only the EDT boundary is substituted. */
    private static final class JobFixture implements AutoCloseable
    {
        final BackgroundJobs jobs = new BackgroundJobs(20, 2);
        final Path parent = Files.createTempDirectory("build-ext-job"); //$NON-NLS-1$
        final Path output = parent.resolve("out"); //$NON-NLS-1$
        final List<BuildExternalObjectsTool.Target> targets = new ArrayList<>(List.of(
            new BuildExternalObjectsTool.Target(1L, "ExternalDataProcessor.Proc", "Proc", "Proc.epf"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new BuildExternalObjectsTool.Target(2L, "ExternalReport.Report", "Report", "Report.erf"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger prepares = new AtomicInteger();
        final CountDownLatch preparing = new CountDownLatch(1);
        final CountDownLatch releasePrepare = new CountDownLatch(1);
        final CountDownLatch dumpEntered = new CountDownLatch(1);
        final CountDownLatch releaseDump = new CountDownLatch(1);
        final CountDownLatch stopRequested = new CountDownLatch(1);
        final List<Thread> natives = Collections.synchronizedList(new ArrayList<>());
        volatile boolean holdPrepare;
        volatile String blocked;
        volatile String failing;
        volatile String refusal;
        volatile RuntimeException scheduleFailure;
        /** The application lock (or its server preflight) fails before the object loop starts. */
        volatile RuntimeException lockFailure;
        /** Thrown by the owner's wait once the blocked dump entered (the owner loses track of the native job). */
        volatile Throwable awaitFailure;
        /** The native job's end does not release the hold itself: only the owner's release remains. */
        volatile boolean noEndListener;
        /** This object's dump returns without writing when its monitor reports cancelled, as EDT's dumper does. */
        volatile String honouringCancel;
        /** This object's dump returns without writing anything. */
        volatile String silent;
        /** This object is gone from the model when its stamp transaction runs. */
        volatile String gone;
        /** EDT refuses the .mdo save task of this object. */
        volatile String refusedExport;
        /** How the wait for the stamped .mdo export ends. */
        volatile DiskExportState exportState = DiskExportState.DRAINED;
        /** The owner's stop request never reaches the native monitor (a delayed cancellation). */
        volatile boolean stopNeverArrives;
        volatile Thread owner;
        final CountDownLatch awaiting = new CountDownLatch(1);
        final BuildExternalObjectsTool tool;

        JobFixture() throws IOException
        {
            this(30_000);
        }

        JobFixture(long budgetMs) throws IOException
        {
            BackgroundJobAdmission admission = new BackgroundJobAdmission(jobs, BuildExternalObjectsTool.NAME,
                "accepted", budgetMs, null); //$NON-NLS-1$
            IProject project = mock(IProject.class);
            when(project.getName()).thenReturn("Ext"); //$NON-NLS-1$
            EObject object = mock(EObject.class);
            tool = new BuildExternalObjectsTool(admission, new BuildExternalObjectsTool.Support()
            {
                @Override
                BuildExternalObjectsTool.Preparation prepare(String projectName, String objectName)
                {
                    prepares.incrementAndGet();
                    preparing.countDown();
                    if (holdPrepare)
                    {
                        await(releasePrepare);
                    }
                    return refusal != null ? BuildExternalObjectsTool.Preparation.failure(refusal)
                        : BuildExternalObjectsTool.Preparation.ok(project, null, null, targets);
                }

                @Override
                boolean outsideWorkspace(Path dir) { return false; }

                @Override
                void ensureAuthDialogSuppressorInstalled() { }

                @Override
                void markActivityStart() { events.add("activityStart"); } //$NON-NLS-1$

                @Override
                void markActivityEnd()
                {
                    events.add(Thread.currentThread().isInterrupted() ? "activityEnd:interrupted" : "activityEnd"); //$NON-NLS-1$ //$NON-NLS-2$
                }

                @Override
                boolean armLaunchDialogs() { events.add("arm"); return true; } //$NON-NLS-1$

                @Override
                void disarmLaunchDialogs() { events.add("disarm"); } //$NON-NLS-1$

                @Override
                BuildExternalObjectsTool.NativeRun start(String name, Consumer<IProgressMonitor> body,
                    Runnable onEnd)
                {
                    events.add("schedule"); //$NON-NLS-1$
                    if (scheduleFailure != null)
                    {
                        throw scheduleFailure;
                    }
                    NullProgressMonitor monitor = new NullProgressMonitor();
                    Thread thread = new Thread(() -> {
                        body.accept(monitor);
                        events.add("nativeEnd"); //$NON-NLS-1$
                        if (!noEndListener)
                        {
                            onEnd.run();
                        }
                    }, name);
                    natives.add(thread);
                    thread.start();
                    return new BuildExternalObjectsTool.NativeRun()
                    {
                        @Override
                        public boolean awaitEnd(long timeoutMs) throws InterruptedException
                        {
                            owner = Thread.currentThread();
                            awaiting.countDown();
                            Throwable failure = awaitFailure;
                            if (failure != null && dumpEntered.getCount() == 0)
                            {
                                if (failure instanceof Error)
                                {
                                    throw (Error)failure;
                                }
                                throw (RuntimeException)failure;
                            }
                            thread.join(timeoutMs);
                            return !thread.isAlive();
                        }

                        @Override
                        public void requestStop()
                        {
                            if (!stopNeverArrives)
                            {
                                monitor.setCanceled(true);
                            }
                            stopRequested.countDown();
                        }
                    };
                }

                @Override
                void underApplicationLock(IProject p, IProgressMonitor monitor, Runnable loop)
                {
                    RuntimeException failure = lockFailure;
                    if (failure != null)
                    {
                        throw failure;
                    }
                    loop.run();
                }

                @Override
                boolean stampBuildTime(BuildExternalObjectsTool.BuildContext bc, BuildExternalObjectsTool.Target t)
                {
                    events.add("stamp:" + t.name); //$NON-NLS-1$
                    return !t.name.equals(gone);
                }

                @Override
                boolean exportStamp(BuildExternalObjectsTool.BuildContext bc, BuildExternalObjectsTool.Target t)
                {
                    events.add("export:" + t.name); //$NON-NLS-1$
                    return !t.name.equals(refusedExport);
                }

                @Override
                DiskExportState awaitStampExport(BuildExternalObjectsTool.BuildContext bc)
                {
                    events.add("exportWait"); //$NON-NLS-1$
                    return exportState;
                }

                @Override
                EObject resolveObject(BuildExternalObjectsTool.BuildContext bc, BuildExternalObjectsTool.Target t)
                {
                    return object;
                }

                @Override
                void dump(BuildExternalObjectsTool.BuildContext bc, EObject o, Path targetPath, IProgressMonitor m)
                    throws Exception
                {
                    String name = targetPath.getFileName().toString().replaceAll("\\..*$", ""); //$NON-NLS-1$ //$NON-NLS-2$
                    events.add("dump:" + name); //$NON-NLS-1$
                    if (name.equals(blocked))
                    {
                        dumpEntered.countDown();
                        await(releaseDump);
                    }
                    if (name.equals(silent) || (name.equals(honouringCancel) && m.isCanceled()))
                    {
                        return;
                    }
                    if (name.equals(failing))
                    {
                        Files.writeString(targetPath, "partial"); //$NON-NLS-1$
                        throw new IllegalStateException("compile failed"); //$NON-NLS-1$
                    }
                    Files.writeString(targetPath, "compiled " + name); //$NON-NLS-1$
                }
            }, budgetMs);
        }

        String call(String wait, Path dir, String recordBuildTime)
        {
            return call(wait, "Ext", dir, recordBuildTime); //$NON-NLS-1$
        }

        String callProject(String wait, String project, Path dir)
        {
            return call(wait, project, dir, null);
        }

        private String call(String wait, String project, Path dir, String recordBuildTime)
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", project); //$NON-NLS-1$
            params.put("outputDir", AllowedRootsFixture.rooted(dir)); //$NON-NLS-1$
            if (wait != null)
            {
                params.put("waitSeconds", wait); //$NON-NLS-1$
            }
            if (recordBuildTime != null)
            {
                params.put("recordBuildTime", recordBuildTime); //$NON-NLS-1$
            }
            return tool.execute(params);
        }

        List<String> events()
        {
            synchronized (events)
            {
                return new ArrayList<>(events);
            }
        }

        JobSnapshot done(String id)
        {
            JobSnapshot done = jobs.await(id, 5000);
            assertEquals(Status.DONE, done.getStatus());
            return done;
        }

        String poll(String id)
        {
            return new GetJobStatusTool(jobs).execute(Map.of("jobId", id, "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        @Override
        public void close() throws Exception
        {
            releasePrepare.countDown();
            releaseDump.countDown();
            for (Thread thread : natives)
            {
                thread.join(5000);
            }
            jobs.close();
            assertTrue(com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter.deleteQuietly(parent));
        }

        private static void await(CountDownLatch latch)
        {
            try
            {
                assertTrue(latch.await(10, TimeUnit.SECONDS));
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ==================== helpers ====================

    /** Extracts the property names declared under the schema's {@code "properties"} object. */
    private static java.util.List<String> declaredPropertyNames(String schema)
    {
        java.util.List<String> names = new java.util.ArrayList<>();
        int propsIdx = schema.indexOf("\"properties\""); //$NON-NLS-1$
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        if (propsIdx < 0)
        {
            return names;
        }
        // The "properties" object precedes "required" in JsonSchemaBuilder.build(); scope the scan.
        String propsBlock = requiredIdx > propsIdx ? schema.substring(propsIdx, requiredIdx)
            : schema.substring(propsIdx);
        // Each declared property is a key immediately followed by an object opening: "name":{
        Matcher matcher = Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:\\s*\\{").matcher(propsBlock); //$NON-NLS-1$
        // Skip the leading "properties":{ match itself.
        boolean first = true;
        while (matcher.find())
        {
            if (first)
            {
                first = false;
                continue;
            }
            names.add(matcher.group(1));
        }
        return names;
    }

    // ==================== #618: release the auto-confirmer only when it armed ====================

    /**
     * A headless arm is a no-op. Releasing after it anyway would take one count from a concurrent
     * launch that did arm, and that launch's modals would stop being auto-answered.
     */
    @Test
    public void testANoOpArmIsNotReleased()
    {
        List<String> events = new ArrayList<>();
        BuildExternalObjectsTool.NativeHold hold = hold(events);
        hold.armed(false);

        hold.releaseByOwner();

        assertEquals("a no-op arm must not be released", Arrays.asList("activityEnd", "slot"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** An arm that took effect is released exactly once, before the activity and the admission slot. */
    @Test
    public void testAnArmThatTookEffectIsReleasedOnceInOrder()
    {
        List<String> events = new ArrayList<>();
        BuildExternalObjectsTool.NativeHold hold = hold(events);
        hold.armed(true);

        hold.releaseByOwner();
        hold.nativeEnded();

        assertEquals("disarm, then activity end, then the slot - once", //$NON-NLS-1$
            Arrays.asList("disarm", "activityEnd", "slot"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Once handed off, the owner's release does nothing; only the native job's end releases. */
    @Test
    public void testAHandedOffHoldIsReleasedOnlyByTheNativeEnd()
    {
        List<String> events = new ArrayList<>();
        BuildExternalObjectsTool.NativeHold hold = hold(events);
        hold.armed(true);
        hold.handOff();

        hold.releaseByOwner();
        assertTrue(events.toString(), events.isEmpty());
        hold.nativeEnded();

        assertEquals(Arrays.asList("disarm", "activityEnd", "slot"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The production arm hands back what the auto-confirmer reported instead of assuming success:
     * no workbench runs here, so it must report that nothing was armed.
     */
    @Test
    public void testTheProductionArmReportsAHeadlessNoOp()
    {
        assertFalse("the build's arm must report the auto-confirmer's own result",
            BuildExternalObjectsTool.armLaunchDialogs());
    }

    /**
     * The pair {@code runBuild} hands the seam, end to end: the build's own arm is a headless
     * no-op, so its release must leave alone the arms a concurrent launch holds. A pair that
     * assumed its arm succeeded would take one count of each matcher from that launch.
     */
    @Test
    public void testTheBuildLeavesAConcurrentLaunchsArmsAlone()
    {
        int[] before = AutoConfirmerArmCounts.counts();
        AutoConfirmerArmCounts.arm(true, true, true);
        try
        {
            List<String> events = new ArrayList<>();
            BuildExternalObjectsTool.Support production = new BuildExternalObjectsTool.Support();
            BuildExternalObjectsTool.NativeHold hold = new BuildExternalObjectsTool.NativeHold(
                production::disarmLaunchDialogs, () -> events.add("activityEnd"), () -> events.add("slot")); //$NON-NLS-1$ //$NON-NLS-2$
            hold.armed(production.armLaunchDialogs());

            hold.releaseByOwner();

            assertEquals(Arrays.asList("activityEnd", "slot"), events); //$NON-NLS-1$ //$NON-NLS-2$
            assertArrayEquals("the concurrent launch's arms must survive the build's release",
                new int[] { before[0] + 1, before[1] + 1, before[2] + 1 },
                AutoConfirmerArmCounts.counts());
        }
        finally
        {
            // Give back only what the simulated launch still holds.
            int[] after = AutoConfirmerArmCounts.counts();
            LaunchDialogDefaults.disarm(after[0] > before[0], after[1] > before[1],
                after[2] > before[2]);
        }
    }

    /**
     * The build's release gives back every matcher its arm takes when a display is present —
     * update, session and restructure. A release narrower than the arm would leave the rest armed
     * for every later modal of the session.
     */
    @Test
    public void testTheBuildsReleaseGivesBackEveryMatcherItsArmTakes()
    {
        int[] before = AutoConfirmerArmCounts.counts();
        // What armLaunchDialogs() takes when it does arm; headless it cannot, so take it here.
        AutoConfirmerArmCounts.arm(true, true, true);
        try
        {
            BuildExternalObjectsTool.disarmLaunchDialogs();

            assertArrayEquals("the release must give back the update, session and restructure arms",
                before, AutoConfirmerArmCounts.counts());
        }
        finally
        {
            int[] after = AutoConfirmerArmCounts.counts();
            LaunchDialogDefaults.disarm(after[0] > before[0], after[1] > before[1],
                after[2] > before[2]);
        }
    }

    private static BuildExternalObjectsTool.NativeHold hold(List<String> events)
    {
        return new BuildExternalObjectsTool.NativeHold(() -> events.add("disarm"), //$NON-NLS-1$
            () -> events.add("activityEnd"), () -> events.add("slot")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static boolean isLowerCamelCase(String name)
    {
        return name.matches("[a-z][a-zA-Z0-9]*"); //$NON-NLS-1$
    }

    private static boolean contains(String[] array, String value)
    {
        for (String item : array)
        {
            if (item.equals(value))
            {
                return true;
            }
        }
        return false;
    }

    private static CoreException coreExceptionAt(String className, String method)
    {
        CoreException e = new CoreException(new org.eclipse.core.runtime.Status(IStatus.ERROR, "test", "no developing infobase")); //$NON-NLS-1$ //$NON-NLS-2$
        e.setStackTrace(new StackTraceElement[] {new StackTraceElement(className, method, "X.java", 139)}); //$NON-NLS-1$
        return e;
    }

    @Test
    public void noInfobasePreconditionIsRecognisedByTheTopFrame()
    {
        String operator = "com._1c.g5.v8.dt.internal.platform.services.core.dump.AbstractExternalObjectOperator"; //$NON-NLS-1$
        assertTrue(BuildExternalObjectsTool.isNoInfobasePrecondition(coreExceptionAt(operator, "getInfobase"))); //$NON-NLS-1$
    }

    @Test
    public void otherFailuresAreNotTheNoInfobasePrecondition()
    {
        String operator = "com._1c.g5.v8.dt.internal.platform.services.core.dump.AbstractExternalObjectOperator"; //$NON-NLS-1$
        assertFalse(BuildExternalObjectsTool.isNoInfobasePrecondition(coreExceptionAt(operator, "dump"))); //$NON-NLS-1$
        assertFalse(BuildExternalObjectsTool.isNoInfobasePrecondition(coreExceptionAt("some.Other", "getInfobase"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(BuildExternalObjectsTool.isNoInfobasePrecondition(new CoreException(new org.eclipse.core.runtime.Status(IStatus.ERROR, "test", "x")))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(BuildExternalObjectsTool.isNoInfobasePrecondition(
            new IllegalStateException("wrapped", coreExceptionAt(operator, "getInfobase")))); //$NON-NLS-1$ //$NON-NLS-2$
        RuntimeException runtime = new RuntimeException("x"); //$NON-NLS-1$
        runtime.setStackTrace(new StackTraceElement[] {new StackTraceElement(operator, "getInfobase", "X.java", 1)}); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(BuildExternalObjectsTool.isNoInfobasePrecondition(runtime));
        assertFalse(BuildExternalObjectsTool.isNoInfobasePrecondition(null));
    }
}
