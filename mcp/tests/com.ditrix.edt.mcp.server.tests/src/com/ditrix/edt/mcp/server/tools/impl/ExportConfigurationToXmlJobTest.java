// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.exportxml.ExportSupport;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

import static org.junit.Assert.*;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;

import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonExportGate;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.google.gson.JsonParser;

/** Real owner jobs and real file evidence, with only the native EDT boundary substituted. */
public class ExportConfigurationToXmlJobTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    @Test
    public void strictWaitRefusesBeforeSchedulingOrCreatingOutput() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            for (String wait : List.of("-1", "46", "0.5", "true", "abc", "2147483648")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            {
                String result = f.call(wait);
                assertTrue(result, result.contains("must be an integer from 0 to 45")); //$NON-NLS-1$
                assertTrue(result, result.contains(wait));
            }
            assertEquals(0, f.resolutions.get());
            assertEquals(0, f.api.calls.get());
            assertFalse(Files.exists(f.output));
            assertTrue(f.jobs.running().isEmpty());
        }
    }

    @Test
    public void defaultAndMaximumWaitKeepTheTerminalMarkdown() throws Exception
    {
        for (String wait : new String[] {null, "45"}) //$NON-NLS-1$
        {
            try (Fixture f = new Fixture())
            {
                String result = f.call(wait);
                assertTrue(result, result.startsWith("---\ntool: export_configuration_to_xml\nstatus: success")); //$NON-NLS-1$
                assertTrue(result, result.contains("# Configuration exported to XML files")); //$NON-NLS-1$
                String field = result.lines().filter(line -> line.startsWith("outputPath: ")).findFirst().orElseThrow();
                String value = field.substring("outputPath: ".length());
                // Windows paths use a double-quoted YAML scalar with escaped backslashes.
                assertEquals(AllowedRootsFixture.rooted(f.output), value.startsWith("\"")
                    ? JsonParser.parseString(value).getAsString() : value);
                assertFalse(result, result.contains("jobId:")); //$NON-NLS-1$
                assertEquals("<Metadata/>", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    @Test
    public void zeroWaitReturnsIdentityAndPollRetainsTheExactDomainResult() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.api.hold = true;
            String pending = f.call("0"); //$NON-NLS-1$
            String id = jobId(pending);
            assertTrue(f.api.entered.await(5, TimeUnit.SECONDS));
            assertTrue(pending, pending.contains("status: running")); //$NON-NLS-1$
            assertTrue(pending, pending.contains("get_job_status")); //$NON-NLS-1$
            assertTrue(pending, pending.contains("not rolled back")); //$NON-NLS-1$
            assertTrue(pending, pending.contains("unpublished staging is discarded")); //$NON-NLS-1$
            assertTrue(pending, pending.contains("Owner deadline prevents new retry/publication")); //$NON-NLS-1$
            assertFalse(pending, pending.contains("Export and its retry continue")); //$NON-NLS-1$
            String running = f.poll(id, "0"); //$NON-NLS-1$
            assertTrue(running, running.startsWith("# Background job: running")); //$NON-NLS-1$
            assertTrue(running, running.contains(ExportConfigurationToXmlTool.NAME));
            f.api.release.countDown();
            JobSnapshot done = f.done(id);
            String polled = f.poll(id, "0"); //$NON-NLS-1$
            assertTrue(polled, polled.endsWith("\n## Result\n\n" + done.getResult())); //$NON-NLS-1$
            assertTrue(String.valueOf(done.getResult()).contains("status: success")); //$NON-NLS-1$
            assertEquals(1, f.api.calls.get());
            assertTrue(Files.isRegularFile(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
        }
    }

    @Test
    public void concurrentDuplicateAndNormalizedAliasStartOnlyOneExport() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            ExecutorService callers = Executors.newFixedThreadPool(2);
            try
            {
                CountDownLatch start = new CountDownLatch(1);
                Future<String> first = callers.submit(() -> { await(start); return f.call("0"); }); //$NON-NLS-1$
                Future<String> second = callers.submit(() -> { await(start); return f.call("0"); }); //$NON-NLS-1$
                start.countDown();
                String a = first.get(5, TimeUnit.SECONDS);
                String b = second.get(5, TimeUnit.SECONDS);
                String pending = a.startsWith("---") ? a : b; //$NON-NLS-1$
                String refusal = a.startsWith("---") ? b : a; //$NON-NLS-1$
                String id = jobId(pending);
                assertTrue(refusal, refusal.contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(refusal, refusal.contains(id));
                String alias = f.call("0", "Test", f.output.resolve("child/..")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertTrue(alias, alias.contains(id));
                f.releaseResolution.countDown();
                f.done(id);
                assertEquals(1, f.resolutions.get());
                assertEquals(1, f.api.calls.get());
            }
            finally
            {
                callers.shutdownNow();
                assertTrue(callers.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    public void terminalExportRetainsDestinationUntilSlotCallbackReturns() throws Exception
    {
        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        try (Fixture f = new Fixture())
        {
            try
            {
                f.api.hold = true;
                String id = jobId(f.call("0")); //$NON-NLS-1$
                assertTrue(f.api.entered.await(5, TimeUnit.SECONDS));
                Field records = BackgroundJobs.class.getDeclaredField("jobs"); //$NON-NLS-1$
                records.setAccessible(true);
                Object record = ((Map<?, ?>)records.get(f.jobs)).get(id);
                Field callback = record.getClass().getDeclaredField("slotRelease"); //$NON-NLS-1$
                callback.setAccessible(true);
                Field workerField = record.getClass().getDeclaredField("workFuture"); //$NON-NLS-1$
                workerField.setAccessible(true);
                Future<?> worker;
                synchronized (record)
                {
                    Runnable realCallback = (Runnable)callback.get(record);
                    callback.set(record, (Runnable)() -> {
                        callbackEntered.countDown();
                        await(releaseCallback);
                        realCallback.run();
                    });
                    worker = (Future<?>)workerField.get(record);
                }
                f.api.release.countDown();
                assertTrue(callbackEntered.await(5, TimeUnit.SECONDS));
                JobSnapshot terminal = f.jobs.get(id);
                assertEquals(Status.DONE, terminal.getStatus());
                assertFalse(terminal.isClaimed());
                assertTrue(terminal.isSlotHeld());
                String duplicate = f.call("0"); //$NON-NLS-1$
                assertTrue(duplicate, duplicate.contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(duplicate, duplicate.contains(id));
                assertEquals(1, f.api.calls.get());
                releaseCallback.countDown();
                worker.get(5, TimeUnit.SECONDS);
                f.holdResolution = true;
                assertNotEquals(id, jobId(f.call("0"))); //$NON-NLS-1$
            }
            finally
            {
                releaseCallback.countDown();
            }
        }
    }

    @Test
    public void projectAndDestinationExclusionsAreIndependentAcrossToolInstances() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            String first = jobId(f.call("0")); //$NON-NLS-1$
            assertTrue(f.call("0", "Test", f.parent.resolve("other")).contains(first)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(f.call("0", "Other", f.output).contains(first)); //$NON-NLS-1$ //$NON-NLS-2$
            var secondOwner = new BackgroundJobAdmission(f.jobs, ExportConfigurationToXmlTool.NAME,
                "accepted"); //$NON-NLS-1$
            assertFalse(secondOwner.startProject("Other", f.output, p -> failWork()).admitted()); //$NON-NLS-1$
            var revalidation = new com.ditrix.edt.mcp.server.utils.ProjectRevalidationJobs(f.jobs);
            var duplicate = revalidation.start("Test", p -> failWork()); //$NON-NLS-1$
            assertFalse(duplicate.admitted());
            assertEquals(first, duplicate.job().getId());
            f.releaseResolution.countDown();
            f.done(first);
            assertEquals(1, f.resolutions.get());
        }
    }

    private static Object failWork()
    {
        throw new AssertionError("Conflicting work must not start"); //$NON-NLS-1$
    }

    @Test
    public void pendingDoesNotSuppressRetryAndAdmissionCoversItsSettle() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.api.firstNoOp = true;
            f.holdSettle = true;
            String id = jobId(f.call("0")); //$NON-NLS-1$
            assertTrue(f.settling.await(5, TimeUnit.SECONDS));
            assertEquals(1, f.api.calls.get());
            assertTrue(f.call("0").contains(id)); //$NON-NLS-1$
            assertEquals(CancellationOutcome.ALREADY_COMMITTED, f.jobs.cancel(id).getOutcome());
            f.releaseSettle.countDown();
            assertTrue(String.valueOf(f.done(id).getResult()).contains("status: success")); //$NON-NLS-1$
            assertEquals(2, f.api.calls.get());
            assertEquals(1, f.pauses.get());
        }
    }

    @Test
    public void domainErrorIsPreservedInDoneResultWithoutBecomingSuccess() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.api.hold = true;
            f.api.alwaysNoOp = true;
            String id = jobId(f.call("0")); //$NON-NLS-1$
            assertTrue(f.api.entered.await(5, TimeUnit.SECONDS));
            f.api.release.countDown();
            JobSnapshot done = f.done(id);
            String result = String.valueOf(done.getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("attempted twice")); //$NON-NLS-1$
            String message = JsonParser.parseString(result).getAsJsonObject().get("error").getAsString();
            assertTrue(message, message.contains("'" + AllowedRootsFixture.shown(f.output.resolve("Configuration.xml")) + "'"));
            assertTrue(f.poll(id, "0").endsWith("\n## Result\n\n" + result)); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(Files.exists(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
        }
    }

    /** The wait for a comparison ends with a cancellation before EDT is asked for anything. */
    @Test
    public void exportWaitingForAComparisonLaunchCanBeCancelled() throws Exception
    {
        try (Fixture f = new Fixture(); var launch = ComparisonExportGate.shared().enterLaunch(() -> { }))
        {
            String id = jobId(f.call("0")); //$NON-NLS-1$
            awaitProgress(f, id, "Waiting for EDT to finish a comparison"); //$NON-NLS-1$

            assertEquals(CancellationOutcome.CANCELLED, f.jobs.cancel(id).getOutcome());

            f.jobs.close();
            assertEquals(0, f.api.calls.get());
            assertFalse(Files.exists(f.output));
        }
    }

    /** A comparison is let in only after the export has left EDT, and an export frees the gate when it ends. */
    @Test
    public void comparisonLaunchWaitsForAnExportInsideEdt() throws Exception
    {
        ExecutorService launcher = Executors.newSingleThreadExecutor();
        try (Fixture f = new Fixture())
        {
            f.api.hold = true;
            String id = jobId(f.call("0")); //$NON-NLS-1$
            assertTrue(f.api.entered.await(5, TimeUnit.SECONDS));
            CountDownLatch waiting = new CountDownLatch(1);
            Future<Boolean> exportHadLeft = launcher.submit(() -> {
                try (var launch = ComparisonExportGate.shared().enterLaunch(waiting::countDown))
                {
                    return Boolean.valueOf(f.api.finished.getCount() == 0);
                }
            });
            assertTrue("the launch must wait", waiting.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$

            f.api.release.countDown();

            assertTrue(exportHadLeft.get(10, TimeUnit.SECONDS).booleanValue());
            f.done(id);
        }
        finally
        {
            launcher.shutdownNow();
        }
    }

    private static void awaitProgress(Fixture f, String id, String text) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (f.jobs.get(id).getProgress().stream().noneMatch(entry -> entry.getMessage().contains(text)))
        {
            assertTrue(text, System.nanoTime() < deadline);
            Thread.sleep(10);
        }
    }

    @Test
    public void queuedCancellationPreventsResolutionAndExport() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            CountDownLatch release = new CountDownLatch(1);
            try
            {
                f.jobs.start("blocker", Long.MAX_VALUE, "accepted", progress -> { await(release); return null; }); //$NON-NLS-1$ //$NON-NLS-2$
                String id = jobId(f.call("0")); //$NON-NLS-1$
                assertEquals(CancellationOutcome.CANCELLED, f.jobs.cancel(id).getOutcome());
                release.countDown();
                assertEquals(Status.CANCELLED, f.jobs.get(id).getStatus());
                assertEquals(0, f.resolutions.get());
                assertEquals(0, f.api.calls.get());
                assertFalse(Files.exists(f.output));
            }
            finally
            {
                release.countDown();
            }
        }
    }

    @Test
    public void cancelledResolvingOwnerRetainsAdmissionUntilItUnwinds() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            String id = jobId(f.call("0")); //$NON-NLS-1$
            assertTrue(f.resolving.await(5, TimeUnit.SECONDS));
            assertEquals(CancellationOutcome.CANCELLED, f.jobs.cancel(id).getOutcome());
            assertTrue(f.call("0").contains(id)); //$NON-NLS-1$
            assertTrue(f.jobs.get(id).isClaimed());
            f.releaseResolution.countDown();
            f.jobs.close();
            assertNull(f.jobs.get(id));
            assertEquals(0, f.api.calls.get());
            assertFalse(Files.exists(f.output));
        }
    }

    @Test
    public void cancellationAfterHandoffCannotStopFilesOrReleaseAdmission() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.api.hold = true;
            String id = jobId(f.call("0")); //$NON-NLS-1$
            assertTrue(f.api.entered.await(5, TimeUnit.SECONDS));
            assertEquals(CancellationOutcome.ALREADY_COMMITTED, f.jobs.cancel(id).getOutcome());
            assertEquals(Status.RUNNING, f.jobs.get(id).getStatus());
            assertTrue(f.call("0").contains(id)); //$NON-NLS-1$
            f.api.release.countDown();
            assertTrue(String.valueOf(f.done(id).getResult()).contains("status: success")); //$NON-NLS-1$
            assertTrue(Files.isRegularFile(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
        }
    }

    @Test
    public void interruptedRequestReturnsPendingWithoutInterruptingOwner() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.api.hold = true;
            Thread.currentThread().interrupt();
            String pending;
            try
            {
                pending = f.call(null);
                assertTrue(Thread.currentThread().isInterrupted());
            }
            finally
            {
                Thread.interrupted();
            }
            String id = jobId(pending);
            assertTrue(f.api.entered.await(5, TimeUnit.SECONDS));
            f.api.release.countDown();
            assertTrue(String.valueOf(f.done(id).getResult()).contains("status: success")); //$NON-NLS-1$
            assertEquals(1, f.api.calls.get());
        }
    }

    @Test
    public void projectIsRecheckedInOwnerAndRefusalCreatesNoDirectory() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.missingProject = true;
            String result = f.call(null);
            assertTrue(result, result.contains("Project not found: Test. Use list_projects")); //$NON-NLS-1$
            assertEquals(0, f.api.calls.get());
            assertFalse(Files.exists(f.output));
        }
    }

    @Test
    public void fullRegistryRefusesWithoutMutation() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.jobs.close();
            String result = f.call("0"); //$NON-NLS-1$
            assertTrue(result, result.contains("Nothing ran")); //$NON-NLS-1$
            assertTrue(result, result.contains("get_job_status")); //$NON-NLS-1$
            assertEquals(0, f.resolutions.get());
            assertFalse(Files.exists(f.output));
        }
    }

    @Test
    public void blockedNativeCallCannotHoldOwnerBeyondItsBudget() throws Exception
    {
        try (Fixture f = new Fixture(500))
        {
            f.api.hold = true;
            long started = System.nanoTime();
            String id = jobId(f.call("0")); //$NON-NLS-1$
            assertTrue(f.api.entered.await(5, TimeUnit.SECONDS));
            try
            {
                String result = String.valueOf(f.done(id).getResult());
                assertTrue(result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
                assertTrue(result, result.contains("once it returns, unpublished staging is discarded")); //$NON-NLS-1$
                assertTrue(result, result.contains("Revoked work cannot begin retry or publication")); //$NON-NLS-1$
                assertFalse(result, result.contains("Nothing ran")); //$NON-NLS-1$
                assertFalse(Files.exists(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
                assertTrue("owner must return while the native call is held", //$NON-NLS-1$
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3000);
                assertEquals(1, f.api.calls.get());
                assertTrue(f.jobs.get(id).isSlotHeld());
                String duplicate = f.call("0", "Other", f.output); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(duplicate, duplicate.contains(id));
                var revalidation = new com.ditrix.edt.mcp.server.utils.ProjectRevalidationJobs(f.jobs);
                assertFalse(revalidation.start("Test", p -> failWork()).admitted()); //$NON-NLS-1$
            }
            finally
            {
                f.api.release.countDown();
                assertTrue(f.api.finished.await(5, TimeUnit.SECONDS));
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (f.jobs.get(id).isSlotHeld() && System.nanoTime() < deadline)
            {
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            assertFalse(f.jobs.get(id).isSlotHeld());
            assertFalse(Files.exists(f.output));
            // Late file creation cannot rewrite the terminal unknown outcome or trigger a retry.
            assertTrue(String.valueOf(f.jobs.get(id).getResult()).contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
            assertEquals(1, f.api.calls.get());
        }
    }

    private static String jobId(String pending)
    {
        return pending.lines().filter(line -> line.startsWith("jobId: ")) //$NON-NLS-1$
            .map(line -> line.substring("jobId: ".length())).findFirst() //$NON-NLS-1$
            .orElseThrow(() -> new AssertionError(pending));
    }

    private static void await(CountDownLatch latch)
    {
        boolean interrupted = false;
        try
        {
            while (true)
            {
                try
                {
                    assertTrue(latch.await(5, TimeUnit.SECONDS));
                    return;
                }
                catch (InterruptedException e)
                {
                    interrupted = true;
                }
            }
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static final class ExportApi
    {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        boolean hold;
        boolean firstNoOp;
        boolean alwaysNoOp;

        public void exportProject(String projectName, Path output) throws IOException
        {
            int call = calls.incrementAndGet();
            entered.countDown();
            if (hold)
            {
                await(release);
            }
            if (!alwaysNoOp && !(firstNoOp && call == 1))
            {
                Files.writeString(output.resolve("Configuration.xml"), "<Metadata/>"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            finished.countDown();
        }
    }

    private static final class Fixture implements AutoCloseable
    {
        final BackgroundJobs jobs = new BackgroundJobs(20, 1);
        final BackgroundJobAdmission admission;
        final Path parent = Files.createTempDirectory("export-job-probe"); //$NON-NLS-1$
        final Path output = parent.resolve("out"); //$NON-NLS-1$
        final ExportApi api = new ExportApi();
        final AtomicInteger resolutions = new AtomicInteger();
        final AtomicInteger pauses = new AtomicInteger();
        final CountDownLatch resolving = new CountDownLatch(1);
        final CountDownLatch releaseResolution = new CountDownLatch(1);
        final CountDownLatch settling = new CountDownLatch(1);
        final CountDownLatch releaseSettle = new CountDownLatch(1);
        boolean holdResolution;
        boolean holdSettle;
        boolean missingProject;
        final ExportConfigurationToXmlTool tool;

        Fixture() throws IOException
        {
            this(30_000);
        }

        Fixture(long budgetMs) throws IOException
        {
            admission = new BackgroundJobAdmission(jobs, ExportConfigurationToXmlTool.NAME,
                "accepted", budgetMs, null); //$NON-NLS-1$
            tool = new ExportConfigurationToXmlTool(admission, new ExportSupport()
            {
                @Override
                protected boolean requireProject(String name)
                {
                    resolutions.incrementAndGet();
                    resolving.countDown();
                    if (holdResolution)
                    {
                        await(releaseResolution);
                    }
                    if (missingProject)
                    {
                        throw new IllegalArgumentException("Project not found: Test. Use list_projects."); //$NON-NLS-1$
                    }
                    return false;
                }

                @Override
                protected Object exportApi() { return api; }

                @Override
                protected boolean outsideWorkspace(Path path) { return false; }

                @Override
                protected Path protectedOverlap(Path path) { return WorkspacePaths.protectedOverlap(path, List.of(), null); }
            }, (name, budget) -> {
                assertEquals(20_000L, budget.longValue());
                settling.countDown();
                if (holdSettle)
                {
                    await(releaseSettle);
                }
                return List.of();
            }, ms -> {
                assertEquals(750L, ms);
                pauses.incrementAndGet();
                return true;
            });
        }

        String call(String wait) { return call(wait, "Test", output); } //$NON-NLS-1$

        String call(String wait, String project, Path destination)
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", project); //$NON-NLS-1$
            params.put("outputPath", AllowedRootsFixture.rooted(destination)); //$NON-NLS-1$
            if (wait != null)
            {
                params.put("waitSeconds", wait); //$NON-NLS-1$
            }
            return tool.execute(params);
        }

        JobSnapshot done(String id)
        {
            JobSnapshot done = jobs.await(id, 5000);
            assertEquals(Status.DONE, done.getStatus());
            return done;
        }

        String poll(String id, String wait)
        {
            return new GetJobStatusTool(jobs).execute(Map.of("jobId", id, "waitSeconds", wait)); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        public void close()
        {
            releaseResolution.countDown();
            releaseSettle.countDown();
            api.release.countDown();
            jobs.close();
            assertTrue(BinaryToXmlConverter.deleteQuietly(parent));
        }
    }
}
