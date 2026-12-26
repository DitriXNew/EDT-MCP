/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.IImportLifecycle;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.IImportRunner;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.ImportClaim;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.StartOutcome;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.StartPhase;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Issue #1080: {@code import_configuration_from_xml} runs as a background job. Everything is
 * driven through the {@code executeWith} seam on an isolated registry, with latch-controlled
 * runners instead of sleeps.
 */
public class ImportConfigurationFromXmlJobTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    private static final long SANE_WAIT_MS = 30_000;
    private static final long AMPLE_START_BUDGET_MS = 30_000L;
    private static final long SHORT_START_BUDGET_MS = 100L;
    private static final Pattern JOB_ID = Pattern.compile("jobId=\"([^\"]+)\"");

    private BackgroundJobs jobs;
    private Path dump;
    private String projectName;
    private final Map<String, String> params = new HashMap<>();
    private final ControlledRunner runner = new ControlledRunner();
    private final FakeLifecycle lifecycle = new FakeLifecycle();
    private CountDownLatch blockerRelease;

    @Before
    public void setUp() throws Exception
    {
        jobs = new BackgroundJobs(20, 2);
        dump = Files.createTempDirectory("import-xml-1080-");
        Files.writeString(dump.resolve("Configuration.xml"),
            "<MetaDataObject xmlns=\"http://v8.1c.ru/8.3/MDClasses\"><Configuration><Properties>"
                + "</Properties></Configuration></MetaDataObject>", StandardCharsets.UTF_8);
        projectName = "ZZImport1080" + UUID.randomUUID().toString().replace("-", "");
        params.put("importPath", AllowedRootsFixture.rooted(dump));
        params.put("projectName", projectName);
        params.put("waitSeconds", "0");
    }

    @After
    public void tearDown() throws Exception
    {
        runner.release.countDown();
        lifecycle.releaseRefresh();
        if (blockerRelease != null)
        {
            blockerRelease.countDown();
        }
        jobs.close();
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (project.exists())
        {
            project.delete(true, true, new NullProgressMonitor());
        }
        ImportConfigurationFromXmlTool.releaseImport(projectName);
        assertTrue("remove the scratch dump", BinaryToXmlConverter.deleteQuietly(dump));
    }

    // ==================== waitSeconds ====================

    @Test
    public void invalidWaitSecondsIsRefusedBeforeAnyClaimOrImport()
    {
        for (String bad : new String[] { "-1", "46", "1.5", "99999999999", "x" })
        {
            params.put("waitSeconds", bad);
            String answer = execute();
            JsonObject error = JsonParser.parseString(answer).getAsJsonObject();
            assertFalse(answer, error.get("success").getAsBoolean());
            assertTrue(answer, answer.contains("waitSeconds must be an integer from 0 to 45"));
            assertNull("no claim for '" + bad + "'", ImportConfigurationFromXmlTool.importClaimedAt(projectName));
            assertEquals("no API resolution for '" + bad + "'", 0, runner.apiChecks.get());
            assertTrue("no job for '" + bad + "'", jobs.running().isEmpty());
        }
    }

    @Test
    public void waitSecondsDefaultsTo20AndAccepts0And45() throws Exception
    {
        assertEquals(20, ImportConfigurationFromXmlTool.DEFAULT_WAIT_SECONDS);
        assertEquals(45, ImportConfigurationFromXmlTool.MAX_WAIT_SECONDS);
        String described = new ImportConfigurationFromXmlTool().getInputSchema();
        assertTrue(described, described.contains("defaults to 20, accepts 0 to 45"));

        // 0 answers at once, and the default (no parameter) waits for a fast import to finish.
        runner.block = true;
        String pending = execute();
        assertTrue(pending, pending.startsWith("**Pending:**"));
        runner.release.countDown();
        awaitJob(jobId(pending));
        ImportConfigurationFromXmlTool.releaseImport(projectName);

        params.remove("waitSeconds");
        params.put("projectName", projectName + "B");
        String inline = execute();
        assertTrue("a fast import answers inline without a waitSeconds: " + inline,
            inline.contains("status: success"));
        params.put("waitSeconds", "45");
        params.put("projectName", projectName + "C");
        assertTrue(execute().contains("status: success"));
    }

    // ==================== Pending answer and the claim ====================

    @Test
    public void blockedImportAnswersPendingWithJobIdAndKeepsTheClaim() throws Exception
    {
        runner.block = true;
        String answer = execute();
        assertTrue(answer, answer.startsWith("**Pending:**"));
        String id = jobId(answer);
        assertTrue("must say not to call again: " + answer,
            answer.contains("do not call import_configuration_from_xml again"));
        assertTrue(runner.entered.await(SANE_WAIT_MS, TimeUnit.MILLISECONDS));
        ImportClaim claim = ImportConfigurationFromXmlTool.importClaimedAt(projectName);
        assertNotNull("the claim is held while the import runs", claim);
        assertEquals("the claim records the job", id, claim.jobId());
        assertEquals(Status.RUNNING, jobs.get(id).getStatus());
        runner.release.countDown();
        assertEquals(Status.DONE, awaitJob(id).getStatus());
    }

    @Test
    public void fastImportAnswersInlineByteForByteAsBefore() throws Exception
    {
        params.put("waitSeconds", "45");
        String answer = execute();
        String expected = ImportConfigurationFromXmlTool.renderImportAnswer(projectName,
            dump.toAbsolutePath().normalize(),
            WorkspacePaths.isOutsideWorkspace(dump.toAbsolutePath().normalize()), new StartOutcome(StartPhase.STARTED, null),
            AMPLE_START_BUDGET_MS, null, com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter.dumpKind(dump));
        assertEquals(expected, answer);
        assertFalse(answer, answer.contains("Pending"));
        assertNull("the claim is gone when the answer is", ImportConfigurationFromXmlTool.importClaimedAt(projectName));
    }

    @Test
    public void duplicateImportNamesTheRunningJobAndImportsOnce() throws Exception
    {
        runner.block = true;
        String first = execute();
        String id = jobId(first);
        assertTrue(runner.entered.await(SANE_WAIT_MS, TimeUnit.MILLISECONDS));

        String second = execute();
        assertTrue("a duplicate is refused: " + second, second.contains("is already in progress"));
        assertTrue("and names the running job: " + second, second.contains(id));
        // The neighbor tool refuses through the same claim and the same text.
        ImportClaim claim = ImportConfigurationFromXmlTool.tryClaimImport(projectName);
        assertNotNull(claim);
        assertTrue(ImportConfigurationFromXmlTool.importInProgressMessage(projectName, claim).contains(id));
        runner.release.countDown();
        awaitJob(id);
        assertEquals("the import ran once", 1, runner.runs.get());
    }

    @Test
    public void claimIsHeldUntilTheWorkerEndsNotUntilTheJobIdIsReturned() throws Exception
    {
        runner.block = true;
        String answer = execute();
        String id = jobId(answer);
        assertNotNull("the answer is out, the claim is still held",
            ImportConfigurationFromXmlTool.importClaimedAt(projectName));
        runner.release.countDown();
        assertEquals(Status.DONE, awaitJob(id).getStatus());
        assertNull("the claim is released before the job reads as finished",
            ImportConfigurationFromXmlTool.importClaimedAt(projectName));
    }

    // ==================== Cancel ====================

    @Test
    public void cancelWhileQueuedNeverReachesTheRunnerAndFreesTheName() throws Exception
    {
        occupyWorkers();
        String answer = execute();
        String id = jobId(answer);
        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        assertEquals(Status.CANCELLED, jobs.get(id).getStatus());
        assertNull("a cancelled queued job leaves no live claim",
            ImportConfigurationFromXmlTool.importClaimedAt(projectName));
        blockerRelease.countDown();
        jobs.close();
        assertEquals("the runner was never reached", 0, runner.apiChecks.get());
        assertEquals(0, runner.runs.get());
        assertFalse(ResourcesPlugin.getWorkspace().getRoot().getProject(projectName).exists());
    }

    @Test
    public void cancelAfterCommitIsAlreadyCommittedAndTheImportContinues() throws Exception
    {
        runner.block = true;
        String id = jobId(execute());
        assertTrue(runner.entered.await(SANE_WAIT_MS, TimeUnit.MILLISECONDS));
        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        assertEquals(Status.RUNNING, jobs.get(id).getStatus());
        runner.release.countDown();
        assertEquals(Status.DONE, awaitJob(id).getStatus());
        assertEquals(1, runner.runs.get());
    }

    // ==================== Before commit ====================

    @Test
    public void budgetExpiryBeforeCommitIsARetrySafeNoRun() throws Exception
    {
        occupyWorkers();
        params.put("waitSeconds", "20");
        String answer = ImportConfigurationFromXmlTool.executeWith(params, runner, lifecycle,
            AMPLE_START_BUDGET_MS, jobs, 300L);
        JsonObject error = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(answer, error.get("success").getAsBoolean());
        assertTrue(answer, answer.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(answer, error.has("mutationCommitted"));
        assertFalse(answer, error.has("mutationOutcomeUnknown"));
        blockerRelease.countDown();
        jobs.close();
        assertEquals("the expired job never ran", 0, runner.runs.get());
    }

    @Test
    public void projectAppearingWhileQueuedIsRefusedWithoutImport() throws Exception
    {
        occupyWorkers();
        String id = jobId(execute());
        IProject appeared = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        appeared.create(new NullProgressMonitor());
        blockerRelease.countDown();
        JobSnapshot done = awaitJob(id);
        assertEquals(Status.FAILED, done.getStatus());
        assertTrue(done.getErrorMessage(), done.getErrorMessage().contains("Project already exists in workspace"));
        assertNull("a refusal before the commit carries no marker", done.getErrorMarker());
        assertEquals("the import never ran", 0, runner.runs.get());
    }

    @Test
    public void dumpEmptiedWhileQueuedIsRefusedBeforeImport() throws Exception
    {
        occupyWorkers();
        String id = jobId(execute());
        Files.delete(dump.resolve("Configuration.xml"));
        blockerRelease.countDown();
        JobSnapshot done = awaitJob(id);
        assertEquals(Status.FAILED, done.getStatus());
        assertTrue(done.getErrorMessage(), done.getErrorMessage().contains(
            "importPath holds neither Configuration.xml nor an external-object XML file directly in it"));
        assertTrue(done.getErrorMessage(), done.getErrorMessage().contains("Pass the folder that holds Configuration.xml"));
        assertNull(done.getErrorMarker());
        assertEquals(0, runner.runs.get());
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(projectName));
    }

    @Test
    public void aDumpReplacedWhileQueuedIsNamedAsItIsWhenImported() throws Exception
    {
        occupyWorkers();
        String id = jobId(execute());
        Files.delete(dump.resolve("Configuration.xml"));
        Files.writeString(dump.resolve("Proc.xml"), "<MetaDataObject/>", StandardCharsets.UTF_8);
        blockerRelease.countDown();
        JobSnapshot done = awaitJob(id);
        assertEquals(done.getErrorMessage(), Status.DONE, done.getStatus());
        String answer = String.valueOf(done.getResult());
        assertTrue(answer, answer.contains("\ndumpKind: externalObjects\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("# External objects imported from XML files")); //$NON-NLS-1$
        assertEquals("the import ran once", 1, runner.runs.get());
    }

    @Test
    public void registryRejectionFreesTheClaimAndRunsNothing()
    {
        jobs.close();
        String answer = execute();
        assertTrue(answer, answer.contains("background-job registry"));
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(projectName));
        assertEquals(0, runner.apiChecks.get());
    }

    // ==================== Failures after the import was entered ====================

    @Test
    public void runnerFailureAfterEntryPublishesUnknownMarker() throws Exception
    {
        runner.failure = new IllegalStateException("importer exploded");
        runner.block = true;
        String id = jobId(executeWithWait("0"));
        runner.release.countDown();
        JobSnapshot done = awaitJob(id);
        assertEquals(Status.FAILED, done.getStatus());
        assertEquals("mutationOutcomeUnknown", done.getErrorMarker());
        assertTrue(done.getErrorMessage(), done.getErrorMessage().contains("importer exploded"));

        params.put("projectName", projectName + "D");
        params.put("waitSeconds", "45");
        String inline = execute();
        assertTrue("the inline answer carries the same marker: " + inline,
            JsonParser.parseString(inline).getAsJsonObject().get("mutationOutcomeUnknown").getAsBoolean());
    }

    @Test
    public void runnerReturnWithoutProjectPublishesCommittedMarker() throws Exception
    {
        lifecycle.projectExists = false;
        params.put("waitSeconds", "45");
        String answer = execute();
        JsonObject error = JsonParser.parseString(answer).getAsJsonObject();
        assertTrue(answer, error.get("mutationCommitted").getAsBoolean());
        assertTrue(answer, answer.contains("returned without an error"));
    }

    @Test
    public void startPhasesSurviveTheJob() throws Exception
    {
        params.put("waitSeconds", "45");

        lifecycle.refreshFailure = new CoreException(org.eclipse.core.runtime.Status.error("refresh broke"));
        assertCommittedFailure(execute(), "workspace refresh failed");
        lifecycle.refreshFailure = null;

        params.put("projectName", projectName + "E");
        // A start is requested only for a project EDT has not started yet.
        lifecycle.started = false;
        lifecycle.startFailure = new IllegalStateException("start broke");
        assertCommittedFailure(execute(), "could not be asked to start it");
        lifecycle.startFailure = null;
        lifecycle.started = true;

        // Budget runs out: the project is imported, the start still runs - a success, not a failure.
        params.put("projectName", projectName + "F");
        lifecycle.started = false;
        String issued = ImportConfigurationFromXmlTool.executeWith(params, runner, lifecycle,
            SHORT_START_BUDGET_MS, jobs);
        assertTrue(issued, issued.contains("state: importing"));
        assertFalse(issued, issued.contains("\"success\""));

        params.put("projectName", projectName + "G");
        lifecycle.blockRefreshUntilReleased();
        String refreshing = ImportConfigurationFromXmlTool.executeWith(params, runner, lifecycle,
            SHORT_START_BUDGET_MS, jobs);
        assertTrue(refreshing, refreshing.contains("state: importing"));
        lifecycle.releaseRefresh();
    }

    // ==================== Helpers ====================

    private void assertCommittedFailure(String answer, String fragment)
    {
        JsonObject error = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(answer, error.get("success").getAsBoolean());
        assertTrue(answer, error.get("mutationCommitted").getAsBoolean());
        assertTrue(answer, answer.contains(fragment));
    }

    private String execute()
    {
        return ImportConfigurationFromXmlTool.executeWith(params, runner, lifecycle,
            AMPLE_START_BUDGET_MS, jobs);
    }

    private String executeWithWait(String wait)
    {
        params.put("waitSeconds", wait);
        return execute();
    }

    private static String jobId(String pending)
    {
        Matcher matcher = JOB_ID.matcher(pending);
        assertTrue("a pending answer names its job: " + pending, matcher.find());
        return matcher.group(1);
    }

    private JobSnapshot awaitJob(String id)
    {
        JobSnapshot job = jobs.await(id, SANE_WAIT_MS);
        assertNotNull(job);
        assertTrue("the job must have ended: " + job.getStatus(), job.getStatus() != Status.RUNNING);
        return job;
    }

    /** Keeps both workers of the registry busy, so the next job waits in the queue. */
    private void occupyWorkers() throws Exception
    {
        blockerRelease = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(2);
        for (int i = 0; i < 2; i++)
        {
            jobs.start("blocker", 60_000L, "blocker", progress -> {
                started.countDown();
                blockerRelease.await(SANE_WAIT_MS, TimeUnit.MILLISECONDS);
                return "done";
            });
        }
        assertTrue(started.await(SANE_WAIT_MS, TimeUnit.MILLISECONDS));
    }

    /** An import that parks inside the CLI call when asked to, and counts what reached it. */
    private static final class ControlledRunner implements IImportRunner
    {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger apiChecks = new AtomicInteger();
        final AtomicInteger runs = new AtomicInteger();
        volatile boolean block;
        volatile RuntimeException failure;

        @Override
        public Object importApi()
        {
            apiChecks.incrementAndGet();
            return this;
        }

        @Override
        public void runImport(Object api, Path importPath, String projectName, Path location, String platformVersion,
            String baseProjectName) throws InterruptedException
        {
            runs.incrementAndGet();
            entered.countDown();
            if (block)
            {
                assertTrue("the blocked import must be released by the test",
                    release.await(SANE_WAIT_MS, TimeUnit.MILLISECONDS));
            }
            if (failure != null)
            {
                throw failure;
            }
        }
    }

    /** A lifecycle that answers as configured; a started project by default. */
    private static final class FakeLifecycle implements IImportLifecycle
    {
        volatile boolean projectExists = true;
        volatile boolean started = true;
        volatile CoreException refreshFailure;
        volatile RuntimeException startFailure;
        private volatile CountDownLatch refreshRelease;

        void blockRefreshUntilReleased()
        {
            refreshRelease = new CountDownLatch(1);
        }

        void releaseRefresh()
        {
            CountDownLatch latch = refreshRelease;
            if (latch != null)
            {
                latch.countDown();
            }
        }

        @Override
        public boolean projectExists(IProject project)
        {
            return projectExists;
        }

        @Override
        public void refreshLocal(IProject project, IProgressMonitor monitor) throws CoreException
        {
            CountDownLatch latch = refreshRelease;
            if (latch != null)
            {
                try
                {
                    latch.await(SANE_WAIT_MS, TimeUnit.MILLISECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
            if (refreshFailure != null)
            {
                throw refreshFailure;
            }
        }

        @Override
        public void permitImport(IProject project)
        {
            // The recovery path: nothing here needs it.
        }

        @Override
        public boolean isStarted(IProject project)
        {
            return started;
        }

        @Override
        public void startWorkspaceProjects(Collection<WorkspaceProjectStartRequest> requests,
            IProgressMonitor monitor)
        {
            if (startFailure != null)
            {
                throw startFailure;
            }
        }

        @Override
        public boolean hasDtProject(IProject project)
        {
            return started;
        }
    }
}
