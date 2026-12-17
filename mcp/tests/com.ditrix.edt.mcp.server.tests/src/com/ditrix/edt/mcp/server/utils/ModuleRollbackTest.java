/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ModuleRollback.Kind;
import com.ditrix.edt.mcp.server.utils.ModuleRollback.Outcome;
import com.ditrix.edt.mcp.server.utils.ModuleRollback.Reason;
import com.ditrix.edt.mcp.server.utils.ModuleRollback.Snapshot;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFile;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFolder;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskWorkspace;

/**
 * Tests the rollback of a module write (issue #1067): over a scripted target, what is checked before anything is
 * written, that every check and write runs inside the one rule, how each failure is classified, and that the bytes
 * come back one for one; over a fake workspace with the platform's own refusals, that the platform target makes
 * exactly those calls - the rule, the refresh, the raw read, the write and the deletion without force.
 */
public class ModuleRollbackTest
{
    private static final byte[] BOM = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };

    private static byte[] bomText(String text)
    {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, all, 0, BOM.length);
        System.arraycopy(body, 0, all, BOM.length, body.length);
        return all;
    }

    /** Reads bytes like the module reader does: a BOM is dropped, the rest is decoded as UTF-8. */
    private static String decode(byte[] raw)
    {
        boolean bom = raw.length >= 3 && raw[0] == BOM[0] && raw[1] == BOM[1] && raw[2] == BOM[2];
        return bom ? new String(raw, 3, raw.length - 3, StandardCharsets.UTF_8)
            : new String(raw, StandardCharsets.UTF_8);
    }

    /** A fake file and workspace; the journal records every call in order. */
    private static class FakeTarget implements ModuleRollback.Target
    {
        byte[] content;
        boolean exists = true;
        boolean inSync = true;
        boolean uiThread;
        boolean insideRule;
        final List<String> journal = new ArrayList<>();
        Exception writeFailure;
        boolean writeFailureIsOutOfSync;
        Exception deleteFailure;
        boolean deleteFailureIsOutOfSync;
        /** What the write really stores when it does not fail; {@code null}: the bytes it was given. */
        byte[] storesInstead;
        List<String> folders = new ArrayList<>();
        /** Folder name to its number of members. */
        final java.util.Map<String, Integer> members = new java.util.HashMap<>();
        final java.util.Set<String> undeletable = new java.util.HashSet<>();
        Exception readFailure;
        boolean readFailureIsOutOfSync;
        /** What the refresh does to the fake file; {@code null}: nothing. */
        Runnable onRefresh;
        Exception refreshFailure;

        FakeTarget(byte[] content)
        {
            this.content = content;
        }

        private void note(String call)
        {
            journal.add((insideRule ? "in:" : "out:") + call); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        public boolean onUiThread()
        {
            journal.add("ui"); //$NON-NLS-1$
            return uiThread;
        }

        @Override
        public void runUnder(ModuleRollback.Step body) throws Exception
        {
            journal.add("enter"); //$NON-NLS-1$
            insideRule = true;
            try
            {
                body.run();
            }
            finally
            {
                insideRule = false;
                journal.add("exit"); //$NON-NLS-1$
            }
        }

        @Override
        public boolean exists()
        {
            note("exists"); //$NON-NLS-1$
            return exists;
        }

        @Override
        public boolean isSynchronized()
        {
            note("sync"); //$NON-NLS-1$
            return inSync;
        }

        @Override
        public void refresh() throws Exception
        {
            note("refresh"); //$NON-NLS-1$
            if (refreshFailure != null)
            {
                throw refreshFailure;
            }
            if (onRefresh != null)
            {
                onRefresh.run();
            }
        }

        @Override
        public byte[] readBytes() throws Exception
        {
            note("read"); //$NON-NLS-1$
            if (readFailure != null)
            {
                throw readFailure;
            }
            return content.clone();
        }

        @Override
        public void writeBytes(byte[] bytes) throws Exception
        {
            note("write"); //$NON-NLS-1$
            if (writeFailure != null)
            {
                throw writeFailure;
            }
            content = storesInstead != null ? storesInstead : bytes;
        }

        @Override
        public void deleteFile() throws Exception
        {
            note("delete"); //$NON-NLS-1$
            if (deleteFailure != null)
            {
                throw deleteFailure;
            }
            exists = false;
        }

        @Override
        public boolean isOutOfSync(Exception failure)
        {
            return (failure == writeFailure && writeFailureIsOutOfSync)
                || (failure == deleteFailure && deleteFailureIsOutOfSync)
                || (failure == readFailure && readFailureIsOutOfSync);
        }

        @Override
        public List<String> createdFolders()
        {
            return folders;
        }

        @Override
        public boolean deleteFolderIfEmpty(String folder)
        {
            note("folder:" + folder); //$NON-NLS-1$
            if (undeletable.contains(folder))
            {
                throw new IllegalStateException("cannot delete"); //$NON-NLS-1$
            }
            return members.getOrDefault(folder, Integer.valueOf(0)).intValue() == 0;
        }
    }

    private static final byte[] BEFORE = bomText("Procedure A()\r\nEndProcedure"); // BOM, CRLF, no final newline //$NON-NLS-1$
    private static final String WRITTEN_TEXT = "Procedure A()\r\nEndProcedure\r\nProcedure B()\r\nEndProcedure\r\n"; //$NON-NLS-1$
    private static final byte[] WRITTEN = bomText(WRITTEN_TEXT);
    /** The written text saved again by somebody else: the same text and {@code contentHash}, other bytes. */
    private static final byte[] SAME_TEXT_WITH_LF = bomText(WRITTEN_TEXT.replace("\r\n", "\n")); //$NON-NLS-1$ //$NON-NLS-2$
    private static final byte[] SAME_TEXT_WITHOUT_BOM = WRITTEN_TEXT.getBytes(StandardCharsets.UTF_8);

    private static Snapshot existing()
    {
        return Snapshot.existing(BEFORE, ContentHash.of(decode(BEFORE)), WRITTEN);
    }

    private static Snapshot created()
    {
        return Snapshot.created(WRITTEN);
    }

    @Test
    public void restoresTheBytesOneForOneInsideTheRule()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertArrayEquals(BEFORE, target.content);
        assertNull(outcome.reason());
        // Every check, the write and the read-back are between enter and exit, in this order.
        assertEquals(Arrays.asList("ui", "enter", "in:sync", "in:exists", "in:sync", "in:read", "in:write", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            "in:exists", "in:read", "exit"), target.journal); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void bytesThatAreNotUtf8AndHaveNoBomComeBackUnchanged()
    {
        byte[] before = { (byte) 0xCF, (byte) 0xF0, (byte) 0xE8, (byte) 0xE2, 0x0D, 0x0A, (byte) 0xE5 };
        FakeTarget target = new FakeTarget(WRITTEN);
        Snapshot snapshot = Snapshot.existing(before, ContentHash.of(decode(before)), WRITTEN);
        assertEquals(Kind.DONE, ModuleRollback.restore(snapshot, target).kind());
        assertArrayEquals(before, target.content);
    }

    @Test
    public void aSaveOfTheVeryBytesIsStillRolledBack()
    {
        // The stamp is not compared: a save that left the same bytes loses nobody's content.
        FakeTarget target = new FakeTarget(WRITTEN.clone());
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertArrayEquals(BEFORE, target.content);
    }

    @Test
    public void aSaveOfTheSameTextInOtherBytesRefuses()
    {
        // Codex 4759815828: another writer saved the module with the same text - the same contentHash, which
        // normalizes the line separator and never sees the BOM - in other bytes. That is its save, not this
        // write's: restoring the older bytes over it would lose it.
        for (byte[] theirs : new byte[][] { SAME_TEXT_WITH_LF, SAME_TEXT_WITHOUT_BOM })
        {
            assertEquals(ContentHash.of(decode(WRITTEN)), ContentHash.of(decode(theirs)));
            FakeTarget target = new FakeTarget(theirs);
            Outcome outcome = ModuleRollback.restore(existing(), target);
            assertEquals(Kind.REFUSED, outcome.kind());
            assertSame(Reason.MODULE_CHANGED, outcome.reason());
            assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
            assertArrayEquals(theirs, target.content);
        }
    }

    @Test
    public void aNewFileSavedAgainWithTheSameTextInOtherBytesIsNotDeleted()
    {
        for (byte[] theirs : new byte[][] { SAME_TEXT_WITH_LF, SAME_TEXT_WITHOUT_BOM })
        {
            FakeTarget target = new FakeTarget(theirs);
            target.folders = Collections.singletonList("src/A"); //$NON-NLS-1$
            Outcome outcome = ModuleRollback.restore(created(), target);
            assertEquals(Kind.REFUSED, outcome.kind());
            assertSame(Reason.MODULE_CHANGED, outcome.reason());
            assertTrue(target.exists);
            assertFalse(target.journal.contains("in:delete")); //$NON-NLS-1$
            assertFalse(target.journal.contains("in:folder:src/A")); //$NON-NLS-1$
        }
    }

    @Test
    public void anotherTextRefuses()
    {
        FakeTarget target = new FakeTarget(bomText("something somebody saved")); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.MODULE_CHANGED, outcome.reason());
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
    }

    @Test
    public void anInSyncFileIsNotRefreshed()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        assertEquals(Kind.DONE, ModuleRollback.restore(existing(), target).kind());
        assertFalse(target.journal.contains("in:refresh")); //$NON-NLS-1$
    }

    @Test
    public void anOutOfSyncFileThatStaysSoAfterTheRefreshRefuses()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.OUT_OF_SYNC, outcome.reason());
        assertTrue(target.journal.contains("in:refresh")); //$NON-NLS-1$
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
        assertArrayEquals(WRITTEN, target.content);
    }

    @Test
    public void anOutOfSyncFileWithTheSameBytesAfterTheRefreshIsRolledBack()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        target.onRefresh = () -> target.inSync = true;
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertArrayEquals(BEFORE, target.content);
        assertTrue(target.journal.indexOf("in:refresh") < target.journal.indexOf("in:write")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anOutOfSyncNewFileWithTheSameBytesAfterTheRefreshIsDeleted()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        target.onRefresh = () -> target.inSync = true;
        Outcome outcome = ModuleRollback.restore(created(), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertFalse(target.exists);
    }

    @Test
    public void anOutOfSyncFileWithTheSameTextInOtherBytesAfterTheRefreshRefuses()
    {
        // The save from outside the resource API is seen only after the refresh, and it is judged by its bytes.
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        target.onRefresh = () -> {
            target.inSync = true;
            target.content = SAME_TEXT_WITH_LF;
        };
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.MODULE_CHANGED, outcome.reason());
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
        assertArrayEquals(SAME_TEXT_WITH_LF, target.content);
    }

    @Test
    public void anOutOfSyncFileWithAnotherTextAfterTheRefreshRefuses()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        target.onRefresh = () -> {
            target.inSync = true;
            target.content = bomText("what EDT or somebody saved"); //$NON-NLS-1$
        };
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.MODULE_CHANGED, outcome.reason());
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
    }

    @Test
    public void anOutOfSyncFileThatTheRefreshShowsGoneIsMissing()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        target.onRefresh = () -> target.exists = false;
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.MODULE_MISSING, outcome.reason());
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
    }

    @Test
    public void aRefreshThatThrowsIsFailedWithoutWriting()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        target.refreshFailure = new IOException("refresh failed"); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.FAILED, outcome.kind());
        assertTrue(outcome.detail().contains("refresh failed")); //$NON-NLS-1$
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
        assertArrayEquals(WRITTEN, target.content);
    }

    @Test
    public void aMissingFileRefuses()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.exists = false;
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.MODULE_MISSING, outcome.reason());
    }

    @Test
    public void thePlatformRefusingAnOutOfSyncFileIsARefusal()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.writeFailure = new IOException("out of sync"); //$NON-NLS-1$
        target.writeFailureIsOutOfSync = true;
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.OUT_OF_SYNC, outcome.reason());
    }

    @Test
    public void anyOtherWriteFailureIsFailed()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.writeFailure = new IOException("disk full"); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.FAILED, outcome.kind());
        assertSame(Reason.FAILED, outcome.reason());
        assertEquals("disk full", outcome.detail()); //$NON-NLS-1$
    }

    @Test
    public void aReadBackThatDoesNotMatchIsFailed()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.storesInstead = bomText("half of it"); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.FAILED, outcome.kind());
        assertTrue(outcome.detail().contains("previous content")); //$NON-NLS-1$
    }

    @Test
    public void aReadBackOfTheSameTextInOtherBytesIsFailed()
    {
        // "Byte for byte" is proven on the bytes: the previous text without its BOM is not the previous content.
        FakeTarget target = new FakeTarget(WRITTEN);
        target.storesInstead = decode(BEFORE).getBytes(StandardCharsets.UTF_8);
        assertEquals(ContentHash.of(decode(BEFORE)), ContentHash.of(decode(target.storesInstead)));
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.FAILED, outcome.kind());
        assertTrue(outcome.detail().contains("previous content")); //$NON-NLS-1$
    }

    @Test
    public void aCheckThatThrowsIsFailedWithoutWriting()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.readFailure = new IllegalStateException("unreadable"); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.FAILED, outcome.kind());
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
    }

    @Test
    public void thePlatformRefusingTheReadOfTheCheckAsOutOfSyncIsARefusal()
    {
        // A save landing between the sync check and the read: the platform refuses the read, nothing was touched.
        FakeTarget target = new FakeTarget(WRITTEN);
        target.readFailure = new IOException("out of sync"); //$NON-NLS-1$
        target.readFailureIsOutOfSync = true;
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.OUT_OF_SYNC, outcome.reason());
        assertFalse(target.journal.contains("in:write")); //$NON-NLS-1$
    }

    @Test
    public void onTheUiThreadNothingIsAttempted()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.uiThread = true;
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.FAILED, outcome.kind());
        assertEquals(Collections.singletonList("ui"), target.journal); //$NON-NLS-1$
    }

    @Test
    public void aNewFileIsDeletedAndOnlyTheEmptyCreatedFoldersGoBottomUp()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.folders = Arrays.asList("src/A/B", "src/A"); //$NON-NLS-1$ //$NON-NLS-2$
        target.members.put("src/A", Integer.valueOf(1)); // somebody put a file there meanwhile //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(created(), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertFalse(target.exists);
        assertEquals(Collections.singletonList("src/A"), outcome.leftFolders()); //$NON-NLS-1$
        int deleted = target.journal.indexOf("in:delete"); //$NON-NLS-1$
        assertTrue(deleted > 0);
        assertTrue(target.journal.indexOf("in:folder:src/A/B") > deleted); //$NON-NLS-1$
        assertTrue(target.journal.indexOf("in:folder:src/A") > target.journal.indexOf("in:folder:src/A/B")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aFolderThatCannotBeRemovedDoesNotFailTheRollback()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.folders = Collections.singletonList("src/A"); //$NON-NLS-1$
        target.undeletable.add("src/A"); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(created(), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertEquals(Collections.singletonList("src/A"), outcome.leftFolders()); //$NON-NLS-1$
    }

    @Test
    public void aNewFileSavedAgainWithAnotherTextIsNotDeleted()
    {
        FakeTarget target = new FakeTarget(bomText("saved again")); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(created(), target);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.MODULE_CHANGED, outcome.reason());
        assertTrue(target.exists);
        assertFalse(target.journal.contains("in:delete")); //$NON-NLS-1$
    }

    @Test
    public void aFailedDeletionThatLeftTheFileAsWrittenIsARefusalAndOtherwiseFailed()
    {
        FakeTarget untouched = new FakeTarget(WRITTEN);
        untouched.deleteFailure = new IOException("multi status"); //$NON-NLS-1$
        Outcome refused = ModuleRollback.restore(created(), untouched);
        assertEquals(Kind.REFUSED, refused.kind());
        assertSame(Reason.OUT_OF_SYNC, refused.reason());

        // The failure also changed the file: its text moved.
        FakeTarget moved = new FakeTarget(WRITTEN)
        {
            @Override
            public void deleteFile() throws Exception
            {
                content = bomText("partial"); //$NON-NLS-1$
                throw new IOException("partial"); //$NON-NLS-1$
            }
        };
        Outcome failed = ModuleRollback.restore(created(), moved);
        assertEquals(Kind.FAILED, failed.kind());
    }

    @Test
    public void aDeletionThatFailsUncheckedIsFailedAndNeverOutOfSync()
    {
        // IFile.delete needs the parent's rule: under the modify rule alone the job manager throws. The file is
        // then as the write left it, yet that is no refusal of the platform - a rule that does not cover the
        // deletion must show as the failure it is, with its message, and never read as "out of sync".
        FakeTarget target = new FakeTarget(WRITTEN);
        target.deleteFailure = new IllegalArgumentException(
            "Attempted to beginRule: P/x, does not match outer scope rule: L/x/Module.bsl"); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(created(), target);
        assertEquals(Kind.FAILED, outcome.kind());
        assertSame(Reason.FAILED, outcome.reason());
        assertTrue(outcome.detail(), outcome.detail().contains("Attempted to beginRule")); //$NON-NLS-1$
        assertTrue(target.exists);
        assertArrayEquals(WRITTEN, target.content);
    }

    @Test
    public void restoreNeverThrows()
    {
        ModuleRollback.Target broken = new FakeTarget(WRITTEN)
        {
            @Override
            public boolean onUiThread()
            {
                throw new IllegalStateException("broken"); //$NON-NLS-1$
            }
        };
        Outcome outcome = ModuleRollback.restore(existing(), broken);
        assertEquals(Kind.FAILED, outcome.kind());
        assertEquals("broken", outcome.detail()); //$NON-NLS-1$
    }

    @Test
    public void verifiedBeforeKeepsTheBytesOnlyWhenTheyAreWhatTheWritePlannedFrom()
    {
        String planned = ContentHash.of(decode(BEFORE));
        assertSame(BEFORE, ModuleRollback.verifiedBefore(BEFORE, planned, ModuleRollbackTest::decode));
        assertNull(ModuleRollback.verifiedBefore(WRITTEN, planned, ModuleRollbackTest::decode));
        assertNull(ModuleRollback.verifiedBefore(null, planned, ModuleRollbackTest::decode));
        assertNull(ModuleRollback.verifiedBefore(BEFORE, null, ModuleRollbackTest::decode));
        assertNull(ModuleRollback.verifiedBefore(BEFORE, planned, raw -> {
            throw new IOException("cannot decode"); //$NON-NLS-1$
        }));
    }

    @Test
    public void aSnapshotKeepsItsOwnCopyOfTheBytes()
    {
        byte[] bytes = BEFORE.clone();
        byte[] written = WRITTEN.clone();
        Snapshot snapshot = Snapshot.existing(bytes, ContentHash.of(decode(BEFORE)), written);
        bytes[5] = 'X';
        written[5] = 'X';
        FakeTarget target = new FakeTarget(WRITTEN);
        assertEquals(Kind.DONE, ModuleRollback.restore(snapshot, target).kind());
        assertArrayEquals(BEFORE, target.content);
        assertFalse(snapshot.isNewFile());
        assertTrue(created().isNewFile());
    }

    /** A rule factory that answers a distinct rule per kind and resource. */
    private static IResourceRuleFactory ruleFactory(Map<String, ISchedulingRule> issued)
    {
        return ResourceFakes.script()
            .on("modifyRule", args -> rule(issued, "modify", args[0])) //$NON-NLS-1$ //$NON-NLS-2$
            .on("deleteRule", args -> rule(issued, "delete", args[0])) //$NON-NLS-1$ //$NON-NLS-2$
            .on("refreshRule", args -> rule(issued, "refresh", args[0])) //$NON-NLS-1$ //$NON-NLS-2$
            .as(IResourceRuleFactory.class);
    }

    private static ISchedulingRule rule(Map<String, ISchedulingRule> issued, String kind, Object resource)
    {
        return issued.computeIfAbsent(kind + "@" + System.identityHashCode(resource), //$NON-NLS-1$
            key -> ResourceFakes.script().as(ISchedulingRule.class));
    }

    private static ISchedulingRule issued(Map<String, ISchedulingRule> issued, String kind, Object resource)
    {
        return issued.get(kind + "@" + System.identityHashCode(resource)); //$NON-NLS-1$
    }

    @Test
    public void aNewFileInAnExistingFolderIsDeletedUnderItsOwnDeleteRule()
    {
        Map<String, ISchedulingRule> issued = new HashMap<>();
        IFile file = ResourceFakes.script().as(IFile.class);
        List<ISchedulingRule> rules = Arrays.asList(
            ModuleRollback.rollbackRules(ruleFactory(issued), file, Collections.<IFolder> emptyList()));
        // IFile.delete needs the delete rule; the modify rule alone does not cover it.
        assertTrue(rules.contains(issued(issued, "delete", file))); //$NON-NLS-1$
        assertTrue(rules.contains(issued(issued, "modify", file))); //$NON-NLS-1$
        assertTrue(rules.contains(issued(issued, "refresh", file))); //$NON-NLS-1$
    }

    @Test
    public void createdFoldersAreCoveredByTheDeleteRuleOfTheTopmostOne()
    {
        Map<String, ISchedulingRule> issued = new HashMap<>();
        IFile file = ResourceFakes.script().as(IFile.class);
        IFolder deepest = ResourceFakes.script().as(IFolder.class);
        IFolder topmost = ResourceFakes.script().as(IFolder.class);
        List<ISchedulingRule> rules = Arrays.asList(
            ModuleRollback.rollbackRules(ruleFactory(issued), file, Arrays.asList(deepest, topmost)));
        assertTrue(rules.contains(issued(issued, "delete", topmost))); //$NON-NLS-1$
        assertFalse(rules.contains(issued(issued, "delete", deepest))); //$NON-NLS-1$
        assertTrue(rules.contains(issued(issued, "refresh", file))); //$NON-NLS-1$
    }

    // === the platform target: the calls it really makes, over a workspace with the platform's own refusals ===

    private static final String MODULE = "Module.bsl"; //$NON-NLS-1$
    private static final String SYNC = MODULE + ".isSynchronized"; //$NON-NLS-1$
    private static final String REFRESH = MODULE + ".refreshLocal"; //$NON-NLS-1$
    /** The raw read without force. */
    private static final String READ = MODULE + ".getContents(false)"; //$NON-NLS-1$
    /** The write and the deletions keep the history and force nothing. */
    private static final String WRITE = MODULE + ".setContents:" + IResource.KEEP_HISTORY; //$NON-NLS-1$
    private static final String DELETE = MODULE + ".delete:" + IResource.KEEP_HISTORY; //$NON-NLS-1$

    private static Outcome restoreOnPlatform(Snapshot snapshot, DiskFile module, IFolder... created)
    {
        return ModuleRollback.restore(snapshot, ModuleRollback.platform(module.file(), Arrays.asList(created)));
    }

    // === the bounded wait for the rollback's rule (#1352) ===

    @Test
    public void aRollbackWhoseRuleStaysHeldPastTheBoundIsNotAttemptedAndNeverRunsLater()
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, WRITTEN.clone());
        long[] now = new long[1];
        WriteStartGate gate = WriteStartGate.of(() -> now[0] >= 30_000L, () -> true, 30_000L);
        // Another operation holds the rule for 100 s, longer than the 30 s the rollback waits.
        workspace.heldPolls = 10;
        workspace.onPoll = () -> now[0] += 10_000L;

        Outcome outcome = ModuleRollback.restore(existing(),
            ModuleRollback.platform(module.file(), Collections.<IFolder> emptyList(), gate));

        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.WORKSPACE_BUSY, outcome.reason());
        assertEquals("workspaceBusy", outcome.reason().wire()); //$NON-NLS-1$
        assertTrue(outcome.detail(), outcome.detail().startsWith("the workspace lock on /P/" + MODULE //$NON-NLS-1$
            + " was not free within 30 s; ")); //$NON-NLS-1$
        assertEquals(Collections.singletonList("gaveUp"), workspace.journal); //$NON-NLS-1$
        assertArrayEquals(WRITTEN, module.disk);
        // The holder releases the rule: the rollback that gave up stays out.
        workspace.heldPolls = 0;
        assertFalse(gate.enter());
        assertArrayEquals(WRITTEN, module.disk);
        // A new rollback goes through: the rule was the only obstacle.
        assertEquals(Kind.DONE, restoreOnPlatform(existing(), module).kind());
        assertArrayEquals(BEFORE, module.disk);
    }

    @Test
    public void aRollbackWhoseBoundPassesAsTheRuleIsGrantedDoesNotRun()
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, WRITTEN.clone());
        WriteStartGate expired = WriteStartGate.of(() -> true, () -> true, 30_000L);

        Outcome outcome = ModuleRollback.restore(existing(),
            ModuleRollback.platform(module.file(), Collections.<IFolder> emptyList(), expired));

        assertSame(Reason.WORKSPACE_BUSY, outcome.reason());
        // The operation was granted at once and checked nothing: the admission refused before the first read.
        assertEquals(Arrays.asList("run", "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(WRITTEN, module.disk);
    }

    @Test
    public void thePlatformRollbackRestoresTheBytesUnderTheFilesRulesWithoutForce()
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, WRITTEN.clone());
        Outcome outcome = restoreOnPlatform(existing(), module);
        assertEquals(Kind.DONE, outcome.kind());
        assertArrayEquals(BEFORE, module.disk);
        // One operation, under the modify, the delete and the refresh rule of the file together.
        assertEquals(Arrays.asList(workspace.rule("modify", module.file()), workspace.rule("delete", module.file()), //$NON-NLS-1$ //$NON-NLS-2$
            workspace.rule("refresh", module.file())), workspace.ranUnderRules()); //$NON-NLS-1$
        assertEquals(IWorkspace.AVOID_UPDATE, workspace.ranWithFlags);
        // In sync: no refresh. The identity is read raw and without force, the write does not force, and the
        // bytes are read back - all of it inside the operation.
        assertEquals(Arrays.asList("run", SYNC, SYNC, READ, WRITE, READ, "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void thePlatformRollbackTakesTheDiskStateOfAnOutOfSyncFileBeforeItChecksIt()
    {
        // Something touched the file outside the resource API and left the very bytes of the write: without the
        // refresh the platform would refuse every read and write of it.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, WRITTEN.clone());
        module.savedOutside(WRITTEN.clone());
        Outcome outcome = restoreOnPlatform(existing(), module);
        assertEquals(Kind.DONE, outcome.kind());
        assertArrayEquals(BEFORE, module.disk);
        assertEquals(Arrays.asList("run", SYNC, REFRESH, SYNC, READ, WRITE, READ, "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void thePlatformRollbackKeepsASaveOfTheSameTextInOtherBytes()
    {
        // Codex 4759815828 on the real calls: saved outside the resource API with LF for CRLF, or without the BOM.
        for (byte[] theirs : new byte[][] { SAME_TEXT_WITH_LF, SAME_TEXT_WITHOUT_BOM })
        {
            DiskWorkspace workspace = new DiskWorkspace();
            DiskFile module = new DiskFile(workspace, MODULE, WRITTEN.clone());
            module.savedOutside(theirs);
            Outcome outcome = restoreOnPlatform(existing(), module);
            assertEquals(Kind.REFUSED, outcome.kind());
            assertSame(Reason.MODULE_CHANGED, outcome.reason());
            assertArrayEquals(theirs, module.disk);
            assertEquals(Arrays.asList("run", SYNC, REFRESH, SYNC, READ, "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void thePlatformRollbackOfANewFileKeepsASaveOfTheSameTextInOtherBytes()
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, WRITTEN.clone());
        module.savedOutside(SAME_TEXT_WITHOUT_BOM);
        Outcome outcome = restoreOnPlatform(created(), module);
        assertEquals(Kind.REFUSED, outcome.kind());
        assertSame(Reason.MODULE_CHANGED, outcome.reason());
        assertArrayEquals(SAME_TEXT_WITHOUT_BOM, module.disk);
        assertFalse(workspace.journal.contains(DELETE));
    }

    @Test
    public void thePlatformRollbackDeletesANewFileAndOnlyTheEmptyFoldersItWasGiven()
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder top = new DiskFolder(workspace, "src/A", true); //$NON-NLS-1$
        DiskFolder deepest = new DiskFolder(workspace, "src/A/B", true).in(top); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, WRITTEN.clone()).in(deepest);
        // Somebody put a file of theirs into the upper folder meanwhile.
        DiskFile theirs = new DiskFile(workspace, "Theirs.bsl", BEFORE.clone()).in(top); //$NON-NLS-1$
        Outcome outcome = restoreOnPlatform(created(), module, deepest.folder(), top.folder());
        assertEquals(Kind.DONE, outcome.kind());
        assertFalse(module.known);
        assertNull(module.disk);
        assertFalse(deepest.exists);
        assertTrue(top.exists);
        assertTrue(theirs.known);
        assertEquals(Collections.singletonList("src/A"), outcome.leftFolders()); //$NON-NLS-1$
        // The delete rule of the topmost created folder covers the file and the folders below it.
        assertEquals(Arrays.asList(workspace.rule("delete", top.folder()), workspace.rule("refresh", module.file())), //$NON-NLS-1$ //$NON-NLS-2$
            workspace.ranUnderRules());
        assertEquals(Arrays.asList("run", SYNC, SYNC, READ, DELETE, "src/A/B.delete:" + IResource.KEEP_HISTORY, "ran"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            workspace.journal);
    }

    @Test
    public void thePlatformRefusalOfAnOutOfSyncWriteOrDeletionIsToldApartFromAFailure()
    {
        // The file goes out of sync after the checks: the platform refuses the write and touches nothing.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile refusedWrite = new DiskFile(workspace, MODULE, WRITTEN.clone());
        refusedWrite.failure = ResourceFakes.refusal(IResourceStatus.OUT_OF_SYNC_LOCAL);
        Outcome refused = restoreOnPlatform(existing(), refusedWrite);
        assertEquals(Kind.REFUSED, refused.kind());
        assertSame(Reason.OUT_OF_SYNC, refused.reason());
        assertArrayEquals(WRITTEN, refusedWrite.disk);

        DiskFile failedWrite = new DiskFile(workspace, MODULE, WRITTEN.clone());
        failedWrite.failure = ResourceFakes.refusal(IResourceStatus.FAILED_WRITE_LOCAL);
        Outcome failed = restoreOnPlatform(existing(), failedWrite);
        assertEquals(Kind.FAILED, failed.kind());
        assertSame(Reason.FAILED, failed.reason());

        // A deletion the platform refuses answers a multi-status with the out-of-sync status inside.
        DiskFile refusedDeletion = new DiskFile(workspace, MODULE, WRITTEN.clone());
        MultiStatus status = new MultiStatus("test", IResourceStatus.FAILED_DELETE_LOCAL, "could not delete", null); //$NON-NLS-1$ //$NON-NLS-2$
        status.add(new Status(IStatus.ERROR, "test", IResourceStatus.OUT_OF_SYNC_LOCAL, "out of sync", null)); //$NON-NLS-1$ //$NON-NLS-2$
        refusedDeletion.failure = new CoreException(status);
        Outcome deletion = restoreOnPlatform(created(), refusedDeletion);
        assertEquals(Kind.REFUSED, deletion.kind());
        assertSame(Reason.OUT_OF_SYNC, deletion.reason());
        assertTrue(refusedDeletion.known);
        assertArrayEquals(WRITTEN, refusedDeletion.disk);
    }
}
