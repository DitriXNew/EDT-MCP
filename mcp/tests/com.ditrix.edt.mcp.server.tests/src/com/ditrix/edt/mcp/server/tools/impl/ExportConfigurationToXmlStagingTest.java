// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.exportxml.ExportSupport;
import com.ditrix.edt.mcp.server.tools.exportxml.ExportDestination;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IStatus;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;

import com.ditrix.edt.mcp.server.PluginLog;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.google.gson.JsonParser;

/** Files are published as a directory, and abandoned owners cannot publish late staging results. */
public class ExportConfigurationToXmlStagingTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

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
                assertTrue(result, result.contains(AllowedRootsFixture.shown(f.previous.getParent())));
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
            assertTrue(result, result.contains(AllowedRootsFixture.shown(f.previous.getParent())));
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
            assertFalse(Files.exists(f.output.resolve("Documents"))); //$NON-NLS-1$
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
            assertTrue(result, errorMessage(result).contains("'" + AllowedRootsFixture.shown(f.output) + "'"));
            assertTrue(result, result.contains("Use a regular directory")); //$NON-NLS-1$
            f.assertSettledRefusal(result);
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
            assertTrue(result, errorMessage(result).contains("'" + AllowedRootsFixture.shown(f.output) + "'"));
            f.assertSettledRefusal(result);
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
            // Old data away from outputPath is a partially known state: it stays unknown.
            assertTrue(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(result, errorMessage(result).contains("'" + AllowedRootsFixture.shown(f.output) + "'"));
            assertTrue(result, errorMessage(result).contains("'" + AllowedRootsFixture.shown(f.previous) + "'"));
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
            assertTrue(result, errorMessage(result).contains("'" + AllowedRootsFixture.shown(f.previous) + "'"));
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
            f.assertSettledRefusal(result);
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

    @Test
    public void foreignDestinationEntriesRefusePublicationAndKeepOldContentByteIdentical() throws Exception
    {
        for (String foreign : List.of("README.txt", ".git", "both")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            try (Fixture f = new Fixture(30_000))
            {
                f.seedPrevious();
                if (!foreign.equals(".git")) //$NON-NLS-1$
                {
                    Files.writeString(f.output.resolve("README.txt"), "readme"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (!foreign.equals("README.txt")) //$NON-NLS-1$
                {
                    Files.createDirectories(f.output.resolve(".git/refs")); //$NON-NLS-1$
                    Files.writeString(f.output.resolve(".git/HEAD"), "ref: refs/heads/main"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                Map<String, String> before = snapshot(f.output);
                String result = f.done(f.call());
                assertTrue(result, result.contains("not part of a 1C XML export")); //$NON-NLS-1$
                assertTrue(result, result.contains(foreign.equals("both") ? ".git, README.txt" : foreign)); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(result, result.contains("Configuration.xml,")); //$NON-NLS-1$
                f.assertSettledRefusal(result);
                assertEquals(before, snapshot(f.output));
                assertEquals(0, f.moves.get());
                assertEquals(1, f.calls.get());
                assertFalse(Files.exists(f.staging));
                f.assertOnlyOutput();
            }
        }
    }

    @Test
    public void previousExportWithStagedNamesAndExportFolderNamesIsReplaced() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            // Staged now (an unknown name the new export writes) and a dump name absent from the new export.
            Files.writeString(f.output.resolve("Catalog.xml"), "old staged name"); //$NON-NLS-1$ //$NON-NLS-2$
            Files.writeString(f.output.resolve("ConfigDumpInfo.xml"), "old dump info"); //$NON-NLS-1$ //$NON-NLS-2$
            Files.createDirectories(f.output.resolve("Ext")); //$NON-NLS-1$
            String result = f.done(f.call());
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals("child", Files.readString(f.output.resolve("Catalog.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(Files.exists(f.output.resolve("ConfigDumpInfo.xml"))); //$NON-NLS-1$
            assertFalse(Files.exists(f.output.resolve("Documents"))); //$NON-NLS-1$
            f.assertOnlyOutput();
        }
    }

    @Test
    public void exportEntryNamesComeFromTheTypeCatalogue()
    {
        for (String name : List.of("Configuration.xml", "ConfigDumpInfo.xml", "Ext", "Catalogs", "CommonModules", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "Languages", "ChartsOfCharacteristicTypes", "XDTOPackages")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertTrue(name, ExportDestination.EXPORT_ENTRY_NAMES.contains(name));
        }
        for (String name : List.of(".git", "README.txt", "ExternalDataProcessors", "src", ".metadata")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertFalse(name, ExportDestination.EXPORT_ENTRY_NAMES.contains(name));
        }
    }

    @Test
    public void workspaceProjectAndHomeDestinationsAreRefusedBeforeHandoff() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            Path workspace = Files.createDirectories(f.parent.resolve("ws")); //$NON-NLS-1$
            Path project = Files.createDirectories(workspace.resolve("Proj")); //$NON-NLS-1$
            Files.writeString(project.resolve("keep.txt"), "project"); //$NON-NLS-1$ //$NON-NLS-2$
            Path external = Files.createDirectories(f.parent.resolve("repos/ext/Ext1")); //$NON-NLS-1$
            Path home = Files.createDirectories(f.parent.resolve("home")); //$NON-NLS-1$
            Path metadata = Files.createDirectories(workspace.resolve(".metadata")); //$NON-NLS-1$
            f.guarded = List.of(metadata, project, external);
            f.home = home;
            Path link = Files.createSymbolicLink(f.parent.resolve("alias"), workspace).resolve("Proj"); //$NON-NLS-1$ //$NON-NLS-2$
            for (Path destination : List.of(workspace, project, metadata.resolve("inside"), f.parent.resolve("repos"), //$NON-NLS-1$ //$NON-NLS-2$
                external, f.parent, link, home))
            {
                String result = f.callSettled(destination);
                assertTrue(destination + ": " + result, result.contains("overlaps a protected location")); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            }
            assertEquals(0, f.calls.get());
            assertNull(f.staging);
            assertEquals("project", Files.readString(project.resolve("keep.txt"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(Files.exists(metadata.resolve("inside"))); //$NON-NLS-1$
            // Inside home (not home itself) and a plain folder inside the workspace root remain valid destinations.
            String allowed = f.callSettled(home.resolve("export")); //$NON-NLS-1$
            assertTrue(allowed, allowed.contains("status: success")); //$NON-NLS-1$
            String inWorkspace = f.callSettled(workspace.resolve("xml-dump")); //$NON-NLS-1$
            assertTrue(inWorkspace, inWorkspace.contains("status: success")); //$NON-NLS-1$
            String inProject = f.callSettled(project.resolve("xml-dump")); //$NON-NLS-1$
            assertTrue(inProject, inProject.contains("status: success")); //$NON-NLS-1$
            assertEquals("project", Files.readString(project.resolve("keep.txt"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void notPermittedOwnerCopyIsSkippedAndExportSucceeds() throws Exception
    {
        for (String attribute : List.of("owner", "group", "acl"))
        {
            try (Fixture f = new Fixture(30_000))
            {
                var store = Files.getFileStore(f.parent);
                if (attribute.equals("group") && !store.supportsFileAttributeView("posix")
                    || attribute.equals("acl") && !store.supportsFileAttributeView("acl"))
                {
                    continue;
                }
                f.seedPrevious();
                f.deniedAccess = attribute;
                f.accessFailure = new FileSystemException(f.output.toString(), null, "Operation not permitted"); //$NON-NLS-1$
                String result = f.done(f.call());
                assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
                assertTrue(f.accessCopies.toString(), f.accessCopies.contains(attribute));
                assertTrue(f.accessCopies.toString(), f.accessCopies.contains("permissions") //$NON-NLS-1$
                    || !Files.getFileStore(f.parent).supportsFileAttributeView("posix")); //$NON-NLS-1$
                assertEquals("root", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
                f.assertOnlyOutput();
            }
        }
    }

    @Test
    public void otherAccessCopyFailureIsASettledRefusalWithOldOutputIntact() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            f.deniedAccess = "owner"; //$NON-NLS-1$
            f.accessFailure = new java.io.IOException("attribute store unavailable"); //$NON-NLS-1$
            String result = f.done(f.call());
            assertTrue(result, result.contains("attribute store unavailable")); //$NON-NLS-1$
            f.assertSettledRefusal(result);
            f.assertPrevious(f.output);
            assertEquals(0, f.moves.get());
            assertFalse(Files.exists(f.staging));
            f.assertOnlyOutput();
        }
    }

    @Test
    public void exportNamedFoldersWithoutConfigurationXmlAreRefusedAndKeptByteIdentical() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            Files.createDirectories(f.output.resolve("Documents")); //$NON-NLS-1$
            Files.writeString(f.output.resolve("Documents/taxes.pdf"), "personal"); //$NON-NLS-1$ //$NON-NLS-2$
            Files.createDirectories(f.output.resolve("Reports")); //$NON-NLS-1$
            Files.writeString(f.output.resolve("Reports/q1.txt"), "report"); //$NON-NLS-1$ //$NON-NLS-2$
            Map<String, String> before = snapshot(f.output);
            String result = f.done(f.call());
            assertTrue(result, result.contains("no regular top-level Configuration.xml")); //$NON-NLS-1$
            f.assertSettledRefusal(result);
            assertEquals(before, snapshot(f.output));
            assertEquals(0, f.moves.get());
            assertFalse(Files.exists(f.staging));
            f.assertOnlyOutput();
        }
    }

    @Test
    public void configurationXmlSymlinkIsRefused() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            Path outside = Files.createDirectories(f.parent.resolve("outside")); //$NON-NLS-1$
            Path target = Files.writeString(outside.resolve("Configuration.xml"), "real"); //$NON-NLS-1$ //$NON-NLS-2$
            Files.createDirectories(f.output.resolve("Documents")); //$NON-NLS-1$
            assumeSymlinks(f.output.resolve("Configuration.xml"), target); //$NON-NLS-1$
            String result = f.done(f.call());
            assertTrue(result, result.contains("holds links")); //$NON-NLS-1$
            assertTrue(result, result.contains("Configuration.xml")); //$NON-NLS-1$
            f.assertSettledRefusal(result);
            assertTrue(Files.isSymbolicLink(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            assertEquals("real", Files.readString(target)); //$NON-NLS-1$
            assertEquals(0, f.moves.get());
            assertFalse(Files.exists(f.staging));
        }
    }

    @Test
    public void topLevelSymlinkEntryIsRefusedAndItsTargetUntouched() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            Path outside = Files.createDirectories(f.parent.resolve("outside")); //$NON-NLS-1$
            Files.writeString(outside.resolve("keep.txt"), "outside"); //$NON-NLS-1$ //$NON-NLS-2$
            assumeSymlinks(f.output.resolve("CommonModules"), outside); //$NON-NLS-1$
            String result = f.done(f.call());
            assertTrue(result, result.contains("holds links")); //$NON-NLS-1$
            assertTrue(result, result.contains("CommonModules")); //$NON-NLS-1$
            f.assertSettledRefusal(result);
            f.assertPrevious(f.output);
            assertTrue(Files.isSymbolicLink(f.output.resolve("CommonModules"))); //$NON-NLS-1$
            assertEquals("outside", Files.readString(outside.resolve("keep.txt"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(0, f.moves.get());
            assertFalse(Files.exists(f.staging));
        }
    }

    @Test
    public void foreignEntryAddedBeforeTheRenameIsRestoredAndRefused() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            Map<String, String> before = snapshot(f.output);
            f.injectBeforeRename = true;
            String result = f.done(f.call());
            assertTrue(result, result.contains(McpConstants.EXPORT_DESTINATION_CHANGED_RESTORED));
            assertTrue(result, result.contains("not part of a 1C XML export: README.md")); //$NON-NLS-1$
            assertTrue(result, errorMessage(result).contains("'" + AllowedRootsFixture.shown(f.output) + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            f.assertSettledRefusal(result);
            Map<String, String> after = snapshot(f.output);
            assertEquals("late writer", Files.readString(f.output.resolve("README.md"))); //$NON-NLS-1$ //$NON-NLS-2$
            after.remove("README.md"); //$NON-NLS-1$
            assertEquals(before, after);
            assertEquals(2, f.moves.get());
            assertFalse(Files.exists(f.staging));
            f.assertOnlyOutput();
        }
    }

    @Test
    public void retiredCleanupNeverDescendsIntoANestedLink() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            Path outside = Files.createDirectories(f.parent.resolve("outside")); //$NON-NLS-1$
            Files.writeString(outside.resolve("keep.txt"), "outside"); //$NON-NLS-1$ //$NON-NLS-2$
            assumeSymlinks(f.output.resolve("Documents/linked"), outside); //$NON-NLS-1$
            String result = f.done(f.call());
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals("root", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("outside", Files.readString(outside.resolve("keep.txt"))); //$NON-NLS-1$ //$NON-NLS-2$
            try (var children = Files.list(f.parent))
            {
                assertEquals(List.of("out", "outside"), //$NON-NLS-1$ //$NON-NLS-2$
                    children.map(p -> p.getFileName().toString()).sorted().toList());
            }
        }
    }

    @Test
    public void previousExportWithOsMetadataFilesIsReplaced() throws Exception
    {
        for (String junk : ExportDestination.OS_METADATA_NAMES)
        {
            try (Fixture f = new Fixture(30_000))
            {
                f.seedPrevious();
                Files.writeString(f.output.resolve(junk), "os metadata"); //$NON-NLS-1$
                String result = f.done(f.call());
                assertTrue(junk + ": " + result, result.contains("status: success")); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals("root", Files.readString(f.output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(Files.exists(f.output.resolve(junk)));
                f.assertOnlyOutput();
            }
        }
    }

    @Test
    public void folderWithOnlyOsMetadataCountsAsEmpty() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            Files.createDirectory(f.output);
            Files.writeString(f.output.resolve(".DS_Store"), "finder"); //$NON-NLS-1$ //$NON-NLS-2$
            String result = f.done(f.call());
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            f.assertOnlyOutput();
        }
    }

    @Test
    public void osMetadataNameOtherThanAFileStaysForeign() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.seedPrevious();
            Files.createDirectories(f.output.resolve(".DS_Store/inner")); //$NON-NLS-1$
            String result = f.done(f.call());
            assertTrue(result, result.contains("not part of a 1C XML export: .DS_Store")); //$NON-NLS-1$
            f.assertSettledRefusal(result);
            f.assertPrevious(f.output);
            assertTrue(Files.isDirectory(f.output.resolve(".DS_Store/inner"))); //$NON-NLS-1$
        }
    }

    /** Creates a symbolic link, or skips the test where the file system or account cannot. */
    private static void assumeSymlinks(Path link, Path target) throws IOException
    {
        try
        {
            Files.createSymbolicLink(link, target);
        }
        catch (UnsupportedOperationException | FileSystemException unsupported)
        {
            org.junit.Assume.assumeNoException(unsupported);
        }
    }

    @Test
    public void aProjectEdtNeverStartedIsNamedWhenItsExportFailsAtTheLock() throws Exception
    {
        try (Fixture f = new Fixture(30_000);
            PluginLog errors = PluginLog.of(status -> status.getSeverity() == IStatus.ERROR))
        {
            f.seedPrevious();
            f.unstarted = () -> List.of(LEFTOVER);
            f.lockFailure = () -> new IllegalStateException("cannot lock"); //$NON-NLS-1$

            String result = f.done(f.call());

            assertBlockedByLeftover(result);
            assertEquals(1, f.calls.get());
            assertFalse(Files.exists(f.staging));
            f.assertPrevious(f.output);
            f.assertOnlyOutput();
            assertEquals(List.of(), errors.records());
        }
    }

    /** EDT waits by itself for a project that is starting, so the export takes that long and is never refused. */
    @Test
    public void aProjectThatKeepsStartingIsLeftToEdtHoweverLongItTakes() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.unstarted = () -> List.of(LEFTOVER);
            f.holdNative = true;
            String pending = f.call();
            assertTrue("the export must reach EDT", f.entered.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$

            f.release.countDown();

            String result = f.done(pending);
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
        }
    }

    /** A project that comes up after the failed call was not the cause of it. */
    @Test
    public void aFailureWhileAProjectWasOnlyStartingIsNotPutDownToIt() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            AtomicInteger readings = new AtomicInteger();
            f.unstarted = () -> readings.incrementAndGet() < 4 ? List.of(LEFTOVER) : List.of();
            f.lockFailure = () -> new IllegalStateException("cannot lock"); //$NON-NLS-1$

            String result = f.done(f.call());

            assertTrue(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertEquals(4, readings.get());
        }
    }

    /** Two projects that take turns starting are two healthy starts, not one abandoned one. */
    @Test
    public void projectsThatReplaceEachOtherAreNotALeftover() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            AtomicInteger readings = new AtomicInteger();
            f.unstarted = () -> List.of("p" + readings.incrementAndGet()); //$NON-NLS-1$
            f.lockFailure = () -> new IllegalStateException("cannot lock"); //$NON-NLS-1$

            String result = f.done(f.call());

            assertTrue(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
        }
    }

    /** The first call ran and wrote files, so a retry that fails at the lock cannot say that nothing started. */
    @Test
    public void aRetryThatFailsAtTheLockKeepsTheUnknownOutcomeOfTheFirstCall() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.unstarted = () -> List.of(LEFTOVER);
            f.omitRootAndFailRetry = true;

            String result = f.done(f.call());

            assertEquals(2, f.calls.get());
            assertTrue(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertFalse(result, result.contains("The export did not start")); //$NON-NLS-1$
        }
    }

    /** The same failure with every project started is EDT's own, and is reported as before. */
    @Test
    public void aFailedCallWithoutALeftoverKeepsItsUnknownOutcome() throws Exception
    {
        try (Fixture f = new Fixture(30_000))
        {
            f.lockFailure = () -> new IllegalArgumentException("cannot lock"); //$NON-NLS-1$

            String result = f.done(f.call());

            assertTrue(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(result, result.contains("cannot lock")); //$NON-NLS-1$
        }
    }

    private static final String LEFTOVER = "Main.virtual.4 (made for Main)"; //$NON-NLS-1$

    private static void assertBlockedByLeftover(String result)
    {
        assertEquals(String.format(McpConstants.EXPORT_BLOCKED_BY_UNSTARTED_PROJECT, LEFTOVER, "cannot lock"), //$NON-NLS-1$
            errorMessage(result));
        assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertFalse(result, result.contains("operationError")); //$NON-NLS-1$
    }

    private static Map<String, String> snapshot(Path root) throws IOException
    {
        Map<String, String> files = new TreeMap<>();
        try (var walk = Files.walk(root))
        {
            for (Path p : walk.toList())
            {
                files.put(root.relativize(p).toString(), Files.isDirectory(p) ? "<dir>" //$NON-NLS-1$
                    : java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(p)));
            }
        }
        return files;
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
            if (fixture.lockFailure != null) { throw fixture.lockFailure.get(); }
            if (fixture.omitRootAndFailRetry)
            {
                if (fixture.calls.get() > 1) { throw new IllegalStateException("cannot lock"); } //$NON-NLS-1$
                Files.writeString(output.resolve("Catalog.xml"), "child"); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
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
        boolean injectBeforeRename;
        boolean failCleanup;
        boolean throwCleanup;
        boolean holdCleanup;
        /** The temporary projects EDT lists and has not started, asked for on every reading. */
        volatile Supplier<List<String>> unstarted = List::of;
        /** EDT's failure to lock the listed projects, thrown before anything is written. */
        Supplier<RuntimeException> lockFailure;
        /** The first call writes a child file without the root, the retry fails before it writes. */
        boolean omitRootAndFailRetry;
        List<Path> guarded = List.of();
        Path home;
        String deniedAccess;
        java.io.IOException accessFailure;
        final List<String> accessCopies = new ArrayList<>();

        Fixture(long timeoutMs) throws IOException
        {
            tool = new ExportConfigurationToXmlTool(new BackgroundJobAdmission(jobs,
                ExportConfigurationToXmlTool.NAME, "accepted", timeoutMs, null), //$NON-NLS-1$
                new ExportSupport()
                {
                    @Override protected boolean requireProject(String name) { return false; }
                    @Override protected Object exportApi() { return new Api(Fixture.this); }
                    @Override protected List<String> unstartedTemporaryProjects() { return unstarted.get(); }
                    @Override protected boolean outsideWorkspace(Path path) { return false; }
                    @Override protected Path protectedOverlap(Path path) { return WorkspacePaths.protectedOverlap(path, guarded, home); }

                    @Override protected void copyAccess(String attribute, ExportSupport.AccessCopy copy)
                        throws IOException
                    {
                        accessCopies.add(attribute);
                        if (attribute.equals(deniedAccess)) { throw accessFailure; }
                        super.copyAccess(attribute, copy);
                    }

                    @Override protected Path prepareStage(Path path, Runnable prepared) throws IOException
                    {
                        if (rejectPreparation) { throw new IOException("mkdir refused"); } //$NON-NLS-1$
                        staging = super.prepareStage(path, prepared);
                        preparing.countDown();
                        if (holdPreparation) { awaitIgnoringInterrupt(release); }
                        return staging;
                    }

                    @Override protected Path publish(Path stage, Path path, BasicFileAttributes expected, boolean emptyOnly,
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
                        return super.publish(stage, path, expected, emptyOnly, published);
                    }

                    @Override protected boolean cleanRetired(Path retired)
                    {
                        cleaning.countDown();
                        if (holdCleanup) { awaitIgnoringInterrupt(release); }
                        if (throwCleanup) { throw new SecurityException("retirement cleanup refused"); } //$NON-NLS-1$
                        return !failCleanup && super.cleanRetired(retired);
                    }

                    @Override protected void moveDirectory(Path source, Path destination) throws IOException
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
                        if (source.equals(output) && injectBeforeRename)
                        {
                            // An external writer between the entry listing and the rename.
                            Files.writeString(output.resolve("README.md"), "late writer"); //$NON-NLS-1$ //$NON-NLS-2$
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
            // A type folder of the previous export that the new export no longer writes.
            Files.createDirectory(output.resolve("Documents")); //$NON-NLS-1$
            Files.writeString(output.resolve("Documents/child.xml"), "old child"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        void assertPrevious(Path directory) throws IOException
        {
            assertEquals("old root", Files.readString(directory.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("old child", Files.readString(directory.resolve("Documents/child.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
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
            return call(output);
        }

        String call(Path destination)
        {
            return tool.execute(Map.of("projectName", "Test", "outputPath", AllowedRootsFixture.rooted(destination), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** A publication failure with a fully known state: settled, never unknown, never success. */
        void assertSettledRefusal(String result)
        {
            assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertFalse(result, result.contains("status: success")); //$NON-NLS-1$
            assertTrue(result, result.contains(McpConstants.EXPORT_NOT_PUBLISHED));
        }

        /** The final text of a call: polls a pending answer, returns an already-final answer (a call with
         * waitSeconds=0 may observe a job that finished before it returned) as it is. */
        String done(String pending)
        {
            // An already-final answer is checked by the caller's content assertions (success vs refusal).
            if (!isPending(pending)) { return pending; }
            String id = jobId(pending);
            var result = jobs.await(id, 5000);
            assertEquals(BackgroundJobs.Status.DONE, result.getStatus());
            return String.valueOf(result.getResult());
        }

        /**
         * Runs one call to its final text AND waits for that job's slot to be released, so the next call is
         * admitted. DONE is published before the owner's slot is released, and an already-final answer carries
         * no jobId at all; so a call that meets the still-held slot of the previous job (a busy refusal naming
         * that job) waits for that job's release and is repeated. Every repeat follows a proven release.
         */
        String callSettled(Path destination)
        {
            for (int attempt = 0; attempt < 5; attempt++)
            {
                String answer = call(destination);
                if (isPending(answer))
                {
                    String text = done(answer);
                    String id = jobId(answer);
                    awaitSlotRelease(id);
                    released.add(id);
                    return text;
                }
                java.util.regex.Matcher busy = JOB_ID_FIELD.matcher(answer);
                if (!answer.contains("is owned by an active project job") || !busy.find()) { return answer; } //$NON-NLS-1$
                String previousJob = busy.group(1);
                // Admission refusing a job whose release was already proven is a production bug, not the race.
                assertFalse("busy refusal names an already released job: " + answer, //$NON-NLS-1$
                    released.contains(previousJob));
                assertEquals(BackgroundJobs.Status.DONE, jobs.await(previousJob, 5000).getStatus());
                awaitSlotRelease(previousJob);
                released.add(previousJob);
            }
            throw new AssertionError("still busy after waiting for every previous job: " + destination); //$NON-NLS-1$
        }

        /** Jobs whose slot release this fixture has already proven. */
        private final java.util.Set<String> released = new java.util.HashSet<>();

        private static final java.util.regex.Pattern JOB_ID_FIELD = java.util.regex.Pattern
            .compile("\"jobId\"\\s*:\\s*\"([^\"]+)\""); //$NON-NLS-1$

        private static boolean isPending(String answer)
        {
            return answer.lines().anyMatch(line -> line.startsWith("jobId: ")); //$NON-NLS-1$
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

    private static String errorMessage(String result)
    {
        var response = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, response.get("success").getAsBoolean());
        return response.get("error").getAsString();
    }
}
