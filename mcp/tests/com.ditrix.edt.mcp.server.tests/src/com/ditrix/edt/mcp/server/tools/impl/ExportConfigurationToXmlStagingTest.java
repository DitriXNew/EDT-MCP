// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;

/** Files are published as a directory, and abandoned owners cannot publish late staging results. */
public class ExportConfigurationToXmlStagingTest
{
    @Test
    public void newDestinationUsesNormalDirectoryPermissions() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            org.junit.Assume.assumeTrue(Files.getFileStore(f.parent).supportsFileAttributeView("posix")); //$NON-NLS-1$
            Path ordinary = Files.createDirectory(f.parent.resolve("ordinary")); //$NON-NLS-1$
            var expected = Files.getPosixFilePermissions(ordinary);
            String result = f.done(f.call());
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals(expected, Files.getPosixFilePermissions(f.output));
        }
    }

    @Test
    public void replacementPreservesExistingPosixAccess() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            org.junit.Assume.assumeTrue(Files.getFileStore(f.parent).supportsFileAttributeView("posix")); //$NON-NLS-1$
            f.seedPrevious();
            var permissions = PosixFilePermissions.fromString("rwxr-x---"); //$NON-NLS-1$
            Files.setPosixFilePermissions(f.output, permissions);
            var before = Files.readAttributes(f.output, java.nio.file.attribute.PosixFileAttributes.class);
            String result = f.done(f.call());
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            var after = Files.readAttributes(f.output, java.nio.file.attribute.PosixFileAttributes.class);
            assertEquals(permissions, after.permissions());
            assertEquals(before.owner(), after.owner());
            assertEquals(before.group(), after.group());
            assertEquals("root", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            f.assertOnlyOutput();
        }
    }

    @Test
    public void retiredCleanupFailureKeepsKnownPublicationAndNamesTheRetainedDirectory() throws Exception
    {
        for (boolean throwsFailure : List.of(false, true))
        {
            try (Fixture f = new Fixture(30_000))
            {
                f.seedPrevious();
                f.failCleanup = true;
                f.throwCleanup = throwsFailure;
                String result = f.done(f.call());
                assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
                assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
                assertTrue(result, result.contains("Warning: export is published")); //$NON-NLS-1$
                assertTrue(result, result.contains(f.previous.getParent().toString()));
                assertEquals("root", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
                f.assertPrevious(f.previous);
            }
        }
    }

    @Test
    public void blockedRetirementCleanupCannotDemoteObservedPublicationAtOwnerDeadline() throws Exception
    {
        try (Fixture f = new Fixture(500))
        {
            f.seedPrevious();
            f.holdCleanup = true;
            String pending = f.call();
            assertTrue(f.cleaning.await(5, TimeUnit.SECONDS));
            String result = f.done(pending);
            String id = jobId(pending);
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(result, result.contains("cleanup is pending")); //$NON-NLS-1$
            assertTrue(result, result.contains(f.previous.getParent().toString()));
            assertTrue(f.jobs.get(id).isSlotHeld());
            assertEquals("root", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            f.release.countDown();
            f.awaitSlotRelease(id);
            assertEquals(result, f.jobs.get(id).getResult());
            f.assertOnlyOutput();
        }
    }

    @Test
    public void populatedDestinationIsReplacedCompletelyWithoutMixingAttempts() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            f.holdNative = true;
            String pending = f.call();
            assertTrue(f.entered.await(5, TimeUnit.SECONDS));
            f.assertPrevious(f.output);
            assertFalse(Files.exists(f.output.resolve("Catalog.xml"))); //$NON-NLS-1$
            f.release.countDown();
            String result = f.done(pending);
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals("root", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("child", Files.readString(f.output.resolve("Catalog.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(Files.exists(f.output.resolve("obsolete"))); //$NON-NLS-1$
            assertEquals(2, f.moves.get());
            assertTrue(f.observedGap);
            f.assertOnlyOutput();
        }
    }

    @Test
    public void unrenamableDestinationIsPreservedWithAnActionableError() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            f.rejectedMove = 1;
            String result = f.done(f.call());
            assertTrue(result, result.contains("Cannot atomically rename existing outputPath")); //$NON-NLS-1$
            assertTrue(result, result.contains(f.output.toString()));
            assertTrue(result, result.contains("Use a regular directory")); //$NON-NLS-1$
            f.assertPrevious(f.output);
            assertEquals(1, f.moves.get());
            f.assertOnlyOutput();
        }
    }

    @Test
    public void failureBetweenRenamesRestoresTheCompletePreviousDirectory() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            f.rejectedMove = 2;
            String result = f.done(f.call());
            assertTrue(result, result.contains("previous output was restored")); //$NON-NLS-1$
            assertTrue(result, result.contains(f.output.toString()));
            assertFalse(result, result.contains("status: success")); //$NON-NLS-1$
            f.assertPrevious(f.output);
            assertFalse(Files.exists(f.output.resolve("Catalog.xml"))); //$NON-NLS-1$
            assertEquals(3, f.moves.get());
            assertTrue(f.observedGap);
            f.assertOnlyOutput();
        }
    }

    @Test
    public void rollbackFailureRetainsPreviousDataAndNamesItsRecoveryPath() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            f.rejectedMove = 2;
            f.rejectRollback = true;
            String result = f.done(f.call());
            assertTrue(result, result.contains("restore it manually before retrying")); //$NON-NLS-1$
            assertTrue(result, result.contains(f.output.toString()));
            assertTrue(result, result.contains(f.previous.toString()));
            assertTrue(result, result.contains("operationError")); //$NON-NLS-1$
            assertFalse(Files.exists(f.output));
            assertFalse(Files.exists(f.staging));
            f.assertPrevious(f.previous);
            assertEquals(3, f.moves.get());
        }
    }

    @Test
    public void recreatedDestinationDuringTheRenameGapIsNotOverwrittenByRollback() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            f.recreateDestination = true;
            String result = f.done(f.call());
            assertTrue(result, result.contains("outputPath was recreated during publication")); //$NON-NLS-1$
            assertTrue(result, result.contains(f.previous.toString()));
            assertEquals("foreign", Files.readString(f.output.resolve("other-writer.txt"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(Files.exists(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            assertFalse(Files.exists(f.staging));
            f.assertPrevious(f.previous);
            assertEquals(1, f.moves.get());
        }
    }

    @Test
    public void destinationStaysEmptyUntilSuccessfulAtomicPublication() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.holdNative = true;
            Files.createDirectory(f.output);
            String pending = f.call();
            assertTrue(f.entered.await(5, TimeUnit.SECONDS));
            try (var children = Files.list(f.output))
            {
                assertEquals(0, children.count());
            }
            assertTrue(Files.isRegularFile(f.staging.resolve("Catalog.xml"))); //$NON-NLS-1$
            f.release.countDown();
            String result = f.done(pending);
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertTrue(Files.isRegularFile(f.output.resolve("Catalog.xml"))); //$NON-NLS-1$
            assertTrue(Files.isRegularFile(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            assertFalse(Files.exists(f.staging));
        }
    }

    @Test
    public void unsupportedAtomicMoveNeverFallsBackToCopyingPartialOutput() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.rejectMove = true;
            String result = f.done(f.call());
            assertTrue(result, result.contains("atomic publication unavailable")); //$NON-NLS-1$
            assertTrue(result, result.contains("operationError")); //$NON-NLS-1$
            assertFalse(Files.exists(f.output));
            assertFalse(Files.exists(f.staging));
            assertEquals(1, f.calls.get());
        }
    }

    @Test
    public void failedPreparationIsRetrySafeAndNeverInvokesEdt() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.rejectPreparation = true;
            String result = f.done(f.call());
            assertTrue(result, result.contains("mkdir refused")); //$NON-NLS-1$
            assertTrue(result, result.contains("Nothing ran")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertEquals(0, f.calls.get());
            assertFalse(Files.exists(f.output));
        }
    }

    @Test
    public void blockedPreparationReturnsNoRunThenCleansWithoutCallingEdt() throws Exception
    {
        try (Fixture f = new Fixture(500))
        {
            f.holdPreparation = true;
            String pending = f.call();
            assertTrue(f.preparing.await(5, TimeUnit.SECONDS));
            String result = f.done(pending);
            assertTrue(result, result.contains("Nothing ran")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"filesystemPrepared\":true")); //$NON-NLS-1$
            assertTrue(f.jobs.get(jobId(pending)).isSlotHeld());
            f.release.countDown();
            f.awaitSlotRelease(jobId(pending));
            assertFalse(Files.exists(f.staging));
            assertFalse(Files.exists(f.output));
            assertEquals(0, f.calls.get());
        }
    }

    @Test
    public void publicationFailurePreservesAConcurrentDestinationWriter() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.holdNative = true;
            String pending = f.call();
            assertTrue(f.entered.await(5, TimeUnit.SECONDS));
            Files.createDirectory(f.output);
            Path sentinel = f.output.resolve("other-writer.txt"); //$NON-NLS-1$
            Files.writeString(sentinel, "preserve"); //$NON-NLS-1$
            f.release.countDown();
            String result = f.done(pending);
            assertTrue(result, result.contains("outputPath changed during export")); //$NON-NLS-1$
            assertEquals("preserve", Files.readString(sentinel)); //$NON-NLS-1$
            assertFalse(Files.exists(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            assertFalse(Files.exists(f.staging));
        }
    }

    @Test
    public void changedExistingDirectoryIsPreservedBeforeRetirement() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            f.holdNative = true;
            String pending = f.call();
            assertTrue(f.entered.await(5, TimeUnit.SECONDS));
            Path sentinel = f.output.resolve("other-writer.txt"); //$NON-NLS-1$
            Files.writeString(sentinel, "preserve"); //$NON-NLS-1$
            Files.setLastModifiedTime(f.output, java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L));
            f.release.countDown();
            String result = f.done(pending);
            assertTrue(result, result.contains("outputPath changed during export")); //$NON-NLS-1$
            assertEquals("preserve", Files.readString(sentinel)); //$NON-NLS-1$
            f.assertPrevious(f.output);
            assertEquals(0, f.moves.get());
            f.assertOnlyOutput();
        }
    }

    @Test
    public void blockedPublicationRetainsResourcesAndCannotReplaceTheUnknownOutcome() throws Exception
    {
        try (Fixture f = new Fixture(500))
        {
            f.holdPublication = true;
            String pending = f.call();
            assertTrue(f.publishing.await(5, TimeUnit.SECONDS));
            String result = f.done(pending);
            String id = jobId(pending);
            assertTrue(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(f.jobs.get(id).isSlotHeld());
            assertFalse(Files.exists(f.output));
            assertTrue(f.call().contains(id));
            f.release.countDown();
            f.awaitSlotRelease(id);
            assertTrue(Files.isRegularFile(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            assertEquals(result, f.jobs.get(id).getResult());
        }
    }

    private static String jobId(String pending)
    {
        return pending.lines().filter(line -> line.startsWith("jobId: ")) //$NON-NLS-1$
            .map(line -> line.substring(7)).findFirst().orElseThrow(() -> new AssertionError(pending));
    }

    private static void awaitIgnoringInterrupt(CountDownLatch latch)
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
            if (interrupted) { Thread.currentThread().interrupt(); }
        }
    }

    /** The public method exercises real reflection, not a mock of the invocation boundary. */
    public static final class Api
    {
        private final Fixture fixture;
        Api(Fixture fixture) { this.fixture = fixture; }

        public void exportProject(String project, Path output) throws IOException
        {
            fixture.calls.incrementAndGet();
            Files.writeString(output.resolve("Catalog.xml"), "child"); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.entered.countDown();
            if (fixture.holdNative) { awaitIgnoringInterrupt(fixture.release); }
            Files.writeString(output.resolve("Configuration.xml"), "root"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static final class Fixture implements AutoCloseable
    {
        final Path parent = Files.createTempDirectory("export-staging-test"); //$NON-NLS-1$
        final Path output = parent.resolve("out"); //$NON-NLS-1$
        final BackgroundJobs jobs = new BackgroundJobs(10, 4);
        final CountDownLatch preparing = new CountDownLatch(1);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch publishing = new CountDownLatch(1);
        final CountDownLatch cleaning = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger moves = new AtomicInteger();
        final ExportConfigurationToXmlTool tool;
        volatile Path staging;
        Path previous;
        boolean observedGap;
        boolean seeded;
        boolean holdNative;
        boolean holdPublication;
        boolean holdPreparation;
        boolean rejectPreparation;
        boolean rejectMove;
        int rejectedMove;
        boolean rejectRollback;
        boolean recreateDestination;
        boolean failCleanup;
        boolean throwCleanup;
        boolean holdCleanup;

        Fixture(long timeoutMs) throws IOException
        {
            tool = new ExportConfigurationToXmlTool(new BackgroundJobAdmission(jobs,
                ExportConfigurationToXmlTool.NAME, "accepted", timeoutMs, null), //$NON-NLS-1$
                new ExportConfigurationToXmlTool.Support()
                {
                    @Override void requireProject(String name) { }
                    @Override Object exportApi() { return new Api(Fixture.this); }
                    @Override boolean outsideWorkspace(Path path) { return false; }

                    @Override Path prepareStage(Path path, Runnable prepared) throws IOException
                    {
                        if (rejectPreparation) { throw new IOException("mkdir refused"); } //$NON-NLS-1$
                        staging = super.prepareStage(path, prepared);
                        preparing.countDown();
                        if (holdPreparation) { awaitIgnoringInterrupt(release); }
                        return staging;
                    }

                    @Override Path publish(Path stage, Path path, BasicFileAttributes expected,
                        java.util.function.Consumer<Path> published)
                        throws IOException
                    {
                        publishing.countDown();
                        if (holdPublication) { awaitIgnoringInterrupt(release); }
                        if (rejectMove)
                        {
                            throw new AtomicMoveNotSupportedException(stage.toString(), path.toString(),
                                "atomic publication unavailable"); //$NON-NLS-1$
                        }
                        return super.publish(stage, path, expected, published);
                    }

                    @Override boolean cleanRetired(Path retired)
                    {
                        cleaning.countDown();
                        if (holdCleanup) { awaitIgnoringInterrupt(release); }
                        if (throwCleanup) { throw new SecurityException("retirement cleanup refused"); } //$NON-NLS-1$
                        return !failCleanup && super.cleanRetired(retired);
                    }

                    @Override void moveDirectory(Path source, Path destination) throws IOException
                    {
                        int step = moves.incrementAndGet();
                        if (source.equals(output)) { previous = destination; }
                        if (source.equals(staging) && previous != null)
                        {
                            assertFalse(Files.exists(output));
                            if (seeded) { assertPrevious(previous); }
                            assertEquals("root", Files.readString(staging.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
                            observedGap = true;
                        }
                        if (step == rejectedMove || (rejectRollback && step == 3))
                        {
                            throw new AtomicMoveNotSupportedException(source.toString(), destination.toString(),
                                "atomic rename refused at step " + step); //$NON-NLS-1$
                        }
                        super.moveDirectory(source, destination);
                        if (source.equals(output) && recreateDestination)
                        {
                            Files.createDirectory(output);
                            Files.writeString(output.resolve("other-writer.txt"), "foreign"); //$NON-NLS-1$ //$NON-NLS-2$
                        }
                    }
                }, (name, budget) -> List.of(), ms -> true);
        }

        void seedPrevious() throws IOException
        {
            seeded = true;
            Files.createDirectory(output);
            Files.writeString(output.resolve("Configuration.xml"), "old root"); //$NON-NLS-1$ //$NON-NLS-2$
            Files.createDirectory(output.resolve("obsolete")); //$NON-NLS-1$
            Files.writeString(output.resolve("obsolete/child.xml"), "old child"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        void assertPrevious(Path directory) throws IOException
        {
            assertEquals("old root", Files.readString(directory.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("old child", Files.readString(directory.resolve("obsolete/child.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
        }

        void assertOnlyOutput() throws IOException
        {
            try (var children = Files.list(parent))
            {
                assertEquals(List.of("out"), children.map(p -> p.getFileName().toString()).sorted().toList()); //$NON-NLS-1$
            }
        }

        String call()
        {
            return tool.execute(Map.of("projectName", "Test", "outputPath", output.toString(), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$
        }

        String done(String pending)
        {
            String id = jobId(pending);
            var result = jobs.await(id, 5000);
            assertEquals(BackgroundJobs.Status.DONE, result.getStatus());
            return String.valueOf(result.getResult());
        }

        void awaitSlotRelease(String id)
        {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (jobs.get(id).isSlotHeld() && System.nanoTime() < deadline)
            {
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            assertFalse(jobs.get(id).isSlotHeld());
        }

        @Override public void close()
        {
            release.countDown();
            jobs.close();
            assertTrue(BinaryToXmlConverter.deleteQuietly(parent));
        }
    }
}
