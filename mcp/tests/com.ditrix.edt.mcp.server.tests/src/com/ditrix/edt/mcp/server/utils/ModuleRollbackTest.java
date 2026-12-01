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
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ModuleRollback.Kind;
import com.ditrix.edt.mcp.server.utils.ModuleRollback.Outcome;
import com.ditrix.edt.mcp.server.utils.ModuleRollback.Reason;
import com.ditrix.edt.mcp.server.utils.ModuleRollback.Snapshot;

/**
 * Tests the rollback of a module write (issue #1067) over a fake file: what is checked before anything is
 * written, that every check and write runs inside the one rule, how each failure is classified, and that the bytes
 * come back one for one.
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
        RuntimeException readFailure;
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
        public String readText() throws Exception
        {
            note("read"); //$NON-NLS-1$
            if (readFailure != null)
            {
                throw readFailure;
            }
            return decode(content);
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
                || (failure == deleteFailure && deleteFailureIsOutOfSync);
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
    private static final byte[] WRITTEN = bomText("Procedure A()\r\nEndProcedure\r\nProcedure B()\r\nEndProcedure\r\n"); //$NON-NLS-1$

    private static Snapshot existing()
    {
        return Snapshot.existing(BEFORE, ContentHash.of(decode(BEFORE)), ContentHash.of(decode(WRITTEN)));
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
        Snapshot snapshot = Snapshot.existing(before, ContentHash.of(decode(before)),
            ContentHash.of(decode(WRITTEN)));
        assertEquals(Kind.DONE, ModuleRollback.restore(snapshot, target).kind());
        assertArrayEquals(before, target.content);
    }

    @Test
    public void aSaveOfTheSameTextIsStillRolledBack()
    {
        // The stamp is not compared: a save that left the same text loses nobody's text.
        FakeTarget target = new FakeTarget(WRITTEN);
        Outcome outcome = ModuleRollback.restore(existing(), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertArrayEquals(BEFORE, target.content);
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
    public void anOutOfSyncFileWithTheSameTextAfterTheRefreshIsRolledBack()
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
    public void anOutOfSyncNewFileWithTheSameTextAfterTheRefreshIsDeleted()
    {
        FakeTarget target = new FakeTarget(WRITTEN);
        target.inSync = false;
        target.onRefresh = () -> target.inSync = true;
        Outcome outcome = ModuleRollback.restore(Snapshot.created(ContentHash.of(decode(WRITTEN))), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertFalse(target.exists);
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
        assertTrue(outcome.detail().contains("previous text")); //$NON-NLS-1$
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
        Outcome outcome = ModuleRollback.restore(Snapshot.created(ContentHash.of(decode(WRITTEN))), target);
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
        Outcome outcome = ModuleRollback.restore(Snapshot.created(ContentHash.of(decode(WRITTEN))), target);
        assertEquals(Kind.DONE, outcome.kind());
        assertEquals(Collections.singletonList("src/A"), outcome.leftFolders()); //$NON-NLS-1$
    }

    @Test
    public void aNewFileSavedAgainWithAnotherTextIsNotDeleted()
    {
        FakeTarget target = new FakeTarget(bomText("saved again")); //$NON-NLS-1$
        Outcome outcome = ModuleRollback.restore(Snapshot.created(ContentHash.of(decode(WRITTEN))), target);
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
        Outcome refused = ModuleRollback.restore(Snapshot.created(ContentHash.of(decode(WRITTEN))), untouched);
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
        Outcome failed = ModuleRollback.restore(Snapshot.created(ContentHash.of(decode(WRITTEN))), moved);
        assertEquals(Kind.FAILED, failed.kind());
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
        Snapshot snapshot = Snapshot.existing(bytes, ContentHash.of(decode(BEFORE)), ContentHash.of(decode(WRITTEN)));
        bytes[5] = 'X';
        FakeTarget target = new FakeTarget(WRITTEN);
        assertEquals(Kind.DONE, ModuleRollback.restore(snapshot, target).kind());
        assertArrayEquals(BEFORE, target.content);
        assertFalse(snapshot.isNewFile());
        assertTrue(Snapshot.created("h").isNewFile()); //$NON-NLS-1$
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
}
